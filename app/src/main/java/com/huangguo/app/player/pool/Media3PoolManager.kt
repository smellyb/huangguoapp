package com.huangguo.app.player.pool

import android.content.Context
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.net.Uri
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.VibrationEffect
import android.os.Vibrator
import android.os.VibratorManager
import androidx.annotation.OptIn
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.PlaybackException
import androidx.media3.common.PlaybackParameters
import androidx.media3.common.Player
import androidx.media3.common.VideoSize
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.HttpDataSource
import androidx.media3.datasource.cache.CacheDataSource
import androidx.media3.datasource.cache.CacheWriter
import androidx.media3.exoplayer.DefaultRenderersFactory
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.ui.AspectRatioFrameLayout
import androidx.media3.ui.PlayerView
import com.huangguo.app.data.model.FitMode
import com.huangguo.app.player.driver.NativePlaybackPhase
import com.huangguo.app.player.driver.PlaybackFailureInfo
import okhttp3.OkHttpClient
import java.util.concurrent.Executors

interface Media3PoolListener {
    fun onPlaybackPhase(sessionId: String, phase: NativePlaybackPhase)
    fun onFirstFrame(sessionId: String)
    fun onIsPlaying(sessionId: String, isPlaying: Boolean, playWhenReady: Boolean)
    fun onTimeUpdate(sessionId: String, currentSec: Double, durationSec: Double, bufferedSec: Double)
    fun onVideoSize(sessionId: String, width: Int, height: Int)
    fun onError(sessionId: String, failure: PlaybackFailureInfo)
    fun onLifecycleNotice(message: String)
}

enum class StandbyPromotionResult {
    PROMOTED_READY,
    PROMOTED_BUFFERING,
    NOT_AVAILABLE
}

object StandbyMatchPolicy {
    const val STANDBY_MAX_AGE_MS = 8 * 60_000L
    const val END_PREWARM_WINDOW_SEC = 20.0
    const val PREWARM_RETRY_COOLDOWN_MS = 8_000L

    fun buildVariantKey(baseUrl: String, qualityKey: String, cacheKey: String): String {
        val cleanBase = baseUrl.trim().trimEnd('/').lowercase()
        val cleanQuality = qualityKey.trim().lowercase()
        return "$cleanBase|$cleanQuality|$cacheKey"
    }

    fun isStandbyFresh(preparedAtMs: Long, nowMs: Long): Boolean =
        preparedAtMs > 0L && nowMs >= preparedAtMs && (nowMs - preparedAtMs) < STANDBY_MAX_AGE_MS

    fun shouldTriggerEndPrewarm(
        currentSec: Double,
        durationSec: Double,
        hasFreshStandby: Boolean,
        lastAttemptMs: Long,
        nowMs: Long
    ): Boolean {
        if (hasFreshStandby || durationSec <= 0.0) return false
        val remaining = durationSec - currentSec
        if (remaining > END_PREWARM_WINDOW_SEC || remaining <= 0.5) return false
        return lastAttemptMs <= 0L || (nowMs - lastAttemptMs) >= PREWARM_RETRY_COOLDOWN_MS
    }
}

/**
 * Pure-native Dual-Slot Media3 Pool Manager (`Slot 0` & `Slot 1`):
 * - Uses shared `OkHttpDataSource` + separated Offline (`NoOpCacheEvictor`) & Temp (`120MB LRU`) caches.
 * - Pre-prepares standby slot for 0ms seamless episode flipping in VerticalPager.
 * - Handles `AudioManager` audio focus, background lifecycle pause/resume, and API 31+ `VibratorManager`.
 */
@OptIn(UnstableApi::class)
class Media3PoolManager(
    context: Context,
    private val okHttpClient: OkHttpClient
) {
    private val appContext = context.applicationContext
    private val mainHandler = Handler(Looper.getMainLooper())
    private val prefetchExecutor = Executors.newSingleThreadExecutor()

    private val players = arrayOfNulls<ExoPlayer>(2)
    private val streamUrls = arrayOfNulls<String>(2)
    private val cacheKeys = arrayOfNulls<String>(2)
    private val sessionIds = arrayOfNulls<String>(2)
    private var activeSlot = 0
    private var activePlayerView: PlayerView? = null
    private var standbyPlayerView: PlayerView? = null
    private var standbyFitMode: FitMode = FitMode.CONTAIN

    private var preparedNextVariantKey: String? = null
    private var preparedNextKey: String? = null
    private var preparedNextUrl: String? = null
    private var preparedNextAtMs: Long = 0L
    private var isNextPrepared = false
    @Volatile
    private var activeCacheWriter: CacheWriter? = null

    private var currentSpeed = 1.0f
    private var currentVolume = 1.0f
    private var isDucking = false
    private var hasAudioFocus = false
    private var pausedByAudioFocus = false
    private var pausedByLifecycle = false
    @Volatile
    private var isInBackground = false

    var listener: Media3PoolListener? = null

    private val audioManager: AudioManager? =
        appContext.getSystemService(Context.AUDIO_SERVICE) as? AudioManager
    private var audioFocusRequest: AudioFocusRequest? = null

    private val audioFocusListener = AudioManager.OnAudioFocusChangeListener { focusChange ->
        mainHandler.post { handleAudioFocusChange(focusChange) }
    }

    private var isProgressRunning = false
    private val progressRunnable = object : Runnable {
        override fun run() {
            val activeP = players[activeSlot]
            val sid = sessionIds[activeSlot]
            if (activeP != null && sid != null && activeP.isPlaying) {
                val cur = activeP.currentPosition / 1000.0
                val dur = if (activeP.duration > 0) activeP.duration / 1000.0 else 0.0
                val buf = activeP.bufferedPosition / 1000.0
                listener?.onTimeUpdate(sid, cur, dur, buf)
                mainHandler.postDelayed(this, 250L)
            } else {
                isProgressRunning = false
            }
        }
    }

    private fun startProgressTimer() {
        if (!isProgressRunning) {
            isProgressRunning = true
            mainHandler.post(progressRunnable)
        }
    }

    private fun stopProgressTimer() {
        isProgressRunning = false
        mainHandler.removeCallbacks(progressRunnable)
    }

    private fun ensureSlotPlayer(slot: Int): ExoPlayer {
        players[slot]?.let { return it }
        val renderers = DefaultRenderersFactory(appContext)
            .setExtensionRendererMode(DefaultRenderersFactory.EXTENSION_RENDERER_MODE_PREFER)
            .setEnableDecoderFallback(true)
        val audioAttrs = AudioAttributes.Builder()
            .setUsage(C.USAGE_MEDIA)
            .setContentType(C.AUDIO_CONTENT_TYPE_MOVIE)
            .build()
        return ExoPlayer.Builder(appContext, renderers)
            .setAudioAttributes(audioAttrs, false) // Managed explicitly via requestAudioFocus()
            .build()
            .apply {
                addListener(createSlotListener(slot))
                players[slot] = this
            }
    }

    fun attachPlayerView(view: PlayerView?, fitMode: FitMode, videoWidth: Int, videoHeight: Int) {
        if (view != null && standbyPlayerView === view) {
            standbyPlayerView = null
        }
        if (activePlayerView !== view) {
            activePlayerView?.player = null
            activePlayerView = view
        }
        view?.apply {
            configurePlayerView(this, resolveResizeMode(fitMode, videoWidth, videoHeight))
            val targetPlayer = ensureSlotPlayer(activeSlot)
            if (player !== targetPlayer) {
                player = targetPlayer
            }
        }
    }

    /**
     * Binds the pre-warmed standby slot to the next VerticalPager page's PlayerView
     * so frame 0 is already decoded onto its TextureView before swipe or auto-advance.
     */
    fun attachStandbyPlayerView(view: PlayerView?, fitMode: FitMode) {
        standbyFitMode = fitMode
        if (view == null || view === activePlayerView) {
            if (standbyPlayerView !== activePlayerView) {
                standbyPlayerView?.player = null
            }
            standbyPlayerView = null
            return
        }
        if (standbyPlayerView !== view) {
            if (standbyPlayerView !== activePlayerView) {
                standbyPlayerView?.player = null
            }
            standbyPlayerView = view
        }
        val standbySlot = 1 - activeSlot
        val standbyP = players[standbySlot]
        configurePlayerView(view, resolveResizeMode(fitMode, standbyP?.videoSize?.width ?: 0, standbyP?.videoSize?.height ?: 0))
        if (preparedNextVariantKey != null && standbyP != null) {
            if (view.player !== standbyP) {
                view.player = standbyP
            }
        } else if (view.player != null) {
            view.player = null
        }
    }

    fun detachPlayerView(view: PlayerView) {
        if (view.player != null) {
            view.player = null
        }
        if (activePlayerView === view) {
            activePlayerView = null
        }
        if (standbyPlayerView === view) {
            standbyPlayerView = null
        }
    }

    private fun configurePlayerView(view: PlayerView, targetResize: Int) {
        if (view.useController) view.useController = false
        view.setKeepContentOnPlayerReset(true)
        view.setShutterBackgroundColor(android.graphics.Color.BLACK)
        view.overlayFrameLayout?.background = null
        view.adViewGroup.background = null
        if (view.resizeMode != targetResize) {
            view.resizeMode = targetResize
        }
    }

    fun applyFitMode(fitMode: FitMode, videoWidth: Int, videoHeight: Int) {
        val targetResize = resolveResizeMode(fitMode, videoWidth, videoHeight)
        if (activePlayerView?.resizeMode != targetResize) {
            activePlayerView?.resizeMode = targetResize
        }
    }

    private fun resolveResizeMode(fitMode: FitMode, w: Int, h: Int): Int = when (fitMode) {
        FitMode.CONTAIN -> AspectRatioFrameLayout.RESIZE_MODE_FIT
        FitMode.COVER -> AspectRatioFrameLayout.RESIZE_MODE_ZOOM
        FitMode.AUTO -> if (w > 0 && h > 0 && w > h) AspectRatioFrameLayout.RESIZE_MODE_FIT else AspectRatioFrameLayout.RESIZE_MODE_ZOOM
    }

    fun hasFreshStandby(variantKey: String, nowMs: Long = System.currentTimeMillis()): Boolean {
        if (preparedNextVariantKey != variantKey) return false
        if (!StandbyMatchPolicy.isStandbyFresh(preparedNextAtMs, nowMs)) return false
        val standbyP = players[1 - activeSlot] ?: return false
        val st = standbyP.playbackState
        return isNextPrepared || st == Player.STATE_READY || st == Player.STATE_BUFFERING
    }

    /**
     * Synchronously promotes a matching standby player (READY or mid-BUFFERING) to the active slot
     * with 0ms network overhead and zero TextureView surface tear-down when standbyPlayerView is warm.
     */
    fun tryPromotePreparedStandby(
        sessionId: String,
        variantKey: String,
        startSeconds: Double,
        autoPlay: Boolean,
        speed: Float
    ): StandbyPromotionResult {
        val nowMs = System.currentTimeMillis()
        if (preparedNextVariantKey != variantKey || !StandbyMatchPolicy.isStandbyFresh(preparedNextAtMs, nowMs)) {
            return StandbyPromotionResult.NOT_AVAILABLE
        }
        val standbySlot = 1 - activeSlot
        val standbyP = players[standbySlot] ?: return StandbyPromotionResult.NOT_AVAILABLE
        val standbyState = standbyP.playbackState
        val isReady = isNextPrepared || standbyState == Player.STATE_READY
        val isBuffering = standbyState == Player.STATE_BUFFERING
        if (!isReady && !isBuffering) {
            return StandbyPromotionResult.NOT_AVAILABLE
        }

        currentSpeed = speed
        val shouldPlayNow = autoPlay && !isInBackground
        val oldActiveP = players[activeSlot]
        val oldActiveView = activePlayerView

        activeSlot = standbySlot
        sessionIds[activeSlot] = sessionId

        if (startSeconds > 0.0) {
            standbyP.seekTo((startSeconds * 1000.0).toLong())
        }
        oldActiveP?.stop()
        if (standbyPlayerView != null && standbyPlayerView !== oldActiveView) {
            oldActiveView?.player = null
            activePlayerView = standbyPlayerView
            standbyPlayerView = null
        }
        activePlayerView?.let { pv ->
            if (pv.player !== standbyP) {
                pv.player = standbyP
            }
        }

        val focusOk = if (shouldPlayNow) requestAudioFocus() else false
        pausedByLifecycle = false
        pausedByAudioFocus = false
        standbyP.volume = currentVolume
        standbyP.playbackParameters = PlaybackParameters(currentSpeed)
        val willPlay = shouldPlayNow && focusOk
        standbyP.playWhenReady = willPlay
        if (willPlay && isReady) startProgressTimer()

        standbyP.videoSize.takeIf { it.width > 0 }?.let {
            listener?.onVideoSize(sessionId, it.width, it.height)
        }
        if (standbyP.duration > 0) {
            listener?.onTimeUpdate(
                sessionId,
                standbyP.currentPosition / 1000.0,
                standbyP.duration / 1000.0,
                standbyP.bufferedPosition / 1000.0
            )
        }
        listener?.onPlaybackPhase(
            sessionId,
            if (isReady) NativePlaybackPhase.READY else NativePlaybackPhase.BUFFERING
        )
        if (isReady) {
            listener?.onFirstFrame(sessionId)
            listener?.onIsPlaying(sessionId, willPlay, willPlay)
        } else {
            listener?.onIsPlaying(sessionId, false, willPlay)
        }
        if (shouldPlayNow && !focusOk) {
            listener?.onLifecycleNotice("无法获取音频焦点，已暂停播放")
        }

        clearPreparedStandbyMetadata()
        triggerHaptic("light")
        return if (isReady) StandbyPromotionResult.PROMOTED_READY else StandbyPromotionResult.PROMOTED_BUFFERING
    }

    fun playStream(
        sessionId: String,
        streamUrl: String,
        cacheKey: String,
        headers: Map<String, String>,
        startSeconds: Double,
        autoPlay: Boolean,
        speed: Float,
        forceReload: Boolean,
        variantKey: String? = null
    ) {
        if (!forceReload && variantKey != null) {
            val promoted = tryPromotePreparedStandby(sessionId, variantKey, startSeconds, autoPlay, speed)
            if (promoted != StandbyPromotionResult.NOT_AVAILABLE) return
        }

        currentSpeed = speed
        val shouldPlayNow = autoPlay && !isInBackground
        val activeP = ensureSlotPlayer(activeSlot)
        val standbySlot = 1 - activeSlot
        val standbyP = players[standbySlot]

        // Fallback URL-matched promotion for callers without variantKey
        if (!forceReload && standbyP != null && cacheKey == preparedNextKey && streamUrl == preparedNextUrl && isNextPrepared) {
            val fallbackVariant = preparedNextVariantKey ?: cacheKey
            preparedNextVariantKey = fallbackVariant
            if (preparedNextAtMs <= 0L) preparedNextAtMs = System.currentTimeMillis()
            val promoted = tryPromotePreparedStandby(sessionId, fallbackVariant, startSeconds, autoPlay, speed)
            if (promoted != StandbyPromotionResult.NOT_AVAILABLE) return
        }

        // Standard setup on active slot
        val focusOk = if (shouldPlayNow) requestAudioFocus() else false
        pausedByLifecycle = false
        pausedByAudioFocus = false

        activeP.stop()
        sessionIds[activeSlot] = sessionId
        streamUrls[activeSlot] = streamUrl
        cacheKeys[activeSlot] = cacheKey

        val mediaSource = Media3Caches.buildMediaSource(
            context = appContext,
            okHttpClient = okHttpClient,
            streamUrl = streamUrl,
            headers = headers,
            customCacheKey = cacheKey,
            bypassCache = forceReload
        )
        activeP.setMediaSource(mediaSource)
        if (startSeconds > 0.0) {
            activeP.seekTo((startSeconds * 1000.0).toLong())
        }
        activeP.volume = currentVolume
        activeP.playbackParameters = PlaybackParameters(currentSpeed)
        activeP.prepare()
        val willPlay = shouldPlayNow && focusOk
        activeP.playWhenReady = willPlay
        activePlayerView?.let { pv ->
            if (pv.player !== activeP) {
                pv.player = activeP
            }
        }
        if (shouldPlayNow && !focusOk) {
            listener?.onIsPlaying(sessionId, false, false)
            listener?.onLifecycleNotice("无法获取音频焦点，已暂停播放")
        }
    }

    fun prepareNextStandby(
        variantKey: String,
        streamUrl: String,
        cacheKey: String,
        headers: Map<String, String>
    ) {
        if (streamUrl.isBlank()) return
        if (hasFreshStandby(variantKey)) return
        val standbySlot = 1 - activeSlot
        val standbyP = ensureSlotPlayer(standbySlot)
        preparedNextVariantKey = variantKey
        preparedNextKey = cacheKey
        preparedNextUrl = streamUrl
        preparedNextAtMs = System.currentTimeMillis()
        isNextPrepared = false

        standbyP.stop()
        streamUrls[standbySlot] = streamUrl
        cacheKeys[standbySlot] = cacheKey
        sessionIds[standbySlot] = "standby::$cacheKey"

        val ms = Media3Caches.buildMediaSource(
            context = appContext,
            okHttpClient = okHttpClient,
            streamUrl = streamUrl,
            headers = headers,
            customCacheKey = cacheKey,
            bypassCache = false
        )
        standbyP.setMediaSource(ms)
        standbyP.volume = 0f
        standbyP.playWhenReady = false
        standbyP.prepare()

        // Attach to next page's PlayerView immediately if composed so frame 0 renders ahead of time
        standbyPlayerView?.takeIf { it !== activePlayerView }?.let { pv ->
            configurePlayerView(pv, resolveResizeMode(standbyFitMode, 0, 0))
            if (pv.player !== standbyP) {
                pv.player = standbyP
            }
        }

        // Also warm initial 800KB into writable temp cache for progressive streams
        // (HLS segments are already pre-buffered into temp cache by standbyP.prepare()).
        activeCacheWriter?.cancel()
        activeCacheWriter = null
        if (!Media3Caches.isHlsStream(streamUrl) && !prefetchExecutor.isShutdown) {
            runCatching {
                prefetchExecutor.execute {
                    runCatching {
                        val dsFactory = Media3Caches.buildTempCacheDataSourceFactory(
                            appContext,
                            okHttpClient,
                            headers
                        )
                        val dataSource = dsFactory.createDataSource()
                        val spec = DataSpec.Builder()
                            .setUri(Uri.parse(streamUrl))
                            .setKey(cacheKey)
                            .setPosition(0)
                            .setLength(800L * 1024L)
                            .build()
                        val writer = CacheWriter(dataSource, spec, null, null)
                        activeCacheWriter = writer
                        try {
                            writer.cache()
                        } finally {
                            if (activeCacheWriter === writer) {
                                activeCacheWriter = null
                            }
                        }
                    }
                }
            }
        }
    }

    private fun clearPreparedStandbyMetadata() {
        preparedNextVariantKey = null
        preparedNextKey = null
        preparedNextUrl = null
        preparedNextAtMs = 0L
        isNextPrepared = false
    }

    fun setPlaying(play: Boolean) {
        val activeP = players[activeSlot] ?: return
        if (play) {
            if (isInBackground) return
            pausedByLifecycle = false
            pausedByAudioFocus = false
            if (requestAudioFocus()) {
                activeP.volume = currentVolume
                activeP.play()
                startProgressTimer()
            }
        } else {
            pausedByLifecycle = false
            pausedByAudioFocus = false
            activeP.pause()
            stopProgressTimer()
        }
    }

    fun seekTo(seconds: Double) {
        players[activeSlot]?.seekTo((seconds.coerceAtLeast(0.0) * 1000.0).toLong())
    }

    fun setSpeed(speed: Float) {
        currentSpeed = speed
        players[activeSlot]?.playbackParameters = PlaybackParameters(speed)
    }

    fun setVolume(volume: Float) {
        currentVolume = volume.coerceIn(0f, 1f)
        if (!isDucking) {
            players[activeSlot]?.volume = currentVolume
        }
    }

    fun getCurrentSnapshot(sessionId: String): Pair<NativePlaybackPhase, Double>? {
        if (sessionId != sessionIds[activeSlot]) return null
        val activeP = players[activeSlot] ?: return null
        return mapPhase(activeP.playbackState) to (activeP.currentPosition / 1000.0)
    }

    fun onHostPause() {
        isInBackground = true
        val activeP = players[activeSlot]
        if (activeP != null && (activeP.isPlaying || activeP.playWhenReady)) {
            pausedByLifecycle = true
            activeP.pause()
            stopProgressTimer()
            listener?.onLifecycleNotice("已切至后台暂停")
        }
        abandonAudioFocus()
    }

    fun onHostResume() {
        isInBackground = false
        val activeP = players[activeSlot]
        if (pausedByLifecycle && activeP != null) {
            pausedByLifecycle = false
            if (requestAudioFocus()) {
                activeP.volume = currentVolume
                activeP.play()
                startProgressTimer()
            }
        }
    }

    fun stopAll() {
        activeCacheWriter?.cancel()
        activeCacheWriter = null
        stopProgressTimer()
        abandonAudioFocus()
        activePlayerView?.player = null
        activePlayerView = null
        standbyPlayerView?.player = null
        standbyPlayerView = null
        players.forEachIndexed { idx, p ->
            p?.stop()
            sessionIds[idx] = null
            streamUrls[idx] = null
        }
        clearPreparedStandbyMetadata()
    }

    fun releaseAll() {
        stopAll()
        prefetchExecutor.shutdownNow()
        players.forEachIndexed { idx, p ->
            p?.release()
            players[idx] = null
        }
    }

    private fun createSlotListener(slot: Int) = object : Player.Listener {
        override fun onPlaybackStateChanged(playbackState: Int) {
            val sid = sessionIds[slot] ?: return
            if (slot == activeSlot) {
                val phase = mapPhase(playbackState)
                if (phase == NativePlaybackPhase.READY && players[slot]?.isPlaying == true) {
                    startProgressTimer()
                } else if (phase == NativePlaybackPhase.IDLE || phase == NativePlaybackPhase.ENDED) {
                    stopProgressTimer()
                }
                listener?.onPlaybackPhase(sid, phase)
            } else if (playbackState == Player.STATE_READY) {
                isNextPrepared = true
            }
        }

        override fun onIsPlayingChanged(isPlaying: Boolean) {
            val sid = sessionIds[slot] ?: return
            val player = players[slot] ?: return
            if (slot == activeSlot) {
                if (isPlaying) startProgressTimer() else stopProgressTimer()
                listener?.onIsPlaying(sid, isPlaying, player.playWhenReady)
            }
        }

        override fun onRenderedFirstFrame() {
            val sid = sessionIds[slot] ?: return
            if (slot == activeSlot) {
                listener?.onFirstFrame(sid)
            }
        }

        override fun onVideoSizeChanged(videoSize: VideoSize) {
            val sid = sessionIds[slot] ?: return
            if (slot == activeSlot && videoSize.width > 0) {
                listener?.onVideoSize(sid, videoSize.width, videoSize.height)
            } else if (slot != activeSlot && videoSize.width > 0) {
                standbyPlayerView?.takeIf { it !== activePlayerView }?.let { pv ->
                    val targetResize = resolveResizeMode(standbyFitMode, videoSize.width, videoSize.height)
                    if (pv.resizeMode != targetResize) {
                        pv.resizeMode = targetResize
                    }
                }
            }
        }

        override fun onPlayerError(error: PlaybackException) {
            val sid = sessionIds[slot] ?: return
            if (slot == activeSlot) {
                stopProgressTimer()
                streamUrls[slot] = null
                listener?.onError(sid, classifyError(error))
            } else {
                streamUrls[slot] = null
                clearPreparedStandbyMetadata()
                if (standbyPlayerView !== activePlayerView) {
                    standbyPlayerView?.player = null
                }
            }
        }
    }

    private fun classifyError(error: PlaybackException): PlaybackFailureInfo {
        var httpStatus: Int? = null
        var cause: Throwable? = error
        var depth = 0
        while (cause != null && depth < 10) {
            if (cause is HttpDataSource.InvalidResponseCodeException) {
                httpStatus = cause.responseCode
                break
            }
            cause = cause.cause
            depth++
        }
        val msg = error.message ?: "视频播放失败"
        val isAuth = httpStatus in listOf(401, 403, 410) ||
            listOf("401", "403", "forbidden", "expired").any { msg.lowercase().contains(it) }
        val friendly = when {
            isAuth -> "播放地址鉴权已失效或被拦截"
            httpStatus != null -> "视频流返回 HTTP $httpStatus 错误"
            error.errorCode == PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_FAILED ||
                error.errorCode == PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_TIMEOUT -> "网络连接超时或中断"
            else -> msg
        }
        return PlaybackFailureInfo(friendly, httpStatus, isAuth)
    }

    private fun mapPhase(state: Int): NativePlaybackPhase = when (state) {
        Player.STATE_BUFFERING -> NativePlaybackPhase.BUFFERING
        Player.STATE_READY -> NativePlaybackPhase.READY
        Player.STATE_ENDED -> NativePlaybackPhase.ENDED
        else -> NativePlaybackPhase.IDLE
    }

    private fun requestAudioFocus(): Boolean {
        val am = audioManager ?: return true
        if (hasAudioFocus) return true
        val res = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val req = audioFocusRequest ?: AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN)
                .setAudioAttributes(
                    android.media.AudioAttributes.Builder()
                        .setUsage(android.media.AudioAttributes.USAGE_MEDIA)
                        .setContentType(android.media.AudioAttributes.CONTENT_TYPE_MOVIE)
                        .build()
                )
                .setWillPauseWhenDucked(false)
                .setOnAudioFocusChangeListener(audioFocusListener)
                .build()
                .also { audioFocusRequest = it }
            am.requestAudioFocus(req)
        } else {
            @Suppress("DEPRECATION")
            am.requestAudioFocus(audioFocusListener, AudioManager.STREAM_MUSIC, AudioManager.AUDIOFOCUS_GAIN)
        }
        hasAudioFocus = res == AudioManager.AUDIOFOCUS_REQUEST_GRANTED
        return hasAudioFocus
    }

    private fun abandonAudioFocus() {
        val am = audioManager ?: return
        hasAudioFocus = false
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            audioFocusRequest?.let { am.abandonAudioFocusRequest(it) }
        } else {
            @Suppress("DEPRECATION")
            am.abandonAudioFocus(audioFocusListener)
        }
    }

    private fun handleAudioFocusChange(focusChange: Int) {
        val activeP = players[activeSlot] ?: return
        when (focusChange) {
            AudioManager.AUDIOFOCUS_LOSS -> {
                hasAudioFocus = false
                pausedByAudioFocus = false
                if (activeP.isPlaying) {
                    activeP.pause()
                    stopProgressTimer()
                    listener?.onLifecycleNotice("音频焦点被其他应用占用")
                }
            }
            AudioManager.AUDIOFOCUS_LOSS_TRANSIENT -> {
                hasAudioFocus = false
                if (activeP.isPlaying || activeP.playWhenReady) {
                    pausedByAudioFocus = true
                    activeP.pause()
                    stopProgressTimer()
                }
            }
            AudioManager.AUDIOFOCUS_LOSS_TRANSIENT_CAN_DUCK -> {
                isDucking = true
                activeP.volume = (currentVolume * 0.25f).coerceAtLeast(0.05f)
            }
            AudioManager.AUDIOFOCUS_GAIN -> {
                hasAudioFocus = true
                isDucking = false
                activeP.volume = currentVolume
                if (pausedByAudioFocus && !isInBackground) {
                    pausedByAudioFocus = false
                    activeP.play()
                    startProgressTimer()
                }
            }
        }
    }

    fun triggerHaptic(type: String) {
        val vibrator: Vibrator? = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            (appContext.getSystemService(Context.VIBRATOR_MANAGER_SERVICE) as? VibratorManager)?.defaultVibrator
        } else {
            @Suppress("DEPRECATION")
            appContext.getSystemService(Context.VIBRATOR_SERVICE) as? Vibrator
        }
        if (vibrator?.hasVibrator() != true) return
        val ms = when (type) {
            "medium" -> 32L
            "selection" -> 18L
            else -> 15L
        }
        val amp = when (type) {
            "medium" -> 160
            "selection" -> 90
            else -> 75
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            vibrator.vibrate(VibrationEffect.createOneShot(ms, amp))
        } else {
            @Suppress("DEPRECATION")
            vibrator.vibrate(ms)
        }
    }
}
