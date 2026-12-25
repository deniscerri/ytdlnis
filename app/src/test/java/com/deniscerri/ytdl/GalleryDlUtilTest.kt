package com.deniscerri.ytdl

import com.deniscerri.ytdl.database.enums.Engine
import com.deniscerri.ytdl.database.models.GalleryDlData
import com.deniscerri.ytdl.database.models.GalleryDlOptions
import com.deniscerri.ytdl.database.models.parseData
import com.deniscerri.ytdl.ui.adapter.GalleryPreviewAdapter
import com.deniscerri.ytdl.util.extractors.gallerydl.GalleryDlUtil
import com.deniscerri.ytdl.util.extractors.gallerydl.GalleryDlUtil.Companion.SearchSite
import com.deniscerri.ytdl.work.engine.GalleryDlEngine
import com.google.gson.Gson
import org.json.JSONArray
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class GalleryDlUtilTest {

    @Test
    fun searchUrlEncodesTheQueryAndFallsBackToTheFirstSite() {
        // spaces as %20: every curated site reads it, while some treat + literally in paths (tumblr, tenor)
        assertEquals("https://wallhaven.cc/search?q=black%20cat%20%26%20dog", GalleryDlUtil.searchSite("wallhaven").url(" black cat & dog ", safe = false))
        assertEquals("https://wallhaven.cc/search?q=cat&purity=100&categories=110", GalleryDlUtil.searchSite("wallhaven").url("cat", safe = true))
        assertEquals("https://www.tumblr.com/search/black%20cat", GalleryDlUtil.searchSite("tumblr").url("black cat", safe = true))
        assertEquals("https://www.pinterest.com/search/pins/?q=cat", GalleryDlUtil.searchSite("gone").url("cat", safe = true))
        assertEquals("https://www.pinterest.com/search/pins/?q=cat", GalleryDlUtil.searchSite(null).url("cat", safe = true))
    }

    @Test
    fun theImageStripIsAsHighAsItsTallestImageNeeds() {
        assertEquals(200, GalleryPreviewAdapter.stripHeight(listOf(2f), 400, 450)) // landscape: no taller than itself
        assertEquals(450, GalleryPreviewAdapter.stripHeight(listOf(2f, 0.5f), 400, 450)) // a tall one stops at the limit
        assertEquals(400, GalleryPreviewAdapter.stripHeight(listOf(), 400, 450)) // sizes not known yet
    }

    @Test
    fun splitsASearchIntoOneResultPerPost() {
        // shape of a real wallhaven search: a directory message before each post's files
        val json = JSONArray("""
            [[2, {"category":"wallhaven","id":"aa"}], [3, "https://w/aa.jpg", {"category":"wallhaven","id":"aa","extension":"jpg"}],
             [2, {"category":"wallhaven","id":"bb"}], [3, "https://w/bb1.jpg", {"category":"wallhaven","id":"bb","extension":"jpg"}],
                                                      [3, "https://w/bb2.png", {"category":"wallhaven","id":"bb","extension":"png"}]]
        """)
        val results = GalleryDlUtil.parsePosts("https://search", json, GalleryDlUtil.searchSite("wallhaven"), safe = true)
        assertEquals(listOf("https://wallhaven.cc/w/aa", "https://wallhaven.cc/w/bb"), results.map { it.url })
        assertEquals(listOf(1, 2), (results[1].parseData() as GalleryDlData).files.map { it.num })

        // without a post page the result links its file
        assertEquals("https://w/aa.jpg", GalleryDlUtil.parsePosts("https://search", json, SearchSite("%s"), safe = true).first().url)

        // a video post: its stream without the youtube-dl prefix, and the site's cover as its picture
        val video = JSONArray("""[[2, {"category":"pinterest"}], [3, "ytdl:https://v/a.m3u8", {"category":"pinterest","extension":"mp4","cover":"https://i/a.jpg"}]]""")
        val post = GalleryDlUtil.parsePosts("https://search", video, SearchSite("%s", cover = { it.optString("cover") }), safe = true).single()
        assertEquals("https://v/a.m3u8", post.url)
        assertEquals("https://i/a.jpg", post.thumb)
    }

    @Test(expected = Exception::class)
    fun aFailedSearchReportsItsError() {
        GalleryDlUtil.parsePosts("https://search", JSONArray("""[[-1, {"error":"HttpError","message":"429"}]]"""), SearchSite("%s"), safe = true)
    }

    @Test
    fun mergesTheImagesOfAPostAndDropsItWhenOneIsMature() {
        // shape of a real artstation search: a directory message before each image
        fun image(post: String, num: Int, adult: Boolean): String {
            val kw = """{"category":"artstation","permalink":"https://a/$post","extension":"jpg","hide_as_adult":$adult}"""
            return """[2, $kw], [3, "https://i/$post$num.jpg", $kw]"""
        }
        val json = JSONArray("[${image("x", 1, false)}, ${image("x", 2, false)}, ${image("y", 1, false)}, ${image("y", 2, true)}]")
        fun search(safe: Boolean) = GalleryDlUtil.parsePosts("https://search", json, GalleryDlUtil.searchSite("artstation"), safe)

        assertEquals(listOf("https://a/x", "https://a/y"), search(safe = false).map { it.url })
        val post = search(safe = true).single()
        assertEquals("https://a/x", post.url)
        assertEquals(listOf(1 to "https://i/x1.jpg", 2 to "https://i/x2.jpg"), (post.parseData() as GalleryDlData).files.map { it.num to it.url })
    }

    @Test
    fun aPostOnThePageEndIsTruncatedOrLeftToTheNextPage() {
        fun search(vararg posts: Pair<String, Int>): List<Pair<String, Boolean>> {
            val messages = posts.flatMap { (post, images) ->
                val kw = """{"category":"artstation","permalink":"https://a/$post","extension":"jpg"}"""
                (1..images).map { """[2, $kw], [3, "https://i/$post$it.jpg", $kw]""" }
            }
            return GalleryDlUtil.parsePosts("https://search", JSONArray("[${messages.joinToString()}]"), GalleryDlUtil.searchSite("artstation"), safe = true)
                .map { it.url.last().toString() to (it.parseData() as GalleryDlData).truncated }
        }
        assertEquals(listOf("x" to false, "y" to true), search("x" to 24, "y" to 37))
        assertEquals(listOf("x" to false), search("x" to 60, "y" to 1))
        assertEquals(listOf("x" to false, "y" to false), search("x" to 24, "y" to 36))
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
