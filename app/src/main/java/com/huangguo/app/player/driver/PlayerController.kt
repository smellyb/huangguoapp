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
import com.huangguo.app.player.pool.StandbyMatchPolicy
import com.huangguo.app.player.pool.StandbyPromotionResult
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
    private var lastPrewarmAttemptMs: Long = 0L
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
                ensureEndOfEpisodePrewarm(currentSec, durationSec)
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
        loadJob?.cancel()
        prewarmJob?.cancel()
        activeBaseUrl = baseUrl
        activeDrama = drama
        activeQuality = quality
        nextEpisodePair = nextPair
        prewarmTriggeredForSession = null
        lastPrewarmAttemptMs = 0L
        lastSavedSec = initialTimeSeconds

        val epDuration = drama.episodes.firstOrNull { it.number == episodeNumber }?.durationSeconds ?: 90
        val sid = reducer.startEpisode(
            dramaId = drama.id,
            episodeNumber = episodeNumber,
            initialTimeSeconds = initialTimeSeconds,
            durationSeconds = epDuration,
            playbackRate = speed,
            fitMode = fitMode
        )
        val cacheKey = Media3Caches.episodeCacheKey(drama.id, episodeNumber)
        val variantKey = StandbyMatchPolicy.buildVariantKey(baseUrl, quality.key, cacheKey)

        // Synchronous 0ms fast-path: if standby slot already prepared (or is mid-buffering) this
        // exact episode/quality/line, promote it immediately with ZERO ticket network wait!
        val promoted = pool.tryPromotePreparedStandby(
            sessionId = sid,
            variantKey = variantKey,
            startSeconds = initialTimeSeconds,
            autoPlay = true,
            speed = speed
        )
        syncState()
        startWatchdog()
        if (promoted == StandbyPromotionResult.NOT_AVAILABLE) {
            resolveAndPlayCurrent(forceRefreshToken = false, preserveSeconds = initialTimeSeconds)
        } else if (promoted == StandbyPromotionResult.PROMOTED_READY) {
            maybePrewarmNext()
        }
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
            lastPrewarmAttemptMs = 0L
            resolveAndPlayCurrent(forceRefreshToken = baseChanged, preserveSeconds = reducer.state.currentTimeSeconds)
        } else if (nextChanged && reducer.state.phase == NativePlaybackPhase.READY) {
            prewarmTriggeredForSession = null
            lastPrewarmAttemptMs = 0L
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

            val cacheKey = Media3Caches.episodeCacheKey(drama.id, epNum)
            val variantKey = StandbyMatchPolicy.buildVariantKey(base, activeQuality.key, cacheKey)
            pool.playStream(
                sessionId = sid,
                streamUrl = resolvedUrl,
                cacheKey = cacheKey,
                headers = ticket.toHeaders(),
                startSeconds = preserveSeconds,
                autoPlay = true,
                speed = reducer.state.playbackRate,
                forceReload = forceRefreshToken,
                variantKey = variantKey
            )
        }
    }

    private fun ensureEndOfEpisodePrewarm(currentSec: Double, durationSec: Double) {
        val next = nextEpisodePair ?: return
        val nextCacheKey = Media3Caches.episodeCacheKey(next.first.id, next.second)
        val nextVariantKey = StandbyMatchPolicy.buildVariantKey(activeBaseUrl, activeQuality.key, nextCacheKey)
        val nowMs = System.currentTimeMillis()
        val hasFresh = pool.hasFreshStandby(nextVariantKey, nowMs)
        if (StandbyMatchPolicy.shouldTriggerEndPrewarm(currentSec, durationSec, hasFresh, lastPrewarmAttemptMs, nowMs)) {
            maybePrewarmNext(forceRetry = true)
        }
    }

    private fun maybePrewarmNext(forceRetry: Boolean = false) {
        val sid = reducer.state.sessionId
        if (sid.isEmpty()) return
        val next = nextEpisodePair ?: return
        val base = activeBaseUrl
        val quality = activeQuality
        val nextCacheKey = Media3Caches.episodeCacheKey(next.first.id, next.second)
        val nextVariantKey = StandbyMatchPolicy.buildVariantKey(base, quality.key, nextCacheKey)

        if (pool.hasFreshStandby(nextVariantKey)) {
            prewarmTriggeredForSession = sid
            return
        }
        if (!forceRetry && prewarmTriggeredForSession == sid) return

        prewarmTriggeredForSession = sid
        lastPrewarmAttemptMs = System.currentTimeMillis()

        prewarmJob?.cancel()
        prewarmJob = scope.launch {
            val ticket = suspendRunCatching {
                playbackRepository.fetchEpisodePlayback(
                    baseUrl = base,
                    dramaId = next.first.id,
                    episodeNumber = next.second,
                    forceRefresh = forceRetry
                )
            }.getOrNull()
            if (ticket == null) {
                if (prewarmTriggeredForSession == sid) {
                    prewarmTriggeredForSession = null
                }
                return@launch
            }
            if (!reducer.isCurrentSession(sid)) return@launch
            val url = ticket.resolveUrlForQuality(quality)
            pool.prepareNextStandby(
                variantKey = nextVariantKey,
                streamUrl = url,
                cacheKey = nextCacheKey,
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
