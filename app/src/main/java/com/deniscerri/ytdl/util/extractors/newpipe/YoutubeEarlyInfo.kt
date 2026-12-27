package com.deniscerri.ytdl.util.extractors.newpipe

import com.deniscerri.ytdl.database.models.Format

/**
 * YTindir: a YouTube video's title, length, qualities and sizes from YouTube's own player answer: one small
 * request (about a tenth of a second) that fills the download card while yt-dlp still reads the link. The
 * download itself is yt-dlp's as always; the format ids and sizes here are the same ones yt-dlp gives.
 */
data class YoutubeEarlyInfo(
    val title: String,
    val author: String,
    val seconds: Int,
    val formats: List<Format>
) {
    companion object {
        /**
         * [response]: the player answer. Null when YouTube doesn't give this video without more checks (a
         * login, an age limit, a region): the card then waits for yt-dlp as before. A live stream has no
         * sizes: only its title.
         */
        fun parse(response: Map<String, Any?>): YoutubeEarlyInfo? {
            if (response.obj("playabilityStatus")?.text("status") != "OK") return null
            val details = response.obj("videoDetails") ?: return null
            val title = details.text("title")?.takeIf { it.isNotBlank() } ?: return null
            val live = details["isLive"] == true || details["isUpcoming"] == true
            val raw = if (live) listOf() else
                (response.obj("streamingData")?.get("adaptiveFormats") as? List<*>).orEmpty().mapNotNull { asMap(it) }
            return YoutubeEarlyInfo(
                title = title,
                author = details.text("author").orEmpty().removeSuffix(" - Topic"),
                seconds = details.text("lengthSeconds")?.toIntOrNull() ?: 0,
                formats = formats(raw)
            )
        }

        private class Parsed(val format: Format, val isVideo: Boolean, val original: Boolean, val rank: List<Int>)

        private fun formats(raw: List<Map<String, Any?>>): List<Format> {
            // the evened out copies (DRC) and the upscaled ones have names of their own in yt-dlp: it adds them later
            val plain = raw.filter { it["isDrc"] != true && it.text("xtags")?.contains("sr", true) != true &&
                it.text("qualityLabel")?.contains("upscaled", true) != true }
            val dubbedItags = plain.filter { it.obj("audioTrack") != null }
                .groupBy { it.text("itag") }.filterValues { it.size > 1 }.keys
            val counters = mutableMapOf<String, Int>()
            return plain.mapNotNull { f ->
                val itag = f.text("itag") ?: return@mapNotNull null
                // (no size: not a stream yt-dlp offers as a plain file)
                val size = f.text("contentLength")?.toLongOrNull()?.takeIf { it > 0 } ?: return@mapNotNull null
                val mime = f.text("mimeType").orEmpty()
                val codec = Regex("codecs=\"([^\"]+)\"").find(mime)?.groupValues?.get(1) ?: return@mapNotNull null
                val container = mime.substringBefore(";").substringAfter("/")
                val bitrate = (f.text("averageBitrate") ?: f.text("bitrate"))?.toLongOrNull() ?: 0L
                val tbr = if (bitrate > 0) "${bitrate / 1000}k" else ""
                if (mime.startsWith("video/")) {
                    val width = f.text("width")?.toIntOrNull() ?: 0
                    val height = f.text("height")?.toIntOrNull() ?: 0
                    val fps = f.text("fps")?.toIntOrNull() ?: 0
                    val label = f.text("qualityLabel") ?: "${minOf(width, height)}p"
                    Parsed(Format(
                        format_id = itag,
                        container = container,
                        vcodec = codec,
                        acodec = "none",
                        filesize = size,
                        format_note = "$label (${width}x$height)",
                        fps = if (fps > 0) fps.toString() else "",
                        tbr = tbr,
                        _width = width.toString(),
                        _height = height.toString()
                    ), true, false, listOf(minOf(width, height), fps, if (label.contains("HDR")) 1 else 0, codecRank(codec)))
                } else if (mime.startsWith("audio/")) {
                    val track = f.obj("audioTrack")
                    val name = track?.text("displayName").orEmpty()
                    val language = track?.text("id")?.substringBefore(".").orEmpty()
                    val quality = f.text("audioQuality").orEmpty().substringAfterLast("_").ifBlank { "MEDIUM" }
                    val original = name.contains("original", true) || track?.get("audioIsDefault") == true
                    Parsed(Format(
                        // several languages in one itag: yt-dlp numbers them ("251-3") in an order not known yet;
                        // the download looks such an id up by its itag and language
                        format_id = if (itag in dubbedItags) {
                            val number = counters.getOrDefault(itag, 0)
                            counters[itag] = number + 1
                            "$itag-$number"
                        } else itag,
                        container = if (container == "mp4") "m4a" else container,
                        vcodec = "none",
                        acodec = codec,
                        filesize = size,
                        format_note = listOf(name, quality).filter { it.isNotBlank() }.joinToString(", ").uppercase() + " AUDIO",
                        asr = f.text("audioSampleRate").orEmpty(),
                        lang = language,
                        tbr = tbr
                    ), false, original, listOf(if (original) 1 else 0, qualityRank(quality), codecRank(codec), (bitrate / 1000).toInt()))
                } else null
            }.sortedWith(Comparator { a, b ->
                // yt-dlp's order in the app: the videos, then the audio, the best of each first
                if (a.isVideo != b.isVideo) return@Comparator if (a.isVideo) -1 else 1
                a.rank.zip(b.rank).firstOrNull { it.first != it.second }?.let { it.second.compareTo(it.first) } ?: 0
            }).map { it.format }
        }

        private fun codecRank(codec: String) = when {
            codec.startsWith("av01") || codec.startsWith("opus") -> 3
            codec.startsWith("vp9") || codec.startsWith("vp09") -> 2
            else -> 1
        }

        private fun qualityRank(quality: String) = when {
            quality.equals("HIGH", true) -> 3
            quality.equals("MEDIUM", true) -> 2
            quality.equals("LOW", true) -> 1
            else -> 0
        }

        /**
         * [previous] in a list that was read again: the same id, or the same stream when a video with several
         * audio languages numbers them differently ("251-0" here, "251-5" in yt-dlp's list).
         */
        fun sameStream(previous: Format, previousIsEarly: Boolean, formats: List<Format>): Format? {
            if (previous.format_id.contains("ytdlnisgeneric")) return null
            if (previousIsEarly && previous.format_id.contains("-")) {
                val itag = previous.format_id.substringBefore("-")
                return formats.firstOrNull {
                    it.format_id.substringBefore("-") == itag && !it.format_id.endsWith("-drc") &&
                        it.lang.orEmpty().equals(previous.lang.orEmpty(), true)
                }
            }
            return formats.firstOrNull { it.format_id == previous.format_id }
        }

        @Suppress("UNCHECKED_CAST")
        private fun asMap(value: Any?) = value as? Map<String, Any?>
        private fun Map<String, Any?>.obj(key: String) = asMap(this[key])
        private fun Map<String, Any?>.text(key: String) = this[key]?.toString()
    }
}
