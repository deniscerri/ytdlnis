package com.deniscerri.ytdl.util

/**
 * Pure logic for playlist ordering and for retrying failed downloads.
 * Kept free of Android types so it can be unit tested on the JVM.
 */
object PlaylistFilenameTemplate {

    const val PLAYLIST_INDEX_PREFIX = "%(playlist_index)02d - "

    // Templates that already carry an ordering number must be left alone,
    // otherwise the file name would end up with two numbers in front.
    private val orderingFields = listOf(
        "playlist_index",
        "playlist_autonumber",
        "autonumber",
        "rownumber"
    )

    /**
     * Prefixes the file name part of [template] with the zero-padded
     * playlist index, e.g. `01 - %(uploader)s - %(title)s`, so playlist
     * downloads sort in playlist order in file managers and players
     * instead of alphabetically by title. This also keeps a failed item
     * that is retried later in its original position.
     *
     * The template is returned unchanged when the item is not part of a
     * playlist ([playlistIndex] is null), when the template is blank
     * (command downloads), or when it already references an ordering
     * field. Any directory part of the template (subdirectory
     * preferences such as `./%(playlist|)s/...`) is preserved and the
     * prefix is applied to the file name part only.
     */
    fun withPlaylistIndexPrefix(template: String, playlistIndex: Int?): String {
        if (playlistIndex == null || template.isBlank()) return template
        if (orderingFields.any { template.contains(it) }) return template

        val directoryEnd = template.lastIndexOf('/')
        if (directoryEnd == -1) return PLAYLIST_INDEX_PREFIX + template

        val directory = template.substring(0, directoryEnd + 1)
        val fileName = template.substring(directoryEnd + 1)
        if (fileName.isBlank()) return template
        return directory + PLAYLIST_INDEX_PREFIX + fileName
    }
}

object RedownloadButtonLogic {

    enum class Action { DOWNLOAD, CONFIGURE }

    /**
     * What tapping the "Redownload" button in the download details sheet
     * should do for a download in the given status.
     *
     * For failed downloads a tap used to only open the configure card
     * (the actual retry was hidden behind a long press), so tapping
     * "Redownload" in the Failures tab never queued a download. A tap
     * now retries directly, matching cancelled and saved downloads,
     * and configuring is the long press.
     */
    fun clickAction(statusName: String): Action = when (statusName) {
        "Queued", "QueuedPaused" -> Action.CONFIGURE
        else -> Action.DOWNLOAD
    }
}

object DuplicateDownloadLogic {

    /**
     * An item that is already queued/active must not be reported as a
     * duplicate of itself when it is queued again (for example when a
     * failed playlist item is retried while a copy of it is in the
     * queue, or the retry is tapped twice). Only a *different* download
     * with the same type and URL counts as a duplicate. New items have
     * id 0 and are never the same download as an existing one.
     */
    fun isDuplicateCandidate(existingId: Long, itemId: Long, sameTypeAndUrl: Boolean): Boolean {
        if (!sameTypeAndUrl) return false
        if (itemId == 0L) return true
        return existingId != itemId
    }
}
