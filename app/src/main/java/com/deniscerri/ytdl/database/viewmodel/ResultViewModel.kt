package com.deniscerri.ytdl.database.viewmodel

import android.app.ActivityManager
import android.app.ActivityManager.RunningAppProcessInfo
import android.app.Application
import android.content.SharedPreferences
import android.util.Log
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import androidx.paging.Pager
import androidx.paging.PagingConfig
import androidx.paging.PagingData
import androidx.paging.cachedIn
import androidx.preference.PreferenceManager
import com.deniscerri.ytdl.App
import com.deniscerri.ytdl.R
import com.deniscerri.ytdl.database.DBManager
import com.deniscerri.ytdl.database.dao.ResultDao
import com.deniscerri.ytdl.BuildConfig
import com.deniscerri.ytdl.core.RuntimeManager
import com.deniscerri.ytdl.core.packages.PackageBase
import com.deniscerri.ytdl.database.models.GithubRelease
import com.deniscerri.ytdl.database.models.PackageItem
import com.deniscerri.ytdl.util.UpdateUtil
import com.deniscerri.ytdl.database.models.ChapterItem
import com.deniscerri.ytdl.database.models.Format
import com.deniscerri.ytdl.database.enums.Engine
import com.deniscerri.ytdl.database.models.ResultItem
import com.deniscerri.ytdl.database.models.sortedIDs
import com.deniscerri.ytdl.database.models.SearchHistoryItem
import com.deniscerri.ytdl.database.repository.ResultRepository
import com.deniscerri.ytdl.database.repository.SearchHistoryRepository
import com.deniscerri.ytdl.util.NotificationUtil
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import com.deniscerri.ytdl.util.Extensions.isURL
import kotlinx.coroutines.flow.MutableSharedFlow
import java.util.Collections
import kotlinx.coroutines.joinAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.count
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import java.util.concurrent.CancellationException
import kotlin.collections.filter


@OptIn(ExperimentalCoroutinesApi::class)
class ResultViewModel(private val application: Application) : AndroidViewModel(application) {
    private val tag: String = "ResultViewModel"
    val repository : ResultRepository
    private val searchHistoryRepository : SearchHistoryRepository
    val playlistFilter = MutableStateFlow("")

    var paginatedItems : Flow<PagingData<ResultItem>>
    var totalCount = MutableStateFlow(0)
    var firstResult = MutableStateFlow<ResultItem?>(null)
    var playlistResults : StateFlow<List<String>>


    private val notificationUtil: NotificationUtil
    private val dao: ResultDao
    data class ResultsUiState(
        var processing: Boolean,
        var errorMessage: String?,
        var canContinueOnError: Boolean = false
    )

    val uiState: MutableStateFlow<ResultsUiState> = MutableStateFlow(ResultsUiState(
        processing = false,
        errorMessage = null,
    ))


    val searchStatus: StateFlow<String?> get() = repository.searchStatus
    val canLoadMore get() = combine(uiState, repository.gallerySearch) { state, search -> !state.processing && search != null }
    val updatingData: MutableStateFlow<Boolean> = MutableStateFlow(false)
    var updateResultData: MutableStateFlow<List<ResultItem?>?> = MutableStateFlow(null)
    private var updateResultDataJob : Job? = null

    private var parsingQueries: Job? = null
    private var parsingQueriesJobList : MutableList<Job> = Collections.synchronizedList(mutableListOf())

    /**
     * Queries from the home screen that couldn't be fetched, so the user can retry them or download them anyway
     */
    data class FailedQuery(val query: String, val error: String)
    val failedQueries: MutableStateFlow<List<FailedQuery>> = MutableStateFlow(listOf())
    val failedQueriesEvent = MutableSharedFlow<Int>(extraBufferCapacity = 1)

    sealed class AvailableUpdate {
        data class App(val release: GithubRelease, val updateUtil: UpdateUtil) : AvailableUpdate()
        data class Package(val release: PackageBase.PackageRelease, val item: PackageItem) : AvailableUpdate()
    }
    val availableUpdates: MutableStateFlow<List<AvailableUpdate>> = MutableStateFlow(listOf())

    fun checkForUpdates(onAppUpdateFound: suspend () -> Unit = {}) {
        if (BuildConfig.FLAVOR != "github" || !sharedPreferences.getBoolean("update_app", false)) return

        viewModelScope.launch(Dispatchers.IO) {
            val updateUtil = UpdateUtil(application)
            val res = updateUtil.tryGetNewVersion()
            if (res.isSuccess) {
                onAppUpdateFound()
                availableUpdates.update { list ->
                    list.filterNot { it is AvailableUpdate.App } + AvailableUpdate.App(res.getOrNull()!!, updateUtil)
                }
            }

            val skipRemindingPackageUpdate = sharedPreferences.getStringSet("skip_reminding_package_update", setOf())!!.toMutableSet()

            RuntimeManager.getInstance().assertInit()
            RuntimeManager.packages.forEach { pkg ->
                val instance = pkg.plugin.getInstance()
                if (instance.bundledVersion.isNullOrBlank() && instance.downloadedVersion.isNullOrBlank()) return@forEach

                val releases = instance.getReleases().getOrElse { listOf() }
                if (releases.isEmpty()) return@forEach

                val latestRelease = releases.first()
                if (latestRelease.isBundled || latestRelease.isInstalled) return@forEach
                if (latestRelease.oldVersion) return@forEach
                if (skipRemindingPackageUpdate.contains(latestRelease.tag_name)) return@forEach

                availableUpdates.update { list ->
                    list.filterNot { it is AvailableUpdate.Package && it.item.title == pkg.title } + AvailableUpdate.Package(latestRelease, pkg)
                }

                skipRemindingPackageUpdate.add(latestRelease.tag_name)
                sharedPreferences.edit().putStringSet("skip_reminding_package_update", skipRemindingPackageUpdate).apply()
            }
        }
    }

    fun dismissUpdate(update: AvailableUpdate) = availableUpdates.update { it - update }

    fun dismissAllUpdates() { availableUpdates.value = emptyList() }

    /** Whether the home results come from user queries rather than the home recommendations */
    private var resultsAreFromQueries = false
    private var homeRecommendationsJob: Job? = null

    private val sharedPreferences: SharedPreferences

    init {
        val dbManager = DBManager.getInstance(application)
        dao = dbManager.resultDao
        val commandTemplateDao = dbManager.commandTemplateDao
        repository = ResultRepository(dao, commandTemplateDao, getApplication<Application>().applicationContext)
        searchHistoryRepository = SearchHistoryRepository(DBManager.getInstance(application).searchHistoryDao)

        playlistResults = dao.getDistinctPlaylistNamesFlow()
            .stateIn(
                scope = viewModelScope,
                started = SharingStarted.WhileSubscribed(5000),
                initialValue = emptyList()
            )

        val filters = listOf(dao.getResultsFlow(), playlistFilter)
        paginatedItems = combine(filters) { f ->
            val playlistF = f[1] as String
            var pager = Pager(
                config = PagingConfig(pageSize = 20, initialLoadSize = 20, prefetchDistance = 1),
                pagingSourceFactory = {
                    dao.getPaginatedFilteredFlow(playlistF)
                }
            ).flow

            withContext(Dispatchers.IO) {
                firstResult.value = dao.getFirstMatchingResult(playlistF)
                totalCount.value = repository.getFilteredIDs(playlistFilter.value).size
            }

            pager
        }.flatMapLatest { it }

        sharedPreferences = PreferenceManager.getDefaultSharedPreferences(application)
        notificationUtil = NotificationUtil(application)
    }

    fun setPlaylistFilter(p: String){
        playlistFilter.value = p
    }

    private fun resetPlaylistFilter() = viewModelScope.launch(Dispatchers.Main) {
        playlistFilter.value = ""
    }

    fun checkTrending() = viewModelScope.launch(Dispatchers.IO){
        try {
            val item = repository.getFirstResult()
            if (
                item == null || (item.playlistTitle == getApplication<App>().getString(R.string.trendingPlaylist)
                && item.creationTime < (System.currentTimeMillis() / 1000) - 86400)
            ){
                getHomeRecommendations()
            }
        }catch (e : Exception){
            e.printStackTrace()
            getHomeRecommendations()
        }
    }


    fun getHomeRecommendations() : Job {
        // only one recommendations fetch at a time
        homeRecommendationsJob?.cancel()
        return viewModelScope.launch(Dispatchers.IO) {
            getHomeRecommendationsImpl()
        }.also { homeRecommendationsJob = it }
    }

    private suspend fun getHomeRecommendationsImpl() {
        resultsAreFromQueries = false
        val homeRecommendations = sharedPreferences.getString("recommendations_home", "")
        val customHomeRecommendations = sharedPreferences.getString("custom_home_recommendation_url", "")
        val emptyCustomRecommendations = customHomeRecommendations.isNullOrBlank() && homeRecommendations == "custom"

        if (!homeRecommendations.isNullOrBlank() && !emptyCustomRecommendations){
            try {
                startProcessing()
                repository.getHomeRecommendations()
                uiState.update {it.copy(processing = false)}
            } catch (e: CancellationException) {
                // whoever cancelled it takes care of the ui state
                throw e
            } catch (t: Throwable) {
                uiState.update {it.copy(
                    processing = false,
                    errorMessage =  t.message.toString(),
                )}
            }
        }else{
            deleteAll()
        }
    }

    /**
     * Stops everything that is fetching into the home results (query parsing, searches, recommendations),
     * waits for it to actually stop so nothing gets inserted afterwards, and then loads the home recommendations again
     */
    fun clearResults() = viewModelScope.launch(Dispatchers.IO) {
        val runningJobs = listOfNotNull(parsingQueries, homeRecommendationsJob) + synchronized(parsingQueriesJobList) { parsingQueriesJobList.toList() }
        cancelParsingQueries()
        homeRecommendationsJob?.cancel()
        runningJobs.joinAll()
        getHomeRecommendations()
    }

    fun getEngineSupport(url: String) = repository.getEngineSupport(url)

    fun loadMore() {
        if (uiState.value.processing) return
        startProcessing()
        parsingQueries = viewModelScope.launch(Dispatchers.IO) {
            try {
                repository.loadMore()
            } catch (e: Exception) {
                if (e is CancellationException) throw e
                uiState.update { it.copy(errorMessage = e.message.toString()) }
            } finally {
                uiState.update { it.copy(processing = false) }
            }
        }
    }


    private fun startProcessing() {
        repository.searchStatus.value = null
        uiState.update { it.copy(processing = true, errorMessage = null) }
    }

    fun stopProcessing() {
        cancelParsingQueries()
        homeRecommendationsJob?.cancel()
    }

    fun cancelParsingQueries(){
        parsingQueries?.cancel()
        synchronized(parsingQueriesJobList) {
            parsingQueriesJobList.forEach { it.cancel() }
            parsingQueriesJobList.clear()
        }
        uiState.update { it.copy(processing = false) }
    }

    /**
     * @param trackFailures keep failed queries in [failedQueries] (home screen parsing only)
     * @param showErrorDialog show the error dialog when a single query fails
     */
    private suspend fun parseQueriesImpl(
        inputQueries: List<String>,
        resetResults: Boolean = inputQueries.size == 1,
        updateItemCount: Boolean = true,
        trackFailures: Boolean = false,
        showErrorDialog: Boolean = true,
        firstEngine: Engine? = null,
        onResult: (list: List<ResultItem?>) -> Unit
    ) {
        if (inputQueries.size > 1 && updateItemCount){
            repository.itemCount.value = inputQueries.size
        }
        startProcessing()
        var failedCount = 0
        var doneCount = 0

        val res = mutableListOf<ResultItem?>()
        val requestSemaphore = Semaphore(10)

        try {
            coroutineScope {
                inputQueries.forEach { inputQuery ->
                    launch(Dispatchers.IO) {
                        requestSemaphore.withPermit {
                            try {
                                val results = repository.getResultsFromSource(inputQuery, resetResults, firstEngine = firstEngine)
                                if (trackFailures && results.isEmpty() && inputQuery.isURL()) {
                                    throw Exception(getApplication<App>().getString(R.string.no_results))
                                }
                                synchronized(res) { res.addAll(results) }
                                if (trackFailures) removeFailedQuery(inputQuery)
                            } catch (e: Exception) {
                                if (e is CancellationException) throw e
                                if (!isActive) return@withPermit
                                if (trackFailures) {
                                    addFailedQuery(inputQuery, e.message ?: e.toString())
                                    synchronized(res) { failedCount++ }
                                }
                                // with multiple queries the failures are collected instead of showing a dialog for each one
                                if (showErrorDialog && (!trackFailures || inputQueries.size == 1)) {
                                    uiState.update { it.copy(processing = false, errorMessage = e.message.toString()) }
                                }
                            } finally {
                                if (inputQueries.size > 1) {
                                    val done = synchronized(res) { ++doneCount }
                                    repository.searchStatus.value = getApplication<App>().getString(R.string.status_links_done, done, inputQueries.size)
                                }
                            }
                        }
                    }
                }
            }

            if (currentCoroutineContext().isActive) {
                if (trackFailures) {
                    if (res.isNotEmpty()) resultsAreFromQueries = true
                    if (inputQueries.size > 1 && failedCount > 0) failedQueriesEvent.tryEmit(failedCount)
                }
                onResult(res)
            }

        } catch (e: CancellationException) {
            Log.d(tag, "Parsing queries cancelled.")
        } finally {
            uiState.update { it.copy(processing = false) }
            if (!isForegrounded() && inputQueries.size > 1) {
                notificationUtil.showQueriesFinished()
            }
        }
    }

    /** [firstEngine] searches text and is tried first on links, instead of the preferred download engine. */
    suspend fun parseQueries(inputQueries: List<String>, firstEngine: Engine? = null, onResult: (list: List<ResultItem?>) -> Unit) {
        if (parsingQueries == null || parsingQueries?.isCancelled == true || parsingQueries?.isCompleted == true) {
            // a new search starts a new list of failures
            clearFailedQueries()
            parsingQueries = viewModelScope.launch(Dispatchers.IO) {
                parseQueriesImpl(inputQueries, trackFailures = true, firstEngine = firstEngine) {
                    onResult(it)
                }
            }
        }else{
            onResult(listOf())
        }
    }

    private fun addFailedQuery(query: String, error: String) {
        failedQueries.update { list -> list.filter { it.query != query } + FailedQuery(query, error) }
    }

    fun removeFailedQuery(query: String) {
        failedQueries.update { list -> list.filter { it.query != query } }
    }

    fun clearFailedQueries() {
        failedQueries.value = listOf()
    }

    /**
     * Fetches the given failed queries again. Results are added to the current ones,
     * unless those are still the home recommendations, which get replaced
     */
    fun retryFailedQueries(queries: List<String>) {
        if (queries.isEmpty()) return
        val job = viewModelScope.launch(Dispatchers.IO) {
            val replaceResults = !resultsAreFromQueries
            if (replaceResults && queries.size > 1) repository.deleteAll()
            parseQueriesImpl(
                queries,
                resetResults = replaceResults && queries.size == 1,
                updateItemCount = false,
                trackFailures = true,
                // a failed retry just goes back to the failed list
                showErrorDialog = false
            ) {}
        }
        parsingQueriesJobList.add(job)
        job.invokeOnCompletion { parsingQueriesJobList.remove(job) }
    }

    private fun isForegrounded(): Boolean {
        return kotlin.runCatching {
            val appProcessInfo = RunningAppProcessInfo()
            ActivityManager.getMyMemoryState(appProcessInfo)
            appProcessInfo.importance == RunningAppProcessInfo.IMPORTANCE_FOREGROUND ||
                    appProcessInfo.importance == RunningAppProcessInfo.IMPORTANCE_VISIBLE
        }.getOrElse { true }
    }



    fun insert(items: ArrayList<ResultItem?>) = viewModelScope.launch(Dispatchers.IO){
        items.forEach {
            repository.insert(it!!)
        }
    }

    suspend fun deleteAll() = viewModelScope.launch(Dispatchers.IO) {
        repository.deleteAll()
        resetPlaylistFilter()
    }

    fun update(item: ResultItem) = viewModelScope.launch(Dispatchers.IO){
        repository.update(item)
    }

    fun getItemByURL(url: String) : ResultItem? {
        return repository.getItemByURL(url)
    }

    fun getAllByURL(url: String) : List<ResultItem> {
        return repository.getAllByURL(url)
    }

    fun getByID(id: Long) : ResultItem? {
        return repository.getItemByID(id)
    }

    fun addSearchQueryToHistory(query: String) = viewModelScope.launch(Dispatchers.IO) {
        val allQueries = searchHistoryRepository.getAll()
        if (allQueries.none { it.query == query }){
            searchHistoryRepository.insert(query)
        }

    }

    fun removeSearchQueryFromHistory(query: String) = viewModelScope.launch(Dispatchers.IO) {
        val allQueries = searchHistoryRepository.getAll()
        if (allQueries.any { it.query == query }){
            searchHistoryRepository.delete(query)
        }

    }

    fun deleteAllSearchQueryHistory() = viewModelScope.launch(Dispatchers.IO){
        searchHistoryRepository.deleteAll()
    }

    fun getSearchHistory() : List<SearchHistoryItem> {
        return searchHistoryRepository.getAll()
    }

    fun deleteSelected(selectedItems : List<Long>) = viewModelScope.launch(Dispatchers.IO) {
        selectedItems.forEach {
            repository.delete(it)
        }
    }


    suspend fun updateItemData(res: ResultItem){
        if (updateResultDataJob?.isActive == true) return
        updateResultData.emit(null)
        updateResultData.value = null

        updateResultDataJob = viewModelScope.launch(Dispatchers.IO) {
            try {
                updatingData.value = true
                // the card's engine goes first, so a switch made in the card survives the fetch
                parseQueriesImpl(listOf(res.url), firstEngine = res.engine) { result ->
                    if (isActive) {
                        updateResultData.value = result
                    }
                }
            } catch (e: CancellationException) {
            } finally {
                updatingData.emit(false)
                updatingData.value = false

            }
        }
    }

    suspend fun cancelUpdateItemData() = viewModelScope.launch(Dispatchers.IO) {
        updateResultDataJob?.cancel(CancellationException())
        updatingData.emit(false)
        updatingData.value = false
        updateResultData.emit(null)
        updateResultData.value = null
    }

    data class MultipleFormatProgress(
        val url: String,
        val formats: List<Format>,
        val unavailable : Boolean = false,
        val unavailableMessage: String = ""
    )


    suspend fun getFormats(url: String, source: String? = null, ignoreInfoJSON: Boolean = false) : List<Format> {
        return repository.getFormats(url, source, ignoreInfoJSON)
    }

    suspend fun getFormatsMultiple(urls: List<String>, source: String? = null, progress: (progress: MultipleFormatProgress) -> Unit) : MutableList<MutableList<Format>> {
        val res = repository.getFormatsMultiple(urls, source) {
            progress(it)
        }
        return res
    }

    fun getResultsBetweenTwoItems(item1: Long, item2: Long) : List<ResultItem>{
        return dao.getResultsBetweenTwoItems(item1, item2)
    }

    fun getSearchSuggestions(searchQuery: String) : ArrayList<String> {
        return repository.getSearchSuggestions(searchQuery)
    }

    suspend fun getStreamingUrlAndChapters(url: String) : Pair<List<String>, List<ChapterItem>?> {
        return repository.getStreamingUrlAndChapters(url)
    }

    suspend fun getMuxedStreamUrl(url: String) : Result<String> {
        return repository.getMuxedStreamUrl(url)
    }

    fun getItemIDsNotPresentIn(not: List<Long>) : List<Long> {
        val ids = repository.getFilteredIDs(playlistFilter.value)
        return ids.filter { !not.contains(it) }
    }

    fun getAllIds() : List<Long> {
        return repository.getFilteredIDs(playlistFilter.value)
    }

    fun getURLs() : List<String> {
        return repository.getURLs()
    }

    fun getURLsFromIDs(ids: List<Long>) : List<String> {
        return repository.getURLsFromIDs(ids)
    }

    private val reorderMutex = Mutex()
    private var lastSort = "date"

    fun sortResults(sortBy: String, descending: Boolean) = viewModelScope.launch(Dispatchers.IO) {
        reorderMutex.withLock {
            lastSort = sortBy
            repository.reorder(repository.getAll().sortedIDs(sortBy, descending))
        }
    }

    /** What the results are sorted by and if it is descending, read from their order as a new search starts unsorted. */
    fun getSort(): Pair<String, Boolean>? {
        val items = repository.getAll()
        val current = repository.getFilteredIDs("")
        return listOf(lastSort, "date", "title", "author", "duration").firstNotNullOfOrNull { sortBy ->
            listOf(false, true).find { items.sortedIDs(sortBy, it) == current }?.let { sortBy to it }
        }
    }

    fun reverseResults(resultItems: List<Long>): List<Long> {
        val reversed = resultItems.reversed()
        viewModelScope.launch(Dispatchers.IO) {
            reorderMutex.withLock {
                repository.reorder(reversed)
            }
        }
        return reversed
    }
}
