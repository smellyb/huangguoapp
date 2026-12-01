package com.huangguo.app

import com.huangguo.app.core.network.PublishLinesClient
import com.huangguo.app.data.model.FitMode
import com.huangguo.app.data.model.OfficialCatalogDefaults
import com.huangguo.app.player.driver.PlayerUiState
import com.huangguo.app.player.ui.PlayerGestureMachine
import com.huangguo.app.player.ui.PlayerGestureMode
import com.huangguo.app.player.ui.PlayerGestureUpAction
import okhttp3.OkHttpClient
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.net.Proxy

class PlayerGestureAndDiscoveryTest {

    // ---- 1. Multi-Format Publish Page Auto-Discovery Tests ----

    @Test
    fun `default publish candidates span classic js, cloudflare pages, html mirrors, and gitlab readme`() {
        val client = PublishLinesClient(OkHttpClient.Builder().proxy(Proxy.NO_PROXY).build())
        val candidates = client.buildPublishCandidates(OfficialCatalogDefaults.PUBLISH_PAGE_URL)
        assertTrue(candidates.any { it.contains("huangguotv.github.io/publish.js") })
        assertTrue(candidates.any { it.contains("huangguoai.pages.dev/publish.js") })
        assertTrue(candidates.any { it.contains("huang-guo.pages.dev/publish.js") })
        assertTrue(candidates.any { it.contains("huangguo88.pages.dev/publish.js") })
        assertTrue(candidates.any { it.contains("huangguoai.ai/") })
        assertTrue(candidates.any { it.contains("hgai15.com/") })
        assertTrue(candidates.any { it.contains("gitlab.com/huangguotv") })
    }

    @Test
    fun `wildcard cloudflare pages publish js expands base domains with subdomains`() {
        val client = PublishLinesClient(OkHttpClient.Builder().proxy(Proxy.NO_PROXY).build())
        val js = """
            const urls = ['zekpkeusp.cc', 'kplsifomz.cc', 'huangguoai.com'];
            const subdomains = ['aa11', 'bb22', 'cc33', 'dd44'];
        """.trimIndent()

        val parsed = client.parsePublishContent(js, "https://huangguoai.pages.dev/publish.js")
        assertNotNull(parsed)
        val (direct, perm, format) = parsed!!
        assertEquals("wildcard-js", format)
        assertEquals(4, direct.size)
        assertEquals("https://aa11.zekpkeusp.cc", direct[0].url)
        assertEquals("https://bb22.zekpkeusp.cc", direct[1].url)
        assertEquals("https://cc33.kplsifomz.cc", direct[2].url)
        assertEquals("https://dd44.kplsifomz.cc", direct[3].url)
        assertEquals(1, perm.size)
        assertEquals("https://huangguoai.com", perm[0].url)
    }

    @Test
    fun `html data-url mirror extracts direct and permanent lines`() {
        val client = PublishLinesClient(OkHttpClient.Builder().proxy(Proxy.NO_PROXY).build())
        val html = """
            <html><body>
              <a class="line" data-url="https://fast1.zekpkeusp.cc/home">线路1</a>
              <a class="line" data-url="https://fast2.kplsifomz.cc">线路2</a>
              <a class="main" data-url="https://huangguoai.com/">主站</a>
              <a class="social" data-url="https://t.me/huangguofans">TG</a>
            </body></html>
        """.trimIndent()

        val parsed = client.parsePublishContent(html, "https://huangguoai.ai/")
        assertNotNull(parsed)
        val (direct, perm, format) = parsed!!
        assertEquals("html-mirror", format)
        assertEquals(listOf("https://fast1.zekpkeusp.cc", "https://fast2.kplsifomz.cc"), direct.map { it.url })
        assertEquals(listOf("https://huangguoai.com"), perm.map { it.url })
    }

    @Test
    fun `plain text readme link scan extracts site origins and filters social and asset links`() {
        val client = PublishLinesClient(OkHttpClient.Builder().proxy(Proxy.NO_PROXY).build())
        val readme = """
            # 黄果最新地址
            主站: https://huangguoai.com/
            备用: https://hgai28.com
            直连: https://zv8c.zekpkeusp.cc/app
            图标: https://cdn.example.com/logo.png
            TG群: https://t.me/huangguofans
            仓库: https://github.com/huangguotv/huangguotv
        """.trimIndent()

        val parsed = client.parsePublishContent(readme, "https://gitlab.com/huangguotv/huangguotv/-/raw/main/README.md")
        assertNotNull(parsed)
        val (direct, perm, format) = parsed!!
        assertEquals("link-scan", format)
        assertEquals(listOf("https://zv8c.zekpkeusp.cc"), direct.map { it.url })
        assertEquals(listOf("https://huangguoai.com", "https://hgai28.com"), perm.map { it.url })
    }

    // ---- 2. Player Gesture State Machine Tests ----

    @Test
    fun `single tap and double tap classification respects timing and distance`() {
        val machine = PlayerGestureMachine()
        machine.onDown(500f, 800f)
        assertEquals(PlayerGestureUpAction.SINGLE_TAP_PENDING, machine.onUp(502f, 801f, 3f, 1000L))

        // Second tap within 250ms & nearby -> DOUBLE_TAP
        machine.onDown(510f, 805f)
        assertEquals(PlayerGestureUpAction.DOUBLE_TAP, machine.onUp(512f, 806f, 3f, 1180L))

        // Third tap right after double-tap starts fresh -> SINGLE_TAP_PENDING
        machine.onDown(510f, 805f)
        assertEquals(PlayerGestureUpAction.SINGLE_TAP_PENDING, machine.onUp(510f, 805f, 3f, 1280L))

        // Tap too far away -> SINGLE_TAP_PENDING
        machine.onDown(100f, 100f)
        assertEquals(PlayerGestureUpAction.SINGLE_TAP_PENDING, machine.onUp(100f, 100f, 3f, 1380L))
    }

    @Test
    fun `long press activates temporary 2x boost and restores on release or cancel`() {
        val machine = PlayerGestureMachine()
        machine.onDown(500f, 900f)
        assertTrue(machine.tryStartBoost())
        assertEquals(PlayerGestureMode.BOOST, machine.mode)
        // Moving while boosting stays locked in BOOST
        assertEquals(PlayerGestureMode.BOOST, machine.onMove(700f, 900f, 1080f, 3f, false))
        assertEquals(PlayerGestureUpAction.BOOST_END, machine.onUp(700f, 900f, 3f, 2000L))

        // Cancel while boosting returns true so caller restores speed
        machine.onDown(500f, 900f)
        assertTrue(machine.tryStartBoost())
        assertTrue(machine.cancel())
        assertFalse(machine.active)
    }

    @Test
    fun `horizontal drag classifies as SEEK and computes clamped seek target`() {
        val machine = PlayerGestureMachine()
        machine.onDown(400f, 900f)
        assertEquals(PlayerGestureMode.SEEK, machine.onMove(520f, 910f, 1080f, 3f, false))
        assertFalse(machine.tryStartBoost()) // cannot enter boost once dragging
        assertEquals(PlayerGestureUpAction.SEEK_COMMIT, machine.onUp(520f, 910f, 3f, 2000L))

        val (target, delta) = PlayerGestureMachine.computeSeekTarget(
            startSeconds = 30.0,
            totalDxPx = 270f,
            containerWidthPx = 1080f,
            durationSeconds = 200.0
        )
        assertEquals(52.5, target, 0.01)
        assertEquals(22.5, delta, 0.01)
    }

    @Test
    fun `vertical drag classifies edge brightness and volume in portrait and yields center to pager`() {
        val machine = PlayerGestureMachine()

        // Left edge in portrait -> BRIGHTNESS
        machine.onDown(100f, 900f)
        assertEquals(PlayerGestureMode.BRIGHTNESS, machine.onMove(104f, 780f, 1080f, 3f, false))
        assertEquals(PlayerGestureUpAction.LEVEL_END, machine.onUp(104f, 780f, 3f, 1000L))

        // Right edge in portrait -> VOLUME
        machine.onDown(980f, 900f)
        assertEquals(PlayerGestureMode.VOLUME, machine.onMove(976f, 780f, 1080f, 3f, false))
        assertEquals(PlayerGestureUpAction.LEVEL_END, machine.onUp(976f, 780f, 3f, 1200L))

        // Middle zone in portrait -> EPISODE_PAGER (yield to VerticalPager)
        machine.onDown(540f, 900f)
        assertEquals(PlayerGestureMode.EPISODE_PAGER, machine.onMove(545f, 780f, 1080f, 3f, false))
        assertEquals(PlayerGestureUpAction.NONE, machine.onUp(545f, 780f, 3f, 1400L))
    }

    @Test
    fun `landscape middle vertical swipe triggers next and previous episode`() {
        val machine = PlayerGestureMachine()

        // Swipe up in landscape center -> EPISODE_NEXT
        machine.onDown(960f, 600f)
        assertEquals(PlayerGestureMode.EPISODE_SWIPE, machine.onMove(962f, 360f, 1920f, 3f, true))
        assertEquals(PlayerGestureUpAction.EPISODE_NEXT, machine.onUp(962f, 360f, 3f, 1000L))

        // Swipe down in landscape center -> EPISODE_PREV
        machine.onDown(960f, 400f)
        assertEquals(PlayerGestureMode.EPISODE_SWIPE, machine.onMove(958f, 660f, 1920f, 3f, true))
        assertEquals(PlayerGestureUpAction.EPISODE_PREV, machine.onUp(958f, 660f, 3f, 1500L))
    }

    @Test
    fun `player defaults to full frame display CONTAIN and quick toggle switches between CONTAIN and COVER`() {
        assertEquals(FitMode.CONTAIN, PlayerUiState().fitMode)
        assertEquals("完整显示", FitMode.CONTAIN.label)
        assertEquals(FitMode.COVER, PlayerGestureMachine.nextQuickFitMode(FitMode.CONTAIN))
        assertEquals(FitMode.CONTAIN, PlayerGestureMachine.nextQuickFitMode(FitMode.COVER))
        assertEquals(FitMode.CONTAIN, PlayerGestureMachine.nextQuickFitMode(FitMode.AUTO))

        // Upward drag increases level fraction and clamps safely
        assertTrue(PlayerGestureMachine.computeLevelFraction(0.5f, -200f, 1000f) > 0.5f)
        assertEquals(1f, PlayerGestureMachine.computeLevelFraction(0.9f, -500f, 1000f), 0.001f)
        assertEquals(0.03f, PlayerGestureMachine.computeLevelFraction(0.1f, 500f, 1000f, minFraction = 0.03f), 0.001f)
    }
}
