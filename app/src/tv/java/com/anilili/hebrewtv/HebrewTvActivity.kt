package com.anilili.hebrewtv

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.provider.OpenableColumns
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import com.anilili.data.model.Media
import com.anilili.ui.adaptive.AppFormFactor
import com.anilili.ui.adaptive.LocalAppDeviceProfile
import com.anilili.ui.adaptive.rememberAppDeviceProfile
import com.anilili.ui.dialogs.MidnightSettingRow
import com.anilili.ui.theme.MiruroTheme
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.util.UUID

class HebrewTvActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        WindowCompat.setDecorFitsSystemWindows(window, false)
        WindowCompat.getInsetsController(window, window.decorView).apply {
            systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
            hide(WindowInsetsCompat.Type.systemBars())
        }
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        val translations = HebrewTranslations(applicationContext)
        val library = EpisodeLibrary(applicationContext)
        setContent {
            val profile = rememberAppDeviceProfile().copy(formFactor = AppFormFactor.TV)
            CompositionLocalProvider(
                LocalAppDeviceProfile provides profile,
                LocalLayoutDirection provides LayoutDirection.Ltr,
            ) {
                MiruroTheme {
                    Surface(Modifier.fillMaxSize()) {
                        LibraryScreen(library, translations)
                    }
                }
            }
        }
    }
}

internal data class TvEpisode(
    val id: String,
    val title: String,
    val video: Uri,
    val english: Uri?,
    val subtitleFormat: SubtitleFormat,
    val key: EpisodeKey? = null,
    val videoVersion: String = "",
)

private class EpisodeLibrary(context: Context) {
    private val settings = context.getSharedPreferences("hebrew-tv-library", Context.MODE_PRIVATE)
    var autoHebrew: Boolean
        get() = settings.getBoolean("autoHebrew", false)
        set(value) { settings.edit().putBoolean("autoHebrew", value).apply() }

    fun read(): List<TvEpisode> = runCatching {
        val list = JSONArray(settings.getString("episodes", "[]"))
        List(list.length()) { index ->
            val item = list.getJSONObject(index)
            TvEpisode(
                item.getString("id"), item.getString("title"), Uri.parse(item.getString("video")),
                item.optString("english").takeIf(String::isNotEmpty)?.let(Uri::parse),
                SubtitleFormat.valueOf(item.getString("format")),
                item.optJSONObject("episodeKey")?.let {
                    EpisodeKey(it.getInt("anilistId"), it.getInt("season"), it.getInt("episode"))
                },
                item.optString("videoVersion"),
            )
        }
    }.getOrDefault(emptyList())

    fun save(episodes: List<TvEpisode>) {
        val list = JSONArray()
        episodes.forEach { item ->
            list.put(JSONObject().put("id", item.id).put("title", item.title)
                .put("video", item.video.toString()).put("english", item.english?.toString().orEmpty())
                .put("format", item.subtitleFormat.name).put("videoVersion", item.videoVersion)
                .put("episodeKey", item.key?.let {
                    JSONObject().put("anilistId", it.anilistId).put("season", it.season).put("episode", it.episode)
                }))
        }
        settings.edit().putString("episodes", list.toString()).apply()
    }
}

@Composable
private fun LibraryScreen(library: EpisodeLibrary, translations: HebrewTranslations) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val catalog = remember { TvCatalog() }
    val browse = remember { CatalogBrowseState() }
    var queueOpen by remember { mutableStateOf(false) }
    var morevnaOpen by remember { mutableStateOf(false) }
    var selectedAnime by remember { mutableStateOf<Media?>(null) }
    val animeDetails = remember(selectedAnime?.id) { selectedAnime?.let(::CatalogDetailState) }
    var episodes by remember { mutableStateOf(library.read()) }
    var activeId by remember { mutableStateOf<String?>(null) }
    var edit by remember { mutableStateOf(false) }
    var requestedEpisode by remember { mutableStateOf<CatalogSelection?>(null) }
    var importPack by remember { mutableStateOf(false) }
    var packUrl by remember { mutableStateOf("") }
    var autoHebrew by remember { mutableStateOf(library.autoHebrew) }
    var packStatus by remember { mutableStateOf<String?>(null) }
    var importing by remember { mutableStateOf(false) }
    var libraryReady by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) {
        try {
            translations.prepareLibrary()
        } catch (cancelled: kotlinx.coroutines.CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            packStatus = "Could not load the built-in subtitle pack."
        } finally {
            libraryReady = true
        }
    }
    val packPicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) {
            importing = true
            scope.launch {
                packStatus = "Importing subtitle pack…"
                try {
                    val count = translations.import(uri)
                    packStatus = "Imported " + count + " episode subtitles."
                    importPack = false
                } catch (cancelled: kotlinx.coroutines.CancellationException) {
                    throw cancelled
                } catch (_: Exception) {
                    packStatus = "Could not import the pack. Choose a valid .ahtvpack subtitle file."
                } finally {
                    importing = false
                }
            }
        }
    }
    val playable = when (activeId) {
        "demo", "demo-model" -> {
            val demo = demoEpisode(context)
            listOf(demo, demo.copy(id = "demo-model", title = "On-device translation demo", key = null))
        }
        "morevna-3", "morevna-4" -> remember(context) { morevnaEpisodes(context) }
        else -> episodes
    }
    val index = playable.indexOfFirst { it.id == activeId }
    if (index >= 0) {
        val episode = playable[index]
        key(episode.id) {
            EpisodePlayer(
                episode, playable.getOrNull(index + 1), index > 0, translations, autoHebrew,
                setAutomatic = { autoHebrew = it; library.autoHebrew = it },
                onPrevious = { activeId = playable.getOrNull(index - 1)?.id },
                onNext = { activeId = playable.getOrNull(index + 1)?.id },
                onExit = { activeId = null },
            )
        }
        return
    }
    if (edit) {
        EpisodeEditor(
            requestedEpisode = requestedEpisode,
            onSave = { episode ->
                episodes = episodes + episode
                library.save(episodes)
                edit = false
                requestedEpisode = null
            },
            onBack = { edit = false; requestedEpisode = null },
        )
        return
    }
    if (importPack) {
        EditorLayout("Import subtitle pack", onBack = { if (!importing) importPack = false }) {
            OutlinedTextField(
                packUrl, { packUrl = it.take(4096) }, Modifier.fillMaxWidth(),
                label = { Text("Direct HTTPS URL for an authorized .ahtvpack file") }, singleLine = true,
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri),
            )
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                TvButton("Import from URL", enabled = !importing) {
                    importing = true
                    scope.launch {
                        packStatus = "Importing subtitle pack…"
                        try {
                            val count = translations.importUrl(packUrl.trim())
                            packStatus = "Imported " + count + " episode subtitles."
                            packUrl = ""
                            importPack = false
                        } catch (cancelled: kotlinx.coroutines.CancellationException) {
                            throw cancelled
                        } catch (error: TranslationProblem) {
                            packStatus = error.message
                        } catch (_: Exception) {
                            packStatus = "Could not import the pack. Check the URL and file format."
                        } finally {
                            importing = false
                        }
                    }
                }
                TvButton("Choose pack file", enabled = !importing) {
                    runCatching { packPicker.launch(arrayOf("*/*")) }
                        .onFailure { packStatus = "This TV has no file picker. Use a direct HTTPS pack URL." }
                }
            }
            packStatus?.let { Text(it) }
        }
        return
    }
    if (morevnaOpen) {
        MorevnaScreen(onPlay = { activeId = it.id }, onBack = { morevnaOpen = false })
        return
    }
    val listing = selectedAnime
    if (listing != null && animeDetails != null) {
        CatalogAnimeScreen(
            catalog, listing, animeDetails, episodes,
            onPlay = { activeId = it.id },
            onAdd = { requestedEpisode = it; edit = true },
            onBack = { selectedAnime = null },
        )
        return
    }
    if (!queueOpen) {
        CatalogScreen(
            catalog, browse,
            onQueue = { queueOpen = true },
            onMorevna = { morevnaOpen = true },
            onAnime = { selectedAnime = it },
        )
        return
    }
    BackHandler { queueOpen = false }
    val initial = remember { FocusRequester() }
    Column(
        Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = 56.dp, vertical = 36.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Text("Anilili Hebrew TV", style = MaterialTheme.typography.headlineLarge)
        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            TvButton("Back to catalog") { queueOpen = false }
            TvButton("Add episode", Modifier.focusRequester(initial)) { edit = true }
            TvButton("Import subtitle pack", enabled = !importing && libraryReady) {
                packStatus = null
                importPack = true
            }
            TvButton("Play subtitle demo", enabled = libraryReady) { activeId = "demo" }
        }
        packStatus?.let { Text(it) }
        Text("Episode queue", style = MaterialTheme.typography.titleLarge)
        if (episodes.isEmpty()) {
            Text("Add a video you have permission to play and an English subtitle file or direct HTTPS link.")
        }
        episodes.forEach { episode ->
            key(episode.id) {
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    Box(Modifier.weight(1f)) {
                        MidnightSettingRow(
                            title = episode.title,
                            description = if (episode.english != null) "English subtitles" else "Video only",
                            onClick = { activeId = episode.id },
                        )
                    }
                    TvButton("Remove") {
                        episodes = episodes.filterNot { it.id == episode.id }
                        library.save(episodes)
                        initial.requestFocus()
                    }
                }
            }
        }
    }
    LaunchedEffect(Unit) { initial.requestFocus() }
}

@Composable
private fun EpisodeEditor(requestedEpisode: CatalogSelection?, onSave: (TvEpisode) -> Unit, onBack: () -> Unit) {
    val context = LocalContext.current
    var title by remember { mutableStateOf(requestedEpisode?.title?.take(120).orEmpty()) }
    var video by remember { mutableStateOf("") }
    var subtitle by remember { mutableStateOf("") }
    var videoFile by remember { mutableStateOf<Uri?>(null) }
    var subtitleFile by remember { mutableStateOf<Uri?>(null) }
    var fileFormat by remember { mutableStateOf<SubtitleFormat?>(null) }
    var animeId by remember { mutableStateOf(requestedEpisode?.identity?.anilistId?.toString().orEmpty()) }
    var season by remember { mutableStateOf(requestedEpisode?.identity?.season?.toString() ?: "1") }
    var number by remember { mutableStateOf(requestedEpisode?.identity?.episode?.toString().orEmpty()) }
    var version by remember { mutableStateOf("") }
    var error by remember { mutableStateOf<String?>(null) }
    val videoPicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) {
            if (context.keepReadAccess(uri)) {
                video = context.displayName(uri)
                videoFile = uri
                error = null
            } else error = "This video file could not be saved to the queue."
        }
    }
    val subtitlePicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) {
            if (context.keepReadAccess(uri)) {
                subtitle = context.displayName(uri)
                subtitleFile = uri
                fileFormat = SubtitleFormat.fromName(subtitle)
                error = null
            } else error = "This subtitle file could not be saved to the queue."
        }
    }
    EditorLayout("Add episode", onBack) {
        OutlinedTextField(title, { title = it.take(120) }, Modifier.fillMaxWidth(), label = { Text("Episode title") }, singleLine = true)
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            OutlinedTextField(
                video, { video = it.take(4096); videoFile = null }, Modifier.weight(1f),
                label = { Text("Video HTTPS URL") }, singleLine = true,
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri),
            )
            TvButton("Choose video") {
                runCatching { videoPicker.launch(arrayOf("video/*", "application/octet-stream")) }
                    .onFailure { error = "This TV has no file picker. Enter a direct HTTPS URL." }
            }
        }
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            OutlinedTextField(
                subtitle, { subtitle = it.take(4096); subtitleFile = null; fileFormat = null }, Modifier.weight(1f),
                label = { Text("English SRT, VTT, ASS or SSA URL") }, singleLine = true,
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri),
            )
            TvButton("Choose subtitles") {
                runCatching { subtitlePicker.launch(arrayOf("*/*")) }
                    .onFailure { error = "This TV has no file picker. Enter a direct HTTPS URL." }
            }
        }
        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            OutlinedTextField(animeId, { animeId = it.filter(Char::isDigit).take(9) }, Modifier.weight(1.4f),
                label = { Text("AniList ID") }, singleLine = true, keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number))
            OutlinedTextField(season, { season = it.filter(Char::isDigit).take(3) }, Modifier.weight(1f),
                label = { Text("Season") }, singleLine = true, keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number))
            OutlinedTextField(number, { number = it.filter(Char::isDigit).take(5) }, Modifier.weight(1f),
                label = { Text("Episode") }, singleLine = true, keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number))
            OutlinedTextField(version, { version = it.take(128) }, Modifier.weight(1.3f),
                label = { Text("Video version") }, singleLine = true)
        }
        Text("Library matching uses AniList ID, season and episode. Filenames can use anilist-123-S01E02.")
        error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
        TvButton("Add to queue") {
            val movie = videoFile ?: validHttps(video.trim())?.let { Uri.parse(it.toString()) }
            val captions = subtitleFile ?: validHttps(subtitle.trim())?.let { Uri.parse(it.toString()) }
            if (movie == null || (subtitle.isNotBlank() && captions == null)) {
                error = "Enter a direct HTTPS video URL and, optionally, a direct HTTPS subtitle URL."
            } else {
                val label = title.trim().ifEmpty { movie.lastPathSegment?.take(120) ?: "Episode" }
                val format = fileFormat ?: SubtitleFormat.fromName(captions?.path.orEmpty())
                val identity = if (animeId.isBlank() && number.isBlank()) {
                    identifyEpisode(listOf(title, video, subtitle).joinToString(" "))
                } else {
                    runCatching { EpisodeKey(animeId.toInt(), season.toInt(), number.toInt()) }
                        .getOrNull()?.takeIf { it.anilistId > 0 }
                }
                if ((animeId.isNotBlank() || number.isNotBlank()) && identity == null) {
                    error = "Enter a valid AniList ID, season and episode together."
                } else onSave(TvEpisode(UUID.randomUUID().toString(), label, movie, captions, format, identity, version.trim()))
            }
        }
    }
}

@Composable
private fun EditorLayout(title: String, onBack: () -> Unit, content: @Composable () -> Unit) {
    val initial = remember { FocusRequester() }
    BackHandler(onBack = onBack)
    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.TopCenter) {
        Column(
            Modifier.widthIn(max = 900.dp).fillMaxWidth().verticalScroll(rememberScrollState())
                .padding(horizontal = 48.dp, vertical = 28.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            TvButton("Back", Modifier.focusRequester(initial), onClick = onBack)
            Text(title, style = MaterialTheme.typography.headlineMedium)
            content()
        }
    }
    LaunchedEffect(Unit) { initial.requestFocus() }
}

private fun Context.keepReadAccess(uri: Uri) = runCatching {
    contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
}.isSuccess

private fun Context.displayName(uri: Uri): String = runCatching {
    contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use {
        if (it.moveToFirst()) it.getString(0) else null
    }
}.getOrNull() ?: uri.lastPathSegment.orEmpty()

private fun demoEpisode(context: Context): TvEpisode {
    val resources = "android.resource://" + context.packageName + "/"
    return TvEpisode(
        "demo", "Subtitle demo", Uri.parse(resources + com.anilili.R.raw.subtitle_demo_video),
        Uri.parse(resources + com.anilili.R.raw.subtitle_demo_english), SubtitleFormat.SRT,
        EpisodeKey(0, 1, 1), "demo-1",
    )
}
