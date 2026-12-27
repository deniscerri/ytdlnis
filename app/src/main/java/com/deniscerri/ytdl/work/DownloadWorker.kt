package com.deniscerri.ytdl.work

import android.annotation.SuppressLint
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.content.res.Configuration
import android.content.res.Resources
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.util.DisplayMetrics
import android.util.Log
import android.widget.Toast
import androidx.core.net.toUri
import androidx.documentfile.provider.DocumentFile
import androidx.preference.PreferenceManager
import androidx.work.ForegroundInfo
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import com.afollestad.materialdialogs.utils.MDUtil.getStringArray
import com.deniscerri.ytdl.App
import com.deniscerri.ytdl.MainActivity
import com.deniscerri.ytdl.R
import com.deniscerri.ytdl.core.GalleryDl
import com.deniscerri.ytdl.core.models.ExecuteException
import com.deniscerri.ytdl.util.GalleryDlUtil
import com.deniscerri.ytdl.core.RuntimeManager
import com.deniscerri.ytdl.database.DBManager
import com.deniscerri.ytdl.database.enums.DownloadType
import com.deniscerri.ytdl.database.models.HistoryItem
import com.deniscerri.ytdl.database.models.LogItem
import com.deniscerri.ytdl.database.repository.DownloadRepository
import com.deniscerri.ytdl.util.UpdateUtil
import com.deniscerri.ytdl.database.repository.LogRepository
import com.deniscerri.ytdl.database.repository.ResultRepository
import com.deniscerri.ytdl.util.LocaleUtil
import com.deniscerri.ytdl.util.AlarmScheduler
import com.deniscerri.ytdl.util.Extensions.fixYtdlpPath
import com.deniscerri.ytdl.util.Extensions.getMediaDuration
import com.deniscerri.ytdl.util.Extensions.toStringDuration
import com.deniscerri.ytdl.util.Extensions.tryConvertToTimestamp
import com.deniscerri.ytdl.util.FileNameCleaner
import com.deniscerri.ytdl.util.FileUtil
import com.deniscerri.ytdl.util.NotificationUtil
import com.deniscerri.ytdl.util.H264Converter
import com.deniscerri.ytdl.util.SocialMediaUtil
import com.deniscerri.ytdl.util.XheAacConverter
import com.deniscerri.ytdl.util.WorkerEventBus
import com.deniscerri.ytdl.util.extractors.ytdlp.YTDLPUtil
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File
import java.security.MessageDigest
import java.util.Locale
import kotlin.collections.addAll
import kotlin.random.Random

class DownloadWorker(
    private val context: Context,
    workerParams: WorkerParameters
) : YTDLPCoroutineWorker(context, workerParams) {

    override suspend fun getForegroundInfo(): ForegroundInfo {
        val workNotif = NotificationUtil(App.Companion.instance).createDefaultWorkerNotification()

        return ForegroundInfo(
            1000000000,
            workNotif,
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC
            } else {
                0
            },
        )
    }



    @OptIn(ExperimentalStdlibApi::class)
    @SuppressLint("RestrictedApi")
    override suspend fun runWork(): Result {
        val workManager = WorkManager.Companion.getInstance(context)
        if (workManager.isRunning("download") || isStopped) return Result.Failure()

        setForegroundSafely()

        val parentContext = currentCoroutineContext()
        val workerScope = CoroutineScope(
            parentContext + Dispatchers.IO + SupervisorJob(parentContext[Job.Key])
        )

        val notificationUtil = NotificationUtil(App.Companion.instance)
        val dbManager = DBManager.Companion.getInstance(context)
        val dao = dbManager.downloadDao
        val historyDao = dbManager.historyDao
        val commandTemplateDao = dbManager.commandTemplateDao
        val logRepo = LogRepository(dbManager.logDao)
        val resultRepo = ResultRepository(dbManager.resultDao, commandTemplateDao, context)
        val ytdlpUtil = YTDLPUtil(context, commandTemplateDao)
        val handler = Handler(Looper.getMainLooper())
        val alarmScheduler = AlarmScheduler(context)
        val sharedPreferences = PreferenceManager.getDefaultSharedPreferences(context)
        val time = System.currentTimeMillis() + 6000
        val priorityItemIDs = (inputData.getLongArray("priority_item_ids") ?: longArrayOf()).toMutableList()
        val continueAfterPriorityIds = inputData.getBoolean("continue_after_priority_ids", true)
        val queuedItems = if (priorityItemIDs.isEmpty()) {
            dao.getQueuedScheduledDownloadsUntil(time)
        }else {
            dao.getQueuedScheduledDownloadsUntilWithPriority(time, priorityItemIDs)
        }

        // this is needed for observe sources call, so it wont create result items
        // [removed]
        //val createResultItem = inputData.getBoolean("createResultItem", true)

        val confTmp = Configuration(context.resources.configuration)
        confTmp.setLocale(LocaleUtil.currentLocale())
        val metrics = DisplayMetrics()
        val resources = Resources(context.assets, metrics, confTmp)

        val openQueueIntent = Intent(context, MainActivity::class.java)
        openQueueIntent.setAction(Intent.ACTION_VIEW)
        openQueueIntent.putExtra("destination", "Queue")
        val openDownloadQueue = PendingIntent.getActivity(
            context,
            1000000000,
            openQueueIntent,
            PendingIntent.FLAG_IMMUTABLE
        )

        val downloadDelay = sharedPreferences.getString("download_delay", "0-0")!!
        val minDelay = downloadDelay.split("-")[0].toFloat()
        val maxDelay = downloadDelay.split("-")[1].toFloat()
        val hasDownloadDelay = minDelay > 0 || maxDelay > 0

        queuedItems.collectLatest { items ->
            if (this@DownloadWorker.isStopped) return@collectLatest

            runningYTDLInstances.clear()
            val activeDownloads = dao.getActiveDownloadsList()
            activeDownloads.forEach {
                runningYTDLInstances.add(it.id)
            }

            val running = ArrayList(runningYTDLInstances)
            val useScheduler = sharedPreferences.getBoolean("use_scheduler", false)
            if (items.isEmpty() && running.isEmpty()) {
                WorkManager.Companion.getInstance(context).cancelWorkById(this@DownloadWorker.id)
                return@collectLatest
            }

            if (useScheduler){
                if (items.none{it.downloadStartTime > 0L} && running.isEmpty() && !alarmScheduler.isDuringTheScheduledTime()) {
                    WorkManager.Companion.getInstance(context).cancelWorkById(this@DownloadWorker.id)
                    return@collectLatest
                }
            }

            // a priority item cancelled or removed before it started would stay first forever and block every other
            // download. Priority items sort first in the LIMIT 10 query, so one missing from a short or mixed result is no longer queued
            if (items.size < 10 || items.any { it.id !in priorityItemIDs }) {
                priorityItemIDs.retainAll { id -> items.any { it.id == id } }
            }

            if (priorityItemIDs.isEmpty() && !continueAfterPriorityIds) {
                WorkManager.Companion.getInstance(context).cancelWorkById(this@DownloadWorker.id)
                return@collectLatest
            }

            var concurrentDownloads = sharedPreferences.getInt("concurrent_downloads", 1) - running.size
            if (hasDownloadDelay) {
                concurrentDownloads = 1 - running.size
            }

            val eligibleDownloads = if (priorityItemIDs.isNotEmpty()) {
                val tmp = priorityItemIDs.take(concurrentDownloads)
                items.filter { it.id !in running && tmp.contains(it.id) }
            }else{
                items.take(concurrentDownloads).filter {  it.id !in running }
            }

            eligibleDownloads.forEach{downloadItem ->
                priorityItemIDs.remove(downloadItem.id)

                val notification = notificationUtil.createDownloadServiceNotification(openDownloadQueue, downloadItem.title.ifEmpty { downloadItem.url })
                notificationUtil.notify(downloadItem.id.toInt(), notification)

                workerScope.launch {
                    val processDownloadBlock : suspend () -> Unit = {

                        downloadItem.status = DownloadRepository.Status.Active.toString()
                        dao.update(downloadItem)

                        if (hasDownloadDelay) {
                            val delaySec = if (minDelay >= maxDelay) minDelay else Random.Default.nextFloat() * (maxDelay - minDelay) + minDelay
                            if (delaySec > 0) {

                                workerScope.launch {
                                    delay(1000L)
                                    WorkerEventBus.post(
                                        WorkerProgress(
                                            0,
                                            context.getString(R.string.waiting_download_delay, "%.2f".format(delaySec)),
                                            downloadItem.id,
                                            downloadItem.logID
                                        )
                                    )
                                }

                                delay((delaySec * 1000).toLong())
                            }
                        }

                        // YTindir: TikTok's original upload, through tikwm.com; TikTok's best format if it fails
                        val formatId = downloadItem.format.format_id
                        // (also for quick downloads without a format list, unless a quality under 1080p is set)
                        val genericHeight = Regex("^(\\d+)p_ytdlnisgeneric$").find(formatId)?.groupValues?.get(1)?.toIntOrNull()
                        val usesTikTokOriginal = SocialMediaUtil.isTikTokOriginal(formatId) || (
                            SocialMediaUtil.siteOf(downloadItem.url) == SocialMediaUtil.Site.TIKTOK &&
                                (formatId == "best" || (genericHeight ?: 0) >= 1080))
                        val sectionMs = sectionLengthMs(downloadItem.downloadSections)
                        val tiktokSource = if (downloadItem.type == DownloadType.video && usesTikTokOriginal) {
                            WorkerEventBus.post(
                                WorkerProgress(0, "Getting the original video", downloadItem.id, downloadItem.logID)
                            )
                            withContext(Dispatchers.IO) { SocialMediaUtil.getTikTokOriginal(downloadItem.url, forDownload = true).source }
                        } else null
                        val sourceUrl = tiktokSource?.url
                        // a quick download has no title yet: "username_postid" from tikwm, as in the card
                        if (tiktokSource != null && downloadItem.title.isBlank()) {
                            withContext(Dispatchers.IO) { SocialMediaUtil.getTikTokInfo(downloadItem.url) }?.let { info ->
                                downloadItem.title = info.fileTitle
                                if (downloadItem.author.isBlank()) downloadItem.author = info.handle
                                if (downloadItem.thumb.isBlank()) downloadItem.thumb = info.cover
                            }
                        }

                        var request = ytdlpUtil.buildYTDLRequest(downloadItem, sourceUrl)
                        // YTindir: the saved video info may have been deleted since the card was opened
                        // (changing cookies or updating yt-dlp clears them): build it without the file
                        Regex("""--load-info-json\s+"([^"]+)"""").find(ytdlpUtil.parseYTDLRequestString(request))
                            ?.groupValues?.get(1)?.let { path ->
                                if (!File(path).exists()) {
                                    FileUtil.deleteConfigFiles(request)
                                    request = ytdlpUtil.buildYTDLRequest(downloadItem, sourceUrl)
                                }
                            }

                        // DISABLED BECAUSE YT_DLP CONSIDERS DOWNLOAD FAILURE IF -U PART FAILS, ytdlnis #1043
    //                    val updateYTDLP = sharedPreferences.getBoolean("update_ytdlp_while_downloading", false)
    //                    if (updateYTDLP) {
    //                        request.addOption("-U")
    //                    }

                        downloadItem.status = DownloadRepository.Status.Active.toString()
                        CoroutineScope(Dispatchers.IO).launch {
                            delay(1500)
                            //update item if its incomplete
                            resultRepo.updateDownloadItem(downloadItem)?.apply {
                                val status = dao.checkStatus(this.id)
                                if (status == DownloadRepository.Status.Active) {
                                    dao.updateWithoutUpsert(this)
                                }
                            }
                        }

                        val cacheDir = FileUtil.getCacheDownloadsPath(context)
                        val tempFileDir = File(cacheDir, downloadItem.id.toString())
                        tempFileDir.delete()
                        tempFileDir.mkdirs()

                        val downloadLocation = downloadItem.downloadPath
                        val keepCache = sharedPreferences.getBoolean("keep_cache", false)
                        val logDownloads = sharedPreferences.getBoolean(
                            "log_downloads",
                            false
                        ) && !downloadItem.incognito

                        val targetDir = File(FileUtil.formatPath(downloadItem.downloadPath))
                        val cacheDownloads = sharedPreferences.getBoolean("cache_downloads", true)
                        val writtenPath = downloadItem.type == DownloadType.command && downloadItem.format.format_note.contains("-P ")
                        // YTindir: gallery-dl always downloads into the temporary folder, then the files are moved
                        val isImage = downloadItem.type == DownloadType.image
                        val writeDirectly = !isImage && (writtenPath || (!cacheDownloads && targetDir.canWrite()))
                        val cleanFileNames = downloadItem.type != DownloadType.command &&
                                sharedPreferences.getBoolean("clean_filenames", true)


                        val galleryDlArgs = if (isImage) {
                            GalleryDlUtil.buildArgs(
                                context, sharedPreferences, downloadItem.url, downloadItem.format,
                                tempFileDir.absolutePath, ytdlpUtil.useCookiesFor(downloadItem.url)
                            )
                        } else null
                        val commandString = galleryDlArgs?.let { a -> GalleryDlUtil.commandString(a) }
                            ?: ytdlpUtil.parseYTDLRequestString(request)
                        val initialLogDetails = "Downloading:\n" +
                                "Title: ${downloadItem.title}\n" +
                                "URL: ${downloadItem.url}\n" +
                                "Type: ${downloadItem.type}\n" +
                                (tiktokSource?.let { "${it.note}\n" } ?: "") +
                                "Command:\n$commandString \n\n"
                        val logString = StringBuilder(initialLogDetails)
                        // YTindir: what the app did after yt-dlp (H.264, Instagram app audio...), which the
                        // saved log keeps under yt-dlp's output when it is written again at the end
                        val postNotes = StringBuilder()
                        val logItem = LogItem(
                            0,
                            downloadItem.title.ifBlank { downloadItem.playlistTitle.ifEmpty { downloadItem.url } },
                            logString.toString(),
                            downloadItem.format,
                            downloadItem.type,
                            System.currentTimeMillis(),
                        )


                        runBlocking {
                            if (logDownloads) logItem.id = logRepo.insert(logItem)
                            downloadItem.logID = logItem.id
                            dao.update(downloadItem)
                        }

                        runCatching {
                            RuntimeManager.getInstance().destroyProcessById(downloadItem.id.toString())
                            val onOutput: (Float, Long, String) -> Unit = { progress, _, line ->
                                WorkerEventBus.post(
                                    WorkerProgress(
                                        progress.toInt(),
                                        line,
                                        downloadItem.id,
                                        downloadItem.logID
                                    )
                                )
                                val title: String = downloadItem.title.ifEmpty { downloadItem.url }
                                // YTindir: ffmpeg's "frame=0 ... time=N/A" lines say nothing; its other
                                // lines are shown as "00:01:23 · 5.2MiB · 1.5x"
                                val stats = ffmpegStats(line, sectionMs)
                                if (stats?.first?.isEmpty() != true) {
                                    notificationUtil.updateDownloadNotification(
                                        downloadItem.id.toInt(),
                                        stats?.first ?: line, stats?.second ?: progress.toInt(), 0, title,
                                        NotificationUtil.Companion.DOWNLOAD_SERVICE_CHANNEL_ID
                                    )
                                }
                                CoroutineScope(Dispatchers.IO).launch {
                                    if (logDownloads) {
                                        logRepo.update(line, logItem.id)
                                    }
                                    logString.append("$line\n")
                                }
                            }
                            if (galleryDlArgs != null) {
                                // (X's GIFs become real .gif files; Instagram and Reddit without a login
                                // go the app's own way, see GalleryDlUtil.download)
                                GalleryDlUtil.download(
                                    context, downloadItem.url, downloadItem.format, tempFileDir, galleryDlArgs,
                                    ytdlpUtil.useCookiesFor(downloadItem.url), downloadItem.id.toString(), onOutput
                                )
                            } else {
                                RuntimeManager.getInstance().execute(
                                    request = request,
                                    processId = downloadItem.id.toString(),
                                    redirectErrorStream = true,
                                    usingCacheDir = true,
                                    callback = onOutput
                                )
                            }
                        }.onSuccess {
                            notificationUtil.clearNotificationThrottleState(downloadItem.id.toInt())
                            if (instagramCookieRetryOnce.remove(downloadItem.id)) {
                                SocialMediaUtil.setInstagramSessionStale(sharedPreferences, File(context.cacheDir, "cookies.txt"), false)
                            }
                            resultRepo.updateDownloadItem(downloadItem)?.apply {
                                dao.updateWithoutUpsert(this)
                            }
                            //val wasQuickDownloaded = resultDao.getCountInt() == 0
                            runBlocking {
                                var finalPaths = mutableListOf<String>()

                                //after move paths
                                WorkerEventBus.post(
                                    WorkerProgress(
                                        100,
                                        "Scanning Files",
                                        downloadItem.id,
                                        downloadItem.logID
                                    )
                                )
                                val outputSequence = it.out.split("\n")

                                if (writeDirectly) {
                                    val fromAfterMove = outputSequence.asSequence()
                                        .filter { o -> o.startsWith("'/storage") }
                                    val fromSplitChapters = outputSequence.asSequence()
                                        .filter { o -> o.startsWith("[SplitChapters]") && o.contains("Destination: ") }
                                        .map { o -> o.substringAfter("Destination: ") }

                                    val moveFilesRegex = Regex("""^\[MoveFiles]\s+Moving file ".*" to "(.*)"\s*$""")
                                    val fromMoveFiles = outputSequence.asSequence()
                                        .mapNotNull { moveFilesRegex.find(it)?.groupValues?.get(1) }

                                    finalPaths = (fromAfterMove + fromSplitChapters + fromMoveFiles)
                                        .map { o -> o.trim().removeSurrounding("'").removeSurrounding("\"") }
                                        .map { o -> o.fixYtdlpPath() }
                                        .filter { o -> o.isNotBlank() }
                                        .distinct()
                                        .toMutableList()
                                }

                                // YTindir: VP9 / AV1 / HEVC social videos become H.264 with the phone's hardware encoder
                                if (downloadItem.type == DownloadType.video &&
                                    !downloadItem.videoPreferences.compatibilityMode &&
                                    SocialMediaUtil.siteOf(downloadItem.url) != null &&
                                    sharedPreferences.getBoolean("social_h264", false)) {
                                    val mediaFiles = if (writeDirectly) {
                                        finalPaths.map { p -> File(p) }
                                    } else {
                                        tempFileDir.walkTopDown().filter { f -> f.isFile }.toList()
                                    }
                                    val title = downloadItem.title.ifEmpty { downloadItem.url }
                                    mediaFiles.forEach { f ->
                                        if (!H264Converter.needsConversion(f)) return@forEach
                                        val result = H264Converter.convertIfNeeded(context, f) { p ->
                                            val text = context.getString(R.string.converting_to_h264, p)
                                            notificationUtil.updateDownloadNotification(
                                                downloadItem.id.toInt(), text, p, 0, title,
                                                NotificationUtil.Companion.DOWNLOAD_SERVICE_CHANNEL_ID
                                            )
                                            WorkerEventBus.post(WorkerProgress(p, text, downloadItem.id, downloadItem.logID))
                                        } ?: return@forEach
                                        logString.append("${result.note}\n")
                                        postNotes.append("${result.note}\n")
                                        if (logDownloads) runCatching { logRepo.update(result.note, logItem.id) }
                                    }
                                }

                                // YTindir: the app's single-file video is fetched for its audio only up to 20 minutes
                                // (an unknown length, "-1" as Instagram's often is, doesn't stop it)
                                val allowAppVideo = downloadItem.duration.split(":").mapNotNull { p -> p.trim().toIntOrNull() }
                                    .fold(0) { total, part -> total * 60 + part }.let { seconds -> seconds <= 20 * 60 }

                                // YTindir: Instagram audio downloads (mp3, m4a...) made from the app's higher quality audio
                                if (downloadItem.type == DownloadType.audio &&
                                    downloadItem.downloadSections.isBlank() &&
                                    sharedPreferences.getBoolean("instagram_app_api", true) &&
                                    ytdlpUtil.canUseInstagramAppAudio(downloadItem.url)) {
                                    val mediaFiles = if (writeDirectly) {
                                        finalPaths.map { p -> File(p) }
                                    } else {
                                        tempFileDir.walkTopDown().filter { f -> f.isFile }.toList()
                                    }
                                    val audioFiles = mediaFiles.filter { f -> f.extension.lowercase() in XheAacConverter.audioDownloadExtensions }
                                    if (audioFiles.size == 1) {
                                        WorkerEventBus.post(WorkerProgress(100, "Getting Instagram's app audio", downloadItem.id, downloadItem.logID))
                                        val bitrate = downloadItem.audioPreferences.bitrate.takeIf { b -> b.matches(Regex("""\d{2,3}k""")) }
                                            ?: sharedPreferences.getString("audio_bitrate", "")!!.takeIf { b -> b.matches(Regex("""\d{2,3}k""")) }
                                            ?: "192k"
                                        val audioDir = File(cacheDir, "app_audio_${downloadItem.id}")
                                        val note = runCatching {
                                            val app = ytdlpUtil.downloadInstagramAppAudio(downloadItem.url, audioDir, "${downloadItem.id}_app_audio", allowAppVideo)
                                            val result = app.file?.let { audio -> withContext(Dispatchers.IO) { XheAacConverter.replaceDownloadedAudio(audioFiles.first(), audio, bitrate) }?.note }
                                                ?: "Audio: Instagram app audio not available, website audio kept"
                                            "$result [app: ${app.note}]"
                                        }.getOrElse { e -> "Audio: Instagram app audio failed (${e.message}), website audio kept" }
                                        audioDir.deleteRecursively()
                                        logString.append("$note\n")
                                        postNotes.append("$note\n")
                                        if (logDownloads) runCatching { logRepo.update(note, logItem.id) }
                                    }
                                }

                                // YTindir: xHE-AAC audio (Instagram, Facebook) becomes AAC-LC, which every player opens
                                if (downloadItem.type == DownloadType.video && sharedPreferences.getBoolean("convert_xhe_aac", true)) {
                                    val mediaFiles = if (writeDirectly) {
                                        finalPaths.map { p -> File(p) }
                                    } else {
                                        tempFileDir.walkTopDown().filter { f -> f.isFile }.toList()
                                    }
                                    // Instagram: the app's higher quality audio in place of the website's
                                    val video = mediaFiles.filter { f -> f.extension.lowercase() in listOf("mp4", "mkv", "mov", "m4v") }
                                    if (video.size == 1 && ytdlpUtil.canUseInstagramAppAudio(downloadItem.url)) {
                                        WorkerEventBus.post(WorkerProgress(100, "Getting Instagram's app audio", downloadItem.id, downloadItem.logID))
                                        val audioDir = File(cacheDir, "app_audio_${downloadItem.id}")
                                        val note = runCatching {
                                            val app = ytdlpUtil.downloadInstagramAppAudio(downloadItem.url, audioDir, "${downloadItem.id}_app_audio", allowAppVideo)
                                            val result = app.file?.let { audio -> withContext(Dispatchers.IO) { XheAacConverter.replaceAudio(video.first(), audio) }?.note }
                                                ?: "Audio: Instagram app audio not available, website audio kept"
                                            "$result [app: ${app.note}]"
                                        }.getOrElse { e -> "Audio: Instagram app audio failed (${e.message}), website audio kept" }
                                        audioDir.deleteRecursively()
                                        logString.append("$note\n")
                                        postNotes.append("$note\n")
                                        if (logDownloads) runCatching { logRepo.update(note, logItem.id) }
                                    }
                                    mediaFiles.forEach { f ->
                                        val result = runCatching {
                                            withContext(Dispatchers.IO) { XheAacConverter.convertIfNeeded(f) }
                                        }.getOrNull() ?: return@forEach
                                        WorkerEventBus.post(WorkerProgress(100, result.note, downloadItem.id, downloadItem.logID))
                                        logString.append("${result.note}\n")
                                        postNotes.append("${result.note}\n")
                                        if (logDownloads) runCatching { logRepo.update(result.note, logItem.id) }
                                    }
                                }

                                // YTindir: no | / , or emojis in file names, nothing Windows can't open
                                if (cleanFileNames) {
                                    runCatching {
                                        if (writeDirectly) {
                                            finalPaths = finalPaths.map { p -> FileNameCleaner.cleanDownloadedFile(p) }.toMutableList()
                                        } else {
                                            FileNameCleaner.cleanFolder(tempFileDir.absoluteFile)
                                        }
                                    }
                                }

                                // YTindir: cut or cropped downloads are saved as "Title_1", "Title_2"...
                                val isCutOrCropped = downloadItem.type != DownloadType.command && (
                                    downloadItem.downloadSections.isNotBlank() ||
                                        (downloadItem.type == DownloadType.video && downloadItem.videoPreferences.cropValues.isNotBlank()))
                                if (isCutOrCropped) {
                                    runCatching {
                                        if (writeDirectly) {
                                            finalPaths = finalPaths.map { p -> FileNameCleaner.numberDownloadedFile(p) }.toMutableList()
                                        } else {
                                            val existingNames = runCatching {
                                                File(FileUtil.formatPath(downloadLocation)).list()?.toList()
                                                    ?: DocumentFile.fromTreeUri(context, downloadLocation.toUri())
                                                        ?.listFiles()?.mapNotNull { f -> f.name }
                                            }.getOrNull().orEmpty()
                                            FileNameCleaner.numberFolder(tempFileDir.absoluteFile, existingNames)
                                        }
                                    }
                                }

                                // YTindir: the videos of an Image tab download (Reddit, Instagram, X...) go to the
                                // Video folder like the app's other videos; the pictures and GIFs stay in Images
                                if (isImage && !writeDirectly) {
                                    runCatching {
                                        val videoExtensions = setOf("mp4", "webm", "mov", "m4v", "mkv")
                                        val videos = tempFileDir.walk().filter { f ->
                                            f.isFile && f.extension.lowercase() in videoExtensions && f.length() > 0
                                        }.toList()
                                        if (videos.isNotEmpty()) {
                                            val videoDir = File(cacheDir, "${downloadItem.id}_videos").apply {
                                                deleteRecursively()
                                                mkdirs()
                                            }
                                            videos.forEach { f -> f.renameTo(File(videoDir, f.name)) }
                                            val videoLocation = sharedPreferences.getString("video_path", FileUtil.getDefaultVideoPath())!!
                                            val moved = withContext(Dispatchers.IO) {
                                                FileUtil.moveFile(videoDir, context, videoLocation, keepCache) {}
                                            }
                                            videoDir.deleteRecursively()
                                            finalPaths.addAll(moved)
                                        }
                                    }.onFailure { e -> logString.append("Moving the videos to the Video folder failed: ${e.message}\n") }
                                }

                                //move files manually if external provider
                                var moveError: Exception? = null
                                try {
                                    val otherPaths = withContext(Dispatchers.IO) {
                                        FileUtil.moveFile(
                                            tempFileDir.absoluteFile,
                                            context,
                                            downloadLocation,
                                            keepCache
                                        ) { p ->
                                            WorkerEventBus.post(
                                                WorkerProgress(
                                                    p,
                                                    "Moving file to ${
                                                        FileUtil.formatPath(downloadLocation)
                                                    }",
                                                    downloadItem.id,
                                                    downloadItem.logID
                                                )
                                            )
                                        }
                                    }.filter { p -> !p.matches("\\.(description)|(txt)\$".toRegex()) }
                                        .toMutableList()

                                    if (otherPaths.isNotEmpty()) {
                                        WorkerEventBus.post(
                                            WorkerProgress(
                                                100,
                                                "Moved file to ${
                                                    FileUtil.formatPath(
                                                        downloadLocation
                                                    )
                                                }",
                                                downloadItem.id,
                                                downloadItem.logID
                                            )
                                        )
                                    }

                                    finalPaths.addAll(otherPaths)

                                } catch (e: Exception) {
                                    e.printStackTrace()
                                    moveError = e
                                    if (e.message?.isNotBlank() == true) {
                                        handler.postDelayed({
                                            Toast.makeText(
                                                context,
                                                e.message,
                                                Toast.LENGTH_SHORT
                                            )
                                                .show()
                                        }, 1000)
                                    }

                                }

                                val nonMediaExtensions = mutableListOf<String>().apply {
                                    // YTindir: for image downloads the pictures are the download, not thumbnails
                                    if (!isImage) addAll(context.getStringArray(R.array.thumbnail_containers_values))
                                    addAll(
                                        context.getStringArray(R.array.sub_formats_values)
                                            .filter { it.isNotBlank() })
                                    add("description")
                                    add("txt")
                                }
                                finalPaths = finalPaths.filter { path ->
                                    !nonMediaExtensions.any {
                                        path.endsWith(it)
                                    }
                                }.distinct().toMutableList()
                                finalPaths.sortBy { p -> File(p).lastModified() }

                                // media still in the cache with nothing at the destination means the move failed (missing
                                // folder, lost permission): keep it as errored instead of a finished download with no file
                                val moveFailed = finalPaths.isEmpty() && tempFileDir.walk().any { f ->
                                    f.isFile && f.length() > 0 &&
                                        !f.name.matches("(^config.*.\\.txt\$)|(rList)|(.*.part-Frag.*)|(.*.live_chat)|(.*.ytdl)|(.*.part)".toRegex()) &&
                                        nonMediaExtensions.none { ext -> f.name.endsWith(ext) }
                                }
                                if (moveFailed) {
                                    val message = "Could not move the downloaded file to ${FileUtil.formatPath(downloadLocation)}. It was kept in the app cache.\n${moveError?.message ?: ""}".trim()
                                    Log.e(TAG, message, moveError)
                                    if (logDownloads) {
                                        logRepo.update(message, logItem.id)
                                    } else {
                                        logString.append("$message\n")
                                        logItem.content = logString.toString()
                                        downloadItem.logID = logRepo.insert(logItem)
                                    }
                                    FileUtil.deleteConfigFiles(request)
                                    downloadItem.status = DownloadRepository.Status.Error.toString()
                                    dao.update(downloadItem)
                                    withContext(Dispatchers.Main) {
                                        notificationUtil.cancelDownloadNotification(downloadItem.id.toInt())
                                    }
                                    notificationUtil.createDownloadErrored(
                                        downloadItem.id,
                                        downloadItem.title.ifEmpty { downloadItem.url },
                                        message,
                                        downloadItem.logID,
                                        resources
                                    )
                                    WorkerEventBus.post(WorkerProgress(100, message, downloadItem.id, downloadItem.logID))
                                    return@runBlocking
                                }

                                FileUtil.scanMedia(finalPaths, context)

                                FileUtil.deleteConfigFiles(request)

                                //put download in history
                                if (!downloadItem.incognito) {
                                    if (request.hasOption("--download-archive") && finalPaths.isEmpty()) {
                                        handler.postDelayed({
                                            Toast.makeText(
                                                context,
                                                resources.getString(R.string.download_already_exists),
                                                Toast.LENGTH_LONG
                                            ).show()
                                        }, 100)
                                    } else {
                                        if (finalPaths.isNotEmpty()) {
                                            // YTindir: a quick download has no title yet: the file's name
                                            // ("username_postid" and the like) for the history and notification
                                            if (downloadItem.title.isBlank()) {
                                                var name = File(finalPaths.first()).nameWithoutExtension
                                                // a carousel's files are name_1, name_2…: the post's own name
                                                if ((finalPaths.size > 1 || isImage) && SocialMediaUtil.siteOf(downloadItem.url) != null) {
                                                    name = name.replace(Regex("""_\d+$"""), "")
                                                }
                                                if (downloadItem.playlistTitle.isBlank() || finalPaths.size == 1) downloadItem.title = name
                                            }
                                            val unixTime = System.currentTimeMillis() / 1000
                                            finalPaths.first().apply {
                                                val file = File(this)
                                                var duration = downloadItem.duration
                                                val d = file.getMediaDuration(context)
                                                if (d > 0) duration = d.toStringDuration(Locale.US)

                                                downloadItem.format.filesize = file.length()
                                                downloadItem.format.container = file.extension
                                                downloadItem.duration = duration
                                            }

                                            val historyItem = HistoryItem(
                                                0,
                                                downloadItem.url,
                                                downloadItem.title,
                                                downloadItem.author,
                                                downloadItem.duration,
                                                downloadItem.thumb,
                                                downloadItem.type,
                                                unixTime,
                                                finalPaths,
                                                downloadItem.website,
                                                downloadItem.format,
                                                downloadItem.format.filesize,
                                                downloadItem.id,
                                                commandString
                                            )
                                            historyDao.insert(historyItem)
                                        }
                                    }
                                }

                                withContext(Dispatchers.Main) {
                                    notificationUtil.cancelDownloadNotification(downloadItem.id.toInt())
                                    notificationUtil.createDownloadFinished(
                                        downloadItem.id,
                                        downloadItem.title,
                                        downloadItem.type,
                                        if (finalPaths.isEmpty()) null else finalPaths,
                                        resources
                                    )
                                }

                                //                            if (wasQuickDownloaded && createResultItem){
                                //                                runCatching {
                                //                                    eventBus.post(WorkerProgress(100, "Creating Result Items", downloadItem.id))
                                //                                    runBlocking {
                                //                                        infoUtil.getFromYTDL(downloadItem.url).forEach { res ->
                                //                                            if (res != null) {
                                //                                                resultDao.insert(res)
                                //                                            }
                                //                                        }
                                //                                    }
                                //                                }
                                //                            }

                                dao.delete(downloadItem.id)

                                if (logDownloads) {
                                    logRepo.update(initialLogDetails + it.out + (if (postNotes.isNotEmpty()) "\n$postNotes" else ""), logItem.id, true)
                                }
                            }

                        }.onFailure {
                            notificationUtil.clearNotificationThrottleState(downloadItem.id.toInt())
                            FileUtil.deleteConfigFiles(request)
                            withContext(Dispatchers.Main) {
                                notificationUtil.cancelDownloadNotification(downloadItem.id.toInt())
                            }
                            if (this@DownloadWorker.isStopped) return@onFailure
                            if (it is RuntimeManager.CanceledException) return@onFailure

                            // YTindir: the info json the command loads was deleted before yt-dlp read it
                            // (changing cookies or updating yt-dlp clears them): once more without it
                            // (yt-dlp's traceback goes to the output, not to the error message)
                            val failure = it.message.orEmpty() + "\n" + logString
                            if (failure.contains("No such file or directory") &&
                                failure.contains(".info.json") &&
                                infoJsonRetried.add(downloadItem.id)) {
                                tempFileDir.delete()
                                if (logDownloads) logRepo.update("\n[YTindir] The saved video info was missing, retrying...\n", logItem.id)
                                downloadItem.status = DownloadRepository.Status.Queued.toString()
                                dao.update(downloadItem)
                                return@onFailure
                            }

                            // YTindir: an Instagram account logged out while its cookies are still saved
                            // makes every post fail ("Failed to parse JSON"): once more as a logged-out
                            // visitor (the website version); the session stays marked only if that works
                            val cookieFile = File(context.cacheDir, "cookies.txt")
                            if (SocialMediaUtil.siteOf(downloadItem.url) == SocialMediaUtil.Site.INSTAGRAM &&
                                commandString.contains("--cookies") &&
                                SocialMediaUtil.hasInstagramSession(cookieFile) &&
                                !instagramCookieRetried.contains(downloadItem.id) &&
                                // still logged in: the failure is something else, the cookies stay
                                withContext(Dispatchers.IO) { SocialMediaUtil.checkInstagramSession(cookieFile, SocialMediaUtil.instagramUserAgent(context)) }
                                    .also { if (it == null) instagramCookieRetryOnce.add(downloadItem.id) } != true &&
                                instagramCookieRetried.add(downloadItem.id)) {
                                SocialMediaUtil.setInstagramSessionStale(sharedPreferences, cookieFile, true)
                                runCatching {
                                    val infoJsonName = MessageDigest.getInstance("MD5")
                                        .digest(downloadItem.url.toByteArray()).toHexString()
                                    FileUtil.deleteFile("${FileUtil.getInfoJsonPath(context)}/${infoJsonName}.info.json")
                                }
                                tempFileDir.delete()
                                if (logDownloads) logRepo.update("\n[YTindir] Instagram rejected the saved login, retrying without it...\n", logItem.id)
                                downloadItem.status = DownloadRepository.Status.Queued.toString()
                                dao.update(downloadItem)
                                return@onFailure
                            }
                            // the post failed without the login too: the session wasn't the problem
                            if (instagramCookieRetried.contains(downloadItem.id) && !commandString.contains("--cookies")) {
                                instagramCookieRetryOnce.remove(downloadItem.id)
                                SocialMediaUtil.setInstagramSessionStale(sharedPreferences, cookieFile, false)
                            }

                            // YTindir: self-recovery. Most YouTube breakages are fixed by a newer yt-dlp,
                            // so update it once and re-queue the item. Only retries when an update was
                            // actually installed, and only once per item, so it can never loop.
                            // (gallery-dl for images: updated the same way)
                            if (isImage && sharedPreferences.getBoolean(GalleryDl.AUTO_UPDATE_KEY, true)
                                && recoveryAttempted.add(downloadItem.id)) {
                                val updateRes = UpdateUtil(context).updateGalleryDl()
                                if (updateRes.status == UpdateUtil.YTDLPUpdateStatus.DONE) {
                                    tempFileDir.deleteRecursively()
                                    val note = "\n[YTindir] ${it.message?.lines()?.lastOrNull { l -> l.isNotBlank() } ?: "Error"}\n" +
                                        "[YTindir] ${updateRes.message}. Retrying download...\n"
                                    if (logDownloads) logRepo.update(note, logItem.id)
                                    downloadItem.status = DownloadRepository.Status.Queued.toString()
                                    dao.update(downloadItem)
                                    return@onFailure
                                }
                            }
                            if (!isImage && sharedPreferences.getBoolean("auto_update_ytdlp", true)
                                && recoveryAttempted.add(downloadItem.id)
                                && dao.getActiveDownloadsList().count { a -> a.id != downloadItem.id } == 0) {
                                val updateRes = runCatching { UpdateUtil(context).updateYTDL() }.getOrNull()
                                if (updateRes?.status == UpdateUtil.YTDLPUpdateStatus.DONE) {
                                    tempFileDir.delete()
                                    val note = "\n[YTindir] ${it.message?.lines()?.lastOrNull { l -> l.isNotBlank() } ?: "Error"}\n" +
                                        "[YTindir] ${updateRes.message}. Retrying download...\n"
                                    if (logDownloads) {
                                        logRepo.update(note, logItem.id)
                                    }
                                    downloadItem.status = DownloadRepository.Status.Queued.toString()
                                    dao.update(downloadItem)
                                    return@onFailure
                                }
                            }
                            if (it.message?.contains("JSONDecodeError") == true) {
                                val cachePath = FileUtil.getInfoJsonPath(context)
                                val infoJsonName = MessageDigest.getInstance("MD5")
                                    .digest(downloadItem.url.toByteArray()).toHexString()
                                FileUtil.deleteFile("${cachePath}/${infoJsonName}.info.json")
                            }

                            if (logDownloads) {
                                logRepo.update(it.message ?: "", logItem.id)
                            } else {
                                logString.append("${it.message ?: it.stackTraceToString()}\n")
                                logItem.content = logString.toString()
                                val logID = logRepo.insert(logItem)
                                downloadItem.logID = logID
                            }


                            tempFileDir.delete()

                            Log.e(TAG, context.getString(R.string.failed_download), it)
                            notificationUtil.cancelDownloadNotification(downloadItem.id.toInt())

                            downloadItem.status = DownloadRepository.Status.Error.toString()
                            runBlocking {
                                dao.update(downloadItem)
                            }

                            notificationUtil.createDownloadErrored(
                                downloadItem.id,
                                downloadItem.title.ifEmpty { downloadItem.url },
                                it.message,
                                downloadItem.logID,
                                resources
                            )

                            WorkerEventBus.post(
                                WorkerProgress(
                                    100,
                                    it.toString(),
                                    downloadItem.id,
                                    downloadItem.logID
                                )
                            )
                        }
                    }

                    try {
                        if (hasDownloadDelay) {
                            downloadLock.withLock {
                                processDownloadBlock()
                            }
                        } else {
                            processDownloadBlock()
                        }
                    } finally {
                        // finished, failed, cancelled or paused: the card's saved progress goes
                        WorkerEventBus.clear(downloadItem.id)
                    }
                }

            }

            if (eligibleDownloads.isNotEmpty()){
                eligibleDownloads.forEach {
                    it.status = DownloadRepository.Status.Active.toString()
                    priorityItemIDs.remove(it.id)
                }
                dao.updateMultiple(eligibleDownloads)
            }
        }

        return Result.success()
    }



    companion object {
        // YTindir: items that already got one update-and-retry in this process
        private val recoveryAttempted: MutableSet<Long> = java.util.Collections.synchronizedSet(mutableSetOf())
        // YTindir: items retried once because their info json had been deleted
        private val infoJsonRetried: MutableSet<Long> = java.util.Collections.synchronizedSet(mutableSetOf())
        // YTindir: Instagram items retried once without the saved (logged-out) login
        private val instagramCookieRetried: MutableSet<Long> = java.util.Collections.synchronizedSet(mutableSetOf())
        // YTindir: of those, the ones whose login couldn't be checked: read without it this once only
        private val instagramCookieRetryOnce: MutableSet<Long> = java.util.Collections.synchronizedSet(mutableSetOf())
        val runningYTDLInstances: MutableList<Long> = mutableListOf()
        const val TAG = "DownloadWorker"
        private val downloadLock = Mutex()
    }

    class WorkerProgress(
        val progress: Int,
        val output: String,
        val downloadItemID: Long,
        val logItemID: Long?
    )


    private val ffmpegStatsRegex = Regex("""size=\s*(\S+).*?time=\s*(\S+).*?speed=\s*(\S+)""")

    /**
     * ffmpeg's stats as "00:01:23 · 5.2MiB · 1.5x" and how far it is (0-99) through [sectionMs],
     * the length of the part being cut; "" for its "time=N/A" lines; null when [line] isn't one.
     * ffmpeg rewrites its stats line with "\r", so one line can hold many updates: the last counts.
     */
    private fun ffmpegStats(line: String, sectionMs: Long): Pair<String, Int?>? {
        val m = ffmpegStatsRegex.findAll(line).lastOrNull() ?: return null
        if (!line.contains("frame=") && !line.trimStart().startsWith("size=")) return null
        val (size, time, speed) = m.destructured
        if (time.startsWith("N/A") || time.startsWith("-")) return "" to null
        val progress = time.tryConvertToTimestamp()?.takeIf { sectionMs > 0 }?.let {
            (it * 100 / sectionMs).toInt().coerceIn(1, 99)
        }
        // nothing written yet: ffmpeg is still reading its way to the start of the cut
        if (time.tryConvertToTimestamp() == 0L && size.trimStart('0').firstOrNull()?.isDigit() != true) {
            return context.getString(R.string.cut_preparing) to progress
        }
        val text = listOf(time.substringBefore('.'), size, speed)
            .filter { it.isNotBlank() && !it.startsWith("N/A") }
            .joinToString(" · ")
        return text to progress
    }

    // the length of a single "1:10-2:30" cut, 0 when there are several or they are chapters
    private fun sectionLengthMs(sections: String): Long {
        val list = sections.split(";").filter { it.isNotBlank() }
        if (list.size != 1) return 0
        val parts = list[0].trim().split("-")
        if (parts.size != 2) return 0
        val start = parts[0].trim().tryConvertToTimestamp() ?: return 0
        val end = parts[1].trim().tryConvertToTimestamp() ?: return 0
        return (end - start).coerceAtLeast(0)
    }
}
