package com.huangguo.app.player.driver

import com.huangguo.app.data.model.FitMode

enum class NativePlaybackPhase {
    IDLE,
    BUFFERING,
    READY,
    ENDED
}

data class PlaybackFailureInfo(
    val message: String,
    val httpStatus: Int? = null,
    val isAuthOrExpired: Boolean = false
)

data class PlayerUiState(
    val sessionId: String = "",
    val dramaId: String = "",
    val episodeNumber: Int = 1,
    val streamUrl: String? = null,
    val phase: NativePlaybackPhase = NativePlaybackPhase.IDLE,
    val isPlaying: Boolean = false,
    val isBuffering: Boolean = false,
    val firstFrameRendered: Boolean = false,
    val currentTimeSeconds: Double = 0.0,
    val durationSeconds: Double = 90.0,
    val bufferedSeconds: Double = 0.0,
    val videoWidth: Int = 0,
    val videoHeight: Int = 0,
    val playbackRate: Float = 1.0f,
    val fitMode: FitMode = FitMode.CONTAIN,
    val retryToken: Int = 0,
    val error: PlaybackFailureInfo? = null,
    val lifecycleNotice: String? = null
)

/**
 * Pure Kotlin state reducer/guard replicating all 7 regression invariants from
 * `scripts/player-regression.test.mjs` so playback stability is verifiable in JVM tests.
 */
class PlaybackStateReducer(
    private val clockMs: () -> Long = { System.currentTimeMillis() }
) {
    private var sessionSeq = 0L
    private var activeSessionId: String = ""
    private var bufferingStartedAtMs: Long? = null
    private var authAutoRefreshesForEpisode = 0
    private var lastAuthKey: String = ""

    var state: PlayerUiState = PlayerUiState()
        private set

    fun startEpisode(
        dramaId: String,
        episodeNumber: Int,
        initialTimeSeconds: Double,
        durationSeconds: Int,
        playbackRate: Float,
        fitMode: FitMode
    ): String {
        val episodeKey = "$dramaId:$episodeNumber"
        if (episodeKey != lastAuthKey) {
            lastAuthKey = episodeKey
            authAutoRefreshesForEpisode = 0
        }
        sessionSeq += 1
        activeSessionId = "$episodeKey:$sessionSeq"
        bufferingStartedAtMs = clockMs()
        state = PlayerUiState(
            sessionId = activeSessionId,
            dramaId = dramaId,
            episodeNumber = episodeNumber,
            phase = NativePlaybackPhase.BUFFERING,
            isPlaying = true,
            isBuffering = true,
            firstFrameRendered = false,
            currentTimeSeconds = initialTimeSeconds.coerceAtLeast(0.0),
            durationSeconds = durationSeconds.coerceAtLeast(1).toDouble(),
            playbackRate = playbackRate,
            fitMode = fitMode,
            retryToken = state.retryToken
        )
        return activeSessionId
    }

    fun isCurrentSession(sessionId: String?): Boolean =
        !sessionId.isNullOrEmpty() && sessionId == activeSessionId

    fun onStreamResolved(sessionId: String, streamUrl: String) {
        if (!isCurrentSession(sessionId)) return
        bufferingStartedAtMs = clockMs()
        state = state.copy(
            streamUrl = streamUrl,
            error = null,
            isBuffering = true
        )
    }

    fun onPlaybackStateEvent(
        sessionId: String,
        phase: NativePlaybackPhase,
        firstFrameRendered: Boolean? = null
    ): Boolean {
        if (!isCurrentSession(sessionId)) return false
        val readyFrame = firstFrameRendered ?: state.firstFrameRendered
        when (phase) {
            NativePlaybackPhase.BUFFERING -> {
                if (bufferingStartedAtMs == null) bufferingStartedAtMs = clockMs()
                // Crucially NEVER set isPlaying=false merely because ExoPlayer entered BUFFERING
                state = state.copy(
                    phase = phase,
                    isBuffering = true,
                    firstFrameRendered = readyFrame
                )
            }
            NativePlaybackPhase.READY -> {
                if (readyFrame || state.firstFrameRendered) {
                    bufferingStartedAtMs = null
                }
                state = state.copy(
                    phase = phase,
                    isBuffering = false,
                    firstFrameRendered = readyFrame || state.firstFrameRendered,
                    error = null
                )
            }
            NativePlaybackPhase.ENDED -> {
                bufferingStartedAtMs = null
                state = state.copy(phase = phase, isPlaying = false, isBuffering = false)
            }
            NativePlaybackPhase.IDLE -> {
                state = state.copy(phase = phase)
            }
        }
        return true
    }

    fun onFirstFrameRendered(sessionId: String) {
        if (!isCurrentSession(sessionId)) return
        bufferingStartedAtMs = null
        state = state.copy(
            firstFrameRendered = true,
            isBuffering = false,
            error = null
        )
    }

    fun onIsPlayingChanged(sessionId: String, isPlaying: Boolean, playWhenReady: Boolean) {
        if (!isCurrentSession(sessionId)) return
        // During active buffering with playWhenReady=true, keep play intent active
        val effectivePlaying = if (state.phase == NativePlaybackPhase.BUFFERING && playWhenReady) {
            true
        } else {
            isPlaying
        }
        state = state.copy(isPlaying = effectivePlaying)
    }

    fun onTimeUpdate(sessionId: String, currentSec: Double, durationSec: Double, bufferedSec: Double) {
        if (!isCurrentSession(sessionId)) return
        val safeDuration = if (durationSec > 0.0) durationSec else state.durationSeconds
        state = state.copy(
            currentTimeSeconds = currentSec.coerceAtLeast(0.0),
            durationSeconds = safeDuration,
            bufferedSeconds = bufferedSec.coerceAtLeast(0.0)
        )
    }

    fun onVideoSizeChanged(sessionId: String, width: Int, height: Int) {
        if (!isCurrentSession(sessionId)) return
        state = state.copy(videoWidth = width, videoHeight = height)
    }

    /**
     * Checks 12-second buffering deadline (both initial & mid-play rebuffering).
     * Returns true if deadline tripped an error.
     */
    fun checkBufferDeadline(nowMs: Long = clockMs()): Boolean {
        val started = bufferingStartedAtMs ?: return false
        if (state.error != null || !state.isPlaying) return false
        if (state.phase == NativePlaybackPhase.READY && state.firstFrameRendered) {
            bufferingStartedAtMs = null
            return false
        }
        if (nowMs - started >= BUFFER_TIMEOUT_MS) {
            bufferingStartedAtMs = null
            state = state.copy(
                isBuffering = false,
                isPlaying = false,
                error = PlaybackFailureInfo(
                    message = "视频加载超时（超过12秒），请重试或切换极速线路",
                    isAuthOrExpired = false
                )
            )
            return true
        }
        return false
    }

    /**
     * Handles playback error. Returns `true` if caller should immediately force-refresh expired token
     * automatically (capped once per episode); otherwise transitions into Error Overlay preserving currentTimeSeconds.
     */
    fun onPlayerError(sessionId: String, failure: PlaybackFailureInfo): Boolean {
        if (!isCurrentSession(sessionId)) return false
        bufferingStartedAtMs = null
        val isAuth = failure.isAuthOrExpired || isAuthOrExpiredMessage(failure.message, failure.httpStatus)
        if (isAuth && authAutoRefreshesForEpisode < 1) {
            authAutoRefreshesForEpisode += 1
            return true
        }
        state = state.copy(
            isBuffering = false,
            isPlaying = false,
            error = failure.copy(isAuthOrExpired = isAuth)
        )
        return false
    }

    fun prepareManualRetry(): Double {
        val preservedSeconds = state.currentTimeSeconds
        bufferingStartedAtMs = clockMs()
        state = state.copy(
            error = null,
            isBuffering = true,
            isPlaying = true,
            retryToken = state.retryToken + 1
        )
        return preservedSeconds
    }

    fun updateRateOnly(rate: Float) {
        state = state.copy(playbackRate = rate)
    }

    fun updateFitModeOnly(fitMode: FitMode) {
        state = state.copy(fitMode = fitMode)
    }

    fun clearSession() {
        activeSessionId = ""
        bufferingStartedAtMs = null
        state = state.copy(isPlaying = false, isBuffering = false, streamUrl = null)
    }

    companion object {
        const val BUFFER_TIMEOUT_MS = 12_000L

        fun isAuthOrExpiredMessage(message: String?, httpStatus: Int? = null): Boolean {
            if (httpStatus == 401 || httpStatus == 403 || httpStatus == 410) return true
            if (message.isNullOrBlank()) return false
            val lower = message.lowercase()
            return listOf("403", "401", "410", "forbidden", "unauthorized", "expired", "过期", "鉴权")
                .any { lower.contains(it) }
        }
    }
}
