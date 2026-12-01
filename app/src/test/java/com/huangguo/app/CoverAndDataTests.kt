package com.huangguo.app

import com.huangguo.app.core.crypto.CoverCipher
import com.huangguo.app.core.crypto.ImageDecryptInterceptor
import com.huangguo.app.core.database.FollowedDramaEntity
import com.huangguo.app.core.database.WatchHistoryEntity
import com.huangguo.app.core.network.PublishLinesClient
import com.huangguo.app.data.model.Drama
import com.huangguo.app.data.model.DramaCategory
import com.huangguo.app.data.model.HuangguoVideoItem
import com.huangguo.app.data.model.OfficialCatalogDefaults
import com.huangguo.app.data.model.RankingType
import com.huangguo.app.data.parser.DramaMapper
import com.huangguo.app.data.parser.HomeHtmlFallback
import com.huangguo.app.data.repository.CatalogRepository
import com.huangguo.app.data.repository.LibraryRepository
import com.huangguo.app.data.repository.UpdateRepository
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException
import java.net.Proxy
import javax.crypto.Cipher
import javax.crypto.spec.IvParameterSpec
import javax.crypto.spec.SecretKeySpec

class CoverAndDataTests {
    @Test
    fun `plain jpeg magic bytes bypass decryption`() {
        val fakeJpeg = byteArrayOf(
            0xFF.toByte(), 0xD8.toByte(), 0xFF.toByte(), 0xE0.toByte(),
            1, 2, 3, 4, 5, 6, 7, 8
        )
        assertEquals("image/jpeg", CoverCipher.sniffPlainImageMime(fakeJpeg))
        assertArrayEquals(fakeJpeg, CoverCipher.decryptIfNeeded(fakeJpeg))
    }

    @Test
    fun `aes-128-cbc cipher image decrypts cleanly back to png`() {
        val plainPng = byteArrayOf(
            0x89.toByte(), 'P'.code.toByte(), 'N'.code.toByte(), 'G'.code.toByte(),
            0x0D, 0x0A, 0x1A, 0x0A, 1, 2, 3, 4, 5, 6, 7, 8
        )
        val cipher = Cipher.getInstance("AES/CBC/NoPadding").apply {
            init(
                Cipher.ENCRYPT_MODE,
                SecretKeySpec("f5d965df75336270".toByteArray(), "AES"),
                IvParameterSpec("97b60394abc2fbe1".toByteArray())
            )
        }
        val encrypted = cipher.doFinal(plainPng)
        assertEquals("", CoverCipher.sniffPlainImageMime(encrypted))
        val decrypted = CoverCipher.decryptIfNeeded(encrypted)
        assertArrayEquals(plainPng, decrypted)
        assertEquals("image/png", CoverCipher.sniffPlainImageMime(decrypted))
    }

    @Test
    fun `semver comparator orders release tags properly`() {
        assertTrue(UpdateRepository.compareSemver("3.0.0", "2.5.0") > 0)
        assertTrue(UpdateRepository.compareSemver("v3.0.1", "3.0.0") > 0)
        assertEquals(0, UpdateRepository.compareSemver("v3.0.0", "3.0.0"))
        assertTrue(UpdateRepository.compareSemver("2.5.9", "3.0.0") < 0)
        assertEquals(
            "3.0.0",
            UpdateRepository.extractVersionNameFromGradle("defaultConfig {\n  versionName \"3.0.0\"\n}")
        )
        assertEquals(
            "3.1.2",
            UpdateRepository.extractVersionNameFromGradle("versionName = 'v3.1.2'")
        )
    }

    @Test
    fun `follow update detection compares watched episode vs live updated episodes`() {
        val snap = FollowedDramaEntity(
            dramaId = "100", title = "测试短剧", posterUrl = "",
            category = "短剧", genresJson = "[]", totalEpisodes = 10, updatedEpisodes = 10,
            status = "连载中", tagline = "", studio = "", synopsis = "", addedAt = 1L, updatedAt = 1L
        )
        val hist = WatchHistoryEntity(
            dramaId = "100", episodeNumber = 8, progressSeconds = 30.0, durationSeconds = 90.0,
            updatedAt = 2L, title = "测试短剧", posterUrl = "", category = "短剧",
            totalEpisodes = 10, updatedEpisodes = 10, genresJson = "[]", status = "连载中"
        )
        val liveMore = Drama(id = "100", title = "测试短剧", updatedEpisodes = 12, totalEpisodes = 12)
        assertEquals("有新集 · 更新至第 12 集", LibraryRepository.detectFollowUpdateBadge(liveMore, snap, hist))

        val histUpToDate = hist.copy(episodeNumber = 12)
        assertNull(LibraryRepository.detectFollowUpdateBadge(liveMore, snap, histUpToDate))
    }

    @Test
    fun `html fallback parses section cards without fabricating missing scores`() {
        val html = """
            <section class="hg-section"><h2>黄果原创</h2>
            <div class="hg-drama-card" data-track-item-id="999" data-track-item-name="测试原创剧">
              <img data-src="/cover/test.jpg" alt="测试原创剧" />
              <span class="hg-drama-card__episode">更新至12集</span>
            </div></div></div></section>
        """.trimIndent()
        val parsed = HomeHtmlFallback.parseHomeSectionsFromHtml(html)
        assertFalse(parsed == null)
        assertEquals(1, parsed!!.original.size)
        assertEquals("999", parsed.original[0].id)
        assertEquals(DramaCategory.ORIGINAL, parsed.original[0].category)
        assertNull(parsed.original[0].rating)
        assertNull(parsed.original[0].heatScore)
        assertEquals("${OfficialCatalogDefaults.DEFAULT_IMAGE_CDN}/cover/test.jpg", parsed.original[0].posterUrl)
    }

    @Test
    fun `semver comparator handles prerelease ordering properly`() {
        assertTrue(UpdateRepository.compareSemver("3.0.0-beta.1", "3.0.0") < 0)
        assertTrue(UpdateRepository.compareSemver("3.0.0", "3.0.0-beta.1") > 0)
        assertTrue(UpdateRepository.compareSemver("3.0.0-alpha.1", "3.0.0-beta.1") < 0)
        assertTrue(UpdateRepository.compareSemver("3.0.0-rc.2", "3.0.0-rc.10") < 0)
        assertEquals(0, UpdateRepository.compareSemver("3.0.0-beta.1", "v3.0.0-beta.1"))
    }

    @Test
    fun `image decrypt interceptor handles empty body without consumed-body crash and rejects html`() {
        val server = MockWebServer()
        server.enqueue(MockResponse().setResponseCode(200).setBody(""))
        server.enqueue(
            MockResponse()
                .setResponseCode(200)
                .addHeader("Content-Type", "application/octet-stream")
                .setBody("\uFEFF  <!DOCTYPE html><html><body>Access Denied</body></html>")
        )
        server.start()
        try {
            val client = OkHttpClient.Builder()
                .proxy(Proxy.NO_PROXY)
                .addInterceptor(ImageDecryptInterceptor())
                .build()

            client.newCall(Request.Builder().url(server.url("/empty.jpg")).build()).execute().use { resp ->
                assertEquals(200, resp.code)
                assertEquals(0, resp.body?.bytes()?.size)
            }

            assertThrows(IOException::class.java) {
                client.newCall(Request.Builder().url(server.url("/blocked.jpg")).build()).execute().close()
            }
        } finally {
            server.shutdown()
        }
    }

    @Test
    fun `drama mapper generates deterministic non-blank fallback id when source ids are missing`() {
        val raw = HuangguoVideoItem(
            title = "无ID测试剧",
            totalEpisodes = 12
        )
        val first = DramaMapper.transformVideoItem(raw)
        val second = DramaMapper.transformVideoItem(raw)
        assertTrue(first.id.isNotBlank())
        assertEquals(first.id, second.id)
    }

    @Test
    fun `publish script parser supports const let var and trailing commas`() {
        val script = """
            let SPEED_LINES = [
              { name: '极速一', url: 'https://fast1.example.com/', },
            ];
            const PERMANENT_DOMAINS = [
              { name: '主站一', url: 'https://main1.example.com' },
            ];
        """.trimIndent()
        val client = PublishLinesClient(OkHttpClient.Builder().proxy(Proxy.NO_PROXY).build())
        val parsed = client.parsePublishScript(script)
        assertFalse(parsed == null)
        assertEquals(1, parsed!!.first.size)
        assertEquals("https://fast1.example.com", parsed.first[0].url)
        assertEquals(1, parsed.second.size)
        assertEquals("https://main1.example.com", parsed.second[0].url)
    }

    @Test
    fun `ranking endpoint routes map cleanly and align official tabs`() {
        assertEquals(5, RankingType.entries.size)
        assertEquals("hot", RankingType.HOT.apiKey)
        assertEquals(listOf(RankingType.HOT, RankingType.RECOMMEND, RankingType.POTENTIAL), RankingType.OFFICIAL_TABS)
        assertEquals("飙升榜", RankingType.POTENTIAL.label)
        assertEquals("AI短剧", DramaCategory.DUANJU.displayName)
        assertEquals("AI漫剧", DramaCategory.MANJU.displayName)
        assertEquals(DramaCategory.DUANJU, DramaCategory.fromName("短剧"))
        assertEquals(DramaCategory.MANJU, DramaCategory.fromName("漫剧"))
        assertEquals(20, OfficialCatalogDefaults.POPULAR_TAGS.size)
        assertEquals("现代", OfficialCatalogDefaults.POPULAR_TAGS.first())
        assertEquals("年下", OfficialCatalogDefaults.POPULAR_TAGS.last())
    }

    @Test
    fun `custom publish page URL generates publish js and html candidates cleanly`() {
        val client = PublishLinesClient(OkHttpClient.Builder().proxy(Proxy.NO_PROXY).build())
        val fromRoot = client.buildPublishCandidates("https://custom.example.com/hub/")
        assertEquals("https://custom.example.com/hub/publish.js", fromRoot[0])
        assertEquals("https://custom.example.com/hub/", fromRoot[1])

        val fromDirectJs = client.buildPublishCandidates("https://custom.example.com/assets/publish.js?v=2")
        assertEquals("https://custom.example.com/assets/publish.js?v=2", fromDirectJs[0])

        val html = """<html><head><script src="./js/publish.js?t=123"></script></head></html>"""
        assertEquals(
            "https://custom.example.com/hub/js/publish.js?t=123",
            client.extractPublishScriptUrlFromHtml("https://custom.example.com/hub/", html)
        )
    }

    @Test
    fun `channel panel html parser isolates requested or active panel and ignores hidden panels`() {
        val html = """
            <main>
              <div class="hg-card-grid" data-channel-panel="latest" data-panel-total="1706" hidden="">
                <div class="hg-drama-card" data-track-item-id="101" data-track-item-name="最新第一部">
                  <div><div><img data-src="/c/101.jpg" alt="最新第一部" /></div></div>
                </div>
              </div>
              <div class="hg-card-grid" data-channel-panel="hot" data-panel-total="1873" hidden>
                <div class="hg-drama-card" data-track-item-id="202" data-track-item-name="热播第一部">
                  <div><div><img data-src="/c/202.jpg" alt="热播第一部" /></div></div>
                </div>
              </div>
              <div class="hg-card-grid is-active" data-channel-panel="random" data-panel-total="1873">
                <div class="hg-drama-card" data-track-item-id="303" data-track-item-name="随机推荐第一部">
                  <div><div><img data-src="/c/303.jpg" alt="随机推荐第一部" /></div></div>
                </div>
              </div>
            </main>
        """.trimIndent()

        val randomPanel = HomeHtmlFallback.parseChannelPanelFromHtml(html, panelName = "random", defaultCategory = DramaCategory.DUANJU)
        assertEquals(listOf("303"), randomPanel.dramas.map { it.id })
        assertEquals("随机推荐第一部", randomPanel.dramas.first().title)
        assertEquals(1873, randomPanel.total)

        val latestPanel = HomeHtmlFallback.parseChannelPanelFromHtml(html, panelName = "latest", defaultCategory = DramaCategory.DUANJU)
        assertEquals(listOf("101"), latestPanel.dramas.map { it.id })
        assertEquals(1706, latestPanel.total)

        val autoActive = HomeHtmlFallback.parseChannelPanelFromHtml(html, panelName = null, defaultCategory = DramaCategory.DUANJU)
        assertEquals(listOf("303"), autoActive.dramas.map { it.id })
    }

    @Test
    fun `tag page fallback isolates active grid and extracts total count`() {
        val html = """
            <section>
              <p>现代 · 共 904 部</p>
              <div class="hg-card-grid is-active">
                <div class="hg-drama-card" data-track-item-id="501" data-track-item-name="标签页第一部">
                  <div><div><img data-src="/c/501.jpg" alt="标签页第一部" /></div></div>
                </div>
              </div>
              <aside>
                <div class="hg-drama-card" data-track-item-id="999" data-track-item-name="侧边栏干扰项">
                  <div><div><img data-src="/c/999.jpg" alt="侧边栏干扰项" /></div></div>
                </div>
              </aside>
            </section>
        """.trimIndent()

        val result = HomeHtmlFallback.parseTagPageFallback(html, tagName = "现代", slug = "xiandai")
        assertFalse(result == null)
        assertEquals(904, result!!.totalCount)
        assertEquals(listOf("501"), result.dramas.map { it.id })
    }

    @Test
    fun `channel html specs and tag sort api urls align with live website routes`() {
        val origAll = CatalogRepository.buildChannelHtmlSpec("https://huangguoai.com/", DramaCategory.ORIGINAL, "all", page = 1)
        assertEquals("https://huangguoai.com/original/?page=1", origAll?.url)
        assertEquals("drama", origAll?.panelName)

        val origComic = CatalogRepository.buildChannelHtmlSpec("https://huangguoai.com", DramaCategory.ORIGINAL, "manju", page = 2)
        assertEquals("https://huangguoai.com/original/manju/?page=2", origComic?.url)
        assertEquals("comic", origComic?.panelName)

        val origShort = CatalogRepository.buildChannelHtmlSpec("https://huangguoai.com", DramaCategory.ORIGINAL, "duanju", page = 1)
        assertEquals("https://huangguoai.com/original/duanju/?page=1", origShort?.url)
        assertEquals("short", origShort?.panelName)

        val duanjuLatest = CatalogRepository.buildChannelHtmlSpec("https://huangguoai.com", DramaCategory.DUANJU, "latest", page = 2)
        assertEquals("https://huangguoai.com/ai-duanju/?page=2", duanjuLatest?.url)
        assertEquals("latest", duanjuLatest?.panelName)

        val duanjuHot = CatalogRepository.buildChannelHtmlSpec("https://huangguoai.com", DramaCategory.DUANJU, "hot", page = 1)
        assertEquals("https://huangguoai.com/ai-duanju/hot/?page=1", duanjuHot?.url)
        assertEquals("hot", duanjuHot?.panelName)

        val manjuRandom = CatalogRepository.buildChannelHtmlSpec("https://huangguoai.com", DramaCategory.MANJU, "random", page = 1, nonce = 777L)
        assertEquals("https://huangguoai.com/ai-manju/random/?page=1&_t=777", manjuRandom?.url)
        assertEquals("random", manjuRandom?.panelName)

        assertEquals(
            "https://huangguoai.com/tag/xiandai/?page=2",
            CatalogRepository.buildTagPageHtmlUrl("https://huangguoai.com", "xiandai", page = 2)
        )
        assertEquals(
            "https://huangguoai.com/api/videos/tag/%E7%8E%B0%E4%BB%A3?page=1&size=24&sort=hot",
            CatalogRepository.buildTagApiUrl("https://huangguoai.com", "现代", page = 1, size = 24, sortMode = "hot")
        )
        assertEquals(
            "https://huangguoai.com/api/videos/tag/%E7%8E%B0%E4%BB%A3?page=1&size=24&sort=latest",
            CatalogRepository.buildTagApiUrl("https://huangguoai.com", "现代", page = 1, size = 24, sortMode = "new")
        )
        assertEquals(
            "https://huangguoai.com/api/videos/tag/%E7%8E%B0%E4%BB%A3?page=1&size=24&sort=random&_t=123",
            CatalogRepository.buildTagApiUrl("https://huangguoai.com", "现代", page = 1, size = 24, sortMode = "random", nonce = 123L)
        )
    }

    @Test
    fun `prioritizeFreshItems places unseen featured dramas before previously displayed ones`() {
        val list = listOf(
            Drama(id = "1", title = "A"),
            Drama(id = "2", title = "B"),
            Drama(id = "3", title = "C"),
            Drama(id = "4", title = "D")
        )
        val rotated = CatalogRepository.prioritizeFreshItems(list, excludeIds = setOf("1", "2"), limit = 3)
        assertEquals(listOf("3", "4", "1"), rotated.map { it.id })
    }
}
