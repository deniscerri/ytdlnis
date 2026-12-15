package com.deniscerri.ytdl.work.engine

import com.deniscerri.ytdl.core.RuntimeManager
import com.deniscerri.ytdl.core.models.ExecuteResponse
import com.deniscerri.ytdl.core.models.YTDLRequest
import com.deniscerri.ytdl.database.enums.Engine
import com.deniscerri.ytdl.database.models.DownloadItem
import com.deniscerri.ytdl.util.extractors.gallerydl.GalleryDlUtil
import com.deniscerri.ytdl.util.extractors.ytdlp.YTDLPUtil

/** The steps of a download that differ per downloader, so DownloadWorker stays engine-agnostic. */
interface DownloadEngine {
    /** Whether the user's "write directly to the folder" settings apply, or files always go through the cache folder. */
    val canWriteDirectly: Boolean

    /** Downloaded images are leftover thumbnails for yt-dlp, but they are the download itself for gallery-dl. */
    val keepsImageFiles: Boolean

    fun buildRequest(item: DownloadItem): YTDLRequest

    /** The command as shown in logs and stored in history. */
    fun describe(request: YTDLRequest): String

    /** Runs the download, reporting (percent, line) for each output line. */
    fun execute(item: DownloadItem, request: YTDLRequest, onProgress: (Int, String) -> Unit): ExecuteResponse

    companion object {
        fun of(item: DownloadItem, ytdlpUtil: YTDLPUtil, galleryDlUtil: GalleryDlUtil): DownloadEngine = when (item.engine) {
            Engine.ytdlp -> YtdlpEngine(ytdlpUtil)
            Engine.gallerydl -> GalleryDlEngine(galleryDlUtil, ytdlpUtil)
        }
    }
}

class YtdlpEngine(private val ytdlpUtil: YTDLPUtil) : DownloadEngine {
    override val canWriteDirectly = true
    override val keepsImageFiles = false

    override fun buildRequest(item: DownloadItem) = ytdlpUtil.buildYTDLRequest(item)

    override fun describe(request: YTDLRequest) = ytdlpUtil.parseYTDLRequestString(request)

    override fun execute(item: DownloadItem, request: YTDLRequest, onProgress: (Int, String) -> Unit) =
        RuntimeManager.getInstance().execute(request, item.id.toString(), redirectErrorStream = true, usingCacheDir = true) { progress, _, line ->
            onProgress(progress.toInt(), line)
        }
}

class GalleryDlEngine(private val galleryDlUtil: GalleryDlUtil, private val ytdlpUtil: YTDLPUtil) : DownloadEngine {
    override val canWriteDirectly = false
    override val keepsImageFiles = true

    override fun buildRequest(item: DownloadItem) = galleryDlUtil.buildRequest(item)

    // same quoting and shape as yt-dlp commands, so previews, history and logs read alike
    override fun describe(request: YTDLRequest) = ytdlpUtil.parseYTDLRequestString(request)

    override fun execute(item: DownloadItem, request: YTDLRequest, onProgress: (Int, String) -> Unit): ExecuteResponse {
        val counter = FileProgress(item.galleryOptions.expectedFiles)
        return RuntimeManager.getInstance().executeGalleryDl(request, item.id.toString(), redirectErrorStream = true) { _, _, line ->
            counter.onLine(line)?.let { (percent, text) -> onProgress(percent, text) }
        }
    }

    /** gallery-dl prints one path per finished file and no percentage, so progress is files done out of files picked. */
    class FileProgress(private val expected: Int) {
        private var done = 0

        fun onLine(line: String): Pair<Int, String>? {
            if (line.isBlank()) return null
            if (!line.startsWith("[")) done++  // "[site][warning] ..." lines are messages, not files
            val percent = if (expected > 0) (done * 100 / expected).coerceAtMost(100) else 0
            return percent to (if (expected > 0) "$done / $expected · $line" else "$done · $line")
        }
    }
}
