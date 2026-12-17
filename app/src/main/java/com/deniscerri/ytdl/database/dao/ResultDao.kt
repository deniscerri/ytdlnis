package com.deniscerri.ytdl.database.dao

import androidx.paging.PagingSource
import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.RawQuery
import androidx.room.Transaction
import androidx.room.Update
import androidx.sqlite.db.SupportSQLiteQuery
import com.deniscerri.ytdl.database.models.ResultItem
import kotlinx.coroutines.flow.Flow

@Dao
interface ResultDao {
    @Query("SELECT * FROM results order by creationTime, id")
    fun getResults() : Flow<List<ResultItem>>

    @Query("SELECT * FROM results")
    fun getResultsFlow() : Flow<List<ResultItem>>

    // Filtered by playlist and ordered by the selected sort; see ResultSorting.
    @RawQuery(observedEntities = [ResultItem::class])
    fun getPaginatedFilteredSorted(query: SupportSQLiteQuery): PagingSource<Int, ResultItem>

    @RawQuery(observedEntities = [ResultItem::class])
    fun getFilteredListIdsSorted(query: SupportSQLiteQuery): List<Long>

    @Query("SELECT * FROM results WHERE playlistTitle LIKE '%' || :playlistName || '%' order by creationTime, id LIMIT 1")
    fun getFirstMatchingResult(playlistName: String) : ResultItem?

    @Query("SELECT DISTINCT playlistTitle FROM results WHERE playlistTitle IS NOT NULL AND playlistTitle != ''")
    fun getDistinctPlaylistNamesFlow(): Flow<List<String>>

    @Query("SELECT COUNT(id) FROM results")
    fun getCount() : Flow<Int>

    @Query("SELECT COUNT(id) FROM results")
    fun getCountInt() :Int

    @Query("SELECT * FROM results LIMIT 1")
    fun getFirstResult() : ResultItem?

    @Query("SELECT * FROM results ORDER BY id DESC LIMIT 1")
    fun getLastResult(): ResultItem

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insert(item: ResultItem) : Long

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertMultiple(items: List<ResultItem>) : List<Long>

    @Transaction
    suspend fun insertMultipleNoDuplicates(items: List<ResultItem>) : List<Long> {
        return insertMultiple(items.filter { getResultByURL(it.url) == null })
    }

    @Query("SELECT * FROM results WHERE id IN (:ids)")
    fun getAllByIDs(ids: List<Long>) : List<ResultItem>

    @Query("SELECT * FROM results WHERE id > :afterId ORDER BY id LIMIT :limit")
    fun getAllPaged(afterId: Long, limit: Int) : List<ResultItem>


    @Update(onConflict = OnConflictStrategy.REPLACE)
    suspend fun update(item: ResultItem)

    @Query("UPDATE results SET title = :title WHERE id = :id AND url = :url")
    suspend fun updateTitle(id: Long, url: String, title: String)

    @Query("DELETE FROM results")
    suspend fun deleteAll()

    @Query("DELETE FROM results WHERE id=:id")
    suspend fun delete(id: Long)

    @Query("DELETE FROM results WHERE url=:url")
    suspend fun deleteByUrl(url: String)

    @Query("SELECT * FROM results WHERE url=:url LIMIT 1")
    fun getResultByURL(url: String) : ResultItem?

    @Query("SELECT url FROM results")
    fun getURLs() : List<String>

    @Query("SELECT * FROM results WHERE url=:url")
    fun getAllByURL(url: String) : List<ResultItem>

    @Query("SELECT * FROM results where id=:id LIMIT 1")
    fun getResultByID(id: Long): ResultItem?

    @Query("UPDATE results SET creationTime = :creationTime where id = :id")
    fun updateCreationTime(id: Long, creationTime: Long)

    @Query("SELECT MIN(creationTime) FROM results WHERE id IN (:ids)")
    fun getMinCreationTime(ids: List<Long>): Long?

    @Transaction
    fun reorder(ids: List<Long>) {
        val base = getMinCreationTime(ids) ?: return
        ids.forEachIndexed { index, id -> updateCreationTime(id, base + index) }
    }
}