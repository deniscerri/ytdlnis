package com.deniscerri.ytdl.util.extractors.gallerydl

import com.deniscerri.ytdl.database.repository.ResultRepository
import android.content.Context
import androidx.preference.PreferenceManager
import com.deniscerri.ytdl.core.RuntimeManager
import com.deniscerri.ytdl.core.models.YTDLRequest
import com.deniscerri.ytdl.database.DBManager
import com.deniscerri.ytdl.database.enums.DownloadType
import com.deniscerri.ytdl.database.enums.Engine
import com.deniscerri.ytdl.database.models.DownloadItem
import com.deniscerri.ytdl.database.models.GalleryDlData
import com.deniscerri.ytdl.database.models.GalleryDlOptions
import com.deniscerri.ytdl.database.models.GalleryFile
import com.deniscerri.ytdl.database.models.matchingUrl
import com.deniscerri.ytdl.database.models.ResultItem
import com.deniscerri.ytdl.database.models.parseData
import com.deniscerri.ytdl.database.models.toJson
import com.deniscerri.ytdl.util.FileUtil
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.net.URLEncoder

class GalleryDlUtil(private val context: Context) {
    private val prefs = PreferenceManager.getDefaultSharedPreferences(context)
    private val commandTemplateDao by lazy { DBManager.getInstance(context).commandTemplateDao }

    /**
     * One ResultItem for the files directly under [url], plus one per child page (e.g. each post of a profile).
     * Child pages carry no file list yet; it is fetched when their card opens.
     */
    /**
     * [firstFile] > 1 fetches the next page of a gallery's files for the preview grid.
     * [onLog] gets gallery-dl's log lines (e.g. the requests it makes) while it runs.
     */
    suspend fun getResults(url: String, firstFile: Int = 1, onLog: ((String) -> Unit)? = null): List<ResultItem> =
        fetch(url, firstFile, onLog)?.let { parseResults(url, it, firstFile) } ?: emptyList()

    /** Searches [engine]'s site (a gallery_search_engine value) for [query], one result per post, from the one holding [firstFile]. */
    suspend fun search(engine: String?, query: String, firstFile: Int = 1, onLog: ((String) -> Unit)? = null): List<ResultItem> {
        val site = searchSite(engine)
        val safe = prefs.getBoolean("gallery_safe_search", true)
        val url = site.url(query, safe)
        return fetch(url, firstFile, onLog)?.let { parsePosts(url, it, site, safe) } ?: emptyList()
    }

    /** gallery-dl's -j messages for [url]'s files from [firstFile] on, null when it printed none. */
    private suspend fun fetch(url: String, firstFile: Int, onLog: ((String) -> Unit)?): JSONArray? {
        val request = YTDLRequest(url)
            .addOption("-j")
            .addOption("--range", "$firstFile-${firstFile + PREVIEW_LIMIT}")
        if (onLog != null) request.addOption("-v")
        addNetworkOptions(request)
        commandTemplateDao.getAllTemplatesAsDataFetchingExtraCommands(Engine.gallerydl).matchingUrl(url).forEach {
            request.addCommands(splitArgs(it.content))
        }
        val out = StringBuilder()
        RuntimeManager.runKillable { processId ->
            RuntimeManager.executeGalleryDl(request, processId, onErrLine = onLog) { _, _, line -> out.append(line).append('\n') }
        }
        val start = out.indexOf("[")
        if (start < 0) return null
        return JSONArray(out.substring(start))
    }

    suspend fun getFiles(url: String, firstFile: Int = 1): GalleryDlData? =
        getResults(url, firstFile).firstOrNull { it.url == url }?.parseData() as? GalleryDlData

    fun defaultOptions() = GalleryDlOptions(
        layout = prefs.getString("gallery_layout", GalleryDlOptions.LAYOUT_DEFAULT)!!,
        bundle = prefs.getString("gallery_bundle", "")!!,
        fileTypes = prefs.getStringSet("gallery_file_types", emptySet())!!.toList(),
        writeMetadata = prefs.getBoolean("gallery_write_metadata", false)
    )

    fun buildRequest(item: DownloadItem): YTDLRequest {
        // like yt-dlp, files land in the item's cache folder first and the worker moves them to the download path
        val outDir = File(FileUtil.getCacheDownloadsPath(context), item.id.toString())
        val o = item.galleryOptions
        val request = when {
            item.url.isBlank() -> YTDLRequest(listOf())
            item.url.endsWith(".txt") -> YTDLRequest(listOf()).addOption("-i", item.url)
            else -> YTDLRequest(item.url)
        }
        // shared storage refuses : ? * etc. in file names (folders pass), so the move out of the cache would fail
        request.addOption("-o", "path-restrict=windows")

        if (item.type == DownloadType.command) {
            request.addOption("-d", outDir.absolutePath)
            addNetworkOptions(request)
            request.addCommands(splitArgs(item.format.format_note))
            return request
        }

        when (o.layout) {
            GalleryDlOptions.LAYOUT_FLAT -> request.addOption("-D", outDir.absolutePath)
            GalleryDlOptions.LAYOUT_POST -> request.addOption("-D", File(outDir, safeName(item.title.ifBlank { item.url })).absolutePath)
            else -> request.addOption("-d", outDir.absolutePath)
        }
        if (o.range.isNotBlank()) request.addOption("--range", o.range)
        filterExpression(o.fileTypes)?.let { request.addOption("--filter", it) }
        when (o.bundle) {
            "zip" -> request.addOption("--zip")
            "cbz" -> request.addOption("--cbz")
        }
        if (prefs.getString("prevent_duplicate_downloads", "") == "download_archive") {
            request.addOption("--download-archive", FileUtil.getGalleryDlArchivePath(context))
        }
        if (o.writeMetadata) request.addOption("--write-metadata")
        if (prefs.getBoolean("no_part", false)) request.addOption("--no-part")
        // yt-dlp's --mtime (the Last-Modified time) is what gallery-dl does by default, so only turning it off needs a flag
        if (!prefs.getBoolean("mtime", false)) request.addOption("--no-mtime")
        addNetworkOptions(request)
        if (item.extraCommands.isNotBlank()) request.addCommands(splitArgs(item.extraCommands))
        return request
    }

    private fun addNetworkOptions(request: YTDLRequest) {
        if (prefs.getBoolean("use_cookies", false)) {
            FileUtil.getCookieFile(context) { request.addOption("--cookies", it) }
            if (prefs.getBoolean("use_header", false)) {
                prefs.getString("useragent_header", "")?.takeIf { it.isNotBlank() }?.let { request.addOption("--user-agent", it) }
            }
        }
        prefs.getString("proxy", "")?.takeIf { it.isNotBlank() }?.let { request.addOption("--proxy", it) }
        if (prefs.getBoolean("force_ipv4", false)) request.addOption("-4")
        prefs.getString("limit_rate", "")?.takeIf { it.isNotBlank() }?.let { request.addOption("-r", it) }
        prefs.getString("retries", "")?.takeIf { it.isNotBlank() }?.let { request.addOption("-R", it) }
        prefs.getString("socket_timeout", "")?.takeIf { it.isNotBlank() }?.let { request.addOption("--http-timeout", it) }
        if (prefs.getBoolean("no_check_certificates", false)) request.addOption("--no-check-certificate")
    }

    companion object {
        /** Files per preview page; the card loads further pages on demand. */
        const val PREVIEW_LIMIT = 60

        private const val MSG_ERROR = -1
        private const val MSG_DIRECTORY = 2
        private const val MSG_URL = 3
        private const val MSG_QUEUE = 6

        /**
         * [postUrl] gives a post's own page from its metadata, so the result downloads all its files; null links its first file.
         * [cover] gives a picture for a post without images, e.g. a video.
         * [safeSuffix] on the link or [isMature] on a file's metadata keeps mature posts out of a safe search.
         */
        class SearchSite(
            private val template: String,
            private val safeSuffix: String = "",
            val isMature: (JSONObject) -> Boolean = { false },
            val cover: (JSONObject) -> String? = { null },
            val postUrl: (JSONObject) -> String? = { null }
        ) {
            fun url(query: String, safe: Boolean) =
                template.format(URLEncoder.encode(query.trim(), "UTF-8").replace("+", "%20")) + if (safe) safeSuffix else ""
        }

        private fun JSONObject.text(key: String) = optString(key).takeIf { it.isNotBlank() && it != "null" }

        private val SEARCH_SITES = linkedMapOf(
            // logged out searches hide the pin ids
            "pinterest" to SearchSite("https://www.pinterest.com/search/pins/?q=%s",
                cover = { it.optJSONObject("images")?.optJSONObject("474x")?.text("url") }),
            "tumblr" to SearchSite("https://www.tumblr.com/search/%s") { it.text("post_url") },
            "deviantart" to SearchSite("https://www.deviantart.com/search?q=%s", isMature = { it.optBoolean("is_mature") }) { it.text("url") },
            // what the site shows by default; gallery-dl's api key brings its account's looser settings
            "wallhaven" to SearchSite("https://wallhaven.cc/search?q=%s", safeSuffix = "&purity=100&categories=110") { kw -> kw.text("id")?.let { "https://wallhaven.cc/w/$it" } },
            "flickr" to SearchSite("https://www.flickr.com/search/?text=%s") { kw ->
                val owner = kw.optJSONObject("owner")?.text("nsid")
                kw.text("id")?.takeIf { owner != null }?.let { "https://www.flickr.com/photos/$owner/$it" }
            },
            "artstation" to SearchSite("https://www.artstation.com/search?query=%s", isMature = { it.optBoolean("hide_as_adult") }) { it.text("permalink") },
            "tenor" to SearchSite("https://tenor.com/search/%s") { it.text("itemurl") },
            "safebooru" to SearchSite("https://safebooru.org/index.php?page=post&s=list&tags=%s", safeSuffix = "%20rating:safe") { kw ->
                kw.text("id")?.let { "https://safebooru.org/index.php?page=post&s=view&id=$it" }
            }
        )

        /** A post of a search, which [parsePosts] links to the search page; a collection's children have its title instead. */
        fun ResultItem.isSearchPost() = engine == Engine.gallerydl && playlistTitle == ResultRepository.YTDLNIS_SEARCH && !playlistURL.isNullOrBlank()

        /** By gallery_search_engine value; an unknown one falls back to the first site. */
        fun searchSite(engine: String?) = SEARCH_SITES[engine] ?: SEARCH_SITES.values.first()

        /**
         * One result per post of a search, as gallery-dl starts each post (or each image of one, e.g. artstation) with a directory message.
         * A [safe] search drops a post with any mature file, as its download would take them all.
         * Without any post (e.g. the search failed) the messages are read as one gallery, which reports the errors.
         */
        fun parsePosts(searchUrl: String, messages: JSONArray, site: SearchSite, safe: Boolean): List<ResultItem> {
            val posts = linkedMapOf<String, MutableList<JSONArray>>()
            var directory: JSONArray? = null
            var post = mutableListOf<JSONArray>()
            var files = 0
            for (i in 0 until messages.length()) {
                val m = messages.optJSONArray(i) ?: continue
                if (m.optInt(0) == MSG_DIRECTORY) directory = m
                if (m.optInt(0) != MSG_URL) continue
                if (directory != null) {
                    // a "ytdl:" stream needs youtube-dl inside gallery-dl, which is not bundled; the plain link falls back to yt-dlp
                    post = posts.getOrPut(site.postUrl(metadata(m)) ?: m.optString(1).removePrefix("ytdl:")) { mutableListOf() }
                    post.add(directory)
                    directory = null
                }
                post.add(m)
                files++
            }
            if (posts.isEmpty()) return parseResults(searchUrl, messages)
            // the next page starts with this one's last file: a post it starts is left to that page, any other goes on there
            val cutPost = post.takeIf { files > PREVIEW_LIMIT }
            if (cutPost?.size == 2) posts.values.remove(cutPost)
            return posts.filterValues { post -> !safe || post.none { site.isMature(metadata(it)) } }.flatMap { (url, post) ->
                parseResults(url, JSONArray(post), cut = post === cutPost).map {
                    it.copy(playlistURL = searchUrl, thumb = it.thumb.ifBlank { site.cover(metadata(post.last())).orEmpty() })
                }
            }
        }

        private fun metadata(message: JSONArray) = message.optJSONObject(message.length() - 1) ?: JSONObject()

        fun filterExpression(types: List<String>): String? {
            if (types.isEmpty() || types.containsAll(GalleryDlOptions.FILE_TYPES)) return null
            val exts = types.flatMap { GalleryDlOptions.EXTENSIONS[it].orEmpty() }
            return "extension in (${exts.joinToString(",") { "'$it'" }})"
        }

        /** Shell-like split that keeps "quoted args" together, e.g. --filter "width > 100". */
        fun splitArgs(s: String): List<String> =
            Regex(""""([^"]*)"|'([^']*)'|(\S+)""").findAll(s).map { m ->
                m.groups[1]?.value ?: m.groups[2]?.value ?: m.value
            }.toList()

        /** Number of indices in a --range like "1-5,8". 0 when open-ended or unparsable. */
        fun rangeCount(range: String): Int = range.split(",").sumOf { part ->
            val bounds = part.trim().split("-").map { it.trim().toIntOrNull() }
            when {
                bounds.size == 1 && bounds[0] != null -> 1
                bounds.size == 2 && bounds[0] != null && bounds[1] != null && bounds[1]!! >= bounds[0]!! -> bounds[1]!! - bounds[0]!! + 1
                else -> return 0
            }
        }

        /** "1-3,5,7-9" from sorted file numbers, the inverse of [parseRange]. */
        fun compressRange(nums: List<Int>): String {
            if (nums.isEmpty()) return ""
            val parts = mutableListOf<String>()
            var start = nums[0]
            var prev = nums[0]
            for (n in nums.drop(1) + Int.MIN_VALUE) {
                if (n == prev + 1) { prev = n; continue }
                parts.add(if (start == prev) "$start" else "$start-$prev")
                start = n
                prev = n
            }
            return parts.joinToString(",")
        }

        /** File numbers a --range selects; an open end ("5-") runs to [total]. */
        fun parseRange(range: String, total: Int): List<Int> = range.split(",").flatMap { part ->
            val b = part.trim().split("-").map { it.trim().toIntOrNull() }
            when {
                b.size == 1 && b[0] != null -> listOf(b[0]!!)
                b.size == 2 && b[0] != null -> (b[0]!!..(b[1] ?: total)).toList()
                else -> listOf()
            }
        }

        fun safeName(s: String) = s.replace(Regex("[\\\\/:*?\"<>|\\n\\r]"), "_").trim().take(120)

        /** Pure parsing of gallery-dl -j output, kept separate so it can be unit tested. */
        fun parseResults(inputUrl: String, messages: JSONArray, firstNum: Int = 1, cut: Boolean = false): List<ResultItem> {
            val files = mutableListOf<GalleryFile>()
            var meta: JSONObject? = null
            val children = mutableListOf<ResultItem>()
            val errors = mutableListOf<String>()

            for (i in 0 until messages.length()) {
                val m = messages.optJSONArray(i) ?: continue
                val kw = metadata(m)
                when (m.optInt(0)) {
                    MSG_DIRECTORY -> if (meta == null) meta = kw
                    MSG_URL -> {
                        if (meta == null) meta = kw
                        files.add(GalleryFile(
                            url = m.optString(1),
                            ext = kw.optString("extension"),
                            width = kw.optInt("width"),
                            height = kw.optInt("height"),
                            num = firstNum + files.size
                        ))
                    }
                    MSG_QUEUE -> children.add(resultItem(m.optString(1), kw, GalleryDlData(kw.optString("category"), kw.optString("subcategory"))))
                    MSG_ERROR -> errors.add("${kw.optString("error")}: ${kw.optString("message")}")
                }
            }
            // gallery-dl -j reports failures (e.g. a login wall) inside the json and still exits 0
            if (files.isEmpty() && children.isEmpty() && errors.isNotEmpty()) throw Exception(errors.joinToString("\n"))

            val results = mutableListOf<ResultItem>()
            if (files.isNotEmpty()) {
                val m = meta ?: JSONObject()
                val truncated = cut || files.size > PREVIEW_LIMIT
                val data = GalleryDlData(m.optString("category"), m.optString("subcategory"), files.take(PREVIEW_LIMIT), truncated)
                results.add(resultItem(inputUrl, m, data))
            }
            if (children.isNotEmpty()) {
                val parentTitle = meta?.let { title(it) } ?: inputUrl
                children.forEach { it.playlistTitle = parentTitle; it.playlistURL = inputUrl }
                results.addAll(children)
            }
            return results
        }

        private fun resultItem(url: String, kw: JSONObject, data: GalleryDlData) = ResultItem(
            id = 0,
            url = url,
            title = title(kw),
            author = author(kw),
            duration = "",
            thumb = data.files.firstOrNull { it.type == GalleryDlOptions.TYPE_IMAGE }?.url ?: "",
            website = kw.optString("category"),
            playlistTitle = "",
            urls = "",
            chapters = null,
            engine = Engine.gallerydl,
            engineData = data.toJson()
        )

        private fun title(kw: JSONObject): String {
            val text = listOf("title", "description", "content", "caption", "auto_alt_text", "filename")
                .map { kw.optString(it).trim() }
                .firstOrNull { it.isNotBlank() && it != "null" }
            return text?.lineSequence()?.first()?.take(120)
                ?: listOf(kw.optString("category"), kw.optString("id")).filter { it.isNotBlank() }.joinToString(" ")
        }

        private fun author(kw: JSONObject): String {
            for (key in listOf("author", "user", "artist", "uploader", "owner", "username")) {
                when (val v = kw.opt(key)) {
                    is String -> if (v.isNotBlank()) return v
                    is JSONObject -> listOf("name", "nick", "username", "account")
                        .map { v.optString(it) }.firstOrNull { it.isNotBlank() }?.let { return it }
                }
            }
            return ""
        }
    }
}
