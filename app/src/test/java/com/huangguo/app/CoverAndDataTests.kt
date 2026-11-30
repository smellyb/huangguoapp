package com.huangguo.app

import com.huangguo.app.core.crypto.CoverCipher
import com.huangguo.app.data.model.DramaCategory
import com.huangguo.app.data.model.OfficialCatalogDefaults
import com.huangguo.app.data.model.RankingType
import com.huangguo.app.data.parser.DramaMapper
import com.huangguo.app.data.parser.HomeHtmlFallback
import com.huangguo.app.data.repository.UpdateRepository
import com.huangguo.app.core.database.FollowedDramaEntity
import com.huangguo.app.core.database.WatchHistoryEntity
import com.huangguo.app.data.repository.LibraryRepository
import com.huangguo.app.data.model.Drama
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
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
    fun `ranking endpoint routes map cleanly without missing enum`() {
        assertEquals(5, RankingType.entries.size)
        assertEquals("hot", RankingType.HOT.apiKey)
    }
}
