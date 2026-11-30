package com.huangguo.app

import com.huangguo.app.core.crypto.CoverCipher
import com.huangguo.app.core.crypto.Dx150EdgeCrypto
import com.huangguo.app.core.network.ApiClient
import com.huangguo.app.data.model.HomePayload
import com.huangguo.app.data.model.OfficialCatalogDefaults
import com.huangguo.app.data.model.TopicsListPayload
import com.huangguo.app.data.model.VideosListPayload
import com.huangguo.app.data.parser.DramaMapper
import kotlinx.coroutines.test.runTest
import okhttp3.OkHttpClient
import okhttp3.Request
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.net.InetSocketAddress
import java.net.Proxy
import java.util.concurrent.TimeUnit

class LiveServerContractTest {
    @Test
    fun `live huangguoai endpoints and dx150 encryption succeed via proxy`() = runTest {
        assumeTrue("Run with -DliveApiTest=true", System.getProperty("liveApiTest") == "true")

        val client = OkHttpClient.Builder()
            .proxy(Proxy(Proxy.Type.HTTP, InetSocketAddress("127.0.0.1", 7897)))
            .connectTimeout(12, TimeUnit.SECONDS)
            .readTimeout(15, TimeUnit.SECONDS)
            .callTimeout(20, TimeUnit.SECONDS)
            .build()

        val apiClient = ApiClient(client)
        val crypto = Dx150EdgeCrypto(client, apiClient.json)
        val base = OfficialCatalogDefaults.DEFAULT_BASE_URL

        // 1. /api/home
        val home = apiClient.getEnvelope("$base/api/home", HomePayload.serializer())
        assertNotNull(home)
        assertTrue("featured should not be empty", home!!.featured.isNotEmpty())
        assertTrue("latest should not be empty", home.latest.isNotEmpty())

        // 2. /api/topics
        val topics = apiClient.getEnvelope("$base/api/topics", TopicsListPayload.serializer())
        assertTrue("topics should not be empty", topics?.items.orEmpty().isNotEmpty())

        // 3. /api/ranks/hot
        val ranks = apiClient.getEnvelope("$base/api/ranks/hot", VideosListPayload.serializer())
        assertTrue("ranks/hot should not be empty", ranks?.items.orEmpty().isNotEmpty())

        // 4. dx150-edge-v1 playback handshake on a real drama id
        val firstDrama = DramaMapper.transformVideoItem(home.latest.first())
        val ticket = crypto.resolveEncryptedPlayback(base, firstDrama.id, 1)
        assertNotNull("dx150-edge-v1 ticket should resolve for live drama ${firstDrama.id}", ticket)
        assertTrue("streamUrl must be non-blank", ticket!!.streamUrl.startsWith("http"))

        // 5. Real encrypted cover image decryption via CoverCipher
        if (firstDrama.posterUrl.startsWith("http")) {
            val req = Request.Builder().url(firstDrama.posterUrl).get().build()
            client.newCall(req).execute().use { res ->
                assertTrue("Cover HTTP 200", res.isSuccessful)
                val bytes = res.body!!.bytes()
                val plain = CoverCipher.decryptIfNeeded(bytes)
                assertTrue("Decrypted cover must sniff as image MIME", CoverCipher.sniffPlainImageMime(plain).isNotEmpty())
            }
        }
    }
}
