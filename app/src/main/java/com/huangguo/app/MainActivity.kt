package com.huangguo.app

import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.viewModels
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Bookmark
import androidx.compose.material.icons.rounded.Explore
import androidx.compose.material.icons.rounded.Person
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.core.splashscreen.SplashScreen.Companion.installSplashScreen
import com.huangguo.app.data.repository.LibraryRepository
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
            val settings by viewModel.settings.collectAsState()
            val theaterSession by viewModel.theaterSession.collectAsState()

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
    val settings by viewModel.settings.collectAsState()
    val homeState by viewModel.homeState.collectAsState()
    val dramasById by viewModel.dramasById.collectAsState()
    val followedEntities by viewModel.followedEntities.collectAsState()
    val watchHistory by viewModel.watchHistory.collectAsState()
    val searchHistory by viewModel.searchHistory.collectAsState()
    val hotKeywords by viewModel.hotSearchWords.collectAsState()
    val downloads by viewModel.downloadEntities.collectAsState()
    val likedKeys by viewModel.likedEpisodeKeys.collectAsState()
    val currentLineLabel by viewModel.currentLineLabel.collectAsState()
    val versionChecking by viewModel.versionChecking.collectAsState()
    val versionResult by viewModel.versionResult.collectAsState()
    val theaterSession by viewModel.theaterSession.collectAsState()
    val lineModalOpen by viewModel.lineModalOpen.collectAsState()
    val downloadsSheetOpen by viewModel.downloadsSheetOpen.collectAsState()

    var activeTab by remember { mutableStateOf(MainTab.HOME) }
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
                .padding(if (theaterSession == null) innerPadding else androidx.compose.foundation.layout.PaddingValues())
        ) {
            when (activeTab) {
                MainTab.HOME -> HomeScreen(
                    homeState = homeState,
                    apiBaseUrl = settings.apiBaseUrl,
                    currentLineLabel = currentLineLabel,
                    latestHistory = watchHistory.firstOrNull(),
                    dramasById = dramasById,
                    catalogRepository = viewModel.container.catalogRepository,
                    libraryRepository = viewModel.container.libraryRepository,
                    onRefresh = { viewModel.loadHome(forceRefresh = true) },
                    onLoadRanking = { viewModel.loadRanking(it) },
                    onMergeDramas = { viewModel.mergeDramasIntoStore(it) },
                    onPlayDrama = { drama, ep, sec -> viewModel.openTheater(drama, ep, sec) },
                    onOpenSearch = { activeTab = MainTab.SEARCH },
                    onOpenLineSelector = { viewModel.openLineModal() }
                )

                MainTab.FOLLOWING -> FollowingScreen(
                    followedEntities = followedEntities,
                    watchHistory = watchHistory,
                    dramasById = dramasById,
                    libraryRepository = viewModel.container.libraryRepository,
                    onEnsureDetail = { viewModel.ensureDramaDetail(it) },
                    onPlayDrama = { drama, ep, sec -> viewModel.openTheater(drama, ep, sec) },
                    onToggleFollow = { viewModel.toggleFollowById(it) },
                    onExploreHome = { activeTab = MainTab.HOME }
                )

                MainTab.SEARCH -> SearchScreen(
                    apiBaseUrl = settings.apiBaseUrl,
                    dramasById = dramasById,
                    searchHistory = searchHistory,
                    hotKeywords = hotKeywords,
                    catalogRepository = viewModel.container.catalogRepository,
                    onAddSearchTerm = { viewModel.addSearchTerm(it) },
                    onRemoveSearchTerm = { viewModel.removeSearchTerm(it) },
                    onClearSearchHistory = { viewModel.clearSearchHistory() },
                    onMergeDramas = { viewModel.mergeDramasIntoStore(it) },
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
                    libraryRepository = viewModel.container.libraryRepository,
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
                    okHttpClient = viewModel.container.okHttpClient,
                    playbackRepository = viewModel.container.playbackRepository,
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
            settings = settings,
            publishLinesClient = viewModel.container.publishLinesClient,
            settingsStore = viewModel.container.settingsStore,
            onSelectLine = { url, name -> viewModel.selectLine(url, name) },
            onNotify = { viewModel.showToast(it) },
            onDismiss = { viewModel.closeLineModal() }
        )
    }

    if (downloadsSheetOpen) {
        OfflineDownloadsSheet(
            downloads = downloads,
            occupiedBytes = remember(downloads) { viewModel.getOfflineCacheBytes() },
            dramasById = dramasById,
            onPlayOffline = { drama, epNum -> viewModel.openTheater(drama, epNum, 0.0) },
            onPause = { viewModel.pauseDownload(it) },
            onResume = { viewModel.resumeDownload(it) },
            onDelete = { viewModel.removeDownload(it) },
            onDismiss = { viewModel.closeDownloadsSheet() }
        )
    }
}
