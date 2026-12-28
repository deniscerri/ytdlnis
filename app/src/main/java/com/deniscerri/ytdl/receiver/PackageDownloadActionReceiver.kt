package com.deniscerri.ytdl.receiver

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import com.deniscerri.ytdl.work.PackageDownloadWorker

class PackageDownloadActionReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val filename = intent.getStringExtra(PackageDownloadWorker.KEY_FILENAME).orEmpty()
        if (filename.isBlank()) return

        val url = intent.getStringExtra(PackageDownloadWorker.KEY_URL).orEmpty()
        val title = intent.getStringExtra(PackageDownloadWorker.KEY_TITLE).orEmpty().ifBlank { filename }
        val size = intent.getLongExtra(PackageDownloadWorker.KEY_SIZE, 0L)
        val progress = intent.getIntExtra(PackageDownloadWorker.KEY_PROGRESS, 0)

        when (intent.action) {
            ACTION_PAUSE -> PackageDownloadWorker.pause(context, filename, title, url, size, progress)
            ACTION_RESUME -> PackageDownloadWorker.resume(context, filename, title, url, size)
            ACTION_CANCEL -> PackageDownloadWorker.cancel(context, filename)
        }
    }

    companion object {
        const val ACTION_PAUSE = "com.deniscerri.ytdl.action.PACKAGE_DOWNLOAD_PAUSE"
        const val ACTION_RESUME = "com.deniscerri.ytdl.action.PACKAGE_DOWNLOAD_RESUME"
        const val ACTION_CANCEL = "com.deniscerri.ytdl.action.PACKAGE_DOWNLOAD_CANCEL"
    }
}
