package com.deniscerri.ytdl

import com.deniscerri.ytdl.database.enums.DownloadType
import com.deniscerri.ytdl.database.models.DownloadDuplicateCandidate
import com.deniscerri.ytdl.database.models.Format
import com.deniscerri.ytdl.database.models.duplicateIDs
import org.junit.Assert.assertEquals
import org.junit.Test

class DownloadDuplicatesTest {
    private val first = DownloadDuplicateCandidate(1, "Queued", "https://a.b/c", DownloadType.video, Format("137", url = "old"), "mp4", "", "", 0)

    @Test
    fun onlyCopiesAfterTheFirstAreDuplicates() {
        val items = listOf(
            first,
            first.copy(id = 2),
            first.copy(id = 3, format = Format("137", url = "new", filesize = 5)),
            first.copy(id = 4, status = "Saved"),
            first.copy(id = 5, type = DownloadType.audio),
            first.copy(id = 6, format = Format("136")),
            first.copy(id = 7, downloadSections = "*0-10"),
            first.copy(id = 8, extraCommands = "--embed-thumbnail"),
            first.copy(id = 9, downloadStartTime = 100)
        )
        assertEquals(listOf(2L, 3L), items.duplicateIDs())
    }
}
