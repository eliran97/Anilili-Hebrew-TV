package com.anilili.hebrewtv

import android.content.Context
import android.net.Uri
import android.util.LruCache
import com.anilili.R
import com.anilili.data.SERIES_AIRING_ORDER
import com.anilili.data.model.Media
import com.anilili.data.model.MediaPage
import com.anilili.data.remote.AniListClient
import com.anilili.data.seasonNeighbors
import kotlinx.coroutines.CancellationException
import kotlinx.serialization.json.Json
import okhttp3.OkHttpClient
import java.util.concurrent.TimeUnit

internal enum class CatalogSort(val title: String, val aniListSort: String) {
    TRENDING("Trending", "TRENDING_DESC"),
    POPULAR("Popular", "POPULARITY_DESC"),
    TOP_RATED("Top rated", "SCORE_DESC"),
}

internal class TvCatalog {
    private val api = AniListClient(
        OkHttpClient.Builder().callTimeout(15, TimeUnit.SECONDS).build(),
        Json { ignoreUnknownKeys = true; coerceInputValues = true },
    )
    private val details = LruCache<Int, Media>(16)

    suspend fun browse(sort: CatalogSort, term: String, page: Int): MediaPage =
        if (term.isBlank()) api.collection(sort.aniListSort, page = page, perPage = 24, hideAdult = true)
        else api.search(term, page = page, perPage = 24, hideAdult = true)

    suspend fun detail(id: Int): Media = details[id] ?: requireNotNull(
        api.animeInfo(id, includeOfficialLinks = true)?.takeUnless(Media::isAdult),
    ) { "The title is no longer available." }.also { details.put(id, it) }

    /**
     * Resolve the direct prequel/sequel chain on demand. Show immediate choices first and
     * keep walking through recaps without presenting them as numbered TV seasons.
     */
    suspend fun seasons(root: Media, update: (List<Media>) -> Unit) {
        if (root.format !in SERIES_FORMATS) {
            update(listOf(root))
            return
        }
        val found = linkedMapOf(root.id to root)
        val queue = ArrayDeque<Media>()
        fun addNeighbors(media: Media) {
            media.seasonNeighbors().filterNot(Media::isAdult).forEach { neighbor ->
                if (found.size < 16 && found.putIfAbsent(neighbor.id, neighbor) == null) queue.add(neighbor)
            }
        }
        fun publish() {
            update(found.values.filter { it.id == root.id || it.format in SERIES_FORMATS }.sortedWith(SERIES_AIRING_ORDER))
        }
        addNeighbors(root)
        publish()
        while (queue.isNotEmpty()) {
            val next = queue.removeFirst()
            val full = try {
                detail(next.id)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                continue
            }
            found[full.id] = full
            addNeighbors(full)
            publish()
        }
    }
}

private val SERIES_FORMATS = setOf("TV", "TV_SHORT", "ONA")
private val episodePrefix = Regex("""^Episode\s+(\d+)\b(?!\.\d)(?:\s*[-–:]\s*(.*))?""", RegexOption.IGNORE_CASE)

internal data class OfficialLink(val provider: String, val url: String)
internal data class CatalogEpisode(val number: Int, val title: String, val official: List<OfficialLink>)
internal data class CatalogSelection(val title: String, val identity: EpisodeKey)

internal fun officialStreamingLink(raw: String?): OfficialLink? {
    val url = raw?.let(::validHttps) ?: return null
    if (url.port != 443) return null
    val provider = when (url.host) {
        "crunchyroll.com", "www.crunchyroll.com" -> "Crunchyroll"
        "netflix.com", "www.netflix.com" -> "Netflix"
        "hidive.com", "www.hidive.com" -> "HIDIVE"
        "hulu.com", "www.hulu.com" -> "Hulu"
        "disneyplus.com", "www.disneyplus.com" -> "Disney+"
        "primevideo.com", "www.primevideo.com" -> "Prime Video"
        "tubitv.com", "www.tubitv.com" -> "Tubi"
        "pluto.tv", "www.pluto.tv" -> "Pluto TV"
        "retrocrush.tv", "www.retrocrush.tv" -> "RetroCrush"
        "bilibili.tv", "www.bilibili.tv" -> "Bilibili"
        "iq.com", "www.iq.com" -> "iQIYI"
        else -> return null
    }
    return OfficialLink(provider, url.toString())
}

internal fun Media.officialServices(): List<OfficialLink> =
    externalLinks.filter { it.type == "STREAMING" }.mapNotNull { officialStreamingLink(it.url) }.distinctBy { it.provider }

internal fun Media.catalogEpisodes(): List<CatalogEpisode> {
    val sources = streamingEpisodes.mapNotNull { entry ->
        val match = entry.title?.let(episodePrefix::find) ?: return@mapNotNull null
        val number = match.groupValues[1].toIntOrNull()?.takeIf { it in 1..5_000 } ?: return@mapNotNull null
        Triple(number, match.groupValues[2], officialStreamingLink(entry.url))
    }.groupBy { it.first }
    val knownCount = when (status) {
        "NOT_YET_RELEASED" -> 0
        "RELEASING" -> nextAiringEpisode?.episode?.minus(1) ?: sources.keys.maxOrNull()
        else -> episodes ?: if (format == "MOVIE") 1 else null
    }
    val count = (knownCount ?: sources.keys.maxOrNull() ?: 0).coerceIn(0, 5_000)
    return (1..count).map { number ->
        val options = sources[number].orEmpty()
        CatalogEpisode(
            number = number,
            title = options.firstNotNullOfOrNull { it.second.takeIf(String::isNotBlank) }.orEmpty(),
            official = options.mapNotNull { it.third }.distinctBy { it.provider },
        )
    }
}

internal const val MOREVNA_POSTER = "https://archive.org/services/img/morevna-ep3"
internal const val MOREVNA_CREATOR = "https://morevnaproject.org/anime/"
internal const val MOREVNA_LICENSE = "https://creativecommons.org/licenses/by-sa/4.0/"

internal fun morevnaEpisodes(context: Context): List<TvEpisode> {
    val resources = "android.resource://${context.packageName}/"
    return listOf(
        TvEpisode(
            "morevna-3", "Morevna • Episode 3",
            Uri.parse("https://archive.org/download/morevna-ep3/morevna-3.0.2-en.mp4"),
            Uri.parse(resources + R.raw.morevna_ep3_en), SubtitleFormat.SRT,
            EpisodeKey(0, 1, 3), "morevna-3.0.2-en",
        ),
        TvEpisode(
            "morevna-4", "Morevna • Episode 4",
            Uri.parse("https://archive.org/download/morevna-ep4/ep04-v24.blend.mp4"),
            Uri.parse(resources + R.raw.morevna_ep4_en), SubtitleFormat.SRT, videoVersion = "morevna-4.0.1",
        ),
    )
}
