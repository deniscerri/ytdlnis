package com.deniscerri.ytdl.database.enums

/** Ordered by detail, so levels can be compared. Keys match lyrics_core.py. */
enum class LyricsLevel(val key: String) {
    PLAIN("plain"), LINE("line"), WORD("word");

    companion object {
        fun of(key: String?) = entries.firstOrNull { it.key == key }
    }
}
