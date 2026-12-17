package com.anilili.hebrewtv

import android.content.Context
import android.net.Uri
import android.util.AtomicFile
import androidx.annotation.OptIn
import androidx.media3.common.util.UnstableApi
import androidx.media3.common.util.UriUtil
import androidx.media3.exoplayer.hls.playlist.HlsMediaPlaylist
import androidx.media3.exoplayer.hls.playlist.HlsMultivariantPlaylist
import androidx.media3.exoplayer.hls.playlist.HlsPlaylistParser
import com.anilili.playback.mergeWebvttSegments
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import okhttp3.Call
import okhttp3.Callback
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.security.MessageDigest
import java.util.concurrent.TimeUnit
import kotlin.coroutines.resumeWithException

internal class TranslationProblem(message: String) : IOException(message)
internal data class Progress(val message: String, val done: Int = 0, val total: Int = 0)
internal data class HebrewTrack(val file: File, val label: String)

private const val MODEL_VERSION = "opus-mt-en-he-fc3befc3-q8"
private const val COMPLETE_MODEL_RECIPE = "hebrew-only:$MODEL_VERSION"
private const val MAX_SUBTITLE_BYTES = 2 * 1024 * 1024

internal fun validHttps(input: String) = input.toHttpUrlOrNull()?.takeIf {
    it.isHttps && it.username.isEmpty() && it.password.isEmpty()
}

internal fun translationCacheKey(source: ByteArray, recipe: String = MODEL_VERSION): String {
    val digest = MessageDigest.getInstance("SHA-256")
    digest.update(("hebrew-vtt-2:" + recipe + ":").encodeToByteArray())
    return digest.digest(source).joinToString("") { "%02x".format(it) }
}

private fun isHebrewCue(source: String, translated: String): Boolean =
    translated.isNotBlank() && (
        translated.any { it in 'א'..'ת' || it in '\uFB1D'..'\uFB4F' && it.isLetter() } ||
            source.none(Char::isLetter) && translated.none(Char::isLetter)
        )

internal suspend fun completeHebrewCues(
    source: List<String>,
    matched: List<String?>?,
    allowLocalTranslation: Boolean,
    translateMissing: suspend (List<String>) -> List<String>,
): List<String>? {
    require(matched == null || matched.size == source.size)
    val translations = source.mapIndexed { index, text ->
        matched?.get(index)?.takeIf { isHebrewCue(text, it) } ?: text.takeIf { it.none(Char::isLetter) }
    }.toMutableList()
    val missing = translations.indices.filter { translations[it] == null }
    if (missing.isEmpty()) return translations.filterNotNull()
    if (!allowLocalTranslation) return null

    val generated = translateMissing(missing.map(source::get))
    if (generated.size != missing.size || missing.indices.any { !isHebrewCue(source[missing[it]], generated[it]) }) {
        throw TranslationProblem("Some lines could not be translated into Hebrew. Try again or use the original English track.")
    }
    missing.forEachIndexed { index, sourceIndex -> translations[sourceIndex] = generated[index] }
    return translations.filterNotNull()
}

internal class HebrewTranslations(context: Context) {
    private val app = context.applicationContext
    private val directory = File(app.noBackupFilesDir, "hebrew-captions")
    private val jobs = Mutex()
    private val http = OkHttpClient.Builder().followSslRedirects(false)
        .callTimeout(35, TimeUnit.SECONDS).build()
    private val modelHttp = http.newBuilder().callTimeout(5, TimeUnit.MINUTES).build()
    private val model = OpusModel(File(app.noBackupFilesDir, MODEL_VERSION), modelHttp)
    private val library = SubtitleLibrary(app)

    suspend fun prepareLibrary() = withContext(Dispatchers.IO) {
        val preferences = app.getSharedPreferences("built-in-subtitle-packs", Context.MODE_PRIVATE)
        for (file in app.assets.list("subtitle-packs").orEmpty()) {
            if (!file.endsWith(".ahtvpack") || preferences.getBoolean(file, false)) continue
            app.assets.open("subtitle-packs/$file").use { library.import(it, allowDemo = true) }
            preferences.edit().putBoolean(file, true).apply()
        }
    }

    suspend fun import(uri: Uri): Int = withContext(Dispatchers.IO) {
        app.contentResolver.openInputStream(uri)?.use { library.import(it) }
            ?: throw TranslationProblem("Could not open the selected subtitle pack.")
    }

    suspend fun importUrl(url: String): Int {
        val address = validHttps(url) ?: throw TranslationProblem("Enter a direct HTTPS subtitle pack URL.")
        return http.readResponse(Request.Builder().url(address).build()) { response ->
            if (!response.isSuccessful) throw TranslationProblem("The subtitle pack server rejected the request.")
            val body = response.body ?: throw TranslationProblem("The subtitle pack response was empty.")
            library.import(body.byteStream())
        }
    }

    suspend fun get(
        episode: TvEpisode,
        translateLocally: Boolean,
        progress: (Progress) -> Unit = {},
    ): HebrewTrack? = jobs.withLock {
        withContext(Dispatchers.IO) {
            try {
                withTimeout(20 * 60_000L) { prepare(episode, translateLocally, progress) }
            } catch (_: TimeoutCancellationException) {
                throw TranslationProblem("Translation timed out. Try again with a smaller subtitle file.")
            }
        }
    }

    private suspend fun prepare(
        episode: TvEpisode,
        translateLocally: Boolean,
        progress: (Progress) -> Unit,
    ): HebrewTrack? {
        if (!translateLocally && episode.key == null) return null
        progress(Progress("Reading English subtitles…"))
        val original = episode.english?.let { read(it) } ?: readHlsEnglish(episode.video) ?: return null
        val document = try {
            parseSubtitle(decodeSubtitles(original))
        } catch (error: IllegalArgumentException) {
            throw TranslationProblem(error.message ?: "Invalid subtitle file.")
        } catch (_: java.nio.charset.CharacterCodingException) {
            throw TranslationProblem("Use a UTF-8 or UTF-16 subtitle file.")
        }
        val texts = document.lines.map(TimedLine::text)
        val key = episode.key
        if (key != null) {
            progress(Progress("Matching the Hebrew subtitle library…"))
            val fingerprint = dialogueFingerprint(texts)
            val candidates = library.find(key, fingerprint, episode.videoVersion)
            val recipe = "sync-4:" + candidates.joinToString(":") { it.revision }
            val combinedRecipe = "$recipe:$COMPLETE_MODEL_RECIPE"
            if (candidates.isNotEmpty()) {
                cached(original, recipe)?.let { return HebrewTrack(it, "Hebrew · library") }
                cached(original, combinedRecipe)?.let { return HebrewTrack(it, "Hebrew · library + on-device") }
            }
            var best: Pair<Alignment, PackEpisode>? = null
            var competing = false
            for (pack in candidates) {
                currentCoroutineContext().ensureActive()
                val alignment = alignSubtitles(document.lines, pack.pairs) ?: continue
                if (alignment.exact) {
                    best = alignment to pack
                    competing = false
                    break
                }
                val prior = best
                if (prior == null || alignment.confidence > prior.first.confidence + .025) {
                    best = alignment to pack
                    competing = false
                } else if (alignment.confidence >= prior.first.confidence - .025 &&
                    pack.revision != prior.second.revision) competing = true
            }
            if (best != null && !competing) {
                var usedLocalModel = false
                val translated = completeHebrewCues(texts, best.first.translations, translateLocally) { missing ->
                    usedLocalModel = true
                    translateLocal(missing, progress)
                } ?: return null
                val file = cache(original, if (usedLocalModel) combinedRecipe else recipe, document, translated)
                return HebrewTrack(file, if (usedLocalModel) "Hebrew · library + on-device" else "Hebrew · library")
            }
        }
        if (!translateLocally) return null
        cached(original, COMPLETE_MODEL_RECIPE)?.let { return HebrewTrack(it, "Hebrew · on-device") }
        val translated = requireNotNull(completeHebrewCues(texts, null, allowLocalTranslation = true) { missing ->
            translateLocal(missing, progress)
        })
        return HebrewTrack(cache(original, COMPLETE_MODEL_RECIPE, document, translated), "Hebrew · on-device")
    }

    private fun cached(original: ByteArray, recipe: String): File? {
        val file = File(directory, translationCacheKey(original, recipe) + ".vtt")
        return file.takeIf { it.isFile && it.length() > 0 }?.also { it.setLastModified(System.currentTimeMillis()) }
    }

    private suspend fun cache(original: ByteArray, recipe: String, source: SubtitleDocument, text: List<String>): File {
        cached(original, recipe)?.let { return it }
        currentCoroutineContext().ensureActive()
        val output = File(directory, translationCacheKey(original, recipe) + ".vtt")
        val content = writeHebrewVtt(source, text).encodeToByteArray()
        if (content.size > MAX_SUBTITLE_BYTES) throw TranslationProblem("Translated subtitles are too large.")
        directory.mkdirs()
        val target = AtomicFile(output)
        val stream = target.startWrite()
        try {
            stream.write(content)
            target.finishWrite(stream)
        } catch (error: IOException) {
            target.failWrite(stream)
            throw error
        }
        trimCache(output)
        return output
    }

    private suspend fun read(source: Uri): ByteArray = when (source.scheme) {
        "content", "android.resource" -> app.contentResolver.openInputStream(source)?.use { it.readBounded() }
            ?: throw TranslationProblem("Could not open the English subtitle file.")
        "https" -> {
            val address = validHttps(source.toString()) ?: throw TranslationProblem("Use a direct HTTPS subtitle URL.")
            http.readResponse(Request.Builder().url(address).build()) { response ->
                if (!response.isSuccessful) {
                    throw TranslationProblem("Subtitle server returned HTTP " + response.code + ".")
                }
                if (response.header("Content-Type")?.startsWith("text/html", ignoreCase = true) == true) {
                    throw TranslationProblem("The subtitle link points to a web page.")
                }
                response.body?.byteStream()?.readBounded()
                    ?: throw TranslationProblem("The subtitle response was empty.")
            }
        }
        else -> throw TranslationProblem("Use an English subtitle file or direct HTTPS URL.")
    }

    @OptIn(UnstableApi::class)
    private suspend fun readHlsEnglish(video: Uri): ByteArray? {
        if (!isHlsVideo(video) || video.scheme != "https") return null
        val master = HlsPlaylistParser().parse(video, read(video).inputStream()) as? HlsMultivariantPlaylist
            ?: return null
        val rendition = master.subtitles.firstOrNull {
            val language = it.format.language?.substringBefore('-')
            language.equals("en", ignoreCase = true) || language.equals("eng", ignoreCase = true)
        } ?: return null
        val address = rendition.url ?: return null
        val playlist = HlsPlaylistParser(master, null).parse(address, read(address).inputStream()) as? HlsMediaPlaylist
            ?: return null
        // Only whole VOD renditions consisting of ordinary, unencrypted WebVTT segments.
        if (!playlist.hasEndTag || playlist.segments.size !in 1..450 ||
            playlist.hasDiscontinuitySequence || playlist.segments.any {
                it.fullSegmentEncryptionKeyUri != null || it.drmInitData != null ||
                    it.initializationSegment != null || it.byteRangeLength != -1L ||
                    it.relativeDiscontinuitySequence != 0
            }) return null
        var bytes = 0
        val segments = playlist.segments.map { segment ->
            currentCoroutineContext().ensureActive()
            val data = read(UriUtil.resolveToUri(playlist.baseUri, segment.url))
            bytes += data.size
            if (bytes > MAX_SUBTITLE_BYTES) throw TranslationProblem("The English subtitle rendition is too large.")
            val text = decodeSubtitles(data)
            if (!text.startsWith("WEBVTT")) return null
            text
        }
        return mergeWebvttSegments(segments)?.encodeToByteArray()
    }

    private suspend fun translateLocal(texts: List<String>, progress: (Progress) -> Unit): List<String> =
        model.open(progress).use { translator ->
            val unique = HashMap<String, String>()
            texts.mapIndexed { index, text ->
                currentCoroutineContext().ensureActive()
                val result = unique.getOrPut(text) {
                    translator.translate(text)
                }
                if (index % 4 == 0 || index == texts.lastIndex) {
                    progress(Progress("Translating on-device…", index + 1, texts.size))
                }
                result
            }
        }

    private fun trimCache(keep: File) {
        var bytes = 0L
        directory.listFiles { file -> file.extension == "vtt" }?.sortedByDescending(File::lastModified)
            ?.forEachIndexed { index, file ->
                bytes += file.length()
                if (file != keep && (index >= 100 || bytes > 48L * 1024 * 1024)) file.delete()
            }
    }
}

internal fun isHlsVideo(video: Uri): Boolean = video.path?.endsWith(".m3u8", ignoreCase = true) == true

internal suspend fun <T> OkHttpClient.readResponse(request: Request, parse: (Response) -> T): T =
    suspendCancellableCoroutine { continuation ->
        val call = newCall(request)
        continuation.invokeOnCancellation { call.cancel() }
        call.enqueue(object : Callback {
            override fun onFailure(call: Call, e: IOException) {
                continuation.resumeWithException(TranslationProblem("Could not reach the server. Check your connection."))
            }
            override fun onResponse(call: Call, response: Response) {
                continuation.resumeWith(runCatching { response.use(parse) })
            }
        })
    }

private fun InputStream.readBounded(): ByteArray {
    val output = ByteArrayOutputStream()
    val buffer = ByteArray(8192)
    var count = read(buffer)
    while (count != -1) {
        if (output.size() + count > MAX_SUBTITLE_BYTES) throw TranslationProblem("The subtitle response is too large.")
        output.write(buffer, 0, count)
        count = read(buffer)
    }
    return output.toByteArray()
}
