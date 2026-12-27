package com.deniscerri.ytdl.util.extractors

import android.content.Context
import androidx.preference.PreferenceManager
import com.deniscerri.ytdl.R
import com.deniscerri.ytdl.database.enums.DownloadType
import com.deniscerri.ytdl.database.models.DownloadItem
import com.deniscerri.ytdl.util.Extensions.convertToTimestamp
import com.deniscerri.ytdl.util.Extensions.getIDFromYoutubeURL
import com.deniscerri.ytdl.util.Extensions.isYoutubeURL
import org.json.JSONArray
import java.net.URLEncoder
import java.security.MessageDigest
import java.util.concurrent.ConcurrentHashMap
import kotlin.math.abs
import kotlin.math.min

/**
 * The parts of a video SponsorBlock removes, in ms. "Cut" positions are those in the file that is left,
 * which is what lyrics are timed to.
 */
class SkipSegments(
    segments: List<Segment> = emptyList(),
    /** The same parts with their category, not merged */
    val byCategory: List<SponsorBlockUtil.CategorySegment> = emptyList()
) {
    data class Segment(val start: Long, val end: Long)

    /** Sorted, with overlapping ones merged */
    val segments: List<Segment> = segments.sortedBy { it.start }.fold(mutableListOf()) { merged, s ->
        val last = merged.lastOrNull()
        if (last != null && s.start <= last.end) merged[merged.size - 1] = Segment(last.start, maxOf(last.end, s.end))
        else merged.add(s)
        merged
    }

    fun toCut(position: Long) = position - segments.sumOf { (min(position, it.end) - it.start).coerceAtLeast(0) }

    fun toVideo(cut: Long) = segments.fold(cut) { pos, s -> if (s.start <= pos) pos + s.end - s.start else pos }

    /** Where to continue from when [position] is in a removed part, null if it isn't */
    fun skipTo(position: Long) = segments.firstOrNull { position >= it.start && position < it.end }?.end

    /** [position] moved out of a removed part, to what comes after it */
    fun snapStart(position: Long) = skipTo(position) ?: position

    /** [position] moved out of a removed part, to what comes before it */
    fun snapEnd(position: Long) = segments.firstOrNull { position > it.start && position <= it.end }?.start ?: position
}

/** Looks up segments the way yt-dlp's SponsorBlock postprocessor does, so previews match what the download removes. */
object SponsorBlockUtil {
    private const val API_URL = "https://sponsor.ajay.app"

    data class CategorySegment(val category: String, val segment: SkipSegments.Segment)

    //responses with the segments of every category, so the sheets of an item and changes to its filters don't ask again
    private val cache = ConcurrentHashMap<String, JSONArray>()

    fun filters(item: DownloadItem) =
        (if (item.type == DownloadType.audio) item.audioPreferences.sponsorBlockFilters else item.videoPreferences.sponsorBlockFilters)
            .filter { it.isNotBlank() }

    /** What the download will remove from the item with its SponsorBlock filters. See [allForItem]. */
    fun forItem(context: Context, item: DownloadItem): SkipSegments {
        val categories = filters(item)
        val enabled = PreferenceManager.getDefaultSharedPreferences(context).getBoolean("use_sponsorblock", false)
        if (categories.isEmpty() || !enabled) return SkipSegments()
        val removed = allForItem(context, item).filter { it.category in categories }
        return SkipSegments(removed.map { it.segment }, removed)
    }

    /**
     * The item's segments of every category.
     * Network call, run it off the main thread. Empty when there are none or the request failed.
     */
    fun allForItem(context: Context, item: DownloadItem): List<CategorySegment> {
        val id = item.url.takeIf { it.isYoutubeURL() }?.getIDFromYoutubeURL() ?: return emptyList()
        val api = PreferenceManager.getDefaultSharedPreferences(context).getString("sponsorblock_url", "")
        val categories = context.resources.getStringArray(R.array.sponsorblock_settings_values).toList()
        val duration = item.duration.convertToTimestamp() / 1000.0
        return runCatching {
            val found = getSegments(id, categories, api)
            (0 until found.length()).mapNotNull {
                val s = found.getJSONObject(it)
                val range = s.getJSONArray("segment")
                usable(range.getDouble(0), range.getDouble(1), s.optDouble("videoDuration", 0.0), duration)
                    ?.let { segment -> CategorySegment(s.getString("category"), segment) }
            }.sortedBy { it.segment.start }
        }.getOrDefault(emptyList())
    }

    private fun getSegments(videoId: String, categories: List<String>, apiUrl: String?): JSONArray {
        val api = (apiUrl?.ifBlank { null } ?: API_URL).let { if (Regex("^https?://").containsMatchIn(it)) it else "https://$it" }
        cache["$api $videoId"]?.let { return it }
        val hash = MessageDigest.getInstance("SHA-256").digest(videoId.toByteArray()).joinToString("") { "%02x".format(it) }
        fun json(values: List<String>) = URLEncoder.encode(JSONArray(values).toString(), "UTF-8")
        val url = "$api/api/skipSegments/${hash.take(4)}?service=YouTube&categories=${json(categories)}&actionTypes=${json(listOf("skip"))}"
        //only the start of the hash is sent, so the response has other videos too
        val videos = NetworkUtil.genericArrayRequest(url)
        val found = (0 until videos.length()).map { videos.getJSONObject(it) }
            .firstOrNull { it.optString("videoID") == videoId }?.optJSONArray("segments") ?: JSONArray()
        //an empty response can be a failed request too
        if (videos.length() > 0) cache["$api $videoId"] = found
        return found
    }

    /** yt-dlp's duration_filter: snaps to the video's ends and drops segments made for another version of it. Seconds. */
    fun usable(start: Double, end: Double, segmentVideoDuration: Double, duration: Double): SkipSegments.Segment? {
        val from = if (start <= 1) 0.0 else start
        val to = if (duration > 0 && duration - end <= 1) duration else end
        if (to <= from) return null
        val diff = if (duration > 0 && segmentVideoDuration > 0) abs(duration - segmentVideoDuration) else 0.0
        if (diff >= 1 && !(diff < 5 && diff / (to - from) < 0.05)) return null
        return SkipSegments.Segment((from * 1000).toLong(), (to * 1000).toLong())
    }
}
