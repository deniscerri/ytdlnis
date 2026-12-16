package com.deniscerri.ytdl.util

import java.io.File

/**
 * Maintains an .m3u file for a downloaded playlist.
 *
 * Entries are keyed by playlist index (stored in a comment line players
 * ignore), so downloads finishing out of order still produce a playlist in
 * playlist order, duplicate tracks keep both entries, and re-downloading an
 * item replaces its entry instead of appending a duplicate.
 */
object PlaylistM3uUtil {
    private const val INDEX_PREFIX = "#YTDLNIS-INDEX:"

    fun parse(content: String): MutableMap<Int, String> {
        val entries = mutableMapOf<Int, String>()
        var pendingIndex: Int? = null
        var fallbackIndex = 0
        for (rawLine in content.lines()) {
            val line = rawLine.trim()
            when {
                line.startsWith(INDEX_PREFIX) ->
                    pendingIndex = line.removePrefix(INDEX_PREFIX).trim().toIntOrNull()
                line.isEmpty() || line.startsWith("#") -> Unit
                else -> {
                    val index = pendingIndex ?: fallbackIndex
                    entries[index] = line
                    fallbackIndex = index + 1
                    pendingIndex = null
                }
            }
        }
        return entries
    }

    fun render(entries: Map<Int, String>): String = buildString {
        appendLine("#EXTM3U")
        entries.toSortedMap().forEach { (index, path) ->
            appendLine("$INDEX_PREFIX$index")
            appendLine(path)
        }
    }

    fun upsert(m3uFile: File, playlistIndex: Int, relativePath: String) {
        val entries = if (m3uFile.exists()) parse(m3uFile.readText()) else mutableMapOf()
        entries[playlistIndex] = relativePath
        m3uFile.parentFile?.mkdirs()
        // Write-then-rename so a crash mid-write cannot truncate the playlist.
        val tmp = File(m3uFile.parentFile, m3uFile.name + ".tmp")
        tmp.writeText(render(entries))
        if (!tmp.renameTo(m3uFile)) {
            m3uFile.writeText(render(entries))
            tmp.delete()
        }
    }

    fun sanitizeFileName(name: String): String =
        name.replace(Regex("""[\\/:*?"<>|]"""), "_").trim().ifBlank { "playlist" }
}
