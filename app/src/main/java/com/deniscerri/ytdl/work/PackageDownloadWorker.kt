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
import androidx.work.CoroutineWorker
import androidx.work.ForegroundInfo
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import androidx.work.workDataOf
import com.deniscerri.ytdl.R
import com.deniscerri.ytdl.util.FileUtil
import com.deniscerri.ytdl.util.NotificationUtil
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.isActive
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File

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

        val notifId = notificationIdFor(filename)
        val finishedNotifId = finishedNotificationIdFor(filename)

        runCatching { setForeground(createForegroundInfo(notifId, title, 0)) }
        setProgress(workDataOf(KEY_PROGRESS to 0))

        val apksDir = File(FileUtil.getDefaultApksPath()).apply { mkdirs() }
        val tempApk = File(apksDir, filename)

        try {
            if (tempApk.exists() && expectedSize > 0L && tempApk.length() == expectedSize) {
                setProgress(workDataOf(KEY_PROGRESS to 100))
                postReadyToInstallNotification(finishedNotifId, title, tempApk)
                return@withContext Result.success(workDataOf(KEY_OUTPUT_PATH to tempApk.absolutePath))
            }

            tempApk.delete()
            Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS).mkdirs()

            val client = OkHttpClient()
            val request = Request.Builder().url(url).build()
            val response = client.newCall(request).execute()

            if (!response.isSuccessful) {
                val err = response.body.string().ifBlank { "HTTP ${response.code}" }
                response.close()
                postErrorNotification(finishedNotifId, title, err)
                return@withContext Result.failure(workDataOf(KEY_ERROR to err))
            }

            response.use { resp ->
                val body = resp.body
                val totalBytes = if (body.contentLength() > 0L) body.contentLength() else expectedSize
                var bytesDownloaded = 0L
                var lastProgress = -1
                var lastNotifyMs = 0L

                body.byteStream().use { input ->
                    tempApk.outputStream().use { output ->
                        val buffer = ByteArray(8192)
                        var bytesRead: Int
                        while (input.read(buffer).also { bytesRead = it } != -1) {
                            if (!isActive || isStopped) {
                                throw CancellationException("Download cancelled by user")
                            }
                            output.write(buffer, 0, bytesRead)
                            bytesDownloaded += bytesRead
                            if (totalBytes > 0L) {
                                val progress = ((bytesDownloaded * 100L) / totalBytes).toInt().coerceIn(0, 100)
                                val now = System.currentTimeMillis()
                                if (progress != lastProgress && (now - lastNotifyMs >= 250L || progress == 100)) {
                                    lastProgress = progress
                                    lastNotifyMs = now
                                    setProgress(workDataOf(KEY_PROGRESS to progress))
                                    notificationManager.notify(notifId, buildProgressNotification(title, progress))
                                }
                            }
                        }
                    }
                }
            }

            setProgress(workDataOf(KEY_PROGRESS to 100))
            postReadyToInstallNotification(finishedNotifId, title, tempApk)
            Result.success(workDataOf(KEY_OUTPUT_PATH to tempApk.absolutePath))
        } catch (e: CancellationException) {
            tempApk.delete()
            notificationManager.cancel(notifId)
            throw e
        } catch (e: Exception) {
            tempApk.delete()
            val msg = e.message ?: applicationContext.getString(R.string.errored)
            if (!isStopped) {
                postErrorNotification(finishedNotifId, title, msg)
            }
            Result.failure(workDataOf(KEY_ERROR to msg))
        }
    }

    private fun createForegroundInfo(notifId: Int, title: String, progress: Int): ForegroundInfo {
        val notification = buildProgressNotification(title, progress)
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            ForegroundInfo(notifId, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
        } else {
            ForegroundInfo(notifId, notification)
        }
    }

    private fun buildProgressNotification(title: String, progress: Int): Notification {
        val cancelIntent = WorkManager.getInstance(applicationContext).createCancelPendingIntent(id)
        return NotificationCompat.Builder(applicationContext, NotificationUtil.DOWNLOAD_WORKER_CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_update_app)
            .setContentTitle(title)
            .setContentText(applicationContext.getString(R.string.package_downloading_progress, progress))
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setProgress(100, progress, progress == 0)
            .addAction(
                android.R.drawable.ic_menu_close_clear_cancel,
                applicationContext.getString(R.string.cancel),
                cancelIntent
            )
            .build()
    }

    private fun postReadyToInstallNotification(notifId: Int, title: String, apkFile: File) {
        val uri = FileProvider.getUriForFile(
            applicationContext,
            "${applicationContext.packageName}.fileprovider",
            apkFile
        )
        val installIntent = Intent(Intent.ACTION_VIEW).apply {
            setDataAndType(uri, "application/vnd.android.package-archive")
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        val pendingIntent = PendingIntent.getActivity(
            applicationContext,
            notifId,
            installIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val notification = NotificationCompat.Builder(applicationContext, NotificationUtil.DOWNLOAD_FINISHED_CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_update_app)
            .setContentTitle(title)
            .setContentText(applicationContext.getString(R.string.package_download_ready_to_install))
            .setAutoCancel(true)
            .setContentIntent(pendingIntent)
            .build()
        notificationManager.notify(notifId, notification)
    }

    private fun postErrorNotification(notifId: Int, title: String, message: String) {
        val notification = NotificationCompat.Builder(applicationContext, NotificationUtil.DOWNLOAD_ERRORED_CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_update_app)
            .setContentTitle(title)
            .setContentText(message)
            .setAutoCancel(true)
            .build()
        notificationManager.notify(notifId, notification)
    }

    companion object {
        const val KEY_URL = "url"
        const val KEY_SIZE = "size"
        const val KEY_TITLE = "title"
        const val KEY_FILENAME = "filename"
        const val KEY_PROGRESS = "progress"
        const val KEY_OUTPUT_PATH = "output_path"
        const val KEY_ERROR = "error"

        fun uniqueWorkName(filename: String): String = "pkg_dl_$filename"

        fun notificationIdFor(filename: String): Int =
            120000 + (filename.hashCode() and 0x7fffffff) % 10000

        fun finishedNotificationIdFor(filename: String): Int =
            130000 + (filename.hashCode() and 0x7fffffff) % 10000
    }
}
