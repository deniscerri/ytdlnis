package com.deniscerri.ytdl.util

import com.deniscerri.ytdl.database.models.Format
import java.net.HttpURLConnection
import java.net.URI
import java.net.URL
import java.net.URLDecoder
import java.util.concurrent.Callable
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import kotlin.io.encoding.Base64
import kotlin.io.encoding.ExperimentalEncodingApi

/**
 * YTindir: what yt-dlp doesn't tell about Instagram's and Facebook's files (they come from the same servers).
 * Their links carry the video's length and, for the files with sound in them ("sd", "hd"), the quality; the
 * server tells a file's size without sending it.
 */
object MetaCdn {
    private val HEIGHT_TAG = Regex("""progressive\..*?\.C\d+\.(\d{3,4})\.""")
    private val TAG = Regex(""""vencode_tag"\s*:\s*"([^"]+)"""")
    private val SECONDS = Regex(""""duration_s"\s*:\s*(\d+)""")

    fun isMetaLink(url: String?): Boolean {
        val host = runCatching { URI(url.orEmpty()).host }.getOrNull()?.lowercase() ?: return false
        return host.endsWith(".fbcdn.net") || host.endsWith(".cdninstagram.com")
    }

    /** the JSON inside a link's "efg" parameter, "" without one */
    @OptIn(ExperimentalEncodingApi::class)
    private fun details(url: String?): String {
        if (!isMetaLink(url)) return ""
        val efg = Regex("""[?&]efg=([^&]+)""").find(url!!)?.groupValues?.get(1) ?: return ""
        return runCatching {
            val text = URLDecoder.decode(efg, "UTF-8").replace('+', '-').replace('/', '_').trimEnd('=')
            Base64.UrlSafe.withPadding(Base64.PaddingOption.ABSENT_OPTIONAL).decode(text).decodeToString()
        }.getOrDefault("").replace("\\/", "/")
    }

    /** 360 for Facebook's "sd" file, 720 for its "hd" (as the link itself says), null when it doesn't say */
    fun heightOf(url: String?): Int? =
        TAG.find(details(url))?.groupValues?.get(1)?.let { HEIGHT_TAG.find(it) }?.groupValues?.get(1)?.toIntOrNull()

    /** the video's length in seconds, null when the links don't say */
    fun secondsOf(formats: List<Format>): Int? =
        formats.firstNotNullOfOrNull { SECONDS.find(details(it.url))?.groupValues?.get(1)?.toIntOrNull()?.takeIf { s -> s > 0 } }

    /**
     * The files with sound in them get the quality their link names ("360p"), in the frame of the link's other
     * videos: always H.264 with AAC. Files whose link says nothing stay as they are.
     */
    fun nameFiles(formats: MutableList<Format>) {
        val known = formats.firstOrNull { (it.width ?: 0) > 0 && (it.height ?: 0) > 0 }
        for (i in formats.indices) {
            val f = formats[i]
            if (f.vcodec == "none" || (f.height ?: 0) > 0) continue
            val short = heightOf(f.url) ?: continue
            val w = known?.width ?: 0
            val h = known?.height ?: 0
            val long = if (w > 0 && h > 0) Math.round(short.toDouble() * maxOf(w, h) / minOf(w, h)).toInt().let { it + it % 2 } else 0
            val size = when {
                long == 0 -> null
                w > h -> long to short
                else -> short to long
            }
            formats[i] = f.copy(vcodec = "h264", acodec = "aac", format_note = "${short}p",
                _width = size?.first?.toString(), _height = size?.second?.toString())
        }
    }

    /** sizes from the bitrate and the length, for the formats without one */
    fun estimateSizes(formats: List<Format>, seconds: Int?) {
        if (seconds == null) return
        formats.filter { it.filesize <= 0L }.forEach { f ->
            val kbps = f.tbr?.lowercase()?.removeSuffix("k")?.trim()?.toFloatOrNull() ?: return@forEach
            f.filesize = (kbps * 1000 / 8 * seconds).toLong()
            f.isFilesizeApprox = true
        }
    }

    /** The files' real sizes, asked all at once (no content is downloaded), for [timeoutMs] at most. */
    fun readSizes(formats: List<Format>, timeoutMs: Long = 2500) {
        val wanted = formats.filter { (it.filesize <= 0L || it.isFilesizeApprox) && isMetaLink(it.url) }.take(24)
        if (wanted.isEmpty()) return
        val pool = Executors.newFixedThreadPool(minOf(8, wanted.size))
        try {
            val answers = pool.invokeAll(wanted.map { Callable { sizeOf(it.url!!, timeoutMs.toInt()) } }, timeoutMs, TimeUnit.MILLISECONDS)
            wanted.zip(answers).forEach { (format, answer) ->
                val bytes = if (answer.isCancelled) 0L else runCatching { answer.get() }.getOrDefault(0L)
                if (bytes > 0L) {
                    format.filesize = bytes
                    format.isFilesizeApprox = false
                }
            }
        } catch (e: InterruptedException) {
            Thread.currentThread().interrupt()
        } finally {
            pool.shutdownNow()
        }
    }

    private fun sizeOf(link: String, timeoutMs: Int): Long {
        var connection: HttpURLConnection? = null
        return try {
            connection = URL(link).openConnection() as HttpURLConnection
            connection.requestMethod = "HEAD"
            connection.connectTimeout = timeoutMs
            connection.readTimeout = timeoutMs
            // the file's own size, not a compressed answer's
            connection.setRequestProperty("Accept-Encoding", "identity")
            if (connection.responseCode == HttpURLConnection.HTTP_OK) connection.contentLengthLong.coerceAtLeast(0L) else 0L
        } catch (e: Exception) {
            0L
        } finally {
            connection?.disconnect()
        }
    }
}
