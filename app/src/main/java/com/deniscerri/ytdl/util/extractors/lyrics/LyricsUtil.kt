package com.deniscerri.ytdl.util.extractors.lyrics

import android.content.Context
import androidx.preference.PreferenceManager
import com.deniscerri.ytdl.core.RuntimeManager
import com.deniscerri.ytdl.database.enums.LyricsLevel
import com.deniscerri.ytdl.database.enums.LyricsProvider
import com.deniscerri.ytdl.database.models.DownloadItem
import com.deniscerri.ytdl.database.models.Lyrics
import com.deniscerri.ytdl.util.Extensions.convertToTimestamp
import com.deniscerri.ytdl.util.Extensions.getIDFromYoutubeURL
import com.deniscerri.ytdl.util.Extensions.isYoutubeURL
import com.deniscerri.ytdl.util.FileUtil
import org.json.JSONObject
import java.io.File
import java.io.IOException

/**
 * Runs the Lyrics plugin's lyrics_core.py, so the sheet searches with the same code the download uses.
 * Every call starts a python process, run them on IO.
 */
class LyricsUtil(private val context: Context) {
    private val prefs = PreferenceManager.getDefaultSharedPreferences(context)

    /** Every provider in the user's order, with whether it is switched on. */
    val orderEntries get() = LyricsProvider.parseOrder(prefs.getString(ORDER_KEY, null))
    /** Switched on providers in the order automatic matching tries them. */
    val order get() = orderEntries.filter { it.enabled }.map { it.provider }
    val wantedLevel get() = LyricsLevel.of(prefs.getString("lyrics_level", null)) ?: LyricsLevel.LINE

    /** Search tabs in the user's order. YouTube Music only has lyrics for youtube videos. */
    fun providers(url: String) = order.filter { it != LyricsProvider.YOUTUBE_MUSIC || videoId(url) != null }

    private fun run(vararg args: String): JSONObject {
        RuntimeManager.assertInit()
        val script = File(FileUtil.getBundledYTDLPPluginsPath(context), "lyrics/yt_dlp_plugins/postprocessor/lyrics_core.py")
        val res = RuntimeManager.executeImpl(
            listOf(RuntimeManager.pythonLocation.executable.absolutePath, script.absolutePath) + args
        )
        val json = JSONObject(res.out.trim().lines().lastOrNull() ?: throw IOException(res.err))
        if (json.has("error")) throw IOException(json.getString("error"))
        return json
    }

    private fun lyricsOf(json: JSONObject) = json.optJSONObject("result")?.let { Lyrics.from(it) }

    private fun one(vararg args: String) = lyricsOf(run(*args))

    fun search(provider: LyricsProvider, query: String, url: String): List<Lyrics> {
        val args = mutableListOf("search", provider.key, query)
        videoId(url)?.let { args += listOf("--video", it) }
        val arr = run(*args.toTypedArray()).optJSONArray("result") ?: return emptyList()
        return (0 until arr.length()).map { Lyrics.from(arr.getJSONObject(it)) }
    }

    fun load(result: Lyrics) = if (result.loaded) result else one("load", result.raw)

    /** Lyrics for the sheet and the "artist track" query they came from, to start a manual search with. */
    data class Match(val lyrics: Lyrics?, val query: String)

    /** The lyrics picked in the sheet, or the automatic match the download would make. [durationMs] is without skipped segments. */
    fun forItem(item: DownloadItem, durationMs: Long): Match {
        val picked = item.audioPreferences.lyricsId.takeIf { it.isNotBlank() && it != "0" }
        if (picked != null) one("get", item.audioPreferences.lyricsProvider, picked)?.let {
            return Match(it, "${it.artistName} ${it.trackName}".trim())
        }
        //the item has the video title, the script works out artist and track from it with the author as uploader
        val args = mutableListOf("find", "--title", item.title, "--artist", item.author,
            "--duration", (durationMs / 1000).toString(),
            "--order", order.joinToString(",") { it.key }, "--level", wantedLevel.key)
        videoId(item.url)?.let { args += listOf("--video", it) }
        val json = run(*args.toTypedArray())
        return Match(lyricsOf(json), json.optString("query"))
    }

    companion object {
        const val ORDER_KEY = "lyrics_providers"

        fun videoId(url: String) = url.takeIf { it.isYoutubeURL() }?.getIDFromYoutubeURL()
    }
}
