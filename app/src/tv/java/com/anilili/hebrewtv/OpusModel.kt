package com.anilili.hebrewtv

import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONObject
import java.io.File
import java.nio.FloatBuffer
import java.security.MessageDigest
import java.text.Normalizer

private const val OPUS_REVISION = "fc3befc3af12cd004ae65e9c36ea77858c19157c"
private const val PAD = 65838L
private const val EOS = 0L
private const val UNKNOWN = 1L
private val spaces = Regex("\\s+")

internal class OpusModel(private val directory: File, private val http: OkHttpClient) {
    private data class Asset(val path: String, val bytes: Long, val hash: String)

    private val assets = listOf(
        Asset("tokenizer.json", 2310095, "5213d01d869a0a39d4b83d6eeffc22fd8299e3efff0846fa6d654ad5ce00d5c2"),
        Asset("onnx/encoder_model_quantized.onnx", 53150455, "cbfd33d39ab9588cd7055fe9f5e8c30f81f2292f6030f0d09eba69e9b9931213"),
        Asset("onnx/decoder_model_merged_quantized.onnx", 94015921, "6b17f4492888f249000b90232571460830f72184e184f789ad28548d204b3f71"),
    )

    suspend fun open(progress: (Progress) -> Unit): OpusSession {
        directory.mkdirs()
        val total = assets.sumOf { (it.bytes / 1024).toInt() }
        var downloaded = 0
        val files = assets.map { asset ->
            val file = File(directory, asset.path.substringAfterLast('/'))
            if (!file.isFile || file.length() != asset.bytes) {
                val existing = downloaded
                progress(Progress("Downloading the OPUS-MT model…", existing, total))
                val part = File.createTempFile(file.name + ".", ".part", directory)
                val address = "https://huggingface.co/sivelsguy/opus-mt-en-he-onnx/resolve/" + OPUS_REVISION + "/" + asset.path
                try {
                    http.readResponse(Request.Builder().url(address).build()) { response ->
                        if (!response.isSuccessful) throw TranslationProblem("The OPUS-MT download failed. Try again.")
                        val body = response.body ?: throw TranslationProblem("The OPUS-MT model response was empty.")
                        val digest = MessageDigest.getInstance("SHA-256")
                        body.byteStream().use { input ->
                            part.outputStream().buffered().use { output ->
                                val buffer = ByteArray(64 * 1024)
                                var written = 0L
                                var reported = 0L
                                while (true) {
                                    val count = input.read(buffer)
                                    if (count == -1) break
                                    written += count
                                    if (written > asset.bytes) throw TranslationProblem("Invalid OPUS-MT model size.")
                                    digest.update(buffer, 0, count)
                                    output.write(buffer, 0, count)
                                    if (written - reported > 1024 * 1024) {
                                        reported = written
                                        progress(Progress("Downloading the OPUS-MT model…", existing + (written / 1024).toInt(), total))
                                    }
                                }
                            }
                        }
                        val hash = digest.digest().joinToString("") { "%02x".format(it) }
                        if (part.length() != asset.bytes || hash != asset.hash || !part.renameTo(file)) {
                            throw TranslationProblem("Could not verify or store the OPUS-MT model.")
                        }
                    }
                } finally {
                    part.delete()
                }
            }
            downloaded += (asset.bytes / 1024).toInt()
            file
        }
        currentCoroutineContext().ensureActive()
        progress(Progress("Loading the OPUS-MT model…"))
        return OpusSession(OpusTokenizer(files[0].readText()), files[1], files[2])
    }
}

internal class OpusTokenizer(json: String) {
    private val vocabulary = JSONObject(json).getJSONObject("model").getJSONArray("vocab")
    private val tokens = Array(vocabulary.length()) { vocabulary.getJSONArray(it).getString(0) }
    private val scores = FloatArray(vocabulary.length()) { vocabulary.getJSONArray(it).getDouble(1).toFloat() }
    private val sourceIds = HashMap<String, Int>(tokens.size).apply {
        // Export assigns artificial low scores to tokens absent from the English source vocabulary.
        tokens.forEachIndexed { id, text -> if (scores[id] > -99f && id > 1) put(text, id) }
    }
    private val maxPiece = sourceIds.keys.maxOf(String::length)
    private val unknownScore = scores.filter { it in -99f..-0.01f }.minOrNull()!! - 10f

    fun encode(text: String): LongArray {
        val normalized = "▁" + Normalizer.normalize(text, Normalizer.Form.NFKC).trim().replace(spaces, "▁")
        val best = FloatArray(normalized.length + 1) { Float.NEGATIVE_INFINITY }
        val origins = IntArray(best.size)
        val chosen = LongArray(best.size)
        best[0] = 0f
        for (start in normalized.indices) {
            if (best[start] == Float.NEGATIVE_INFINITY) continue
            val singleEnd = start + Character.charCount(normalized.codePointAt(start))
            if (best[start] + unknownScore > best[singleEnd]) {
                best[singleEnd] = best[start] + unknownScore
                origins[singleEnd] = start
                chosen[singleEnd] = UNKNOWN
            }
            for (end in singleEnd..minOf(normalized.length, start + maxPiece)) {
                val token = sourceIds[normalized.substring(start, end)] ?: continue
                val score = best[start] + scores[token]
                if (score > best[end]) {
                    best[end] = score
                    origins[end] = start
                    chosen[end] = token.toLong()
                }
            }
        }
        val reverse = ArrayList<Long>()
        var cursor = normalized.length
        while (cursor > 0) {
            val token = chosen[cursor]
            if (reverse.lastOrNull() != UNKNOWN || token != UNKNOWN) reverse.add(token)
            cursor = origins[cursor]
        }
        return (reverse.asReversed() + EOS).toLongArray()
    }

    fun decode(ids: List<Long>): String = buildString {
        ids.forEach { id -> if (id != PAD && id != EOS && id != UNKNOWN) append(tokens[id.toInt()]) }
    }.replace('▁', ' ').trim()
}

internal class OpusSession(
    private val tokenizer: OpusTokenizer,
    encoderFile: File,
    decoderFile: File,
) : AutoCloseable {
    private val env = OrtEnvironment.getEnvironment()
    private val encoder = create(encoderFile)
    private val decoder = try { create(decoderFile) } catch (error: Exception) {
        encoder.close()
        throw error
    }
    private val pastNames = decoder.inputNames.filter { it.startsWith("past_key_values.") }

    private fun create(file: File): OrtSession = OrtSession.SessionOptions().use { options ->
        options.setIntraOpNumThreads(2)
        options.setInterOpNumThreads(1)
        options.setMemoryPatternOptimization(false)
        options.setCPUArenaAllocator(false)
        options.setOptimizationLevel(OrtSession.SessionOptions.OptLevel.BASIC_OPT)
        env.createSession(file.path, options)
    }

    suspend fun translate(text: String): String {
        val ids = tokenizer.encode(text)
        if (ids.size > 192) throw TranslationProblem("A subtitle cue is too long for the local model.")
        return OnnxTensor.createTensor(env, arrayOf(ids)).use { input ->
            OnnxTensor.createTensor(env, arrayOf(LongArray(ids.size) { 1L })).use { mask ->
                encoder.run(mapOf("input_ids" to input, "attention_mask" to mask)).use { hidden ->
                    generate(hidden[0] as OnnxTensor, mask, minOf(180, ids.size * 3 + 14))
                }
            }
        }
    }

    private suspend fun generate(hidden: OnnxTensor, mask: OnnxTensor, limit: Int): String {
        val words = ArrayList<Long>()
        val feed = hashMapOf("encoder_hidden_states" to hidden, "encoder_attention_mask" to mask)
        var previous: OrtSession.Result? = null
        var initial: OrtSession.Result? = null
        var token = PAD
        OnnxTensor.createTensor(env, FloatBuffer.allocate(0), longArrayOf(1, 8, 0, 64)).use { empty ->
            try {
                repeat(limit) {
                    currentCoroutineContext().ensureActive()
                    val prior = previous
                    for (name in pastNames) {
                        val cached = if (".encoder." in name) initial else prior
                        val output = "present." + name.removePrefix("past_key_values.")
                        feed[name] = if (cached == null) empty else cached.get(output).get() as OnnxTensor
                    }
                    val result = OnnxTensor.createTensor(env, arrayOf(longArrayOf(token))).use { input ->
                        OnnxTensor.createTensor(env, booleanArrayOf(prior != null)).use { branch ->
                            feed["input_ids"] = input
                            feed["use_cache_branch"] = branch
                            decoder.run(feed)
                        }
                    }
                    if (prior != null && prior !== initial) prior.close()
                    if (initial == null) initial = result
                    previous = result
                    val scores = (result.get("logits").get() as OnnxTensor).floatBuffer
                    var best = Float.NEGATIVE_INFINITY
                    var next = EOS
                    for (index in 0 until scores.limit() - 1) {
                        val score = scores.get(index)
                        if (score > best) {
                            best = score
                            next = index.toLong()
                        }
                    }
                    if (next == EOS) return tokenizer.decode(words)
                    words.add(next)
                    token = next
                }
                return tokenizer.decode(words)
            } finally {
                if (previous !== initial) previous?.close()
                initial?.close()
            }
        }
    }

    override fun close() {
        decoder.close()
        encoder.close()
    }
}
