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

    private var preparedNextKey: String? = null
    private var preparedNextUrl: String? = null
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
        if (activePlayerView !== view) {
            activePlayerView?.player = null
            activePlayerView = view
        }
        view?.apply {
            if (useController) useController = false
            setKeepContentOnPlayerReset(true)
            setShutterBackgroundColor(android.graphics.Color.BLACK)
            overlayFrameLayout?.background = null
            adViewGroup.background = null
            val targetResize = resolveResizeMode(fitMode, videoWidth, videoHeight)
            if (resizeMode != targetResize) {
                resizeMode = targetResize
            }
            val targetPlayer = ensureSlotPlayer(activeSlot)
            if (player !== targetPlayer) {
                player = targetPlayer
            }
        }
    }

    fun detachPlayerView(view: PlayerView) {
        if (view.player != null) {
            view.player = null
        }
        if (activePlayerView === view) {
            activePlayerView = null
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

    fun playStream(
        sessionId: String,
        streamUrl: String,
        cacheKey: String,
        headers: Map<String, String>,
        startSeconds: Double,
        autoPlay: Boolean,
        speed: Float,
        forceReload: Boolean
    ) {
        currentSpeed = speed
        val shouldPlayNow = autoPlay && !isInBackground
        val activeP = ensureSlotPlayer(activeSlot)
        val standbySlot = 1 - activeSlot
        val standbyP = players[standbySlot]

        // 0ms seamless flip if standby slot already pre-rendered this exact cacheKey & stream
        if (!forceReload && standbyP != null && cacheKey == preparedNextKey && streamUrl == preparedNextUrl && isNextPrepared) {
            activeSlot = standbySlot
            sessionIds[activeSlot] = sessionId
            if (startSeconds > 0.0) standbyP.seekTo((startSeconds * 1000.0).toLong())
            activeP.stop()
            activePlayerView?.player = standbyP

            val focusOk = if (shouldPlayNow) requestAudioFocus() else false
            pausedByLifecycle = false
            pausedByAudioFocus = false
            standbyP.volume = currentVolume
            standbyP.playbackParameters = PlaybackParameters(currentSpeed)
            val willPlay = shouldPlayNow && focusOk
            standbyP.playWhenReady = willPlay
            if (willPlay) startProgressTimer()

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
            listener?.onPlaybackPhase(sessionId, mapPhase(standbyP.playbackState))
            listener?.onFirstFrame(sessionId)
            listener?.onIsPlaying(sessionId, willPlay, willPlay)
            if (shouldPlayNow && !focusOk) {
                listener?.onLifecycleNotice("无法获取音频焦点，已暂停播放")
            }

            preparedNextKey = null
            preparedNextUrl = null
            isNextPrepared = false
            triggerHaptic("light")
            return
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
        activePlayerView?.player = activeP
        if (shouldPlayNow && !focusOk) {
            listener?.onIsPlaying(sessionId, false, false)
            listener?.onLifecycleNotice("无法获取音频焦点，已暂停播放")
        }
    }

    fun prepareNextStandby(
        streamUrl: String,
        cacheKey: String,
        headers: Map<String, String>
    ) {
        if (streamUrl.isBlank()) return
        if (cacheKey == preparedNextKey && streamUrl == preparedNextUrl) return
        val standbySlot = 1 - activeSlot
        val standbyP = ensureSlotPlayer(standbySlot)
        preparedNextKey = cacheKey
        preparedNextUrl = streamUrl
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
        players.forEachIndexed { idx, p ->
            p?.stop()
            sessionIds[idx] = null
            streamUrls[idx] = null
        }
        preparedNextKey = null
        preparedNextUrl = null
        isNextPrepared = false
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
                preparedNextKey = null
                preparedNextUrl = null
                isNextPrepared = false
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
