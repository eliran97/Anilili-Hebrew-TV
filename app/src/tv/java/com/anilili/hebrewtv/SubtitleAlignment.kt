package com.anilili.hebrewtv

import java.security.MessageDigest
import java.text.Normalizer
import java.util.Locale
import kotlin.math.abs
import kotlin.math.roundToInt

internal data class SubtitlePair(val english: String, val hebrew: String)
internal data class Alignment(val translations: List<String?>, val confidence: Double, val exact: Boolean)

private val separators = Regex("[^\\p{L}\\p{N}]+")
internal fun dialogueKey(text: String): String = Normalizer.normalize(text, Normalizer.Form.NFKC)
    .lowercase(Locale.ROOT).replace(separators, " ").trim()

internal fun dialogueFingerprint(text: List<String>): String {
    val hash = MessageDigest.getInstance("SHA-256")
    text.forEach { line -> hash.update(dialogueKey(line).encodeToByteArray()); hash.update(0.toByte()) }
    return hash.digest().joinToString("") { "%02x".format(it) }
}

private const val BAND = 42
private const val WIDTH = 2 * BAND + 1
private const val MISSING = 1.0e9f
private const val GAP = 0.56f
private const val MIN_LINE_SIMILARITY = .82f

private val meaningMarkers = Regex(
    """\b(?:(?:ain|aren|can|couldn|didn|doesn|don|hadn|hasn|haven|isn|mightn|mustn|needn|shan|shouldn|wasn|weren|won|wouldn) t|""" +
        """cannot|no|not|never|neither|nor|none|nothing|nobody|nowhere|without|only|except|unless|""" +
        """zero|one|two|three|four|five|six|seven|eight|nine|ten|eleven|twelve|thirteen|fourteen|fifteen|sixteen|seventeen|eighteen|nineteen|""" +
        """twenty|thirty|forty|fifty|sixty|seventy|eighty|ninety|hundred|thousand|million|billion|\p{Nd}+)\b""",
)

/**
 * Aligns dialogue order rather than time. Once matched, cue boundaries always come from the
 * playback source. Unique exact anchors keep the bounded search on the correct scene.
 */
internal fun alignSubtitles(current: List<TimedLine>, stored: List<SubtitlePair>): Alignment? {
    if (current.isEmpty() || stored.isEmpty()) return null
    val a = current.map { dialogueKey(it.text) }
    val b = stored.map { dialogueKey(it.english) }
    if (a == b) return Alignment(stored.map(SubtitlePair::hebrew), 1.0, true)

    val anchors = anchors(a, b)
    if (anchors.isEmpty()) return null
    val guide = guide(a.size, b.size, anchors)
    val moves = ByteArray((a.size + 1) * WIDTH)
    val rows = Array(3) { FloatArray(WIDTH) }
    val plusA = a.zipWithNext { left, right -> "$left $right" }
    val plusB = b.zipWithNext { left, right -> "$left $right" }
    for (i in 0..a.size) {
        val row = rows[i % rows.size]
        row.fill(MISSING)
        val start = guide[i] - BAND
        for (j in maxOf(0, start)..minOf(b.size, start + WIDTH - 1)) {
            val col = j - start
            if (i == 0 && j == 0) {
                row[col] = 0f
                continue
            }
            var best = MISSING
            var move = 0
            fun offer(di: Int, dj: Int, add: Float, code: Int) {
                val oldI = i - di
                val oldJ = j - dj
                if (oldI < 0 || oldJ < 0) return
                val oldCol = oldJ - guide[oldI] + BAND
                if (oldCol !in 0 until WIDTH) return
                val cost = rows[oldI % rows.size][oldCol] + add
                if (cost < best) {
                    best = cost
                    move = code
                }
            }
            if (i > 0 && j > 0) {
                val left = a[i - 1]
                val right = b[j - 1]
                val nearExact = (i > 1 && j > 1 && a[i - 2] == b[j - 2] && a[i - 2].length >= 9) ||
                    (i < a.size && j < b.size && a[i] == b[j] && a[i].length >= 9)
                val score = if (left == right && left.length in 1..8 && nearExact) 1f else similarity(left, right)
                if (score >= MIN_LINE_SIMILARITY) offer(1, 1, 1f - score, 3)
                if (i > 1) {
                    val split = similarity(plusA[i - 2], right)
                    if (split >= .88f) offer(2, 1, 1.12f - split, 4)
                }
                if (j > 1) {
                    val merged = similarity(left, plusB[j - 2])
                    if (merged >= .88f) offer(1, 2, 1.12f - merged, 5)
                }
            }
            offer(1, 0, GAP, 1)
            offer(0, 1, GAP, 2)
            row[col] = best
            moves[i * WIDTH + col] = move.toByte()
        }
    }

    val translations = MutableList<String?>(a.size) { null }
    var i = a.size
    var j = b.size
    var weight = 0
    var matched = 0
    var strong = 0
    while (i > 0 || j > 0) {
        val col = j - guide[i] + BAND
        if (col !in 0 until WIDTH) return null
        when (moves[i * WIDTH + col].toInt()) {
            1 -> i--
            2 -> j--
            3 -> {
                i--
                j--
                translations[i] = stored[j].hebrew
                weight += a[i].length.coerceIn(3, 64)
                matched++
                if (a[i].length >= 9) strong++
            }
            4 -> {
                i -= 2
                j--
                val parts = splitHebrew(stored[j].hebrew, a[i].length, a[i + 1].length)
                translations[i] = parts.first
                translations[i + 1] = parts.second
                weight += a[i].length.coerceIn(3, 64) + a[i + 1].length.coerceIn(3, 64)
                matched += 2
                strong++
            }
            5 -> {
                i--
                j -= 2
                translations[i] = stored[j].hebrew + "\n" + stored[j + 1].hebrew
                weight += a[i].length.coerceIn(3, 64)
                matched++
                strong++
            }
            else -> return null
        }
    }
    val coverage = weight.toDouble() / a.sumOf { it.length.coerceIn(3, 64) }
    if (strong < 2 || coverage < .88 || matched.toDouble() / a.size < .80) return null
    return Alignment(translations, coverage, false)
}

private fun similarity(left: String, right: String): Float {
    if (left.length < 9 || right.length < 9) return 0f
    if (left == right) return 1f
    if (minOf(left.length, right.length).toFloat() / maxOf(left.length, right.length) < .65f) return 0f
    // Token overlap ignores minor wording and punctuation edits. Require local order as well.
    val a = left.split(' ')
    val b = right.split(' ')
    if (a.size < 3 || b.size < 3 || a.size > 100 || b.size > 100) return 0f
    val bSet = b.toHashSet()
    if (a.count(bSet::contains).toFloat() / a.size < .70f) return 0f
    val lcs = IntArray(b.size + 1)
    for (word in a) {
        var diagonal = 0
        for (j in b.indices) {
            val above = lcs[j + 1]
            lcs[j + 1] = if (word == b[j]) diagonal + 1 else maxOf(lcs[j], above)
            diagonal = above
        }
    }
    val score = 2f * lcs.last() / (a.size + b.size)
    // High word overlap can still reverse an instruction or change a quantity.
    if (score >= MIN_LINE_SIMILARITY &&
        meaningMarkers.findAll(left).map { it.value }.toList() != meaningMarkers.findAll(right).map { it.value }.toList()
    ) return 0f
    return score
}

private fun anchors(a: List<String>, b: List<String>): List<Pair<Int, Int>> {
    fun unique(lines: List<String>): Map<String, Int> {
        val index = HashMap<String, Int>()
        lines.forEachIndexed { i, line -> if (line.length >= 12) index.merge(line, i) { _, _ -> -1 } }
        return index
    }
    val aIndex = unique(a)
    val bIndex = unique(b)
    val matches = a.mapIndexedNotNull { i, line ->
        val j = bIndex[line] ?: return@mapIndexedNotNull null
        (i to j).takeIf { aIndex[line] == i && j >= 0 }
    }
    if (matches.isEmpty()) return emptyList()
    val tails = IntArray(matches.size)
    val previous = IntArray(matches.size) { -1 }
    var count = 0
    matches.forEachIndexed { index, (_, target) ->
        var low = 0
        var high = count
        while (low < high) {
            val middle = (low + high) / 2
            if (matches[tails[middle]].second < target) low = middle + 1 else high = middle
        }
        if (low > 0) previous[index] = tails[low - 1]
        tails[low] = index
        if (low == count) count++
    }
    val result = ArrayList<Pair<Int, Int>>(count)
    var index = tails[count - 1]
    while (index >= 0) {
        result.add(matches[index])
        index = previous[index]
    }
    return result.asReversed()
}

private fun guide(aSize: Int, bSize: Int, anchors: List<Pair<Int, Int>>): IntArray {
    val points = listOf(0 to 0) + anchors.map { (i, j) -> i + 1 to j + 1 }
        .filter { it.first < aSize } + listOf(aSize to bSize)
    var segment = 0
    return IntArray(aSize + 1) { index ->
        while (index > points[segment + 1].first) segment++
        val (start, startTarget) = points[segment]
        val (end, endTarget) = points[segment + 1]
        (startTarget + (endTarget - startTarget) * (index - start).toDouble() / (end - start)).roundToInt()
    }
}

private fun splitHebrew(text: String, first: Int, second: Int): Pair<String, String> {
    val lines = text.lines().filter(String::isNotBlank)
    if (lines.size == 2) return lines.first() to lines.last()
    val words = text.trim().split(Regex("\\s+"))
    if (words.size < 2) return text to text
    val cut = (words.size * first.toDouble() / (first + second).coerceAtLeast(1)).roundToInt()
        .coerceIn(1, words.lastIndex)
    return words.take(cut).joinToString(" ") to words.drop(cut).joinToString(" ")
}
