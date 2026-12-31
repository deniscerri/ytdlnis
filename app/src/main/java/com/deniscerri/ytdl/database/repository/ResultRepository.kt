package com.deniscerri.ytdl.database.repository

import com.deniscerri.ytdl.R
import android.content.Context
import android.util.Patterns
import androidx.preference.PreferenceManager
import com.deniscerri.ytdl.database.DBManager.SORTING
import com.deniscerri.ytdl.database.Pagination
import com.deniscerri.ytdl.database.dao.CommandTemplateDao
import com.deniscerri.ytdl.database.dao.ResultDao
import com.deniscerri.ytdl.database.models.ChapterItem
import com.deniscerri.ytdl.database.models.DownloadItem
import com.deniscerri.ytdl.database.models.Format
import com.deniscerri.ytdl.database.models.ResultItem
import com.deniscerri.ytdl.database.repository.HistoryRepository.HistorySortType
import com.deniscerri.ytdl.database.viewmodel.HistoryViewModel
import com.deniscerri.ytdl.database.viewmodel.ResultViewModel
import com.deniscerri.ytdl.util.Extensions.getIDFromYoutubeURL
import com.deniscerri.ytdl.util.Extensions.isYoutubeChannelURL
import com.deniscerri.ytdl.util.Extensions.isYoutubeURL
import com.deniscerri.ytdl.util.Extensions.isYoutubeWatchVideosURL
import com.deniscerri.ytdl.util.Extensions.needsDataUpdating
import com.deniscerri.ytdl.util.FileUtil
import com.deniscerri.ytdl.util.extractors.GoogleApiUtil
import com.deniscerri.ytdl.util.extractors.YoutubeApiUtil
import com.deniscerri.ytdl.util.extractors.gallerydl.GalleryDlUtil
import com.deniscerri.ytdl.util.extractors.newpipe.NewPipeUtil
import com.deniscerri.ytdl.util.extractors.ytdlp.YTDLPUtil
import com.deniscerri.ytdl.util.extractors.DeArrowUtil
import com.deniscerri.ytdl.core.RuntimeManager
import com.deniscerri.ytdl.database.enums.Engine
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.launch
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.runBlocking
import org.json.JSONObject

class ResultRepository(private val resultDao: ResultDao, commandTemplateDao: CommandTemplateDao, private val context: Context) {
    companion object {
        private const val DEARROW_PARALLEL = 4
        // shared by every repository instance, so clearing results stops lookups started from any screen
        private val deArrowScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        private val deArrowJobs = mutableListOf<Job>()

        private val ENGINE_SUPPORT_SCRIPT = """
import sys, json, re
from urllib.parse import urlparse
urls = sys.argv[1:]
# direct media links are left to yt-dlp's generic extractor, the only one that takes them
media = re.compile(r"\.(m3u8|mpd|mp4|m4v|webm|mkv|mov|mp3|m4a|ogg|opus|flac|wav)$", re.I)
out = {"gallerydl": [False] * len(urls), "ytdlp": [False] * len(urls)}
try:
    from gallery_dl import extractor
    out["gallerydl"] = [extractor.find(u) is not None for u in urls]
except Exception:
    pass
try:
    from yt_dlp.extractor import gen_extractor_classes
    ies = [ie for ie in gen_extractor_classes() if ie.ie_key() != "Generic"]
    out["ytdlp"] = [any(ie.suitable(u) for ie in ies) or bool(media.search(urlparse(u).path)) for u in urls]
except Exception:
    pass
print(json.dumps(out))
""".trimIndent()

        const val YTDLNIS_SEARCH = "YTDLNIS_SEARCH"
    }

    var itemCount = MutableStateFlow(-1)
    val searchStatus = MutableStateFlow<String?>(null)

    private val youtubeApiUtil = YoutubeApiUtil(context)
    private val ytdlpUtil = YTDLPUtil(context, commandTemplateDao)
    private val galleryDlUtil = GalleryDlUtil(context)
    /** The gallery-dl search shown and the file its next page starts at; null when there is none to load. */
    val gallerySearch = MutableStateFlow<Pair<String, Int>?>(null)
    private var newPipeUtil = NewPipeUtil(context)
    private val sharedPreferences = PreferenceManager.getDefaultSharedPreferences(context)

    enum class SourceType {
        YOUTUBE_VIDEO,
        YOUTUBE_WATCHVIDEOS,
        YOUTUBE_PLAYLIST,
        YOUTUBE_CHANNEL,
        SEARCH_QUERY,
        OTHER_URL
    }

    private fun logSearchStatus(line: String) {
        if (!line.startsWith("[") || line.startsWith("[debug]") || line.startsWith("[gallery-dl][debug]")) return
        searchStatus.value = line
    }

    data class EngineSupport(val ytdlp: Boolean, val gallerydl: Boolean) {
        fun supports(engine: Engine) = if (engine == Engine.gallerydl) gallerydl else ytdlp
    }

    fun getEngineSupport(url: String): EngineSupport {
        val res = runCatching { RuntimeManager.executePythonScript(ENGINE_SUPPORT_SCRIPT, listOf(url)) }.getOrNull()
            ?: return EngineSupport(ytdlp = true, gallerydl = false)
        val json = runCatching { JSONObject(res.out.lines().last { it.isNotBlank() }) }.getOrNull()
            ?: return EngineSupport(ytdlp = true, gallerydl = false)
        return EngineSupport(
            ytdlp = json.getJSONArray("ytdlp").optBoolean(0),
            gallerydl = json.getJSONArray("gallerydl").optBoolean(0)
        )
    }

    private fun isUsingNewPipeExtractorDataFetching() = sharedPreferences.getString("youtube_data_fetching_extractor", "YT_DLP") == "NEWPIPE"

    suspend fun insert(it: ResultItem){
        resultDao.insert(it)
    }

    fun getFirstResult() : ResultItem? {
        return resultDao.getFirstResult()
    }

    fun getFilteredIDs (playlistTitle: String) : List<Long> {
        return resultDao.getFilteredListIds(playlistTitle)
    }

    fun getURLs() : List<String> {
        return resultDao.getURLs()
    }

    fun getURLsFromIDs(ids: List<Long>) : List<String> {
        val res : MutableList<String> = mutableListOf()
        ids.chunked(500).forEach { chunks ->
            res.addAll(resultDao.getURLsFromIDs(chunks))
        }
        return res
    }

    suspend fun getHomeRecommendations(){
        deleteAll()
        val category = sharedPreferences.getString("recommendations_home", "")
        val items = when(category) {
            "newpipe" -> newPipeUtil.getTrending()
            "yt_api" -> youtubeApiUtil.getTrending()
            "yt_dlp_watch_later" -> ytdlpUtil.getYoutubeWatchLater()
            "yt_dlp_recommendations" -> ytdlpUtil.getYoutubeRecommendations()
            "yt_dlp_liked" -> ytdlpUtil.getYoutubeLikedVideos()
            "yt_dlp_watch_history" -> ytdlpUtil.getYoutubeWatchHistory()
            "custom" -> {
                val customURL = sharedPreferences.getString("custom_home_recommendation_url", "")
                if (customURL.isNullOrBlank()) arrayListOf()
                else ytdlpUtil.getFromYTDL(customURL, onLog = ::logSearchStatus, resultsGenerated = {})
            }
            else -> arrayListOf()
        }

        itemCount.value = items.size
        currentCoroutineContext().ensureActive()
        insertResults(items)
    }

    fun getSearchSuggestions(searchQuery: String) : ArrayList<String> {
        return GoogleApiUtil.getSearchSuggestions(searchQuery)
    }

    suspend fun getStreamingUrlAndChapters(url: String) : Pair<List<String>, List<ChapterItem>?> {
        if (url.isYoutubeURL()) {
            val newPipeTrial = runCatching { newPipeUtil.getStreamingUrlAndChapters(url) }.getOrNull()
            newPipeTrial?.getOrNull()?.let { return it }
        }

        return ytdlpUtil.getStreamingUrlAndChapters(url)
            .getOrDefault(Pair(listOf(""), null))
    }

    suspend fun getMuxedStreamUrl(url: String) : Result<String> {
        if (url.isYoutubeURL()) {
            runCatching { newPipeUtil.getMuxedStreamUrl(url) }.getOrNull()?.let { return Result.success(it) }
        }
        return ytdlpUtil.getMuxedStreamUrl(url)
    }

    suspend fun search(inputQuery: String, resetResults: Boolean, addToResults: Boolean, engine: Engine = Engine.preferred(sharedPreferences)) : List<ResultItem>{
        if (engine == Engine.gallerydl) {
            searchStatus.value = context.getString(R.string.status_fetching_with, context.getString(engine.label))
            return getFromGalleryDl(inputQuery, resetResults, addToResults, searchFrom = 1).also {
                if (resetResults && it.isNotEmpty()) gallerySearch.value = inputQuery to 1 + GalleryDlUtil.PREVIEW_LIMIT
            }
        }
        if (resetResults) deleteAll()
        val res = when(sharedPreferences.getString("search_engine", "ytsearch")) {
            "ytsearch" -> newPipeUtil.search(inputQuery)
            "ytsearchmusic" -> newPipeUtil.searchMusic(inputQuery)
            else -> Result.failure(Throwable())
        }

        val items = if (res.isSuccess) {
            res.getOrNull()!!
        }else{
            //fallback to yt-dlp
            ytdlpUtil.getFromYTDL(inputQuery, onLog = ::logSearchStatus, resultsGenerated = {})
        }

        currentCoroutineContext().ensureActive()
        itemCount.value = items.size
        if (addToResults){
            val ids = insertResults(items)
            ids.forEachIndexed { index, id ->
                items[index].id = id
            }
        }
        return items
    }

    private suspend fun getYoutubeWatchVideos(inputQuery: String, resetResults: Boolean, addToResults: Boolean) : List<ResultItem> {
        if (resetResults) deleteAll()

        //throw ExecuteException("Youtube Watch Videos is not yet supported in data fetching. You can download it directly by clicking Continue Anyway or by Quick Downloading it!")
        val items = mutableListOf<ResultItem>()
        val newpipeExtractorResult = if (isUsingNewPipeExtractorDataFetching()) {
            newPipeUtil.getPlaylistData(inputQuery) { chunk ->
                currentCoroutineContext().ensureActive()
                if (addToResults){
                    val ids = insertResults(chunk)
                    ids.forEachIndexed { index, id ->
                        chunk[index].id = id
                    }
                }
                items.addAll(chunk)
            }
        }else {
            Result.failure(Throwable())
        }

        val response = if (newpipeExtractorResult.isSuccess){
            newpipeExtractorResult.getOrElse { items }
        }else{
            val res = ytdlpUtil.getFromYTDL(inputQuery, onLog = ::logSearchStatus, resultsGenerated = {})
            currentCoroutineContext().ensureActive()
            if (addToResults) {
                val ids = insertResults(res)
                ids.forEachIndexed { index, id ->
                    res[index].id = id
                }
            }
            res
        }

        itemCount.value = response.size
        return response
    }

    private suspend fun getYoutubeVideo(inputQuery: String, resetResults: Boolean, addToResults: Boolean) : List<ResultItem>{
        val theURL = inputQuery.replace("([?&])list=[^&#]*&?".toRegex(), "$1").trimEnd('?', '&')
        val newpipeExtractorResult = if (isUsingNewPipeExtractorDataFetching()) {
            newPipeUtil.getVideoData(theURL)
        }else {
            Result.failure(Throwable())
        }

        val res = if (newpipeExtractorResult.isSuccess) {
            newpipeExtractorResult.getOrNull()!!
        }else{
            ytdlpUtil.getFromYTDL( theURL, onLog = ::logSearchStatus, resultsGenerated = {})
        }
        currentCoroutineContext().ensureActive()

        if (resetResults) {
            deleteAll()
            itemCount.value = res.size
        }else{
            res.filter { it.playlistTitle.isBlank() }.forEach { it.playlistTitle = YTDLNIS_SEARCH }
        }
        if (addToResults){
            val ids = insertResults(res)
            ids.forEachIndexed { index, id ->
                res[index].id = id
            }
        }
        return res
    }

    private suspend fun getYoutubePlaylist(inputQuery: String, resetResults: Boolean, addToResults: Boolean) : List<ResultItem>{
        val id = inputQuery.split("list=".toRegex()).dropLastWhile { it.isEmpty() }.toTypedArray()[1].split("&").first()
        val playlistURL = "https://youtube.com/playlist?list=${id}"
        if (resetResults) deleteAll()
        val items = mutableListOf<ResultItem>()
        val ytExtractorResult = if (isUsingNewPipeExtractorDataFetching()){
            newPipeUtil.getPlaylistData(playlistURL) { chunk ->
                currentCoroutineContext().ensureActive()
                if (addToResults){
                    val ids = insertResults(chunk)
                    ids.forEachIndexed { index, id ->
                        chunk[index].id = id
                    }
                }
                items.addAll(chunk)
            }
        }else {
            Result.failure(Throwable())
        }

        val finalResults = mutableListOf<ResultItem>()
        if (ytExtractorResult.isSuccess) {
            ytExtractorResult.getOrElse { items }.apply {
                finalResults.addAll(this)
                itemCount.value = this.size
            }
        }else {
            var itemCounts = 0
            ytdlpUtil.getFromYTDL(inputQuery, onLog = ::logSearchStatus) {
                currentCoroutineContext().ensureActive()
                if (addToResults) {
                    val ids = insertResults(it)
                    ids.forEachIndexed { index, id ->
                        it[index].id = id
                    }
                }
                finalResults.addAll(it)
                itemCounts+=it.size
                itemCount.value = itemCounts
            }
        }

        return finalResults
    }

    private suspend fun getYoutubeChannel(url: String, resetResults: Boolean, addToResults: Boolean) : List<ResultItem>{
        if (resetResults) deleteAll()
        val items = mutableListOf<ResultItem>()
        val ytExtractorResult = if (isUsingNewPipeExtractorDataFetching()) {
            newPipeUtil.getChannelData(url) {
                currentCoroutineContext().ensureActive()
                if (addToResults){
                    val ids = insertResults(it)
                    ids.forEachIndexed { index, id ->
                        it[index].id = id
                    }
                }
                items.addAll(it)
            }
        }else {
            Result.failure(Throwable())
        }

        val finalResults = mutableListOf<ResultItem>()
        if (ytExtractorResult.isSuccess) {
            ytExtractorResult.getOrElse { items }.apply {
                finalResults.addAll(this)
                itemCount.value = this.size
            }
        }else {
            var itemCounts = 0
            ytdlpUtil.getFromYTDL(url, onLog = ::logSearchStatus) {
                currentCoroutineContext().ensureActive()
                if (addToResults) {
                    val ids = insertResults(it)
                    ids.forEachIndexed { index, id ->
                        it[index].id = id
                    }
                }
                finalResults.addAll(it)
                itemCounts+=it.size
                itemCount.value = itemCounts
            }
        }

        return finalResults
    }

    private suspend fun getFromYTDLP(inputQuery: String, resetResults: Boolean, addToResults: Boolean, singleItem: Boolean = false) : List<ResultItem> {
        if (resetResults) {
            deleteAll()
        }

        var itemsCount = 0
        val itemsToReturn = mutableListOf<ResultItem>()

        ytdlpUtil.getFromYTDL(inputQuery, singleItem, ::logSearchStatus) { results ->
            currentCoroutineContext().ensureActive()
            if (resetResults) {
                itemsCount += results.size
                itemCount.value = itemsCount
            }
            results.filter { it.playlistTitle.isBlank() }.forEach { it.playlistTitle = YTDLNIS_SEARCH }
            if (addToResults) {
                val ids = insertResults(results)
                ids.forEachIndexed { index, id ->
                    results[index].id = id
                }
            }
            itemsToReturn.addAll(results)
        }

        return itemsToReturn
    }


    private suspend fun getFromURL(inputQuery: String, resetResults: Boolean, addToResults: Boolean, singleItem: Boolean, firstEngine: Engine) : List<ResultItem> {
        val order = if (firstEngine == Engine.gallerydl) listOf(Engine.gallerydl, Engine.ytdlp) else listOf(Engine.ytdlp, Engine.gallerydl)
        val errors = mutableListOf<Pair<Engine, Exception>>()
        // the engine that gave up before this one, and whether it failed rather than found nothing
        var previous: Pair<Engine, Boolean>? = null
        for (engine in order) {
            // the app's own message, not a tool line, so it skips the logSearchStatus filter
            searchStatus.value = (previous?.let { (prev, failed) ->
                context.getString(if (failed) R.string.status_failed_trying else R.string.status_nothing_trying,
                    context.getString(prev.label), context.getString(engine.label))
            } ?: context.getString(R.string.status_fetching_with, context.getString(engine.label)))
            try {
                val results = when (engine) {
                    Engine.ytdlp -> getFromYTDLP(inputQuery, resetResults, addToResults, singleItem)
                    Engine.gallerydl -> getFromGalleryDl(inputQuery, resetResults, addToResults)
                }
                if (results.isNotEmpty()) return results
                previous = engine to false
            } catch (e: CancellationException) {
                throw e
            } catch (e: RuntimeManager.CanceledException) {
                throw e
            } catch (e: Exception) {
                errors.add(engine to e)
                previous = engine to true
            }
        }

        when (errors.size) {
            0 -> return emptyList()
            1 -> throw errors.first().second
            else -> throw Exception(errors.joinToString("\n\n") { (engine, e) -> "${context.getString(engine.label)}: ${e.message?.trim()}" })
        }
    }

    suspend fun loadMore() {
        val (query, nextFile) = gallerySearch.value ?: return
        val results = getFromGalleryDl(query, resetResults = false, addToResults = true, searchFrom = nextFile)
        gallerySearch.value = if (results.isEmpty()) null else query to nextFile + GalleryDlUtil.PREVIEW_LIMIT
    }

    private suspend fun getFromGalleryDl(inputQuery: String, resetResults: Boolean, addToResults: Boolean, searchFrom: Int? = null) : List<ResultItem> {
        if (resetResults) deleteAll()
        var results = if (searchFrom != null) galleryDlUtil.search(sharedPreferences.getString("gallery_search_engine", null), inputQuery, searchFrom, ::logSearchStatus)
            else galleryDlUtil.getResults(inputQuery, onLog = ::logSearchStatus)
        // pages overlap by a file, and a post can span two pages
        if (!resetResults && searchFrom != null) resultDao.getUrls().toSet().let { shown -> results = results.filter { it.url !in shown } }
        results.filter { it.playlistTitle.isBlank() }.forEach { it.playlistTitle = YTDLNIS_SEARCH }
        if (addToResults) {
            resultDao.insertMultiple(results).forEachIndexed { i, id -> results[i].id = id }
        }
        if (resetResults) itemCount.value = results.size
        return results
    }

    suspend fun getFormats(url: String, source : String? = null, ignoreInfoJson: Boolean = false) : List<Format> {
        val formatSource = source ?: sharedPreferences.getString("formats_source", "yt-dlp")
        val res = if (url.isYoutubeURL()) {
            when(formatSource) {
                "newpipe" -> {
                    val tmpRes = NewPipeUtil(context).getFormats(url)
                    if (tmpRes.isFailure && source != null) {
                        Result.success(listOf())
                    }else{
                        tmpRes
                    }
                }
                else -> Result.failure(Throwable())
            }
        }else{
            Result.failure(Throwable())
        }

        return if (res.isSuccess){
            res.getOrNull()!!
        }else{
            searchStatus.value = context.getString(R.string.status_fetching_with, context.getString(Engine.ytdlp.label))
            ytdlpUtil.getFormats(url, ignoreInfoJson, ::logSearchStatus)
        }
    }

    suspend fun getFormatsMultiple(urls: List<String>, source: String? = null, progress: (progress: ResultViewModel.MultipleFormatProgress) -> Unit) : MutableList<MutableList<Format>> {
        val formatSource = source ?: sharedPreferences.getString("formats_source", "yt-dlp")
        val allYoutubeLinks = urls.all { it.isYoutubeURL() }

        val res = when(formatSource) {
            "newpipe" -> {
                if (!allYoutubeLinks) {
                    Result.failure(Throwable())
                }else{
                    val res = NewPipeUtil(context).getFormatsForAll(urls) {
                        progress(it)
                    }
                    res
                }

            }
            else -> {
                Result.failure(Throwable())
            }
        }

        if (res.isSuccess) {
            return res.getOrElse { mutableListOf() }
        }

        //last fallback
        val ytdlpRes = ytdlpUtil.getFormatsForAll(urls) {
            progress(it)
        }

        return ytdlpRes.getOrElse { mutableListOf() }
    }

    suspend fun delete(itemId: Long){
        resultDao.delete(itemId)
    }

    suspend fun deleteByUrl(url: String) {
        resultDao.deleteByUrl(url)
    }

    suspend fun deleteAll(){
        gallerySearch.value = null
        itemCount.value = 0
        cancelDeArrowLookups()
        resultDao.deleteAll()
    }

    private fun deArrowEnabled() = sharedPreferences.getBoolean("use_dearrow", false)

    private suspend fun insertResults(items: List<ResultItem>) : List<Long> {
        if (items.size == 1) {
            applyDeArrowTitleIfEnabled(items[0])
            return resultDao.insertMultiple(items)
        }
        val ids = resultDao.insertMultiple(items)
        if (deArrowEnabled()) {
            val targets = items.zip(ids).filter { (item, id) -> id > 0 && item.url.isYoutubeURL() }
            if (targets.isNotEmpty()) {
                val job = deArrowScope.launch {
                    // a few at a time, like the DeArrow extension does for the videos on screen
                    targets.chunked(DEARROW_PARALLEL).forEach { chunk ->
                        chunk.map { (item, id) ->
                            async {
                                val title = item.url.getIDFromYoutubeURL()?.let { DeArrowUtil.getTitle(it) }
                                if (title != null && title != item.title) resultDao.updateTitle(id, item.url, title)
                            }
                        }.awaitAll()
                    }
                }
                synchronized(deArrowJobs) { deArrowJobs.add(job) }
                job.invokeOnCompletion { synchronized(deArrowJobs) { deArrowJobs.remove(job) } }
            }
        }
        return ids
    }

    fun applyDeArrowTitleIfEnabled(item: ResultItem) {
        if (!deArrowEnabled() || !item.url.isYoutubeURL()) return
        item.url.getIDFromYoutubeURL()?.let { DeArrowUtil.getTitle(it) }?.let { item.title = it }
    }

    private fun cancelDeArrowLookups() {
        synchronized(deArrowJobs) { deArrowJobs.toList() }.forEach { it.cancel() }
    }

    suspend fun update(item: ResultItem){
        resultDao.update(item)
    }

    fun getItemByID(id: Long) : ResultItem? {
        return resultDao.getResultByID(id)
    }

    fun getItemByURL(url: String): ResultItem? {
        return resultDao.getResultByURL(url)
    }

    fun getAllByURL(url: String) : List<ResultItem> {
        return resultDao.getAllByURL(url)
    }

    fun getAll() : List<ResultItem> {
        return Pagination.keysetAsc({ it.id }) { afterId, limit ->
            resultDao.getAllPaged(afterId, limit)
        }
    }

    fun reorder(ids: List<Long>) {
        resultDao.reorder(ids)
    }

    suspend fun getResultsFromSource(inputQuery: String, resetResults: Boolean, addToResults: Boolean = true, singleItem: Boolean = false, firstEngine: Engine? = null) : List<ResultItem> {
        return when(getQueryType(inputQuery)){
            SourceType.YOUTUBE_VIDEO -> {
                getYoutubeVideo(inputQuery, resetResults, addToResults)
            }
            SourceType.YOUTUBE_WATCHVIDEOS -> {
                getYoutubeWatchVideos(inputQuery, resetResults, addToResults)
            }
            SourceType.YOUTUBE_PLAYLIST -> {
                if (singleItem){
                    getFromYTDLP(inputQuery, resetResults, addToResults, true)
                }else{
                    getYoutubePlaylist(inputQuery, resetResults, addToResults)
                }
            }
            SourceType.YOUTUBE_CHANNEL -> {
                if (singleItem) {
                    getFromYTDLP(inputQuery, resetResults, addToResults, true)
                }else{
                    getYoutubeChannel(inputQuery, resetResults, addToResults)
                }
            }
            SourceType.SEARCH_QUERY -> {
                search(inputQuery, resetResults, addToResults, firstEngine ?: Engine.preferred(sharedPreferences))
            }
            SourceType.OTHER_URL -> {
                getFromURL(inputQuery, resetResults, addToResults, singleItem, firstEngine ?: Engine.preferred(sharedPreferences))
            }
        }

    }

    private fun getQueryType(inputQuery: String) : SourceType {
        var type = SourceType.SEARCH_QUERY
        if (inputQuery.isYoutubeURL()) {
            type = SourceType.YOUTUBE_VIDEO
            if (inputQuery.contains("playlist?list=")) {
                type = SourceType.YOUTUBE_PLAYLIST
            }else if (inputQuery.isYoutubeChannelURL()) {
                type = SourceType.YOUTUBE_CHANNEL
            }else if (inputQuery.isYoutubeWatchVideosURL()) {
                type = SourceType.YOUTUBE_WATCHVIDEOS
            }
        } else if (Patterns.WEB_URL.matcher(inputQuery).matches()) {
            type = SourceType.OTHER_URL
        }
        return type
    }

    suspend fun updateDownloadItem(
        downloadItem: DownloadItem
    ) : DownloadItem? {
        if (downloadItem.needsDataUpdating()){
            runCatching {
                val info = getResultsFromSource(downloadItem.url, resetResults = false, addToResults = false, singleItem = true).first()
                if (downloadItem.title.isEmpty()) applyDeArrowTitleIfEnabled(info)
                if (downloadItem.title.isEmpty()) downloadItem.title = info.title
                if (downloadItem.author.isEmpty()) downloadItem.author = info.author
                if (downloadItem.playlistTitle.isEmpty() || (downloadItem.playlistTitle.isNotBlank() && downloadItem.playlistTitle != YTDLNIS_SEARCH)   ) downloadItem.playlistTitle = info.playlistTitle
                downloadItem.duration = info.duration
                downloadItem.website = info.website
                if (downloadItem.thumb.isEmpty()) downloadItem.thumb = info.thumb
                return downloadItem
            }
        }
        return null
    }

}