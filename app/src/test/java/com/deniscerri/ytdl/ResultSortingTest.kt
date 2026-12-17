package com.deniscerri.ytdl

import com.deniscerri.ytdl.database.ResultSortOrder
import com.deniscerri.ytdl.database.ResultSortType
import com.deniscerri.ytdl.database.ResultSorting
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ResultSortingTest {

    @Test
    fun relevanceKeepsOriginalOrderAndCanReverseIt() {
        assertEquals(
            "creationTime ASC, id ASC",
            ResultSorting.orderByClause(ResultSortType.RELEVANCE, ResultSortOrder.ASC)
        )
        assertEquals(
            "creationTime DESC, id DESC",
            ResultSorting.orderByClause(ResultSortType.RELEVANCE, ResultSortOrder.DESC)
        )
    }

    @Test
    fun titleAndAuthorSortCaseInsensitivelyWithBlanksLast() {
        val title = ResultSorting.orderByClause(ResultSortType.TITLE, ResultSortOrder.ASC)
        assertTrue(title.startsWith("(title IS NULL OR TRIM(title) = '') ASC"))
        assertTrue(title.contains("title COLLATE NOCASE ASC"))

        val author = ResultSorting.orderByClause(ResultSortType.AUTHOR, ResultSortOrder.DESC)
        assertTrue(author.startsWith("(author IS NULL OR TRIM(author) = '') ASC"))
        assertTrue(author.contains("author COLLATE NOCASE DESC"))
    }

    @Test
    fun durationSortsBySecondsWithUnknownLast() {
        val clause = ResultSorting.orderByClause(ResultSortType.DURATION, ResultSortOrder.ASC)
        // Unknown durations (empty/LIVE/-1/non-numeric) become NULL and go last
        assertTrue(clause.contains("GLOB '*[^0-9:]*'"))
        assertTrue(clause.contains("IS NULL) ASC"))
        // "10:00" must not sort before "2:00": minutes are converted to seconds
        assertTrue(clause.contains("* 60"))
        assertTrue(clause.contains("* 3600"))
    }

    @Test
    fun queriesFilterByPlaylistWithBoundArgument() {
        val (sql, args) = ResultSorting.idsQuery("My Playlist", ResultSortType.TITLE, ResultSortOrder.ASC)
        assertTrue(sql.startsWith("SELECT id FROM results WHERE playlistTitle LIKE '%' || ? || '%' ORDER BY "))
        assertEquals(listOf("My Playlist"), args.toList())

        val (paginatedSql, _) =
            ResultSorting.paginatedQuery("", ResultSortType.RELEVANCE, ResultSortOrder.ASC)
        assertTrue(paginatedSql.startsWith("SELECT * FROM results "))
    }

    @Test
    fun selectingNewTypeStartsAscendingAndReselectingFlips() {
        assertEquals(
            ResultSortType.TITLE to ResultSortOrder.ASC,
            ResultSorting.nextSort(ResultSortType.RELEVANCE, ResultSortOrder.DESC, ResultSortType.TITLE)
        )
        assertEquals(
            ResultSortType.TITLE to ResultSortOrder.DESC,
            ResultSorting.nextSort(ResultSortType.TITLE, ResultSortOrder.ASC, ResultSortType.TITLE)
        )
        assertEquals(
            ResultSortType.TITLE to ResultSortOrder.ASC,
            ResultSorting.nextSort(ResultSortType.TITLE, ResultSortOrder.DESC, ResultSortType.TITLE)
        )
    }

    @Test
    fun idsBetweenFollowsDisplayOrder() {
        val ids = listOf(10L, 30L, 20L, 40L, 50L)
        assertEquals(listOf(30L, 20L), ResultSorting.idsBetween(ids, 10L, 40L))
        // Selection order does not matter
        assertEquals(listOf(30L, 20L), ResultSorting.idsBetween(ids, 40L, 10L))
        assertEquals(emptyList<Long>(), ResultSorting.idsBetween(ids, 10L, 30L))
        assertEquals(emptyList<Long>(), ResultSorting.idsBetween(ids, 10L, 10L))
        assertEquals(emptyList<Long>(), ResultSorting.idsBetween(ids, 10L, 999L))
    }
}
