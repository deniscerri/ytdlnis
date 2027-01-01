package com.deniscerri.ytdl.database.dao

import androidx.paging.PagingSource
import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.RewriteQueriesToDropUnusedColumns
import androidx.room.Transaction
import androidx.room.Update
import androidx.room.Upsert
import com.deniscerri.ytdl.database.enums.Engine
import com.deniscerri.ytdl.database.models.DownloadItem
import com.deniscerri.ytdl.database.models.DownloadItemConfigureMultiple
import com.deniscerri.ytdl.database.models.DownloadItemSimple
import com.deniscerri.ytdl.database.models.DownloadDuplicateCandidate
import com.deniscerri.ytdl.database.models.DownloadIdFormat
import com.deniscerri.ytdl.database.models.DownloadSizeMetadata
import com.deniscerri.ytdl.database.models.Format
import com.deniscerri.ytdl.database.repository.DownloadRepository
import com.deniscerri.ytdl.database.Pagination
import kotlinx.coroutines.flow.Flow

private const val MATCHES_SEARCH = "(:query = '' OR title LIKE '%' || :query || '%' OR author LIKE '%' || :query || '%' OR url LIKE '%' || :query || '%')"

@Dao
interface DownloadDao {

    @Query("SELECT * FROM downloads ORDER BY status")
    fun getAllDownloads() : PagingSource<Int, DownloadItem>

    @Query("SELECT * FROM downloads WHERE status='Active'")
    fun getActiveDownloads() : Flow<List<DownloadItem>>

    @Query("SELECT * FROM downloads WHERE status='Active' or status = 'Paused' ORDER BY id, CASE WHEN status='Active' THEN 0 ELSE 1 END")
    fun getActiveAndPausedDownloads() : Flow<List<DownloadItem>>

    @Query("SELECT * FROM downloads WHERE status='Paused'")
    fun getPausedDownloads() : Flow<List<DownloadItem>>

    @Query("SELECT * FROM downloads WHERE status='Paused'")
    fun getPausedDownloadsList() : List<DownloadItem>

    @Query("SELECT id FROM downloads WHERE status='Queued'")
    fun getQueuedDownloadIDs() : List<Long>

    @RewriteQueriesToDropUnusedColumns
    @Query("SELECT * FROM downloads WHERE status = 'Processing' ORDER BY queueOrder, id")
    fun getProcessingDownloads() : PagingSource<Int, DownloadItemConfigureMultiple>

    @Query("SELECT id FROM downloads WHERE status = 'Processing'")
    fun getProcessingDownloadsIds() : Flow<List<Long>>

    @Query("SELECT id, type, format, allFormats, videoPreferences FROM downloads WHERE status = 'Processing'")
    fun getProcessingSizeMetadata(): Flow<List<DownloadSizeMetadata>>

    @Query("SELECT COUNT(*) FROM downloads WHERE status in (:statuses)")
    fun getDownloadsCountFlow(statuses: List<String>) : Flow<Int>

    @Query("SELECT COUNT(*) FROM downloads WHERE status in (:status) AND $MATCHES_SEARCH")
    fun getDownloadsCountByStatusFlow(status : List<String>, query: String = "") : Flow<Int>

    @Query("SELECT COUNT(*) FROM downloads WHERE status in (:statuses)")
    fun getDownloadsCountByStatus(statuses : List<String>) : Int


    @Query("""
        SELECT DISTINCT type from downloads where status = 'Processing'
    """)
    fun getProcessingDownloadTypes() : List<String>


    @Query("SELECT DISTINCT type from downloads where status = 'Processing' and id in (:ids)")
    fun getProcessingDownloadTypesByIDs(ids: List<Long>) : List<String>

    @Query("SELECT DISTINCT engine from downloads where status = 'Processing'")
    fun getProcessingDownloadEngines() : List<Engine>

    @Query("SELECT DISTINCT engine from downloads where status = 'Processing' and id in (:ids)")
    fun getProcessingDownloadEnginesByIDs(ids: List<Long>) : List<Engine>

    @Query("""
        SELECT DISTINCT container from downloads where status = 'Processing'
        """)
    fun getProcessingDownloadContainers() : List<String>

    @Query("""SELECT DISTINCT container from downloads where id in (:ids)""")
    fun getDownloadContainersByIDs(ids: List<Long>) : List<String>


    @Query("UPDATE downloads set status = 'Processing' WHERE id in (:ids)")
    suspend fun updateItemsToProcessing(ids: List<Long>)


    @Query("SELECT * FROM downloads WHERE status = 'Processing' ORDER BY id LIMIT 1")
    fun getFirstProcessingDownloadFlow() : Flow<DownloadItem?>

    @Query("SELECT * FROM downloads WHERE status = 'Processing' ORDER BY queueOrder, id LIMIT :limit OFFSET :offset")
    fun getProcessingDownloadsListPaged(limit: Int, offset: Int) : List<DownloadItem>

    @Query("UPDATE downloads set downloadPath=:path WHERE status ='Processing'")
    suspend fun updateProcessingDownloadPath(path: String)

    @Query("UPDATE downloads set downloadPath=:path WHERE id in (:ids)")
    suspend fun updateDownloadPathByIDs(ids: List<Long>, path: String)

    @Query("UPDATE downloads set container=:cont WHERE status ='Processing'")
    suspend fun updateProcessingContainer(cont: String)

    @Query("UPDATE downloads set container=:cont WHERE id in (:ids)")
    suspend fun updateContainerByIds(ids: List<Long>, cont: String)

    @Query("SELECT * FROM downloads WHERE status='Active'")
    fun getActiveDownloadsList() : List<DownloadItem>

    @Query("SELECT * FROM downloads WHERE url=:url AND status='Processing'")
    fun getProcessingDownloadsByUrl(url: String) : List<DownloadItem>

    @Query("SELECT * FROM downloads WHERE url=:url AND status='Processing' AND id > :afterId ORDER BY id LIMIT :limit")
    fun getProcessingDownloadsByUrlPaged(url: String, afterId: Long, limit: Int) : List<DownloadItem>


    @Query("DELETE from downloads where status = 'Processing' AND url=:url")
    suspend fun deleteProcessingByUrl(url: String)

    @Query("SELECT * FROM downloads WHERE status in('Active','Queued', 'QueuedPaused', 'Scheduled') AND id > :afterId ORDER BY id LIMIT :limit")
    fun getActiveAndQueuedDownloadsListPaged(afterId: Long, limit: Int) : List<DownloadItem>

    @Query("UPDATE downloads SET status='Queued', downloadStartTime = -1 where status in ('Paused', 'QueuedPaused')")
    suspend fun resetPausedToQueued()

    @Query("UPDATE downloads SET status='Queued' WHERE status='Active'")
    suspend fun resetActiveToQueued()

    @Query("SELECT id FROM downloads WHERE status in('Active','Queued', 'QueuedPaused', 'Paused')")
    fun getActiveAndQueuedDownloadIDs() : List<Long>

    @Query("SELECT * FROM downloads WHERE status in('Active','Queued', 'QueuedPaused')")
    fun getActiveAndQueuedDownloads() : Flow<List<DownloadItem>>

    @RewriteQueriesToDropUnusedColumns
    @Query("""
        SELECT * FROM downloads WHERE status in ('Queued', 'QueuedPaused')
        AND $MATCHES_SEARCH
        ORDER BY queueOrder, id
    """)
    fun getQueuedDownloads(query: String = "") : PagingSource<Int, DownloadItemSimple>

    @Query("SELECT id, format FROM downloads WHERE status in ('Queued', 'QueuedPaused') AND id > :afterId AND $MATCHES_SEARCH ORDER BY id LIMIT :limit")
    fun getSelectedFormatFromQueuedPaged(afterId: Long, limit: Int, query: String) : List<DownloadIdFormat>

    @Query("""
        SELECT * FROM downloads 
        WHERE status in ('Queued', 'Scheduled') AND downloadStartTime <= :currentTime 
        ORDER BY downloadStartTime, queueOrder, id
        LIMIT 10
    """)
    fun getQueuedScheduledDownloadsUntil(currentTime: Long) : Flow<List<DownloadItem>>

    @Query("""
        SELECT * FROM downloads 
        WHERE status in ('Queued', 'Scheduled') AND downloadStartTime <= :currentTime 
        ORDER BY 
            CASE
                WHEN id in (:priorityItems) THEN 0
                ELSE 1
            END,
            downloadStartTime, queueOrder, id
        LIMIT 10
    """)
    fun getQueuedScheduledDownloadsUntilWithPriority(currentTime: Long, priorityItems: List<Long>) : Flow<List<DownloadItem>>

    @Query("SELECT * FROM downloads WHERE status in ('Queued', 'QueuedPaused') ORDER BY downloadStartTime, id LIMIT :limit OFFSET :offset")
    fun getQueuedDownloadsListPaged(limit: Int, offset: Int) : List<DownloadItem>


    @Query("SELECT * FROM downloads WHERE status='Scheduled' ORDER BY downloadStartTime, id LIMIT :limit OFFSET :offset")
    fun getScheduledDownloadsListPaged(limit: Int, offset: Int) : List<DownloadItem>


    @Query("SELECT id FROM downloads WHERE status in ('Queued', 'QueuedPaused') ORDER BY downloadStartTime, queueOrder, id")
    fun getQueuedDownloadsListIDs() : List<Long>

    @RewriteQueriesToDropUnusedColumns
    @Query("SELECT * FROM downloads WHERE status='Cancelled' AND $MATCHES_SEARCH ORDER BY id DESC")
    fun getCancelledDownloads(query: String = "") : PagingSource<Int, DownloadItemSimple>

    @Query("SELECT * FROM downloads WHERE status='Cancelled' AND id < :beforeId ORDER BY id DESC LIMIT :limit")
    fun getCancelledDownloadsListPaged(beforeId: Long, limit: Int) : List<DownloadItem>


    @RewriteQueriesToDropUnusedColumns
    @Query("SELECT * FROM downloads WHERE status='Error' AND $MATCHES_SEARCH ORDER BY id DESC")
    fun getErroredDownloads(query: String = "") : PagingSource<Int, DownloadItemSimple>

    @Query("SELECT * FROM downloads WHERE status='Error' AND id < :beforeId ORDER BY id DESC LIMIT :limit")
    fun getErroredDownloadsListPaged(beforeId: Long, limit: Int) : List<DownloadItem>



    @Query("SELECT id from downloads WHERE status='Scheduled' ORDER BY downloadStartTime, id DESC")
    fun getScheduledDownloadIDs(): List<Long>

    @RewriteQueriesToDropUnusedColumns
    @Query("SELECT * FROM downloads WHERE status='Saved' AND $MATCHES_SEARCH ORDER BY id DESC")
    fun getSavedDownloads(query: String = "") : PagingSource<Int, DownloadItemSimple>


    @Query("SELECT * FROM downloads WHERE status='Saved' AND id < :beforeId ORDER BY id DESC LIMIT :limit")
    fun getSavedDownloadsListPaged(beforeId: Long, limit: Int) : List<DownloadItem>


    @RewriteQueriesToDropUnusedColumns
    @Query("SELECT * FROM downloads WHERE status='Scheduled' AND $MATCHES_SEARCH ORDER BY downloadStartTime, id DESC")
    fun getScheduledDownloads(query: String = "") : PagingSource<Int, DownloadItemSimple>

    @Query("SELECT * FROM downloads WHERE id=:id LIMIT 1")
    fun getDownloadById(id: Long) : DownloadItem

    @Query("SELECT * FROM downloads WHERE id=:id LIMIT 1")
    fun getDownloadByIdFlow(id: Long) : Flow<DownloadItem?>

    @Query("SELECT * FROM downloads WHERE id=:id LIMIT 1")
    fun getNullableDownloadById(id: Long) : DownloadItem?

    @Query("SELECT * FROM downloads WHERE id IN (:ids)")
    fun getDownloadsByIds(ids: List<Long>) : List<DownloadItem>

    @Query("SELECT * FROM downloads WHERE id IN (:ids)")
    fun getDownloadsByIdsFlow(ids: List<Long>) : Flow<List<DownloadItem>>

    @Query("SELECT id FROM downloads ORDER BY id DESC LIMIT 1")
    fun getLastDownloadId(): Long

    @Query("SELECT status FROM downloads WHERE id=:id")
    fun checkStatus(id: Long) : DownloadRepository.Status?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insert(item: DownloadItem) : Long

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertAll(list: List<DownloadItem>) : List<Long>

    @Query("DELETE FROM downloads")
    suspend fun deleteAll()

    @Query("DELETE FROM downloads WHERE id=:id")
    suspend fun delete(id: Long)

    @Query("DELETE FROM downloads WHERE status='Cancelled'")
    suspend fun deleteCancelled()

    @Query("DELETE FROM downloads WHERE status='Error'")
    suspend fun deleteErrored()

    @Query("DELETE FROM downloads WHERE status in ('Queued', 'QueuedPaused')")
    suspend fun deleteQueued()

    @Query("DELETE FROM downloads WHERE status='Saved'")
    suspend fun deleteSaved()

    @Query("DELETE FROM downloads WHERE status='Processing'")
    suspend fun deleteProcessing()

    @Query("DELETE FROM downloads WHERE status='Duplicate'")
    suspend fun deleteWithDuplicateStatus()

    @Query("DELETE FROM downloads WHERE status='Scheduled'")
    suspend fun deleteScheduled()

    // paused and waiting items share a tab, and the same video scheduled for another time is not a duplicate
    @Query("""
        SELECT id, REPLACE(status, 'QueuedPaused', 'Queued') AS status, url, type, format, container, downloadSections, extraCommands,
            CASE status WHEN 'Scheduled' THEN downloadStartTime ELSE 0 END AS downloadStartTime
        FROM downloads WHERE status IN ('Queued', 'QueuedPaused', 'Scheduled', 'Cancelled', 'Error', 'Saved') AND url != '' ORDER BY id
    """)
    fun getDuplicateCandidates() : List<DownloadDuplicateCandidate>

    @Query("DELETE FROM downloads WHERE id in (:list)")
    suspend fun deleteAllWithIDs(list: List<Long>)

    @Query("UPDATE downloads SET status='Cancelled' WHERE status in('Queued','QueuedPaused','Active', 'Scheduled', 'Paused')")
    suspend fun cancelActiveQueued()

    @Query("DELETE FROM downloads WHERE status='Processing' AND id=:id")
    suspend fun deleteSingleProcessing(id: Long)

    @Upsert
    suspend fun update(item: DownloadItem) : Long

    @Transaction
    suspend fun updateAll(list: List<DownloadItem>) : List<DownloadItem> {
        val toReturn = mutableListOf<DownloadItem>()
        list.forEach {
            if (it.id > 0) {
                update(it)
            }else{
                it.id = insert(it)
            }
            toReturn.add(it)
        }

        return toReturn
    }

    @Query("UPDATE downloads set status=:status where id=:id")
    suspend fun setStatus(id: Long, status: String)

    @Query("UPDATE downloads set status=:status where id IN (:ids)")
    suspend fun setStatusMultiple(ids: List<Long>, status: String)

    @Update
    suspend fun updateWithoutUpsert(item: DownloadItem)

    @Query("UPDATE downloads SET logID=null")
    fun removeAllLogID()

    @Query("UPDATE downloads SET logID=null WHERE logID=:logID")
    fun removeLogID(logID: Long)

    @Upsert
    fun updateMultiple(items :List<DownloadItem>)

    @Query("SELECT * FROM downloads ORDER BY id DESC LIMIT 1")
    fun getLatest() : DownloadItem

    @Query("UPDATE downloads SET status='Queued' WHERE status='Processing'")
    suspend fun queueAllProcessing()


    @Query("SELECT * FROM downloads WHERE url=:url AND (status='Error' OR status='Cancelled') LIMIT 1")
    fun checkIfErrorOrCancelled(url: String) : DownloadItem

    @Query("SELECT * FROM downloads WHERE url=:url AND format=:format AND (status='Error' OR status='Cancelled') LIMIT 1")
    fun getUnfinishedByURLAndFormat(url: String, format: String) : DownloadItem


    @Query("SELECT COUNT(downloadStartTime) = 0 from downloads WHERE id in (:items) AND " +
            "CASE :inverted " +
            "WHEN :inverted = 'false' THEN downloadStartTime > :currentStartTime " +
            "WHEN :inverted = 'true' THEN downloadStartTime < :currentStartTime ELSE downloadStartTime < -1 END")
    fun checkAllQueuedItemsAreScheduledAfterNow(items: List<Long>, inverted: String, currentStartTime: Long) : Boolean


    @Query("Select id from downloads where id not in (:list) and status in (:status) AND $MATCHES_SEARCH")
    fun getDownloadIDsNotPresentInList(list: List<Long>, status: List<String>, query: String) : List<Long>

    @Query("Select url from downloads where status in (:status)")
    fun getURLsByStatus(status: List<String>) : List<String>

    @Query("Select id from downloads where status in (:status)")
    fun getIDsByStatus(status: List<String>) : List<Long>

    @Query("Select url from downloads where id in (:ids)")
    fun getURLsByID(ids: List<Long>) : List<String>

    @Query("UPDATE downloads SET downloadStartTime=0, status='Queued' where id in (:list)")
    suspend fun resetScheduleTimeForItems(list: List<Long>)

    @Query("UPDATE downloads SET downloadStartTime=0, status='Queued' WHERE status = 'Scheduled'")
    suspend fun resetScheduleTimeForAllScheduledItems()

    @Query("Update downloads SET status='Queued', downloadStartTime = 0 WHERE id in (:list)")
    suspend fun reQueueDownloadItems(list: List<Long>)

    @Query("Update downloads SET status='Saved' WHERE status='Processing'")
    suspend fun updateProcessingtoSavedStatus()

    @Query("SELECT COALESCE(MAX(queueOrder), 0) FROM downloads where status in ('Queued', 'QueuedPaused')")
    suspend fun getLastQueueOrder() : Int

    @Query("SELECT COALESCE(MIN(queueOrder), 0) FROM downloads where status in ('Queued', 'QueuedPaused')")
    suspend fun getFirstQueueOrder() : Int

    @Query("SELECT queueOrder FROM downloads where id=:id")
    suspend fun getQueueOrder(id: Long) : Int

    @Query("UPDATE downloads set queueOrder = queueOrder + 1 WHERE id=:id")
    suspend fun shiftQueueOrderDownForDownload(id: Long)

    @Query("UPDATE downloads set queueOrder = queueOrder - 1 WHERE id=:id")
    suspend fun shiftQueueOrderUpForDownload(id: Long)

    @Query("UPDATE downloads set queueOrder=:queueOrder WHERE id=:id")
    suspend fun updateQueueOrder(queueOrder: Int, id: Long)

    @Transaction
    suspend fun sortProcessingDownloads(sortBy: String, ascending: Boolean) {
        val items = Pagination.offset { limit, offset ->
            getProcessingDownloadsListPaged(limit, offset)
        }
        val sorted = when (sortBy.lowercase()) {
            "author" -> if (ascending) items.sortedBy { it.author.lowercase() } else items.sortedByDescending { it.author.lowercase() }
            "title" -> if (ascending) items.sortedBy { it.title.lowercase() } else items.sortedByDescending { it.title.lowercase() }
            "duration" -> {
                fun parseDurationSec(d: String): Long {
                    return try {
                        val parts = d.split(":").map { it.trim().toLongOrNull() ?: 0L }
                        when (parts.size) {
                            1 -> parts[0]
                            2 -> parts[0] * 60 + parts[1]
                            3 -> parts[0] * 3600 + parts[1] * 60 + parts[2]
                            else -> 0L
                        }
                    } catch (e: Exception) { 0L }
                }
                if (ascending) items.sortedBy { parseDurationSec(it.duration) } else items.sortedByDescending { parseDurationSec(it.duration) }
            }
            else -> if (ascending) items.sortedBy { it.id } else items.sortedByDescending { it.id }
        }
        var idx = 0
        sorted.forEach {
            updateQueueOrder(idx, it.id)
            idx++
        }
    }

    @Transaction
    suspend fun putAtTopOfQueue(ids: List<Long>) {
        val firstQueueOrder = getFirstQueueOrder()

        val downloads = getQueuedDownloadsListIDs()
        resetScheduleTimeForItems(ids)

        downloads.filter { !ids.contains(it) }.forEach {
            shiftQueueOrderDownForDownload(it)
        }
        ids.forEach { it ->
            updateQueueOrder(firstQueueOrder, it)
        }
    }

    @Transaction
    suspend fun putAtBottomOfQueue(ids: List<Long>) {
        val lastQueueOrder = getLastQueueOrder()

        val downloads = getQueuedDownloadsListIDs()
        resetScheduleTimeForItems(ids)

        downloads.filter { !ids.contains(it) }.forEach {
            shiftQueueOrderUpForDownload(it)
        }
        ids.forEach { it ->
            updateQueueOrder(lastQueueOrder, it)
        }
    }

    @Transaction
    suspend fun putQueueDownloadAtPosition(mutableIds: MutableList<Long>, startIdx: Int, endIdx: Int) {
        val baseOrder = if (startIdx == 0) {
            0
        } else {
            val previousItemId = mutableIds[startIdx - 1]
            getQueueOrder(previousItemId) + 1
        }

        for (i in startIdx..endIdx) {
            val idToUpdate = mutableIds[i]
            val newOrder = baseOrder + (i - startIdx)
            updateQueueOrder(newOrder, idToUpdate)
        }
    }

    @Query("Update downloads set rowNumber=:newNr where id=:id")
    suspend fun updateDownloadRowNumber(id: Long, newNr: Int)

    @Query("SELECT id from downloads WHERE id > :item1 AND id < :item2 AND status in (:statuses) AND $MATCHES_SEARCH ORDER BY id DESC")
    fun getIDsBetweenTwoItems(item1: Long, item2: Long, statuses: List<String>, query: String) : List<Long>

    @Query("SELECT id from downloads WHERE id > :item1 AND id < :item2 AND status in('Scheduled') AND $MATCHES_SEARCH ORDER BY downloadStartTime, id")
    fun getScheduledIDsBetweenTwoItems(item1: Long, item2: Long, query: String) : List<Long>


    @Query("UPDATE downloads set incognito=:incognito WHERE status='Processing'")
    suspend fun updateProcessingIncognito(incognito: Boolean)

    @Query("UPDATE downloads set incognito=:incognito WHERE id in (:ids)")
    suspend fun updateIncognitoByIDs(incognito: Boolean, ids: List<Long>)

    @Query("SELECT COUNT(id) FROM downloads WHERE status='Processing' AND incognito='1'")
    fun getProcessingAsIncognitoCount(): Int

    @Query("SELECT COUNT(id) FROM downloads WHERE status='Processing' AND incognito='1' and id in (:ids)")
    fun getProcessingAsIncognitoCountByIDs(ids: List<Long>): Int
}