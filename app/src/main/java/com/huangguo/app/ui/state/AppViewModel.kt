package com.huangguo.app.ui.state

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.huangguo.app.AppContainer
import com.huangguo.app.BuildConfig
import com.huangguo.app.HuangguoApplication
import com.huangguo.app.core.database.DownloadEpisodeEntity
import com.huangguo.app.core.database.FollowedDramaEntity
import com.huangguo.app.core.database.WatchHistoryEntity
import com.huangguo.app.core.datastore.AppSettings
import com.huangguo.app.core.network.PublishLinesClient
import com.huangguo.app.core.util.suspendRunCatching
import com.huangguo.app.data.model.ApiTestResult
import com.huangguo.app.data.model.AppThemeMode
import com.huangguo.app.data.model.Drama
import com.huangguo.app.data.model.DramaCategory
import com.huangguo.app.data.model.HomeSections
import com.huangguo.app.data.model.OfficialCatalogDefaults
import com.huangguo.app.data.model.OfficialTagCategory
import com.huangguo.app.data.model.QualityPreference
import com.huangguo.app.data.model.RankingType
import com.huangguo.app.data.model.ServerLine
import com.huangguo.app.data.model.Topic
import com.huangguo.app.data.model.VersionCheckResult
import com.huangguo.app.data.parser.DramaMapper
import com.huangguo.app.data.repository.CatalogRepository
import com.huangguo.app.player.offline.ExportedVideoResult
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import java.util.concurrent.ConcurrentHashMap

enum class MainTab(val route: String, val label: String) {
    HOME("home", "首页"),
    FOLLOWING("following", "追剧"),
    SEARCH("search", "搜索"),
    PROFILE("profile", "我的")
}

data class TheaterSession(
    val queue: List<Drama>,
    val activeDramaId: String,
    val episodeNumber: Int,
    val resumeSeconds: Double
)

data class HomeUiState(
    val loading: Boolean = true,
    val refreshing: Boolean = false,
    val isFeaturedRefreshing: Boolean = false,
    val errorMessage: String? = null,
    val sections: HomeSections = HomeSections(),
    val allTopics: List<Topic> = emptyList(),
    val tagCategories: List<OfficialTagCategory> = emptyList(),
    val rankingsCache: Map<RankingType, List<Drama>> = emptyMap(),
    val rankingsLoading: Boolean = false
)

data class HomeBrowseState(
    val activeChannel: DramaCategory = DramaCategory.ALL,
    val channelSubFilter: String = "hot",
    val selectedRankingTab: RankingType = RankingType.HOT,
    val selectedTag: String? = null,
    val tagSort: String = CatalogRepository.TAG_SORT_DEFAULT,
    val selectedTopic: Topic? = null,
    val channelDramas: List<Drama> = emptyList(),
    val channelPage: Int = 1,
    val channelTotal: Int = 0,
    val channelHasMore: Boolean = false,
    val isChannelLoading: Boolean = false,
    val isChannelLoadingMore: Boolean = false,
    val tagDramas: List<Drama> = emptyList(),
    val tagPage: Int = 1,
    val tagTotal: Int = 0,
    val tagHasMore: Boolean = false,
    val isTagLoading: Boolean = false,
    val isTagLoadingMore: Boolean = false,
    val topicDramas: List<Drama> = emptyList(),
    val topicPage: Int = 1,
    val topicHasMore: Boolean = false,
    val isTopicLoading: Boolean = false,
    val isTopicLoadingMore: Boolean = false
)

data class SearchUiState(
    val query: String = "",
    val remoteResults: List<Drama> = emptyList(),
    val isSearching: Boolean = false
)

data class LineSelectorUiState(
    val directLines: List<ServerLine> = PublishLinesClient.DEFAULT_SPEED_LINES,
    val permLines: List<ServerLine> = PublishLinesClient.DEFAULT_PERMANENT_DOMAINS,
    val customLines: List<ServerLine> = emptyList(),
    val isSyncing: Boolean = false,
    val isTestingAll: Boolean = false
)

class AppViewModel(application: Application) : AndroidViewModel(application) {
    private val container: AppContainer = (application as HuangguoApplication).container

    val playerOkHttpClient get() = container.okHttpClient
    val playbackRepository get() = container.playbackRepository

    val settings: StateFlow<AppSettings> = container.settingsStore.settingsFlow
        .stateIn(viewModelScope, SharingStarted.Eagerly, AppSettings())

    val followedEntities: StateFlow<List<FollowedDramaEntity>> = container.libraryRepository.followedFlow
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    val watchHistory: StateFlow<List<WatchHistoryEntity>> = container.libraryRepository.watchHistoryFlow
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    val searchHistory: StateFlow<List<String>> = container.libraryRepository.searchHistoryFlow
        .map { list -> list.map { it.term } }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    val likedEpisodeKeys: StateFlow<Set<String>> = container.libraryRepository.likedKeysFlow
        .map { it.toSet() }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptySet())

    val downloadEntities: StateFlow<List<DownloadEpisodeEntity>> = container.libraryRepository.downloadsFlow
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    private val _offlineCacheBytes = MutableStateFlow(0L)
    val offlineCacheBytes: StateFlow<Long> = _offlineCacheBytes.asStateFlow()

    private val _dramasById = MutableStateFlow<Map<String, Drama>>(emptyMap())
    val dramasById: StateFlow<Map<String, Drama>> = _dramasById.asStateFlow()

    private val _homeState = MutableStateFlow(HomeUiState())
    val homeState: StateFlow<HomeUiState> = _homeState.asStateFlow()

    private val _homeBrowseState = MutableStateFlow(HomeBrowseState())
    val homeBrowseState: StateFlow<HomeBrowseState> = _homeBrowseState.asStateFlow()

    private val _searchState = MutableStateFlow(SearchUiState())
    val searchState: StateFlow<SearchUiState> = _searchState.asStateFlow()

    private val _lineSelectorState = MutableStateFlow(LineSelectorUiState())
    val lineSelectorState: StateFlow<LineSelectorUiState> = _lineSelectorState.asStateFlow()

    private val _hotSearchWords = MutableStateFlow<List<String>>(emptyList())
    val hotSearchWords: StateFlow<List<String>> = _hotSearchWords.asStateFlow()

    private val _versionResult = MutableStateFlow<VersionCheckResult?>(null)
    val versionResult: StateFlow<VersionCheckResult?> = _versionResult.asStateFlow()

    private val _versionChecking = MutableStateFlow(false)
    val versionChecking: StateFlow<Boolean> = _versionChecking.asStateFlow()

    private val _theaterSession = MutableStateFlow<TheaterSession?>(null)
    val theaterSession: StateFlow<TheaterSession?> = _theaterSession.asStateFlow()

    private val _lineModalOpen = MutableStateFlow(false)
    val lineModalOpen: StateFlow<Boolean> = _lineModalOpen.asStateFlow()

    private val _downloadsSheetOpen = MutableStateFlow(false)
    val downloadsSheetOpen: StateFlow<Boolean> = _downloadsSheetOpen.asStateFlow()

    private val _toastEvents = MutableSharedFlow<String>(extraBufferCapacity = 8)
    val toastEvents: SharedFlow<String> = _toastEvents.asSharedFlow()

    val currentLineLabel: StateFlow<String> = settings
        .map { s ->
            val all = s.syncedDirectLines.ifEmpty { PublishLinesClient.DEFAULT_SPEED_LINES } +
                s.syncedPermLines.ifEmpty { PublishLinesClient.DEFAULT_PERMANENT_DOMAINS } +
                s.customLines
            PublishLinesClient.findLineLabel(all, s.apiBaseUrl)
        }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), "主站")

    private val loadedDetailKeys = ConcurrentHashMap.newKeySet<String>()
    private val loadingDetailKeys = ConcurrentHashMap.newKeySet<String>()
    private var lastLoadedBase: String? = null

    private var homeLoadJob: Job? = null
    private var featuredRefreshJob: Job? = null
    private var rankingJob: Job? = null
    private var hotKeywordsJob: Job? = null
    private var channelJob: Job? = null
    private var tagJob: Job? = null
    private var topicJob: Job? = null
    private var searchJob: Job? = null
    private var lineTestJob: Job? = null
    private var lineSyncJob: Job? = null
    private val singleLineTestJobs = ConcurrentHashMap<String, Job>()

    init {
        // Observe raw DataStore flow so first network load waits for persisted apiBaseUrl
        viewModelScope.launch {
            container.settingsStore.settingsFlow
                .map { it.apiBaseUrl }
                .distinctUntilChanged()
                .collect { baseUrl ->
                    val baseChanged = lastLoadedBase != null && lastLoadedBase != baseUrl
                    lastLoadedBase = baseUrl
                    if (baseChanged) {
                        cancelBrowseAndSearchJobs()
                        container.apiClient.clearCache()
                        container.playbackRepository.clearAll()
                        loadedDetailKeys.clear()
                        loadingDetailKeys.clear()
                        _homeState.update { it.copy(rankingsCache = emptyMap()) }
                        reloadActiveSubViews(baseUrl)
                    }
                    loadHome(baseUrl, forceRefresh = baseChanged)
                    loadHotKeywords(baseUrl)
                    loadRanking(_homeBrowseState.value.selectedRankingTab, forceRefresh = baseChanged, baseUrl = baseUrl)
                }
        }

        // Sync download coordinator config & line selector lists with persisted settings
        viewModelScope.launch {
            container.settingsStore.settingsFlow.collect { s ->
                container.downloadCoordinator.updateSettings(s.apiBaseUrl, s.preferredQuality)
                _lineSelectorState.update { cur ->
                    cur.copy(
                        directLines = mergeLineStatus(
                            s.syncedDirectLines.ifEmpty { PublishLinesClient.DEFAULT_SPEED_LINES },
                            cur.directLines
                        ),
                        permLines = mergeLineStatus(
                            s.syncedPermLines.ifEmpty { PublishLinesClient.DEFAULT_PERMANENT_DOMAINS },
                            cur.permLines
                        ),
                        customLines = mergeLineStatus(s.customLines, cur.customLines)
                    )
                }
            }
        }

        // Recompute offline disk usage off the main thread when download list updates
        viewModelScope.launch {
            container.libraryRepository.downloadsFlow.collect {
                refreshOfflineCacheBytes()
            }
        }

        checkAppVersion(forceRefresh = false)
    }

    private fun mergeLineStatus(target: List<ServerLine>, existing: List<ServerLine>): List<ServerLine> {
        if (existing.isEmpty()) return target
        val statusByUrl = existing.associateBy { it.url.trimEnd('/').lowercase() }
        return target.map { line ->
            val prev = statusByUrl[line.url.trimEnd('/').lowercase()]
            if (prev != null && prev.status != "idle" && line.status == "idle") {
                line.copy(status = prev.status, latencyMs = prev.latencyMs, errorMessage = prev.errorMessage)
            } else line
        }
    }

    private fun cancelBrowseAndSearchJobs() {
        homeLoadJob?.cancel()
        featuredRefreshJob?.cancel()
        rankingJob?.cancel()
        hotKeywordsJob?.cancel()
        channelJob?.cancel()
        tagJob?.cancel()
        topicJob?.cancel()
        searchJob?.cancel()
    }

    private fun reloadActiveSubViews(baseUrl: String) {
        val browse = _homeBrowseState.value
        browse.selectedTopic?.let { fetchTopicPage(it, page = 1, append = false, baseUrl = baseUrl) }
        browse.selectedTag?.let {
            fetchTagList(it, sortMode = browse.tagSort, page = 1, append = false, baseUrl = baseUrl, forceRefresh = true)
        }
        if (browse.activeChannel != DramaCategory.ALL &&
            browse.activeChannel != DramaCategory.RANKINGS &&
            browse.activeChannel != DramaCategory.TOPICS
        ) {
            fetchChannelPage(browse.activeChannel, browse.channelSubFilter, page = 1, append = false, baseUrl = baseUrl, forceRefresh = true)
        }
        val query = _searchState.value.query.trim()
        if (query.isNotEmpty()) {
            triggerRemoteSearch(query, baseUrl = baseUrl, debounceMs = 0L)
        }
    }

    fun showToast(message: String) {
        _toastEvents.tryEmit(message)
    }

    fun openLineModal() {
        _lineModalOpen.value = true
        testAllLines(autoSelectFastest = false)
    }

    fun closeLineModal() {
        _lineModalOpen.value = false
    }

    fun openDownloadsSheet() {
        _downloadsSheetOpen.value = true
        refreshOfflineCacheBytes()
    }

    fun closeDownloadsSheet() {
        _downloadsSheetOpen.value = false
    }

    private fun refreshOfflineCacheBytes() {
        viewModelScope.launch {
            _offlineCacheBytes.value = container.downloadCoordinator.getOfflineCacheBytes()
        }
    }

    fun cacheEpisode(drama: Drama, episodeNumber: Int) {
        val s = settings.value
        container.downloadCoordinator.enqueueEpisode(drama, episodeNumber, s.apiBaseUrl, s.preferredQuality)
        showToast("已将《${drama.title}》第 $episodeNumber 集加入离线缓存")
    }

    fun cacheAllEpisodes(drama: Drama) {
        val s = settings.value
        container.downloadCoordinator.enqueueAllEpisodes(drama, s.apiBaseUrl, s.preferredQuality)
        showToast("已将《${drama.title}》全 ${drama.episodes.size} 集加入离线队列")
    }

    fun pauseDownload(id: String) = container.downloadCoordinator.pauseDownload(id)

    fun resumeDownload(id: String) {
        val s = settings.value
        container.downloadCoordinator.resumeDownload(id, s.apiBaseUrl, s.preferredQuality)
    }

    fun removeDownload(id: String) = container.downloadCoordinator.removeDownload(id)

    suspend fun exportDownloadForExternalPlayer(entity: DownloadEpisodeEntity): Result<ExportedVideoResult> {
        val result = container.downloadCoordinator.exportForExternalPlayer(entity)
        if (result.isSuccess) {
            refreshOfflineCacheBytes()
        }
        return result
    }

    fun loadHome(baseUrl: String = settings.value.apiBaseUrl, forceRefresh: Boolean = false) {
        homeLoadJob?.cancel()
        homeLoadJob = viewModelScope.launch {
            val isPullRefresh = !_homeState.value.loading && forceRefresh
            _homeState.update {
                it.copy(
                    loading = it.sections.latest.isEmpty() && !isPullRefresh,
                    refreshing = isPullRefresh,
                    errorMessage = null
                )
            }
            try {
                val (sections, allTopics, tags) = coroutineScope {
                    val sectionsDeferred = async {
                        container.catalogRepository.loadHomeSections(baseUrl, forceRefresh)
                    }
                    val topicsDeferred = async {
                        suspendRunCatching {
                            container.catalogRepository.fetchTopics(baseUrl, forceRefresh)
                        }.getOrDefault(emptyList())
                    }
                    val tagsDeferred = async {
                        suspendRunCatching {
                            container.catalogRepository.fetchOfficialTags(baseUrl)
                        }.getOrDefault(emptyList())
                    }
                    val loadedSections = sectionsDeferred.await()
                    val loadedTopics = topicsDeferred.await().ifEmpty { loadedSections.topics }
                    val loadedTags = tagsDeferred.await()
                    Triple(loadedSections, loadedTopics, loadedTags)
                }

                val allDramas = (sections.original + sections.featured + sections.latest + sections.hot)
                mergeDramasIntoStore(allDramas)

                _homeState.update {
                    it.copy(
                        loading = false,
                        refreshing = false,
                        errorMessage = null,
                        sections = sections,
                        allTopics = allTopics,
                        tagCategories = tags
                    )
                }
            } catch (ce: CancellationException) {
                throw ce
            } catch (e: Exception) {
                _homeState.update {
                    it.copy(
                        loading = false,
                        refreshing = false,
                        errorMessage = e.message ?: "网络加载受阻，可重试或切换线路"
                    )
                }
            }
        }
    }

    fun loadRanking(
        type: RankingType,
        forceRefresh: Boolean = false,
        baseUrl: String = settings.value.apiBaseUrl
    ) {
        if (!forceRefresh && _homeState.value.rankingsCache[type]?.isNotEmpty() == true) return
        rankingJob?.cancel()
        rankingJob = viewModelScope.launch {
            _homeState.update { it.copy(rankingsLoading = true) }
            val list = suspendRunCatching {
                container.catalogRepository.fetchRankings(baseUrl, type, 1, 20, forceRefresh)
            }.getOrDefault(emptyList())
            mergeDramasIntoStore(list)
            _homeState.update {
                it.copy(
                    rankingsLoading = false,
                    rankingsCache = it.rankingsCache + (type to list)
                )
            }
        }
    }

    fun refreshFeaturedDramas() {
        if (_homeState.value.isFeaturedRefreshing) return
        featuredRefreshJob?.cancel()
        featuredRefreshJob = viewModelScope.launch {
            _homeState.update { it.copy(isFeaturedRefreshing = true) }
            val currentIds = _homeState.value.sections.featured.take(6).map { it.id }.toSet()
            val fresh = suspendRunCatching {
                container.catalogRepository.fetchFreshFeaturedDramas(
                    baseUrl = settings.value.apiBaseUrl,
                    excludeIds = currentIds,
                    limit = 12
                )
            }.getOrDefault(emptyList())
            if (fresh.isNotEmpty()) {
                mergeDramasIntoStore(fresh)
                _homeState.update { cur ->
                    cur.copy(
                        isFeaturedRefreshing = false,
                        sections = cur.sections.copy(featured = fresh)
                    )
                }
            } else {
                _homeState.update { it.copy(isFeaturedRefreshing = false) }
                showToast("换一批失败，请检查网络或重试")
            }
        }
    }

    // ---- Home Channel / Tag / Topic Browse Actions ----

    fun selectHomeChannel(channel: DramaCategory, subFilter: String? = null) {
        val resolvedSub = subFilter ?: if (channel == DramaCategory.ORIGINAL) "all" else "hot"
        _homeBrowseState.update {
            it.copy(
                activeChannel = channel,
                channelSubFilter = resolvedSub,
                selectedTag = null,
                selectedTopic = null
            )
        }
        when (channel) {
            DramaCategory.ALL, DramaCategory.RANKINGS -> {
                loadRanking(_homeBrowseState.value.selectedRankingTab)
            }
            DramaCategory.TOPICS -> Unit
            else -> fetchChannelPage(
                channel = channel,
                subFilter = resolvedSub,
                page = 1,
                append = false,
                forceRefresh = resolvedSub == "random"
            )
        }
    }

    fun setChannelSubFilter(subFilter: String) {
        val current = _homeBrowseState.value
        val isRandomRefresh = subFilter == "random" && current.channelSubFilter == "random"
        if (current.channelSubFilter == subFilter && !isRandomRefresh) return
        _homeBrowseState.update { it.copy(channelSubFilter = subFilter) }
        if (current.activeChannel != DramaCategory.ALL &&
            current.activeChannel != DramaCategory.RANKINGS &&
            current.activeChannel != DramaCategory.TOPICS
        ) {
            fetchChannelPage(
                channel = current.activeChannel,
                subFilter = subFilter,
                page = 1,
                append = false,
                forceRefresh = subFilter == "random"
            )
        }
    }

    fun loadMoreChannel() {
        val cur = _homeBrowseState.value
        if (cur.isChannelLoading || cur.isChannelLoadingMore || !cur.channelHasMore) return
        fetchChannelPage(cur.activeChannel, cur.channelSubFilter, page = cur.channelPage + 1, append = true)
    }

    private fun fetchChannelPage(
        channel: DramaCategory,
        subFilter: String,
        page: Int,
        append: Boolean,
        baseUrl: String = settings.value.apiBaseUrl,
        forceRefresh: Boolean = false
    ) {
        if (!append) channelJob?.cancel()
        channelJob = viewModelScope.launch {
            _homeBrowseState.update {
                if (append) it.copy(isChannelLoadingMore = true)
                else it.copy(isChannelLoading = true, channelPage = 1)
            }
            val res = suspendRunCatching {
                container.catalogRepository.fetchChannelDramas(
                    baseUrl = baseUrl,
                    channel = channel,
                    page = page,
                    sortMode = subFilter,
                    subFilter = subFilter,
                    size = 24,
                    forceRefresh = forceRefresh
                )
            }.getOrNull()
            if (res != null) {
                mergeDramasIntoStore(res.dramas)
                _homeBrowseState.update { cur ->
                    val merged = if (append) {
                        (cur.channelDramas + res.dramas).distinctBy { it.id }
                    } else {
                        res.dramas
                    }
                    val addedCount = if (append) merged.size - cur.channelDramas.size else merged.size
                    val total = res.total.coerceAtLeast(merged.size)
                    cur.copy(
                        channelDramas = merged,
                        channelPage = page,
                        channelTotal = total,
                        channelHasMore = res.hasMore && addedCount > 0 && merged.size < total,
                        isChannelLoading = false,
                        isChannelLoadingMore = false
                    )
                }
            } else {
                _homeBrowseState.update { cur ->
                    if (append) cur.copy(isChannelLoadingMore = false)
                    else cur.copy(
                        channelDramas = emptyList(),
                        channelHasMore = false,
                        isChannelLoading = false
                    )
                }
            }
        }
    }

    fun selectRankingTab(type: RankingType) {
        _homeBrowseState.update { it.copy(selectedRankingTab = type) }
        loadRanking(type)
    }

    fun selectTag(tag: String?) {
        val prevTag = _homeBrowseState.value.selectedTag
        val effectiveSort = if (tag == null || prevTag == null) {
            CatalogRepository.TAG_SORT_DEFAULT
        } else {
            _homeBrowseState.value.tagSort
        }
        _homeBrowseState.update {
            it.copy(
                selectedTag = tag,
                tagSort = effectiveSort,
                selectedTopic = null,
                tagPage = 1,
                tagTotal = 0,
                tagHasMore = false
            )
        }
        if (tag != null) {
            fetchTagList(tag, sortMode = effectiveSort, page = 1, append = false)
        } else {
            tagJob?.cancel()
        }
    }

    fun setTagSort(sortMode: String) {
        val cur = _homeBrowseState.value
        val tag = cur.selectedTag ?: return
        val normalized = CatalogRepository.normalizeTagSort(sortMode)
        val isRandomRefresh = normalized == CatalogRepository.TAG_SORT_RANDOM && cur.tagSort == normalized
        if (cur.tagSort == normalized && !isRandomRefresh) return
        _homeBrowseState.update {
            it.copy(
                tagSort = normalized,
                tagPage = 1,
                tagHasMore = false
            )
        }
        fetchTagList(
            tag = tag,
            sortMode = normalized,
            page = 1,
            append = false,
            forceRefresh = normalized == CatalogRepository.TAG_SORT_RANDOM
        )
    }

    fun loadMoreTag() {
        val cur = _homeBrowseState.value
        val tag = cur.selectedTag ?: return
        if (cur.isTagLoading || cur.isTagLoadingMore || !cur.tagHasMore) return
        fetchTagList(tag, sortMode = cur.tagSort, page = cur.tagPage + 1, append = true)
    }

    private fun fetchTagList(
        tag: String,
        sortMode: String = _homeBrowseState.value.tagSort,
        page: Int = 1,
        append: Boolean = false,
        baseUrl: String = settings.value.apiBaseUrl,
        forceRefresh: Boolean = false
    ) {
        if (!append) tagJob?.cancel()
        tagJob = viewModelScope.launch {
            _homeBrowseState.update {
                if (append) it.copy(isTagLoadingMore = true)
                else it.copy(isTagLoading = true, tagPage = 1)
            }
            val res = suspendRunCatching {
                container.catalogRepository.fetchDramasByTag(
                    baseUrl = baseUrl,
                    tag = tag,
                    page = page,
                    size = 24,
                    sortMode = sortMode,
                    forceRefresh = forceRefresh
                )
            }.getOrNull()
            if (res != null) {
                if (res.dramas.isNotEmpty()) mergeDramasIntoStore(res.dramas)
                _homeBrowseState.update { cur ->
                    val merged = if (append) {
                        (cur.tagDramas + res.dramas).distinctBy { it.id }
                    } else {
                        res.dramas
                    }
                    val addedCount = if (append) merged.size - cur.tagDramas.size else merged.size
                    val total = (res.totalCount ?: merged.size).coerceAtLeast(merged.size)
                    cur.copy(
                        tagDramas = merged,
                        tagPage = page,
                        tagTotal = total,
                        tagHasMore = addedCount > 0 && merged.size < total,
                        isTagLoading = false,
                        isTagLoadingMore = false
                    )
                }
            } else {
                _homeBrowseState.update { cur ->
                    if (append) cur.copy(isTagLoadingMore = false)
                    else cur.copy(
                        tagDramas = emptyList(),
                        tagTotal = 0,
                        tagHasMore = false,
                        isTagLoading = false
                    )
                }
            }
        }
    }

    fun selectTopic(topic: Topic?) {
        _homeBrowseState.update { it.copy(selectedTopic = topic) }
        if (topic != null) {
            fetchTopicPage(topic, page = 1, append = false)
        } else {
            topicJob?.cancel()
        }
    }

    fun loadMoreTopic() {
        val cur = _homeBrowseState.value
        val topic = cur.selectedTopic ?: return
        if (cur.isTopicLoading || cur.isTopicLoadingMore || !cur.topicHasMore) return
        fetchTopicPage(topic, page = cur.topicPage + 1, append = true)
    }

    private fun fetchTopicPage(
        topic: Topic,
        page: Int,
        append: Boolean,
        baseUrl: String = settings.value.apiBaseUrl
    ) {
        if (!append) topicJob?.cancel()
        topicJob = viewModelScope.launch {
            _homeBrowseState.update {
                if (append) it.copy(isTopicLoadingMore = true)
                else it.copy(isTopicLoading = true, topicPage = 1)
            }
            val res = suspendRunCatching {
                container.catalogRepository.fetchTopicDetail(baseUrl, topic.slug ?: topic.id, page = page, size = 24)
            }.getOrNull()
            if (res != null) {
                if (res.dramas.isNotEmpty()) mergeDramasIntoStore(res.dramas)
                _homeBrowseState.update { cur ->
                    val merged = if (append) {
                        (cur.topicDramas + res.dramas).distinctBy { it.id }
                    } else {
                        res.dramas
                    }
                    cur.copy(
                        topicDramas = merged,
                        topicPage = page,
                        topicHasMore = res.hasMore,
                        isTopicLoading = false,
                        isTopicLoadingMore = false
                    )
                }
            } else {
                _homeBrowseState.update { cur ->
                    if (append) cur.copy(isTopicLoadingMore = false)
                    else cur.copy(topicDramas = emptyList(), topicHasMore = false, isTopicLoading = false)
                }
            }
        }
    }

    fun resetHomeBrowse() {
        channelJob?.cancel()
        tagJob?.cancel()
        topicJob?.cancel()
        _homeBrowseState.update {
            it.copy(
                activeChannel = DramaCategory.ALL,
                selectedTag = null,
                selectedTopic = null
            )
        }
    }

    // ---- Search Actions ----

    fun updateSearchQuery(query: String) {
        _searchState.update { it.copy(query = query) }
        val trimmed = query.trim()
        if (trimmed.isEmpty()) {
            searchJob?.cancel()
            _searchState.update { it.copy(remoteResults = emptyList(), isSearching = false) }
        } else {
            triggerRemoteSearch(trimmed, settings.value.apiBaseUrl, debounceMs = 260L)
        }
    }

    private fun triggerRemoteSearch(trimmed: String, baseUrl: String, debounceMs: Long) {
        searchJob?.cancel()
        searchJob = viewModelScope.launch {
            _searchState.update { it.copy(isSearching = true) }
            if (debounceMs > 0L) delay(debounceMs)
            val res = suspendRunCatching {
                container.catalogRepository.searchRemoteDramas(baseUrl, trimmed)
            }.getOrDefault(emptyList())
            if (res.isNotEmpty()) mergeDramasIntoStore(res)
            _searchState.update { it.copy(remoteResults = res, isSearching = false) }
        }
    }

    // ---- Line Selector Actions ----

    fun testAllLines(autoSelectFastest: Boolean) {
        if (_lineSelectorState.value.isTestingAll) return
        lineTestJob?.cancel()
        singleLineTestJobs.values.forEach { it.cancel() }
        singleLineTestJobs.clear()
        lineTestJob = viewModelScope.launch {
            _lineSelectorState.update { cur ->
                cur.copy(
                    isTestingAll = true,
                    directLines = cur.directLines.map { it.copy(status = "testing", errorMessage = null) },
                    permLines = cur.permLines.map { it.copy(status = "testing", errorMessage = null) },
                    customLines = cur.customLines.map { it.copy(status = "testing", errorMessage = null) }
                )
            }
            val snap = _lineSelectorState.value
            val (testedDirect, testedPerm, testedCustom) = coroutineScope {
                val d = async { container.publishLinesClient.testAllLines(snap.directLines) }
                val p = async { container.publishLinesClient.testAllLines(snap.permLines) }
                val c = async { container.publishLinesClient.testAllLines(snap.customLines) }
                Triple(d.await(), p.await(), c.await())
            }
            _lineSelectorState.update {
                it.copy(
                    directLines = testedDirect,
                    permLines = testedPerm,
                    customLines = testedCustom,
                    isTestingAll = false
                )
            }
            if (autoSelectFastest) {
                val fastest = (testedDirect + testedPerm + testedCustom)
                    .filter { it.status == "online" && it.latencyMs != null }
                    .minByOrNull { it.latencyMs!! }
                if (fastest != null) {
                    selectLine(fastest.url, fastest.name)
                    closeLineModal()
                } else {
                    showToast("测速完成，暂无在线节点")
                }
            }
        }
    }

    fun testSingleLine(line: ServerLine) {
        singleLineTestJobs.remove(line.id)?.cancel()
        updateLineInState(line.id) {
            it.copy(status = "testing", errorMessage = null)
        }
        val job = viewModelScope.launch {
            val res = container.publishLinesClient.testLineLatency(line.url)
            updateLineInState(line.id) { current ->
                if (res.ok) {
                    current.copy(latencyMs = res.latencyMs, status = "online", errorMessage = null)
                } else {
                    current.copy(latencyMs = null, status = "error", errorMessage = res.error)
                }
            }
        }
        singleLineTestJobs[line.id] = job
        job.invokeOnCompletion { singleLineTestJobs.remove(line.id, job) }
    }

    private fun updateLineInState(lineId: String, transform: (ServerLine) -> ServerLine) {
        _lineSelectorState.update { cur ->
            cur.copy(
                directLines = cur.directLines.map { if (it.id == lineId) transform(it) else it },
                permLines = cur.permLines.map { if (it.id == lineId) transform(it) else it },
                customLines = cur.customLines.map { if (it.id == lineId) transform(it) else it }
            )
        }
    }

    fun updatePublishPageUrl(rawUrl: String): Boolean {
        val trimmed = rawUrl.trim()
        if (!DramaMapper.isValidHttpUrl(trimmed)) {
            showToast("请输入 http:// 或 https:// 开头的发布页地址")
            return false
        }
        viewModelScope.launch {
            container.settingsStore.setPublishPageUrl(trimmed)
            syncPublishLines(customPublishUrl = trimmed)
        }
        return true
    }

    fun resetPublishPageUrl() {
        val defaultUrl = OfficialCatalogDefaults.PUBLISH_PAGE_URL
        viewModelScope.launch {
            container.settingsStore.setPublishPageUrl(defaultUrl)
            showToast("已恢复默认发布页地址")
            syncPublishLines(customPublishUrl = defaultUrl)
        }
    }

    fun syncPublishLines(customPublishUrl: String? = null) {
        if (_lineSelectorState.value.isSyncing && customPublishUrl == null) return
        lineSyncJob?.cancel()
        lineSyncJob = viewModelScope.launch {
            _lineSelectorState.update { it.copy(isSyncing = true) }
            val publishUrl = customPublishUrl ?: settings.value.publishPageUrl
            val synced = container.publishLinesClient.syncFromPublishPage(publishUrl)
            val (testedDirect, testedPerm) = coroutineScope {
                val d = async { container.publishLinesClient.testAllLines(synced.direct) }
                val p = async { container.publishLinesClient.testAllLines(synced.permanent) }
                d.await() to p.await()
            }
            container.settingsStore.saveSyncedLines(testedDirect, testedPerm)
            _lineSelectorState.update {
                it.copy(
                    directLines = testedDirect,
                    permLines = testedPerm,
                    isSyncing = false
                )
            }
            val hostLabel = synced.sourceUrl?.let { raw ->
                runCatching { java.net.URI(raw).host }.getOrNull()
            }
            val totalCount = testedDirect.size + testedPerm.size
            showToast(
                if (synced.fromRemote) {
                    if (!hostLabel.isNullOrBlank()) "已从 $hostLabel 同步 $totalCount 条线路"
                    else "已从发布页同步 $totalCount 条最新线路"
                } else {
                    "发布页同步失败，使用本地备用线路"
                }
            )
        }
    }

    fun addCustomLine(name: String, rawUrl: String): Boolean {
        if (!DramaMapper.isValidHttpUrl(rawUrl)) {
            showToast("请输入 http:// 或 https:// 开头地址")
            return false
        }
        val cleanUrl = DramaMapper.normalizeBaseUrl(rawUrl)
        val newLine = ServerLine(
            id = "custom-${System.currentTimeMillis()}",
            name = name.trim().ifBlank { "自定义片源" },
            url = cleanUrl,
            category = "custom",
            tag = "自建",
            isOfficial = false
        )
        val updated = listOf(newLine) + _lineSelectorState.value.customLines
        _lineSelectorState.update { it.copy(customLines = updated) }
        viewModelScope.launch {
            container.settingsStore.saveCustomLines(updated)
        }
        return true
    }

    fun removeCustomLine(lineId: String) {
        val updated = _lineSelectorState.value.customLines.filterNot { it.id == lineId }
        _lineSelectorState.update { it.copy(customLines = updated) }
        viewModelScope.launch {
            container.settingsStore.saveCustomLines(updated)
        }
    }

    private fun loadHotKeywords(baseUrl: String) {
        hotKeywordsJob?.cancel()
        hotKeywordsJob = viewModelScope.launch {
            _hotSearchWords.value = suspendRunCatching {
                container.catalogRepository.fetchHotSearchKeywords(baseUrl)
            }.getOrDefault(emptyList())
        }
    }

    fun mergeDramasIntoStore(dramas: List<Drama>) {
        if (dramas.isEmpty()) return
        val base = settings.value.apiBaseUrl
        _dramasById.update { existingMap ->
            val current = existingMap.toMutableMap()
            for (incoming in dramas) {
                val detailLoaded = loadedDetailKeys.contains("$base::${incoming.id}")
                val existing = current[incoming.id]
                current[incoming.id] = if (existing == null) {
                    incoming
                } else {
                    val keepExistingEpisodes = detailLoaded ||
                        (existing.episodes.size > incoming.episodes.size && existing.episodes.size > 1)
                    val poster = if (detailLoaded) existing.posterUrl.ifBlank { incoming.posterUrl }
                    else incoming.posterUrl.ifBlank { existing.posterUrl }
                    existing.copy(
                        title = incoming.title.ifBlank { existing.title },
                        tagline = incoming.tagline.ifBlank { existing.tagline },
                        category = incoming.category,
                        genres = incoming.genres.ifEmpty { existing.genres },
                        posterUrl = poster,
                        heroUrl = poster,
                        status = incoming.status,
                        totalEpisodes = if (keepExistingEpisodes) maxOf(existing.totalEpisodes, incoming.totalEpisodes)
                        else incoming.totalEpisodes,
                        updatedEpisodes = if (keepExistingEpisodes) maxOf(existing.updatedEpisodes, incoming.updatedEpisodes)
                        else incoming.updatedEpisodes,
                        heatScore = incoming.heatScore ?: existing.heatScore,
                        playCountLabel = incoming.playCountLabel ?: existing.playCountLabel,
                        rating = incoming.rating ?: existing.rating,
                        synopsis = if (detailLoaded && existing.synopsis.isNotBlank()) existing.synopsis
                        else incoming.synopsis.ifBlank { existing.synopsis },
                        episodes = if (keepExistingEpisodes) existing.episodes else incoming.episodes,
                        detailLoaded = detailLoaded || incoming.detailLoaded
                    )
                }
            }
            current
        }
        viewModelScope.launch {
            container.libraryRepository.refreshFollowedSnapshots(dramas)
        }
    }

    fun ensureDramaDetail(dramaId: String) {
        if (dramaId.isBlank()) return
        val base = settings.value.apiBaseUrl
        val key = "$base::$dramaId"
        if (loadedDetailKeys.contains(key) || !loadingDetailKeys.add(key)) return

        viewModelScope.launch {
            try {
                val detail = suspendRunCatching {
                    container.catalogRepository.fetchDramaDetail(base, dramaId)
                }.getOrNull()
                if (detail != null && settings.value.apiBaseUrl == base) {
                    loadedDetailKeys.add(key)
                    mergeDramasIntoStore(listOf(detail))
                    _theaterSession.update { session ->
                        if (session == null) return@update null
                        val updatedDrama = _dramasById.value[dramaId] ?: return@update session
                        session.copy(
                            queue = session.queue.map { if (it.id == dramaId) updatedDrama else it }
                        )
                    }
                }
            } finally {
                loadingDetailKeys.remove(key)
            }
        }
    }

    fun openTheater(drama: Drama, episodeNumber: Int? = null, startSeconds: Double? = null) {
        mergeDramasIntoStore(listOf(drama))
        val saved = watchHistory.value.firstOrNull { it.dramaId == drama.id }
        val targetEp = episodeNumber ?: saved?.episodeNumber ?: 1
        val targetSec = startSeconds ?: if (episodeNumber == null && saved != null) saved.progressSeconds else 0.0

        val baseList = _homeState.value.sections.latest
            .ifEmpty { _dramasById.value.values.toList() }
        val queue = if (baseList.any { it.id == drama.id }) {
            baseList.map { _dramasById.value[it.id] ?: it }
        } else {
            listOf(_dramasById.value[drama.id] ?: drama) + baseList
        }

        _theaterSession.value = TheaterSession(
            queue = queue,
            activeDramaId = drama.id,
            episodeNumber = targetEp.coerceAtLeast(1),
            resumeSeconds = targetSec.coerceAtLeast(0.0)
        )
        ensureDramaDetail(drama.id)
    }

    fun updateActiveTheaterPosition(dramaId: String, episodeNumber: Int) {
        _theaterSession.update { current ->
            current?.copy(
                activeDramaId = dramaId,
                episodeNumber = episodeNumber,
                resumeSeconds = 0.0
            )
        }
        ensureDramaDetail(dramaId)
    }

    fun exitTheater() {
        _theaterSession.value = null
    }

    fun toggleFollow(drama: Drama) {
        viewModelScope.launch {
            val added = container.libraryRepository.toggleFollow(drama)
            showToast(if (added) "已加入追剧" else "已取消追剧")
        }
    }

    fun toggleFollowById(dramaId: String) {
        val target = _dramasById.value[dramaId]
            ?: followedEntities.value.firstOrNull { it.dramaId == dramaId }?.let {
                DramaMapper.followedEntityToDrama(it)
            }
            ?: Drama(id = dramaId, title = "短剧 $dramaId")
        toggleFollow(target)
    }

    fun toggleLikeEpisode(dramaId: String, episodeNumber: Int) {
        viewModelScope.launch {
            val liked = container.libraryRepository.toggleLikeEpisode(dramaId, episodeNumber)
            showToast(if (liked) "已点赞本集" else "已取消点赞")
        }
    }

    fun recordProgress(drama: Drama, episodeNumber: Int, progressSec: Double, durationSec: Double) {
        viewModelScope.launch {
            container.libraryRepository.recordProgress(drama, episodeNumber, progressSec, durationSec)
        }
    }

    fun removeHistoryItem(dramaId: String) {
        viewModelScope.launch {
            container.libraryRepository.removeHistoryItem(dramaId)
        }
    }

    fun clearHistory() {
        viewModelScope.launch {
            container.libraryRepository.clearHistory()
            showToast("观看历史已清空")
        }
    }

    fun addSearchTerm(term: String) {
        viewModelScope.launch {
            container.libraryRepository.addSearchTerm(term)
        }
    }

    fun removeSearchTerm(term: String) {
        viewModelScope.launch {
            container.libraryRepository.removeSearchTerm(term)
        }
    }

    fun clearSearchHistory() {
        viewModelScope.launch {
            container.libraryRepository.clearSearchHistory()
        }
    }

    fun selectLine(url: String, label: String? = null) {
        viewModelScope.launch {
            container.settingsStore.setApiBaseUrl(url)
            label?.let { showToast("已切换至：$it") }
        }
    }

    fun setPreferredQuality(quality: QualityPreference) {
        viewModelScope.launch {
            container.settingsStore.setPreferredQuality(quality)
            showToast("默认画质已切换为 ${quality.label}")
        }
    }

    fun setPreferredSpeed(speed: Float) {
        viewModelScope.launch {
            container.settingsStore.setPreferredSpeed(speed)
        }
    }

    fun setThemeMode(mode: AppThemeMode) {
        viewModelScope.launch {
            container.settingsStore.setThemeMode(mode)
        }
    }

    fun setUseDynamicColor(enabled: Boolean) {
        viewModelScope.launch {
            container.settingsStore.setUseDynamicColor(enabled)
        }
    }

    suspend fun testAndApplyCustomUrl(rawUrl: String): ApiTestResult {
        val result = container.catalogRepository.testCustomApiEndpoint(rawUrl)
        if (result.ok) {
            container.settingsStore.setApiBaseUrl(rawUrl)
            showToast("已连接并切换至新片源")
        }
        return result
    }

    fun checkAppVersion(forceRefresh: Boolean) {
        viewModelScope.launch {
            _versionChecking.value = true
            val res = container.updateRepository.checkLatestVersion(
                currentVersion = BuildConfig.VERSION_NAME,
                forceRefresh = forceRefresh
            )
            _versionResult.value = res
            _versionChecking.value = false
            if (forceRefresh) {
                if (!res.ok) showToast(res.error ?: "检查更新失败")
                else if (res.hasUpdate) showToast("发现新版本 v${res.latestVersion}")
                else showToast("当前 v${BuildConfig.VERSION_NAME} 已是最新版本")
            }
        }
    }
}
