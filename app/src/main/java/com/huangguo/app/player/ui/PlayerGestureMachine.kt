package com.huangguo.app.player.ui

import com.huangguo.app.data.model.FitMode
import kotlin.math.abs
import kotlin.math.hypot

enum class PlayerGestureMode {
    NONE,
    SEEK,
    BRIGHTNESS,
    VOLUME,
    EPISODE_PAGER,
    EPISODE_SWIPE,
    BOOST
}

enum class PlayerGestureUpAction {
    NONE,
    SINGLE_TAP_PENDING,
    DOUBLE_TAP,
    SEEK_COMMIT,
    LEVEL_END,
    BOOST_END,
    EPISODE_NEXT,
    EPISODE_PREV
}

/**
 * Pure Kotlin, JVM-testable unified player gesture state machine.
 *
 * Supports:
 * - Single tap: toggle player HUD controls
 * - Double tap: toggle play / pause
 * - Long press (420ms): temporary 2.0x speed boost, restored on release/cancel
 * - Horizontal drag: fine seek preview & commit
 * - Left-edge vertical drag (both portrait & landscape): screen brightness
 * - Right-edge vertical drag (both portrait & landscape): media volume
 * - Middle vertical drag:
 *   - Portrait: yields unconsumed to VerticalPager for friction-free episode flipping
 *   - Landscape: switches previous/next episode on release once threshold is reached
 */
class PlayerGestureMachine {
    private var downX = 0f
    private var downY = 0f
    private var lastX = 0f
    private var lastY = 0f
    private var lastTapX = 0f
    private var lastTapY = 0f
    private var lastTapAtMs = 0L

    var mode: PlayerGestureMode = PlayerGestureMode.NONE
        private set
    var active: Boolean = false
        private set

    fun onDown(x: Float, y: Float) {
        downX = x
        downY = y
        lastX = x
        lastY = y
        mode = PlayerGestureMode.NONE
        active = true
    }

    /**
     * Activates temporary 2.0x boost only if the finger stayed stationary until the long-press timer fired.
     */
    fun tryStartBoost(): Boolean {
        if (!active || mode != PlayerGestureMode.NONE) return false
        mode = PlayerGestureMode.BOOST
        return true
    }

    /**
     * Classifies pointer motion into a locked gesture mode once touch slop is exceeded.
     */
    fun onMove(
        x: Float,
        y: Float,
        containerWidthPx: Float,
        density: Float,
        isLandscape: Boolean
    ): PlayerGestureMode {
        if (!active) return PlayerGestureMode.NONE
        lastX = x
        lastY = y
        if (mode != PlayerGestureMode.NONE) return mode

        val dx = x - downX
        val dy = y - downY
        val dragSlop = maxOf(12f, 18f * density)
        if (abs(dx) < dragSlop && abs(dy) < dragSlop) {
            return PlayerGestureMode.NONE
        }

        mode = if (abs(dx) >= abs(dy) * DIRECTION_BIAS) {
            PlayerGestureMode.SEEK
        } else if (abs(dy) >= abs(dx) * DIRECTION_BIAS) {
            val edgeRatio = if (isLandscape) LANDSCAPE_EDGE_ZONE_RATIO else PORTRAIT_EDGE_ZONE_RATIO
            when {
                containerWidthPx > 0f && downX < containerWidthPx * edgeRatio -> PlayerGestureMode.BRIGHTNESS
                containerWidthPx > 0f && downX > containerWidthPx * (1f - edgeRatio) -> PlayerGestureMode.VOLUME
                isLandscape -> PlayerGestureMode.EPISODE_SWIPE
                else -> PlayerGestureMode.EPISODE_PAGER
            }
        } else {
            PlayerGestureMode.NONE
        }
        return mode
    }

    /**
     * Finalizes the gesture on pointer UP and returns the semantic action to perform.
     */
    fun onUp(
        x: Float,
        y: Float,
        density: Float,
        nowMs: Long
    ): PlayerGestureUpAction {
        if (!active) return PlayerGestureUpAction.NONE
        val finishedMode = mode
        val dy = y - downY
        active = false
        mode = PlayerGestureMode.NONE

        return when (finishedMode) {
            PlayerGestureMode.BOOST -> PlayerGestureUpAction.BOOST_END
            PlayerGestureMode.SEEK -> PlayerGestureUpAction.SEEK_COMMIT
            PlayerGestureMode.BRIGHTNESS, PlayerGestureMode.VOLUME -> PlayerGestureUpAction.LEVEL_END
            PlayerGestureMode.EPISODE_PAGER -> PlayerGestureUpAction.NONE
            PlayerGestureMode.EPISODE_SWIPE -> {
                val threshold = maxOf(56f, 64f * density)
                when {
                    dy <= -threshold -> PlayerGestureUpAction.EPISODE_NEXT
                    dy >= threshold -> PlayerGestureUpAction.EPISODE_PREV
                    else -> PlayerGestureUpAction.NONE
                }
            }
            PlayerGestureMode.NONE -> {
                val tapSlop = maxOf(48f, 64f * density)
                val isDoubleTap = lastTapAtMs > 0L &&
                    (nowMs - lastTapAtMs) in 1L..DOUBLE_TAP_MS &&
                    hypot((x - lastTapX).toDouble(), (y - lastTapY).toDouble()) <= tapSlop
                if (isDoubleTap) {
                    lastTapAtMs = 0L
                    PlayerGestureUpAction.DOUBLE_TAP
                } else {
                    lastTapAtMs = nowMs
                    lastTapX = x
                    lastTapY = y
                    PlayerGestureUpAction.SINGLE_TAP_PENDING
                }
            }
        }
    }

    /**
     * Cancels the current gesture (e.g., pointer canceled or intercepted).
     * Returns `true` if 2.0x boost was active and caller must restore normal speed.
     */
    fun cancel(): Boolean {
        val wasBoost = mode == PlayerGestureMode.BOOST
        active = false
        mode = PlayerGestureMode.NONE
        return wasBoost
    }

    fun currentDx(): Float = lastX - downX
    fun currentDy(): Float = lastY - downY

    companion object {
        const val LONG_PRESS_MS = 420L
        const val DOUBLE_TAP_MS = 250L
        const val PORTRAIT_EDGE_ZONE_RATIO = 0.24f
        const val LANDSCAPE_EDGE_ZONE_RATIO = 0.36f
        const val DIRECTION_BIAS = 1.35f

        /**
         * Computes fine horizontal seek target & delta in seconds.
         */
        fun computeSeekTarget(
            startSeconds: Double,
            totalDxPx: Float,
            containerWidthPx: Float,
            durationSeconds: Double
        ): Pair<Double, Double> {
            val safeWidth = containerWidthPx.coerceAtLeast(1f)
            val maxDur = durationSeconds.coerceAtLeast(1.0)
            val spanSeconds = (maxDur * 0.45).coerceIn(45.0, 120.0)
            val rawDelta = (totalDxPx / safeWidth) * spanSeconds
            val target = (startSeconds + rawDelta).coerceIn(0.0, maxDur)
            return target to (target - startSeconds)
        }

        /**
         * Computes vertical drag level fraction (upward drag increases value).
         */
        fun computeLevelFraction(
            startFraction: Float,
            totalDyPx: Float,
            containerHeightPx: Float,
            minFraction: Float = 0f
        ): Float {
            val safeHeight = (containerHeightPx * 0.62f).coerceAtLeast(1f)
            val delta = -totalDyPx / safeHeight
            return (startFraction + delta).coerceIn(minFraction, 1f)
        }

        /**
         * Quick 1-tap toggle between full frame display (CONTAIN) and edge-to-edge fill (COVER).
         */
        fun nextQuickFitMode(current: FitMode): FitMode = when (current) {
            FitMode.CONTAIN -> FitMode.COVER
            FitMode.COVER, FitMode.AUTO -> FitMode.CONTAIN
        }
    }
}
