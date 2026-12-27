package com.deniscerri.ytdl

import com.deniscerri.ytdl.util.FileUtil
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

/** A finished download on its way to its folder */
class MoveFilesTest {
    @get:Rule val folder = TemporaryFolder()

    private fun write(root: File, path: String, text: String) = File(root, path).apply { parentFile!!.mkdirs(); writeText(text) }

    @Test
    fun filesAndSubfoldersArrive() {
        val from = folder.newFolder("cache"); val to = File(folder.root, "Videos")
        write(from, "a.mp4", "video"); write(from, "Album/b.mp3", "song"); write(from, "a.mp4.ytdl", "x"); write(from, "empty.txt", "")
        val percents = mutableListOf<Int>()
        val moved = FileUtil.moveDirectly(from, to) { percents.add(it) }!!
        assertEquals(setOf("a.mp4", "Album/b.mp3"), moved.map { File(it).relativeTo(to).path }.toSet())
        assertEquals("song", File(to, "Album/b.mp3").readText())
        assertFalse(File(from, "a.mp4").exists())
        assertFalse(File(to, "a.mp4.ytdl").exists())
        assertEquals(100, percents.last())
    }

    @Test
    fun anExistingFileIsNotReplaced() {
        // the folder has the file's own name too: only the file gets a number
        val from = folder.newFolder("cache"); val to = folder.newFolder("Song")
        write(to, "Song.mp3", "old"); write(from, "Song.mp3", "new")
        assertEquals(listOf(File(to, "Song (1).mp3").absolutePath), FileUtil.moveDirectly(from, to) {})
        assertEquals("old", File(to, "Song.mp3").readText())
        assertEquals("new", File(to, "Song (1).mp3").readText())
    }

    @Test
    fun aFolderThatCantBeWrittenLeavesTheFiles() {
        val from = folder.newFolder("cache"); write(from, "a.mp4", "video")
        assertNull(FileUtil.moveDirectly(from, File(write(folder.root, "file", "x"), "inside")) {})
        assertTrue(File(from, "a.mp4").exists())
    }
}
