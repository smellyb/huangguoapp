package com.huangguo.app

import com.huangguo.app.core.crypto.Dx150EdgeCrypto
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.security.KeyFactory
import java.security.KeyPairGenerator
import java.security.interfaces.ECPublicKey
import java.security.spec.ECGenParameterSpec
import java.security.spec.ECPublicKeySpec
import java.util.Base64
import javax.crypto.Cipher
import javax.crypto.KeyAgreement
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec

class Dx150EdgeCryptoTest {
    @Test
    fun `nonce encodes big endian sequence in last 4 bytes`() {
        val nonce = Dx150EdgeCrypto.buildNonce(0x01020304)
        assertEquals(12, nonce.size)
        assertTrue(nonce.sliceArray(0..7).all { it == 0.toByte() })
        assertEquals(1.toByte(), nonce[8])
        assertEquals(2.toByte(), nonce[9])
        assertEquals(3.toByte(), nonce[10])
        assertEquals(4.toByte(), nonce[11])
    }

    @Test
    fun `ec point round-trip preserves affine coordinates`() {
        val kpg = KeyPairGenerator.getInstance("EC")
        kpg.initialize(ECGenParameterSpec("secp256r1"))
        val pub = kpg.generateKeyPair().public as ECPublicKey
        val encoded = Dx150EdgeCrypto.encodeUncompressedP256Point(pub.w)
        assertEquals(65, encoded.size)
        val decoded = Dx150EdgeCrypto.decodeUncompressedP256Point(encoded)
        assertEquals(pub.w.affineX, decoded.affineX)
        assertEquals(pub.w.affineY, decoded.affineY)
    }

    @Test
    fun `full dx150 edge handshake and encrypted playback resolution succeeds against mock server`() = runTest {
        val server = MockWebServer()
        val serverKpg = KeyPairGenerator.getInstance("EC").apply {
            initialize(ECGenParameterSpec("secp256r1"))
        }
        val serverPair = serverKpg.generateKeyPair()
        val serverPubRaw = Dx150EdgeCrypto.encodeUncompressedP256Point((serverPair.public as ECPublicKey).w)
        val salt = ByteArray(16) { (it + 1).toByte() }
        val serverTime = 1_760_000_000L
        val kid = "kid-test-1"
        val sid = "sid-test-1"
        val site = "huangguoai.com"

        var reqKeyBytes: ByteArray? = null
        var resKeyBytes: ByteArray? = null
        val info = listOf("dx150-edge-v1", "playback", site, kid, sid).joinToString("\n")

        // 1. Hello handshake response
        val helloJson = JSONObject()
            .put("v", 1)
            .put("type", "hello")
            .put("kid", kid)
            .put("sid", sid)
            .put("site", site)
            .put("server_pub", Dx150EdgeCrypto.encode64Url(serverPubRaw))
            .put("salt", Dx150EdgeCrypto.encode64Url(salt))
            .put("server_time", serverTime)
            .put("expires_at", serverTime + 300)
            .toString()

        server.start()

        try {
            val baseUrl = server.url("").toString().trimEnd('/')
            val crypto = Dx150EdgeCrypto(
                okHttpClient = OkHttpClient.Builder().proxy(java.net.Proxy.NO_PROXY).build(),
                json = Json { ignoreUnknownKeys = true; isLenient = true },
                clockSeconds = { serverTime }
            )

            // Route both "hello" handshake and "call" dynamically
            server.dispatcher = object : okhttp3.mockwebserver.Dispatcher() {
                override fun dispatch(request: okhttp3.mockwebserver.RecordedRequest): MockResponse {
                    val bodyStr = request.body.readUtf8()
                    val obj = JSONObject(bodyStr)
                    return if (obj.optString("type") == "hello") {
                        val clientPubRaw = Dx150EdgeCrypto.decode64Url(obj.getString("client_pub"))
                        val clientPoint = Dx150EdgeCrypto.decodeUncompressedP256Point(clientPubRaw)
                        val params = (serverPair.public as ECPublicKey).params
                        val clientPubKey = KeyFactory.getInstance("EC")
                            .generatePublic(ECPublicKeySpec(clientPoint, params))
                        val agreement = KeyAgreement.getInstance("ECDH").apply {
                            init(serverPair.private)
                            doPhase(clientPubKey, true)
                        }
                        val shared = agreement.generateSecret()
                        val prk = Dx150EdgeCrypto.hkdfExtract(salt, shared)
                        reqKeyBytes = Dx150EdgeCrypto.hkdfExpand(prk, "$info\nreq".toByteArray(), 32)
                        resKeyBytes = Dx150EdgeCrypto.hkdfExpand(prk, "$info\nres".toByteArray(), 32)
                        MockResponse().setResponseCode(200).setBody(helloJson)
                    } else {
                        val seq = obj.getInt("seq")
                        val ts = obj.getLong("ts")
                        val nonce = Dx150EdgeCrypto.buildNonce(seq)

                        // Decrypt client call to ensure AAD & ciphertext match WebCrypto spec
                        val dec = Cipher.getInstance("AES/GCM/NoPadding").apply {
                            init(Cipher.DECRYPT_MODE, SecretKeySpec(reqKeyBytes!!, "AES"), GCMParameterSpec(128, nonce))
                            updateAAD("$info\nreq\n$seq\n$ts".toByteArray())
                        }
                        val reqPlain = JSONObject(String(dec.doFinal(Dx150EdgeCrypto.decode64Url(obj.getString("ciphertext")))))
                        val innerPath = reqPlain.getJSONObject("request").getString("path")
                        if (innerPath != "/api/videos/12/episodes/1/playback") {
                            return MockResponse().setResponseCode(400).setBody("""{"error":"unexpected_path"}""")
                        }

                        // Encrypt server result payload
                        val playbackBody = """
                            {"status":1,"data":{"timestamp":1760000000,"streams":{"main":"https://cdn.example.com/12/1.m3u8","hevc":"https://cdn.example.com/12/1_hevc.m3u8"},"cdn":{"authKey":"x-auth","authValue":"tok-99","app":"hg"}}}
                        """.trimIndent()
                        val innerResp = JSONObject()
                            .put("status", 200)
                            .put("body", Base64.getEncoder().encodeToString(playbackBody.toByteArray()))
                            .toString()

                        val enc = Cipher.getInstance("AES/GCM/NoPadding").apply {
                            init(Cipher.ENCRYPT_MODE, SecretKeySpec(resKeyBytes!!, "AES"), GCMParameterSpec(128, nonce))
                            updateAAD("$info\nres\n$seq\n$ts".toByteArray())
                        }
                        val resCipher = enc.doFinal(innerResp.toByteArray())
                        val resJson = JSONObject()
                            .put("v", 1)
                            .put("type", "result")
                            .put("kid", kid)
                            .put("sid", sid)
                            .put("seq", seq)
                            .put("ts", ts)
                            .put("ciphertext", Dx150EdgeCrypto.encode64Url(resCipher))
                            .toString()
                        MockResponse().setResponseCode(200).setBody(resJson)
                    }
                }
            }

            val ticket = crypto.resolveEncryptedPlayback(baseUrl, "12", 1)
            assertNotNull(ticket)
            assertEquals("https://cdn.example.com/12/1.m3u8", ticket!!.streamUrl)
            assertEquals("https://cdn.example.com/12/1_hevc.m3u8", ticket.hevcUrl)
            assertEquals("tok-99", ticket.toHeaders()["x-auth"])
            assertEquals("hg", ticket.toHeaders()["x-cdn-app"])
        } finally {
            server.shutdown()
        }
    }

    @Test
    fun `session_expired triggers clean re-handshake without deadlock and succeeds`() = runTest {
        val server = MockWebServer()
        val serverKpg = KeyPairGenerator.getInstance("EC").apply {
            initialize(ECGenParameterSpec("secp256r1"))
        }
        val serverPair = serverKpg.generateKeyPair()
        val serverPubRaw = Dx150EdgeCrypto.encodeUncompressedP256Point((serverPair.public as ECPublicKey).w)
        val salt = ByteArray(16) { (it + 5).toByte() }
        val serverTime = 1_760_000_000L
        val kid = "kid-retry-1"
        val site = "huangguoai.com"

        var handshakeCount = 0
        var callCount = 0
        var activeSid = ""
        var activeInfo = ""
        var reqKeyBytes: ByteArray? = null
        var resKeyBytes: ByteArray? = null

        server.start()
        try {
            val baseUrl = server.url("").toString().trimEnd('/')
            val crypto = Dx150EdgeCrypto(
                okHttpClient = OkHttpClient.Builder().proxy(java.net.Proxy.NO_PROXY).build(),
                json = Json { ignoreUnknownKeys = true; isLenient = true },
                clockSeconds = { serverTime }
            )

            server.dispatcher = object : okhttp3.mockwebserver.Dispatcher() {
                override fun dispatch(request: okhttp3.mockwebserver.RecordedRequest): MockResponse {
                    val obj = JSONObject(request.body.readUtf8())
                    return if (obj.optString("type") == "hello") {
                        handshakeCount += 1
                        activeSid = "sid-retry-$handshakeCount"
                        activeInfo = listOf("dx150-edge-v1", "playback", site, kid, activeSid).joinToString("\n")
                        val clientPubRaw = Dx150EdgeCrypto.decode64Url(obj.getString("client_pub"))
                        val clientPoint = Dx150EdgeCrypto.decodeUncompressedP256Point(clientPubRaw)
                        val params = (serverPair.public as ECPublicKey).params
                        val clientPubKey = KeyFactory.getInstance("EC")
                            .generatePublic(ECPublicKeySpec(clientPoint, params))
                        val agreement = KeyAgreement.getInstance("ECDH").apply {
                            init(serverPair.private)
                            doPhase(clientPubKey, true)
                        }
                        val shared = agreement.generateSecret()
                        val prk = Dx150EdgeCrypto.hkdfExtract(salt, shared)
                        reqKeyBytes = Dx150EdgeCrypto.hkdfExpand(prk, "$activeInfo\nreq".toByteArray(), 32)
                        resKeyBytes = Dx150EdgeCrypto.hkdfExpand(prk, "$activeInfo\nres".toByteArray(), 32)

                        val helloJson = JSONObject()
                            .put("v", 1)
                            .put("type", "hello")
                            .put("kid", kid)
                            .put("sid", activeSid)
                            .put("site", site)
                            .put("server_pub", Dx150EdgeCrypto.encode64Url(serverPubRaw))
                            .put("salt", Dx150EdgeCrypto.encode64Url(salt))
                            .put("server_time", serverTime)
                            .put("expires_at", serverTime + 300)
                            .toString()
                        MockResponse().setResponseCode(200).setBody(helloJson)
                    } else {
                        callCount += 1
                        if (callCount == 1) {
                            return MockResponse().setResponseCode(401).setBody("""{"error":"session_expired"}""")
                        }
                        val seq = obj.getInt("seq")
                        val ts = obj.getLong("ts")
                        val nonce = Dx150EdgeCrypto.buildNonce(seq)

                        val dec = Cipher.getInstance("AES/GCM/NoPadding").apply {
                            init(Cipher.DECRYPT_MODE, SecretKeySpec(reqKeyBytes!!, "AES"), GCMParameterSpec(128, nonce))
                            updateAAD("$activeInfo\nreq\n$seq\n$ts".toByteArray())
                        }
                        dec.doFinal(Dx150EdgeCrypto.decode64Url(obj.getString("ciphertext")))

                        val playbackBody = """{"status":1,"data":{"streams":{"main":"https://cdn.example.com/recovered.m3u8"}}}"""
                        val innerResp = JSONObject()
                            .put("status", 200)
                            .put("body", Base64.getEncoder().encodeToString(playbackBody.toByteArray()))
                            .toString()
                        val enc = Cipher.getInstance("AES/GCM/NoPadding").apply {
                            init(Cipher.ENCRYPT_MODE, SecretKeySpec(resKeyBytes!!, "AES"), GCMParameterSpec(128, nonce))
                            updateAAD("$activeInfo\nres\n$seq\n$ts".toByteArray())
                        }
                        val resJson = JSONObject()
                            .put("v", 1)
                            .put("type", "result")
                            .put("kid", kid)
                            .put("sid", activeSid)
                            .put("seq", seq)
                            .put("ts", ts)
                            .put("ciphertext", Dx150EdgeCrypto.encode64Url(enc.doFinal(innerResp.toByteArray())))
                            .toString()
                        MockResponse().setResponseCode(200).setBody(resJson)
                    }
                }
            }

            val ticket = crypto.resolveEncryptedPlayback(baseUrl, "42", 3)
            assertNotNull(ticket)
            assertEquals("https://cdn.example.com/recovered.m3u8", ticket!!.streamUrl)
            assertEquals(2, handshakeCount)
            assertEquals(2, callCount)
        } finally {
            server.shutdown()
        }
    }
}
