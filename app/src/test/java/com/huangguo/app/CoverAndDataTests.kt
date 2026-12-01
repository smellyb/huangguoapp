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
}
