package com.deniscerri.ytdl

import androidx.room.Room
import androidx.sqlite.db.SimpleSQLiteQuery
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.deniscerri.ytdl.database.Converters
import com.deniscerri.ytdl.database.DBManager
import com.deniscerri.ytdl.database.ResultSortOrder
import com.deniscerri.ytdl.database.ResultSortType
import com.deniscerri.ytdl.database.ResultSorting
import com.deniscerri.ytdl.database.models.ResultItem
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class ResultSortingInstrumentedTest {

    private lateinit var db: DBManager

    private fun item(
        id: Long,
        title: String,
        author: String,
        duration: String,
        playlistTitle: String = "YTDLNIS_SEARCH",
        creationTime: Long = id
    ) = ResultItem(
        id = id,
        url = "https://example.com/$id",
        title = title,
        author = author,
        duration = duration,
        thumb = "",
        website = "test",
        playlistTitle = playlistTitle,
        urls = "",
        chapters = null,
        creationTime = creationTime
    )

    private fun sortedIds(
        playlistTitle: String = "",
        type: ResultSortType,
        order: ResultSortOrder
    ): List<Long> {
        val (sql, args) = ResultSorting.idsQuery(playlistTitle, type, order)
        return db.resultDao.getFilteredListIdsSorted(SimpleSQLiteQuery(sql, args))
    }

    @Before
    fun setUp() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        db = Room.inMemoryDatabaseBuilder(context, DBManager::class.java)
            .addTypeConverter(Converters())
            .allowMainThreadQueries()
            .build()
        runBlocking {
            db.resultDao.insertMultiple(
                listOf(
                    item(1, "banana", "Zed", "10:00"),
                    item(2, "Apple", "amy", "2:00"),
                    item(3, "cherry", "", "1:02:03"),
                    item(4, "", "Bob", ""),
                    item(5, "date", "amy", "LIVE"),
                    item(6, "fig", "Bob", "90"),
                    item(7, "grape", "Zed", "-1", playlistTitle = "Other Playlist")
                )
            )
        }
    }

    @After
    fun tearDown() {
        db.close()
    }

    @Test
    fun relevanceIsInsertionOrder() {
        assertEquals(
            listOf(1L, 2L, 3L, 4L, 5L, 6L, 7L),
            sortedIds(type = ResultSortType.RELEVANCE, order = ResultSortOrder.ASC)
        )
        assertEquals(
            listOf(7L, 6L, 5L, 4L, 3L, 2L, 1L),
            sortedIds(type = ResultSortType.RELEVANCE, order = ResultSortOrder.DESC)
        )
    }

    @Test
    fun titleSortIsCaseInsensitiveWithBlanksLast() {
        assertEquals(
            listOf(2L, 1L, 3L, 5L, 6L, 7L, 4L),
            sortedIds(type = ResultSortType.TITLE, order = ResultSortOrder.ASC)
        )
        assertEquals(
            listOf(7L, 6L, 5L, 3L, 1L, 2L, 4L),
            sortedIds(type = ResultSortType.TITLE, order = ResultSortOrder.DESC)
        )
    }

    @Test
    fun authorSortKeepsOriginalOrderOnTies() {
        assertEquals(
            listOf(2L, 5L, 4L, 6L, 1L, 7L, 3L),
            sortedIds(type = ResultSortType.AUTHOR, order = ResultSortOrder.ASC)
        )
    }

    @Test
    fun durationSortUsesSecondsNotLexicalOrder() {
        // 90s < 2:00 < 10:00 < 1:02:03, unknown durations last in original order
        assertEquals(
            listOf(6L, 2L, 1L, 3L, 4L, 5L, 7L),
            sortedIds(type = ResultSortType.DURATION, order = ResultSortOrder.ASC)
        )
        assertEquals(
            listOf(3L, 1L, 2L, 6L, 4L, 5L, 7L),
            sortedIds(type = ResultSortType.DURATION, order = ResultSortOrder.DESC)
        )
    }

    @Test
    fun playlistFilterStillApplies() {
        assertEquals(
            listOf(7L),
            sortedIds("Other Playlist", ResultSortType.TITLE, ResultSortOrder.ASC)
        )
        assertEquals(
            listOf(2L, 1L, 3L, 5L, 6L, 4L),
            sortedIds("YTDLNIS_SEARCH", ResultSortType.TITLE, ResultSortOrder.ASC)
        )
    }
}
