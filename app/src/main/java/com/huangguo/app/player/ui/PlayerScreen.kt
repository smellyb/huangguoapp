package com.huangguo.app.player.ui

import android.app.Activity
import android.content.Context
import android.content.pm.ActivityInfo
import android.media.AudioManager
import android.view.WindowManager
import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.pager.VerticalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.automirrored.rounded.PlaylistPlay
import androidx.compose.material.icons.rounded.Bookmark
import androidx.compose.material.icons.rounded.BookmarkBorder
import androidx.compose.material.icons.rounded.Download
import androidx.compose.material.icons.rounded.Favorite
import androidx.compose.material.icons.rounded.FavoriteBorder
import androidx.compose.material.icons.rounded.MoreVert
import androidx.compose.material.icons.rounded.Pause
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.ScreenRotation
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableDoubleStateOf
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.media3.ui.PlayerView
import com.huangguo.app.data.model.Drama
import com.huangguo.app.data.model.Episode
import com.huangguo.app.data.model.FitMode
import com.huangguo.app.data.model.QualityPreference
import com.huangguo.app.data.repository.PlaybackRepository
import com.huangguo.app.player.driver.PlayerController
import com.huangguo.app.ui.theme.tabular
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.launch
import okhttp3.OkHttpClient

private sealed interface PagerEpisodeSlot {
    val drama: Drama
    val episode: Episode
    data class EpisodeItem(override val drama: Drama, override val episode: Episode) : PagerEpisodeSlot
}

@Composable
fun PlayerScreen(
    queue: List<Drama>,
    activeDramaId: String,
    initialEpisodeNumber: Int,
    initialTimeSeconds: Double,
    apiBaseUrl: String,
    currentLineLabel: String,
    preferredQuality: QualityPreference,
    preferredSpeed: Float,
    followedIds: Set<String>,
    likedEpisodeKeys: Set<String>,
    downloadedEpisodesMap: Map<String, Int>, // "$dramaId:$ep" -> DownloadStatus
    okHttpClient: OkHttpClient,
    playbackRepository: PlaybackRepository,
    onPositionChanged: (dramaId: String, episodeNumber: Int) -> Unit,
    onRecordProgress: (drama: Drama, episodeNum: Int, sec: Double, duration: Double) -> Unit,
    onToggleFollow: (Drama) -> Unit,
    onToggleLike: (dramaId: String, episodeNumber: Int) -> Unit,
    onChangeQuality: (QualityPreference) -> Unit,
    onChangeSpeed: (Float) -> Unit,
    onOpenLineSelector: () -> Unit,
    onCacheEpisode: (Drama, Int) -> Unit,
    onCacheAll: (Drama) -> Unit,
    onNotify: (String) -> Unit,
    onExit: () -> Unit
) {
    val context = LocalContext.current
    val activity = context as? Activity
    val view = LocalView.current
    val lifecycleOwner = LocalLifecycleOwner.current
    val scope = rememberCoroutineScope()

    val currentDrama = remember(queue, activeDramaId) {
        queue.firstOrNull { it.id == activeDramaId } ?: queue.first()
    }
    val nextDrama = remember(queue, currentDrama.id) {
        val idx = queue.indexOfFirst { it.id == currentDrama.id }
        if (idx >= 0 && idx + 1 < queue.size) queue[idx + 1] else null
    }

    val slots = remember(currentDrama, nextDrama) {
        buildList {
            currentDrama.episodes.forEach { add(PagerEpisodeSlot.EpisodeItem(currentDrama, it)) }
            nextDrama?.let { nd ->
                nd.episodes.firstOrNull()?.let { add(PagerEpisodeSlot.EpisodeItem(nd, it)) }
            }
        }
    }

    val initialPageIndex = remember(currentDrama.id, initialEpisodeNumber, slots.size) {
        slots.indexOfFirst {
            it.drama.id == currentDrama.id && it.episode.number == initialEpisodeNumber
        }.coerceAtLeast(0)
    }

    val pagerState = rememberPagerState(
        initialPage = initialPageIndex,
        pageCount = { slots.size.coerceAtLeast(1) }
    )

    var controlsVisible by remember { mutableStateOf(true) }
    var interactionNonce by remember { mutableIntStateOf(0) }
    var isLandscape by remember { mutableStateOf(false) }
    var showEpisodeSheet by remember { mutableStateOf(false) }
    var showMoreSheet by remember { mutableStateOf(false) }
    var speedBoostActive by remember { mutableStateOf(false) }
    var fitMode by remember { mutableStateOf(FitMode.AUTO) }

    // Seek & Brightness / Volume HUD state
    var isSeekingGesture by remember { mutableStateOf(false) }
    var seekTargetSec by remember { mutableDoubleStateOf(0.0) }
    var seekDeltaSec by remember { mutableDoubleStateOf(0.0) }

    var activeAdjustHud by remember { mutableStateOf<Pair<Boolean, Float>?>(null) } // isBrightness to fraction
    var containerWidthPx by remember { mutableFloatStateOf(1080f) }
    var containerHeightPx by remember { mutableFloatStateOf(1920f) }
    var scrubbingFraction by remember { mutableStateOf<Float?>(null) }
    var lastStartedKey by remember { mutableStateOf<String?>(null) }
    var appliedInitialJump by remember(activeDramaId, initialEpisodeNumber) {
        mutableStateOf(
            slots.getOrNull(initialPageIndex)?.let {
                it.drama.id == activeDramaId && it.episode.number == initialEpisodeNumber
            } == true
        )
    }

    val latestSlots by rememberUpdatedState(slots)
    val latestOnRecordProgress by rememberUpdatedState(onRecordProgress)
    val latestOnPositionChanged by rememberUpdatedState(onPositionChanged)
    val latestOnNotify by rememberUpdatedState(onNotify)
    val latestOnToggleLike by rememberUpdatedState(onToggleLike)
    val latestPreferredSpeed by rememberUpdatedState(preferredSpeed)
    val latestApiBaseUrl by rememberUpdatedState(apiBaseUrl)
    val latestPreferredQuality by rememberUpdatedState(preferredQuality)
    val latestFitMode by rememberUpdatedState(fitMode)

    val controller = remember {
        PlayerController(
            context = context,
            okHttpClient = okHttpClient,
            playbackRepository = playbackRepository,
            scope = scope,
            onRecordProgress = { drama, ep, sec, dur ->
                latestOnRecordProgress(drama, ep, sec, dur)
            },
            onAutoAdvanceEpisode = {
                scope.launch {
                    val nextPage = pagerState.currentPage + 1
                    if (nextPage < latestSlots.size) {
                        pagerState.animateScrollToPage(nextPage)
                    } else {
                        latestOnNotify("已全部播放完毕")
                    }
                }
            }
        )
    }

    val playerState by controller.uiState.collectAsStateWithLifecycle()
    val latestPlayerState by rememberUpdatedState(playerState)

    LaunchedEffect(Unit) {
        controller.notices.collect { latestOnNotify(it) }
    }

    // If drama detail loaded after opening at episode > 1, jump cleanly to the intended episode
    LaunchedEffect(slots, activeDramaId, initialEpisodeNumber) {
        if (!appliedInitialJump) {
            val targetIdx = slots.indexOfFirst {
                it.drama.id == activeDramaId && it.episode.number == initialEpisodeNumber
            }
            if (targetIdx >= 0) {
                appliedInitialJump = true
                if (pagerState.currentPage != targetIdx) {
                    pagerState.scrollToPage(targetIdx)
                }
            }
        }
    }

    // Immersive landscape orientation & system bars management
    DisposableEffect(isLandscape) {
        activity?.let { act ->
            act.window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
            act.requestedOrientation = if (isLandscape) {
                ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
            } else {
                ActivityInfo.SCREEN_ORIENTATION_PORTRAIT
            }
            val insetsController = WindowCompat.getInsetsController(act.window, view)
            insetsController.systemBarsBehavior =
                WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
            if (isLandscape) {
                insetsController.hide(WindowInsetsCompat.Type.systemBars())
            } else {
                insetsController.show(WindowInsetsCompat.Type.systemBars())
            }
        }
        onDispose { }
    }

    // Lifecycle background pause + guaranteed portrait/system bar restore on exit
    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            when (event) {
                Lifecycle.Event.ON_PAUSE -> controller.onHostPause()
                Lifecycle.Event.ON_RESUME -> controller.onHostResume()
                else -> Unit
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose {
            lifecycleOwner.lifecycle.removeObserver(observer)
            controller.shutdown()
            controller.pool.releaseAll()
            activity?.let { act ->
                act.window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
                act.requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_PORTRAIT
                WindowCompat.getInsetsController(act.window, view)
                    .show(WindowInsetsCompat.Type.systemBars())
            }
        }
    }

    // Sync settled VerticalPager page to PlayerController without restarting on detail refresh
    LaunchedEffect(pagerState) {
        snapshotFlow { pagerState.settledPage }
            .distinctUntilChanged()
            .collect { pageIdx ->
                val curSlots = latestSlots
                val item = curSlots.getOrNull(pageIdx) ?: return@collect
                val epKey = "${item.drama.id}:${item.episode.number}"
                val nextSlot = curSlots.getOrNull(pageIdx + 1)
                if (epKey == lastStartedKey) {
                    controller.updateSessionConfig(
                        baseUrl = latestApiBaseUrl,
                        quality = latestPreferredQuality,
                        nextPair = nextSlot?.let { it.drama to it.episode.number }
                    )
                    return@collect
                }
                val isInitialResumeTarget =
                    item.drama.id == activeDramaId && item.episode.number == initialEpisodeNumber && lastStartedKey == null
                val resumeSec = if (isInitialResumeTarget) initialTimeSeconds else 0.0
                lastStartedKey = epKey
                scrubbingFraction = null
                latestOnPositionChanged(item.drama.id, item.episode.number)
                controller.startEpisode(
                    baseUrl = latestApiBaseUrl,
                    drama = item.drama,
                    episodeNumber = item.episode.number,
                    initialTimeSeconds = resumeSec,
                    quality = latestPreferredQuality,
                    speed = latestPreferredSpeed,
                    fitMode = latestFitMode,
                    nextPair = nextSlot?.let { it.drama to it.episode.number }
                )
            }
    }

    // Refresh ticket if API line, preferred quality, or next episode slot changes mid-playback
    LaunchedEffect(apiBaseUrl, preferredQuality, slots) {
        val pageIdx = pagerState.settledPage
        val activeSlot = slots.getOrNull(pageIdx)
        val nextSlot = slots.getOrNull(pageIdx + 1)
        if (activeSlot != null && lastStartedKey == "${activeSlot.drama.id}:${activeSlot.episode.number}") {
            controller.updateSessionConfig(
                baseUrl = apiBaseUrl,
                quality = preferredQuality,
                nextPair = nextSlot?.let { it.drama to it.episode.number }
            )
        }
    }

    // Sync HUD auto-hide after 2.6 seconds of inactivity (plan requirement)
    LaunchedEffect(controlsVisible, playerState.isPlaying, isLandscape, interactionNonce, showEpisodeSheet, showMoreSheet, playerState.error) {
        if (controlsVisible && playerState.isPlaying && !showEpisodeSheet && !showMoreSheet && playerState.error == null) {
            delay(2_600L)
            controlsVisible = false
        }
    }

    // In landscape mode keep system bars synced with controls visibility
    LaunchedEffect(controlsVisible, isLandscape) {
        activity?.let { act ->
            val ctrl = WindowCompat.getInsetsController(act.window, view)
            if (isLandscape) {
                if (controlsVisible) ctrl.show(WindowInsetsCompat.Type.systemBars())
                else ctrl.hide(WindowInsetsCompat.Type.systemBars())
            }
        }
    }

    BackHandler {
        when {
            showEpisodeSheet -> showEpisodeSheet = false
            showMoreSheet -> showMoreSheet = false
            isLandscape -> isLandscape = false
            else -> onExit()
        }
    }

    val currentSlot = slots.getOrNull(pagerState.currentPage) ?: slots.first()
    val shownDrama = currentSlot.drama
    val shownEpisode = currentSlot.episode
    val isFollowed = shownDrama.id in followedIds
    val isLiked = "${shownDrama.id}:${shownEpisode.number}" in likedEpisodeKeys

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(Color.Black)
            .onSizeChanged { size ->
                containerWidthPx = size.width.toFloat().coerceAtLeast(1f)
                containerHeightPx = size.height.toFloat().coerceAtLeast(1f)
            }
    ) {
        // Pure-native VerticalPager for friction-free portrait episode switching (disabled in landscape)
        VerticalPager(
            state = pagerState,
            userScrollEnabled = !isLandscape && playerState.error == null,
            modifier = Modifier.fillMaxSize()
        ) { pageIndex ->
            val isCurrentPage = pageIndex == pagerState.settledPage
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .background(Color.Black)
            ) {
                AndroidView(
                    factory = { ctx ->
                        (android.view.LayoutInflater.from(ctx)
                            .inflate(com.huangguo.app.R.layout.view_player_texture, null, false) as PlayerView)
                            .apply {
                                useController = false
                            }
                    },
                    update = { pv ->
                        if (isCurrentPage) {
                            controller.pool.attachPlayerView(
                                view = pv,
                                fitMode = fitMode,
                                videoWidth = playerState.videoWidth,
                                videoHeight = playerState.videoHeight
                            )
                        } else {
                            controller.pool.detachPlayerView(pv)
                        }
                    },
                    onRelease = { pv ->
                        controller.pool.detachPlayerView(pv)
                    },
                    modifier = Modifier.fillMaxSize()
                )
            }
        }

        // Unified Gesture Surface (Strictly prevents VerticalPager / Brightness Y-axis collision!)
        val audioManager = remember { context.getSystemService(Context.AUDIO_SERVICE) as? AudioManager }
        Box(
            modifier = Modifier
                .fillMaxSize()
                .pointerInput(shownDrama.id, shownEpisode.number) {
                    detectTapGestures(
                        onTap = {
                            controlsVisible = !controlsVisible
                            interactionNonce++
                        },
                        onDoubleTap = {
                            controller.pool.triggerHaptic("medium")
                            latestOnToggleLike(shownDrama.id, shownEpisode.number)
                            interactionNonce++
                        },
                        onLongPress = {
                            controller.pool.triggerHaptic("selection")
                            speedBoostActive = true
                            controller.setPlaybackRate(2.0f)
                        },
                        onPress = {
                            try {
                                tryAwaitRelease()
                            } finally {
                                if (speedBoostActive) {
                                    speedBoostActive = false
                                    controller.setPlaybackRate(latestPreferredSpeed)
                                }
                            }
                        }
                    )
                }
                .pointerInput(Unit) {
                    var startSec = 0.0
                    var accumDx = 0f
                    detectHorizontalDragGestures(
                        onDragStart = {
                            startSec = latestPlayerState.currentTimeSeconds
                            accumDx = 0f
                            isSeekingGesture = true
                            seekTargetSec = startSec
                            seekDeltaSec = 0.0
                        },
                        onHorizontalDrag = { _, dragAmount ->
                            accumDx += dragAmount
                            val delta = (accumDx / containerWidthPx) * 90.0
                            val maxDur = latestPlayerState.durationSeconds.coerceAtLeast(1.0)
                            val target = (startSec + delta).coerceIn(0.0, maxDur)
                            seekTargetSec = target
                            seekDeltaSec = target - startSec
                        },
                        onDragEnd = {
                            if (isSeekingGesture) {
                                controller.pool.triggerHaptic("selection")
                                controller.seekTo(seekTargetSec)
                                isSeekingGesture = false
                            }
                        },
                        onDragCancel = { isSeekingGesture = false }
                    )
                }
                .then(
                    // Left-brightness / right-volume vertical drag ONLY enabled when in landscape mode!
                    // In portrait mode VerticalPager owns the vertical Y-axis exclusively.
                    if (isLandscape) {
                        Modifier.pointerInput(isLandscape) {
                            var adjustLeft = true
                            var startBrightness = 0.5f
                            var startVolFraction = 0.5f
                            var accumDy = 0f
                            detectVerticalDragGestures(
                                onDragStart = { offset ->
                                    adjustLeft = offset.x < containerWidthPx / 2f
                                    accumDy = 0f
                                    if (adjustLeft) {
                                        val lp = activity?.window?.attributes
                                        startBrightness = (lp?.screenBrightness ?: -1f).let {
                                            if (it in 0f..1f) it else 0.5f
                                        }
                                        activeAdjustHud = true to startBrightness
                                    } else {
                                        val maxVol = audioManager?.getStreamMaxVolume(AudioManager.STREAM_MUSIC)?.coerceAtLeast(1) ?: 15
                                        val curVol = audioManager?.getStreamVolume(AudioManager.STREAM_MUSIC) ?: 7
                                        startVolFraction = curVol.toFloat() / maxVol.toFloat()
                                        activeAdjustHud = false to startVolFraction
                                    }
                                },
                                onVerticalDrag = { _, dragAmount ->
                                    accumDy += -dragAmount
                                    val deltaFrac = accumDy / (containerHeightPx * 0.65f)
                                    if (adjustLeft) {
                                        val nextB = (startBrightness + deltaFrac).coerceIn(0.03f, 1.0f)
                                        activity?.let { act ->
                                            val lp = act.window.attributes
                                            lp.screenBrightness = nextB
                                            act.window.attributes = lp
                                        }
                                        activeAdjustHud = true to nextB
                                    } else {
                                        val nextV = (startVolFraction + deltaFrac).coerceIn(0f, 1.0f)
                                        audioManager?.let { am ->
                                            val maxVol = am.getStreamMaxVolume(AudioManager.STREAM_MUSIC).coerceAtLeast(1)
                                            am.setStreamVolume(AudioManager.STREAM_MUSIC, (nextV * maxVol).toInt(), 0)
                                        }
                                        activeAdjustHud = false to nextV
                                    }
                                },
                                onDragEnd = { activeAdjustHud = null },
                                onDragCancel = { activeAdjustHud = null }
                            )
                        }
                    } else Modifier
                )
        )

        // Buffering spinner
        if (playerState.isBuffering && playerState.error == null) {
            CircularProgressIndicator(
                color = Color(0xFFF59E0B),
                modifier = Modifier.align(Alignment.Center)
            )
        }

        // HUDs
        if (speedBoostActive) {
            SpeedBoostBadge(
                modifier = Modifier
                    .align(Alignment.TopCenter)
                    .statusBarsPadding()
                    .padding(top = 56.dp)
            )
        }
        if (isSeekingGesture) {
            SeekPreviewHud(
                targetSeconds = seekTargetSec,
                durationSeconds = playerState.durationSeconds,
                deltaSeconds = seekDeltaSec,
                modifier = Modifier.align(Alignment.Center)
            )
        }
        activeAdjustHud?.let { (isBrightness, frac) ->
            AdjustmentSliderHud(
                isBrightness = isBrightness,
                fraction = frac,
                modifier = Modifier.align(Alignment.Center)
            )
        }

        // Top & Bottom Chrome Overlays (auto-hide after 2.6s inactivity)
        AnimatedVisibility(
            visible = controlsVisible && playerState.error == null,
            enter = fadeIn(),
            exit = fadeOut(),
            modifier = Modifier.fillMaxSize()
        ) {
            Box(modifier = Modifier.fillMaxSize()) {
                // Top scrim & bar
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .background(
                            Brush.verticalGradient(
                                colors = listOf(Color.Black.copy(alpha = 0.72f), Color.Transparent)
                            )
                        )
                        .statusBarsPadding()
                        .padding(horizontal = 8.dp, vertical = 8.dp)
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Row(
                            modifier = Modifier.weight(1f),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            IconButton(onClick = { if (isLandscape) isLandscape = false else onExit() }) {
                                Icon(Icons.AutoMirrored.Rounded.ArrowBack, contentDescription = "返回", tint = Color.White)
                            }
                            Column {
                                Text(
                                    text = shownDrama.title,
                                    style = MaterialTheme.typography.titleMedium,
                                    color = Color.White,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                                Text(
                                    text = "第 ${shownEpisode.number} 集 / 共 ${shownDrama.episodes.size} 集",
                                    style = MaterialTheme.typography.bodySmall.tabular(),
                                    color = Color.White.copy(alpha = 0.75f)
                                )
                            }
                        }
                        Row {
                            IconButton(onClick = {
                                isLandscape = !isLandscape
                                interactionNonce++
                            }) {
                                Icon(Icons.Rounded.ScreenRotation, contentDescription = "横竖屏切换", tint = Color.White)
                            }
                            IconButton(onClick = { showMoreSheet = true }) {
                                Icon(Icons.Rounded.MoreVert, contentDescription = "播放设置", tint = Color.White)
                            }
                        }
                    }
                }

                // Portrait Right Action Column (Like, Follow, Episodes, Cache)
                if (!isLandscape) {
                    Column(
                        modifier = Modifier
                            .align(Alignment.BottomEnd)
                            .navigationBarsPadding()
                            .padding(end = 12.dp, bottom = 104.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(16.dp)
                    ) {
                        PlayerSideAction(
                            icon = if (isLiked) Icons.Rounded.Favorite else Icons.Rounded.FavoriteBorder,
                            label = "点赞",
                            tint = if (isLiked) Color(0xFFEF4444) else Color.White,
                            onClick = {
                                controller.pool.triggerHaptic("medium")
                                onToggleLike(shownDrama.id, shownEpisode.number)
                            }
                        )
                        PlayerSideAction(
                            icon = if (isFollowed) Icons.Rounded.Bookmark else Icons.Rounded.BookmarkBorder,
                            label = if (isFollowed) "已追剧" else "追剧",
                            tint = if (isFollowed) Color(0xFFF59E0B) else Color.White,
                            onClick = { onToggleFollow(shownDrama) }
                        )
                        PlayerSideAction(
                            icon = Icons.AutoMirrored.Rounded.PlaylistPlay,
                            label = "选集",
                            onClick = { showEpisodeSheet = true }
                        )
                        PlayerSideAction(
                            icon = Icons.Rounded.Download,
                            label = "缓存",
                            onClick = { onCacheEpisode(shownDrama, shownEpisode.number) }
                        )
                    }
                }

                // Bottom Progress Scrubber & Play/Pause Bar
                Column(
                    modifier = Modifier
                        .align(Alignment.BottomCenter)
                        .fillMaxWidth()
                        .background(
                            Brush.verticalGradient(
                                colors = listOf(Color.Transparent, Color.Black.copy(alpha = 0.85f))
                            )
                        )
                        .navigationBarsPadding()
                        .padding(horizontal = 16.dp, vertical = 12.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        IconButton(
                            onClick = {
                                controller.togglePlayPause()
                                interactionNonce++
                            },
                            modifier = Modifier.size(40.dp)
                        ) {
                            Icon(
                                imageVector = if (playerState.isPlaying) Icons.Rounded.Pause else Icons.Rounded.PlayArrow,
                                contentDescription = if (playerState.isPlaying) "暂停" else "播放",
                                tint = Color.White
                            )
                        }
                        val displayedFraction = scrubbingFraction ?: if (playerState.durationSeconds > 0) {
                            (playerState.currentTimeSeconds / playerState.durationSeconds).toFloat().coerceIn(0f, 1f)
                        } else 0f
                        val displayedSeconds = scrubbingFraction?.let { it * playerState.durationSeconds }
                            ?: playerState.currentTimeSeconds
                        Text(
                            text = formatPlayerTime(displayedSeconds),
                            style = MaterialTheme.typography.labelSmall.tabular(),
                            color = Color.White
                        )
                        Slider(
                            value = displayedFraction,
                            onValueChange = { frac ->
                                interactionNonce++
                                scrubbingFraction = frac.coerceIn(0f, 1f)
                            },
                            onValueChangeFinished = {
                                val targetFrac = scrubbingFraction
                                scrubbingFraction = null
                                if (targetFrac != null) {
                                    controller.seekTo(targetFrac * playerState.durationSeconds)
                                }
                            },
                            colors = SliderDefaults.colors(
                                thumbColor = Color(0xFFF59E0B),
                                activeTrackColor = Color(0xFFF59E0B),
                                inactiveTrackColor = Color.White.copy(alpha = 0.25f)
                            ),
                            modifier = Modifier.weight(1f)
                        )
                        Text(
                            text = formatPlayerTime(playerState.durationSeconds),
                            style = MaterialTheme.typography.labelSmall.tabular(),
                            color = Color.White.copy(alpha = 0.72f)
                        )
                        Surface(
                            onClick = { showEpisodeSheet = true },
                            shape = RoundedCornerShape(8.dp),
                            color = Color.White.copy(alpha = 0.14f)
                        ) {
                            Text(
                                text = "选集",
                                style = MaterialTheme.typography.labelMedium,
                                color = Color.White,
                                modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp)
                            )
                        }
                    }
                }
            }
        }

        // Direct Failure Overlay: Retry & Switch Line (No storyboard slideshow)
        playerState.error?.let { err ->
            PlaybackErrorOverlay(
                message = err.message,
                currentLineLabel = currentLineLabel,
                onRetry = { controller.retryPlayback() },
                onSwitchLine = onOpenLineSelector,
                onExit = onExit
            )
        }
    }

    if (showEpisodeSheet) {
        val epStatusMap = buildMap {
            shownDrama.episodes.forEach { ep ->
                downloadedEpisodesMap["${shownDrama.id}:${ep.number}"]?.let { put(ep.number, it) }
            }
        }
        EpisodeSelectorSheet(
            drama = shownDrama,
            currentEpisodeNumber = shownEpisode.number,
            downloadedEpisodes = epStatusMap,
            onSelectEpisode = { targetEp ->
                val targetIndex = slots.indexOfFirst {
                    it.drama.id == shownDrama.id && it.episode.number == targetEp
                }
                if (targetIndex >= 0) {
                    scope.launch { pagerState.scrollToPage(targetIndex) }
                }
            },
            onCacheEpisode = { epNum -> onCacheEpisode(shownDrama, epNum) },
            onCacheAll = { onCacheAll(shownDrama) },
            onDismiss = { showEpisodeSheet = false }
        )
    }

    if (showMoreSheet) {
        PlayerMoreSheet(
            playbackRate = playerState.playbackRate,
            quality = preferredQuality,
            fitMode = fitMode,
            currentLineLabel = currentLineLabel,
            onSelectRate = { rate ->
                onChangeSpeed(rate)
                controller.setPlaybackRate(rate)
            },
            onSelectQuality = onChangeQuality,
            onSelectFitMode = { fm ->
                fitMode = fm
                controller.setFitMode(fm)
            },
            onSwitchLine = onOpenLineSelector,
            onDismiss = { showMoreSheet = false }
        )
    }
}

@Composable
private fun PlayerSideAction(
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    label: String,
    tint: Color = Color.White,
    onClick: () -> Unit
) {
    Column(
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(2.dp)
    ) {
        Surface(
            onClick = onClick,
            shape = CircleShape,
            color = Color.Black.copy(alpha = 0.45f),
            border = BorderStroke(1.dp, Color.White.copy(alpha = 0.14f)),
            modifier = Modifier.size(48.dp)
        ) {
            Box(contentAlignment = Alignment.Center) {
                Icon(imageVector = icon, contentDescription = label, tint = tint, modifier = Modifier.size(22.dp))
            }
        }
        Text(
            text = label,
            style = MaterialTheme.typography.labelSmall,
            color = Color.White.copy(alpha = 0.9f)
        )
    }
}
