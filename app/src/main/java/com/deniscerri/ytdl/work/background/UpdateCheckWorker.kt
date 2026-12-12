package com.deniscerri.ytdl.work.background

import android.content.Context
import androidx.preference.PreferenceManager
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.NetworkType
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import com.deniscerri.ytdl.App
import com.deniscerri.ytdl.BuildConfig
import com.deniscerri.ytdl.R
import com.deniscerri.ytdl.core.GalleryDlUpdater
import com.deniscerri.ytdl.core.RuntimeManager
import com.deniscerri.ytdl.core.packages.PackageBase
import com.deniscerri.ytdl.util.FileUtil
import com.deniscerri.ytdl.util.NotificationUtil
import com.deniscerri.ytdl.util.UpdateUtil
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.util.concurrent.TimeUnit

class UpdateCheckWorker(
    private val context: Context,
    workerParams: WorkerParameters
) : CoroutineWorker(context, workerParams) {
    override suspend fun doWork(): Result {
        val updateUtil = UpdateUtil(App.instance)
        val notificationUtil = NotificationUtil(App.instance)
        val sharedPreferences = PreferenceManager.getDefaultSharedPreferences(context)

        if (!sharedPreferences.getBoolean(PREF_ENABLED, true)) return Result.success()
        val types = sharedPreferences.getStringSet(PREF_TYPES, DEFAULT_TYPES)!!

        if (types.contains("app") && BuildConfig.FLAVOR == "github") {
            val newRelease = updateUtil.tryGetNewVersion()
            if (newRelease.isSuccess) {
                notificationUtil.showNewAppUpdate(newRelease.getOrNull()!!.tag_name)
            }
        }

        if (types.contains("packages")) {
            val skipRemindingPackageUpdate = sharedPreferences.getStringSet("skip_reminding_package_update", setOf())!!.toMutableSet()
            RuntimeManager.packages.forEach { pkg ->
                val instance = pkg.plugin.getInstance()
                if (instance.bundledVersion.isNullOrBlank() && instance.downloadedVersion.isNullOrBlank()) return@forEach
                val biggestVersionPresent = listOf(instance.downloadedVersion, instance.bundledVersion)
                    .maxWithOrNull(PackageBase::compareVersions)

                instance.getReleases().apply {
                    val releases = this.getOrElse { listOf() }
                    if (releases.isEmpty()) return@apply

                    val latestRelease = releases.first()
                    if (latestRelease.isBundled || latestRelease.isInstalled) return@apply
                    if (skipRemindingPackageUpdate.contains(latestRelease.tag_name)) return@apply

                    if (PackageBase.compareVersions(latestRelease.version, biggestVersionPresent) <= 0) {
                        return@apply
                    }
                    notificationUtil.showNewPackageUpdate(pkg.title, latestRelease.tag_name)

                    skipRemindingPackageUpdate.add(latestRelease.tag_name)
                    sharedPreferences.edit().putStringSet("skip_reminding_package_update", skipRemindingPackageUpdate).apply()
                }
            }
        }



        if (types.contains("ytdlp")) {
            val res = updateUtil.updateYTDL()
            when (res.status) {
                UpdateUtil.YTDLPUpdateStatus.DONE -> {
                    withContext(Dispatchers.IO) {
                        File(FileUtil.getInfoJsonPath(context)).deleteRecursively()
                    }
                }

                else -> {}
            }
        }

        if (types.contains("gallerydl")) {
            runCatching { GalleryDlUpdater.update(context) }
        }

        return Result.success()
    }

    companion object {

        const val WORK_NAME = "ytdlnis_update_check"
        const val PREF_ENABLED = "background_update_check"
        const val PREF_TYPES = "background_update_check_types"
        val DEFAULT_TYPES = setOf("app", "packages", "ytdlp", "gallerydl")

        /** Schedules the worker when the user has it enabled, cancels it otherwise. */
        fun sync(context: Context) {
            if (PreferenceManager.getDefaultSharedPreferences(context).getBoolean(PREF_ENABLED, true)) schedule(context)
            else WorkManager.getInstance(context).cancelUniqueWork(WORK_NAME)
        }

        fun schedule(context: Context, intervalMinutes: Long = 24 * 60L) {
            val constraints = Constraints.Builder()
                .setRequiredNetworkType(NetworkType.CONNECTED)
                .build()

            val request = PeriodicWorkRequestBuilder<UpdateCheckWorker>(
                intervalMinutes, TimeUnit.MINUTES
            )
                .setConstraints(constraints)
                .setInitialDelay(intervalMinutes, TimeUnit.MINUTES)
                .build()

            WorkManager.getInstance(context).enqueueUniquePeriodicWork(
                WORK_NAME,
                ExistingPeriodicWorkPolicy.KEEP,
                request
            )
        }
    }

}