package com.deniscerri.ytdl.util

/**
 * Pure decision logic for observe sources, extracted so it can be unit
 * tested on the JVM without a device (see issue #951).
 */
object ObserveSourceLogic {

    private val youtubeChannelUrlRegex =
        Regex("""((^(https?)://)?(www.)?(m.)?youtu(.be)?(be.com))/(@[\w.\-]+|channel/[\w\-]+|c/[\w.\-]+|user/[\w.\-]+)""")

    fun isYoutubeChannelURL(url: String): Boolean =
        youtubeChannelUrlRegex.containsMatchIn(url)

    /** Tab requested by a channel URL suffix, or null for every tab. */
    fun requestedChannelTab(url: String): String? =
        when (url.trimEnd('/').substringAfterLast('/').lowercase()) {
            "videos" -> "videos"
            "shorts" -> "shorts"
            "streams", "live", "livestreams" -> "livestreams"
            else -> null
        }

    fun tabMatches(requestedTab: String?, filter: String): Boolean =
        filter in listOf("videos", "shorts", "livestreams") &&
            (requestedTab == null || filter == requestedTab)

    /**
     * First successful run with "only new uploads": everything that already
     * exists is baselined (ignored), including items already in history,
     * unless retry-missing wants a missing file re-downloaded.
     */
    fun shouldBaseline(
        getOnlyNewUploads: Boolean,
        runCount: Int,
        retryMissingDownloads: Boolean,
        hasExistingFile: Boolean
    ): Boolean =
        getOnlyNewUploads && runCount == 0 &&
            !(retryMissingDownloads && !hasExistingFile)

    /**
     * Editing a source resets the baseline only for a new source, a changed
     * URL, or "only new uploads" being newly enabled. Otherwise runCount is
     * preserved so uploads since the last run are not ignored forever.
     */
    fun shouldResetBaseline(
        isNewSource: Boolean,
        urlChanged: Boolean,
        onlyNewChecked: Boolean,
        onlyNewWasChecked: Boolean
    ): Boolean =
        isNewSource || urlChanged || (onlyNewChecked && !onlyNewWasChecked)

    fun runCountAfterEdit(
        currentRunCount: Int,
        isNewSource: Boolean,
        urlChanged: Boolean,
        onlyNewChecked: Boolean,
        onlyNewWasChecked: Boolean
    ): Int =
        if (shouldResetBaseline(isNewSource, urlChanged, onlyNewChecked, onlyNewWasChecked)) 0
        else currentRunCount

    /**
     * A failed fetch must not count as a run: runCount stays put so the
     * first successful run still establishes the baseline instead of
     * queueing the whole back catalogue.
     */
    fun runCountAfterFetch(currentRunCount: Int, fetchSucceeded: Boolean): Int =
        if (fetchSucceeded) currentRunCount + 1 else currentRunCount

    /**
     * Window of items to observe each run (issue #1434). Fetched results
     * come newest / first-in-playlist first, so a positive [limit] keeps
     * only that many of the most recent items (like yt-dlp's
     * --playlist-items 1-N): previous uploads inside the window are
     * downloaded, older ones are left alone, and future uploads are
     * picked up as they enter the window. A limit of 0 (or less) observes
     * everything, which is the previous behaviour.
     */
    fun <T> observedWindow(items: List<T>, limit: Int): List<T> =
        if (limit > 0) items.take(limit) else items

    /** Parse the limit typed in the UI; blank or invalid means no limit. */
    fun parseObserveItemLimit(text: String?): Int =
        text?.trim()?.toLongOrNull()?.coerceIn(0L, Int.MAX_VALUE.toLong())?.toInt() ?: 0

    /**
     * "Sync with source" deletes downloads whose link is absent from the
     * fetched list. With a limit set, absence only means the item fell
     * out of the observed window, not that it was removed from the
     * source, so sync must be skipped while a limit is active.
     */
    fun canSyncWithSource(syncWithSource: Boolean, limit: Int): Boolean =
        syncWithSource && limit <= 0

    /** Deduplicate fetched results by URL, keeping first occurrence order. */
    fun <T> distinctByUrl(items: List<T>, url: (T) -> String): List<T> =
        items.distinctBy(url)
}
