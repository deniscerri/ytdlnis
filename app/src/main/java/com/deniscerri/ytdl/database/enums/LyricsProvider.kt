package com.deniscerri.ytdl.database.enums

/** Keys match PROVIDERS in lyrics_core.py, the order here is the default fallback order. */
enum class LyricsProvider(val key: String, val label: String) {
    LRCRED("lrcred", "lrc.red"),
    YOUTUBE_MUSIC("youtube_music", "YouTube Music"),
    KUGOU("kugou", "KuGou"),
    LRCLIB("lrclib", "LRCLIB"),
    NETEASE("netease", "NetEase");

    /** A provider in the user's fallback order, switched off ones are skipped. */
    data class Entry(val provider: LyricsProvider, var enabled: Boolean = true)

    companion object {
        //blank means an item saved before providers existed, those ids are lrclib ids
        fun of(key: String?) = entries.firstOrNull { it.key == key } ?: LRCLIB

        /**
         * The order saved as "key,-key,...", "-" marking a switched off provider like the navigation bar setting.
         * Unknown keys are dropped and providers missing from it (added in an update) go at the end.
         */
        fun parseOrder(saved: String?): List<Entry> {
            val parsed = saved.orEmpty().split(",").mapNotNull { token ->
                val key = token.trim().removePrefix("-")
                entries.firstOrNull { it.key == key }?.let { Entry(it, !token.trim().startsWith("-")) }
            }.distinctBy { it.provider }
            val all = parsed + entries.filter { p -> parsed.none { it.provider == p } }.map { Entry(it) }
            //with every provider off there would be nothing to match with, a broken setting gets them all back
            return if (all.none { it.enabled }) all.map { it.copy(enabled = true) } else all
        }

        fun orderString(order: List<Entry>) = order.joinToString(",") { (if (it.enabled) "" else "-") + it.provider.key }
    }
}
