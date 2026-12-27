package com.deniscerri.ytdl.util

import android.util.Log
import com.deniscerri.ytdl.database.models.Format
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.currentCoroutineContext
import okhttp3.FormBody
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONObject
import java.util.concurrent.TimeUnit

/**
 * YTindir: Instagram, X, TikTok, Facebook and VK helpers: picking their best quality by default,
 * short file names like "fifaworldcup_DdhJKSdzuMT" and TikTok's original (source) video.
 * (VK keeps its own titles: they are real video titles, as on YouTube.)
 */
object SocialMediaUtil {

    enum class Site { INSTAGRAM, X, TIKTOK, FACEBOOK, VK }

    /** The TikTok original quality "format", resolved through tikwm.com when the download starts. */
    const val TIKTOK_ORIGINAL_FORMAT_ID = "original"
    private const val OLD_TIKTOK_ORIGINAL_FORMAT_ID = "tikwm-original"

    fun isTikTokOriginal(formatId: String?) =
        formatId == TIKTOK_ORIGINAL_FORMAT_ID || formatId == OLD_TIKTOK_ORIGINAL_FORMAT_ID

    private val instagramRegex = Regex("""^(?:https?://)?(?:[\w-]+\.)*(?:instagram\.com|instagr\.am)/""", RegexOption.IGNORE_CASE)
    private val xRegex = Regex("""^(?:https?://)?(?:[\w-]+\.)*(?:twitter\.com|x\.com|fxtwitter\.com|vxtwitter\.com|fixupx\.com)/""", RegexOption.IGNORE_CASE)
    private val tiktokRegex = Regex("""^(?:https?://)?(?:[\w-]+\.)*tiktok\.com/""", RegexOption.IGNORE_CASE)
    private val facebookRegex = Regex("""^(?:https?://)?(?:[\w-]+\.)*(?:facebook\.com|fb\.com|fb\.watch)/""", RegexOption.IGNORE_CASE)
    private val vkRegex = Regex("""^(?:https?://)?(?:[\w-]+\.)*(?:vk\.com|vk\.ru|vkvideo\.ru)/""", RegexOption.IGNORE_CASE)

    fun siteOf(url: String?): Site? {
        if (url.isNullOrBlank()) return null
        val u = url.trim()
        return when {
            instagramRegex.containsMatchIn(u) -> Site.INSTAGRAM
            xRegex.containsMatchIn(u) -> Site.X
            tiktokRegex.containsMatchIn(u) -> Site.TIKTOK
            facebookRegex.containsMatchIn(u) -> Site.FACEBOOK
            vkRegex.containsMatchIn(u) -> Site.VK
            else -> null
        }
    }

    fun siteOf(url: String?, extractor: String?): Site? {
        siteOf(url)?.let { return it }
        val e = extractor.orEmpty().lowercase()
        return when {
            e.startsWith("instagram") -> Site.INSTAGRAM
            e.startsWith("twitter") -> Site.X
            e.startsWith("tiktok") -> Site.TIKTOK
            e.startsWith("facebook") -> Site.FACEBOOK
            // (not "vkplay", a streaming site of its own)
            e == "vk" || e.startsWith("vkwallpost") -> Site.VK
            else -> null
        }
    }

    private fun JSONObject.text(vararg keys: String): String {
        for (k in keys) {
            val v = optString(k, "").trim()
            if (v.isNotBlank() && v != "null" && v != "NA") return v
        }
        return ""
    }

    private fun idFromUrl(site: Site, url: String): String {
        val regex = when (site) {
            Site.INSTAGRAM -> Regex("""/(?:p|reels?|tv|stories/[^/]+)/([\w-]+)""")
            Site.X -> Regex("""/status(?:es)?/(\d+)""")
            Site.TIKTOK -> Regex("""/(?:video|photo)/(\d+)""")
            // facebook.com/<page>/videos/<id>, /reel/<id>, /watch/?v=<id>, video.php?v=<id>
            Site.FACEBOOK -> Regex("""(?:/videos/(?:[^/?#]+/)?|/reel/|[?&]v=)(\d+)""")
            Site.VK -> Regex("""video(-?\d+_\d+)""")
        }
        return regex.find(url)?.groupValues?.get(1).orEmpty()
    }

    // facebook.com/<page>/videos/<id>: the page's user name, when the link has it
    private val facebookVanityRegex = Regex("""facebook\.com/([\w.-]+)/videos/""", RegexOption.IGNORE_CASE)
    private val facebookNotNames = setOf("watch", "reel", "reels", "share", "video", "videos", "groups", "events", "pg", "people", "story.php", "permalink.php")

    private fun facebookUserName(url: String): String {
        val name = facebookVanityRegex.find(url)?.groupValues?.get(1).orEmpty()
        return name.takeIf { it.isNotBlank() && it.lowercase() !in facebookNotNames && !it.all(Char::isDigit) }.orEmpty()
    }

    /**
     * A short, meaningful title for posts whose real title is just "Video by …" or a long caption:
     * the account's user name, then the post's id, e.g. "fifaworldcup_DdhJKSdzuMT".
     */
    fun fileTitle(site: Site, json: JSONObject, url: String, fallbackAuthor: String): String? {
        if (site == Site.VK) return null
        val handles = when (site) {
            // Instagram: channel is the user name, uploader the full name, uploader_id a number
            Site.INSTAGRAM -> json.text("channel", "uploader_id")
            // X: uploader_id is the @handle, uploader the display name
            Site.X -> json.text("uploader_id", "channel_id")
            // TikTok: uploader is the @handle, channel the nickname, uploader_id a number
            Site.TIKTOK -> json.text("uploader", "creator")
            // Facebook: no @handle, so the page name in the link, otherwise the name it shows
            Site.FACEBOOK -> facebookUserName(url).ifBlank { json.text("uploader", "channel") }
            Site.VK -> ""
        }.removePrefix("@")
        val handle = handles.takeIf { it.isNotBlank() && !it.all(Char::isDigit) }
            ?: fallbackAuthor.ifBlank { json.text("uploader", "channel") }

        val id = when (site) {
            Site.INSTAGRAM -> idFromUrl(site, url).ifBlank { json.text("display_id", "id") }
            Site.X -> json.text("display_id").ifBlank { idFromUrl(site, url) }.ifBlank { json.text("id") }
            Site.TIKTOK -> json.text("id").ifBlank { idFromUrl(site, url) }
            Site.FACEBOOK -> json.text("id").ifBlank { idFromUrl(site, url) }
            Site.VK -> ""
        }

        if (handle.isBlank() && id.isBlank()) return null
        // one of a post's several videos (an Instagram carousel): _1, _2…, so they don't end up
        // as "name", "name (1)", "name (2)"
        val index = json.optInt("playlist_index", 0)
        val count = maxOf(json.optInt("n_entries", 0), json.optInt("playlist_count", 0))
        val number = if (index > 0 && count > 1) "_$index" else ""
        return listOf(handle, id).filter { it.isNotBlank() }.joinToString("_") + number
    }

    /**
     * [fileTitle] for a download that starts before the post was read (a quick download):
     * a yt-dlp output template that gives the same "username_postid" name, instead of
     * "Video by …" or a whole tweet. Null when the site keeps yt-dlp's own title.
     */
    fun outputTitleTemplate(url: String): String? {
        val site = siteOf(url) ?: return null
        val urlId = idFromUrl(site, url)
        // "handle_" only when yt-dlp knows the handle
        val handle = when (site) {
            Site.INSTAGRAM -> "%(channel,uploader_id&{}_|)s"
            Site.X -> "%(uploader_id&{}_|)s"
            Site.TIKTOK -> "%(uploader,creator&{}_|)s"
            Site.FACEBOOK -> facebookUserName(url).takeIf { it.isNotBlank() }?.let { "${it.replace("%", "%%")}_" }
                ?: "%(uploader,channel&{}_|)s"
            Site.VK -> return null
        }
        val id = when (site) {
            // (a shared Facebook link has no id in it; the post's own id matches /videos/<id>)
            Site.FACEBOOK -> "%(id)s"
            Site.TIKTOK -> urlId.ifBlank { "%(id)s" }
            else -> urlId.ifBlank { "%(display_id,id)s" }
        }
        // posts with several videos (an Instagram carousel, a tweet with two videos) get _1, _2…
        return handle + id + "%(playlist_index&_{}|)s"
    }

    /**
     * Instagram's app API also offers AV1, HEVC and 10-bit VP9 (profile 2, HDR) streams,
     * whose colours come out wrong in many players: H.264 and 8-bit VP9 come first, as on the website.
     */
    fun isPlainVideoCodec(vcodec: String?): Boolean {
        val v = vcodec.orEmpty().lowercase()
        if (v.isBlank() || v == "none") return true
        return listOf("av01", "av1", "vp09.02", "vp09.03", "hvc1", "hev1", "hevc", "h265", "dvh").none { v.startsWith(it) }
    }

    /** A yt-dlp format filter with the same rule as [isPlainVideoCodec]. */
    const val PLAIN_VIDEO_FILTER = "[vcodec!^=av01][vcodec!^=vp09.02][vcodec!^=vp09.03][vcodec!^=hvc1][vcodec!^=hev1][vcodec!^=dvh]"

    /** Whether a Netscape cookies file holds a logged-in Instagram session. */
    fun hasInstagramSession(cookieFile: java.io.File): Boolean = runCatching {
        cookieFile.useLines { lines ->
            lines.any { l ->
                val parts = l.split('\t')
                parts.size >= 7 && parts[0].contains("instagram.com") && parts[5] == "sessionid" && parts[6].isNotBlank()
            }
        }
    }.getOrDefault(false)

    private fun instagramSessionId(cookieFile: java.io.File): String? = runCatching {
        cookieFile.useLines { lines ->
            lines.map { it.split('\t') }
                .firstOrNull { p -> p.size >= 7 && p[0].contains("instagram.com") && p[5] == "sessionid" && p[6].isNotBlank() }
                ?.get(6)
        }
    }.getOrNull()

    /*
     * YTindir: an Instagram account logged out (on the phone, the website or by Instagram itself)
     * leaves its sessionid in the saved cookies. Instagram then answers yt-dlp with its login page
     * and every post fails with "Failed to parse JSON". Such a session is marked here once a post
     * works without the cookies, so Instagram posts are read as a logged-out visitor (the website
     * version) until the session changes (a new login) or a few hours pass.
     */
    private const val STALE_SESSION_PREF = "instagram_stale_session_v2"
    private const val STALE_SESSION_HOURS = 12L

    private fun sessionKey(sessionId: String) = sessionId.hashCode().toString(16)

    /** Whether Instagram posts should skip the cookies because their session no longer works. */
    fun isInstagramSessionStale(prefs: android.content.SharedPreferences, cookieFile: java.io.File): Boolean {
        val saved = prefs.getString(STALE_SESSION_PREF, null)?.split('|') ?: return false
        if (saved.size != 2) return false
        val sessionId = instagramSessionId(cookieFile) ?: return false
        val fresh = System.currentTimeMillis() - (saved[1].toLongOrNull() ?: 0L) < TimeUnit.HOURS.toMillis(STALE_SESSION_HOURS)
        return fresh && saved[0] == sessionKey(sessionId)
    }

    /**
     * Asks Instagram whether the saved session is still logged in: true when it is, false when
     * Instagram says it needs a login, null when that couldn't be found out (no network, etc.).
     * Only a definite "logged out" lets posts skip the cookies, so one failed post never does.
     */
    fun checkInstagramSession(cookieFile: java.io.File, userAgent: String = ANDROID_CHROME_UA): Boolean? = runCatching {
        val cookies = cookieFile.useLines { lines ->
            lines.map { it.split('\t') }
                .filter { p -> p.size >= 7 && p[0].contains("instagram.com") && p[5].isNotBlank() }
                .associate { p -> p[5] to p[6] }
        }
        if (cookies["sessionid"].isNullOrBlank()) return@runCatching false
        val cookieHeader = cookies.entries.joinToString("; ") { "${it.key}=${it.value}" }
        val noRedirects = client.newBuilder().followRedirects(false).followSslRedirects(false).build()
        fun ask(request: Request): Boolean? = runCatching {
            noRedirects.newCall(request).execute().use { r ->
                val body = r.body?.string().orEmpty()
                val location = r.header("Location").orEmpty()
                when {
                    body.contains("login_required") || location.contains("/accounts/login") ||
                        location.contains("/challenge") || r.code == 401 || r.code == 403 -> false
                    r.code == 200 && (body.contains("\"form_data\"") || body.contains("\"user\"")) -> true
                    // the login page instead of an answer
                    r.code == 200 && body.trimStart().startsWith("<") -> false
                    r.isRedirect -> false
                    else -> null
                }
            }
        }.getOrNull()
        // the website's own account API, as the browser the login was made in (not also as the
        // iPhone app: a website login used by the app is what gets accounts logged out)
        ask(Request.Builder()
            .url("https://www.instagram.com/api/v1/accounts/edit/web_form_data/")
            .header("User-Agent", userAgent)
            .header("X-IG-App-ID", "936619743392459")
            .header("X-Requested-With", "XMLHttpRequest")
            .header("Accept", "*/*")
            .header("Referer", "https://www.instagram.com/")
            .header("Cookie", cookieHeader)
            .build())
    }.getOrNull()

    /*
     * YTindir: Instagram logs an account out when its session shows up as several different
     * browsers at once: logged in on the phone's WebView, then used by yt-dlp as desktop Chrome, by
     * gallery-dl as Firefox and by the app API as the iPhone app. Every request with the saved
     * Instagram cookies now goes as the same browser the login was made in.
     */
    private const val LOGIN_UA_PREF = "instagram_login_user_agent"

    /** Remembers the browser (User-Agent) the Instagram login of the cookies was made in. */
    fun saveInstagramLoginUserAgent(context: android.content.Context, userAgent: String?) {
        if (userAgent.isNullOrBlank()) return
        androidx.preference.PreferenceManager.getDefaultSharedPreferences(context).edit()
            .putString(LOGIN_UA_PREF, userAgent).apply()
    }

    /**
     * The User-Agent for requests with the saved Instagram cookies: the login's browser (the phone's
     * WebView, its Chrome version) as a desktop browser, the way Chrome's "Desktop site" sends it.
     * Instagram gives a phone browser (a "Mobile" User-Agent) only its H.264 streams up to 720p 30fps;
     * a desktop one also gets the 1080p+ / 60fps VP9 streams. The Cookies browser opens Instagram with
     * this same User-Agent, so the login and the downloads are one and the same browser.
     */
    fun instagramUserAgent(context: android.content.Context): String {
        val saved = androidx.preference.PreferenceManager.getDefaultSharedPreferences(context).getString(LOGIN_UA_PREF, null)
        // (WebSettings.getDefaultUserAgent would start the WebView, which can put the app's
        // resources back on the system's light/dark mode: the WebView package's version instead)
        val chrome = saved?.let { Regex("Chrome/(\\d+)").find(it)?.groupValues?.get(1) }
            ?: runCatching {
                if (android.os.Build.VERSION.SDK_INT >= 26) android.webkit.WebView.getCurrentWebViewPackage()?.versionName else null
            }.getOrNull()?.substringBefore('.')?.takeIf { it.isNotEmpty() && it.all(Char::isDigit) }
            ?: "141"
        return "Mozilla/5.0 (X11; Linux x86_64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/$chrome.0.0.0 Safari/537.36"
    }

    private const val ANDROID_CHROME_UA = "Mozilla/5.0 (Linux; Android 14) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/141.0.0.0 Mobile Safari/537.36"


    fun setInstagramSessionStale(prefs: android.content.SharedPreferences, cookieFile: java.io.File, stale: Boolean) {
        val sessionId = instagramSessionId(cookieFile)
        if (!stale || sessionId == null) {
            prefs.edit().remove(STALE_SESSION_PREF).apply()
            return
        }
        prefs.edit().putString(STALE_SESSION_PREF, "${sessionKey(sessionId)}|${System.currentTimeMillis()}").apply()
    }

    private val client by lazy {
        OkHttpClient.Builder()
            .connectTimeout(20, TimeUnit.SECONDS)
            .readTimeout(30, TimeUnit.SECONDS)
            .build()
    }

    private const val TIKWM = "https://www.tikwm.com"
    private const val BROWSER = "Mozilla/5.0 (Android 14; Mobile; rv:141.0) Gecko/141.0 Firefox/141.0"

    private fun tikwmRequest(url: String) = Request.Builder()
        .url(url)
        .header("User-Agent", BROWSER)
        .header("Accept", "application/json, text/javascript, */*; q=0.01")
        .header("Origin", TIKWM)
        .header("Referer", "$TIKWM/originalDownloader.html")
        .header("X-Requested-With", "XMLHttpRequest")

    private fun getJson(request: Request): JSONObject? = runCatching {
        client.newCall(request).execute().use { r ->
            if (!r.isSuccessful) null else JSONObject(r.body.string())
        }
    }.getOrNull()

    private fun JSONObject.playUrl(): String {
        val url = text("play_url", "url", "hdplay", "play")
        return when {
            url.isBlank() -> ""
            url.startsWith("//") -> "https:$url"
            url.startsWith("/") -> "$TIKWM$url"
            else -> url
        }
    }

    /** Where a TikTok download comes from, and a line about it for the download log. */
    class TikTokSource(val url: String?, val note: String)

    /** What a download of the "Original" gets: its [source], picture, size and bitrate (0 where it isn't known). */
    class TikTokOriginal(val source: TikTokSource, val width: Int = 0, val height: Int = 0, val bytes: Long = 0, val kbps: Int = 0) {
        val readAt = System.currentTimeMillis()
        /** older posts: TikTok's own best format downloads instead of the original (see [findTikTokOriginal]) */
        var usesOwnBest = false
    }

    private const val TIKTOK_LINK_LIFE_MS = 10 * 60_000L
    private val originals = java.util.concurrent.ConcurrentHashMap<String, Deferred<TikTokOriginal>>()
    private val originalsScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    /**
     * The original of a TikTok video. The download card asks for it when it opens (to show its quality and size) and
     * the download when it starts: both get the same answer, tikwm prepares it once. A link is used for 10 minutes,
     * and for one download ([forDownload]): one that fails and is tried again gets a new link.
     */
    suspend fun getTikTokOriginal(videoUrl: String, forDownload: Boolean = false): TikTokOriginal {
        originals.entries.removeAll { (_, d) -> d.isCompleted && !isFresh(d) }
        val answer = originals.computeIfAbsent(videoUrl) { originalsScope.async { findTikTokOriginal(videoUrl) } }.await()
        // only a real answer is kept, a failure is tried again the next time
        if (forDownload || (answer.source.url == null && !answer.usesOwnBest)) originals.remove(videoUrl)
        return answer
    }

    @OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
    private fun isFresh(answer: Deferred<TikTokOriginal>) = !answer.isCancelled && answer.getCompletionExceptionOrNull() == null &&
        System.currentTimeMillis() - answer.getCompleted().readAt < TIKTOK_LINK_LIFE_MS

    /**
     * The link of a TikTok video's original upload, the same one tikwm.com/originalDownloader.html
     * gives. When tikwm can't make one, its HD link; no link only when both fail (the download then
     * falls back to yt-dlp, which TikTok sometimes answers with "HTTP Error 403").
     */
    private suspend fun findTikTokOriginal(videoUrl: String): TikTokOriginal {
        val original = getTikTokSourceUrl(videoUrl)
        val source = if (original.first != null) {
            TikTokSource(original.first, "TikTok: original file from tikwm.com")
        } else {
            val hd = getTikTokHdUrl(videoUrl)
                ?: return TikTokOriginal(TikTokSource(null, "TikTok: tikwm.com failed (${original.second}), downloading with yt-dlp"))
            TikTokSource(hd, "TikTok: original not available (${original.second}), tikwm.com HD file instead")
        }
        // older posts: TikTok no longer keeps their upload, and tikwm gets a 576p file with 32 kbps
        // audio while TikTok itself still plays them in 720p / 1080p; then TikTok's best format instead
        val video = probeVideo(source.url!!)
        if (video != null && minOf(video.width, video.height) in 1 until 720) {
            return TikTokOriginal(TikTokSource(null, "TikTok: tikwm.com file is only ${video.width}x${video.height}, TikTok's own best format instead"))
                .apply { usesOwnBest = true }
        }
        return TikTokOriginal(source, video?.width ?: 0, video?.height ?: 0, remoteSize(source.url), video?.kbps ?: 0)
    }

    /** The "Original" of a format list with the quality and size [found] for it; the list as it is when nothing is known. */
    fun withTikTokOriginal(formats: List<Format>, found: TikTokOriginal): List<Format> {
        val best = if (!found.usesOwnBest) null else formats
            .filter { !isTikTokOriginal(it.format_id) && !it.format_id.startsWith("download") && it.vcodec.isNotBlank() && it.vcodec != "none" }
            .maxWithOrNull(compareBy<Format> { minOf(it.width ?: 0, it.height ?: 0) }.thenBy { it.filesize })
        return formats.map { f ->
            when {
                !isTikTokOriginal(f.format_id) -> f
                best != null -> f.copy(filesize = best.filesize, isFilesizeApprox = best.isFilesizeApprox, tbr = best.tbr,
                    _width = best.width?.toString(), _height = best.height?.toString())
                else -> f.copy(filesize = found.bytes, isFilesizeApprox = false, tbr = if (found.kbps > 0) "${found.kbps}k" else f.tbr,
                    _width = found.width.takeIf { it > 0 }?.toString(), _height = found.height.takeIf { it > 0 }?.toString())
            }
        }
    }

    /** A file's size, from the server's answer to a request for its first byte. */
    private fun remoteSize(url: String): Long = runCatching {
        val request = Request.Builder().url(url).header("User-Agent", BROWSER).header("Range", "bytes=0-0").build()
        client.newCall(request).execute().use { r ->
            when (r.code) {
                206 -> r.header("Content-Range")?.substringAfterLast('/')?.toLongOrNull()
                200 -> r.header("Content-Length")?.toLongOrNull()
                else -> null
            }
        }
    }.getOrNull() ?: 0L

    private class VideoInfo(val width: Int, val height: Int, val kbps: Int)

    /** Width, height (as it plays) and bitrate of a remote video, read from its header only; null when it can't be read in time. */
    private fun probeVideo(url: String): VideoInfo? {
        val executor = java.util.concurrent.Executors.newSingleThreadExecutor()
        return try {
            executor.submit<VideoInfo?> {
                val retriever = android.media.MediaMetadataRetriever()
                try {
                    retriever.setDataSource(url, mapOf("User-Agent" to BROWSER))
                    fun read(key: Int) = retriever.extractMetadata(key)?.toIntOrNull()
                    val w = read(android.media.MediaMetadataRetriever.METADATA_KEY_VIDEO_WIDTH)
                    val h = read(android.media.MediaMetadataRetriever.METADATA_KEY_VIDEO_HEIGHT)
                    val turned = read(android.media.MediaMetadataRetriever.METADATA_KEY_VIDEO_ROTATION) in listOf(90, 270)
                    val kbps = (read(android.media.MediaMetadataRetriever.METADATA_KEY_BITRATE) ?: 0) / 1000
                    if (w == null || h == null) null else if (turned) VideoInfo(h, w, kbps) else VideoInfo(w, h, kbps)
                } finally {
                    runCatching { retriever.release() }
                }
            }.get(20, TimeUnit.SECONDS)
        } catch (e: Exception) {
            null
        } finally {
            executor.shutdownNow()
        }
    }

    /** What tikwm.com knows about a TikTok post, for when yt-dlp can't read it (TikTok's HTTP 403). */
    class TikTokInfo(
        val id: String,
        val handle: String,
        val nickname: String,
        val caption: String,
        val cover: String,
        val durationSeconds: Int,
        val hdUrl: String?,
    ) {
        /** The same "username_postid" title [fileTitle] gives. */
        val fileTitle: String get() = listOf(handle, id).filter { it.isNotBlank() }.joinToString("_")
    }

    fun getTikTokInfo(videoUrl: String): TikTokInfo? = runCatching {
        val url = "$TIKWM/api/?hd=1&url=" + java.net.URLEncoder.encode(videoUrl, "UTF-8")
        val json = getJson(tikwmRequest(url).get().build()) ?: return null
        if (json.optInt("code", -1) != 0) return null
        val data = json.optJSONObject("data") ?: return null
        val author = data.optJSONObject("author")
        val hd = data.text("hdplay", "play").let {
            when {
                it.isBlank() -> null
                it.startsWith("/") -> "$TIKWM$it"
                else -> it
            }
        }
        val cover = data.text("origin_cover", "cover").let { if (it.startsWith("/")) "$TIKWM$it" else it }
        TikTokInfo(
            id = data.text("id").ifBlank { idFromUrl(Site.TIKTOK, videoUrl) },
            handle = author?.text("unique_id").orEmpty(),
            nickname = author?.text("nickname").orEmpty(),
            caption = data.text("title"),
            cover = cover,
            durationSeconds = data.optInt("duration", 0),
            hdUrl = hd,
        )
    }.getOrNull()

    private fun getTikTokHdUrl(videoUrl: String): String? = getTikTokInfo(videoUrl)?.hdUrl

    // the link, or why there is none
    private suspend fun getTikTokSourceUrl(videoUrl: String): Pair<String?, String> {
        try {
            val submit = tikwmRequest("$TIKWM/api/video/task/submit")
                .post(FormBody.Builder().add("url", videoUrl).add("web", "1").build())
                .build()
            val submitted = getJson(submit) ?: return null to "no answer"
            if (submitted.optInt("code", -1) != 0) return null to "refused: ${submitted.text("msg")}"
            val taskId = submitted.optJSONObject("data")?.text("task_id")
                ?.ifBlank { null } ?: submitted.text("task_id").ifBlank { return null to "no task" }

            // the original is prepared on tikwm's side; a large video can take a minute or more
            repeat(90) {
                delay(2000)
                currentCoroutineContext().ensureActive()
                val result = getJson(tikwmRequest("$TIKWM/api/video/task/result?task_id=$taskId").get().build())
                    ?: return@repeat
                if (result.optInt("code", -1) != 0) return@repeat
                val data = result.optJSONObject("data") ?: return@repeat
                when (data.optInt("status", -1)) {
                    2 -> {
                        val url = (data.optJSONObject("detail") ?: data).playUrl().ifBlank { data.playUrl() }
                        return url.ifBlank { null } to "no link in the answer"
                    }
                    3 -> return null to "tikwm could not prepare it"
                }
            }
            return null to "not ready after 3 minutes"
        } catch (e: Exception) {
            if (e is kotlinx.coroutines.CancellationException) throw e
            Log.e("SocialMediaUtil", "tikwm: ${e.message}")
            return null to (e.message ?: e.javaClass.simpleName)
        }
    }
}
