package com.deniscerri.ytdl.database.models

import com.deniscerri.ytdl.database.enums.LyricsLevel
import com.deniscerri.ytdl.database.enums.LyricsProvider
import org.json.JSONObject

data class LyricsWord(val timeMs: Long, val text: String)

data class LrcLine(val timeMs: Long, val text: String, val words: List<LyricsWord> = emptyList())

/** A lyrics result from lyrics_core.py. [raw] is handed back to it to load results that are not [loaded]. */
data class Lyrics(
    val provider: LyricsProvider,
    val id: String,
    val trackName: String,
    val artistName: String,
    val albumName: String,
    val durationSec: Int,
    val synced: List<LrcLine>,
    val plain: String,
    val level: LyricsLevel?,
    val raw: String
) {
    val loaded get() = synced.isNotEmpty() || plain.isNotBlank()
    val isSynced get() = synced.isNotEmpty()

    companion object {
        fun from(o: JSONObject): Lyrics {
            val lines = o.optJSONArray("synced")
            val synced = (0 until (lines?.length() ?: 0)).map { i ->
                val l = lines!!.getJSONObject(i)
                //words are [ms, text] pairs
                val w = l.optJSONArray("words")
                val words = (0 until (w?.length() ?: 0)).map { j -> w!!.getJSONArray(j).let { LyricsWord(it.optLong(0), it.optString(1)) } }
                LrcLine(l.optLong("t"), l.optString("text"), words)
            }
            val hasWords = synced.any { it.words.isNotEmpty() }
            val plain = o.optString("plain")
            val level = when {
                hasWords -> LyricsLevel.WORD
                synced.isNotEmpty() -> LyricsLevel.LINE
                plain.isNotBlank() -> LyricsLevel.PLAIN
                else -> LyricsLevel.of(o.optString("hint"))
            }
            return Lyrics(LyricsProvider.of(o.optString("provider")), o.optString("id"), o.optString("track"),
                o.optString("artist"), o.optString("album"), o.optInt("duration"), synced, plain, level, o.toString())
        }
    }
}
