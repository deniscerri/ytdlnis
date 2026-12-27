package com.deniscerri.ytdl.util.extractors.ytdlp

import android.annotation.SuppressLint
import android.content.Context
import android.content.SharedPreferences
import android.os.Handler
import android.os.Looper
import android.util.Log
import android.util.Patterns
import android.widget.Toast
import androidx.preference.PreferenceManager
import com.afollestad.materialdialogs.utils.MDUtil.getStringArray
import com.anggrayudi.storage.extension.count
import com.deniscerri.ytdl.R
import com.deniscerri.ytdl.core.RuntimeManager
import com.deniscerri.ytdl.core.models.YTDLRequest
import com.deniscerri.ytdl.database.dao.CommandTemplateDao
import com.deniscerri.ytdl.database.enums.DownloadType
import com.deniscerri.ytdl.database.enums.MetadataTag
import com.deniscerri.ytdl.database.models.ChapterItem
import com.deniscerri.ytdl.database.models.DownloadItem
import com.deniscerri.ytdl.database.models.Format
import com.deniscerri.ytdl.database.models.ResultItem
import com.deniscerri.ytdl.database.models.YoutubeGeneratePoTokenItem
import com.deniscerri.ytdl.database.models.YoutubePlayerClientItem
import com.deniscerri.ytdl.database.viewmodel.ResultViewModel
import com.deniscerri.ytdl.util.BgUtilsPoTokenGeneratorUtil
import com.deniscerri.ytdl.util.extractors.newpipe.potoken.WebPoTokenServer
import com.deniscerri.ytdl.util.extractors.lyrics.LyricsUtil
import com.deniscerri.ytdl.util.Extensions.getIDFromYoutubeURL
import com.deniscerri.ytdl.util.Extensions.getIntByAny
import com.deniscerri.ytdl.util.Extensions.getStringByAny
import com.deniscerri.ytdl.util.Extensions.isSoundCloudURL
import com.deniscerri.ytdl.util.Extensions.isURL
import com.deniscerri.ytdl.util.Extensions.isYoutubeURL
import com.deniscerri.ytdl.util.Extensions.isYoutubeWatchVideosURL
import com.deniscerri.ytdl.util.Extensions.readJsonValue
import com.deniscerri.ytdl.util.Extensions.toStringDuration
import com.deniscerri.ytdl.util.FileNameCleaner
import com.deniscerri.ytdl.util.FileUtil
import com.deniscerri.ytdl.util.XheAacConverter
import com.deniscerri.ytdl.util.FormatUtil
import com.deniscerri.ytdl.util.MetaCdn
import com.deniscerri.ytdl.util.QuickFormats
import com.deniscerri.ytdl.util.SiteImages
import com.deniscerri.ytdl.util.SocialMediaUtil
import com.google.gson.Gson
import com.google.gson.JsonParser
import com.google.gson.Strictness
import com.google.gson.reflect.TypeToken
import com.google.gson.stream.JsonReader
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.job
import kotlin.coroutines.cancellation.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import org.json.JSONTokener
import java.io.File
import java.io.InputStreamReader
import java.lang.reflect.Type
import java.nio.charset.StandardCharsets
import java.util.Locale
import java.util.StringJoiner
import java.util.UUID
import java.util.zip.CRC32

class YTDLPUtil(private val context: Context, private val commandTemplateDao: CommandTemplateDao) {
    private var sharedPreferences: SharedPreferences = PreferenceManager.getDefaultSharedPreferences(context)
    private val formatUtil = FormatUtil(context)
    private val handler = Handler(Looper.getMainLooper())

    private fun YTDLRequest.applyDefaultOptionsForFetchingData(url: String?) {
        addOption("--skip-download")
        addOption("--quiet")
        addOption("--ignore-errors")
        addOption("--no-warnings")
        // YTindir: the weak network mode tries a stalled request again 5 times, waiting longer each time
        // (1, 2, 4... up to 10 s), instead of once
        val lowData = isLowDataMode()
        addOption("-R", if (lowData) "5" else "1")
        if (lowData) {
            addOption("--extractor-retries", "5")
            addOption("--retry-sleep", "http:exp=1:10")
            addOption("--retry-sleep", "extractor:exp=1:10")
        }

        val compatOptions = mutableListOf("manifest-filesize-approx")
        if (url?.isYoutubeURL() == true) {
            compatOptions.add("no-youtube-unavailable-videos")
        }
        addOption("--compat-options", compatOptions.joinToString(","))

        // YTindir: 15 seconds (was 5): on a slow network a request that stalled for 5 seconds was dropped and
        // started again from nothing, so reading a link took longer or failed (yt-dlp's own default is 20)
        // (the weak network mode waits at least 30 seconds for a request that sends nothing)
        val socketTimeout = sharedPreferences.getString("socket_timeout", "15")!!.ifEmpty { "15" }
            .let { if (lowData) maxOf(it.toIntOrNull() ?: 15, 30).toString() else it }
        addOption("--socket-timeout", socketTimeout)

        if (sharedPreferences.getBoolean("force_ipv4", false)){
            addOption("-4")
        }

        if (useCookiesFor(url)){
            FileUtil.getCookieFile(context){
                addOption("--cookies", it)
            }

            val useHeader = sharedPreferences.getBoolean("use_header", false)
            val header = sharedPreferences.getString("useragent_header", "")
            if (useHeader && !header.isNullOrBlank()){
                addOption("--add-header","User-Agent:${header}")
            } else instagramLoginUserAgent(url)?.let { addOption("--user-agent", it) }
        }

        val proxy = sharedPreferences.getString("proxy", "")
        if (proxy!!.isNotBlank()){
            addOption("--proxy", proxy)
        }
        addOption("-P", FileUtil.getCachePath(context) + "/tmp")
        // YTindir: yt-dlp's cache, as the downloads use it: YouTube's player and its solved challenges are kept,
        // so reading a link does not download the player (some MB) and solve it again every time, which
        // took long, above all on a slow network
        addOption("--cache-dir", FileUtil.getCacheYTDLPPath(context))
        // YTindir: our extractor plugins (Instagram stories) also read the post, not only download it
        addOption("--plugin-dirs", FileUtil.getBundledYTDLPPluginsPath(context))

        if (sharedPreferences.getBoolean("no_check_certificates", false)) {
            addOption("--no-check-certificates")
        }

        var extraCommands = commandTemplateDao.getAllTemplatesAsDataFetchingExtraCommands()

        extraCommands = if (url != null) {
            extraCommands.filter {
                it.urlRegex.any { u -> Regex(u).containsMatchIn(url) } ||
                it.urlRegex.isEmpty()
            }
        }else{
            extraCommands.filter { it.urlRegex.isEmpty() }
        }

        if (extraCommands.isNotEmpty()){
            //addCommands(extraCommands.split(" ", "\t", "\n"))
            addConfig(extraCommands.joinToString(" ") { it.content })
        }
    }

    /**
     * YTindir: Instagram's website gives a lower bitrate HE-AAC audio (about 64 kbps); its app API (as
     * the app reads posts, which needs a logged-in account in the cookies) has better audio (xHE-AAC,
     * or the AAC of its single-file videos), but its best video streams are AV1, HEVC or HDR VP9. So
     * the video stays the website's and only the app's audio is downloaded after it and put in its place
     * (see downloadInstagramAppAudio and XheAacConverter).
     */
    fun canUseInstagramAppAudio(url: String): Boolean = canUseInstagramAppAudio(context, url)

    /** The app's audio for a post: the file (null when nothing came) and what was tried, for the log */
    class InstagramAppAudio(val file: File?, val note: String)

    /**
     * Downloads the post's best audio through Instagram's app API into [dir]. The app's DASH audio
     * comes first; when it isn't xHE-AAC and is under [GOOD_APP_AUDIO_KBPS] (often the same ~64 kbps
     * HE-AAC as the website's), the app's own single-file video (what the app and Piko save, its AAC
     * at about 120-150 kbps) is downloaded too when [allowVideo], and the better of the two is kept.
     */
    suspend fun downloadInstagramAppAudio(url: String, dir: File, processId: String, allowVideo: Boolean = true): InstagramAppAudio {
        dir.deleteRecursively()
        dir.mkdirs()
        val notes = mutableListOf<String>()
        fun describe(info: XheAacConverter.AacInfo?) = info?.let { "${it.label} ${it.kbps}k" } ?: "no AAC"

        lastAppApiAnswer = null
        val dash = downloadFromInstagramApp(url, dir, "ba[vcodec=none]", "app_audio")
        val dashInfo = dash.getOrNull()?.let { XheAacConverter.inspectAac(it) }
        lastAppApiAnswer?.let { notes.add("app API answered as $it") }
        notes.add("DASH: " + (dash.exceptionOrNull()?.let { "failed (${it.message?.lineSequence()?.lastOrNull { l -> l.isNotBlank() }?.take(600)})" } ?: describe(dashInfo)))
        // the app API refused the post: asking it again for the video would only add requests
        val refused = dash.exceptionOrNull()?.message?.contains("app API gave no post") == true
        if (dashInfo != null && (dashInfo.isXhe || dashInfo.kbps >= GOOD_APP_AUDIO_KBPS) || !allowVideo) {
            return InstagramAppAudio(dash.getOrNull()?.takeIf { dashInfo != null }, notes.joinToString("; "))
        }

        // the app's progressive (single file) videos, not its DASH ones
        val single = if (refused) Result.failure(IllegalStateException("skipped, the app API refused the post"))
            else downloadFromInstagramApp(url, dir, "b[format_id!*=dash][vcodec!=none]/b[format_id!*=dash]", "app_video")
        val singleInfo = single.getOrNull()?.let { XheAacConverter.inspectAac(it) }
        notes.add("video: " + (single.exceptionOrNull()?.let { "failed (${it.message?.lineSequence()?.lastOrNull { l -> l.isNotBlank() }?.take(600)})" } ?: describe(singleInfo)))
        // (the website's single-file video has the same audio as its DASH: not tried)
        val candidates = listOf(
            dash.getOrNull()?.let { f -> dashInfo?.let { f to it } },
            single.getOrNull()?.let { f -> singleInfo?.let { f to it } }
        )
        val best = candidates.filterNotNull().maxByOrNull { it.second.kbps }?.first
        return InstagramAppAudio(best, notes.joinToString("; "))
    }

    private suspend fun downloadFromInstagramApp(url: String, dir: File, format: String, name: String, app: Boolean = true): Result<File> = runCatching {
        val request = YTDLRequest(url)
        FileUtil.getCookieFile(context) { request.addOption("--cookies", it) }
        // our Instagram story plugin too (stories get the app's audio the same way)
        request.addOption("--plugin-dirs", FileUtil.getBundledYTDLPPluginsPath(context))
        if (app) {
            request.addOption("--extractor-args", INSTAGRAM_APP_API_ARGS)
            // the app API answers anything but its own app with "HTTP Error 400"
            request.addOption("--add-headers", "User-Agent:$INSTAGRAM_IOS_USER_AGENT")
        } else {
            // the website as the browser the login was made in
            request.addOption("--user-agent", SocialMediaUtil.instagramUserAgent(context))
        }
        request.addOption("--no-playlist")
        request.addOption("--no-mtime")
        request.addOption("-f", format)
        request.addOption("-P", dir.absolutePath)
        request.addOption("-o", "$name.%(ext)s")
        val proxy = sharedPreferences.getString("proxy", "")
        if (!proxy.isNullOrBlank()) request.addOption("--proxy", proxy)
        val response = RuntimeManager.getInstance().runKillable { id ->
            RuntimeManager.getInstance().execute(request, id)
        }
        // which way the app API answered (see the post plugin), for the download log
        lastAppApiAnswer = (response.out + "\n" + response.err).lineSequence()
            .firstOrNull { it.contains("YTindir app API: answered as") }?.substringAfter("answered as ")?.trim()
        dir.listFiles()?.firstOrNull { it.isFile && it.name.startsWith("$name.") && !it.name.endsWith(".part") }
            ?: error("no file")
    }

    private var lastAppApiAnswer: String? = null

    /**
     * YTindir: for an Instagram link with an Instagram login in the cookies, the browser the login
     * was made in (see SocialMediaUtil.instagramUserAgent); null otherwise, yt-dlp's own then.
     */
    private fun instagramLoginUserAgent(url: String?): String? {
        if (SocialMediaUtil.siteOf(url) != SocialMediaUtil.Site.INSTAGRAM) return null
        var session = false
        FileUtil.getCookieFile(context) { session = SocialMediaUtil.hasInstagramSession(File(it)) }
        return if (session) SocialMediaUtil.instagramUserAgent(context) else null
    }

    /**
     * YTindir: whether yt-dlp gets the cookies for [url]: not for Instagram posts while the saved
     * Instagram session is known to be logged out (see SocialMediaUtil.isInstagramSessionStale).
     */
    fun useCookiesFor(url: String?): Boolean = useCookiesFor(context, url)

    /**
     * YTindir: an Instagram post that failed with the cookies gets one more try as a logged-out
     * visitor; the session is marked stale meanwhile and stays so only when that try works.
     * Returns null when no such try applies (not Instagram, no cookies, or already without them).
     */
    private suspend fun <T> retryInstagramWithoutCookies(url: String?, attempt: suspend () -> T, worked: (T) -> Boolean): T? {
        if (SocialMediaUtil.siteOf(url) != SocialMediaUtil.Site.INSTAGRAM || !useCookiesFor(url)) return null
        var cookieFile: File? = null
        FileUtil.getCookieFile(context) { cookieFile = File(it) }
        val file = cookieFile ?: return null
        if (!SocialMediaUtil.hasInstagramSession(file)) return null
        // still logged in: the failure is something else, the cookies stay
        val session = withContext(Dispatchers.IO) { SocialMediaUtil.checkInstagramSession(file, SocialMediaUtil.instagramUserAgent(context)) }
        if (session == true) return null
        SocialMediaUtil.setInstagramSessionStale(sharedPreferences, file, true)
        val result = runCatching { attempt() }
        val ok = result.getOrNull()?.let(worked) == true
        // kept only when Instagram said the login is gone and the post works without it; when
        // Instagram couldn't be asked, this one post was read without the cookies and that's all
        if (!ok || session == null) SocialMediaUtil.setInstagramSessionStale(sharedPreferences, file, false)
        return result.getOrThrow()
    }

    private fun canApplyFlatPlaylist(url: String) : Boolean {
        var noFlatPlaylist = sharedPreferences.getBoolean("no_flat_playlist", false)
        if (url.isSoundCloudURL()) {
            noFlatPlaylist = true
        }

        return !noFlatPlaylist
    }

    @SuppressLint("RestrictedApi")
    suspend fun getFromYTDL(originalQuery: String, singleItem: Boolean = false, resultsGenerated: suspend (pagedResults: List<ResultItem>) -> Unit): List<ResultItem> {
        // YTindir: Reddit's share links (reddit.com/r/x/s/abc) answer yt-dlp with "403 Blocked":
        // the post's own link instead
        // (Instagram's share links, instagram.com/share/abc, aren't known to yt-dlp at all)
        val query = if (originalQuery.contains("http") && SiteImages.isReddit(originalQuery)) {
            withContext(Dispatchers.IO) { SiteImages.resolveRedditShareLink(context, originalQuery.trim()) }
        } else if (originalQuery.contains("http") && SiteImages.isInstagramPost(originalQuery)) {
            withContext(Dispatchers.IO) { SiteImages.resolveInstagramShareLink(context, originalQuery.trim()) }
        } else originalQuery
        val searchEngine = sharedPreferences.getString("search_engine", "ytsearch")

        val request : YTDLRequest
        if (query.contains("http")){
            if (query.isYoutubeWatchVideosURL()) {
                request = YTDLRequest(emptyList())
                val config =
                    File(context.cacheDir.absolutePath + "/config" + System.currentTimeMillis() + "##url.txt")
                config.writeText(query)
                request.addOption("--config", config.absolutePath)
            }else{
                request = YTDLRequest(query)
            }
            request.addWriteInfoJson(query)
        }else{
            request = YTDLRequest(emptyList())
            when (searchEngine){
                "ytsearchmusic" -> {
                    request.addOption("--default-search", "https://music.youtube.com/search?q=")
                    request.addOption("ytsearch25:\"${query}\"")
                }
                else -> {
                    request.addOption("${searchEngine}25:\"${query}\"")
                }
            }
        }
        if (searchEngine == "ytsearch" || query.isYoutubeURL()) {
            request.setYoutubeExtractorArgs(query)
        }

        if (canApplyFlatPlaylist(query)) {
            request.addOption("--flat-playlist")
        }

        request.addOption("--lazy-playlist")
        request.addOption(if (singleItem) "-J" else "-j")
        request.applyDefaultOptionsForFetchingData(if (query.isURL()) query else null)
        val usePlaylistOriginalURL = sharedPreferences.getBoolean("use_original_url_playlist", false)

        val finalResults = mutableListOf<ResultItem>()
        var postedProgress = false
        // callbacks run on the stdout reader thread inside runBlocking, which doesn't see the caller being cancelled
        val callerJob = currentCoroutineContext().job
        try {
        RuntimeManager.getInstance().runKillable { processId ->
        RuntimeManager.getInstance().execute(request, processId) { progress, _, line ->
            if (!callerJob.isActive) return@execute
            runCatching {
                val generatedResults = parseYTDLPListResults(listOf(line))
                if (generatedResults.isNotEmpty()) {

                    generatedResults.forEach {
                        if (!it.playlistURL.isNullOrBlank() && usePlaylistOriginalURL && query.contains("http")) {
                            it.playlistURL = query
                        }
                    }

                    finalResults.addAll(generatedResults)
                    if (!postedProgress) {
                        if (finalResults.size > 1) {
                            runBlocking {
                                resultsGenerated(finalResults)
                            }
                            postedProgress = true
                        }
                    }else{
                        runBlocking {
                            resultsGenerated(generatedResults)
                        }
                    }
                }
            }
        }
        }
        } catch (e: Exception) {
            if (e is CancellationException) throw e
            // YTindir: a logged-out Instagram session in the cookies: read the post as a visitor
            if (finalResults.isEmpty()) {
                retryInstagramWithoutCookies(query, { getFromYTDL(query, singleItem, resultsGenerated) }, { it.isNotEmpty() })
                    ?.let { return it }
            }
            // YTindir: weak network mode: YouTube did not answer without its watch page, read the link the usual way
            if (finalResults.isEmpty() && skipYoutubeWebpage && isLowDataMode() && (query.isYoutubeURL() || !query.contains("http"))) {
                skipYoutubeWebpage = false
                try {
                    return getFromYTDL(query, singleItem, resultsGenerated)
                } finally {
                    skipYoutubeWebpage = true
                }
            }
            // YTindir: TikTok sometimes answers yt-dlp with "HTTP Error 403"; tikwm.com still knows
            // the post, and its original is what gets downloaded anyway
            val fallback = if (finalResults.isEmpty() && SocialMediaUtil.siteOf(query) == SocialMediaUtil.Site.TIKTOK) {
                withContext(Dispatchers.IO) { tikTokResultFromTikwm(query) }
            } else null
            if (fallback == null) throw e
            resultsGenerated(listOf(fallback))
            return listOf(fallback)
        }

        currentCoroutineContext().ensureActive()
        if (!postedProgress) resultsGenerated(finalResults)
        return finalResults
    }

    private fun tikTokResultFromTikwm(url: String): ResultItem? {
        val info = SocialMediaUtil.getTikTokInfo(url) ?: return null
        val formats = arrayListOf<Format>()
        addSourceFormats(SocialMediaUtil.Site.TIKTOK, formats)
        return ResultItem(
            0,
            url = url,
            title = info.fileTitle.ifBlank { info.caption },
            author = info.handle.ifBlank { info.nickname },
            duration = if (info.durationSeconds > 0) info.durationSeconds.toStringDuration(Locale.US) else "-1",
            thumb = info.cover,
            website = "TikTok",
            playlistTitle = "",
            formats = formats,
            urls = "",
            chapters = arrayListOf(),
        )
    }

    private fun parseYTDLPListResults(results: List<String?>, query: String = "") : ArrayList<ResultItem> {
        val items = arrayListOf<ResultItem>()

        for (result in results) {
            if (result.isNullOrBlank()) continue
            val jsonObject = JSONObject(result)
            var title = jsonObject.getStringByAny("alt_title", "title", "webpage_url_basename")
            if (title == "[Private video]" || title == "[Deleted video]") continue


            var playlistTitle = jsonObject.getStringByAny("playlist_title")
            var playlistURL: String? = ""
            var playlistIndex: Int? = null

            if(playlistTitle.removeSurrounding("\"") == query) playlistTitle = ""

            if (playlistTitle.isNotBlank()){
                playlistURL = jsonObject.getStringByAny("playlist_webpage_url").ifEmpty { query }
                runCatching { playlistIndex = jsonObject.getInt("playlist_index") }
            }
            val url = if (jsonObject.has("url") && results.size > 1){
                jsonObject.getString("url")
            }else{
                if (Patterns.WEB_URL.matcher(query).matches() && playlistURL?.isEmpty() == true){
                    query
                }else{
                    jsonObject.getStringByAny("webpage_url", "original_url", "url")
                }
            }

            val authorTags = mutableListOf("uploader", "channel", "playlist_uploader", "uploader_id")
            if (url.isYoutubeURL()) {
                authorTags.addAll(0, listOf("artists", "artist", "creators"))
            }
            var author = jsonObject.getStringByAny(*authorTags.map { it }.toTypedArray()).removeSuffix(" - Topic")
            var duration = jsonObject.getIntByAny("duration").toString()
            if (duration != "-1"){
                duration = jsonObject.getInt("duration").toStringDuration(Locale.US)
            }

            var thumb: String? = ""
            if (jsonObject.has("thumbnail")) {
                thumb = jsonObject.getString("thumbnail")
            } else if (jsonObject.has("thumbnails")) {
                val thumbs = jsonObject.getJSONArray("thumbnails")
                if (thumbs.length() > 0){
                    thumb = thumbs.getJSONObject(thumbs.length() - 1).getString("url")
                }
            }

            if(author.isEmpty()){
                runCatching {
                    val firstEntry = jsonObject.getJSONArray("entries").getJSONObject(0)
                    author = firstEntry.getStringByAny("uploader", "channel", "playlist_uploader", "uploader_id")
                    val thumbs = firstEntry.getJSONArray("thumbnails")
                    if (thumbs.length() > 0){
                        thumb = thumbs.getJSONObject(thumbs.length() - 1).getString("url")
                    }
                }
            }

            var website = jsonObject.getStringByAny("extractor_key", "extractor","ie_key")
            if (website == "Generic" || website == "HTML5MediaEmbed") website = jsonObject.getStringByAny("webpage_url_domain")


            val formatsInJSON = if (jsonObject.has("formats") && jsonObject.get("formats") is JSONArray) jsonObject.getJSONArray("formats") else null
            val formats : ArrayList<Format> = parseYTDLFormats(formatsInJSON)

            // YTindir: Instagram, X, TikTok and Facebook posts get "username_postid" titles instead of
            // "Video by …" or a whole caption, and TikTok its original (source) quality
            SocialMediaUtil.siteOf(url, website)?.let { site ->
                if (jsonObject.getStringByAny("_type") != "playlist") {
                    SocialMediaUtil.fileTitle(site, jsonObject, url, author)?.let { title = it }
                } else if (playlistTitle.isBlank() || playlistTitle == title) {
                    // a whole carousel: "username_postid" for it too, not its caption or nothing
                    SocialMediaUtil.fileTitle(site, jsonObject, url, author)?.let { title = it }
                }
                // (a post with several videos: only the first one's sizes are asked for, the others' are estimates)
                addSourceFormats(site, formats, askSizes = (playlistIndex ?: 0) <= 1)
                // Instagram often doesn't tell the length: from the video's own links
                if (duration == "-1" && jsonObject.getStringByAny("_type") != "playlist") {
                    MetaCdn.secondsOf(formats)?.let { duration = it.toStringDuration(Locale.US) }
                }
            }
            trimVideoSiteFormats(url, formats)

            val chaptersInJSON = if (jsonObject.has("chapters") && jsonObject.get("chapters") is JSONArray) jsonObject.getJSONArray("chapters") else null
            val listType: Type = object : TypeToken<List<ChapterItem>>() {}.type
            var chapters : ArrayList<ChapterItem> = arrayListOf()

            if (chaptersInJSON != null){
                chapters = Gson().fromJson(chaptersInJSON.toString(), listType)
            }

            var urls = "";
            if(jsonObject.has("requested_formats")) {
                val requestedFormats = jsonObject.getJSONArray("requested_formats")
                val urlList = mutableListOf<String>()
                val length = requestedFormats.length()-1
                for (i in length downTo 0) {
                    urlList.add(requestedFormats.getJSONObject(i).getString("url"))
                }

                urls = urlList.joinToString("\n")
            }



            val type = jsonObject.getStringByAny("_type")
            if (type == "playlist") {
                if (playlistTitle.isEmpty()) {
                    playlistTitle = title
                }
                title = ""
                author = ""
            }


            val availableSubtitles = mutableListOf<String>()
            if (jsonObject.has("subtitles")) {
                runCatching {
                    availableSubtitles.addAll(jsonObject.getJSONObject("subtitles").keys().asSequence().toList())
                }
            }

            val res = ResultItem(
                0,
                url = url,
                title = title,
                author = author,
                duration = duration,
                thumb = thumb!!,
                website = website,
                playlistTitle = playlistTitle,
                formats = formats,
                urls = urls,
                chapters = chapters,
                playlistURL = playlistURL,
                playlistIndex = playlistIndex,
                availableSubtitles = availableSubtitles
            )
            // YTindir: views and upload time for the results list and its sorting
            res.viewCount = jsonObject.optLong("view_count", -1).takeIf { it >= 0 }
            res.uploadDate = jsonObject.optLong("timestamp", -1).takeIf { it > 0 }
                ?: jsonObject.optString("upload_date").takeIf { it.length == 8 }?.let { d ->
                    runCatching {
                        java.time.LocalDate.parse(d, java.time.format.DateTimeFormatter.BASIC_ISO_DATE)
                            .atStartOfDay(java.time.ZoneOffset.UTC).toEpochSecond()
                    }.getOrNull()
                }

            items.add(res)
        }

        return items
    }

    suspend fun getYoutubeWatchLater() : ArrayList<ResultItem> {
        val request = YTDLRequest(listOf())
        request.setYoutubeExtractorArgs(null)
        request.addOption( "-j")
        request.addOption("--flat-playlist")
        request.applyDefaultOptionsForFetchingData(null)
        request.addOption(":ytwatchlater")
        val ytdlResponse = RuntimeManager.getInstance().runKillable { processId ->
            RuntimeManager.getInstance().execute(request, processId)
        }
        val results: List<String?> = try {
            val lineSeparator = System.getProperty("line.separator")
            ytdlResponse.out.split(lineSeparator!!)
        } catch (e: Exception) {
            listOf(ytdlResponse.out)
        }.filter { it.isNotBlank() }.apply {
            if (this.isEmpty()) return arrayListOf()
        }
        return parseYTDLPListResults(results)
    }

    suspend fun getYoutubeRecommendations() : ArrayList<ResultItem> {
        val request = YTDLRequest(listOf())
        request.setYoutubeExtractorArgs(null)
        request.addOption( "-j")
        request.addOption("--flat-playlist")
        request.applyDefaultOptionsForFetchingData(null)
        request.addOption(":ytrec")
        val ytdlResponse = RuntimeManager.getInstance().runKillable { processId ->
            RuntimeManager.getInstance().execute(request, processId)
        }
        val results: List<String?> = try {
            val lineSeparator = System.getProperty("line.separator")
            ytdlResponse.out.split(lineSeparator!!)
        } catch (e: Exception) {
            listOf(ytdlResponse.out)
        }.filter { it.isNotBlank() }.apply {
            if (this.isEmpty()) return arrayListOf()
        }
        return parseYTDLPListResults(results)
    }

    suspend fun getYoutubeLikedVideos() : ArrayList<ResultItem> {
        val request = YTDLRequest(listOf())
        request.setYoutubeExtractorArgs(null)
        request.addOption( "-j")
        request.addOption("--flat-playlist")
        request.applyDefaultOptionsForFetchingData(null)
        request.addOption(":ytfav")
        val ytdlResponse = RuntimeManager.getInstance().runKillable { processId ->
            RuntimeManager.getInstance().execute(request, processId)
        }
        val results: List<String?> = try {
            val lineSeparator = System.getProperty("line.separator")
            ytdlResponse.out.split(lineSeparator!!)
        } catch (e: Exception) {
            listOf(ytdlResponse.out)
        }.filter { it.isNotBlank() }.apply {
            if (this.isEmpty()) return arrayListOf()
        }
        return parseYTDLPListResults(results)
    }

    suspend fun getYoutubeWatchHistory() : ArrayList<ResultItem> {
        val request = YTDLRequest(listOf())
        request.setYoutubeExtractorArgs(null)
        request.addOption( "-j")
        request.addOption("--flat-playlist")
        request.applyDefaultOptionsForFetchingData(null)
        request.addOption(":ythis")
        val ytdlResponse = RuntimeManager.getInstance().runKillable { processId ->
            RuntimeManager.getInstance().execute(request, processId)
        }
        val results: List<String?> = try {
            val lineSeparator = System.getProperty("line.separator")
            ytdlResponse.out.split(lineSeparator!!)
        } catch (e: Exception) {
            listOf(ytdlResponse.out)
        }.filter { it.isNotBlank() }.apply {
            if (this.isEmpty()) return arrayListOf()
        }
        return parseYTDLPListResults(results)
    }


    suspend fun getFormatsForAll(urls: List<String>, progress: (progress: ResultViewModel.MultipleFormatProgress) -> Unit) : Result<MutableList<MutableList<Format>>>  {
        val formatCollection = mutableListOf<MutableList<Format>>()

        val urlsFile = File(context.cacheDir, "urls.txt")
        urlsFile.delete()
        withContext(Dispatchers.IO) {
            urlsFile.createNewFile()
        }
        urls.forEach {
            urlsFile.appendText(it+"\n")
        }

        try {
            val request = YTDLRequest(emptyList())
            request.addOption("--print", "formats")
            request.addOption("-a", urlsFile.absolutePath)
            request.applyDefaultOptionsForFetchingData(urls.firstOrNull { it.isURL() })
            if (urls.all { it.isYoutubeURL() }) {
                request.setYoutubeExtractorArgs(urls[0])
            }
            if (!request.hasOption("--no-check-certificates")) request.addOption("--no-check-certificates")

            val txt = parseYTDLRequestString(request)
            println(txt)

            var urlIdx = 0
            val callerJob = currentCoroutineContext().job
            RuntimeManager.getInstance().runKillable { processId ->
            RuntimeManager.getInstance().execute(request, processId){ progress, _, line ->
                if (!callerJob.isActive) return@execute
                try{
                    if (line.isNotBlank()){
                        val url = urls[urlIdx]
                        println(line)
                        println(url)

                        if (line.contains("unavailable")) {
                            progress(ResultViewModel.MultipleFormatProgress(url, listOf(), true, line))
                        }else{
                            val formatsJSON = JSONArray(line)
                            val formats = parseYTDLFormats(formatsJSON)

                            formatCollection.add(formats)
                            progress(ResultViewModel.MultipleFormatProgress(url, formats))
                        }
                    }

                }catch (e: Exception){
                    Log.e("GET MULTIPLE FORMATS", e.toString())
                }
                urlIdx++
            }
            }
        } catch (e: Exception) {
            if (e is CancellationException) throw e
            e.message?.split(System.lineSeparator())?.onEach { line ->
                println(line)
                if (line.contains("unavailable")) {
                    runCatching {
                        val id = Regex("""\[.*?\] (\w+):""").find(line)!!.groupValues[1]
                        val url = urls.first { it.contains(id) }
                        progress(
                            ResultViewModel.MultipleFormatProgress(
                                url,
                                listOf(),
                                true,
                                line
                            )
                        )
                        delay(500)
                    }
                }

            }

            e.message?.apply {
                handler.post {
                    Toast.makeText(context, e.message, Toast.LENGTH_LONG).show()
                }
            }

            e.printStackTrace()
            return Result.failure(e)
        } finally {
            urlsFile.delete()
        }

        return Result.success(formatCollection)
    }

    suspend fun getFormats(url: String, ignoreInfoJSON: Boolean) : List<Format> {
        val request = YTDLRequest(url)
        request.addOption("--print", "%(formats)j")
        request.addOption("--print", "%(duration)s")
        request.applyDefaultOptionsForFetchingData(url)
        if (url.isYoutubeURL()) {
            request.setYoutubeExtractorArgs(url)
        }
        if (!request.hasOption("--no-check-certificates")) request.addOption("--no-check-certificates")

        val canUseWriteInfoJson =
            !ignoreInfoJSON &&
            !sharedPreferences.getBoolean("disable_write_info_json", false) &&
            !request.toString().contains("--download-sections")

        if (canUseWriteInfoJson) {
            request.loadOrWriteInfoJson(url)
        }

        val formats = try {
            RuntimeManager.getInstance().runKillable { processId ->
                RuntimeManager.getInstance().executeStreaming(request, processId) { stream ->
                    JsonReader(InputStreamReader(stream, StandardCharsets.UTF_8)).use { reader ->
                        reader.strictness = Strictness.LENIENT
                        readFormatsList(reader)
                    }
                }
            }
        } catch (e: Exception) {
            if (e is CancellationException) throw e
            arrayListOf()
        }


        if (formats.isEmpty()) {
            runCatching {
                getInfoJsonFile(url)?.apply { this.delete() }
            }
            // YTindir: a logged-out Instagram session in the cookies: read the post as a visitor
            runCatching {
                retryInstagramWithoutCookies(url, { getFormats(url, true) }, { it.isNotEmpty() })
            }.onFailure { if (it is CancellationException) throw it }.getOrNull()?.let { return it }
        }

        SocialMediaUtil.siteOf(url)?.let { addSourceFormats(it, formats) }
        trimVideoSiteFormats(url, formats)

        return formats
    }

    private val shortLivedLinksRegex = Regex("""^(?:https?://)?(?:[\w-]+\.)*(?:bilibili\.com|bilibili\.tv|b23\.tv)/""", RegexOption.IGNORE_CASE)

    private val dzenOrOkRegex = Regex("""^(?:https?://)?(?:[\w-]+\.)*(?:dzen\.ru|zen\.yandex\.ru|ok\.ru|odnoklassniki\.ru)/""", RegexOption.IGNORE_CASE)

    // YTindir: Dzen and Ok.ru give each quality up to three times: a video and audio apart (DASH / webm,
    // with their bitrate, so a size), a video with its sound over HLS, and plain mp4 files with no
    // resolution, bitrate or size. When the separate videos and audio are there, only they stay in the list
    private fun trimVideoSiteFormats(url: String, formats: MutableList<Format>) {
        if (!dzenOrOkRegex.containsMatchIn(url)) return
        val hasCodec = { c: String? -> !c.isNullOrBlank() && c != "none" && c != "unknown" }
        val separateVideos = formats.filter { hasCodec(it.vcodec) && !hasCodec(it.acodec) && it.height != null && !it.format_id.startsWith("hls") }
        val audios = formats.filter { !hasCodec(it.vcodec) && hasCodec(it.acodec) }
        if (separateVideos.isEmpty() || audios.isEmpty()) return
        formats.retainAll { it in separateVideos || it in audios }
    }

    // YTindir: TikTok's own formats are recompressed; the original upload comes from tikwm.com
    // when the download starts (see DownloadWorker), with TikTok's best format as the fallback
    // X: its http files fail to download and report much larger sizes than they are, so only its
    // hls streams are offered (when it has any)
    private fun addSourceFormats(site: SocialMediaUtil.Site, formats: MutableList<Format>, askSizes: Boolean = true) {
        // YTindir: Instagram and Facebook: the "sd" and "hd" files' quality, and the sizes yt-dlp doesn't know.
        // Instagram's "1", "2", "3" (copies of the qualities it lists) only when there is nothing else
        if (site == SocialMediaUtil.Site.INSTAGRAM || site == SocialMediaUtil.Site.FACEBOOK) {
            val hasKnown = formats.any { (it.height ?: 0) > 0 }
            if (site == SocialMediaUtil.Site.FACEBOOK || !hasKnown) MetaCdn.nameFiles(formats)
            val listed = if (site == SocialMediaUtil.Site.INSTAGRAM && hasKnown) {
                formats.filter { it.vcodec == "none" || (it.height ?: 0) > 0 }
            } else formats
            MetaCdn.estimateSizes(listed, MetaCdn.secondsOf(formats))
            // (not with a proxy, these requests wouldn't go through it, and not in the weak network mode)
            if (askSizes && !isLowDataMode() && sharedPreferences.getString("proxy", "").isNullOrBlank()) MetaCdn.readSizes(listed)
            return
        }
        if (site == SocialMediaUtil.Site.X) {
            val isHttp = { f: Format -> f.format_id.startsWith("http-") }
            if (formats.any { it.format_id.startsWith("hls-") && it.vcodec.isNotBlank() && it.vcodec != "none" }) {
                formats.removeAll(isHttp)
            }
            return
        }
        // YTindir: VK gives each quality up to four times: an mp4 file (url…, and again as cache…, no size),
        // a video with a fixed ~130 kbps audio in it over HLS (hls-…), and video and audio apart over HLS
        // (hls_fmp4-…, the right size) and DASH (dash_…, its size about twice the real one). Videos: the
        // separate HLS ones, else DASH; audio: DASH, else the HLS audio. Nothing goes when a link has none of
        // these, so a change on VK's side still leaves a list
        if (site == SocialMediaUtil.Site.VK) {
            val isVideo = { f: Format -> f.vcodec.isNotBlank() && f.vcodec != "none" }
            val isAudioOnly = { f: Format -> !isVideo(f) && f.acodec.isNotBlank() && f.acodec != "none" }
            val separate = { f: Format -> f.format_id.startsWith("hls_fmp4") || f.format_id.startsWith("dash") }
            val videos = formats.filter { isVideo(it) && separate(it) && (it.acodec.isBlank() || it.acodec == "none") }
            val keepVideos = videos.filter { it.format_id.startsWith("hls_fmp4") }.ifEmpty { videos }
            val audios = formats.filter { isAudioOnly(it) && separate(it) }
            val keepAudios = audios.filter { it.format_id.startsWith("dash") }.ifEmpty { audios }
            if (keepVideos.isNotEmpty() && keepAudios.isNotEmpty()) {
                formats.retainAll { it in keepVideos || it in keepAudios }
            }
            return
        }
        if (site != SocialMediaUtil.Site.TIKTOK) return
        // each file is listed once for every server that has it ("…-0", "…-1")
        QuickFormats.withoutCopies(formats).let { once -> formats.retainAll { f -> once.any { it === f } } }
        // (a list yt-dlp couldn't read at all, TikTok's HTTP 403, still gets the original)
        if (formats.isNotEmpty() && formats.none { it.vcodec.isNotBlank() && it.vcodec != "none" }) return
        if (formats.any { SocialMediaUtil.isTikTokOriginal(it.format_id) }) return
        formats.add(0, Format(
            format_id = SocialMediaUtil.TIKTOK_ORIGINAL_FORMAT_ID,
            container = "mp4",
            vcodec = "source",
            acodec = "aac",
            format_note = context.getString(R.string.original_source_quality)
        ))
    }

    private fun YTDLRequest.loadOrWriteInfoJson(url: String) {
        val infoJsonFile = getInfoJsonFile(url)
        //ignore info file if its older than 5 hours. puny measure to prevent expired formats in some cases
        if (infoJsonFile != null && System.currentTimeMillis() - infoJsonFile.lastModified() <= (1000 * 60 * 60 * 5)) {
            addOption("--load-info-json", infoJsonFile.absolutePath)
        }else {
            addWriteInfoJson(url)
        }
    }

    /** Autofill values for the metadata sheet by tag key, empty if nothing could be fetched */
    suspend fun getMetadata(item: DownloadItem): Map<String, String> {
        val url = item.url
        val request = YTDLRequest(url)
        request.addOption("--print", MetadataTag.printTemplate())
        request.applyDefaultOptionsForFetchingData(url)
        if (url.isYoutubeURL()) {
            request.setYoutubeExtractorArgs(url)
        }
        if (!request.hasOption("--no-check-certificates")) request.addOption("--no-check-certificates")
        if (!sharedPreferences.getBoolean("disable_write_info_json", false)) {
            request.loadOrWriteInfoJson(url)
        }

        val json = try {
            val out = RuntimeManager.getInstance().runKillable { processId ->
                RuntimeManager.getInstance().execute(request, processId)
            }.out
            out.lines().lastOrNull { it.startsWith("{") }?.let { JsonParser.parseString(it).asJsonObject }
        } catch (e: Exception) {
            if (e is CancellationException) throw e
            null
        }

        if (json == null) {
            // same as getFormats, a broken info json would keep failing until it expires
            runCatching { getInfoJsonFile(url)?.delete() }
            return emptyMap()
        }

        // a single video url doesn't know the playlist it was picked from
        if (item.playlistTitle.isNotBlank() && !json.has("playlist_title")) json.addProperty("playlist_title", item.playlistTitle)
        if (item.playlistIndex != null && !json.has("playlist_index")) json.addProperty("playlist_index", item.playlistIndex)
        if (!sharedPreferences.getBoolean("playlist_as_album", false)) {
            listOf("playlist_title", "playlist", "playlist_uploader").forEach { json.remove(it) }
        }

        return MetadataTag.pickValues(json, item.type)
    }

    fun readFormatsList(reader: JsonReader): ArrayList<Format> {
        val formats = arrayListOf<Format>()
        val seenFormatIds = HashSet<String>()

        reader.beginArray()
        while (reader.hasNext()) {
            val obj = readFormatObject(reader) // builds one JSONObject, keep-list filtered

            val id = obj.optString("format_id").ifBlank { obj.optString("itag") }
            if (id.isNotBlank() && !seenFormatIds.add(id)) {
                continue // duplicate - discard immediately, never converted to Format
            }

            val formatProper = parseOneFormat(obj) ?: continue
            formats.add(formatProper)
            // `obj` falls out of scope here - eligible for GC immediately,
            // nothing keeps N of them alive at once
        }
        reader.endArray()

        formats.reverse()
        return formats
    }

    private fun readFormatObject(reader: JsonReader): JSONObject {
        val obj = JSONObject()
        reader.beginObject()
        while (reader.hasNext()) {
            val name = reader.nextName()
            obj.put(name, readJsonValue(reader))
        }
        reader.endObject()
        return obj
    }

    private fun parseOneFormat(format: JSONObject): Format? {
        runCatching {
            if (format.get("filesize").toString() == "None") format.remove("filesize")
        }
        runCatching {
            if (format.get("filesize_approx").toString() == "None") format.remove("filesize_approx")
        }

        val exactSize = format.optLong("filesize").takeIf { it > 0L }
        val reportedApprox = format.optLong("filesize_approx").takeIf { it > 0L }

        runCatching {
            if (format.get("format_note").toString() == "null") format.remove("format_note")
        }

        val formatProper = Gson().fromJson(format.toString(), Format::class.java)
        if (formatProper.format_note == null) formatProper.format_note = ""

        formatProper.filesize = exactSize ?: reportedApprox ?: 0
        formatProper.isFilesizeApprox = exactSize == null

        val resolution = format.optString("resolution")
        if (format.has("format_note")) {
            if (!formatProper.format_note.contains("audio only", true)) {
                formatProper.format_note = format.getString("format_note")
            } else {
                if (!formatProper.format_note.endsWith("audio", true)) {
                    formatProper.format_note = format.getString("format_note").uppercase().removeSuffix("AUDIO").trim() + " AUDIO"
                }
            }
            // (JSON's null reads as the text "null": TikTok's "watermarked (null)")
            if (!resolution.isNullOrBlank() && resolution != "audio only" && resolution != "null") {
                formatProper.format_note = "${formatProper.format_note} (${resolution})"
            }
        }

        if (formatProper.format_note.contains("storyboard", ignoreCase = true)) return null

        formatProper.format_note = formatProper.format_note.trim()
        formatProper.container = format.getString("ext")
        if (formatProper.tbr == "None") formatProper.tbr = ""
        if (!formatProper.tbr.isNullOrBlank()) {
            formatProper.tbr += "k"
        }

        if (formatProper.vcodec.isNullOrEmpty() || formatProper.vcodec == "null") {
            if (formatProper.acodec.isNullOrEmpty() || formatProper.acodec == "null") {
                formatProper.vcodec = format.getStringByAny("video_ext", "ext").ifEmpty { "unknown" }
            }
        }

        return formatProper
    }


    private fun parseYTDLFormats(formatsInJSON: JSONArray?) : ArrayList<Format> {
        val formats = arrayListOf<Format>()

        if (formatsInJSON != null) {
            for (f in formatsInJSON.length() - 1 downTo 0){
                val formatRaw = formatsInJSON.getJSONObject(f)
                val format = parseOneFormat(formatRaw) ?: continue
                formats.add(format)
            }
        }
        return formats
    }


    suspend fun getMuxedStreamUrl(url: String) : Result<String> {
        try {
            val request = YTDLRequest(url)
            request.addOption("--print", "urls")
            // plain https before HLS: more external players can open it
            request.addOption("-f", "b")
            request.addOption("-S", "res:720,proto:https")
            request.applyDefaultOptionsForFetchingData(url)
            if (url.isYoutubeURL()) {
                request.setYoutubeExtractorArgs(url)
            }

            val ytdlResponse = RuntimeManager.getInstance().runKillable { processId ->
                RuntimeManager.getInstance().execute(request, processId)
            }
            val streamUrl = ytdlResponse.out.lines().firstOrNull { it.isNotBlank() }?.trim()
                ?: return Result.failure(Throwable("No combined audio and video stream found"))
            return Result.success(streamUrl)
        } catch (e: Exception) {
            if (e is CancellationException) throw e
            return Result.failure(e)
        }
    }

    suspend fun getStreamingUrlAndChapters(url: String) : Result<Pair<List<String>, List<ChapterItem>?>> {
        try {
            val request = YTDLRequest(url)
            //request.addOption("--get-url")
            request.addOption("--print", "%(.{urls,chapters})s")
            request.addOption("-S", "res:720,+proto:m3u8")
            request.applyDefaultOptionsForFetchingData(url)
            if (url.isYoutubeURL()) {
                request.setYoutubeExtractorArgs(url)
            }

            val ytdlResponse = RuntimeManager.getInstance().runKillable { processId ->
                RuntimeManager.getInstance().execute(request, processId)
            }
            val json = JSONObject(ytdlResponse.out)
            val urls = if (json.has("urls")) {
                json.getString("urls").split("\n")
            }else{
                listOf()
            }

            val chapters = if (json.has("chapters")) {
                val arr = json.getJSONArray("chapters")
                val list = mutableListOf<ChapterItem>()
                for (i in 0 until arr.length()) {
                    list.add(
                        Gson().fromJson(arr.getJSONObject(i).toString(), ChapterItem::class.java)
                    )
                }

                list
            }else{
                listOf()
            }

            return Result.success(Pair(urls, chapters))

        } catch (e: Exception) {
            if (e is CancellationException) throw e
            return Result.failure(e)
        }
    }
    fun getVersion(context: Context, channel: String) : String {
        val prefVersion = if (listOf("stable", "nightly", "master").contains(channel)) {
            RuntimeManager.getInstance().version(context) ?: ""
        } else ""

        if (prefVersion.isNotBlank()) return prefVersion

        val req = YTDLRequest(emptyList())
        req.addOption("--version")
        return RuntimeManager.getInstance().execute(req).out.trim()
    }

    @OptIn(ExperimentalStdlibApi::class)
    private fun YTDLRequest.addWriteInfoJson(url: String) {
        if (url.isYoutubeURL() && url.contains("playlist?list=")) return

        val cachePath = FileUtil.getInfoJsonPath(context)
        File(cachePath).mkdirs()

        var id = url
        if (url.isYoutubeURL()) {
            id = url.getIDFromYoutubeURL() ?: url
        }

        val infoJsonName = hash(id)
        //yt-dlp doesnt overwrite info json, so delete manually
        File("${cachePath}/${infoJsonName}video.info.json").delete()
        this.addOption("--no-clean-info-json")
        this.addCommands(listOf("--print-to-file", "video:%()j", "${cachePath}/${infoJsonName}${System.currentTimeMillis()}video.info.json"))
    }

    fun hash(text: String): String {
        val crc = CRC32()
        crc.update(text.toByteArray())
        return crc.value.toString(16) // 8 hex chars max
    }

    @OptIn(ExperimentalStdlibApi::class)
    private fun getInfoJsonFile(url: String): File? {
        val cachePath = FileUtil.getInfoJsonPath(context)

        var id = url
        if (url.isYoutubeURL()) {
            id = url.getIDFromYoutubeURL() ?: url
        }

        val infoJsonName = hash(id)
        val infoJsonFile : File? =
            File(cachePath)
                .walkBottomUp()
                .sortedByDescending { it.lastModified() }
                .filter { it.name.startsWith(infoJsonName) }
                .firstOrNull()

        return infoJsonFile
    }

    fun getFilenameTemplatePreview(item: DownloadItem, filenameTemplate: String): String {
        item.customFileNameTemplate = filenameTemplate
        val request = buildYTDLRequest(item)
        request.addOption("--print", "%(filename)s")
        request.addOption("--skip-download")
        request.addOption("--simulate")
        request.addOption("--no-check-formats")
        request.addOption("--quiet")

        try {
            val response = RuntimeManager.getInstance().execute(request)
            return response.out.replace(FileUtil.getCacheDownloadsPath(context) + "/${item.id}/", "").trim()
        } catch (ex: Exception) {
            return ex.message ?: ""
        }
    }

    fun parseYTDLRequestString(request : YTDLRequest) : String {
        val arr = request.buildCommand().toMutableList()
        for (i in arr.indices) {
            if (!arr[i].startsWith("-")) {
                arr[i] = "\"${arr[i]}\""
            }
        }

        var final = java.lang.String.join(" ", arr).replace("\"\"", "\" \"")
        val ppas = "--config(-locations)? \"(.*?)\"".toRegex().findAll(final)
        ppas.forEach {res ->
            val path = "\"(.*?)\"".toRegex().find(res.value)?.value?.replace("\"", "")
            val newVal = runCatching {
                File(path ?: "").readText()
            }.onFailure {
                res.value
            }.getOrDefault("")

            final = final.replace(res.value, newVal)

        }

        return final
    }

    private fun MutableList<String>.addOption(vararg options: String) {
        options.forEach {
            this.add(it)
        }
    }


    /** YTindir: the "weak network" setting: less data and more patience while a link is read */
    private fun isLowDataMode() = sharedPreferences.getBoolean("low_data_mode", false)

    // YTindir: off for one more try when a link failed with the watch page skipped
    private var skipYoutubeWebpage = true

    private fun YTDLRequest.setYoutubeExtractorArgs(url: String?) {
        val extractorArgs = mutableListOf<String>()
        // YTindir: weak network mode: YouTube's watch page (about 1 MB) and its "next" data (likes, chapter
        // markers; chapters in the description still count) are not downloaded, the video is read from the
        // player's answers alone. Not with cookies: a logged-in account needs the page's settings
        if (isLowDataMode() && skipYoutubeWebpage && !sharedPreferences.getBoolean("use_cookies", false)) {
            extractorArgs.add("player_skip=webpage,initial_data")
        }
        val playerClients = mutableSetOf<String>()
        val poTokens = mutableListOf<String>()

        val configuredPlayerClientsRaw = sharedPreferences.getString("youtube_player_clients", "[]")!!.ifEmpty { "[]" }
        kotlin.runCatching {
            val configuredPlayerClients = Gson().fromJson(configuredPlayerClientsRaw, Array<YoutubePlayerClientItem>::class.java).toMutableList()

            for (value in configuredPlayerClients) {
                if (value.enabled) {
                    if (!value.useOnlyPoToken) {
                        playerClients.add(value.playerClient)
                    }

                    var canUsePoToken = true
                    if (value.urlRegex.isNotEmpty() && url != null) {
                        canUsePoToken = value.urlRegex.any { url.matches(it.toRegex()) }
                    }

                    if (canUsePoToken) {
                        value.poTokens.forEach { pt ->
                            poTokens.add("${value.playerClient}.${pt.context}+${pt.token}")
                        }
                    }
                }
            }
        }

        // YTindir: tokens made with the old generator (3.0 and before) keep working while they are on; the
        // automatic provider takes their place
        if (!sharedPreferences.getBoolean("use_webview_potoken_provider", false)) {
            kotlin.runCatching {
                val saved = sharedPreferences.getString("youtube_generated_po_tokens", "[]")!!.ifEmpty { "[]" }
                Gson().fromJson(saved, Array<YoutubeGeneratePoTokenItem>::class.java).filter { it.enabled }.forEach { value ->
                    for (cl in value.clients) {
                        playerClients.add(cl)
                        value.poTokens.filter { it.token.isNotBlank() }.forEach { poTokens.add("${cl}.${it.context}+${it.token}") }
                    }
                }
            }
        }

//        val dataSyncID = sharedPreferences.getString("youtube_data_sync_id", "")!!
//        if (dataSyncID.isNotBlank()) {
//            extractorArgs.add("player_skip=webpage,configs")
//            extractorArgs.add("data_sync_id=${dataSyncID}")
//        }

        if (playerClients.isNotEmpty()){
            extractorArgs.add("player_client=${playerClients.joinToString(",")}")
        }else{
            //TODO DISCUSS
            //extractorArgs.add("player_client=default,-web,-web-safari,-android,-ios,-tv")
        }

        if (poTokens.isNotEmpty() && sharedPreferences.getBoolean("use_cookies", false)) {
            extractorArgs.add("po_token=${poTokens.joinToString(",")}")
        }

        //extractorArgs.add("skip=translated_subs")

        val useLanguageForMetadata = sharedPreferences.getBoolean("use_app_language_for_metadata", false)
        if (useLanguageForMetadata) {
            val lang = java.util.Locale.getDefault().language
            val langTag = java.util.Locale.getDefault().toLanguageTag()
            if (context.getStringArray(R.array.subtitle_langs).contains(lang)) {
                extractorArgs.add("lang=$lang")
            }else if (context.getStringArray(R.array.subtitle_langs).contains(langTag)) {
                extractorArgs.add("lang=$langTag")
            }
        }

        val otherArgs = sharedPreferences.getString("youtube_other_extractor_args", "")!!
        if (otherArgs.isNotBlank()) {
            extractorArgs.add(otherArgs)
        }

        val extArgs = extractorArgs.joinToString(";")
        if (extractorArgs.isNotEmpty()) {
            this.addOption("--extractor-args", "youtube:${extArgs}")
        }

        val useBgUtils = sharedPreferences.getBoolean("use_bgutils_potoken_generator", false)
        val bgUtilsMethod = sharedPreferences.getString("bgutils_potoken_method", "server")
        if (useBgUtils && bgUtilsMethod == "generation_script") {
            val serverPath = File(BgUtilsPoTokenGeneratorUtil.getServerFolder(context), "server").absolutePath
            this.addOption("--extractor-args", "youtubepot-bgutilscript:server_home=${serverPath}")
        }

        if (sharedPreferences.getBoolean("use_webview_potoken_provider", false)) {
            WebPoTokenServer.start()
            if (!this.hasOption("--plugin-dirs")) {
                this.addOption("--plugin-dirs", FileUtil.getBundledYTDLPPluginsPath(context))
            }
        } else {
            WebPoTokenServer.stop()
        }
    }

    private fun YTDLRequest.addConfig(commandString: String) {
        this.addOption(
            "--config-locations",
            File(context.cacheDir.absolutePath + "/${System.currentTimeMillis()}${java.util.UUID.randomUUID()}.txt").apply {
                writeText(commandString)
            }.absolutePath
        )
    }

    private fun StringJoiner.addOption(vararg elements: Any) {
        this.add(elements.first().toString())
        if (elements.size > 1) {
            for (el in elements.drop(1)) {
                val arg = el.toString()
                    // not escaped here: it would change the text of every command (the \s, \d in the metadata
                    // regexes), which shows in logs and breaks the history duplicate check against older
                    // downloads. Values that can contain backslashes escape them themselves (MetadataTag.setFieldArg).
                    //.replace("\\", "\\\\")
                    .replace("\"", "\\\"")

                this.add("\"$arg\"")
            }
        }
    }

    /** [sourceUrl]: a direct link to download instead of the item's url, like a TikTok original. */
    @SuppressLint("RestrictedApi")
    fun buildYTDLRequest(downloadItem: DownloadItem, sourceUrl: String? = null) : YTDLRequest {
        var useItemURL = sharedPreferences.getBoolean("use_itemurl_instead_playlisturl", false)
        // for /releases youtube channel playlists that have playlists inside of them, cant use indexing or match filter id, so download on its own
        if (downloadItem.url.isYoutubeURL() && downloadItem.url.getIDFromYoutubeURL() == null) {
            useItemURL = true
        }

        var isPlaylistItem = false

        val request = StringJoiner(" ")

        val ytDlRequest = if (!sourceUrl.isNullOrBlank()) {
            YTDLRequest(sourceUrl)
        }else if (downloadItem.url.endsWith(".txt")) {
            YTDLRequest(listOf()).apply {
                request.addOption("-a", downloadItem.url)
            }
        }else if (downloadItem.playlistURL.isNullOrBlank() || downloadItem.playlistTitle.isBlank() || useItemURL){
            if (downloadItem.url.isBlank()) {
                YTDLRequest(listOf())
            }else{
                YTDLRequest(downloadItem.url)
            }
        }else{
            isPlaylistItem = true
            YTDLRequest(downloadItem.playlistURL!!).apply {
                val ytVideoID = downloadItem.url.getIDFromYoutubeURL()
                if(downloadItem.playlistIndex == null || (downloadItem.url.isYoutubeURL() && ytVideoID != null)){
                    request.addOption("--match-filter", "id~='${ytVideoID}'")
                }else{
                    request.addOption("-I", "${downloadItem.playlistIndex!!}")
                }
            }
        }

        request.addOption("--newline")
        ytDlRequest.addOption("--plugin-dirs", FileUtil.getBundledYTDLPPluginsPath(context))

        val metadataCommands = StringJoiner(" ")

        if (downloadItem.playlistIndex != null && useItemURL) {
            metadataCommands.addOption("--parse-metadata", " ${downloadItem.playlistIndex}: %(playlist_index)s")
        }

        if (downloadItem.playlistTitle.isNotBlank() && useItemURL) {
            metadataCommands.addOption("--parse-metadata", MetadataTag.setFieldArg("playlist_title", downloadItem.playlistTitle))
            metadataCommands.addOption("--parse-metadata", MetadataTag.setFieldArg("playlist", downloadItem.playlistTitle))
        }

        if (downloadItem.playlistIndex != null) {
            metadataCommands.addOption("--parse-metadata", "%(playlist_index)s:playlist_index")
        }

        downloadItem.rowNumber.apply {
            if (this > 0) {
                request.addOption("--parse-metadata", " ${downloadItem.rowNumber}: %(rownumber)s")
            }
        }

        val type = downloadItem.type

        val targetDir = File(FileUtil.formatPath(downloadItem.downloadPath))
        val cacheDownloads = sharedPreferences.getBoolean("cache_downloads", true)
        val writtenPath = type == DownloadType.command && downloadItem.format.format_note.contains("-P ")

        val writeDirectly = writtenPath || (!cacheDownloads && targetDir.canWrite())
        val downDir: File
        if (writeDirectly) {
            downDir = targetDir
            request.addOption("--no-quiet")
            request.addOption("--no-simulate")
            request.addOption("--print", "after_move:'%(filepath,_filename)s'")
        } else {
            // keep existing partial files so paused/failed downloads can resume with the same id
            downDir = File(FileUtil.getCacheDownloadsPath(context), downloadItem.id.toString()).apply {
                // YTindir: a paused or stopped download (its .part / .ytdl files, and streams already
                // downloaded but not merged yet) is kept, so yt-dlp goes on from where it stopped instead
                // of starting over; only a folder without an unfinished download is emptied
                val unfinished = walkTopDown().any { f -> f.isFile && (f.name.endsWith(".part") || f.name.endsWith(".ytdl")) }
                if (!unfinished) deleteRecursively()
                mkdirs()
            }
        }

        // YTindir: aria2c is not shipped, yt-dlp always uses its own downloader

        // YTindir: videos in pieces (HLS and DASH: YouTube's HLS formats, Instagram, X, TikTok, Twitch...)
        // download 4 pieces at a time instead of one after the other, much faster above all on a slow or
        // distant network (the setting is hidden, so at least 4)
        val concurrentFragments = maxOf(sharedPreferences.getInt("concurrent_fragments", 1), DEFAULT_CONCURRENT_FRAGMENTS)
        if (concurrentFragments > 1) request.addOption("-N", concurrentFragments)

        // YTindir: a slow or patchy network (a few KB/s, drops) keeps downloading: a stalled connection is
        // tried again up to 30 times (yt-dlp: 10), waiting a little longer each time (1, 2, 4... up to 20 s)
        // for the network to come back, and the download goes on from where it stopped
        val retries = sharedPreferences.getString("retries", "")!!.ifBlank { DEFAULT_RETRIES }
        val fragmentRetries = sharedPreferences.getString("fragment_retries", "")!!.ifBlank { DEFAULT_RETRIES }

        request.addOption("--retries", retries)
        request.addOption("--fragment-retries", fragmentRetries)
        request.addOption("--retry-sleep", "http:exp=1:20")
        request.addOption("--retry-sleep", "fragment:exp=1:20")

        val limitRate = sharedPreferences.getString("limit_rate", "")!!
        if (limitRate.isNotBlank()) request.addOption("-r", limitRate)

        val bufferSize = sharedPreferences.getString("buffer_size", "")!!
        if (bufferSize.isNotBlank()){
            request.addOption("--buffer-size", bufferSize)
            request.addOption("--no-resize-buffer")
        }

        // YTindir: a connection is given up after 60 s without any data (yt-dlp: 20 s), so a very slow one
        // that only pauses for a while is not cut
        val socketTimeout = sharedPreferences.getString("socket_timeout", "")!!.ifBlank { DEFAULT_DOWNLOAD_SOCKET_TIMEOUT }
        request.addOption("--socket-timeout", socketTimeout)

        // YTindir: Bilibili's video servers refuse a whole-file request (Akamai: 403, its own: HTTP 567) and
        // only answer requests for a part of the file (Range), so its files are downloaded 10 MB at a time
        if (shortLivedLinksRegex.containsMatchIn(downloadItem.url)) request.addOption("--http-chunk-size", "10M")

        if (sharedPreferences.getBoolean("restrict_filenames", false)) request.addOption("--restrict-filenames")
        if (sharedPreferences.getBoolean("force_ipv4", false)){
            request.addOption("-4")
        }
        if (useCookiesFor(downloadItem.url)){
            FileUtil.getCookieFile(context){
                request.addOption("--cookies", it)
            }
            if (!(sharedPreferences.getBoolean("use_header", false) && !sharedPreferences.getString("useragent_header", "").isNullOrBlank())) {
                instagramLoginUserAgent(downloadItem.url)?.let { request.addOption("--user-agent", it) }
            }
        }

        if (sharedPreferences.getBoolean("no_check_certificates", false) && !request.toString().contains("--no-check-certificates")) {
            request.addOption("--no-check-certificates")
        }

        val proxy = sharedPreferences.getString("proxy", "")
        if (proxy!!.isNotBlank()){
            request.addOption("--proxy", proxy)
        }

        val keepCache = sharedPreferences.getBoolean("keep_cache", false)
        if(keepCache){
            request.addOption("--keep-fragments")
        }

        val embedMetadata = sharedPreferences.getBoolean("embed_metadata", true)
        val thumbnailFormat = sharedPreferences.getString("thumbnail_format", "jpg")
        var filenameTemplate = downloadItem.customFileNameTemplate
        // YTindir: the cleaned title and author go straight into the file name (no | / , or emojis)
        if (downloadItem.type != DownloadType.command && sharedPreferences.getBoolean("clean_filenames", true)) {
            // never let file name cleaning stop a download
            filenameTemplate = runCatching {
                FileNameCleaner.fillTemplate(filenameTemplate, downloadItem.title, downloadItem.author)
            }.getOrDefault(filenameTemplate)
        }
        // YTindir: a quick download that starts before the post was read has no title yet; Instagram,
        // X, TikTok and Facebook still get "username_postid" (not "Video by …" or a whole tweet)
        if (downloadItem.type != DownloadType.command && downloadItem.title.isBlank()) {
            SocialMediaUtil.outputTitleTemplate(downloadItem.url)?.let {
                filenameTemplate = FileNameCleaner.replaceTitleField(filenameTemplate, it)
            }
        }

        if(downloadItem.type != DownloadType.command){
            if (sharedPreferences.getBoolean("no_part", false)){
                request.addOption("--no-part")
            }

            if (sharedPreferences.getBoolean("trim_filenames", false)) {
                request.addOption("--trim-filenames",  254 - downDir.absolutePath.length)
            }

            if (downloadItem.SaveThumb) {
                request.addOption("--write-thumbnail")
                request.addOption("--convert-thumbnails", thumbnailFormat!!)
            }
            if (!sharedPreferences.getBoolean("mtime", false)){
                request.addOption("--no-mtime")
            }else{
                request.addOption("--mtime")
            }

            val sponsorBlockFilters : ArrayList<String> = when(downloadItem.type) {
                DownloadType.audio -> {
                    downloadItem.audioPreferences.sponsorBlockFilters
                }
                //video
                else -> {
                    downloadItem.videoPreferences.sponsorBlockFilters
                }
            }


            if (sharedPreferences.getBoolean("use_sponsorblock", false)){
                if (sponsorBlockFilters.isNotEmpty()) {
                    val filters = java.lang.String.join(",", sponsorBlockFilters.filter { it.isNotBlank() })
                    if (filters.isNotBlank()) {
                        request.addOption("--sponsorblock-remove", filters)
                        if (sharedPreferences.getBoolean("force_keyframes", false)){
                            request.addOption("--force-keyframes-at-cuts")
                        }
                    }
                }
            }

            if(downloadItem.title.isNotBlank()){
                metadataCommands.addOption("--parse-metadata", MetadataTag.setFieldArg("title", downloadItem.title))
                metadataCommands.addOption("--parse-metadata", "%(title)s:%(meta_title)s")
            } else {
                // YTindir: a quick download's embedded title is "username_postid" too, like its file
                // name, not "Video by …"
                SocialMediaUtil.outputTitleTemplate(downloadItem.url)?.let {
                    metadataCommands.addOption("--parse-metadata", "$it:%(title)s")
                    metadataCommands.addOption("--parse-metadata", "%(title)s:%(meta_title)s")
                }
            }

            val useArtistTags = if (downloadItem.url.isYoutubeURL()) "artists,artist,creators," else ""
            metadataCommands.addOption("--parse-metadata", """%(${useArtistTags}uploader,channel,creator|)l:^(?P<uploader>.*?)(?:(?= - Topic)|$)""")
            // YouTube can list the same artist more than once, drop repeats from the joined list (quick downloads have no fetched author to fix it)
            metadataCommands.addOption("--replace-in-metadata", "artist,uploader", """(?:^|(?<=, ))([^,]+), (?=(?:.*, )?\1(?:,|$))""", "")

            if (downloadItem.author.isNotBlank()){
                metadataCommands.addOption("--parse-metadata", MetadataTag.setFieldArg("uploader", downloadItem.author))
                metadataCommands.addOption("--parse-metadata", "%(uploader)s:%(artist)s")
            }

            if (downloadItem.downloadSections.isNotBlank()){
                val sections = downloadItem.downloadSections.split(";").filter { it.isNotBlank() }
                sections.forEach {
                    request.addOption("--download-sections", "*${it.split(" ")[0]}")
                }

                if (sections.isNotEmpty()) {
                    request.addOption("--use-postprocessor", "SectionOffset:when=before_dl")
                    if (sharedPreferences.getBoolean("force_keyframes", false) && !request.toString().contains("--force-keyframes-at-cuts")){
                        request.addOption("--force-keyframes-at-cuts")
                    }
                }

                if (sections.size > 1){
                    filenameTemplate = "%(autonumber)d. $filenameTemplate [%(section_start>%H∶%M∶%S)s]"
                    if (downloadItem.mergeCuts) {
                        request.addOption("--use-postprocessor", "SectionMerge:when=before_dl;count=${sections.size}")
                    }
                }
            }

            if (sharedPreferences.getBoolean("write_description", false)){
                request.addOption("--write-description")
            }

            if (downloadItem.url.isYoutubeURL()) {
                ytDlRequest.setYoutubeExtractorArgs(downloadItem.url)
            }

            /*
            * https://github.com/yt-dlp/yt-dlp/issues/11947
            * Cant use info json when using download sections
            * */
            val canUseWriteInfoJson =
                !sharedPreferences.getBoolean("disable_write_info_json", false) &&
                !request.toString().contains("--download-sections")

            if (canUseWriteInfoJson && downloadItem.playlistURL.isNullOrBlank()) {
                val infoJsonURL = downloadItem.url
                val infoJsonFile = getInfoJsonFile(infoJsonURL)
                //ignore info file if its older than 5 hours. puny measure to prevent expired formats in some cases
                // YTindir: Bilibili's stream links are signed for a short time, so its download always reads
                // them again (not the links read when the card opened)
                val reuseInfoJson = !shortLivedLinksRegex.containsMatchIn(infoJsonURL)
                if (reuseInfoJson && infoJsonFile != null && System.currentTimeMillis() - infoJsonFile.lastModified() <= (1000 * 60 * 60 * 5)) {
                    request.addOption("--load-info-json", infoJsonFile.absolutePath)
                }else {
                    ytDlRequest.addWriteInfoJson(infoJsonURL)
                }
            }

            val subDirectories = sharedPreferences.getStringSet("save_subdirectory", setOf())!!
            if (subDirectories.contains("website")) {
                metadataCommands.addOption("--parse-metadata", "%(extractor_key,extractor,ie_key)s:^(?P<no_GH5ME>(?!Generic|HTML5MediaEmbed).*)$")
                metadataCommands.addOption("--parse-metadata", "%(no_GH5ME,webpage_url_domain)s:%(fldr_website)s")
            }
        }

        if (sharedPreferences.getString("prevent_duplicate_downloads", "")!! == "download_archive"){
            request.addOption("--download-archive", FileUtil.getDownloadArchivePath(context))
        }

        val internalPluginFFmpegPreset = sharedPreferences.getString("internal_plugin_ffmpeg_preset", "")

        val preferredAudioCodec = sharedPreferences.getString("audio_codec", "")!!
        val aCodecPrefIndex = context.getStringArray(R.array.audio_codec_values).indexOf(preferredAudioCodec)
        var aCodecPref = runCatching { context.getStringArray(R.array.audio_codec_values_ytdlp)[aCodecPrefIndex] }.getOrElse { "" }

        when(type){
            DownloadType.audio -> {
                val supportedContainers = context.resources.getStringArray(R.array.audio_containers)
                val preferredLanguage = sharedPreferences.getString("audio_language","")!!
                val formatImportance = formatUtil.getAudioFormatImportance(false)

                var abrSort = ""

                // YTindir: sites with no audio-only stream (Rutube, VK, Dzen...) only offer videos with sound.
                // Plain "b" would fetch the full HD/FHD video just to take its audio, so take it from the video size the user chose
                val baFallback = "ba/${FormatUtil.audioFromVideoSelector(sharedPreferences.getString("audio_from_video_quality", FormatUtil.AUDIO_FROM_VIDEO_SMALLEST))}"

                var audioQualityId : String = downloadItem.format.format_id
                // YTindir: the quick card's Opus / M4A / MP3: the best audio, as that codec where it can be
                if (QuickFormats.isQuickAudio(downloadItem.format)) {
                    QuickFormats.ytdlpAudioCodec(downloadItem.format).takeIf { it.isNotBlank() }?.let { aCodecPref = it }
                    audioQualityId = "ba"
                }
                if (audioQualityId.isBlank() || listOf("0", context.getString(R.string.best_quality), "ba", "best", "", context.getString(
                        R.string.worst_quality), "wa", "worst").contains(audioQualityId)){
                    audioQualityId = baFallback
                }else if(audioQualityId.contains("kbps_ytdlnisgeneric")){
                    abrSort = audioQualityId.split("kbps")[0]
                    audioQualityId = baFallback
                }else{
                    audioQualityId += "/$baFallback"
                }

                if ((audioQualityId.isBlank() || audioQualityId == baFallback) && formatImportance.contains("prefer_drc")) {
                    audioQualityId = "ba[format_id$=-drc]/${audioQualityId.ifEmpty { baFallback }}"
                }

                if ((audioQualityId.isBlank() || audioQualityId == baFallback) && preferredLanguage.isNotBlank()) {
                    audioQualityId = "ba[language^=$preferredLanguage]/${audioQualityId.ifEmpty { baFallback }}"
                }

                if (audioQualityId.isNotBlank()) {
                    if (audioQualityId.matches(".*-[0-9]+.*".toRegex())) {
                        audioQualityId = if(!downloadItem.format.lang.isNullOrBlank() && downloadItem.format.lang != "None"){
                            "ba[format_id~='^(${audioQualityId.split("-")[0]})'][language^=${downloadItem.format.lang}]/$baFallback"
                        }else{
                            "$audioQualityId/${audioQualityId.split("-")[0]}"
                        }
                    }

                    request.addOption("-f", audioQualityId)
                }

                request.addOption("-x")
                val ext = downloadItem.container

                val formatSorting = mutableListOf<String>()
                val useCustomFormatSorting = sharedPreferences.getBoolean("use_format_sorting", false)
                if (useCustomFormatSorting) {
                    formatSorting.add("hasaud")
                }

                for(order in formatImportance) {
                    when(order) {
                        "smallsize" -> {
                            formatSorting.add("+size")
                        }
                        "file_size" -> {
                            formatSorting.add("size")
                        }
//                        "language" -> {
//                            if (preferredLanguage.isNotBlank()) {
//                                formatSorting.add("lang:${preferredLanguage}")
//                            }
//                        }
                        "codec" -> {
                            if (aCodecPref.isNotBlank()){
                                formatSorting.add("acodec:$aCodecPref")
                            }
                        }
                        "container" -> {
                            if(ext.isNotBlank()){
                                if(!ext.matches("(webm)|(Default)|(${context.getString(R.string.defaultValue)})".toRegex()) && supportedContainers.contains(ext)){
                                    request.addOption("--audio-format", ext)
                                    formatSorting.add("aext:$ext")
                                }
                            }
                        }
                    }
                }

                // YTindir: a quick audio choice always gets its codec first and its file type
                if (QuickFormats.isQuickAudio(downloadItem.format)) {
                    formatSorting.removeAll { it.startsWith("acodec:") }
                    if (aCodecPref.isNotBlank()) formatSorting.add(0, "acodec:$aCodecPref")
                    if (ext.isNotBlank() && supportedContainers.contains(ext) && !request.toString().contains("--audio-format")) {
                        request.addOption("--audio-format", ext)
                    }
                }

                if (downloadItem.format.format_id == context.resources.getString(R.string.worst_quality) || downloadItem.format.format_id == "wa" || downloadItem.format.format_id == "worst") {
                    formatSorting.remove("size")
                    formatSorting.remove("+size")
                    formatSorting.addAll(0,listOf("+abr"))
                }

                if (abrSort.isNotBlank()){
                    formatSorting.add(0, "abr:${abrSort}")
                }

                // our sort fields outrank yt-dlp's default lang field, so a smaller or matching auto-dub would beat the original track
                if (preferredLanguage.isBlank()) {
                    formatSorting.add(0, "lang")
                }

                if (downloadItem.downloadSections.isNotBlank()) {
                    formatSorting.add(0, "proto:https")
                }

                if(formatSorting.isNotEmpty()) {
                    request.addOption("-S", formatSorting.joinToString(","))
                }

                request.addOption("-P", downDir.absolutePath)

                if (downloadItem.audioPreferences.splitByChapters && downloadItem.downloadSections.isBlank()){
                    request.addOption("--split-chapters")
                    request.addOption("-o", "chapter:%(section_number)d - %(section_title)s.%(ext)s")
                }else{
                    if (embedMetadata){
                        metadataCommands.addOption("--embed-metadata")

                        val emptyAuthor = downloadItem.author.isEmpty()
                        val usePlaylistMetadata = sharedPreferences.getBoolean("playlist_as_album", false)
                        val allArtistsInAlbumArtist = sharedPreferences.getBoolean("all_artists_in_album_artist", false)

                        // album artist fallback: the first of the artists, or all of them (some players group albums by the full list)
                        val artistFields = listOfNotNull("playlist_uploader".takeIf { usePlaylistMetadata }, "artist", "uploader".takeIf { emptyAuthor }).joinToString(",")
                        val artistPattern = if (allArtistsInAlbumArtist) "(?P<default_album_artist>.*)" else "^(?P<default_album_artist>.*?)(?:(?=,\\s+)|$)"
                        metadataCommands.addOption("--parse-metadata", "%($artistFields|)s:$artistPattern")

                        if (usePlaylistMetadata) {
                            metadataCommands.addOption("--parse-metadata", "%(album,playlist_title,playlist|)s:%(meta_album)s")
                        }


                        metadataCommands.addOption("--parse-metadata", "%(album_artist,default_album_artist|)s:%(album_artist)s")
                        metadataCommands.addOption("--parse-metadata", "%(release_year,release_date>%Y,upload_date>%Y)s:(?P<meta_date>\\d+)")

                        if (isPlaylistItem) {
                            metadataCommands.addOption("--parse-metadata", "%(track_number,playlist_index)d:(?P<track_number>\\d+)")
                        }
                    }

                    val cropThumb = downloadItem.audioPreferences.cropThumb ?: sharedPreferences.getBoolean("crop_thumbnail", true)
                    if (downloadItem.audioPreferences.embedThumb){
                        metadataCommands.addOption("--embed-thumbnail")
                        if (!request.toString().contains("--convert-thumbnails")) metadataCommands.addOption("--convert-thumbnails", thumbnailFormat!!)

                        val thumbnailConfig = StringBuilder("")
                        val cropConfig = """-vf crop=\"'if(gt(ih,iw),iw,ih)':'if(gt(iw,ih),ih,iw)'\"""""
                        if (thumbnailFormat == "jpg")  thumbnailConfig.append("""--ppa "ThumbnailsConvertor:-qmin 1 -q:v 1"""")
                        if (cropThumb){
                            if (thumbnailFormat == "jpg") {
                                thumbnailConfig.deleteCharAt(thumbnailConfig.length - 1)
                                thumbnailConfig.append(""" $cropConfig""")
                            }
                            else thumbnailConfig.append("""--ppa "ThumbnailsConvertor:$cropConfig""")
                        }

                        if (thumbnailConfig.isNotBlank()){
                            request.addOption(thumbnailConfig.toString())
                        }

                    }

                    if (filenameTemplate.isNotBlank()){
                        request.addOption("-o", "${filenameTemplate.removeSuffix(".%(ext)s")}.%(ext)s")
                    }

                    //lyrics timing and duration only make sense for the full track
                    val audioPrefs = downloadItem.audioPreferences
                    if ((audioPrefs.embedLyrics || audioPrefs.saveLrc) && downloadItem.downloadSections.isBlank()) {
                        val lyricsUtil = LyricsUtil(context)
                        val args = mutableListOf(
                            //after_move so it runs once audio extraction, metadata and thumbnail are done
                            "when=after_move",
                            "embed=${if (audioPrefs.embedLyrics) 1 else 0}",
                            "lrc=${if (audioPrefs.saveLrc) 1 else 0}",
                            "offset=${audioPrefs.lyricsOffset}",
                            "order=${lyricsUtil.order.joinToString(",") { it.key }}",
                            "level=${lyricsUtil.wantedLevel.key}"
                        )
                        if (audioPrefs.lyricsId.isNotBlank() && audioPrefs.lyricsId != "0") {
                            args.add("provider=${audioPrefs.lyricsProvider}")
                            args.add("id=${audioPrefs.lyricsId}")
                        }
                        request.addOption("--use-postprocessor", "Lyrics:${args.joinToString(";")}")
                    }
                }

                if (downloadItem.audioPreferences.bitrate.isNotBlank()) {
                    request.addOption("--audio-quality", downloadItem.audioPreferences.bitrate)
                } else if (downloadItem.format.format_id == QuickFormats.AUDIO_MP3) {
                    // YTindir: the quick list's MP3 is 192 kbps
                    request.addOption("--audio-quality", "${QuickFormats.MP3_KBPS}K")
                }

            }
            DownloadType.video -> {
                val supportedContainers = context.resources.getStringArray(R.array.video_containers)

                if (downloadItem.videoPreferences.addChapters && downloadItem.downloadSections.isBlank()) {
                    if (sharedPreferences.getBoolean("use_sponsorblock", false)){
                        request.addOption("--sponsorblock-mark", "all")
                    }
                    request.addOption("--embed-chapters")
                }

                if (embedMetadata) {
                    metadataCommands.add("--embed-metadata")
                }

                val videoPrefs = downloadItem.videoPreferences
                val wantsSubs = videoPrefs.writeSubs || videoPrefs.writeAutoSubs
                if (videoPrefs.writeSubs){
                    request.addOption("--write-subs")
                }

                if(videoPrefs.writeAutoSubs){
                    request.addOption("--write-auto-subs")
                }

                if (videoPrefs.embedSubs) {
                    // YTindir: the subtitle files stay next to the video only when asked for
                    if (wantsSubs && !videoPrefs.keepSubFiles) {
                        request.addOption("--compat-options", "no-keep-subs")
                    }

                    request.addOption("--embed-subs")
                }

                if (videoPrefs.embedSubs || wantsSubs){
                    val subFormat = sharedPreferences.getString("sub_format", "")
                    if(subFormat!!.isNotBlank()){
                        request.addOption("--sub-format", "${subFormat}/best")
                        request.addOption("--convert-subtitles", subFormat)
                    } else if (wantsSubs && videoPrefs.keepSubFiles &&
                        !(videoPrefs.embedSubs && downloadItem.container.equals("webm", ignoreCase = true))) {
                        // YTindir: a kept file as .srt, which every player opens (webm embeds only WebVTT)
                        request.addOption("--convert-subtitles", "srt")
                    }
                    request.addOption("--sub-langs", videoPrefs.subsLanguages.ifEmpty { ".*-orig" })
                }

                // YTindir: a subtitle that can't be downloaded (YouTube often answers translations with
                // 429 Too Many Requests) is only a warning then, the video still downloads; an error of
                // the video itself still fails the download
                if (wantsSubs) {
                    request.addOption("--ignore-errors")
                }

                if (downloadItem.videoPreferences.burnSubs) {
                    request.addOption("--use-postprocessor", "BurnSubs:preset=$internalPluginFFmpegPreset")
                }

                var cont = ""
                val outputContainer = downloadItem.container

                if(
                    outputContainer.isNotEmpty() &&
                    outputContainer != "Default" &&
                    outputContainer != context.getString(R.string.defaultValue) &&
                    supportedContainers.contains(outputContainer)
                ){
                    cont = outputContainer

                    val cantRecode = listOf("avi")
                    if (downloadItem.videoPreferences.recodeVideo && !cantRecode.contains(cont)) {
                        request.addOption("--recode-video", outputContainer.lowercase())
                    }else if (!downloadItem.videoPreferences.compatibilityMode){
                        request.addOption("--merge-output-format", outputContainer.lowercase())
                    }

                    if (!listOf("webm", "avi", "flv", "gif").contains(outputContainer.lowercase())) {
                        if (downloadItem.videoPreferences.embedThumbnail) {
                            metadataCommands.addOption("--embed-thumbnail")
                            if (!request.toString().contains("--convert-thumbnails")) request.addOption("--convert-thumbnails", thumbnailFormat!!)
                        }
                    }
                }
                var acont = sharedPreferences.getString("audio_format", "")!!
                if (acont == "Default") acont = ""

                //format logic
                var videoF = downloadItem.format.format_id
                var altAudioF = ""
                var audioF = downloadItem.videoPreferences.audioFormatIDs.joinToString("+") { f ->
                    val format = downloadItem.allFormats.find { it.format_id == f }
                    format?.run {
                        if (this.format_id.matches(".*-[0-9]+".toRegex())) {
                            if (!this.lang.isNullOrBlank() && this.lang != "None") {
                                "ba[format_id~='^(${this.format_id.split("-")[0]})'][language^=${this.lang}]"
                            } else {
                                altAudioF = this.format_id.split("-")[0]
                                this.format_id
                            }
                        } else {
                            this.format_id
                        }
                    } ?: if (f == "wa") "" else f
                }.ifBlank { "ba" }
                val preferredAudioLanguage = sharedPreferences.getString("audio_language", "")!!
                val preferDRCAudio = sharedPreferences.getBoolean("prefer_drc_audio", false)
                val usingWorstAudio = downloadItem.videoPreferences.audioFormatIDs.any { it == "wa" }

                if (downloadItem.videoPreferences.removeAudio) audioF = ""

                var abrSort = ""
                if(audioF.contains("kbps_ytdlnisgeneric")){
                    abrSort = audioF.split("kbps")[0]
                    audioF = ""
                }

                val f = StringBuilder()

                val preferredCodec = sharedPreferences.getString("video_codec", "")
                val vCodecPrefIndex = context.getStringArray(R.array.video_codec_values).indexOf(preferredCodec)
                var vCodecPref = context.getStringArray(R.array.video_codec_values_ytdlp)[vCodecPrefIndex]

                // YTindir: H.264 re-encodes keep a quality close to the source (CRF 18) at a speed a
                // phone can manage (veryfast unless another preset is chosen), AAC at 192 kbps
                val recoderArgs = "CompatibleRecoder:preset=${internalPluginFFmpegPreset!!.ifBlank { "veryfast" }};crf=18;audio_bitrate=192k"
                if (downloadItem.videoPreferences.compatibilityMode) {
                    request.addOption("--merge-output-format", "mp4")
                    request.addOption("--remux-video", "mp4")
                    request.addOption("--use-postprocessor", recoderArgs)
                    vCodecPref = "h264"
                    aCodecPref = "aac"
                }

                // YTindir: an mp4 video gets AAC audio, the codec mp4 plays with everywhere;
                // the audio codec setting (e.g. Opus) is for audio downloads and other containers
                if (cont.equals("mp4", ignoreCase = true)) {
                    aCodecPref = "aac"
                    // the audio format setting (e.g. mp3) is the output of audio downloads, not a stream to look for
                    acont = "m4a"
                }

                val defaultFormats = context.resources.getStringArray(R.array.video_formats_values)
                val usingGenericFormat = defaultFormats.contains(videoF) || downloadItem.allFormats.isEmpty() || downloadItem.allFormats == formatUtil.getGenericVideoFormats(context.resources)
                var hasGenericResulutionFormat = ""
                if (!usingGenericFormat){
                    // with audio removed
                    if (audioF.isBlank()){
                        f.append("$videoF/bv/b")
                    }else{
                        //with audio
                        f.append("$videoF+$audioF/")
                        if (altAudioF.isNotBlank()){
                            f.append("$videoF+$altAudioF/")
                        }
                        if (!f.contains("$videoF+ba")) {
                            if (preferredAudioLanguage.isNotEmpty()) {
                                f.append("$videoF+ba[language^=$preferredAudioLanguage]/")
                            }else if (preferDRCAudio) {
                                f.append("$videoF+ba[format_id$=-drc]/")
                            }else {
                                f.append("$videoF+ba/")
                            }
                        }
                        // YTindir: a YouTube stream that is gone when the download starts: the same quality in another
                        // one, before the 360p file with sound in it
                        // (Facebook: before its "hd" file)
                        if (downloadItem.url.isYoutubeURL() || SocialMediaUtil.siteOf(downloadItem.url) == SocialMediaUtil.Site.FACEBOOK) {
                            downloadItem.format.height?.takeIf { it > 0 }?.let { f.append("bv[height<=$it]+ba/") }
                        }
                        f.append("$videoF/b")


                        if (audioF.count("+") > 0){
                            request.addOption("--audio-multistreams")
                        }
                    }
                }else{
                    if (videoF == context.resources.getString(R.string.best_quality) || videoF == "best" || videoF == context.resources.getString(
                            R.string.worst_quality) || videoF == "worst") {
                        videoF = "bv"
                    }else if (defaultFormats.contains(videoF)) {
                        hasGenericResulutionFormat = videoF.split("_")[0].dropLast(1)
                        videoF = "bv"
                    }

                    val preferredFormatIDs = sharedPreferences.getString("format_id", "").toString()
                        .split(",")
                        .filter { it.isNotEmpty() }
                        .ifEmpty { listOf(videoF) }.toMutableList()
                    if (!preferredFormatIDs.contains(videoF)){
                        preferredFormatIDs.add(0, videoF)
                    }
                    // ^ [videoF, preferredID1, preferredID2...]

                    val preferredAudioFormatIDs = sharedPreferences.getString("format_id_audio", "")
                        .toString()
                        .split(",")
                        .filter { it.isNotBlank() }
                        .ifEmpty {
                            val list = mutableListOf<String>()
                            if (preferredAudioLanguage.isNotEmpty() && !downloadItem.videoPreferences.removeAudio) list.add("ba[language^=$preferredAudioLanguage]")
                            if (preferDRCAudio) list.add("ba[format_id$=-drc]")
                            list
                        }.apply {

                        }.toMutableList()
                    if (!preferredAudioFormatIDs.contains(audioF) && audioF != "ba"){
                        preferredAudioFormatIDs.add(0, audioF)
                    }

                    if (preferredAudioFormatIDs.contains("wa")) {
                        preferredFormatIDs.remove("wa")
                    }

                    // ^ [audioF, preferredAID1, preferredAID2, ....]
                    if (preferredAudioFormatIDs.any{it.contains("+")}){
                        request.addOption("--audio-multistreams")
                    }


                    preferredFormatIDs.forEach { v ->
                        preferredAudioFormatIDs.filter { it.isNotBlank() }.forEach { a ->
                            f.append("$v+$a/")
                        }
                        //build format with just videoformatid and audio if remove audio is not checked
                        if (!downloadItem.videoPreferences.removeAudio){
                            //build format with audio with preferred language
                            if (preferredAudioLanguage.isNotBlank()){
                                val al = if (v == "wv"){
                                    "$v+wa[language^=$preferredAudioLanguage]/"
                                }else{
                                    "$v+ba[language^=$preferredAudioLanguage]/"
                                }
                                if (!f.contains(al)) f.append(al)
                            }
                            //build format with best audio
                            if (!f.contains("$v+ba/") && !f.contains("wa")) f.append("$v+ba/")
                            //build format with standalone video
                            if (v == "wv"){
                                f.append("w/")
                            }else{
                                if (v != "bv") f.append("$v/")
                            }
                        }
                    }

                    if(!f.endsWith("b/")){
                        //last fallback
                        if (f.isBlank()) {
                            f.append("bv/")
                        }

                        f.append("b")
                    }

                }

                val formatImportance = formatUtil.getVideoFormatImportance().toMutableList()
                val formatSorting = mutableListOf<String>()

                for(order in formatImportance) {
                    when(order) {
                        "smallsize" -> {
                            formatSorting.add("+size")
                        }
                        "file_size" -> {
                            formatSorting.add("size")
                        }
                        "no_audio" -> {
                            formatSorting.add("+hasaud")
                        }
                        "codec" -> {
                            if (vCodecPref.isNotBlank()) formatSorting.add("vcodec:$vCodecPref")
                            if (aCodecPref.isNotBlank()) formatSorting.add("acodec:$aCodecPref")
                        }
                        "resolution" -> {
                            if (hasGenericResulutionFormat.isNotBlank()) {
                                formatSorting.add("res:${hasGenericResulutionFormat}")
                            }
                        }
                        "container" -> {
                            if (!downloadItem.videoPreferences.compatibilityMode) {
                                if (cont.isNotBlank()) formatSorting.add("vext:$cont")
                                if (acont.isNotBlank()) formatSorting.add("aext:$acont")
                            }
                        }
                    }
                }
                // YTindir: after resolution, codec and container, take the highest frame rate the video has
                if (hasGenericResulutionFormat.isNotBlank()) formatSorting.add("fps")

                // YTindir: Instagram, X, TikTok, Facebook and VK get their best quality (yt-dlp's own order
                // already puts Instagram's dash first), not the resolution cap or codec; with a format
                // picked on the card too, so its fallbacks don't fall to H.264 (720p on Instagram)
                val socialSite = SocialMediaUtil.siteOf(downloadItem.url)
                if (socialSite != null) {
                    formatSorting.removeAll { it.startsWith("res:") || it.startsWith("vcodec:") || it.startsWith("vext:") || it == "fps" }
                }

                // YTindir: the quick card's choices: the resolution first, then the frame rate, SDR (HDR files look
                // washed out on most screens), then the codec they stand for (H.264, or AV1 before VP9 for 2K and 4K),
                // whatever the order setting says
                val quickVideoCodec = if (usingGenericFormat && socialSite == null && hasGenericResulutionFormat.isNotBlank()) {
                    QuickFormats.ytdlpVideoCodec(downloadItem.format)
                } else null
                if (quickVideoCodec != null) {
                    formatSorting.removeAll { it.startsWith("res:") || it.startsWith("vcodec:") || it == "fps" }
                    formatSorting.addAll(0, listOf("res:$hasGenericResulutionFormat", "fps", "hdr:SDR", "vcodec:$quickVideoCodec"))
                }

                // YTindir: Facebook without a chosen format, as the card picks it: the highest quality, SDR, H.264
                // before the others
                if (usingGenericFormat && socialSite == SocialMediaUtil.Site.FACEBOOK) {
                    formatSorting.addAll(0, listOf("res", "hdr:SDR", "vcodec:h264"))
                }

                if (downloadItem.format.format_id == context.resources.getString(R.string.worst_quality) || downloadItem.format.format_id == "worst") {
                    formatSorting.remove("+size")
                    formatSorting.remove("size")
                    formatSorting.addAll(0, listOf("+br","+res","+fps"))
                }

                if (abrSort.isNotBlank()) {
                    formatSorting.add("abr:${abrSort}")
                } else if (usingWorstAudio) {
                    formatSorting.add("+abr")
                }

                // our sort fields outrank yt-dlp's default lang field, so a smaller or matching auto-dub would beat the original track
                if (preferredAudioLanguage.isBlank()) {
                    formatSorting.add(0, "lang")
                }

                if (downloadItem.downloadSections.isNotBlank()) {
                    formatSorting.add(0, "proto:https")
                }

                if (formatSorting.isNotEmpty()) {
                    request.addOption("-S", formatSorting.joinToString(","))
                }

                var formatString = f.toString().replace("/$".toRegex(), "")
                // YTindir: without a chosen format, Facebook's best dash stream (not its "sd"/"hd" files)
                // and VK's best hls or dash stream (not its "url…" mp4 files)
                if (usingGenericFormat && !downloadItem.videoPreferences.removeAudio) {
                    when (socialSite) {
                        SocialMediaUtil.Site.FACEBOOK -> {
                            // the order (-S, above) picks its highest quality, as on the card
                            formatString = "bv*[format_note*=DASH]+ba/b[format_note*=DASH]/$formatString"
                        }
                        // Instagram: H.264 / 8-bit VP9 first (its app API also has AV1 and HDR VP9)
                        SocialMediaUtil.Site.INSTAGRAM ->
                            formatString = "bv*${SocialMediaUtil.PLAIN_VIDEO_FILTER}+ba/$formatString"
                        // the separate HLS video first (as the list shows it), with the best audio (DASH first)
                        SocialMediaUtil.Site.VK ->
                            formatString = "bv*[format_id^=hls_fmp4]+ba[format_id^=dash]/bv*[format_id^=hls_fmp4]+ba/" +
                                "bv*[format_id!^=url][format_id!^=cache]+ba/b[format_id!^=url][format_id!^=cache]/$formatString"
                        else -> {}
                    }
                }
                // YTindir: a quick choice looks for its codec first; the usual order stays as fallback
                if (quickVideoCodec != null) {
                    QuickFormats.videoCodecFilter(downloadItem.format)?.let { filter ->
                        formatString = when {
                            downloadItem.videoPreferences.removeAudio -> "bv$filter/$formatString"
                            preferredAudioLanguage.isNotBlank() ->
                                "bv*$filter+ba[language^=$preferredAudioLanguage]/bv*$filter+ba/$formatString"
                            else -> "bv*$filter+ba/$formatString"
                        }
                    }
                }
                if (downloadItem.downloadSections.isNotBlank()) {
                    // YTindir: cutting goes through ffmpeg, which often fails on HLS (m3u8) audio,
                    // so an https audio stream is tried first and the chosen one stays as fallback
                    val first = formatString.substringBefore("/")
                    if (first.contains("+")) {
                        val alt = first.substringBefore("+") + "+ba[protocol^=http]"
                        if (!formatString.startsWith("$alt/")) formatString = "$alt/$formatString"
                    }
                }
                // YTindir: X's http files fail to download; without a chosen format its best hls stream
                if (usingGenericFormat && SocialMediaUtil.siteOf(downloadItem.url) == SocialMediaUtil.Site.X) {
                    formatString = "bv*[format_id^=hls]+ba[format_id^=hls]/b[format_id^=hls]/$formatString"
                }
                request.addOption("-f", formatString)

                var copyStream = ""

                if (downloadItem.videoPreferences.cropValues.isNotBlank()){
                    val parts = downloadItem.videoPreferences.cropValues.split(":")
                    if (parts.size >= 6) {
                        val x = parts[0].toIntOrNull() ?: 0
                        val y = parts[1].toIntOrNull() ?: 0
                        val w = parts[2].toIntOrNull() ?: 0
                        val h = parts[3].toIntOrNull() ?: 0
                        val refW = parts[4].toIntOrNull() ?: 0
                        val refH = parts[5].toIntOrNull() ?: 0

                        if (w > 0 && h > 0) {
                            // YTindir: cropping re-encodes the video, always to H.264 (High profile, 8-bit
                            // 4:2:0) which every player opens, at a constant quality close to the source
                            // (CRF 20) instead of a bitrate; size and frame rate stay the source's and the
                            // audio is copied as it is (FFmpegCopyStream copies every stream it isn't told
                            // to re-encode)
                            val setting = "-c:v libx264 -profile:v high -pix_fmt yuv420p -crf 20 -preset fast"
                            copyStream = "$setting -vf crop=($w/$refW)*iw:($h/$refH)*ih:($x/$refW)*iw:($y/$refH)*ih"
                        }
                    }
                }

                if (downloadItem.videoPreferences.removeAudio && outputContainer != "gif") {
                    if (copyStream.isBlank()) {
                        copyStream = "-c copy"
                    }
                    copyStream = "$copyStream -an"
                }

                if (copyStream.isNotBlank()) {
                    request.addOption("--use-postprocessor", "FFmpegCopyStream")
                    request.addOption("--ppa", "CopyStream:$copyStream")
                }

                request.addOption("-P", downDir.absolutePath)

                if (downloadItem.videoPreferences.splitByChapters  && downloadItem.downloadSections.isBlank()){
                    request.addOption("--split-chapters")
                    request.addOption("-o", "chapter:%(section_number)d - %(section_title)s.%(ext)s")
                }else{
                    if (filenameTemplate.isNotBlank()){
                        request.addOption("-o", "${filenameTemplate.removeSuffix(".%(ext)s")}.%(ext)s")
                    }
                }

                if (downloadItem.videoPreferences.liveFromStart) {
                    request.addOption("--live-from-start")
                }

                downloadItem.videoPreferences.waitForVideoMinutes.apply {
                    if (this > 0) {
                        request.addOption("--wait-for-video", this * 60)
                    }
                }

            }
            DownloadType.command -> {
                if (!writtenPath) {
                    request.addOption("-P", downDir.absolutePath)
                }

                // YTindir: the quick card's thumbnail download reads YouTube like the other downloads
                if (downloadItem.format.format_id == QuickFormats.THUMBNAIL && downloadItem.url.isYoutubeURL()) {
                    ytDlRequest.setYoutubeExtractorArgs(downloadItem.url)
                }

                request.addOption(downloadItem.format.format_note)
            }

            else -> {}
        }

        // last, so they win over the meta_album and meta_date rules above
        if (embedMetadata) {
            MetadataTag.tagsOf(downloadItem)?.let { tags ->
                MetadataTag.parseMetadataArgs(tags, downloadItem.type).forEach {
                    metadataCommands.addOption("--parse-metadata", it)
                }
                if (MetadataTag.needsContainerTags(tags)) {
                    request.addOption("--use-postprocessor", "ContainerTags:when=after_move")
                }
            }
        }

        request.merge(metadataCommands)

        if (downloadItem.extraCommands.isNotBlank() && downloadItem.type != DownloadType.command){
            request.addOption(downloadItem.extraCommands)
        }

        if (request.toString().contains("sponsorblock")) {
            val sponsorBlockURL = sharedPreferences.getString("sponsorblock_url", "")!!
            if (sponsorBlockURL.isNotBlank()) request.addOption("--sponsorblock-api", sponsorBlockURL)
        }

        val ytdlpCache = File(FileUtil.getCacheYTDLPPath(context))
        ytDlRequest.addOption("--cache-dir", ytdlpCache.absolutePath)

        val cache = File(FileUtil.getCacheDownloadsPath(context))
        cache.mkdirs()
        val conf = File(cache.absolutePath + "/${System.currentTimeMillis()}${UUID.randomUUID()}.txt")
        conf.createNewFile()
        conf.writeText(request.toString())
        ytDlRequest.addOption("--config-locations", conf.absolutePath)

        return ytDlRequest
    }

    companion object {
        const val DEFAULT_CONCURRENT_FRAGMENTS = 4
        const val DEFAULT_RETRIES = "30"
        const val DEFAULT_DOWNLOAD_SOCKET_TIMEOUT = "60"
        const val INSTAGRAM_APP_API_ARGS = "instagram:app_id=ios"
        /** app audio at or above this (or xHE-AAC) is taken without looking at the app's single-file video */
        const val GOOD_APP_AUDIO_KBPS = 110
        const val INSTAGRAM_IOS_USER_AGENT = "Instagram 361.0.0.35.82 (iPhone14,5; iOS 17_6; en_US; en; " +
            "scale=3.00; 1170x2532; 674117118) AppleWebKit/420+"

        /** see the instance's useCookiesFor */
        fun useCookiesFor(context: Context, url: String?): Boolean {
            val prefs = PreferenceManager.getDefaultSharedPreferences(context)
            if (!prefs.getBoolean("use_cookies", false)) return false
            if (SocialMediaUtil.siteOf(url) != SocialMediaUtil.Site.INSTAGRAM) return true
            var stale = false
            FileUtil.getCookieFile(context) { stale = SocialMediaUtil.isInstagramSessionStale(prefs, File(it)) }
            return !stale
        }

        /** see the instance's canUseInstagramAppAudio; also for the download card's labels */
        fun canUseInstagramAppAudio(context: Context, url: String): Boolean {
            if (SocialMediaUtil.siteOf(url) != SocialMediaUtil.Site.INSTAGRAM) return false
            if (!useCookiesFor(context, url)) return false
            if (!PreferenceManager.getDefaultSharedPreferences(context).getBoolean("instagram_app_api", true)) return false
            var session = false
            FileUtil.getCookieFile(context) { session = SocialMediaUtil.hasInstagramSession(File(it)) }
            return session
        }
    }
}
