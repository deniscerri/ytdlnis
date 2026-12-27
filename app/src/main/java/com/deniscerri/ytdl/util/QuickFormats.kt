package com.deniscerri.ytdl.util

import com.deniscerri.ytdl.R
import com.deniscerri.ytdl.database.enums.DownloadType
import com.deniscerri.ytdl.database.models.DownloadItem
import com.deniscerri.ytdl.database.models.Format

/**
 * YTindir: the choices of the quick download card, the card that opens before the formats were read.
 *
 * Videos keep the generic "<height>p_ytdlnisgeneric" ids (the resolution cap the rest of the app
 * already knows); their vcodec field says which codec the download looks for:
 * 360p to 1080p in H.264, which plays everywhere, 1440p (2K) and 2160p (4K) in the better of
 * AV1 and VP9 (YouTube has no H.264 above 1080p). Audio choices extract the stream as Opus, M4A
 * or MP3, and the thumbnail is a download of its own.
 */
/**
 * A choice from the quick list for the card's audio or video tab: the format (a quick placeholder or one
 * of the link's real formats), the audio streams of a video choice and the file type of an audio choice.
 */
data class QuickPick(
    val type: DownloadType,
    val format: Format,
    val audioFormats: List<Format>? = null,
    val audioContainer: String? = null
)

object QuickFormats {
    const val CODEC_H264 = "H.264"
    const val CODEC_AV1_VP9 = "AV1/VP9"

    const val AUDIO_OPUS = "quick_opus"
    const val AUDIO_M4A = "quick_m4a"
    const val AUDIO_MP3 = "quick_mp3"
    const val THUMBNAIL = "quick_thumbnail"

    /** sub folder of the video folder the thumbnails go to */
    const val THUMBNAIL_FOLDER = "Thumbnails"

    private val VIDEO_HEIGHTS = listOf(2160, 1440, 1080, 720, 480, 360)
    private val GENERIC_HEIGHT = Regex("^(\\d+)p_ytdlnisgeneric$")
    private val NOTE_HEIGHT = Regex("(\\d{3,4})p")
    private val QUALITY_LABEL = Regex("^(\\d{3,4})p(\\d+)?\\b", RegexOption.IGNORE_CASE)

    /** [lowest]: the download card's capsules go down to 240p, the quick list to 360p */
    fun videoFormats(container: String, lowest: Int = 360): List<Format> =
        (VIDEO_HEIGHTS + 240).filter { it >= lowest }.map { videoFormat(it, container) }

    /** [codec]: [CODEC_H264] or [CODEC_AV1_VP9], null for the usual one of the height */
    fun videoFormat(height: Int, container: String, codec: String? = null) = Format(
        format_id = "${height}p_ytdlnisgeneric",
        container = container,
        vcodec = codec ?: if (height > 1080) CODEC_AV1_VP9 else CODEC_H264,
        acodec = "",
        format_note = "${height}p"
    )

    fun audioFormats(): List<Format> = listOf(
        Format(format_id = AUDIO_OPUS, container = "opus", acodec = "opus", format_note = "Opus"),
        Format(format_id = AUDIO_M4A, container = "m4a", acodec = "aac", format_note = "M4A"),
        Format(format_id = AUDIO_MP3, container = "mp3", acodec = "mp3", format_note = "MP3")
    )

    private val PLACEHOLDER_IDS = listOf("best", "worst", "ba", "wa", "bv", "")

    /** true while the item's formats were not read (a quick download): only placeholders */
    fun hasNoRealFormats(item: DownloadItem): Boolean = item.allFormats.all {
        it.format_id.contains("ytdlnisgeneric") || it.format_id in PLACEHOLDER_IDS || isQuickAudio(it)
    }

    fun isQuickAudio(format: Format?) = format?.format_id in listOf(AUDIO_OPUS, AUDIO_M4A, AUDIO_MP3)

    fun isQuickVideo(format: Format?): Boolean =
        format != null && GENERIC_HEIGHT.matches(format.format_id) &&
            (format.vcodec == CODEC_H264 || format.vcodec == CODEC_AV1_VP9)

    /** The quick choice for a generic resolution (e.g. the default ~1080p), or null. */
    fun toQuickVideo(format: Format, container: String): Format? {
        if (isQuickVideo(format)) return format
        val height = GENERIC_HEIGHT.find(format.format_id)?.groupValues?.get(1)?.toIntOrNull() ?: return null
        return if (height in VIDEO_HEIGHTS) videoFormat(height, container) else null
    }

    /** yt-dlp's name of the codec a quick video choice looks for, null for other formats */
    fun ytdlpVideoCodec(format: Format): String? {
        if (!isQuickVideo(format)) return null
        return if (format.vcodec == CODEC_H264) "h264" else "av01"
    }

    /** A -f filter that keeps only the quick choice's codec */
    fun videoCodecFilter(format: Format): String? {
        if (!isQuickVideo(format)) return null
        return if (format.vcodec == CODEC_H264) "[vcodec~='^(avc|h264)']" else "[vcodec~='^(av01|vp0?9)']"
    }

    /** yt-dlp's name of the audio codec a quick audio choice looks for ("" keeps the setting) */
    fun ytdlpAudioCodec(format: Format): String = when (format.format_id) {
        AUDIO_OPUS -> "opus"
        AUDIO_M4A -> "aac"
        else -> ""
    }

    fun heightOf(format: Format): Int? {
        GENERIC_HEIGHT.find(format.format_id)?.groupValues?.get(1)?.toIntOrNull()?.let { return it }
        if (format.vcodec.isBlank() || format.vcodec == "none") return null
        // the quality as the site labels it ("2160p60" for a 3840x1920 video on YouTube), as the
        // YouTube app's quick download menu reads it; the picture's size only without a label
        QUALITY_LABEL.find(format.format_note.trim())?.groupValues?.get(1)?.toIntOrNull()?.let { return it }
        val height = format.height
        val width = format.width
        if (height != null && height > 0) {
            // the quality of a 16:9 frame of the same size, as YouTube names it: the short side, or for a
            // wider frame its long side's (3840x1920 is 2160p, not 1920p; portrait 1080x1920 is 1080p)
            if (width == null || width <= 0) return height
            val short = minOf(width, height)
            val long = maxOf(width, height)
            return maxOf(short, Math.round(long * 9 / 16f))
        }
        return NOTE_HEIGHT.find(format.format_note)?.groupValues?.get(1)?.toIntOrNull()
    }

    /** "4K", "2K", "FHD", "HD"... for a video height, null below 720p */
    fun badge(height: Int?): String? = when {
        height == null -> null
        height >= 4320 -> "8K"
        height >= 2160 -> "4K"
        height >= 1440 -> "2K"
        height >= 1080 -> "FHD"
        height >= 720 -> "HD"
        else -> null
    }

    /**
     * A thumbnail-only download of [item]'s link: a command download (yt-dlp options in the format note),
     * saved to [THUMBNAIL_FOLDER] in [videoPath].
     */
    fun thumbnailItem(item: DownloadItem, videoPath: String, thumbnailFormat: String): DownloadItem =
        com.google.gson.Gson().let { gson -> gson.fromJson(gson.toJson(item), DownloadItem::class.java) }.apply {
            id = 0
            type = DownloadType.command
            format = Format(format_id = THUMBNAIL, format_note = thumbnailCommand(thumbnailFormat))
            container = ""
            downloadSections = ""
            extraCommands = ""
            customFileNameTemplate = ""
            SaveThumb = false
            allFormats = mutableListOf()
            downloadPath = videoPath
            status = com.deniscerri.ytdl.database.repository.DownloadRepository.Status.Queued.toString()
            downloadStartTime = 0
            logID = null
        }

    /** The yt-dlp options of a thumbnail-only download, saved to [THUMBNAIL_FOLDER] in the video folder */
    fun thumbnailCommand(thumbnailFormat: String): String {
        val convert = thumbnailFormat.ifBlank { "jpg" }
        return "--skip-download --ignore-no-formats-error --write-thumbnail --convert-thumbnails $convert " +
            "-o \"thumbnail:$THUMBNAIL_FOLDER/%(title).150B [%(id)s].%(ext)s\""
    }

    // ---- the link's real formats, once they are read ----

    private val REAL_HEIGHTS = listOf(4320, 2160, 1440, 1080, 720, 480, 360, 240, 144)

    /** the quality a real height belongs to: 1080 for 1072 or 1200, 144 for anything smaller */
    private fun qualityOf(height: Int): Int? =
        REAL_HEIGHTS.firstOrNull { height >= it * 0.9 } ?: REAL_HEIGHTS.last().takeIf { height > 0 }

    private fun Format.isVideo() = vcodec.isNotBlank() && vcodec != "none"
    private fun Format.isAudio() = !isVideo() && acodec.isNotBlank() && acodec != "none"
    private fun Format.fpsValue() = fps?.toFloatOrNull() ?: 0f
    // yt-dlp and NewPipe keep the bitrate as "129k"
    private fun Format.tbrValue() = tbr?.lowercase()?.removeSuffix("k")?.trim()?.toFloatOrNull() ?: 0f
    private fun Format.isH264() = vcodec.startsWith("avc") || vcodec.startsWith("h264")
    private fun Format.isAv1() = vcodec.startsWith("av01")
    private fun Format.isVp9() = vcodec.startsWith("vp9") || vcodec.startsWith("vp09")
    // HDR / 10 bit streams look washed out on most screens: VP9 profile 2, 10 bit AV1
    private fun Format.isHdr() = vcodec.startsWith("vp09.02") || (isAv1() && vcodec.split(".").getOrNull(3) == "10")

    /**
     * One real format per quality, like the quick list: 1080p and below in H.264 (another codec only
     * when the link has no H.264 there), 2K and above in AV1, else VP9; SDR, highest frame rate first.
     */
    fun realVideoChoices(formats: List<Format>, lowest: Int = 360): List<Format> {
        // (TikTok's original has a capsule and a row of its own)
        val videos = formats.filter { it.isVideo() && !it.format_id.contains("ytdlnisgeneric") && !SocialMediaUtil.isTikTokOriginal(it.format_id) }
        val byQuality = videos.groupBy { f -> heightOf(f)?.let { qualityOf(it) } }
        // down to [lowest] (360p in the quick list, 240p on the download card); the qualities below it only for
        // links without one that high (as in the "All formats" list), so a low quality video still gets its choices
        val heights = when {
            byQuality.keys.any { it != null && it >= lowest } -> REAL_HEIGHTS.filter { it >= lowest }
            else -> REAL_HEIGHTS
        }
        return heights.mapNotNull { height -> bestOfQuality(height, byQuality[height].orEmpty()) }
    }

    /** of [realVideoChoices] (highest first): the highest at or under [height], else the closest one above it */
    fun choiceUnder(height: Int, choices: List<Format>): Format? =
        choices.firstOrNull { (qualityHeight(it) ?: 0) <= height } ?: choices.lastOrNull()

    /** the stream a quality stands for: H.264 up to 1080p, AV1 then VP9 above; SDR, highest frame rate */
    private fun bestOfQuality(height: Int, candidates: List<Format>): Format? {
        if (candidates.isEmpty()) return null
        val codecRank: (Format) -> Int = if (height <= 1080) {
            { f -> if (f.isH264()) 0 else if (f.isAv1()) 1 else if (f.isVp9()) 2 else 3 }
        } else {
            { f -> if (f.isAv1()) 0 else if (f.isVp9()) 1 else if (f.isH264()) 2 else 3 }
        }
        return candidates.sortedWith(
            compareBy<Format> { codecRank(it) }
                .thenBy { if (it.isHdr()) 1 else 0 }
                // a plain stream before HLS (its size is only a guess from the bitrate, sound included:
                // a 4 hour 720p showed bigger than the 1080p) and before one with sound in it
                .thenBy { if (isHls(it)) 1 else 0 }
                .thenBy { if (it.acodec.isBlank() || it.acodec == "none") 0 else 1 }
                .thenByDescending { it.fpsValue() }
                .thenBy { if (it.filesize > 0) 0 else 1 }
                .thenByDescending { it.tbrValue() }
        ).first()
    }

    /**
     * YouTube's "All formats" list with one video per quality, the same stream as the quick list
     * (H.264 up to 1080p, AV1 or VP9 above), instead of every codec of every quality. Videos with the
     * audio in them are left out when the quality has a video-only stream. Audio formats and the
     * dubbed videos (their own group) stay as they are.
     * [preferSilent] false (other sites): exactly the stream the card's capsule stands for, also when its sound
     * is in it (Facebook's 720p H.264 file).
     */
    fun oneVideoPerQuality(formats: List<Format>, preferSilent: Boolean = true): List<Format> {
        val originals = originalLanguages(formats)
        val videos = formats.filter { it.isVideo() && !it.format_id.contains("ytdlnisgeneric") &&
            (originals == null || !isDubbed(it, originals)) }
        if (videos.isEmpty()) return formats
        val keep = videos.groupBy { f -> heightOf(f)?.let { qualityOf(it) } }.mapNotNull { (height, group) ->
            val videoOnly = if (preferSilent) group.filter { it.acodec.isBlank() || it.acodec == "none" } else listOf()
            bestOfQuality(height ?: 0, videoOnly.ifEmpty { group })
        }.toSet()
        return formats.filter { it !in videos || it in keep }
    }

    /**
     * The same file listed more than once (TikTok names it once for every server that has it) kept once: the
     * same codecs, picture, frame rate, bitrate, size, language and note. The first one stays, or the one with
     * sound when a copy has none. Formats with no size and no bitrate are never taken for copies.
     */
    fun withoutCopies(formats: List<Format>): List<Format> {
        val silent: (Format) -> Boolean = { it.acodec.isBlank() || it.acodec == "none" }
        val sameFile: (Format) -> Any = { f -> listOf(f.container, f.vcodec, f.width, f.height, f.fps, f.tbr, f.filesize, f.lang, f.format_note) }
        val keep = formats.groupBy(sameFile).values.flatMap { group ->
            val first = group.first()
            if (first.filesize <= 0L && first.tbrValue() <= 0f) group
            else (group.filterNot(silent).ifEmpty { group }).distinctBy { it.acodec }
        }
        return formats.filter { f -> keep.any { it === f } }
    }

    /** a video with its sound in the same file: it needs no audio stream beside it */
    fun hasOwnSound(format: Format): Boolean =
        format.isVideo() && format.acodec.isNotBlank() && format.acodec != "none" && format.acodec != "unknown"

    /**
     * The videos the "All formats" list can't say anything about (no codec, size or bitrate, like
     * Instagram's "1", "2", "3") left out when the link has videos it knows.
     */
    fun withoutUnknownVideos(formats: List<Format>): List<Format> {
        val unknown: (Format) -> Boolean = { f -> !f.isAudio() && heightOf(f) == null && f.tbrValue() <= 0f && f.filesize <= 0L }
        if (formats.none { !it.isAudio() && !unknown(it) }) return formats
        return formats.filterNot(unknown)
    }

    /** an AAC (M4A) audio stream */
    fun isAacAudio(format: Format) = format.isAudio() && (format.acodec.startsWith("mp4a") || format.acodec.startsWith("aac"))

    /** the link's best Opus and AAC (M4A) audio streams, in that order where they exist */
    fun realAudioChoices(formats: List<Format>, sort: (List<Format>) -> List<Format>): List<Pair<String, Format>> {
        val audio = formats.filter { it.isAudio() && !it.format_id.endsWith("-drc") }
        val opus = sort(audio.filter { it.acodec.startsWith("opus") }).firstOrNull()
        val aac = sort(audio.filter { it.acodec.startsWith("mp4a") || it.acodec.startsWith("aac") }).firstOrNull()
        return listOfNotNull(opus?.let { "opus" to it }, aac?.let { "m4a" to it })
    }

    /**
     * A video choice made before the link's formats were read, on its real formats now: the real stream of
     * the same quality with the preferred audio, the choice as it was when the link has none there.
     */
    fun resolveVideoPick(picked: QuickPick, formats: List<Format>, preferredAudioIDs: (List<Format>) -> List<String>): QuickPick {
        if (formats.isEmpty()) return picked
        val height = if (isQuickVideo(picked.format)) heightOf(picked.format) else null
        val real = when {
            height != null -> realVideoChoices(formats).firstOrNull { qualityHeight(it) == height }
            else -> formats.firstOrNull { it.format_id == picked.format.format_id }
        } ?: return picked
        val audioIDs = preferredAudioIDs(formats)
        return picked.copy(format = real, audioFormats = formats.filter { audioIDs.contains(it.format_id) })
    }

    /** An audio choice made before the link's formats were read: M4A becomes the link's real AAC stream */
    fun resolveAudioPick(picked: QuickPick, formats: List<Format>, sort: (List<Format>) -> List<Format>): QuickPick {
        if (picked.format.format_id != AUDIO_M4A) return picked
        val aac = realAudioChoices(formats, sort).firstOrNull { it.first == "m4a" }?.second ?: return picked
        return picked.copy(format = aac)
    }

    /** the quality a real video choice stands for (1080 for a 1920x1072 stream) */
    fun qualityHeight(format: Format): Int? = heightOf(format)?.let { qualityOf(it) ?: it }

    private val LOW_AUDIO_NOTE = Regex("\\b(ultra)?low\\b", RegexOption.IGNORE_CASE)
    private val MEDIUM_NOTE = Regex("[,\\s]*\\bmedium\\b", RegexOption.IGNORE_CASE)

    /**
     * The "All formats" list without the poor ones: low quality audio, videos below 240p, and the sound
     * streams that only YouTube's HLS has (MP4 with no codec or size known, one for every language), as
     * long as the link has better ones (a link with nothing else keeps them).
     */
    fun withoutLowQualities(formats: List<Format>): List<Format> {
        // low quality, and YouTube's DRC copies (the same audio with its loudness evened out)
        val lowAudio: (Format) -> Boolean = { it.isAudio() && (LOW_AUDIO_NOTE.containsMatchIn(it.format_note) || isDrc(it)) }
        val lowVideo: (Format) -> Boolean = { f -> f.isVideo() && (heightOf(f)?.let { it < 240 } ?: false) }
        val keepLowAudio = formats.none { it.isAudio() && !lowAudio(it) }
        val keepLowVideo = formats.none { it.isVideo() && (heightOf(it)?.let { h -> h >= 240 } ?: false) }
        val realAudio = formats.any { (it.acodec.startsWith("opus") || it.acodec.startsWith("mp4a")) && !it.isVideo() }
        return formats.filter { f ->
            !(lowAudio(f) && !keepLowAudio) && !(lowVideo(f) && !keepLowVideo) && !(realAudio && isHlsAudio(f))
        }
    }

    /** a stream read from an HLS playlist (m3u8) */
    fun isHls(format: Format): Boolean = format.url?.contains("m3u8", ignoreCase = true) == true ||
        format.url?.contains("/manifest/hls", ignoreCase = true) == true || format.format_id.startsWith("hls", true)

    /** YouTube's HLS sound streams (233, 234-12...): no codec and no size known, an MP4 for every language */
    fun isHlsAudio(format: Format): Boolean {
        if (format.isVideo()) return false
        val unknownCodec = format.acodec.isBlank() || format.acodec == "none" || format.acodec == "unknown"
        return format.format_id.substringBefore("-") in setOf("233", "234") ||
            (unknownCodec && format.container.equals("mp4", true) && format.filesize <= 0L)
    }

    private val DRC_NOTE = Regex("\\bDRC\\b", RegexOption.IGNORE_CASE)
    private fun isDrc(format: Format) = format.format_id.endsWith("-drc", ignoreCase = true) || DRC_NOTE.containsMatchIn(format.format_note)

    /** An audio format's note without "medium", the usual quality: only "high" stays as a label */
    fun audioNoteLabel(note: String): String =
        note.replace(MEDIUM_NOTE, "").trim().trimStart(',', ' ').trim().ifBlank { note }

    /**
     * The languages of the link's original audio ("original" in its audio notes, as YouTube marks it),
     * null when the link has no dubbed audio tracks to tell apart.
     */
    fun originalLanguages(formats: List<Format>): Set<String>? {
        val originals = formats.filter { it.isAudio() && it.format_note.contains("original", ignoreCase = true) }
            .mapNotNull { it.lang?.lowercase()?.takeIf { l -> l.isNotBlank() } }.toSet()
        if (originals.isEmpty()) return null
        val dubbed = formats.any { isDubbed(it, originals) }
        return originals.takeIf { dubbed }
    }

    /** an audio stream, or a video with audio in it, in another language than the original */
    fun isDubbed(format: Format, originals: Set<String>): Boolean {
        val hasAudio = format.isAudio() || (format.isVideo() && format.acodec.isNotBlank() && format.acodec != "none")
        val lang = format.lang?.lowercase()?.takeIf { it.isNotBlank() } ?: return false
        return hasAudio && lang !in originals
    }

    fun codecLabel(format: Format): String = when {
        format.vcodec == CODEC_H264 || format.isH264() -> "H.264"
        format.vcodec == CODEC_AV1_VP9 -> "AV1 / VP9"
        format.isAv1() -> "AV1"
        format.isVp9() -> "VP9"
        format.vcodec.startsWith("hev") || format.vcodec.startsWith("hvc") -> "HEVC"
        format.vcodec.startsWith("h265") -> "H.265"
        // TikTok's original upload: its codec isn't known before it downloads
        format.vcodec == "source" -> ""
        else -> format.vcodec.substringBefore(".").uppercase()
    }

    fun fpsLabel(format: Format): String? = format.fpsValue().takeIf { it > 31 }?.let { "${it.toInt()} fps" }

    fun kbpsLabel(format: Format): String? = format.tbrValue().takeIf { it > 0 }?.let { "${it.toInt()} kbps" }

    /** What a quality is good for, next to FHD, the recommended one */
    fun hint(height: Int): Int = when {
        height >= 2160 -> R.string.quick_hint_best_quality
        height >= 1440 -> R.string.quick_hint_better_quality
        height >= 1080 -> R.string.quick_hint_recommended
        height >= 480 -> R.string.quick_hint_smaller_file
        else -> R.string.quick_hint_data_saver
    }

    fun fps(format: Format): Int? = format.fpsValue().toInt().takeIf { it > 0 }

    fun kbps(format: Format): Int? = format.tbrValue().takeIf { it > 0 }?.let { Math.round(it) }

    /** YouTube's AAC audio (itag 140) */
    const val USUAL_AAC_KBPS = 128
    const val MP3_KBPS = 192
    // YTindir: what the quick MP3 is made from, shown in its row and on the download card
    const val MP3_SOURCE_LABEL = "Opus → MP3"

    /**
     * The size of a [kbps] (by default [MP3_KBPS]) MP3 or AAC of the link: its length from the AAC stream (size and bitrate),
     * else from the card's duration ("1:02:03"), null if neither is known.
     */
    fun mp3SizeEstimate(aac: Format?, duration: String, kbps: Int = MP3_KBPS): Long? {
        val seconds = aac?.let { f ->
            val kbps = f.tbrValue()
            if (f.filesize > 0 && kbps > 0) f.filesize * 8 / (kbps * 1000) else null
        }?.toDouble() ?: duration.split(":").mapNotNull { it.trim().toIntOrNull() }
            .takeIf { it.isNotEmpty() && duration.isNotBlank() }
            ?.fold(0) { total, part -> total * 60 + part }?.toDouble()
        return seconds?.takeIf { it > 0 }?.let { (it * kbps * 1000 / 8).toLong() }
    }
}
