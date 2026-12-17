package com.deniscerri.ytdl.database.repository

import androidx.paging.PagingSource
import com.deniscerri.ytdl.database.DBManager.SORTING
import com.deniscerri.ytdl.database.Pagination
import com.deniscerri.ytdl.database.dao.HistoryDao
import com.deniscerri.ytdl.database.enums.DownloadType
import com.deniscerri.ytdl.database.models.HistoryItem
import com.deniscerri.ytdl.database.viewmodel.HistoryViewModel
import com.deniscerri.ytdl.util.DuplicateFinder
import com.deniscerri.ytdl.util.FileUtil
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.collectLatest
import java.io.File

class HistoryRepository(private val historyDao: HistoryDao) {
    val items : Flow<List<HistoryItem>> = historyDao.getAllHistory()
    val websites : Flow<List<String>> = historyDao.getWebsites()
    val count : Flow<Int> = historyDao.getCount()

    enum class HistorySortType {
        DATE, TITLE, AUTHOR, FILESIZE
    }

    fun getItem(id: Long) : HistoryItem? {
        return historyDao.getHistoryItem(id)
    }

    fun getAll() : List<HistoryItem> {
        return Pagination.keysetAsc({ it.id }) { afterId, limit ->
            historyDao.getAllHistoryListPaged(afterId, limit)
        }
    }

    fun getAllByURL(url: String) : List<HistoryItem> {
        return historyDao.getAllHistoryByURL(url)
    }

    fun getAllByURLAndType(url: String, type: DownloadType) : List<HistoryItem> {
        return historyDao.getAllHistoryByURLAndType(url, type)
    }

    data class HistoryIDsAndPaths(
        val id: Long,
        val downloadPath: List<String>
    )

    fun getFilteredIDs (query : String, type : String, site : String, sortType: HistorySortType, sort: SORTING, statusFilter: HistoryViewModel.HistoryStatus) : List<Long> {
        var filtered = when(sortType){
            HistorySortType.DATE ->  historyDao.getHistoryIDsSortedByTime(query, type, site, sort.toString())
            HistorySortType.TITLE ->  historyDao.getHistoryIDsSortedByTitle(query, type, site, sort.toString())
            HistorySortType.AUTHOR ->  historyDao.getHistoryIDsSortedByAuthor(query, type, site, sort.toString())
            HistorySortType.FILESIZE -> historyDao.getHistoryIDsSortedByFilesize(query, type, site, sort.toString())
        }

        when(statusFilter) {
            HistoryViewModel.HistoryStatus.DELETED -> {
                filtered = filtered.filter { it.downloadPath.any { it2 -> !FileUtil.exists(it2) } }
            }
            HistoryViewModel.HistoryStatus.NOT_DELETED -> {
                filtered = filtered.filter { it.downloadPath.any { it2 -> FileUtil.exists(it2) } }
            }
            else -> {}
        }
        return filtered.map { it.id }
    }

    fun getPaginatedSource(query : String, type : String, site : String, sortType: HistorySortType, sort: SORTING) : PagingSource<Int, HistoryItem> {
        val source = when(sortType){
            HistorySortType.DATE ->  historyDao.getHistorySortedByTimePaginated(query, type, site, sort.toString())
            HistorySortType.TITLE ->  historyDao.getHistorySortedByTitlePaginated(query, type, site, sort.toString())
            HistorySortType.AUTHOR ->  historyDao.getHistorySortedByAuthorPaginated(query, type, site, sort.toString())
            HistorySortType.FILESIZE ->  {
                historyDao.getHistorySortedByFilesizePaginated(query, type, site, sort.toString())
            }
        }

        return source
    }


    suspend fun insert(item: HistoryItem){
        historyDao.insert(item)
    }

    suspend fun delete(item: HistoryItem, deleteFile: Boolean){
        historyDao.delete(item.id)
        if (deleteFile){
            item.downloadPath.forEach {
                FileUtil.deleteFile(it)
            }
        }
    }

    suspend fun deleteAll(deleteFile: Boolean = false){
        if (deleteFile){
            getAll().forEach { item ->
                item.downloadPath.forEach {
                    FileUtil.deleteFile(it)
                }
            }
        }
        historyDao.deleteAll()
    }

    suspend fun deleteAllWithIDs(ids: List<Long>, deleteFile: Boolean = false){
        if (deleteFile){
            ids.chunked(100).forEach { chunks ->
                historyDao.getAllHistoryByIDs(chunks).forEach { item ->
                    item.downloadPath.forEach {
                        FileUtil.deleteFile(it)
                    }
                }
            }

        }
        ids.chunked(100).forEach { chunks ->
            historyDao.deleteAllByIDs(chunks)
        }

    }

    suspend fun deleteAllWithIDsCheckFiles(ids: List<Long>){
        val idsToDelete = mutableListOf<Long>()
        ids.chunked(100).forEach { chunks ->
            historyDao.getAllHistoryByIDs(chunks).forEach { item ->
                val filesNotPresent = item.downloadPath.all { !File(it).exists() && it.isNotBlank()}
                if (filesNotPresent) {
                    idsToDelete.add(item.id)
                }
            }
        }

        if (idsToDelete.isNotEmpty()) {
            idsToDelete.chunked(100).forEach { chunked ->
                historyDao.deleteAllByIDs(chunked)
            }

        }
    }

    data class HistoryItemDownloadPaths(
        val downloadPath: List<String>
    )

    fun getDownloadPathsFromIDs(ids: List<Long>) : List<List<String>> {
        val res : MutableList<List<String>> = mutableListOf()
        ids.chunked(500).forEach { chunks ->
            val tmp = historyDao.getDownloadPathsFromIDs(chunks)
            res.addAll(tmp.map { it.downloadPath })
        }
        return res
    }

    fun getURLsFromIDs(ids: List<Long>) : List<String> {
        val res : MutableList<String> = mutableListOf()
        ids.chunked(500).forEach { chunks ->
            val tmp = historyDao.getURLsFromIDs(chunks)
            res.addAll(tmp)
        }
        return res
    }

    /** Ids of duplicate history entries, e.g. from restoring a backup twice. */
    fun findDuplicateIDs() : List<Long> {
        return DuplicateFinder.duplicateIdsToRemove(getAll().map { item ->
            DuplicateFinder.Entry(
                item.id,
                DuplicateFinder.historyKey(item.url, item.type.toString(), item.format.format_id, item.command)
            )
        })
    }

    /**
     * Removes duplicate history entries, keeping one copy of each.
     * Downloaded files are never deleted: the kept entry may point to the
     * same file as a removed duplicate.
     * Returns how many entries were removed.
     */
    suspend fun deleteDuplicates() : Int {
        val ids = findDuplicateIDs()
        ids.chunked(100).forEach { chunks ->
            historyDao.deleteAllByIDs(chunks)
        }
        return ids.size
    }

    suspend fun update(item: HistoryItem){
        historyDao.update(item)
    }

    suspend fun clearDeletedHistory(){
        items.collectLatest {
            it.forEach { item ->
                if (item.downloadPath.all { path -> !FileUtil.exists(path) }){
                    historyDao.delete(item.id)
                }
            }
        }
    }

}