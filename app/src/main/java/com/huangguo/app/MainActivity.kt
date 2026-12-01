package com.huangguo.app

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.viewModels
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Bookmark
import androidx.compose.material.icons.rounded.Explore
import androidx.compose.material.icons.rounded.Person
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material3.Icon
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.core.splashscreen.SplashScreen.Companion.installSplashScreen
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.huangguo.app.player.ui.PlayerScreen
import com.huangguo.app.ui.components.LineSelectorSheet
import com.huangguo.app.ui.screens.FollowingScreen
import com.huangguo.app.ui.screens.HomeScreen
import com.huangguo.app.ui.screens.OfflineDownloadsSheet
import com.huangguo.app.ui.screens.ProfileScreen
import com.huangguo.app.ui.screens.SearchScreen
import com.huangguo.app.ui.state.AppViewModel
import com.huangguo.app.ui.state.MainTab
import com.huangguo.app.ui.theme.HuangguoTheme

class MainActivity : ComponentActivity() {
    private val viewModel: AppViewModel by viewModels()

    override fun onCreate(savedInstanceState: Bundle?) {
        installSplashScreen()
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()

        setContent {
            val settings by viewModel.settings.collectAsStateWithLifecycle()
            val theaterSession by viewModel.theaterSession.collectAsStateWithLifecycle()

            HuangguoTheme(
                themeMode = settings.themeMode,
                useDynamicColor = settings.useDynamicColor,
                forceCinemaDark = theaterSession != null
            ) {
                HuangguoAppShell(
                    viewModel = viewModel,
                    onExitApp = { finish() }
                )
            }
        }
    }
}

@Composable
private fun HuangguoAppShell(
    viewModel: AppViewModel,
    onExitApp: () -> Unit
) {
    val settings by viewModel.settings.collectAsStateWithLifecycle()
    val homeState by viewModel.homeState.collectAsStateWithLifecycle()
    val homeBrowseState by viewModel.homeBrowseState.collectAsStateWithLifecycle()
    val searchState by viewModel.searchState.collectAsStateWithLifecycle()
    val lineSelectorState by viewModel.lineSelectorState.collectAsStateWithLifecycle()
    val dramasById by viewModel.dramasById.collectAsStateWithLifecycle()
    val followedEntities by viewModel.followedEntities.collectAsStateWithLifecycle()
    val watchHistory by viewModel.watchHistory.collectAsStateWithLifecycle()
    val searchHistory by viewModel.searchHistory.collectAsStateWithLifecycle()
    val hotKeywords by viewModel.hotSearchWords.collectAsStateWithLifecycle()
    val downloads by viewModel.downloadEntities.collectAsStateWithLifecycle()
    val offlineCacheBytes by viewModel.offlineCacheBytes.collectAsStateWithLifecycle()
    val likedKeys by viewModel.likedEpisodeKeys.collectAsStateWithLifecycle()
    val currentLineLabel by viewModel.currentLineLabel.collectAsStateWithLifecycle()
    val versionChecking by viewModel.versionChecking.collectAsStateWithLifecycle()
    val versionResult by viewModel.versionResult.collectAsStateWithLifecycle()
    val theaterSession by viewModel.theaterSession.collectAsStateWithLifecycle()
    val lineModalOpen by viewModel.lineModalOpen.collectAsStateWithLifecycle()
    val downloadsSheetOpen by viewModel.downloadsSheetOpen.collectAsStateWithLifecycle()

    var activeTab by rememberSaveable { mutableStateOf(MainTab.HOME) }
    var lastBackPressMs by remember { mutableLongStateOf(0L) }
    val snackbarHostState = remember { SnackbarHostState() }

    LaunchedEffect(Unit) {
        viewModel.toastEvents.collect { msg ->
            snackbarHostState.currentSnackbarData?.dismiss()
            snackbarHostState.showSnackbar(msg)
        }
    }

    // Standard back navigation: non-home tabs return to Home; Home double-press exits
    BackHandler(enabled = theaterSession == null && !lineModalOpen && !downloadsSheetOpen) {
        if (activeTab != MainTab.HOME) {
            activeTab = MainTab.HOME
        } else {
            val now = System.currentTimeMillis()
            if (now - lastBackPressMs < 2000L) {
                onExitApp()
            } else {
                lastBackPressMs = now
                viewModel.showToast("再按一次退出应用")
            }
        }
    }

    Scaffold(
        snackbarHost = { SnackbarHost(hostState = snackbarHostState) },
        bottomBar = {
            if (theaterSession == null) {
                NavigationBar {
                    val items = listOf(
                        MainTab.HOME to Icons.Rounded.Explore,
                        MainTab.FOLLOWING to Icons.Rounded.Bookmark,
                        MainTab.SEARCH to Icons.Rounded.Search,
                        MainTab.PROFILE to Icons.Rounded.Person
                    )
                    items.forEach { (tab, icon) ->
                        NavigationBarItem(
                            selected = activeTab == tab,
                            onClick = { activeTab = tab },
                            icon = { Icon(icon, contentDescription = tab.label) },
                            label = { Text(tab.label) }
                        )
                    }
                }
            }
        }
    ) { innerPadding ->
        Box(
            modifier = Modifier
                .fillMaxSize()
                .padding(if (theaterSession == null) innerPadding else PaddingValues())
        ) {
            when (activeTab) {
                MainTab.HOME -> HomeScreen(
                    homeState = homeState,
                    browseState = homeBrowseState,
                    currentLineLabel = currentLineLabel,
                    latestHistory = watchHistory.firstOrNull(),
                    dramasById = dramasById,
                    onRefresh = { viewModel.loadHome(forceRefresh = true) },
                    onRefreshFeatured = { viewModel.refreshFeaturedDramas() },
                    onSelectChannel = { ch, sub -> viewModel.selectHomeChannel(ch, sub) },
                    onSelectSubFilter = { viewModel.setChannelSubFilter(it) },
                    onLoadMoreChannel = { viewModel.loadMoreChannel() },
                    onSelectRankingTab = { viewModel.selectRankingTab(it) },
                    onSelectTag = { viewModel.selectTag(it) },
                    onSelectTagSort = { viewModel.setTagSort(it) },
                    onLoadMoreTag = { viewModel.loadMoreTag() },
                    onSelectTopic = { viewModel.selectTopic(it) },
                    onLoadMoreTopic = { viewModel.loadMoreTopic() },
                    onResetBrowse = { viewModel.resetHomeBrowse() },
                    onPlayDrama = { drama, ep, sec -> viewModel.openTheater(drama, ep, sec) },
                    onOpenSearch = { activeTab = MainTab.SEARCH },
                    onOpenLineSelector = { viewModel.openLineModal() }
                )

                MainTab.FOLLOWING -> FollowingScreen(
                    followedEntities = followedEntities,
                    watchHistory = watchHistory,
                    dramasById = dramasById,
                    onEnsureDetail = { viewModel.ensureDramaDetail(it) },
                    onPlayDrama = { drama, ep, sec -> viewModel.openTheater(drama, ep, sec) },
                    onToggleFollow = { viewModel.toggleFollowById(it) },
                    onExploreHome = { activeTab = MainTab.HOME }
                )

                MainTab.SEARCH -> SearchScreen(
                    searchState = searchState,
                    dramasById = dramasById,
                    searchHistory = searchHistory,
                    hotKeywords = hotKeywords,
                    onQueryChange = { viewModel.updateSearchQuery(it) },
                    onAddSearchTerm = { viewModel.addSearchTerm(it) },
                    onRemoveSearchTerm = { viewModel.removeSearchTerm(it) },
                    onClearSearchHistory = { viewModel.clearSearchHistory() },
                    onPlayDrama = { drama -> viewModel.openTheater(drama) }
                )

                MainTab.PROFILE -> ProfileScreen(
                    settings = settings,
                    currentLineLabel = currentLineLabel,
                    watchHistory = watchHistory,
                    downloads = downloads,
                    dramasById = dramasById,
                    versionChecking = versionChecking,
                    versionResult = versionResult,
                    onEnsureDetail = { viewModel.ensureDramaDetail(it) },
                    onPlayDrama = { drama, ep, sec -> viewModel.openTheater(drama, ep, sec) },
                    onRemoveHistory = { viewModel.removeHistoryItem(it) },
                    onClearHistory = { viewModel.clearHistory() },
                    onOpenDownloadsSheet = { viewModel.openDownloadsSheet() },
                    onOpenLineSelector = { viewModel.openLineModal() },
                    onSelectQuality = { viewModel.setPreferredQuality(it) },
                    onSelectSpeed = { viewModel.setPreferredSpeed(it) },
                    onSelectTheme = { viewModel.setThemeMode(it) },
                    onToggleDynamicColor = { viewModel.setUseDynamicColor(it) },
                    onTestAndApplyUrl = { viewModel.testAndApplyCustomUrl(it) },
                    onCheckVersion = { viewModel.checkAppVersion(it) }
                )
            }

            // Fullscreen Pure-Native VerticalPager Media3 Player
            theaterSession?.let { session ->
                val followedIds = remember(followedEntities) { followedEntities.map { it.dramaId }.toSet() }
                val downloadStatusMap = remember(downloads) { downloads.associate { it.id to it.status } }
                PlayerScreen(
                    queue = session.queue,
                    activeDramaId = session.activeDramaId,
                    initialEpisodeNumber = session.episodeNumber,
                    initialTimeSeconds = session.resumeSeconds,
                    apiBaseUrl = settings.apiBaseUrl,
                    currentLineLabel = currentLineLabel,
                    preferredQuality = settings.preferredQuality,
                    preferredSpeed = settings.preferredSpeed,
                    followedIds = followedIds,
                    likedEpisodeKeys = likedKeys,
                    downloadedEpisodesMap = downloadStatusMap,
                    okHttpClient = viewModel.playerOkHttpClient,
                    playbackRepository = viewModel.playbackRepository,
                    onPositionChanged = { dramaId, epNum ->
                        viewModel.updateActiveTheaterPosition(dramaId, epNum)
                    },
                    onRecordProgress = { drama, epNum, sec, duration ->
                        viewModel.recordProgress(drama, epNum, sec, duration)
                    },
                    onToggleFollow = { viewModel.toggleFollow(it) },
                    onToggleLike = { dramaId, epNum -> viewModel.toggleLikeEpisode(dramaId, epNum) },
                    onChangeQuality = { viewModel.setPreferredQuality(it) },
                    onChangeSpeed = { viewModel.setPreferredSpeed(it) },
                    onOpenLineSelector = { viewModel.openLineModal() },
                    onCacheEpisode = { drama, epNum -> viewModel.cacheEpisode(drama, epNum) },
                    onCacheAll = { drama -> viewModel.cacheAllEpisodes(drama) },
                    onNotify = { viewModel.showToast(it) },
                    onExit = { viewModel.exitTheater() }
                )
            }
        }
    }

    if (lineModalOpen) {
        LineSelectorSheet(
            currentApiBaseUrl = settings.apiBaseUrl,
            publishPageUrl = settings.publishPageUrl,
            lineState = lineSelectorState,
            onSyncPublishLines = { viewModel.syncPublishLines() },
            onUpdatePublishPageUrl = { viewModel.updatePublishPageUrl(it) },
            onResetPublishPageUrl = { viewModel.resetPublishPageUrl() },
            onTestAndSelectFastest = { viewModel.testAllLines(autoSelectFastest = true) },
            onTestSingleLine = { viewModel.testSingleLine(it) },
            onAddCustomLine = { name, url -> viewModel.addCustomLine(name, url) },
            onRemoveCustomLine = { viewModel.removeCustomLine(it) },
            onSelectLine = { url, name -> viewModel.selectLine(url, name) },
            onDismiss = { viewModel.closeLineModal() }
        )
    }

    if (downloadsSheetOpen) {
        OfflineDownloadsSheet(
            downloads = downloads,
            occupiedBytes = offlineCacheBytes,
            dramasById = dramasById,
            onPlayOffline = { drama, epNum -> viewModel.openTheater(drama, epNum, 0.0) },
            onExportForExternalPlayer = { entity -> viewModel.exportDownloadForExternalPlayer(entity) },
            onNotify = { viewModel.showToast(it) },
            onPause = { viewModel.pauseDownload(it) },
            onResume = { viewModel.resumeDownload(it) },
            onDelete = { viewModel.removeDownload(it) },
            onDismiss = { viewModel.closeDownloadsSheet() }
        )
    }
}
