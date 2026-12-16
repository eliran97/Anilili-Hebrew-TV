package com.anilili.hebrewtv

import android.content.ContentValues
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import org.json.JSONObject
import java.io.BufferedReader
import java.io.InputStream
import java.io.Reader

internal data class EpisodeKey(val anilistId: Int, val season: Int, val episode: Int) {
    init { require(anilistId >= 0 && season in 1..100 && episode in 1..100_000) }
}

internal data class PackEpisode(
    val key: EpisodeKey,
    val videoVersion: String,
    val titles: String,
    val original: SubtitleDocument,
    val pairs: List<SubtitlePair>,
    val fingerprint: String,
    val revision: String,
)

internal class SubtitleLibrary(context: Context) : SQLiteOpenHelper(context, "hebrew-library.sqlite", null, 1) {
    override fun onCreate(db: SQLiteDatabase) {
        db.execSQL(
            """CREATE TABLE episodes (
                anilist_id INTEGER NOT NULL, season INTEGER NOT NULL, episode INTEGER NOT NULL,
                fingerprint TEXT NOT NULL, version TEXT NOT NULL, payload TEXT NOT NULL,
                PRIMARY KEY (anilist_id, season, episode, fingerprint, version)
            ) WITHOUT ROWID""",
        )
        db.execSQL("CREATE INDEX episodes_dialogue ON episodes (fingerprint, anilist_id, season, episode)")
    }

    override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) =
        error("Unsupported subtitle library schema change.")

    fun find(key: EpisodeKey, fingerprint: String, videoVersion: String): List<PackEpisode> {
        val prefix = arrayOf(key.anilistId.toString(), key.season.toString(), key.episode.toString())
        val where = "anilist_id=? AND season=? AND episode=?"
        return buildList {
            val db = readableDatabase
            val args = prefix + arrayOf(fingerprint, videoVersion)
            db.rawQuery(
                """SELECT payload FROM episodes WHERE $where
                    ORDER BY (fingerprint=?) DESC, (version=?) DESC, fingerprint, version LIMIT 8""",
                args,
            ).use { records ->
                while (records.moveToNext()) add(parsePackEpisode(records.getString(0), allowDemo = true))
            }
        }
    }

    /** Commit a pack only after all of its rows have been parsed and validated. */
    fun import(input: InputStream, allowDemo: Boolean = false): Int {
        val db = writableDatabase
        db.beginTransaction()
        try {
            val count = input.bufferedReader(Charsets.UTF_8).use { reader -> importRows(db, reader, allowDemo) }
            db.setTransactionSuccessful()
            return count
        } finally {
            db.endTransaction()
        }
    }

    private fun importRows(db: SQLiteDatabase, reader: BufferedReader, allowDemo: Boolean): Int {
        val header = JSONObject(reader.boundedLine(8_192) ?: error("Empty pack."))
        require(header.getString("type") == "anilili-hebrew-subtitles" && header.getInt("schema") == 1)
        require(header.getString("rights").isNotBlank())
        var count = 0
        var size = 0L
        while (true) {
            val line = reader.boundedLine(1_800_000) ?: break
            size += line.length
            require(size <= 48_000_000 && count < 1_000) { "Subtitle pack exceeds the import limit." }
            if (line.isBlank()) continue
            val row = parsePackEpisode(line, allowDemo)
            val values = ContentValues(6).apply {
                put("anilist_id", row.key.anilistId)
                put("season", row.key.season)
                put("episode", row.key.episode)
                put("fingerprint", row.fingerprint)
                put("version", row.videoVersion)
                put("payload", line)
            }
            check(db.insertWithOnConflict("episodes", null, values, SQLiteDatabase.CONFLICT_REPLACE) != -1L)
            count++
        }
        require(count > 0) { "The pack has no episodes." }
        return count
    }
}

internal fun parsePackEpisode(value: String, allowDemo: Boolean = false): PackEpisode {
    val row = JSONObject(value)
    val key = EpisodeKey(row.getInt("anilistId"), row.getInt("season"), row.getInt("episode"))
    require(allowDemo || key.anilistId > 0) { "Each episode needs an AniList ID." }
    val version = row.optString("videoVersion").also { require(it.length <= 128) }
    val title = row.getString("title").also { require(it.length in 1..160) }
    val cues = row.getJSONArray("cues").also { require(it.length() in 1..12_000) }
    val original = ArrayList<TimedLine>(cues.length())
    val pairs = ArrayList<SubtitlePair>(cues.length())
    for (index in 0 until cues.length()) {
        val cue = cues.getJSONObject(index)
        val english = cue.getString("en")
        val hebrew = cue.getString("he")
        val start = cue.getLong("startMs")
        val end = cue.getLong("endMs")
        require(start in 0..86_400_000 && end in (start + 1)..86_400_000)
        require(english.isNotBlank() && english.length <= 3_000 && hebrew.isNotBlank() && hebrew.length <= 6_000)
        original.add(TimedLine(start, end, english))
        pairs.add(SubtitlePair(english, hebrew))
    }
    val fingerprint = dialogueFingerprint(pairs.map(SubtitlePair::english))
    val revision = dialogueFingerprint(pairs.map { it.english + "\n" + it.hebrew })
    val header = row.optString("vttHeader", "WEBVTT")
    require(header == "WEBVTT" || header.matches(Regex("WEBVTT\\nX-TIMESTAMP-MAP=[^\\r\\n]{1,120}")))
    return PackEpisode(key, version, title, SubtitleDocument(original, header), pairs, fingerprint, revision)
}

private fun Reader.boundedLine(limit: Int): String? {
    val result = StringBuilder()
    while (true) {
        val c = read()
        if (c == -1 || c == '\n'.code) {
            return if (c == -1 && result.isEmpty()) null else result.toString().removeSuffix("\r")
        }
        require(result.length < limit) { "A subtitle pack record is too large." }
        result.append(c.toChar())
    }
}

private val fileEpisode = Regex(
    """\banilist[-_ .]*(\d{1,9})(?!\d).*?(?<![a-z0-9])s(\d{1,2})[ ._-]*e(\d{1,5})(?!\d)""",
    RegexOption.IGNORE_CASE,
)

internal fun identifyEpisode(reference: String): EpisodeKey? = fileEpisode.find(reference)?.destructured
    ?.let { (id, season, episode) ->
        runCatching { EpisodeKey(id.toInt(), season.toInt(), episode.toInt()) }.getOrNull()
    }?.takeIf { it.anilistId > 0 }
