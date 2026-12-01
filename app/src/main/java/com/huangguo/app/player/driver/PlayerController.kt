package com.huangguo.app.player.driver

import android.content.Context
import com.huangguo.app.core.util.suspendRunCatching
import com.huangguo.app.data.model.Drama
import com.huangguo.app.data.model.FitMode
import com.huangguo.app.data.model.QualityPreference
import com.huangguo.app.data.repository.PlaybackRepository
import com.huangguo.app.player.pool.Media3Caches
import com.huangguo.app.player.pool.Media3PoolListener
import com.huangguo.app.player.pool.Media3PoolManager
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import okhttp3.OkHttpClient

class PlayerController(
    context: Context,
    okHttpClient: OkHttpClient,
    private val playbackRepository: PlaybackRepository,
    private val scope: CoroutineScope,
    private val onRecordProgress: (drama: Drama, episodeNum: Int, sec: Double, duration: Double) -> Unit,
    private val onAutoAdvanceEpisode: () -> Unit
) {
    val pool = Media3PoolManager(context, okHttpClient)
    private val reducer = PlaybackStateReducer()

    private val _uiState = MutableStateFlow(PlayerUiState())
    val uiState: StateFlow<PlayerUiState> = _uiState.asStateFlow()

    private val _notices = MutableSharedFlow<String>(extraBufferCapacity = 8)
    val notices: SharedFlow<String> = _notices.asSharedFlow()

    private var activeDrama: Drama? = null
    private var nextEpisodePair: Pair<Drama, Int>? = null
    private var activeBaseUrl: String = ""
    private var activeQuality: QualityPreference = QualityPreference.AUTO
    private var watchdogJob: Job? = null
    private var loadJob: Job? = null
    private var prewarmJob: Job? = null
    private var prewarmTriggeredForSession: String? = null
    private var lastSavedSec: Double = -10.0

    init {
        pool.listener = object : Media3PoolListener {
            override fun onPlaybackPhase(sessionId: String, phase: NativePlaybackPhase) {
                if (reducer.onPlaybackStateEvent(sessionId, phase)) {
                    syncState()
                    if (phase == NativePlaybackPhase.ENDED) {
                        saveCurrentProgress(force = true)
                        onAutoAdvanceEpisode()
                    } else if (phase == NativePlaybackPhase.READY) {
                        maybePrewarmNext()
                    }
                }
            }

            override fun onFirstFrame(sessionId: String) {
                reducer.onFirstFrameRendered(sessionId)
                syncState()
                maybePrewarmNext()
            }

            override fun onIsPlaying(sessionId: String, isPlaying: Boolean, playWhenReady: Boolean) {
                reducer.onIsPlayingChanged(sessionId, isPlaying, playWhenReady)
                syncState()
            }

            override fun onTimeUpdate(sessionId: String, currentSec: Double, durationSec: Double, bufferedSec: Double) {
                reducer.onTimeUpdate(sessionId, currentSec, durationSec, bufferedSec)
                syncState()
                if (kotlin.math.abs(currentSec - lastSavedSec) >= 3.0) {
                    saveCurrentProgress(force = false)
                }
            }

            override fun onVideoSize(sessionId: String, width: Int, height: Int) {
                reducer.onVideoSizeChanged(sessionId, width, height)
                pool.applyFitMode(reducer.state.fitMode, width, height)
                syncState()
            }

            override fun onError(sessionId: String, failure: PlaybackFailureInfo) {
                val shouldAutoRefresh = reducer.onPlayerError(sessionId, failure)
                syncState()
                if (shouldAutoRefresh) {
                    _notices.tryEmit("播放鉴权已失效，正在自动刷新...")
                    resolveAndPlayCurrent(forceRefreshToken = true, preserveSeconds = reducer.state.currentTimeSeconds)
                }
            }

            override fun onLifecycleNotice(message: String) {
                _notices.tryEmit(message)
            }
        }
    }

    fun startEpisode(
        baseUrl: String,
        drama: Drama,
        episodeNumber: Int,
        initialTimeSeconds: Double,
        quality: QualityPreference,
        speed: Float,
        fitMode: FitMode,
        nextPair: Pair<Drama, Int>?
    ) {
        saveCurrentProgress(force = true)
        prewarmJob?.cancel()
        activeBaseUrl = baseUrl
        activeDrama = drama
        activeQuality = quality
        nextEpisodePair = nextPair
        prewarmTriggeredForSession = null
        lastSavedSec = initialTimeSeconds

        val epDuration = drama.episodes.firstOrNull { it.number == episodeNumber }?.durationSeconds ?: 90
        reducer.startEpisode(
            dramaId = drama.id,
            episodeNumber = episodeNumber,
            initialTimeSeconds = initialTimeSeconds,
            durationSeconds = epDuration,
            playbackRate = speed,
            fitMode = fitMode
        )
        syncState()
        startWatchdog()
        resolveAndPlayCurrent(forceRefreshToken = false, preserveSeconds = initialTimeSeconds)
    }

    fun updateSessionConfig(baseUrl: String, quality: QualityPreference, nextPair: Pair<Drama, Int>?) {
        val baseChanged = activeBaseUrl != baseUrl
        val qualityChanged = activeQuality != quality
        val nextChanged = nextEpisodePair != nextPair
        activeBaseUrl = baseUrl
        activeQuality = quality
        nextEpisodePair = nextPair
        if ((baseChanged || qualityChanged) && activeDrama != null) {
            prewarmJob?.cancel()
            prewarmTriggeredForSession = null
            resolveAndPlayCurrent(forceRefreshToken = baseChanged, preserveSeconds = reducer.state.currentTimeSeconds)
        } else if (nextChanged && reducer.state.phase == NativePlaybackPhase.READY) {
            prewarmTriggeredForSession = null
            maybePrewarmNext()
        }
    }

    fun retryPlayback() {
        val preservedSec = reducer.prepareManualRetry()
        syncState()
        resolveAndPlayCurrent(forceRefreshToken = true, preserveSeconds = preservedSec)
    }

    fun togglePlayPause() {
        val next = !reducer.state.isPlaying
        pool.setPlaying(next)
        if (!next) saveCurrentProgress(force = true)
    }

    fun setPlaying(play: Boolean) {
        pool.setPlaying(play)
        if (!play) saveCurrentProgress(force = true)
    }

    fun seekTo(seconds: Double) {
        pool.seekTo(seconds)
        val s = reducer.state
        reducer.onTimeUpdate(s.sessionId, seconds, s.durationSeconds, s.bufferedSeconds)
        syncState()
        saveCurrentProgress(force = true)
    }

    fun setPlaybackRate(rate: Float) {
        reducer.updateRateOnly(rate)
        pool.setSpeed(rate)
        syncState()
    }

    fun setFitMode(mode: FitMode) {
        reducer.updateFitModeOnly(mode)
        pool.applyFitMode(mode, reducer.state.videoWidth, reducer.state.videoHeight)
        syncState()
    }

    fun onHostPause() {
        saveCurrentProgress(force = true)
        pool.onHostPause()
    }

    fun onHostResume() {
        pool.onHostResume()
    }

    fun shutdown() {
        saveCurrentProgress(force = true)
        watchdogJob?.cancel()
        loadJob?.cancel()
        prewarmJob?.cancel()
        reducer.clearSession()
        pool.stopAll()
        syncState()
    }

    private fun resolveAndPlayCurrent(forceRefreshToken: Boolean, preserveSeconds: Double) {
        val drama = activeDrama ?: return
        val stateSnap = reducer.state
        val sid = stateSnap.sessionId
        val epNum = stateSnap.episodeNumber
        val base = activeBaseUrl

        loadJob?.cancel()
        loadJob = scope.launch {
            if (forceRefreshToken) {
                playbackRepository.invalidate(base, drama.id, epNum)
            }
            val ticket = suspendRunCatching {
                playbackRepository.fetchEpisodePlayback(base, drama.id, epNum, forceRefresh = forceRefreshToken)
            }.getOrNull()

            if (!reducer.isCurrentSession(sid)) return@launch

            if (ticket == null || ticket.streamUrl.isBlank()) {
                reducer.onPlayerError(
                    sid,
                    PlaybackFailureInfo("当前线路未能获取到有效视频流，请重试或切换线路", isAuthOrExpired = false)
                )
                syncState()
                return@launch
            }

            val resolvedUrl = ticket.resolveUrlForQuality(activeQuality)
            reducer.onStreamResolved(sid, resolvedUrl)
            syncState()

            pool.playStream(
                sessionId = sid,
                streamUrl = resolvedUrl,
                cacheKey = Media3Caches.episodeCacheKey(drama.id, epNum),
                headers = ticket.toHeaders(),
                startSeconds = preserveSeconds,
                autoPlay = true,
                speed = reducer.state.playbackRate,
                forceReload = forceRefreshToken
            )
        }
    }

    private fun maybePrewarmNext() {
        val sid = reducer.state.sessionId
        if (sid.isEmpty() || prewarmTriggeredForSession == sid) return
        val next = nextEpisodePair ?: return
        prewarmTriggeredForSession = sid

        val base = activeBaseUrl
        val quality = activeQuality
        prewarmJob?.cancel()
        prewarmJob = scope.launch {
            val ticket = suspendRunCatching {
                playbackRepository.fetchEpisodePlayback(base, next.first.id, next.second, forceRefresh = false)
            }.getOrNull() ?: return@launch
            if (!reducer.isCurrentSession(sid)) return@launch
            val url = ticket.resolveUrlForQuality(quality)
            pool.prepareNextStandby(
                streamUrl = url,
                cacheKey = Media3Caches.episodeCacheKey(next.first.id, next.second),
                headers = ticket.toHeaders()
            )
        }
    }

    private fun startWatchdog() {
        watchdogJob?.cancel()
        watchdogJob = scope.launch {
            while (isActive) {
                delay(500L)
                val sid = reducer.state.sessionId
                if (!reducer.isCurrentSession(sid)) break

                // Query ExoPlayer state cleanly in case a firstFrame event was missed across attachment
                pool.getCurrentSnapshot(sid)?.let { (phase, posSec) ->
                    if (phase == NativePlaybackPhase.READY && reducer.state.isBuffering) {
                        reducer.onPlaybackStateEvent(sid, NativePlaybackPhase.READY, firstFrameRendered = true)
                        reducer.onTimeUpdate(sid, posSec, reducer.state.durationSeconds, reducer.state.bufferedSeconds)
                        syncState()
                    }
                }

                if (reducer.checkBufferDeadline()) {
                    pool.setPlaying(false)
                    syncState()
                }
            }
        }
    }

    private fun saveCurrentProgress(force: Boolean) {
        val drama = activeDrama ?: return
        val s = reducer.state
        if (s.dramaId != drama.id) return
        if (!force && kotlin.math.abs(s.currentTimeSeconds - lastSavedSec) < 3.0) return
        lastSavedSec = s.currentTimeSeconds
        onRecordProgress(drama, s.episodeNumber, s.currentTimeSeconds, s.durationSeconds)
    }

    private fun syncState() {
        _uiState.value = reducer.state
    }
}
