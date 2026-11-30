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
import com.huangguo.app.data.model.ApiTestResult
import com.huangguo.app.data.model.AppThemeMode
import com.huangguo.app.data.model.Drama
import com.huangguo.app.data.model.DramaCategory
import com.huangguo.app.data.model.HomeSections
import com.huangguo.app.data.model.OfficialTagCategory
import com.huangguo.app.data.model.QualityPreference
import com.huangguo.app.data.model.RankingType
import com.huangguo.app.data.model.ServerLine
import com.huangguo.app.data.model.Topic
import com.huangguo.app.data.model.VersionCheckResult
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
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
    val errorMessage: String? = null,
    val sections: HomeSections = HomeSections(),
    val allTopics: List<Topic> = emptyList(),
    val tagCategories: List<OfficialTagCategory> = emptyList(),
    val rankingsCache: Map<RankingType, List<Drama>> = emptyMap(),
    val rankingsLoading: Boolean = false
)

class AppViewModel(application: Application) : AndroidViewModel(application) {
    val container: AppContainer = (application as HuangguoApplication).container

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

    private val _dramasById = MutableStateFlow<Map<String, Drama>>(emptyMap())
    val dramasById: StateFlow<Map<String, Drama>> = _dramasById.asStateFlow()

    private val _homeState = MutableStateFlow(HomeUiState())
    val homeState: StateFlow<HomeUiState> = _homeState.asStateFlow()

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

    init {
        viewModelScope.launch {
            settings.map { it.apiBaseUrl }.collect { baseUrl ->
                val baseChanged = lastLoadedBase != null && lastLoadedBase != baseUrl
                lastLoadedBase = baseUrl
                if (baseChanged) {
                    container.apiClient.clearCache()
                    container.playbackRepository.clearAll()
                    loadedDetailKeys.clear()
                    loadingDetailKeys.clear()
                }
                loadHome(baseUrl, forceRefresh = baseChanged)
                loadHotKeywords(baseUrl)
            }
        }
        checkAppVersion(forceRefresh = false)
    }

    fun showToast(message: String) {
        _toastEvents.tryEmit(message)
    }

    fun openLineModal() {
        _lineModalOpen.value = true
    }

    fun closeLineModal() {
        _lineModalOpen.value = false
    }

    fun openDownloadsSheet() {
        _downloadsSheetOpen.value = true
    }

    fun closeDownloadsSheet() {
        _downloadsSheetOpen.value = false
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

    fun getOfflineCacheBytes(): Long = container.downloadCoordinator.getOfflineCacheBytes()

    fun loadHome(baseUrl: String = settings.value.apiBaseUrl, forceRefresh: Boolean = false) {
        viewModelScope.launch {
            val isPullRefresh = !_homeState.value.loading && forceRefresh
            _homeState.value = _homeState.value.copy(
                loading = _homeState.value.sections.latest.isEmpty() && !isPullRefresh,
                refreshing = isPullRefresh,
                errorMessage = null
            )
            try {
                val sections = container.catalogRepository.loadHomeSections(baseUrl, forceRefresh)
                val allTopics = container.catalogRepository.fetchTopics(baseUrl, forceRefresh)
                    .ifEmpty { sections.topics }
                val tags = container.catalogRepository.fetchOfficialTags(baseUrl)

                val allDramas = (sections.original + sections.featured + sections.latest + sections.hot)
                mergeDramasIntoStore(allDramas)

                _homeState.value = _homeState.value.copy(
                    loading = false,
                    refreshing = false,
                    errorMessage = null,
                    sections = sections,
                    allTopics = allTopics,
                    tagCategories = tags
                )
            } catch (e: Exception) {
                _homeState.value = _homeState.value.copy(
                    loading = false,
                    refreshing = false,
                    errorMessage = e.message ?: "网络加载受阻，可重试或切换线路"
                )
            }
        }
    }

    fun loadRanking(type: RankingType, forceRefresh: Boolean = false) {
        viewModelScope.launch {
            if (!forceRefresh && _homeState.value.rankingsCache[type]?.isNotEmpty() == true) return@launch
            _homeState.value = _homeState.value.copy(rankingsLoading = true)
            val list = runCatching {
                container.catalogRepository.fetchRankings(settings.value.apiBaseUrl, type, 1, 20, forceRefresh)
            }.getOrDefault(emptyList())
            mergeDramasIntoStore(list)
            _homeState.value = _homeState.value.copy(
                rankingsLoading = false,
                rankingsCache = _homeState.value.rankingsCache + (type to list)
            )
        }
    }

    private fun loadHotKeywords(baseUrl: String) {
        viewModelScope.launch {
            _hotSearchWords.value = container.catalogRepository.fetchHotSearchKeywords(baseUrl)
        }
    }

    fun mergeDramasIntoStore(dramas: List<Drama>) {
        if (dramas.isEmpty()) return
        val base = settings.value.apiBaseUrl
        val current = _dramasById.value.toMutableMap()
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
        _dramasById.value = current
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
                val detail = container.catalogRepository.fetchDramaDetail(base, dramaId)
                if (detail != null && settings.value.apiBaseUrl == base) {
                    loadedDetailKeys.add(key)
                    mergeDramasIntoStore(listOf(detail))
                    // Update active theater queue if playing this drama
                    _theaterSession.value?.let { session ->
                        val updatedDrama = _dramasById.value[dramaId]
                        if (updatedDrama != null) {
                            _theaterSession.value = session.copy(
                                queue = session.queue.map { if (it.id == dramaId) updatedDrama else it }
                            )
                        }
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
        _theaterSession.value?.let { current ->
            _theaterSession.value = current.copy(
                activeDramaId = dramaId,
                episodeNumber = episodeNumber,
                resumeSeconds = 0.0
            )
            ensureDramaDetail(dramaId)
        }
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
                container.libraryRepository.followedEntityToDrama(it)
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
