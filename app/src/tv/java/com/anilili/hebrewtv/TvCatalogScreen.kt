package com.anilili.hebrewtv

import android.content.ActivityNotFoundException
import android.content.Intent
import android.net.Uri
import android.view.inputmethod.EditorInfo
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import coil.compose.AsyncImage
import com.anilili.data.model.Media
import com.anilili.data.model.MediaPage
import com.anilili.ui.adaptive.TvNativeTextField
import com.anilili.ui.detail.seasonLabels
import com.anilili.ui.detail.seasonNumbers
import kotlinx.coroutines.CancellationException

internal data class CatalogQuery(val sort: CatalogSort, val term: String = "", val page: Int = 1)

internal class CatalogBrowseState {
    var query by mutableStateOf(CatalogQuery(CatalogSort.TRENDING))
    var result by mutableStateOf<Pair<CatalogQuery, MediaPage>?>(null)
    var selectedId by mutableStateOf<Int?>(null)
}

internal class CatalogDetailState(listing: Media) {
    var seasons by mutableStateOf(listOf(listing))
    var selectedSeason by mutableIntStateOf(listing.id)
    var chosen by mutableStateOf<CatalogEpisode?>(null)
    var chosenIdentity by mutableStateOf<EpisodeKey?>(null)
    var episodePage by mutableIntStateOf(0)
}

private val screenPadding = PaddingValues(horizontal = 50.dp, vertical = 30.dp)
private const val EPISODES_PER_PAGE = 24

@Composable
internal fun CatalogScreen(
    catalog: TvCatalog,
    state: CatalogBrowseState,
    onQueue: () -> Unit,
    onMorevna: () -> Unit,
    onAnime: (Media) -> Unit,
) {
    val request = state.query
    val result = state.result?.takeIf { it.first == request }?.second
    val grid = rememberLazyGridState()
    val searchFocus = remember { FocusRequester() }
    val selectedFocus = remember { FocusRequester() }
    var searchOpen by remember { mutableStateOf(false) }
    var draft by remember { mutableStateOf(request.term) }
    var failure by remember(request) { mutableStateOf(false) }
    var retry by remember { mutableIntStateOf(0) }

    LaunchedEffect(request, retry) {
        if (result != null) return@LaunchedEffect
        failure = false
        try {
            state.result = request to catalog.browse(request.sort, request.term, request.page)
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            failure = true
        }
    }
    LaunchedEffect(searchOpen) {
        if (searchOpen) return@LaunchedEffect
        val index = result?.items?.indexOfFirst { it.id == state.selectedId } ?: -1
        if (index >= 0) {
            grid.scrollToItem(index + 3)
            withFrameNanos { }
            runCatching { selectedFocus.requestFocus() }.onFailure { searchFocus.requestFocus() }
        } else searchFocus.requestFocus()
    }
    if (searchOpen) {
        CatalogSearch(
            draft, { draft = it.take(100) },
            onBack = { searchOpen = false },
            onSubmit = {
                state.selectedId = null
                state.query = request.copy(term = draft.trim(), page = 1)
                searchOpen = false
            },
        )
        return
    }
    LaunchedEffect(request, searchOpen) {
        if (state.selectedId == null) {
            grid.scrollToItem(0)
            withFrameNanos { }
            searchFocus.requestFocus()
        }
    }

    LazyVerticalGrid(
        columns = GridCells.Adaptive(145.dp),
        modifier = Modifier.fillMaxSize(),
        state = grid,
        contentPadding = screenPadding,
        horizontalArrangement = Arrangement.spacedBy(14.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        item(span = { GridItemSpan(maxLineSpan) }) {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                Text("Anilili Hebrew TV", style = MaterialTheme.typography.headlineLarge)
                Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    TvButton("Search", Modifier.focusRequester(searchFocus)) { searchOpen = true }
                    TvButton("Episode queue", onClick = onQueue)
                }
            }
        }
        item(span = { GridItemSpan(maxLineSpan) }) {
            if (request.term.isBlank()) {
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(14.dp)) {
                    TvButton("Watch Morevna", onClick = onMorevna)
                    Text("Open-source anime • Play in this app with Hebrew subtitles", style = MaterialTheme.typography.bodyLarge)
                }
            } else {
                TvButton("Clear search") {
                    draft = ""
                    state.selectedId = null
                    state.query = CatalogQuery(request.sort)
                }
            }
        }
        item(span = { GridItemSpan(maxLineSpan) }) {
            Column(verticalArrangement = Arrangement.spacedBy(7.dp)) {
                if (request.term.isBlank()) {
                    Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        CatalogSort.entries.forEach { sort ->
                            TvButton(sort.title, enabled = sort != request.sort) {
                                state.selectedId = null
                                state.query = CatalogQuery(sort)
                            }
                        }
                    }
                }
                val heading = if (request.term.isBlank()) "${request.sort.title} anime" else "Results for “${request.term}”"
                Text(heading, style = MaterialTheme.typography.titleLarge, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
        }
        if (result == null) {
            item(span = { GridItemSpan(maxLineSpan) }) {
                Column {
                    Text(if (failure) "AniList is unavailable. Check the connection and retry." else "Loading anime…")
                    if (failure) TvButton("Retry catalog") { retry++ }
                }
            }
        } else {
            val titles = result.items.distinctBy(Media::id)
            if (titles.isEmpty()) item(span = { GridItemSpan(maxLineSpan) }) { Text("No titles found.") }
            items(titles, key = { it.id }) { media ->
                CatalogCard(media, if (media.id == state.selectedId) Modifier.focusRequester(selectedFocus) else Modifier) {
                    state.selectedId = media.id
                    onAnime(media)
                }
            }
            if (request.page > 1 || result.hasNextPage) {
                item(span = { GridItemSpan(maxLineSpan) }) {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                        TvButton("Previous page", enabled = request.page > 1) {
                            state.selectedId = null
                            state.query = request.copy(page = request.page - 1)
                        }
                        Text("Page ${request.page}")
                        TvButton("Next page", enabled = result.hasNextPage) {
                            state.selectedId = null
                            state.query = request.copy(page = request.page + 1)
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun CatalogSearch(draft: String, onChange: (String) -> Unit, onBack: () -> Unit, onSubmit: () -> Unit) {
    BackHandler(onBack = onBack)
    val backFocus = remember { FocusRequester() }
    LaunchedEffect(Unit) { backFocus.requestFocus() }
    Column(Modifier.fillMaxSize().padding(screenPadding), verticalArrangement = Arrangement.spacedBy(14.dp)) {
        TvButton("Back", Modifier.focusRequester(backFocus), onClick = onBack)
        Text("Search anime", style = MaterialTheme.typography.headlineLarge)
        TvNativeTextField(
            draft, onChange, "Anime title", Modifier.width(500.dp),
            imeAction = EditorInfo.IME_ACTION_SEARCH,
            onImeAction = { if (draft.isNotBlank()) onSubmit() },
        )
        TvButton("Show results", enabled = draft.isNotBlank(), onClick = onSubmit)
    }
}

@Composable
private fun CatalogCard(media: Media, modifier: Modifier, onClick: () -> Unit) {
    var focused by remember { mutableStateOf(false) }
    val shape = RoundedCornerShape(12.dp)
    Surface(
        onClick = onClick, shape = shape,
        modifier = modifier.onFocusChanged { focused = it.isFocused }.border(
            2.dp, if (focused) MaterialTheme.colorScheme.primary else Color.Transparent, shape,
        ),
        color = if (focused) MaterialTheme.colorScheme.secondaryContainer else MaterialTheme.colorScheme.surfaceVariant,
    ) {
        Column {
            CatalogImage(media.coverImage.large ?: media.coverImage.best, Modifier.fillMaxWidth().aspectRatio(.83f))
            Text(
                media.title.preferred, Modifier.fillMaxWidth().height(54.dp).padding(horizontal = 10.dp, vertical = 6.dp),
                style = MaterialTheme.typography.titleSmall, maxLines = 2, overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

@Composable
private fun CatalogImage(url: String?, modifier: Modifier) {
    Box(modifier) {
        AsyncImage(model = url, contentDescription = null, modifier = Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
    }
}

@Composable
internal fun CatalogAnimeScreen(
    catalog: TvCatalog,
    listing: Media,
    state: CatalogDetailState,
    queued: List<TvEpisode>,
    onPlay: (TvEpisode) -> Unit,
    onAdd: (CatalogSelection) -> Unit,
    onBack: () -> Unit,
) {
    val seasons = state.seasons
    val selectedSeason = state.selectedSeason
    var media by remember(listing.id) { mutableStateOf<Media?>(null) }
    var seriesStarted by remember(listing.id) { mutableStateOf(false) }
    val episodePage = state.episodePage
    var failure by remember { mutableStateOf(false) }
    var retry by remember { mutableIntStateOf(0) }
    val initial = remember { FocusRequester() }
    val episodePicker = remember { FocusRequester() }
    var returnToEpisode by remember { mutableStateOf(false) }

    LaunchedEffect(selectedSeason, retry) {
        failure = false
        media = null
        runCatalogRequest(onFailure = { failure = true }) { media = catalog.detail(selectedSeason) }
    }
    val rootLoaded = media?.id == listing.id
    LaunchedEffect(rootLoaded || seriesStarted) {
        if (!rootLoaded) return@LaunchedEffect
        val root = media ?: return@LaunchedEffect
        seriesStarted = true
        catalog.seasons(root) { state.seasons = it }
    }
    BackHandler {
        if (state.chosen != null) {
            returnToEpisode = true
            state.chosen = null
        } else onBack()
    }
    val selectedMedia = media ?: seasons.firstOrNull { it.id == selectedSeason } ?: listing
    val names = remember(seasons) { seasonLabels(seasons) { null } }
    val seasonNo = remember(seasons, selectedSeason) {
        val index = seasons.indexOfFirst { it.id == selectedSeason }
        seasonNumbers(seasons).getOrNull(index) ?: 1
    }
    val episodes = remember(media) { media?.catalogEpisodes().orEmpty() }
    val selection = state.chosen
    val identity = state.chosenIdentity
    if (selection != null && identity != null) {
        val title = "${selectedMedia.title.preferred} • Episode ${selection.number}"
        CatalogEpisodeScreen(
            title, selection, media?.officialServices().orEmpty(),
            queued.filter { it.key == identity },
            onAdd = { onAdd(CatalogSelection(title, identity)) },
            onPlay = onPlay,
            onBack = { returnToEpisode = true; state.chosen = null },
        )
        return
    }
    LaunchedEffect(Unit) {
        if (returnToEpisode) {
            runCatching { episodePicker.requestFocus() }.onFailure { initial.requestFocus() }
        } else initial.requestFocus()
        returnToEpisode = false
    }
    LazyColumn(Modifier.fillMaxSize(), contentPadding = screenPadding, verticalArrangement = Arrangement.spacedBy(14.dp)) {
        item { TvButton("Back", Modifier.focusRequester(initial), onClick = onBack) }
        item {
            Row(horizontalArrangement = Arrangement.spacedBy(23.dp)) {
                CatalogImage(selectedMedia.coverImage.large ?: selectedMedia.coverImage.best, Modifier.width(150.dp).height(190.dp))
                Column(verticalArrangement = Arrangement.spacedBy(9.dp)) {
                    Text(selectedMedia.title.preferred, style = MaterialTheme.typography.headlineLarge, maxLines = 2, overflow = TextOverflow.Ellipsis)
                    val meta = listOfNotNull(selectedMedia.seasonYear?.toString(), selectedMedia.episodes?.let { "$it episodes" })
                    if (meta.isNotEmpty()) Text(meta.joinToString(" • "), style = MaterialTheme.typography.titleMedium)
                    selectedMedia.description?.let {
                        Text(it.replace(Regex("<[^>]*>"), ""), maxLines = 4, overflow = TextOverflow.Ellipsis)
                    }
                }
            }
        }
        if (selectedMedia.format in setOf("TV", "TV_SHORT", "ONA") || seasons.size > 1) {
            item {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("Seasons", style = MaterialTheme.typography.titleLarge)
                    LazyRow(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        items(seasons, key = Media::id) { season ->
                            val name = names.getValue(season.id)
                            TvButton(if (season.id == selectedSeason) "$name • Selected" else name) {
                                if (season.id != selectedSeason) {
                                    state.selectedSeason = season.id
                                    state.episodePage = 0
                                }
                            }
                        }
                    }
                }
            }
        }
        item { Text("Episodes", style = MaterialTheme.typography.titleLarge) }
        if (media == null) {
            item {
                if (failure) TvButton("Retry episodes") { retry++ }
                else Text("Loading episodes…")
            }
        } else if (episodes.isEmpty()) {
            item { Text("Episode listings are unavailable for this title.") }
        } else {
            val start = episodePage * EPISODES_PER_PAGE
            val visible = episodes.drop(start).take(EPISODES_PER_PAGE)
            if (episodes.size > EPISODES_PER_PAGE) item {
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically) {
                    TvButton("Earlier episodes", enabled = episodePage > 0) { state.episodePage-- }
                    Text("Episodes ${start + 1}–${start + visible.size}")
                    TvButton("Later episodes", enabled = start + visible.size < episodes.size) { state.episodePage++ }
                }
            }
            items(visible.chunked(6)) { row ->
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    row.forEach { episode ->
                        TvButton(
                            "Episode ${episode.number}",
                            if (episode == visible.first()) Modifier.focusRequester(episodePicker) else Modifier,
                        ) {
                            state.chosenIdentity = EpisodeKey(selectedSeason, seasonNo, episode.number)
                            state.chosen = episode
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun CatalogEpisodeScreen(
    title: String,
    episode: CatalogEpisode,
    services: List<OfficialLink>,
    queued: List<TvEpisode>,
    onAdd: () -> Unit,
    onPlay: (TvEpisode) -> Unit,
    onBack: () -> Unit,
) {
    val context = LocalContext.current
    var error by remember { mutableStateOf<String?>(null) }
    val initial = remember { FocusRequester() }
    LaunchedEffect(Unit) { initial.requestFocus() }
    LazyColumn(Modifier.fillMaxSize(), contentPadding = screenPadding, verticalArrangement = Arrangement.spacedBy(14.dp)) {
        item { TvButton("Back", Modifier.focusRequester(initial), onClick = onBack) }
        item { Text(title, style = MaterialTheme.typography.headlineLarge) }
        if (episode.title.isNotBlank()) item { Text(episode.title, style = MaterialTheme.typography.titleLarge) }
        items(queued, key = { it.id }) { video ->
            TvButton("Play saved video • ${video.title}") { onPlay(video) }
        }
        item { TvButton("Add authorized video", onClick = onAdd) }
        val episodeLinks = episode.official
        val links = (episodeLinks + services).distinctBy { it.provider }
        if (links.isEmpty()) {
            item { Text("No official streaming link is listed for this episode.") }
        } else {
            item { Text("Provider playback uses the provider’s app or site and its own subtitles.") }
        }
        items(links, key = { it.provider }) { link ->
            TvButton(if (link in episodeLinks) "Open episode on ${link.provider}" else "Open series on ${link.provider}") {
                error = openCatalogLink(context, link.url)
            }
        }
        error?.let { message -> item { Text(message) } }
    }
}

@Composable
internal fun MorevnaScreen(onPlay: (TvEpisode) -> Unit, onBack: () -> Unit) {
    val context = LocalContext.current
    val titles = remember(context) { morevnaEpisodes(context) }
    val initial = remember { FocusRequester() }
    var error by remember { mutableStateOf<String?>(null) }
    BackHandler(onBack = onBack)
    LaunchedEffect(Unit) { initial.requestFocus() }
    LazyColumn(Modifier.fillMaxSize(), contentPadding = screenPadding, verticalArrangement = Arrangement.spacedBy(15.dp)) {
        item { TvButton("Back", Modifier.focusRequester(initial), onClick = onBack) }
        item {
            Row(horizontalArrangement = Arrangement.spacedBy(22.dp), verticalAlignment = Alignment.CenterVertically) {
                CatalogImage(MOREVNA_POSTER, Modifier.width(225.dp).height(135.dp))
                Column(verticalArrangement = Arrangement.spacedBy(9.dp)) {
                    Text("Morevna", style = MaterialTheme.typography.headlineLarge)
                    Text("An open-source sci-fi anime by Morevna Project", style = MaterialTheme.typography.titleMedium)
                    Text("English subtitles • Free on-device Hebrew translation")
                }
            }
        }
        item { Text("Episodes", style = MaterialTheme.typography.titleLarge) }
        items(titles, key = { it.id }) { video ->
            TvButton("Play ${video.title.substringAfter("• ")}") { onPlay(video) }
        }
        item {
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                TvButton("Morevna Project") { error = openCatalogLink(context, MOREVNA_CREATOR) }
                TvButton("CC BY-SA 4.0") { error = openCatalogLink(context, MOREVNA_LICENSE) }
            }
        }
        error?.let { message -> item { Text(message) } }
    }
}

private fun openCatalogLink(context: android.content.Context, url: String): String? =
    try {
        context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)).addCategory(Intent.CATEGORY_BROWSABLE))
        null
    } catch (_: ActivityNotFoundException) {
        "There is no compatible provider app or web browser on this TV."
    }

private suspend fun runCatalogRequest(onFailure: () -> Unit, action: suspend () -> Unit) {
    try {
        action()
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (_: Exception) {
        onFailure()
    }
}
