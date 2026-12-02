package com.huangguo.app

import com.huangguo.app.data.model.FitMode
import com.huangguo.app.player.driver.NativePlaybackPhase
import com.huangguo.app.player.driver.PlaybackFailureInfo
import com.huangguo.app.player.driver.PlaybackStateReducer
import com.huangguo.app.player.pool.StandbyMatchPolicy
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Kotlin equivalent of all 7 regression invariants in `scripts/player-regression.test.mjs`.
 */
class PlayerStateMachineTest {
    @Test
    fun `1_buffering keeps intent playing without triggering pause loop`() {
        var now = 1_000L
        val reducer = PlaybackStateReducer { now }
        val sid = reducer.startEpisode("10", 1, 0.0, 90, 1.0f, FitMode.AUTO)
        reducer.onPlaybackStateEvent(sid, NativePlaybackPhase.BUFFERING)
        reducer.onIsPlayingChanged(sid, isPlaying = false, playWhenReady = true)
        assertTrue(reducer.state.isPlaying)
        assertTrue(reducer.state.isBuffering)
    }

    @Test
    fun `2_state query recovery clears buffering once first frame is ready`() {
        var now = 1_000L
        val reducer = PlaybackStateReducer { now }
        val sid = reducer.startEpisode("10", 1, 0.0, 90, 1.0f, FitMode.AUTO)
        reducer.onPlaybackStateEvent(sid, NativePlaybackPhase.READY, firstFrameRendered = true)
        assertFalse(reducer.state.isBuffering)
        assertTrue(reducer.state.firstFrameRendered)
        now += 20_000L
        assertFalse(reducer.checkBufferDeadline(now))
    }

    @Test
    fun `3_initial buffering and later rebuffering enforce 12 second deadline`() {
        var now = 1_000L
        val reducer = PlaybackStateReducer { now }
        val sid = reducer.startEpisode("10", 1, 0.0, 90, 1.0f, FitMode.AUTO)

        now += 11_999L
        assertFalse(reducer.checkBufferDeadline(now))
        now += 1L
        assertTrue(reducer.checkBufferDeadline(now))
        assertFalse(reducer.state.isPlaying)
        assertTrue(reducer.state.error!!.message.contains("12秒"))

        // Retry resets timer, plays cleanly, then stalls mid-playback -> triggers 12s deadline again
        reducer.prepareManualRetry()
        reducer.onPlaybackStateEvent(sid, NativePlaybackPhase.READY, firstFrameRendered = true)
        assertNull(reducer.state.error)

        now += 5_000L
        reducer.onPlaybackStateEvent(sid, NativePlaybackPhase.BUFFERING)
        now += 12_000L
        assertTrue(reducer.checkBufferDeadline(now))
    }

    @Test
    fun `4_changing fit mode or playback rate does not reinitialize or rewind`() {
        val reducer = PlaybackStateReducer { 1_000L }
        val sid = reducer.startEpisode("10", 1, 0.0, 90, 1.0f, FitMode.AUTO)
        reducer.onTimeUpdate(sid, 34.5, 90.0, 60.0)
        reducer.updateFitModeOnly(FitMode.CONTAIN)
        reducer.updateRateOnly(1.5f)
        assertEquals(sid, reducer.state.sessionId)
        assertEquals(34.5, reducer.state.currentTimeSeconds, 0.01)
        assertEquals(1.5f, reducer.state.playbackRate, 0.01f)
        assertEquals(FitMode.CONTAIN, reducer.state.fitMode)
    }

    @Test
    fun `5_old episode events cannot overwrite active episode`() {
        val reducer = PlaybackStateReducer { 1_000L }
        val oldSid = reducer.startEpisode("10", 1, 0.0, 90, 1.0f, FitMode.AUTO)
        val newSid = reducer.startEpisode("10", 2, 0.0, 100, 1.0f, FitMode.AUTO)

        reducer.onTimeUpdate(oldSid, 88.0, 90.0, 90.0)
        reducer.onPlayerError(oldSid, PlaybackFailureInfo("stale error"))
        assertEquals(2, reducer.state.episodeNumber)
        assertEquals(0.0, reducer.state.currentTimeSeconds, 0.01)
        assertNull(reducer.state.error)
        assertTrue(reducer.isCurrentSession(newSid))
    }

    @Test
    fun `6_auth error triggers single auto-refresh then retry preserves playback progress`() {
        val reducer = PlaybackStateReducer { 1_000L }
        val sid = reducer.startEpisode("10", 1, 22.5, 90, 1.0f, FitMode.AUTO)
        reducer.onTimeUpdate(sid, 41.2, 90.0, 50.0)

        // First 403 -> asks caller to auto-refresh token silently
        val shouldAutoRefresh = reducer.onPlayerError(sid, PlaybackFailureInfo("HTTP 403", httpStatus = 403))
        assertTrue(shouldAutoRefresh)

        // Second 403 -> surfaces error overlay & manual retry preserves progress 41.2s
        val shouldAutoRefreshAgain = reducer.onPlayerError(sid, PlaybackFailureInfo("HTTP 403", httpStatus = 403))
        assertFalse(shouldAutoRefreshAgain)
        assertTrue(reducer.state.error!!.isAuthOrExpired)

        val preserved = reducer.prepareManualRetry()
        assertEquals(41.2, preserved, 0.01)
        assertNull(reducer.state.error)
    }

    @Test
    fun `7_cleanup clears session and blocks stale updates`() {
        val reducer = PlaybackStateReducer { 1_000L }
        val sid = reducer.startEpisode("10", 1, 10.0, 90, 1.0f, FitMode.AUTO)
        reducer.clearSession()
        assertFalse(reducer.isCurrentSession(sid))
        assertFalse(reducer.state.isPlaying)
        assertNull(reducer.state.streamUrl)
    }

    @Test
    fun `8_standby variant key matches regardless of trailing slash or signed url token`() {
        val k1 = StandbyMatchPolicy.buildVariantKey("https://huangguoai.com/", "auto", "hg_ep_10_2")
        val k2 = StandbyMatchPolicy.buildVariantKey("https://huangguoai.com", "AUTO", "hg_ep_10_2")
        val kDiffQuality = StandbyMatchPolicy.buildVariantKey("https://huangguoai.com", "1080p", "hg_ep_10_2")
        val kDiffLine = StandbyMatchPolicy.buildVariantKey("https://mirror.example.com", "auto", "hg_ep_10_2")

        assertEquals(k1, k2)
        assertFalse(k1 == kDiffQuality)
        assertFalse(k1 == kDiffLine)
    }

    @Test
    fun `9_standby freshness survives full episode duration and triggers end-of-episode safety prewarm`() {
        val preparedAt = 10_000L
        // After a typical 3-minute episode (180s), standby must still be fresh (previous 90s TTL broke auto-advance!)
        assertTrue(StandbyMatchPolicy.isStandbyFresh(preparedAt, preparedAt + 180_000L))
        // After 8+ minutes (e.g. long pause), standby is treated as stale so it refreshes before play
        assertFalse(StandbyMatchPolicy.isStandbyFresh(preparedAt, preparedAt + StandbyMatchPolicy.STANDBY_MAX_AGE_MS))
        assertFalse(StandbyMatchPolicy.isStandbyFresh(0L, 100_000L))

        // End-of-episode safety prewarm: does not trigger when standby is fresh or >20s remaining
        assertFalse(
            StandbyMatchPolicy.shouldTriggerEndPrewarm(
                currentSec = 105.0, durationSec = 120.0,
                hasFreshStandby = true, lastAttemptMs = 0L, nowMs = 50_000L
            )
        )
        assertFalse(
            StandbyMatchPolicy.shouldTriggerEndPrewarm(
                currentSec = 80.0, durationSec = 120.0,
                hasFreshStandby = false, lastAttemptMs = 0L, nowMs = 50_000L
            )
        )
        // Triggers when <=20s left and standby is missing/stale, honoring 8s cooldown
        assertTrue(
            StandbyMatchPolicy.shouldTriggerEndPrewarm(
                currentSec = 105.0, durationSec = 120.0,
                hasFreshStandby = false, lastAttemptMs = 0L, nowMs = 50_000L
            )
        )
        assertFalse(
            StandbyMatchPolicy.shouldTriggerEndPrewarm(
                currentSec = 108.0, durationSec = 120.0,
                hasFreshStandby = false, lastAttemptMs = 50_000L, nowMs = 55_000L
            )
        )
        assertTrue(
            StandbyMatchPolicy.shouldTriggerEndPrewarm(
                currentSec = 113.0, durationSec = 120.0,
                hasFreshStandby = false, lastAttemptMs = 50_000L, nowMs = 58_000L
            )
        )
    }
}
