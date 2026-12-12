package com.deniscerri.ytdl.database.repository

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

class ResultRepository(private val resultDao: ResultDao, commandTemplateDao: CommandTemplateDao, private val context: Context) {
    companion object {
        private const val DEARROW_PARALLEL = 4
        // shared by every repository instance, so clearing results stops lookups started from any screen
        private val deArrowScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        private val deArrowJobs = mutableListOf<Job>()
    }

    val YTDLNIS_SEARCH = "YTDLNIS_SEARCH"
    // groups for a link both engines support, shown as Video / Gallery chips on home
    val YTDLNIS_VIDEO = "YTDLNIS_VIDEO"
    val YTDLNIS_GALLERY = "YTDLNIS_GALLERY"
    val placeholderPlaylistTitles get() = listOf(YTDLNIS_SEARCH, YTDLNIS_VIDEO, YTDLNIS_GALLERY)
    var itemCount = MutableStateFlow(-1)

    private val youtubeApiUtil = YoutubeApiUtil(context)
    private val ytdlpUtil = YTDLPUtil(context, commandTemplateDao)
    private val galleryDlUtil = GalleryDlUtil(context)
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
                else ytdlpUtil.getFromYTDL(customURL, resultsGenerated = {})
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

    suspend fun search(inputQuery: String, resetResults: Boolean, addToResults: Boolean) : List<ResultItem>{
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
            ytdlpUtil.getFromYTDL(inputQuery, resultsGenerated = {})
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
            val res = ytdlpUtil.getFromYTDL(inputQuery, resultsGenerated = {})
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
            ytdlpUtil.getFromYTDL( theURL, resultsGenerated = {})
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
            ytdlpUtil.getFromYTDL(inputQuery) {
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
            ytdlpUtil.getFromYTDL(url) {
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

        ytdlpUtil.getFromYTDL(inputQuery, singleItem) { results ->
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

    /** Routes a non-youtube link to yt-dlp, gallery-dl or both, depending on which one has an extractor for it. */
    private suspend fun getFromURL(inputQuery: String, resetResults: Boolean, addToResults: Boolean, singleItem: Boolean) : List<ResultItem> {
        val support = galleryDlUtil.supports(inputQuery)
        if (!support.gallerydl) return getFromYTDLP(inputQuery, resetResults, addToResults, singleItem)

        if (resetResults) deleteAll()
        val both = support.ytdlp
        // with both engines a failure of one is fine as long as the other one found something
        val galleryRes = runCatching { galleryDlUtil.getResults(inputQuery) }
        val gallery = galleryRes.getOrElse { if (!both) throw it else emptyList() }
        gallery.filter { it.playlistTitle.isBlank() }.forEach { it.playlistTitle = if (both) YTDLNIS_GALLERY else YTDLNIS_SEARCH }
        if (addToResults && gallery.isNotEmpty()) {
            resultDao.insertMultiple(gallery).forEachIndexed { i, id -> gallery[i].id = id }
        }

        val video = if (!both) emptyList() else runCatching {
            getFromYTDLP(inputQuery, false, addToResults, singleItem).onEach {
                if (it.playlistTitle == YTDLNIS_SEARCH) {
                    it.playlistTitle = YTDLNIS_VIDEO
                    if (addToResults) resultDao.update(it)
                }
            }
        }.getOrElse { ytdlpError ->
            if (gallery.isNotEmpty()) return@getOrElse emptyList()
            // neither found anything: show both reasons, the gallery-dl one is often the useful one (e.g. a login wall)
            val galleryError = galleryRes.exceptionOrNull()?.message ?: throw ytdlpError
            throw Exception("gallery-dl: $galleryError\n\nyt-dlp: ${ytdlpError.message}")
        }

        if (resetResults) itemCount.value = gallery.size + video.size
        return gallery + video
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
            ytdlpUtil.getFormats(url, ignoreInfoJson)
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

    suspend fun getResultsFromSource(inputQuery: String, resetResults: Boolean, addToResults: Boolean = true, singleItem: Boolean = false) : List<ResultItem> {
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
                search(inputQuery, resetResults, addToResults)
            }
            SourceType.OTHER_URL -> {
                getFromURL(inputQuery, resetResults, addToResults, singleItem)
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
                if (downloadItem.playlistTitle.isEmpty() || (downloadItem.playlistTitle.isNotBlank() && downloadItem.playlistTitle !in placeholderPlaylistTitles)   ) downloadItem.playlistTitle = info.playlistTitle
                downloadItem.duration = info.duration
                downloadItem.website = info.website
                if (downloadItem.thumb.isEmpty()) downloadItem.thumb = info.thumb
                return downloadItem
            }
        }
        return null
    }

}