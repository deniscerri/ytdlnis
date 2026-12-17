package com.deniscerri.ytdl

import com.deniscerri.ytdl.util.DuplicateDownloadLogic
import com.deniscerri.ytdl.util.PlaylistFilenameTemplate
import com.deniscerri.ytdl.util.RedownloadButtonLogic
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PlaylistOrderLogicTest {

    // Playlist index prefix (missing index numbers / ordering mix-up)

    @Test
    fun playlistItemGetsZeroPaddedIndexPrefix() {
        assertEquals(
            "%(playlist_index)02d - %(uploader).30B - %(title).170B",
            PlaylistFilenameTemplate.withPlaylistIndexPrefix(
                "%(uploader).30B - %(title).170B", playlistIndex = 3
            )
        )
    }

    @Test
    fun nonPlaylistItemTemplateIsUnchanged() {
        assertEquals(
            "%(title)s",
            PlaylistFilenameTemplate.withPlaylistIndexPrefix("%(title)s", playlistIndex = null)
        )
    }

    @Test
    fun blankTemplateIsUnchanged() {
        assertEquals("", PlaylistFilenameTemplate.withPlaylistIndexPrefix("", playlistIndex = 1))
    }

    @Test
    fun templateWithPlaylistIndexIsNotPrefixedTwice() {
        val template = "%(playlist_index)02d - %(title)s"
        assertEquals(
            template,
            PlaylistFilenameTemplate.withPlaylistIndexPrefix(template, playlistIndex = 1)
        )
        // Applying the prefix is idempotent, so retrying a failed item
        // that already has the prefix does not stack another one.
        val once = PlaylistFilenameTemplate.withPlaylistIndexPrefix("%(title)s", playlistIndex = 7)
        assertEquals(once, PlaylistFilenameTemplate.withPlaylistIndexPrefix(once, playlistIndex = 7))
    }

    @Test
    fun templateWithOtherOrderingFieldIsUnchanged() {
        for (template in listOf(
            "%(playlist_autonumber)s. %(title)s",
            "%(autonumber)d. %(title)s",
            "%(rownumber)s - %(title)s",
            "%(playlist_index,playlist_autonumber&{}. |)s%(title)s"
        )) {
            assertEquals(
                template,
                PlaylistFilenameTemplate.withPlaylistIndexPrefix(template, playlistIndex = 2)
            )
        }
    }

    @Test
    fun prefixGoesOnFileNamePartNotDirectoryPart() {
        assertEquals(
            "./%(playlist|)s/%(playlist_index)02d - %(title)s",
            PlaylistFilenameTemplate.withPlaylistIndexPrefix(
                "./%(playlist|)s/%(title)s", playlistIndex = 12
            )
        )
    }

    // Retry from the Failures tab

    @Test
    fun tappingRedownloadOnFailedItemRetriesDirectly() {
        assertEquals(
            RedownloadButtonLogic.Action.DOWNLOAD,
            RedownloadButtonLogic.clickAction("Error")
        )
    }

    @Test
    fun tappingRedownloadOnCancelledAndSavedDownloadsDirectly() {
        assertEquals(
            RedownloadButtonLogic.Action.DOWNLOAD,
            RedownloadButtonLogic.clickAction("Cancelled")
        )
        assertEquals(
            RedownloadButtonLogic.Action.DOWNLOAD,
            RedownloadButtonLogic.clickAction("Saved")
        )
    }

    @Test
    fun tappingButtonOnQueuedItemStillOpensConfigure() {
        assertEquals(
            RedownloadButtonLogic.Action.CONFIGURE,
            RedownloadButtonLogic.clickAction("Queued")
        )
        assertEquals(
            RedownloadButtonLogic.Action.CONFIGURE,
            RedownloadButtonLogic.clickAction("QueuedPaused")
        )
    }

    // Duplicate check must not block a retry with the item itself

    @Test
    fun itemIsNotDuplicateOfItself() {
        assertFalse(
            DuplicateDownloadLogic.isDuplicateCandidate(
                existingId = 42L, itemId = 42L, sameTypeAndUrl = true
            )
        )
    }

    @Test
    fun differentDownloadWithSameTypeAndUrlIsDuplicate() {
        assertTrue(
            DuplicateDownloadLogic.isDuplicateCandidate(
                existingId = 42L, itemId = 43L, sameTypeAndUrl = true
            )
        )
    }

    @Test
    fun newItemMatchingExistingDownloadIsDuplicate() {
        assertTrue(
            DuplicateDownloadLogic.isDuplicateCandidate(
                existingId = 42L, itemId = 0L, sameTypeAndUrl = true
            )
        )
    }

    @Test
    fun differentTypeOrUrlIsNotDuplicate() {
        assertFalse(
            DuplicateDownloadLogic.isDuplicateCandidate(
                existingId = 42L, itemId = 43L, sameTypeAndUrl = false
            )
        )
    }
}
