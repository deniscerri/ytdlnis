package com.deniscerri.ytdl

import com.deniscerri.ytdl.util.DuplicateFinder
import com.deniscerri.ytdl.util.DuplicateFinder.Entry
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class DuplicateFinderTest {

    private fun history(id: Long, url: String, type: String = "video", format: String = "137", command: String = "") =
        Entry(id, DuplicateFinder.historyKey(url, type, format, command))

    private fun download(
        id: Long, section: String = "queued", url: String = "https://example.com/watch?v=1",
        type: String = "video", format: String = "137", sections: String = "", extra: String = ""
    ) = Entry(id, DuplicateFinder.downloadKey(section, url, type, format, sections, extra))

    @Test
    fun noDuplicatesReturnsEmpty() {
        assertEquals(emptyList<Long>(), DuplicateFinder.duplicateIdsToRemove(emptyList()))
        assertEquals(
            emptyList<Long>(),
            DuplicateFinder.duplicateIdsToRemove(
                listOf(history(1, "https://example.com/a"), history(2, "https://example.com/b"))
            )
        )
    }

    @Test
    fun restoredCopiesAreRemovedKeepingTheOriginal() {
        // Restoring the same backup twice: same entry, fresh larger ids.
        val entries = listOf(
            history(10, "https://example.com/watch?v=1"),
            history(25, "https://example.com/watch?v=1"),
            history(40, "https://example.com/watch?v=1")
        )
        assertEquals(listOf(25L, 40L), DuplicateFinder.duplicateIdsToRemove(entries))
    }

    @Test
    fun keepsSmallestIdRegardlessOfInputOrder() {
        val entries = listOf(
            history(40, "https://example.com/watch?v=1"),
            history(10, "https://example.com/watch?v=1"),
            history(25, "https://example.com/watch?v=1")
        )
        assertEquals(listOf(25L, 40L), DuplicateFinder.duplicateIdsToRemove(entries))
    }

    @Test
    fun sameUrlDifferentTypeOrFormatOrCommandIsNotDuplicate() {
        val entries = listOf(
            history(1, "https://example.com/watch?v=1", type = "video", format = "137"),
            history(2, "https://example.com/watch?v=1", type = "audio", format = "140"),
            history(3, "https://example.com/watch?v=1", type = "video", format = "248"),
            history(4, "https://example.com/watch?v=1", type = "video", format = "137", command = "--download-sections *0-10")
        )
        assertEquals(emptyList<Long>(), DuplicateFinder.duplicateIdsToRemove(entries))
    }

    @Test
    fun blankUrlsNeverMatchEachOther() {
        val entries = listOf(history(1, ""), history(2, "   "), history(3, ""))
        assertEquals(emptyList<Long>(), DuplicateFinder.duplicateIdsToRemove(entries))
        assertNull(DuplicateFinder.normalizeUrl("  "))
    }

    @Test
    fun urlNormalizationIgnoresWhitespaceAndSchemeHostCaseOnly() {
        assertEquals(
            "https://example.com/Watch?v=AbC",
            DuplicateFinder.normalizeUrl("  HTTPS://EXAMPLE.COM/Watch?v=AbC ")
        )
        val entries = listOf(
            history(1, "https://example.com/watch?v=1"),
            history(2, " HTTPS://Example.Com/watch?v=1 "),
            // Different query value: a different video, must be kept.
            history(3, "https://example.com/watch?v=2")
        )
        assertEquals(listOf(2L), DuplicateFinder.duplicateIdsToRemove(entries))
    }

    @Test
    fun queueDuplicatesOnlyMatchWithinTheSameSection() {
        val entries = listOf(
            download(1, section = "queued"),
            download(2, section = "queued"),
            download(3, section = "cancelled"),
            download(4, section = "saved"),
            download(5, section = "cancelled")
        )
        assertEquals(listOf(2L, 5L), DuplicateFinder.duplicateIdsToRemove(entries))
    }

    @Test
    fun queueCutsAndExtraCommandsAreNotDuplicates() {
        val entries = listOf(
            download(1),
            download(2, sections = "*0-10"),
            download(3, extra = "--embed-thumbnail"),
            download(4, type = "audio", format = "140")
        )
        assertEquals(emptyList<Long>(), DuplicateFinder.duplicateIdsToRemove(entries))
    }

    @Test
    fun sameIdListedTwiceIsNotRemoved() {
        val entry = history(7, "https://example.com/watch?v=1")
        assertEquals(emptyList<Long>(), DuplicateFinder.duplicateIdsToRemove(listOf(entry, entry)))
    }
}
