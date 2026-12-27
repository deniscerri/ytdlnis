package com.deniscerri.ytdl.util.extractors.newpipe

import android.content.Context
import android.content.SharedPreferences
import android.util.Log
import androidx.preference.PreferenceManager
import com.deniscerri.ytdl.database.models.ChapterItem
import com.deniscerri.ytdl.database.models.Format
import com.deniscerri.ytdl.database.models.ResultItem
import com.deniscerri.ytdl.database.viewmodel.ResultViewModel
import com.deniscerri.ytdl.util.LocaleUtil
import com.deniscerri.ytdl.util.Extensions.getIDFromYoutubeURL
import com.deniscerri.ytdl.util.Extensions.toStringDuration
import com.deniscerri.ytdl.util.extractors.newpipe.potoken.NewPipePoTokenGenerator
import com.google.gson.Gson
import okhttp3.OkHttpClient
import org.json.JSONException
import org.schabi.newpipe.extractor.NewPipe
import org.schabi.newpipe.extractor.Page
import org.schabi.newpipe.extractor.ServiceList
import org.schabi.newpipe.extractor.channel.ChannelInfo
import org.schabi.newpipe.extractor.channel.tabs.ChannelTabInfo
import org.schabi.newpipe.extractor.kiosk.KioskInfo
import org.schabi.newpipe.extractor.linkhandler.ListLinkHandler
import org.schabi.newpipe.extractor.localization.ContentCountry
import org.schabi.newpipe.extractor.localization.Localization
import org.schabi.newpipe.extractor.playlist.PlaylistInfo
import org.schabi.newpipe.extractor.search.SearchInfo
import org.schabi.newpipe.extractor.services.youtube.YoutubeParsingHelper
import org.schabi.newpipe.extractor.services.youtube.YoutubeStreamHelper
import org.schabi.newpipe.extractor.services.youtube.extractors.YoutubeStreamExtractor
import org.schabi.newpipe.extractor.services.youtube.linkHandler.YoutubeSearchQueryHandlerFactory
import org.schabi.newpipe.extractor.stream.StreamInfo
import org.schabi.newpipe.extractor.stream.StreamInfoItem
import java.util.Locale
import kotlin.coroutines.cancellation.CancellationException

class NewPipeUtil(context: Context) {
    private var sharedPreferences: SharedPreferences = PreferenceManager.getDefaultSharedPreferences(context)
    // YTindir: with no country set, the phone's own (trending lists are per country)
    private val countryCode = sharedPreferences.getString("locale", "")!!.ifEmpty {
        java.util.Locale.getDefault().country.uppercase().takeIf { it.length == 2 } ?: "US"
    }
    private val language = LocaleUtil.currentLocale().language
    private val useAppLanguageForMetadata = sharedPreferences.getBoolean("use_app_language_for_metadata", false)

    init {
        if (useAppLanguageForMetadata) {
            NewPipe.init(NewPipeDownloaderImpl(OkHttpClient.Builder()),  Localization(language, countryCode))
        } else {
            NewPipe.init(NewPipeDownloaderImpl(OkHttpClient.Builder()))
        }

        YoutubeStreamExtractor.setPoTokenProvider(NewPipePoTokenGenerator())
    }

    fun getVideoData(url : String) : Result<List<ResultItem>> {
        try {
            val streamInfo = StreamInfo.getInfo(url)
            val vid = createVideoFromStream(streamInfo, url) ?: return Result.failure(Throwable())
            return Result.success(listOf(vid))
        }catch (e: Exception) {
            return Result.failure(e)
        }
    }

    /** YTindir: the title, length, qualities and sizes of a video in one request (see [YoutubeEarlyInfo]) */
    fun getEarlyInfo(url: String): YoutubeEarlyInfo? {
        val id = url.getIDFromYoutubeURL()?.takeIf { it.length == 11 } ?: return null
        val response = YoutubeStreamHelper.getVisionOsPlayerResponse(NewPipe.getPreferredContentCountry(),
            NewPipe.getPreferredLocalization(), id, YoutubeParsingHelper.generateContentPlaybackNonce())
        return YoutubeEarlyInfo.parse(response)
    }

    fun getFormats(url: String) : Result<List<Format> > {
        try {
            val streamInfo = StreamInfo.getInfo(url)
            val vid = createVideoFromStream(streamInfo, url, true)
            return Result.success(vid!!.formats)
        }catch(e: Exception) {
            println(e)
            if (e is CancellationException) throw e
            return Result.failure(e)
        }
    }

    fun getFormatsForAll(urls: List<String>, progress: (progress: ResultViewModel.MultipleFormatProgress) -> Unit) : Result<MutableList<MutableList<Format>>> {
        return kotlin.runCatching {
            val formatCollection = mutableListOf<MutableList<Format>>()
            urls.forEach { url ->
                val streamInfo = StreamInfo.getInfo(url)
                createVideoFromStream(streamInfo, url, true).apply {
                    if (this!!.formats.isEmpty()) return Result.failure(Throwable())
                    formatCollection.add(this.formats.toMutableList())
                    progress(ResultViewModel.MultipleFormatProgress(url, this.formats))
                }
            }
            return Result.success(formatCollection)
        }.onFailure {
            return Result.failure(it)
        }
    }

    @Throws(JSONException::class)
    fun search(query: String): Result<ArrayList<ResultItem>> {
        try {
            val items = arrayListOf<ResultItem>()
            val res = SearchInfo.getInfo(NewPipe.getService(ServiceList.YouTube.serviceId),
                NewPipe.getService(ServiceList.YouTube.serviceId)
                    .searchQHFactory
                    .fromQuery(query, listOf(YoutubeSearchQueryHandlerFactory.VIDEOS), ""))

            if (res.relatedItems.isEmpty()) return Result.failure(Throwable())

            for (i in 0 until res.relatedItems.size) {
                val element = res.relatedItems[i]
                if (element is StreamInfoItem) {
                    if (element.duration <= 0) continue
                    val v = createVideoFromStreamInfoItem(element, element.url) ?: continue
                    items.add(v)
                }
            }
            return Result.success(items)

        }catch (e: Exception){
            return Result.failure(e)
        }
    }

    @Throws(JSONException::class)
    fun searchMusic(query: String): Result<ArrayList<ResultItem>> {
        try {
            val items = arrayListOf<ResultItem>()
            val res = SearchInfo.getInfo(NewPipe.getService(ServiceList.YouTube.serviceId),
                NewPipe.getService(ServiceList.YouTube.serviceId)
                    .searchQHFactory
                    .fromQuery(query, listOf(YoutubeSearchQueryHandlerFactory.MUSIC_SONGS), ""))
            if (res.relatedItems.isEmpty()) return Result.failure(Throwable())

            for (i in 0 until res.relatedItems.size) {
                val element = res.relatedItems[i]
                if (element is StreamInfoItem) {
                    if (element.duration <= 0) continue
                    val v = createVideoFromStreamInfoItem(element, element.url) ?: continue
                    items.add(v)
                }
            }
            return Result.success(items)

        }catch (e: Exception){
            return Result.failure(e)
        }
    }

    fun getStreamingUrlAndChapters(url: String) : Result<Pair<List<String>, List<ChapterItem>?>> {
        try {
            val streamInfo = StreamInfo.getInfo(url)
            val item = createVideoFromStream(streamInfo, url, ignoreFormatPreference = true)!!

            val withUrl = item.formats.filter { !it.url.isNullOrBlank() }
            val videos = withUrl.filter { it.vcodec.isNotBlank() && it.vcodec != "none" }
            // this is only for previews, so stay at or under 720p instead of streaming the best quality
            val videoURL = (videos.filter { (it.height ?: 0) in 1..720 }
                .maxByOrNull { it.height ?: 0 } ?: videos.minByOrNull { it.height ?: Int.MAX_VALUE })?.url
            val audioURL = withUrl.firstOrNull { it.vcodec.isBlank() || it.vcodec == "none" }?.url

            // YTindir: a video-only stream without its sound would play silent: yt-dlp gets both instead
            if (videoURL != null && audioURL == null) return Result.failure(Throwable("No audio stream found"))
            val urls = listOfNotNull(videoURL, audioURL)
            if (urls.isEmpty()) return Result.failure(Throwable("No streams found"))
            val chapters = item.chapters
            return Result.success(Pair(urls, chapters))
        }catch (e: Exception) {
            return Result.failure(e)
        }
    }

    fun getMuxedStreamUrl(url: String) : String? {
        return runCatching {
            val info = StreamInfo.getInfo(url)
            // progressive mp4 plays in more apps than HLS, which is left for live streams that have nothing else
            info.videoStreams.filter { !it.isVideoOnly && it.content.isNotBlank() }.maxByOrNull { it.height }?.content
                ?: info.hlsUrl?.takeIf { it.isNotBlank() }
        }.getOrNull()
    }

    suspend fun getChannelData(url: String, progress: suspend (pagedResults: MutableList<ResultItem>) -> Unit) : Result<List<ResultItem>> {
        try {
            //return Result.failure(Throwable())
            val req = ChannelInfo.getInfo(ServiceList.YouTube, url)
            println(Gson().toJson(req))
            val items = mutableListOf<ResultItem>()
            for (tab in req.tabs) {
                if (listOf("videos", "shorts", "livestreams").contains(tab.contentFilters[0])) {
                    val tabInfo = ChannelTabInfo.getInfo(ServiceList.YouTube, tab)
                    val tmp = getChannelTabData(tab, tabInfo, req.name, "${url}/${tabInfo.url.split("/").last()}") {
                        progress(it)
                    }
                    if (tmp.isFailure) continue
                    else items.addAll(tmp.getOrNull()!!)
                }
            }
            return Result.success(items)
        }catch (e: Exception) {
            return Result.failure(e)
        }
    }

    private suspend fun getChannelTabData(linkHandler: ListLinkHandler, tabInfo: ChannelTabInfo, channelName: String, playlistURL: String, progress: suspend (pagedResults: MutableList<ResultItem>) -> Unit) : Result<List<ResultItem>> {
        try {
            val totalItems = mutableListOf<ResultItem>()
            var nextPage : Page? = null
            var playlistName = ""

            while (true) {
                val items = mutableListOf<ResultItem>()
                val req = if (nextPage == null) {
                    if (tabInfo.hasNextPage()) {
                        nextPage = tabInfo.nextPage
                    }
                    playlistName = "$channelName - ${tabInfo.name}"
                    tabInfo.relatedItems.toList()
                } else {
                    val tmp = ChannelTabInfo.getMoreItems(ServiceList.YouTube, linkHandler, nextPage)
                    nextPage = if (tmp.hasNextPage()) tmp.nextPage else null
                    tmp.items.toList()
                }

                if (req.isEmpty()) return Result.failure(Throwable())

                for (element in req) {
                    if (element is StreamInfoItem) {
                        if (element.duration <= 0) continue
                        val v = createVideoFromStreamInfoItem(element, element.url) ?: continue
                        v.apply {
                            playlistTitle = playlistName
                            this.playlistURL = playlistURL
                            items.add(this)
                        }
                    }
                }

                totalItems.addAll(items)
                progress(items)
                if (nextPage == null || items.isEmpty()) break
            }

            return Result.success(totalItems)
        }catch (e: Exception) {
            return Result.failure(e)
        }
    }

    suspend fun getPlaylistData(playlistURL: String, progress: suspend (pagedResults: MutableList<ResultItem>) -> Unit) : Result<List<ResultItem>> {
        try {
            val totalItems = mutableListOf<ResultItem>()
            var nextPage : Page? = null
            var playlistName = ""

            while (true) {
                val items = mutableListOf<ResultItem>()
                val req = if (nextPage == null) {
                    val tmp = PlaylistInfo.getInfo(ServiceList.YouTube, playlistURL)
                    if (tmp.hasNextPage()) {
                        nextPage = tmp.nextPage
                    }
                    playlistName = tmp.name
                    tmp.relatedItems.toList()
                } else {
                    val tmp = PlaylistInfo.getMoreItems(ServiceList.YouTube, playlistURL, nextPage)
                    nextPage = if (tmp.hasNextPage()) tmp.nextPage else null
                    tmp.items.toList()
                }

                for (element in req) {
                    if (element is StreamInfoItem) {
                        if (element.duration <= 0) continue
                        val v = createVideoFromStreamInfoItem(element, element.url) ?: continue
                        v.apply {
                            playlistTitle = playlistName
                            this.playlistURL = playlistURL
                            items.add(this)
                        }
                    }
                }

                totalItems.addAll(items)
                progress(items)
                if (nextPage == null || items.isEmpty()) break
            }

            return Result.success(totalItems)
        }catch (e: Exception) {
            return Result.failure(e)
        }
    }


    /**
     * YTindir: YouTube's trending videos without cookies. YouTube removed its Trending page and the
     * music and film charts NewPipe reads now come back empty, so when trending music has nothing the
     * trending podcast episodes and gaming videos are mixed instead (both still answer without an account)
     */
    fun getTrending(): ArrayList<ResultItem> {
        val music = getKiosk("trending_music")
        if (music.isNotEmpty()) return music
        val lists = listOf(getKiosk("trending_podcasts_episodes"), getKiosk("trending_gaming"))
        val items = arrayListOf<ResultItem>()
        val seen = hashSetOf<String>()
        val longest = lists.maxOf { it.size }
        for (i in 0 until longest) {
            for (list in lists) {
                val item = list.getOrNull(i) ?: continue
                if (seen.add(item.url)) items.add(item)
            }
        }
        return items
    }

    private fun getKiosk(id: String): ArrayList<ResultItem> {
        try {
            val items = arrayListOf<ResultItem>()
            val kioskList = NewPipe.getService(ServiceList.YouTube.serviceId).kioskList
            kioskList.forceContentCountry(ContentCountry(countryCode))

            val extractor = kioskList.getExtractorById(id, null)
            extractor.fetchPage()

            val info = KioskInfo.getInfo(extractor)
            for (element in info.relatedItems) {
                if (element is StreamInfoItem) {
                    // live streams and items without a length are left out
                    if (element.duration <= 0) continue
                    val v = createVideoFromStreamInfoItem(element, element.url) ?: continue
                    items.add(v)
                }
            }
            return items
        } catch (err: Exception) {
            Log.e("NewPipeUtil", "kiosk $id: $err")
            return arrayListOf()
        }
    }

    private fun createVideoFromStreamInfoItem(stream: StreamInfoItem, url: String) : ResultItem? {
        var video: ResultItem? = null
        try {
            val id = url.getIDFromYoutubeURL()
            val title = stream.name
            val author = stream.uploaderName.removeSuffix(" - Topic")
            val duration = stream.duration.toInt().toStringDuration(Locale.US)
            val thumb = "https://i.ytimg.com/vi/$id/hqdefault.jpg"

            video = ResultItem(0,
                url,
                title,
                author,
                duration,
                thumb,
                "youtube",
                "",
                ArrayList(),
                "",
                ArrayList()
            )
            // YTindir: views and upload time for the results list and its sorting
            video.viewCount = stream.viewCount.takeIf { it >= 0 }
            video.uploadDate = runCatching { stream.uploadDate?.offsetDateTime()?.toEpochSecond() }.getOrNull()

        } catch (e: Exception) {
            Log.e("NewPipeUtil", e.toString())
        }
        return video
    }

    private fun createVideoFromStream(stream: StreamInfo, url: String, ignoreFormatPreference : Boolean = false): ResultItem? {
        var video: ResultItem? = null
        try {
            val id = url.getIDFromYoutubeURL()
            val title = stream.name
            val author = stream.uploaderName.removeSuffix(" - Topic")
            val duration = stream.duration.toInt().toStringDuration(Locale.US)
            val thumb = "https://i.ytimg.com/vi/$id/hqdefault.jpg"
            val formats : ArrayList<Format> = ArrayList()


            if(sharedPreferences.getString("formats_source", "yt-dlp") == "newpipe" || ignoreFormatPreference){
                if (stream.audioStreams.isNotEmpty()){
                    stream.audioStreams = stream.audioStreams.sortedByDescending { it.bitrate }
                    for (f in 0 until stream.audioStreams.size){
                        val it = stream.audioStreams[f]
                        if (it.bitrate == 0 || listOf(599, 600).contains(it.itag)) continue

                        val formatObj = Format(
                            format_id = it.itag.toString(),
                            container = it.format!!.name,
                            acodec = it.codec,
                            filesize = it.itagItem!!.contentLength,
                            format_note = (it.audioTrackName ?: (it.itagItem?.getResolutionString() ?: ((it.bitrate / 1000).toString() + "kbps"))) + " Audio",
                            lang = it.audioLocale?.language,
                            asr = it.itagItem!!.sampleRate.toString(),
                            url = it.content,
                            tbr = (it.bitrate / 1000).toString() + "k",
                        )

                        formats.add(formatObj)
                    }

                    val hasDefaultFormat = formats.firstOrNull { it.format_note.contains("ORIGINAL", true) }
                    if (hasDefaultFormat != null) {
                        formats.remove(hasDefaultFormat)
                        formats.add(0, hasDefaultFormat)
                    }
                }

                if (stream.videoOnlyStreams.isNotEmpty()){
                    for (f in 0 until stream.videoOnlyStreams.size){
                        val it = stream.videoOnlyStreams[f]
                        if (it.bitrate == 0) continue

                        val formatObj = Format(
                            format_id = it.itag.toString(),
                            container = it.format!!.name,
                            vcodec = it.codec,
                            format_note = it.itagItem!!.getResolutionString() ?: it.quality,
                            filesize = it.itagItem!!.contentLength,
                            url = it.content,
                            tbr = (it.bitrate / 1000).toString() + "k",
                            _width = it.width.toString(),
                            _height = it.height.toString()
                        )
                        formats.add(formatObj)
                    }
                }

                if (stream.videoStreams.isNotEmpty()){
                    for (f in 0 until stream.videoStreams.size){
                        val it = stream.videoStreams[f]
                        if (it.bitrate == 0) continue

                        val formatObj = Format(
                            format_id = it.itag.toString(),
                            container = it.format!!.name,
                            vcodec = it.codec,
                            format_note = it.itagItem!!.getResolutionString() ?: it.quality,
                            filesize = it.itagItem!!.contentLength,
                            url = it.content,
                            tbr = (it.bitrate / 1000).toString() + "k",
                            _width = it.width.toString(),
                            _height = it.height.toString()
                        )
                        formats.add(formatObj)
                    }
                }


                formats.groupBy { it.format_id }.forEach {
                    if (it.value.count() > 1) {
                        it.value.filter { f-> !f.format_note.contains("original", true) }.forEachIndexed { index, format -> format.format_id = format.format_id.split("-")[0] + "-${index}" }
                        val defaultLang = it.value.find { f -> f.format_note.contains("original", true) }
                        defaultLang?.format_id = (defaultLang?.format_id?.split("-")?.get(0) ?: "") + "-${it.value.size-1}"
                    }
                }
            }

            val chapters = ArrayList<ChapterItem>()
            if (stream.streamSegments.isNotEmpty()){
                for (c in 0 until stream.streamSegments.size){
                    val chapter = stream.streamSegments[c]
                    val end = if (c == stream.streamSegments.size - 1) stream.duration.toInt() else stream.streamSegments[c+1].startTimeSeconds
                    val item = ChapterItem(chapter.startTimeSeconds.toLong(), end.toLong(), chapter.title)
                    chapters.add(item)
                }
            }

            video = ResultItem(0,
                url,
                title,
                author,
                duration,
                thumb,
                "youtube",
                "",
                formats,
                if (stream.hlsUrl.isNotBlank() && stream.hlsUrl != "null") stream.hlsUrl else "",
                chapters
            )
        } catch (e: Exception) {
            Log.e("NewPipeUtil", e.toString())
        }
        return video
    }
}