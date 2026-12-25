package com.deniscerri.ytdl.receiver

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import androidx.preference.PreferenceManager
import androidx.work.ExistingWorkPolicy
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import com.deniscerri.ytdl.util.NetworkUtil
import com.deniscerri.ytdl.work.DownloadWorker
import java.util.concurrent.TimeUnit

class ScheduleAlarmReceiver : BroadcastReceiver() {
    override fun onReceive(ctx: Context?, p1: Intent?) {
        ctx?.apply {
            val preferences = PreferenceManager.getDefaultSharedPreferences(this)


            val workRequest = OneTimeWorkRequestBuilder<DownloadWorker>()
                .addTag("scheduledDownload")
                .addTag("download")
                .setConstraints(NetworkUtil.queueWorkerConstraints(preferences))
                .setInitialDelay(0L, TimeUnit.MILLISECONDS)

            WorkManager.getInstance(this).enqueueUniqueWork(
                System.currentTimeMillis().toString(),
                ExistingWorkPolicy.REPLACE,
                workRequest.build()
            )
        }

    }
}