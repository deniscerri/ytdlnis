package com.deniscerri.ytdl.ui.downloadcard

import androidx.annotation.StringRes
import com.deniscerri.ytdl.database.models.DownloadItem
import com.deniscerri.ytdl.database.models.ResultItem

/** A page of the download card. */
interface GUISync {
    /** The item as the page's controls currently describe it. */
    val downloadItem: DownloadItem
    /** Whether [downloadItem] exists yet: pages build it in the background once their view is created. */
    val isReady: Boolean
    fun updateTitleAuthor(t: String, a: String)
    fun updateUI(res: ResultItem?)
    /** Why the item can't be queued as it stands, or null when it can. */
    @StringRes fun cannotDownloadReason(): Int? = null
}
