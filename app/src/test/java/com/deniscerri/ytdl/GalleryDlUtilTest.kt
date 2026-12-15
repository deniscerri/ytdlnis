package com.deniscerri.ytdl

import com.deniscerri.ytdl.database.enums.Engine
import com.deniscerri.ytdl.database.models.GalleryDlData
import com.deniscerri.ytdl.database.models.GalleryDlOptions
import com.deniscerri.ytdl.util.extractors.gallerydl.GalleryDlUtil
import com.deniscerri.ytdl.work.engine.GalleryDlEngine
import com.google.gson.Gson
import org.json.JSONArray
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class GalleryDlUtilTest {

    @Test
    fun searchUrlEncodesTheQueryAndFallsBackToTheFirstEngine() {
        // spaces as %20: every curated site reads it, while some treat + literally in paths (tumblr, tenor)
        assertEquals("https://wallhaven.cc/search?q=black%20cat%20%26%20dog", GalleryDlUtil.searchUrl("wallhaven", " black cat & dog "))
        assertEquals("https://www.tumblr.com/search/black%20cat", GalleryDlUtil.searchUrl("tumblr", "black cat"))
        assertEquals("https://www.pinterest.com/search/pins/?q=cat", GalleryDlUtil.searchUrl("gone", "cat"))
        assertEquals("https://www.pinterest.com/search/pins/?q=cat", GalleryDlUtil.searchUrl(null, "cat"))
    }

    @Test
    fun parsesFilesIntoOneResult() {
        // shape of real `gallery-dl -j` output: [2, dir-meta], [3, url, file-meta]
        val json = JSONArray("""
            [[2, {"category":"wikimedia","subcategory":"category","title":"Paintings of cats"}],
             [3, "https://x/a.jpg", {"category":"wikimedia","extension":"jpg","width":800,"height":600,"user":"Painter"}],
             [3, "https://x/b.mp4", {"category":"wikimedia","extension":"mp4"}]]
        """)
        val results = GalleryDlUtil.parseResults("https://in", json)
        assertEquals(1, results.size)
        val r = results[0]
        assertEquals(Engine.gallerydl, r.engine)
        assertEquals("Paintings of cats", r.title)
        assertEquals("https://x/a.jpg", r.thumb)
        assertEquals("wikimedia", r.website)
        val data = Gson().fromJson(r.engineData, GalleryDlData::class.java)
        assertEquals(listOf(1, 2), data.files.map { it.num })
        assertEquals(GalleryDlOptions.TYPE_VIDEO, data.files[1].type)
    }

    @Test
    fun queueMessagesBecomeChildResults() {
        val json = JSONArray("""
            [[6, "https://site/post/1", {"category":"site","description":"First post\nmore","user":{"name":"Ann"}}],
             [6, "https://site/post/2", {"category":"site","id":"2"}]]
        """)
        val results = GalleryDlUtil.parseResults("https://site/user", json)
        assertEquals(listOf("https://site/post/1", "https://site/post/2"), results.map { it.url })
        assertEquals("First post", results[0].title)
        assertEquals("Ann", results[0].author)
        assertEquals("site 2", results[1].title)
        assertTrue(results.all { it.playlistURL == "https://site/user" })
    }

    @Test
    fun marksPreviewAsTruncated() {
        val msgs = (1..GalleryDlUtil.PREVIEW_LIMIT + 1).joinToString(",") { """[3, "https://x/$it.png", {"extension":"png"}]""" }
        val r = GalleryDlUtil.parseResults("https://in", JSONArray("[$msgs]")).single()
        val data = Gson().fromJson(r.engineData, GalleryDlData::class.java)
        assertEquals(GalleryDlUtil.PREVIEW_LIMIT, data.files.size)
        assertTrue(data.truncated)
    }

    @Test
    fun inBandErrorWithNothingFoundThrows() {
        val json = JSONArray("""[[-1, {"error":"HttpError","message":"401 Unauthorized"}]]""")
        val e = runCatching { GalleryDlUtil.parseResults("https://in", json) }.exceptionOrNull()
        assertEquals("HttpError: 401 Unauthorized", e?.message)
    }

    @Test
    fun parseRangeOpenEndRunsToTotal() {
        assertEquals(listOf(1, 2, 3, 5, 9, 10), GalleryDlUtil.parseRange("1-3, 5,9-", 10))
        assertEquals(listOf<Int>(), GalleryDlUtil.parseRange("", 10))
    }

    @Test
    fun laterPagesContinueNumbering() {
        val json = JSONArray("""[[3, "https://x/a.jpg", {"extension":"jpg"}], [3, "https://x/b.jpg", {"extension":"jpg"}]]""")
        val r = GalleryDlUtil.parseResults("https://in", json, firstNum = 61).single()
        assertEquals(listOf(61, 62), Gson().fromJson(r.engineData, GalleryDlData::class.java).files.map { it.num })
    }

    @Test
    fun fileProgressCountsFilesNotMessages() {
        val p = GalleryDlEngine.FileProgress(4)
        assertEquals(25 to "1 / 4 · /a.jpg", p.onLine("/a.jpg"))
        assertEquals(25, p.onLine("[twitter][warning] slow down")!!.first)
        assertNull(p.onLine(""))
        assertEquals(50, p.onLine("/b.jpg")!!.first)
        // unknown total: count only, no percentage
        assertEquals(0 to "1 · /a.jpg", GalleryDlEngine.FileProgress(0).onLine("/a.jpg"))
    }

    @Test
    fun compressRangeRoundTrip() {
        assertEquals("1-3,5,7-9", GalleryDlUtil.compressRange(listOf(1, 2, 3, 5, 7, 8, 9)))
        assertEquals("4", GalleryDlUtil.compressRange(listOf(4)))
        assertEquals("", GalleryDlUtil.compressRange(listOf()))
        assertEquals(7, GalleryDlUtil.rangeCount(GalleryDlUtil.compressRange(listOf(1, 2, 3, 5, 7, 8, 9))))
    }

    @Test
    fun argsHelpers() {
        assertEquals(listOf("--filter", "width > 100", "-o", "a=b"), GalleryDlUtil.splitArgs("""--filter "width > 100" -o a=b"""))
        assertEquals(7, GalleryDlUtil.rangeCount("1-5, 8,10"))
        assertEquals(0, GalleryDlUtil.rangeCount("5-"))
        assertNull(GalleryDlUtil.filterExpression(listOf()))
        assertEquals("extension in ('mp4','webm','mkv','mov','m4v')", GalleryDlUtil.filterExpression(listOf(GalleryDlOptions.TYPE_VIDEO)))
    }
}
