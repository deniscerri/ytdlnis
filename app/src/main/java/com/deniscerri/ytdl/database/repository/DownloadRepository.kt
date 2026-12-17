package com.deniscerri.ytdl.database.repository

import android.annotation.SuppressLint
import android.content.Context
import android.net.ConnectivityManager
import android.text.format.DateFormat
import androidx.paging.Pager
import androidx.paging.PagingConfig
import androidx.preference.PreferenceManager
import androidx.work.Constraints
import androidx.work.Data
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import com.deniscerri.ytdl.App
import com.deniscerri.ytdl.R
import com.deniscerri.ytdl.database.Pagination
import com.deniscerri.ytdl.database.dao.DownloadDao
import com.deniscerri.ytdl.database.models.DownloadItem
import com.deniscerri.ytdl.database.models.DownloadItemSimple
import com.deniscerri.ytdl.database.models.DownloadSizeMetadata
import com.deniscerri.ytdl.util.DuplicateFinder
import com.deniscerri.ytdl.util.Extensions.toListString
import com.deniscerri.ytdl.util.FileUtil
import com.deniscerri.ytdl.util.AlarmScheduler
import com.deniscerri.ytdl.work.DownloadWorker
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.distinctUntilChanged
import java.io.File
import java.text.SimpleDateFormat
import java.util.Locale
import java.util.concurrent.TimeUnit


class DownloadRepository(private val downloadDao: DownloadDao) {
    val allDownloads : Pager<Int, DownloadItem> = Pager(
        config = PagingConfig(pageSize = 20, initialLoadSize = 20, prefetchDistance = 1),
        pagingSourceFactory = {downloadDao.getAllDownloads()}
    )
    val activeDownloads : Flow<List<DownloadItem>> = downloadDao.getActiveDownloads().distinctUntilChanged()
    val activePausedDownloads : Flow<List<DownloadItem>> = downloadDao.getActiveAndPausedDownloads().distinctUntilChanged()
    val pausedDownloads : Flow<List<DownloadItem>> = downloadDao.getPausedDownloads().distinctUntilChanged()
    fun queuedDownloads(query: String = "") : Pager<Int, DownloadItemSimple> = Pager(
        config = PagingConfig(pageSize = 20, initialLoadSize = 20, prefetchDistance = 1),
        pagingSourceFactory = {downloadDao.getQueuedDownloads(query)}
    )
    val cancelledDownloads : Pager<Int, DownloadItemSimple> = Pager(
        config = PagingConfig(pageSize = 20, initialLoadSize = 20, prefetchDistance = 1),
        pagingSourceFactory = {downloadDao.getCancelledDownloads()}
    )
    val erroredDownloads : Pager<Int, DownloadItemSimple> = Pager(
        config = PagingConfig(pageSize = 20, initialLoadSize = 20, prefetchDistance = 1),
        pagingSourceFactory = {downloadDao.getErroredDownloads()}
    )
    val savedDownloads : Pager<Int, DownloadItemSimple> = Pager(
        config = PagingConfig(pageSize = 20, initialLoadSize = 20, prefetchDistance = 1),
        pagingSourceFactory = {downloadDao.getSavedDownloads()}
    )
    val scheduledDownloads: Pager<Int, DownloadItemSimple> = Pager(
        config = PagingConfig(pageSize = 20, initialLoadSize = 20, prefetchDistance = 1),
        pagingSourceFactory = {downloadDao.getScheduledDownloads()}
    )

    val activeDownloadsCount : Flow<Int> = downloadDao.getDownloadsCountByStatusFlow(listOf(Status.Active).toListString())
    val activePausedDownloadsCount : Flow<Int> = downloadDao.getDownloadsCountByStatusFlow(listOf(Status.Active, Status.Paused).toListString())
    val queuedDownloadsCount : Flow<Int> = downloadDao.getDownloadsCountByStatusFlow(listOf(Status.Queued, Status.QueuedPaused).toListString())
    val queuedPausedDownloadsCount : Flow<Int> = downloadDao.getDownloadsCountByStatusFlow(listOf(Status.QueuedPaused).toListString())
    val pausedDownloadsCount : Flow<Int> = downloadDao.getDownloadsCountByStatusFlow(listOf(Status.Paused).toListString())
    val cancelledDownloadsCount : Flow<Int> = downloadDao.getDownloadsCountByStatusFlow(listOf(Status.Cancelled).toListString())
    val erroredDownloadsCount : Flow<Int> = downloadDao.getDownloadsCountByStatusFlow(listOf(Status.Error).toListString())
    val savedDownloadsCount : Flow<Int> = downloadDao.getDownloadsCountByStatusFlow(listOf(Status.Saved).toListString())
    val scheduledDownloadsCount : Flow<Int> = downloadDao.getDownloadsCountByStatusFlow(listOf(Status.Scheduled).toListString())

    enum class Status {
        Active, Paused, Queued, QueuedPaused, Error, Cancelled, Saved, Processing, Scheduled, Duplicate
    }

    suspend fun insert(item: DownloadItem) : Long {
        return downloadDao.insert(item)
    }

    suspend fun insertAll(items: List<DownloadItem>) : List<Long> {
        return downloadDao.insertAll(items)
    }

    suspend fun deleteAll() {
        downloadDao.deleteAll()
    }

    suspend fun delete(id: Long){
        val item = getItemByID(id)
        downloadDao.delete(id)
        deleteCache(listOf(item))
    }

    private fun deleteCache(items: List<DownloadItem>) {
        val cacheDir = FileUtil.getCachePath(App.instance)
        items.forEach {
           runCatching { File(cacheDir, it.id.toString()).deleteRecursively() }
        }
    }

    suspend fun update(item: DownloadItem) : Long {
        return downloadDao.update(item)
    }

    suspend fun updateAll(list: List<DownloadItem>) : List<DownloadItem> {
        return downloadDao.updateAll(list)
    }

    suspend fun updateWithoutUpsert(item: DownloadItem){
        kotlin.runCatching { downloadDao.updateWithoutUpsert(item) }
    }


    suspend fun setDownloadStatus(id: Long, status: Status){
        downloadDao.setStatus(id, status.toString())
    }

    suspend fun setDownloadStatusMultiple(ids: List<Long>, status: Status) {
        downloadDao.setStatusMultiple(ids, status.toString())
    }

    fun getItemByID(id: Long) : DownloadItem {
        return downloadDao.getDownloadById(id)
    }

    fun getAllItemsByIDs(ids : List<Long>) : List<DownloadItem>{
        return ids.chunked(Pagination.PAGE_SIZE).flatMap {
            downloadDao.getDownloadsByIds(it)
        }
    }

    fun getActiveDownloads() : List<DownloadItem> {
        return downloadDao.getActiveDownloadsList()
    }

    fun getProcessingDownloadsByUrl(url: String) : List<DownloadItem> {
        return Pagination.keysetAsc({ it.id }) { afterId, limit ->
            downloadDao.getProcessingDownloadsByUrlPaged(url, afterId, limit)
        }
    }

    suspend fun deleteProcessingByUrl(url: String) {
        downloadDao.deleteProcessingByUrl(url)
    }

    fun getAllProcessingDownloads() : List<DownloadItem> {
        return Pagination.offset { limit, offset ->
            downloadDao.getProcessingDownloadsListPaged(limit, offset)
        }
    }

    suspend fun sortProcessingDownloads(sortBy: String, ascending: Boolean) {
        downloadDao.sortProcessingDownloads(sortBy, ascending)
    }

    fun getActiveAndQueuedDownloadsList() : List<DownloadItem> {
        return Pagination.keysetAsc({ it.id }) { afterId, limit ->
            downloadDao.getActiveAndQueuedDownloadsListPaged(afterId, limit)
        }
    }

    fun getQueuedDownloads() : List<DownloadItem> {
        return Pagination.offset { limit, offset ->
            downloadDao.getQueuedDownloadsListPaged(limit, offset)
        }
    }

    fun getScheduledDownloads() : List<DownloadItem> {
        return Pagination.offset { limit, offset ->
            downloadDao.getScheduledDownloadsListPaged(limit, offset)
        }
    }

    fun getCancelledDownloads() : List<DownloadItem> {
        return Pagination.keysetDesc({ it.id }) { beforeId, limit ->
            downloadDao.getCancelledDownloadsListPaged(beforeId, limit)
        }
    }

    fun getErroredDownloads() : List<DownloadItem> {
        return Pagination.keysetDesc({ it.id }) { beforeId, limit ->
            downloadDao.getErroredDownloadsListPaged(beforeId, limit)
        }
    }

    fun getSavedDownloads() : List<DownloadItem> {
        return Pagination.keysetDesc({ it.id }) { beforeId, limit ->
            downloadDao.getSavedDownloadsListPaged(beforeId, limit)
        }
    }

    fun getQueuedCollectedFileSize() : Long {
        return Pagination.keysetAsc({ it.id }) { afterId, limit ->
            downloadDao.getSelectedFormatFromQueuedPaged(afterId, limit)
        }
            .filter { it.format.filesize > 10 }
            .sumOf { it.format.filesize }
    }


    suspend fun deleteCancelled(){
        val cancelled = getCancelledDownloads()
        downloadDao.deleteCancelled()
        deleteCache(cancelled)
    }

    fun getActiveDownloadsCount() : Int {
        return downloadDao.getDownloadsCountByStatus(listOf(Status.Active).toListString())
    }

    suspend fun deleteScheduled() {
        downloadDao.deleteScheduled()
    }

    suspend fun deleteErrored(){
        val errored = getErroredDownloads()
        downloadDao.deleteErrored()
        deleteCache(errored)
    }

    suspend fun deleteQueued() {
        downloadDao.deleteQueued()
    }

    suspend fun deleteSaved(){
        downloadDao.deleteSaved()
    }

    suspend fun deleteProcessing(){
        downloadDao.deleteProcessing()
    }

    suspend fun deleteWithDuplicateStatus() {
        downloadDao.deleteWithDuplicateStatus()
    }

    /**
     * Duplicate downloads in the queue sections (queued, scheduled, cancelled,
     * errored, saved), e.g. from restoring a backup twice. Active, paused and
     * processing downloads are never included, so a running download cannot be
     * removed here. Duplicates are only matched within the same section.
     */
    fun findDuplicates() : List<DownloadItem> {
        val sections = listOf(
            "queued" to getQueuedDownloads(),
            "scheduled" to getScheduledDownloads(),
            "cancelled" to getCancelledDownloads(),
            "errored" to getErroredDownloads(),
            "saved" to getSavedDownloads()
        )
        val itemsById = sections.flatMap { it.second }.associateBy { it.id }
        val ids = DuplicateFinder.duplicateIdsToRemove(sections.flatMap { (section, items) ->
            items.map { item ->
                DuplicateFinder.Entry(
                    item.id,
                    DuplicateFinder.downloadKey(
                        section, item.url, item.type.toString(), item.format.format_id,
                        item.downloadSections, item.extraCommands
                    )
                )
            }
        })
        return ids.mapNotNull { itemsById[it] }
    }

    /** Removes the duplicates found by [findDuplicates]. Returns how many were removed. */
    suspend fun deleteDuplicates() : Int {
        val duplicates = findDuplicates()
        duplicates.map { it.id }.chunked(100).forEach { chunkedIds ->
            downloadDao.deleteAllWithIDs(chunkedIds)
        }
        deleteCache(duplicates)
        return duplicates.size
    }

    suspend fun deleteAllWithIDs(ids: List<Long>){
        ids.chunked(100).forEach { chunkedIds ->
            downloadDao.deleteAllWithIDs(chunkedIds)
        }
    }

    suspend fun cancelActiveQueued(){
        downloadDao.cancelActiveQueued()
    }

    fun removeLogID(logID: Long){
        downloadDao.removeLogID(logID)
    }

    fun removeAllLogID(){
        downloadDao.removeAllLogID()
    }

    fun getProcessingSizeMetadata() : Flow<List<DownloadSizeMetadata>> {
        return downloadDao.getProcessingSizeMetadata()
    }

    @SuppressLint("RestrictedApi")
    fun startDownloadWorker(queuedItems: List<DownloadItem>, context: Context, continueAfterPriorityItems: Boolean = true) : Result<String> {
        val sharedPreferences = PreferenceManager.getDefaultSharedPreferences(context)
        val allowMeteredNetworks = sharedPreferences.getBoolean("metered_networks", true)
        val workManager = WorkManager.getInstance(context)

        val inputData = Data.Builder()
        val currentTime = System.currentTimeMillis()
        var delay = 0L
        if (queuedItems.isNotEmpty()){
            val earliestStart = queuedItems.minBy { it.downloadStartTime }
            delay = if (earliestStart.downloadStartTime != 0L){
                earliestStart.downloadStartTime.minus(currentTime)
            } else 0
            if (delay <= 60000L) delay = 0L
            inputData.putLongArray("priority_item_ids", queuedItems.take(20).map { it.id }.toLongArray())
        }

        val useAlarmForScheduling = sharedPreferences.getBoolean("use_alarm_for_scheduling", false)
        if (delay > 0L && useAlarmForScheduling) {
            AlarmScheduler(context).scheduleAt(queuedItems.minBy { it.downloadStartTime }.downloadStartTime)
            return Result.success("")
        }

        val workConstraints = Constraints.Builder()
        if (!allowMeteredNetworks) workConstraints.setRequiredNetworkType(NetworkType.UNMETERED)

        inputData.putBoolean("continue_after_priority_ids", continueAfterPriorityItems)

        val workRequest = OneTimeWorkRequestBuilder<DownloadWorker>()
            .addTag("download")
            .setConstraints(workConstraints.build())
            .setInitialDelay(delay, TimeUnit.MILLISECONDS)
            .setInputData(inputData.build())

        workManager.enqueueUniqueWork(
            System.currentTimeMillis().toString(),
            ExistingWorkPolicy.REPLACE,
            workRequest.build()
        )


        val message = StringBuilder()

        val isCurrentNetworkMetered = (context.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager).isActiveNetworkMetered
        if (!allowMeteredNetworks && isCurrentNetworkMetered){
            message.appendLine(context.getString(R.string.metered_network_download_start_info))
        }

        if (queuedItems.isNotEmpty()) {
            val first = queuedItems.first()
            if (first.downloadStartTime > 0L) {
                val date = SimpleDateFormat(DateFormat.getBestDateTimePattern(Locale.getDefault(), "ddMMMyyyy - HHmm"), Locale.getDefault()).format(queuedItems.first().downloadStartTime)
                message.appendLine(context.getString(R.string.download_rescheduled_to) + " " + date)
            }
        }

        return Result.success(message.toString())
    }

}