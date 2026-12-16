package com.anilili.hebrewtv

import com.anilili.data.model.Media
import com.anilili.data.model.MediaExternalLink
import com.anilili.data.model.NextAiringEpisode
import com.anilili.data.model.StreamingEpisode
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class TvCatalogTest {
    @Test fun onlyRecognizedHttpsProviderHostsAreAllowed() {
        assertEquals("Crunchyroll", officialStreamingLink("https://www.crunchyroll.com/watch/E1")?.provider)
        assertNull(officialStreamingLink("https://www.crunchyroll.com.example.com/watch/E1"))
        assertNull(officialStreamingLink("https://www.crunchyroll.com@other.example/watch/E1"))
        assertNull(officialStreamingLink("https://user@www.crunchyroll.com/watch/E1"))
        assertNull(officialStreamingLink("http://www.crunchyroll.com/watch/E1"))
        assertNull(officialStreamingLink("https://www.crunchyroll.com:8080/watch/E1"))
        assertNull(officialStreamingLink("https://unknown.example/watch/E1"))
    }

    @Test fun episodeLinksAreAttributedOnlyToTheirOwnEpisode() {
        val media = Media(
            id = 42, episodes = 3,
            streamingEpisodes = listOf(
                StreamingEpisode(title = "Episode 2 - Breakthrough", url = "https://www.crunchyroll.com/watch/E2"),
                StreamingEpisode(title = "Episode 2.5", url = "https://www.hulu.com/watch/SPECIAL"),
                StreamingEpisode(title = "Episode 3", url = "https://unknown.example/watch/E3"),
            ),
            externalLinks = listOf(
                MediaExternalLink("https://www.netflix.com/title/1", "STREAMING"),
                MediaExternalLink("https://www.hulu.com/watch/1", "INFO"),
            ),
        )
        val episodes = media.catalogEpisodes()
        assertEquals(listOf(1, 2, 3), episodes.map { it.number })
        assertEquals("Breakthrough", episodes[1].title)
        assertEquals(listOf("Crunchyroll"), episodes[1].official.map { it.provider })
        assertTrue(episodes[0].official.isEmpty())
        assertTrue(episodes[2].official.isEmpty())
        assertEquals(listOf("Netflix"), media.officialServices().map { it.provider })
    }

    @Test fun futureEpisodesDoNotAppearAsReleased() {
        val media = Media(id = 43, episodes = 12, status = "NOT_YET_RELEASED")
        assertTrue(media.catalogEpisodes().isEmpty())
        val airing = media.copy(status = "RELEASING", nextAiringEpisode = NextAiringEpisode(episode = 3))
        assertEquals(listOf(1, 2), airing.catalogEpisodes().map { it.number })
        assertEquals(1, Media(id = 44, format = "MOVIE").catalogEpisodes().size)
    }
}
