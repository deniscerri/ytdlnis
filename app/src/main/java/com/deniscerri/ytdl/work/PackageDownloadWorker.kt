package com.deniscerri.ytdl.work

import android.app.Notification
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.Environment
import androidx.core.app.NotificationCompat
import androidx.core.content.FileProvider
import androidx.core.content.edit
import androidx.preference.PreferenceManager
import androidx.work.CoroutineWorker
import androidx.work.ExistingWorkPolicy
import androidx.work.ForegroundInfo
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import androidx.work.workDataOf
import com.deniscerri.ytdl.R
import com.deniscerri.ytdl.receiver.PackageDownloadActionReceiver
import com.deniscerri.ytdl.util.FileUtil
import com.deniscerri.ytdl.util.NotificationUtil
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.isActive
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.io.FileOutputStream

class PackageDownloadWorker(
    appContext: Context,
    params: WorkerParameters
) : CoroutineWorker(appContext, params) {

    private val notificationManager =
        appContext.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager

    override suspend fun doWork(): Result = withContext(Dispatchers.IO) {
        val url = inputData.getString(KEY_URL).orEmpty()
        val filename = inputData.getString(KEY_FILENAME).orEmpty()
        val title = inputData.getString(KEY_TITLE).orEmpty().ifBlank { filename }
        val expectedSize = inputData.getLong(KEY_SIZE, 0L)

        if (url.isBlank() || filename.isBlank()) {
            return@withContext Result.failure(workDataOf(KEY_ERROR to "Invalid package download parameters"))
        }

        setPausedFlag(applicationContext, filename, false)

        val notifId = notificationIdFor(filename)
        val finishedNotifId = finishedNotificationIdFor(filename)
        val apksDir = File(FileUtil.getDefaultApksPath()).apply { mkdirs() }
        val tempApk = File(apksDir, filename)
        val partApk = partFileFor(filename)

        val initialProgress = getPartProgress(filename, expectedSize)
        var lastProgress = initialProgress

        runCatching { setForeground(createForegroundInfo(notifId, title, filename, url, expectedSize, initialProgress)) }
        setProgress(workDataOf(KEY_PROGRESS to initialProgress, KEY_BYTES_DOWNLOADED to partApk.length(), KEY_TOTAL_BYTES to expectedSize))

        try {
            if (tempApk.exists() && expectedSize > 0L && tempApk.length() == expectedSize) {
                partApk.delete()
                setProgress(workDataOf(KEY_PROGRESS to 100, KEY_BYTES_DOWNLOADED to expectedSize, KEY_TOTAL_BYTES to expectedSize))
                postReadyToInstallNotification(finishedNotifId, title, tempApk)
                return@withContext Result.success(workDataOf(KEY_OUTPUT_PATH to tempApk.absolutePath))
            }

            tempApk.delete()
            Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS).mkdirs()

            val existingBytes = if (partApk.exists() && partApk.length() > 0L && (expectedSize <= 0L || partApk.length() < expectedSize)) {
                partApk.length()
            } else {
                partApk.delete()
                0L
            }

            val client = OkHttpClient()
            val reqBuilder = Request.Builder().url(url)
            if (existingBytes > 0L) {
                reqBuilder.header("Range", "bytes=$existingBytes-")
            }
            val response = client.newCall(reqBuilder.build()).execute()

            if (!response.isSuccessful && response.code != 206) {
                val err = response.body.string().ifBlank { "HTTP ${response.code}" }
                response.close()
                postErrorNotification(finishedNotifId, title, err)
                return@withContext Result.failure(workDataOf(KEY_ERROR to err))
            }

            val append = response.code == 206 && existingBytes > 0L
            val startOffset = if (append) existingBytes else 0L
            if (!append) partApk.delete()

            response.use { resp ->
                val body = resp.body
                val contentLen = body.contentLength()
                val totalBytes = when {
                    contentLen > 0L -> startOffset + contentLen
                    expectedSize > 0L -> expectedSize
                    else -> 0L
                }
                var bytesDownloaded = startOffset
                var lastNotifyMs = 0L

                body.byteStream().use { input ->
                    FileOutputStream(partApk, append).use { output ->
                        val buffer = ByteArray(8192)
                        var bytesRead: Int
                        while (input.read(buffer).also { bytesRead = it } != -1) {
                            if (!isActive || isStopped) {
                                throw CancellationException("Download stopped")
                            }
                            output.write(buffer, 0, bytesRead)
                            bytesDownloaded += bytesRead
                            if (totalBytes > 0L) {
                                val progress = ((bytesDownloaded * 100L) / totalBytes).toInt().coerceIn(0, 100)
                                val now = System.currentTimeMillis()
                                if (progress != lastProgress && (now - lastNotifyMs >= 250L || progress == 100)) {
                                    lastProgress = progress
                                    lastNotifyMs = now
                                    setProgress(workDataOf(KEY_PROGRESS to progress, KEY_BYTES_DOWNLOADED to bytesDownloaded, KEY_TOTAL_BYTES to totalBytes))
                                    notificationManager.notify(notifId, buildProgressNotification(title, filename, url, totalBytes, progress))
                                }
                            }
                        }
                    }
                }
            }

            if (!partApk.renameTo(tempApk)) {
                partApk.copyTo(tempApk, overwrite = true)
                partApk.delete()
            }

            setProgress(workDataOf(KEY_PROGRESS to 100, KEY_BYTES_DOWNLOADED to tempApk.length(), KEY_TOTAL_BYTES to tempApk.length()))
            postReadyToInstallNotification(finishedNotifId, title, tempApk)
            Result.success(workDataOf(KEY_OUTPUT_PATH to tempApk.absolutePath))
        } catch (e: CancellationException) {
            if (isPaused(applicationContext, filename)) {
                postPausedNotification(applicationContext, title, filename, url, expectedSize, lastProgress)
            } else {
                partApk.delete()
                tempApk.delete()
                notificationManager.cancel(notifId)
            }
            throw e
        } catch (e: Exception) {
            partApk.delete()
            tempApk.delete()
            val msg = e.message ?: applicationContext.getString(R.string.errored)
            if (!isStopped) {
                postErrorNotification(finishedNotifId, title, msg)
            }
            Result.failure(workDataOf(KEY_ERROR to msg))
        }
    }

    private fun createForegroundInfo(
        notifId: Int,
        title: String,
        filename: String,
        url: String,
        size: Long,
        progress: Int
    ): ForegroundInfo {
        val notification = buildProgressNotification(title, filename, url, size, progress)
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            ForegroundInfo(notifId, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
        } else {
            ForegroundInfo(notifId, notification)
        }
    }

    private fun buildProgressNotification(
        title: String,
        filename: String,
        url: String,
        size: Long,
        progress: Int
    ): Notification {
        val pauseIntent = actionPendingIntent(
            applicationContext, PackageDownloadActionReceiver.ACTION_PAUSE, filename, title, url, size, progress, 1
        )
        val cancelIntent = actionPendingIntent(
            applicationContext, PackageDownloadActionReceiver.ACTION_CANCEL, filename, title, url, size, progress, 2
        )
        return NotificationCompat.Builder(applicationContext, NotificationUtil.DOWNLOAD_SERVICE_CHANNEL_ID)
            .setSmallIcon(android.R.drawable.stat_sys_download)
            .setContentTitle(title)
            .setContentText(applicationContext.getString(R.string.package_downloading_progress, progress))
            .setProgress(100, progress, progress == 0)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .addAction(0, applicationContext.getString(R.string.pause), pauseIntent)
            .addAction(0, applicationContext.getString(R.string.cancel), cancelIntent)
            .build()
    }

    private fun postReadyToInstallNotification(notifId: Int, title: String, apkFile: File) {
        val contentUri = FileProvider.getUriForFile(
            applicationContext,
            "${applicationContext.packageName}.fileprovider",
            apkFile
        )
        val installIntent = Intent(Intent.ACTION_VIEW).apply {
            setDataAndType(contentUri, "application/vnd.android.package-archive")
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        val pendingIntent = PendingIntent.getActivity(
            applicationContext,
            notifId,
            installIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val notification = NotificationCompat.Builder(applicationContext, NotificationUtil.DOWNLOAD_FINISHED_CHANNEL_ID)
            .setSmallIcon(android.R.drawable.stat_sys_download_done)
            .setContentTitle(title)
            .setContentText(applicationContext.getString(R.string.package_download_ready_to_install))
            .setContentIntent(pendingIntent)
            .setAutoCancel(true)
            .build()
        notificationManager.notify(notifId, notification)
    }

    private fun postErrorNotification(notifId: Int, title: String, message: String) {
        val notification = NotificationCompat.Builder(applicationContext, NotificationUtil.DOWNLOAD_ERRORED_CHANNEL_ID)
            .setSmallIcon(android.R.drawable.stat_notify_error)
            .setContentTitle(title)
            .setContentText(message)
            .setAutoCancel(true)
            .build()
        notificationManager.notify(notifId, notification)
    }

    companion object {
        const val KEY_URL = "url"
        const val KEY_FILENAME = "filename"
        const val KEY_TITLE = "title"
        const val KEY_SIZE = "size"
        const val KEY_PROGRESS = "progress"
        const val KEY_BYTES_DOWNLOADED = "bytes_downloaded"
        const val KEY_TOTAL_BYTES = "total_bytes"
        const val KEY_OUTPUT_PATH = "output_path"
        const val KEY_ERROR = "error"

        fun uniqueWorkName(filename: String): String = "package_download_$filename"
        fun notificationIdFor(filename: String): Int = 40000 + (filename.hashCode() and 0x0FFF)
        fun finishedNotificationIdFor(filename: String): Int = 45000 + (filename.hashCode() and 0x0FFF)
        fun partFileFor(filename: String): File = File(FileUtil.getDefaultApksPath(), "$filename.part")

        private fun pausedPrefKey(filename: String) = "pkg_dl_paused_$filename"

        fun isPaused(context: Context, filename: String): Boolean =
            PreferenceManager.getDefaultSharedPreferences(context).getBoolean(pausedPrefKey(filename), false)

        fun setPausedFlag(context: Context, filename: String, paused: Boolean) {
            PreferenceManager.getDefaultSharedPreferences(context).edit {
                if (paused) putBoolean(pausedPrefKey(filename), true) else remove(pausedPrefKey(filename))
            }
        }

        fun getPartProgress(filename: String, expectedSize: Long): Int {
            val part = partFileFor(filename)
            if (!part.exists() || expectedSize <= 0L) return 0
            return ((part.length() * 100L) / expectedSize).toInt().coerceIn(0, 99)
        }

        fun enqueue(context: Context, filename: String, title: String, url: String, size: Long) {
            setPausedFlag(context, filename, false)
            val nm = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            nm.cancel(notificationIdFor(filename))
            val request = OneTimeWorkRequestBuilder<PackageDownloadWorker>()
                .setInputData(
                    workDataOf(
                        KEY_URL to url,
                        KEY_SIZE to size,
                        KEY_TITLE to title,
                        KEY_FILENAME to filename
                    )
                )
                .build()
            WorkManager.getInstance(context).enqueueUniqueWork(uniqueWorkName(filename), ExistingWorkPolicy.REPLACE, request)
        }

        fun pause(context: Context, filename: String, title: String, url: String, size: Long, progress: Int) {
            setPausedFlag(context, filename, true)
            WorkManager.getInstance(context).cancelUniqueWork(uniqueWorkName(filename))
            val actualProgress = if (progress > 0) progress else getPartProgress(filename, size)
            postPausedNotification(context, title, filename, url, size, actualProgress)
        }

        fun resume(context: Context, filename: String, title: String, url: String, size: Long) {
            enqueue(context, filename, title, url, size)
        }

        fun cancel(context: Context, filename: String) {
            setPausedFlag(context, filename, false)
            WorkManager.getInstance(context).cancelUniqueWork(uniqueWorkName(filename))
            partFileFor(filename).delete()
            val nm = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            nm.cancel(notificationIdFor(filename))
        }

        private fun actionPendingIntent(
            context: Context,
            action: String,
            filename: String,
            title: String,
            url: String,
            size: Long,
            progress: Int,
            reqOffset: Int
        ): PendingIntent {
            val intent = Intent(context, PackageDownloadActionReceiver::class.java).apply {
                this.action = action
                putExtra(KEY_FILENAME, filename)
                putExtra(KEY_TITLE, title)
                putExtra(KEY_URL, url)
                putExtra(KEY_SIZE, size)
                putExtra(KEY_PROGRESS, progress)
            }
            return PendingIntent.getBroadcast(
                context,
                notificationIdFor(filename) * 10 + reqOffset,
                intent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )
        }

        fun postPausedNotification(
            context: Context,
            title: String,
            filename: String,
            url: String,
            size: Long,
            progress: Int
        ) {
            val resumeIntent = actionPendingIntent(
                context, PackageDownloadActionReceiver.ACTION_RESUME, filename, title, url, size, progress, 3
            )
            val cancelIntent = actionPendingIntent(
                context, PackageDownloadActionReceiver.ACTION_CANCEL, filename, title, url, size, progress, 4
            )
            val notification = NotificationCompat.Builder(context, NotificationUtil.DOWNLOAD_SERVICE_CHANNEL_ID)
                .setSmallIcon(android.R.drawable.ic_media_pause)
                .setContentTitle(title)
                .setContentText("${context.getString(R.string.paused)} • $progress%")
                .setProgress(100, progress, false)
                .setOngoing(false)
                .setOnlyAlertOnce(true)
                .addAction(0, context.getString(R.string.resume), resumeIntent)
                .addAction(0, context.getString(R.string.cancel), cancelIntent)
                .build()
            val nm = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            nm.notify(notificationIdFor(filename), notification)
        }
    }
}
