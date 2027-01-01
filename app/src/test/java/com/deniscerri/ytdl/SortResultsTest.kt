package com.deniscerri.ytdl

import com.deniscerri.ytdl.database.models.ResultItem
import com.deniscerri.ytdl.database.models.sortedIDs
import org.junit.Assert.assertEquals
import org.junit.Test

class SortResultsTest {
    private fun item(id: Long, title: String, author: String, duration: String) =
        ResultItem(id, "", title, author, duration, "", "", "", urls = "", chapters = null)

    private val items = listOf(
        item(3, "cherry", "Lena", "1:02:03"),
        item(1, "Banana", "mike", "10:00"),
        item(2, "apple", "adam", "2:00"),
    )

    @Test
    fun `sorts results by title, author, duration and found order`() {
        assertEquals(listOf(2L, 1L, 3L), items.sortedIDs("title"))
        assertEquals(listOf(2L, 3L, 1L), items.sortedIDs("author"))
        assertEquals(listOf(2L, 1L, 3L), items.sortedIDs("duration"))
        assertEquals(listOf(1L, 2L, 3L), items.sortedIDs("date"))
    }

    @Test
    fun `descending keeps the found order for ties`() {
        assertEquals(listOf(3L, 1L, 2L), items.sortedIDs("title", descending = true))
        val sameAuthor = items.map { it.copy(author = "Lena") }.sortedBy { it.id }
        assertEquals(listOf(1L, 2L, 3L), sameAuthor.sortedIDs("author", descending = true))
    }
}
