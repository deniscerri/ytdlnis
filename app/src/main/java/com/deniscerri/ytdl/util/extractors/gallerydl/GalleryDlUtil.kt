package com.deniscerri.ytdl.util.extractors.gallerydl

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
    suspend fun getResults(url: String, firstFile: Int = 1, onLog: ((String) -> Unit)? = null): List<ResultItem> {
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
        if (start < 0) return emptyList()
        return parseResults(url, JSONArray(out.substring(start)), firstFile)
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

        private val SEARCH_URLS = linkedMapOf(
            "pinterest" to "https://www.pinterest.com/search/pins/?q=%s",
            "tumblr" to "https://www.tumblr.com/search/%s",
            "deviantart" to "https://www.deviantart.com/search?q=%s",
            "wallhaven" to "https://wallhaven.cc/search?q=%s",
            "flickr" to "https://www.flickr.com/search/?text=%s",
            "artstation" to "https://www.artstation.com/search?query=%s",
            "tenor" to "https://tenor.com/search/%s",
            "safebooru" to "https://safebooru.org/index.php?page=post&s=list&tags=%s"
        )

        /** The search page of [engine] for [query]; an unknown engine falls back to the first one. */
        fun searchUrl(engine: String?, query: String): String =
            (SEARCH_URLS[engine] ?: SEARCH_URLS.values.first()).format(URLEncoder.encode(query.trim(), "UTF-8").replace("+", "%20"))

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
        fun parseResults(inputUrl: String, messages: JSONArray, firstNum: Int = 1): List<ResultItem> {
            val files = mutableListOf<GalleryFile>()
            var meta: JSONObject? = null
            val children = mutableListOf<ResultItem>()
            val errors = mutableListOf<String>()

            for (i in 0 until messages.length()) {
                val m = messages.optJSONArray(i) ?: continue
                val kw = m.optJSONObject(m.length() - 1) ?: JSONObject()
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
                val truncated = files.size > PREVIEW_LIMIT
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
            val text = listOf("title", "description", "content", "caption", "filename")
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
