package com.deniscerri.ytdl.database.enums

/** Keys and order match PROVIDERS in lyrics_core.py, the search tabs follow this order after the preferred one. */
enum class LyricsProvider(val key: String, val label: String) {
    LRCRED("lrcred", "lrc.red"),
    YOUTUBE_MUSIC("youtube_music", "YouTube Music"),
    KUGOU("kugou", "KuGou"),
    LRCLIB("lrclib", "LRCLIB"),
    MUSIXMATCH("musixmatch", "Musixmatch"),
    NETEASE("netease", "NetEase");

    companion object {
        //blank means an item saved before providers existed, those ids are lrclib ids
        fun of(key: String?) = entries.firstOrNull { it.key == key } ?: LRCLIB
    }
}
