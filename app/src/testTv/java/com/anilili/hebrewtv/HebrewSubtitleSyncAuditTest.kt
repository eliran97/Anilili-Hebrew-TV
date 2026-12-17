package com.anilili.hebrewtv

import java.io.File
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class HebrewSubtitleSyncAuditTest {
    private val original by lazy { parseSubtitle(File("src/tv/res/raw/morevna_ep3_en.srt").readText()) }
    private val pack by lazy {
        val row = File("src/tv/assets/subtitle-packs/morevna-ep3-v1.ahtvpack").readLines()[1]
        parsePackEpisode(row, allowDemo = true)
    }

    @Test fun licensedEpisodePreservesEveryCueAfterOffsetAndDrift() {
        val retimed = original.lines.map {
            it.copy(start = 7_431 + it.start * 1_003 / 1_000, end = 7_431 + it.end * 1_003 / 1_000)
        }
        val result = requireNotNull(alignSubtitles(retimed, pack.pairs))
        assertTrue(result.exact)
        assertEquals(59, retimed.size)
        assertEquals(pack.pairs.map(SubtitlePair::hebrew), result.translations)
        val written = parseSubtitle(writeHebrewVtt(SubtitleDocument(retimed), result.translations.map(::requireNotNull)))
        assertEquals(retimed.map { it.start to it.end }, written.lines.map { it.start to it.end })
    }

    @Test fun licensedEpisodeHandlesADifferentIntroductionAndCueBoundaries() = runBlocking {
        val retimed = original.lines.drop(3).map {
            it.copy(start = 5_000 + it.start * 1_006 / 1_000, end = 5_000 + it.end * 1_006 / 1_000)
        }
        val split = retimed[5]
        val splitAt = (split.start + split.end) / 2
        val merged = retimed[13].copy(end = retimed[14].end, text = "${retimed[13].text} ${retimed[14].text}")
        val current = listOf(TimedLine(700, 3_000, "Tonight on the station's anniversary broadcast.")) +
            retimed.take(5) + listOf(
                split.copy(end = splitAt, text = "And I am the owner"),
                split.copy(start = splitAt, text = "of this mansion."),
            ) + retimed.subList(6, 13) + merged + retimed.drop(15)
        val result = requireNotNull(alignSubtitles(current, pack.pairs))
        assertFalse(result.exact)
        assertNull(result.translations.first())
        assertEquals(pack.pairs[8].hebrew, result.translations.subList(6, 8).joinToString(" "))
        assertEquals(pack.pairs.subList(16, 18).joinToString("\n") { it.hebrew }, result.translations[15])
        val texts = current.map(TimedLine::text)
        assertNull(completeHebrewCues(texts, result.translations, false) { error("Model must stay idle") })
        val complete = requireNotNull(completeHebrewCues(texts, result.translations, true) { missing ->
            assertEquals(listOf(current.first().text), missing)
            listOf("הערב, במשדר לציון יום השנה של התחנה.")
        })
        val written = parseSubtitle(writeHebrewVtt(SubtitleDocument(current), complete))
        assertEquals(current.map { it.start to it.end }, written.lines.map { it.start to it.end })
    }

    @Test fun licensedEpisodeRejectsAnIncompatibleSceneOrder() {
        val reversed = original.lines.zip(original.lines.reversed()).map { (time, dialogue) ->
            time.copy(text = dialogue.text)
        }
        assertNull(alignSubtitles(reversed, pack.pairs))
    }

    @Test fun fuzzyMatchingDoesNotReuseHebrewWhenNegationOrQuantityChanges() {
        val examples = listOf(
            "Please open the door when the morning bell rings." to
                "Please do not open the door when the morning bell rings.",
            "You can bring the keys to the office in the morning." to
                "You can't bring the keys to the office in the morning.",
            "Please bring 12 chairs to the hall before the ceremony." to
                "Please bring 20 chairs to the hall before the ceremony.",
            "Put the two spare cards on the table by the window." to
                "Put the three spare cards on the table by the window.",
        )
        examples.forEach { (stored, changed) ->
            val cues = original.lines.toMutableList().apply { this[19] = this[19].copy(text = changed) }
            val pairs = pack.pairs.toMutableList().apply { this[19] = SubtitlePair(stored, "תרגום לגרסה הקודמת") }
            val result = alignSubtitles(cues, pairs)
            assertNotNull("The surrounding episode should still match", result)
            assertNull(result!!.translations[19])
            assertEquals(pack.pairs[20].hebrew, result.translations[20])
        }
    }

    @Test fun aHebrewTrackRepairsEnglishOnlyPackEntriesAndKeepsSymbols() = runBlocking {
        val source = listOf("Keep this line.", "The light is still on.", "♪", "42")
        val matched = listOf("השאר את השורה הזאת.", "The light is still on.", null, null)
        val complete = completeHebrewCues(source, matched, true) { missing ->
            assertEquals(listOf(source[1]), missing)
            listOf("האור עדיין דולק.")
        }
        assertEquals(listOf("השאר את השורה הזאת.", "האור עדיין דולק.", "♪", "42"), complete)
    }

    @Test fun anEnglishModelResultDoesNotCreateAHebrewTrack() {
        assertThrows(TranslationProblem::class.java) {
            runBlocking {
                completeHebrewCues(listOf("Keep the gate closed."), null, true) { it }
            }
        }
    }
}
