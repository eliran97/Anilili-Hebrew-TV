package com.anilili.hebrewtv

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class HebrewSubtitlesTest {
    @Test fun srtPreservesMillisecondTimingAndUnicode() {
        val source = "\uFEFF1\r\n00:00:01,047 --> 00:00:03,056\r\n<i>Hello!</i>\r\n\r\n" +
            "2\r\n00:00:02,111 --> 00:00:04,002\r\nWait &amp; see."
        val document = parseSubtitle(source)
        val hebrew = writeHebrewVtt(document, listOf("12 שלום <שם>!", "Wait & see."))
        assertTrue("00:00:01.047 --> 00:00:03.056" in hebrew)
        assertTrue("00:00:02.111 --> 00:00:04.002" in hebrew)
        assertTrue("\u200f\u2067" + "12 שלום &lt;שם&gt;!" + "\u2069" in hebrew)
        assertFalse("\u200fWait" in hebrew)
        assertEquals("Wait & see.", document.lines[1].text)
    }

    @Test fun vttCueIdsCommentsOverlapsAndTimeMap() {
        val source = """
            WEBVTT
            X-TIMESTAMP-MAP=LOCAL:00:00:00.000,MPEGTS:90000

            NOTE do not translate
            00:01.000 --> 00:01.999
            Skip me.

            speaker-1
            00:01.123 --> 00:03.456 align:start
            <v Ana>Wait for me.

            00:02.789 --> 00:04.321
            We have time.
        """.trimIndent()
        val document = parseSubtitle(source)
        assertEquals(listOf(1123L to 3456L, 2789L to 4321L), document.lines.map { it.start to it.end })
        assertEquals("Wait for me.", document.lines[0].text)
        val vtt = writeHebrewVtt(document, listOf("חכי לי.", "יש לנו זמן."))
        assertTrue(vtt.startsWith("WEBVTT\nX-TIMESTAMP-MAP="))
    }

    @Test fun assPreservesCentisecondsAndIgnoresVectorDrawing() {
        val source = """
            [Script Info]
            Title: Example
            [Events]
            Format: Layer, Start, End, Style, Text
            Dialogue: 0,0:00:01.14,0:00:02.99,Default,{\i1}Look,\Nover there!
            Dialogue: 0,0:00:03.00,0:00:04.20,Default,{\p1}m 0 0 l 20 20
        """.trimIndent()
        assertEquals(listOf(TimedLine(1140, 2990, "Look,\nover there!")), parseSubtitle(source).lines)
    }

    @Test fun matchingFingerprintReusesTextWithNewCueTimes() {
        val stored = listOf(SubtitlePair("Wait for me.", "חכי לי."), SubtitlePair("Mind the gap.", "זהירות במרווח."))
        val current = listOf(TimedLine(10000, 11800, "Wait for me!"), TimedLine(14000, 15900, "Mind the gap"))
        val matched = alignSubtitles(current, stored)!!
        assertTrue(matched.exact)
        assertEquals(listOf("חכי לי.", "זהירות במרווח."), matched.translations)
        assertTrue("00:00:14.000 --> 00:00:15.900" in writeHebrewVtt(SubtitleDocument(current), matched.translations.map(::requireNotNull)))
    }

    @Test fun contextualAlignmentHandlesSplitMergeAndGradualTimingDrift() {
        val stored = listOf(
            SubtitlePair("The lookout found our lost compass.", "התצפיתנית מצאה את המצפן שאיבדנו."),
            SubtitlePair("Wait for me near the gate.", "חכי לי ליד השער."),
            SubtitlePair("The storm is coming.", "הסערה מתקרבת."),
            SubtitlePair("Everyone must get inside.", "כולם חייבים להיכנס."),
            SubtitlePair("We have plenty of time to catch the train.", "יש לנו מספיק זמן לתפוס את הרכבת."),
            SubtitlePair("You can meet me tomorrow morning by the station.", "אפשר להיפגש מחר בבוקר בתחנה."),
        )
        val current = listOf(
            "The lookout found our lost compass", "Wait for me", "near the gate",
            "The storm is coming. Everyone must get inside.",
            "We have plenty of time to catch the train.",
            "You can meet me tomorrow morning at the station.",
        ).mapIndexed { i, line -> TimedLine(15_000L + i * 2_137, 17_000L + i * 2_211, line) }
        val result = alignSubtitles(current, stored)
        assertNotNull(result)
        assertFalse(result!!.exact)
        assertEquals("חכי לי ליד השער.", result.translations.subList(1, 3).joinToString(" "))
        assertEquals("הסערה מתקרבת.\nכולם חייבים להיכנס.", result.translations[3])
    }

    @Test fun differentEpisodeIsRejected() {
        val stored = listOf(
            SubtitlePair("The river rises in the morning.", "הנהר עולה בבוקר."),
            SubtitlePair("This is where the road turns.", "כאן הכביש מתעקל."),
            SubtitlePair("The north gate is open.", "השער הצפוני פתוח."),
        )
        val current = listOf(
            "The river rises in the morning.", "I left your book in the car.", "When does the game begin?",
        ).mapIndexed { index, text -> TimedLine(index * 1000L, index * 1000L + 500, text) }
        assertNull(alignSubtitles(current, stored))
    }

    @Test fun cacheKeyAndEpisodeIdentityAreStable() {
        val one = "English text".encodeToByteArray()
        assertEquals(translationCacheKey(one), translationCacheKey(one.copyOf()))
        assertNotEquals(translationCacheKey(one), translationCacheKey(one, "library-v2"))
        assertNotEquals(translationCacheKey(one), translationCacheKey("Different timing".encodeToByteArray()))
        assertEquals(EpisodeKey(1234, 2, 17), identifyEpisode("anilist-1234_S02E17.vtt"))
        assertNull(identifyEpisode("Show S02E17.vtt"))
    }

    @Test fun firstPartyDemoDoesNotClaimAnAniListId() {
        val json = """{"anilistId":0,"season":1,"episode":1,"title":"Demo","cues":[{"startMs":100,"endMs":250,"en":"Hello","he":"שלום"}]}"""
        assertEquals(0, parsePackEpisode(json, allowDemo = true).key.anilistId)
        assertTrue(runCatching { parsePackEpisode(json) }.isFailure)
    }
}
