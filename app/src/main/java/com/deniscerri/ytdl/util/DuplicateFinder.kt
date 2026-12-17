package com.deniscerri.ytdl.util

/**
 * Finds duplicate entries, e.g. the ones created by restoring the same backup
 * more than once (restore always inserts rows with fresh ids).
 *
 * Pure logic, no Android dependencies, so it can be unit tested.
 *
 * Two entries are duplicates when their [Entry.key] is equal. Callers build the
 * key from the fields that make an entry the "same" download; entries with a
 * null key are never considered duplicates. For every group of duplicates the
 * entry with the smallest id (the original, restored copies get larger ids) is
 * kept and the rest are returned for removal.
 */
object DuplicateFinder {

    data class Entry(val id: Long, val key: String?)

    /** Ids to remove, sorted ascending. One entry per duplicate group is kept. */
    fun duplicateIdsToRemove(entries: List<Entry>): List<Long> {
        val keptIds = HashSet<Long>()
        val seenKeys = HashSet<String>()
        // Smallest id first, so the first entry seen per key is the one kept,
        // regardless of the order the caller loaded them in.
        val toRemove = mutableListOf<Long>()
        for (entry in entries.sortedBy { it.id }) {
            val key = entry.key ?: continue
            if (seenKeys.add(key)) {
                keptIds.add(entry.id)
            } else if (entry.id !in keptIds) {
                toRemove.add(entry.id)
            }
        }
        return toRemove.sorted()
    }

    /**
     * Normalizes a URL for comparison: trims whitespace and lowercases the
     * scheme and host (which are case-insensitive). Path and query are kept
     * as-is, since they can be case-sensitive and identify the item
     * (e.g. `?v=...`), so different videos never merge.
     * Returns null for blank URLs, which must never match each other.
     */
    fun normalizeUrl(url: String): String? {
        val trimmed = url.trim()
        if (trimmed.isEmpty()) return null
        val schemeEnd = trimmed.indexOf("://")
        if (schemeEnd < 0) return trimmed
        val scheme = trimmed.substring(0, schemeEnd).lowercase()
        val rest = trimmed.substring(schemeEnd + 3)
        val hostEnd = rest.indexOfFirst { it == '/' || it == '?' || it == '#' }
            .let { if (it < 0) rest.length else it }
        val host = rest.substring(0, hostEnd).lowercase()
        return scheme + "://" + host + rest.substring(hostEnd)
    }

    /**
     * Key for a history (Downloads) entry. Format and command are part of the
     * key so the same URL downloaded in another format, or with another
     * command/cut, is not treated as a duplicate and lost.
     */
    fun historyKey(url: String, type: String, formatId: String, command: String): String? {
        val normalized = normalizeUrl(url) ?: return null
        return listOf(normalized, type, formatId.trim(), command.trim()).joinToString("\u0000")
    }

    /**
     * Key for a queued/scheduled/cancelled/errored/saved download. [section]
     * keeps the tabs apart: a cancelled copy and a queued copy of the same
     * download are not duplicates of each other. Download sections (cuts) and
     * extra commands are part of the key for the same reason as in [historyKey].
     */
    fun downloadKey(
        section: String,
        url: String,
        type: String,
        formatId: String,
        downloadSections: String,
        extraCommands: String
    ): String? {
        val normalized = normalizeUrl(url) ?: return null
        return listOf(
            section, normalized, type, formatId.trim(),
            downloadSections.trim(), extraCommands.trim()
        ).joinToString("\u0000")
    }
}
