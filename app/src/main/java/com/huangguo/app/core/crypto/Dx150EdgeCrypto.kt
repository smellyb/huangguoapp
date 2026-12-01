package com.huangguo.app.core.crypto

import com.huangguo.app.core.util.awaitResponse
import com.huangguo.app.data.model.EnvelopeResponse
import com.huangguo.app.data.model.PlaybackDataDto
import com.huangguo.app.data.model.PlaybackTicket
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.math.BigInteger
import java.net.URLEncoder
import java.nio.ByteBuffer
import java.security.AlgorithmParameters
import java.security.KeyFactory
import java.security.KeyPairGenerator
import java.security.interfaces.ECPublicKey
import java.security.spec.ECGenParameterSpec
import java.security.spec.ECParameterSpec
import java.security.spec.ECPoint
import java.security.spec.ECPublicKeySpec
import java.util.concurrent.ConcurrentHashMap
import javax.crypto.Cipher
import javax.crypto.KeyAgreement
import javax.crypto.Mac
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec

/**
 * Kotlin JCA implementation of huangguoai.com `dx150-edge-v1` protocol:
 * ECDH (secp256r1 / P-256) + HKDF-SHA256 + AES-256-GCM.
 */
class Dx150EdgeCrypto(
    private val okHttpClient: OkHttpClient,
    private val json: Json = Json {
        ignoreUnknownKeys = true
        isLenient = true
        encodeDefaults = true
    },
    private val clockSeconds: () -> Long = { System.currentTimeMillis() / 1000L }
) {
    private val wireJson = Json(json) { encodeDefaults = true }

    private class SessionExpiredException(message: String) : IllegalStateException(message)

    private data class EdgeSession(
        val baseUrl: String,
        val scope: String,
        val info: String,
        val kid: String,
        val sid: String,
        val clockOffset: Long,
        val expiresAt: Long,
        var sequence: Int,
        val requestKey: SecretKey,
        val responseKey: SecretKey,
        val lock: Mutex = Mutex()
    )

    @Serializable
    private data class HelloRequestDto(
        val v: Int = 1,
        val type: String = "hello",
        val client_pub: String
    )

    @Serializable
    private data class HelloResponseDto(
        val v: Int? = null,
        val type: String? = null,
        val kid: String? = null,
        val sid: String? = null,
        val site: String? = null,
        val server_pub: String? = null,
        val salt: String? = null,
        val server_time: Long? = null,
        val expires_at: Long? = null
    )

    @Serializable
    private data class InnerHttpRequest(
        val method: String,
        val path: String,
        val body: String = "",
        val content_type: String = "application/json"
    )

    @Serializable
    private data class RequestEnvelope(
        val request: InnerHttpRequest
    )

    @Serializable
    private data class CallRequestDto(
        val v: Int = 1,
        val type: String = "call",
        val kid: String,
        val sid: String,
        val seq: Int,
        val ts: Long,
        val ciphertext: String
    )

    @Serializable
    private data class CallResponseDto(
        val v: Int? = null,
        val type: String? = null,
        val kid: String? = null,
        val sid: String? = null,
        val seq: Int? = null,
        val ts: Long? = null,
        val ciphertext: String? = null,
        val error: String? = null
    )

    @Serializable
    private data class InnerHttpResponse(
        val status: Int,
        val body: String? = null
    )

    @Serializable
    private data class ErrorBodyDto(
        val msg: String? = null,
        val error: String? = null
    )

    private val sessions = ConcurrentHashMap<String, EdgeSession>()
    private val handshakeMutexes = ConcurrentHashMap<String, Mutex>()

    suspend fun resolveEncryptedPlayback(
        baseUrl: String,
        dramaId: String,
        episodeNumber: Int
    ): PlaybackTicket? {
        val encodedId = URLEncoder.encode(dramaId, "UTF-8").replace("+", "%20")
        val path = "/api/videos/$encodedId/episodes/$episodeNumber/playback"
        val rawBody = callEncryptedApi(
            baseUrl = baseUrl,
            scope = "playback",
            method = "POST",
            path = path,
            body = ""
        )
        val payload = json.decodeFromString(
            EnvelopeResponse.serializer(PlaybackDataDto.serializer()),
            rawBody
        )
        if (payload.status == 1 && payload.data?.streams != null) {
            val streams = payload.data.streams
            val streamUrl = streams.main?.takeIf { it.isNotBlank() }
                ?: streams.preview?.takeIf { it.isNotBlank() }
                ?: streams.hevc?.takeIf { it.isNotBlank() }
                ?: return null
            return PlaybackTicket(
                streamUrl = streamUrl.trim(),
                hevcUrl = streams.hevc?.trim()?.takeIf { it.isNotEmpty() },
                previewUrl = streams.preview?.trim()?.takeIf { it.isNotEmpty() },
                cdn = payload.data.cdn,
                timestamp = payload.data.timestamp
            )
        }
        return null
    }

    suspend fun callEncryptedApi(
        baseUrl: String,
        scope: String,
        method: String,
        path: String,
        body: String = "",
        contentType: String = "application/json"
    ): String {
        val normalizedBase = baseUrl.trim().trimEnd('/')
        val sessionKey = "$scope::$normalizedBase"

        var lastError: Throwable? = null
        repeat(MAX_SESSION_ATTEMPTS) { attempt ->
            val session = getOrOpenSession(normalizedBase, scope, sessionKey)
            val encryptedPacket = session.lock.withLock {
                val nextSeq = session.sequence + 1
                if (nextSeq > MAX_SEQUENCE) {
                    sessions.remove(sessionKey, session)
                    null
                } else {
                    session.sequence = nextSeq
                    val ts = clockSeconds() + session.clockOffset
                    val iv = buildNonce(nextSeq)
                    val aad = "${session.info}\nreq\n$nextSeq\n$ts".toByteArray(Charsets.UTF_8)
                    val packetJson = wireJson.encodeToString(
                        RequestEnvelope.serializer(),
                        RequestEnvelope(InnerHttpRequest(method, path, body, contentType))
                    )
                    val cipher = Cipher.getInstance("AES/GCM/NoPadding")
                    cipher.init(Cipher.ENCRYPT_MODE, session.requestKey, GCMParameterSpec(128, iv))
                    cipher.updateAAD(aad)
                    val ciphertext = cipher.doFinal(packetJson.toByteArray(Charsets.UTF_8))
                    Triple(nextSeq, ts, encode64Url(ciphertext))
                }
            }

            // Sequence exhausted; lock is now released so loop retries with a fresh session.
            if (encryptedPacket == null) {
                return@repeat
            }

            val (sequence, timestamp, encryptedCiphertext) = encryptedPacket
            val callPayload = wireJson.encodeToString(
                CallRequestDto.serializer(),
                CallRequestDto(
                    kid = session.kid,
                    sid = session.sid,
                    seq = sequence,
                    ts = timestamp,
                    ciphertext = encryptedCiphertext
                )
            )

            val endpoint = "$normalizedBase/api/$scope/request"
            val responseText = try {
                executePostJson(endpoint, callPayload) { statusCode, errText ->
                    if (errText.contains("session_expired", ignoreCase = true) || statusCode == 401) {
                        sessions.remove(sessionKey, session)
                        throw SessionExpiredException("加密会话已过期 (HTTP $statusCode)")
                    }
                    throw IllegalStateException("加密接口请求失败 (HTTP $statusCode)")
                }
            } catch (expired: SessionExpiredException) {
                lastError = expired
                if (attempt + 1 < MAX_SESSION_ATTEMPTS) {
                    return@repeat
                }
                throw expired
            }

            val result = json.decodeFromString(CallResponseDto.serializer(), responseText)
            if (result.error?.contains("session_expired", ignoreCase = true) == true) {
                sessions.remove(sessionKey, session)
                lastError = SessionExpiredException("加密会话已过期")
                if (attempt + 1 < MAX_SESSION_ATTEMPTS) {
                    return@repeat
                }
                throw lastError!!
            }
            if (result.v != 1 || result.type != "result" ||
                result.sid != session.sid || result.kid != session.kid ||
                result.seq != sequence || result.ts != timestamp || result.ciphertext.isNullOrEmpty()
            ) {
                throw IllegalStateException("加密接口响应校验不匹配")
            }

            val iv = buildNonce(sequence)
            val resAad = "${session.info}\nres\n$sequence\n$timestamp".toByteArray(Charsets.UTF_8)
            val resCipher = Cipher.getInstance("AES/GCM/NoPadding")
            resCipher.init(Cipher.DECRYPT_MODE, session.responseKey, GCMParameterSpec(128, iv))
            resCipher.updateAAD(resAad)
            val plaintext = resCipher.doFinal(decode64Url(result.ciphertext))

            val inner = json.decodeFromString(
                InnerHttpResponse.serializer(),
                plaintext.toString(Charsets.UTF_8)
            )
            if (inner.status !in 200..599) {
                throw IllegalStateException("加密解密响应状态无效")
            }
            val decodedBody = inner.body?.let { decodeStandardBase64(it).toString(Charsets.UTF_8) } ?: "{}"
            if (inner.status >= 400) {
                val errorMsg = runCatching {
                    val errObj = json.decodeFromString(ErrorBodyDto.serializer(), decodedBody)
                    errObj.msg ?: errObj.error
                }.getOrNull() ?: "加密接口返回错误 HTTP ${inner.status}"
                throw IllegalStateException(errorMsg)
            }
            return decodedBody
        }

        throw lastError ?: IllegalStateException("加密会话重建失败")
    }

    private suspend fun getOrOpenSession(
        baseUrl: String,
        scope: String,
        sessionKey: String
    ): EdgeSession {
        val now = clockSeconds()
        sessions[sessionKey]?.let { existing ->
            if (existing.expiresAt > now + 8 && existing.sequence < MAX_SEQUENCE) {
                return existing
            }
        }
        val mutex = handshakeMutexes.computeIfAbsent(sessionKey) { Mutex() }
        return mutex.withLock {
            val currentNow = clockSeconds()
            sessions[sessionKey]?.let { existing ->
                if (existing.expiresAt > currentNow + 8 && existing.sequence < MAX_SEQUENCE) {
                    return@withLock existing
                }
            }
            val opened = openSession(baseUrl, scope)
            sessions[sessionKey] = opened
            opened
        }
    }

    private suspend fun openSession(baseUrl: String, scope: String): EdgeSession {
        val (pair, clientPubRaw) = withContext(Dispatchers.Default) {
            val keyPairGen = KeyPairGenerator.getInstance("EC")
            keyPairGen.initialize(ECGenParameterSpec("secp256r1"))
            val kp = keyPairGen.generateKeyPair()
            val ecPub = kp.public as ECPublicKey
            kp to encodeUncompressedP256Point(ecPub.w)
        }

        val helloReq = wireJson.encodeToString(
            HelloRequestDto.serializer(),
            HelloRequestDto(client_pub = encode64Url(clientPubRaw))
        )
        val endpoint = "$baseUrl/api/$scope/request"
        val helloJson = executePostJson(endpoint, helloReq) { statusCode, _ ->
            throw IllegalStateException("加密握手失败 (HTTP $statusCode)")
        }

        val hello = json.decodeFromString(HelloResponseDto.serializer(), helloJson)
        val kid = hello.kid ?: throw IllegalStateException("加密握手响应缺少 kid")
        val sid = hello.sid ?: throw IllegalStateException("加密握手响应缺少 sid")
        val site = hello.site ?: throw IllegalStateException("加密握手响应缺少 site")
        val serverPubStr = hello.server_pub ?: throw IllegalStateException("加密握手响应缺少 server_pub")
        val saltStr = hello.salt ?: throw IllegalStateException("加密握手响应缺少 salt")
        val serverTime = hello.server_time ?: throw IllegalStateException("加密握手响应缺少 server_time")
        val expiresAtServer = hello.expires_at ?: throw IllegalStateException("加密握手响应缺少 expires_at")
        if (hello.v != 1 || hello.type != "hello") {
            throw IllegalStateException("加密握手响应类型无效")
        }

        return withContext(Dispatchers.Default) {
            val serverPoint = decodeUncompressedP256Point(decode64Url(serverPubStr))
            val keyFactory = KeyFactory.getInstance("EC")
            val serverPublicKey = keyFactory.generatePublic(ECPublicKeySpec(serverPoint, P256_SPEC))

            val agreement = KeyAgreement.getInstance("ECDH")
            agreement.init(pair.private)
            agreement.doPhase(serverPublicKey, true)
            val sharedSecret = agreement.generateSecret()

            val salt = decode64Url(saltStr)
            val prk = hkdfExtract(salt, sharedSecret)
            val baseInfo = listOf(PROTOCOL, scope, site, kid, sid).joinToString("\n")
            val reqKeyBytes = hkdfExpand(prk, "$baseInfo\nreq".toByteArray(Charsets.UTF_8), 32)
            val resKeyBytes = hkdfExpand(prk, "$baseInfo\nres".toByteArray(Charsets.UTF_8), 32)

            val localTime = clockSeconds()
            EdgeSession(
                baseUrl = baseUrl,
                scope = scope,
                info = baseInfo,
                kid = kid,
                sid = sid,
                clockOffset = serverTime - localTime,
                expiresAt = localTime + (expiresAtServer - serverTime),
                sequence = 0,
                requestKey = SecretKeySpec(reqKeyBytes, "AES"),
                responseKey = SecretKeySpec(resKeyBytes, "AES")
            )
        }
    }

    private suspend inline fun executePostJson(
        url: String,
        payload: String,
        crossinline onHttpError: (Int, String) -> Nothing
    ): String {
        val request = Request.Builder()
            .url(url)
            .post(payload.toRequestBody(JSON_MEDIA_TYPE))
            .header("Content-Type", "application/json")
            .build()
        val response = okHttpClient.newCall(request).awaitResponse()
        return withContext(Dispatchers.IO) {
            response.use { res ->
                val bodyStr = res.body?.string().orEmpty()
                if (!res.isSuccessful) {
                    onHttpError(res.code, bodyStr)
                }
                bodyStr
            }
        }
    }

    fun clearSessions() {
        sessions.clear()
    }

    companion object {
        const val PROTOCOL = "dx150-edge-v1"
        private const val MAX_SEQUENCE = 16384
        private const val MAX_SESSION_ATTEMPTS = 2
        private val JSON_MEDIA_TYPE = "application/json; charset=utf-8".toMediaType()

        private val P256_SPEC: ECParameterSpec by lazy {
            val params = AlgorithmParameters.getInstance("EC")
            params.init(ECGenParameterSpec("secp256r1"))
            params.getParameterSpec(ECParameterSpec::class.java)
        }

        fun buildNonce(sequence: Int): ByteArray {
            val buffer = ByteBuffer.allocate(12)
            buffer.position(8)
            buffer.putInt(sequence)
            return buffer.array()
        }

        fun encodeUncompressedP256Point(point: ECPoint): ByteArray {
            val x = toFixed32Bytes(point.affineX)
            val y = toFixed32Bytes(point.affineY)
            return ByteArray(65).apply {
                this[0] = 0x04
                System.arraycopy(x, 0, this, 1, 32)
                System.arraycopy(y, 0, this, 33, 32)
            }
        }

        fun decodeUncompressedP256Point(raw: ByteArray): ECPoint {
            require(raw.size == 65 && raw[0] == 0x04.toByte()) {
                "Invalid uncompressed P-256 public key length=${raw.size}"
            }
            val x = BigInteger(1, raw.copyOfRange(1, 33))
            val y = BigInteger(1, raw.copyOfRange(33, 65))
            return ECPoint(x, y)
        }

        private fun toFixed32Bytes(value: BigInteger): ByteArray {
            val src = value.toByteArray()
            if (src.size == 32) return src
            val out = ByteArray(32)
            if (src.size > 32) {
                System.arraycopy(src, src.size - 32, out, 0, 32)
            } else {
                System.arraycopy(src, 0, out, 32 - src.size, src.size)
            }
            return out
        }

        fun hkdfExtract(salt: ByteArray, ikm: ByteArray): ByteArray {
            val mac = Mac.getInstance("HmacSHA256")
            val effectiveSalt = if (salt.isEmpty()) ByteArray(32) else salt
            mac.init(SecretKeySpec(effectiveSalt, "HmacSHA256"))
            return mac.doFinal(ikm)
        }

        fun hkdfExpand(prk: ByteArray, info: ByteArray, length: Int): ByteArray {
            val mac = Mac.getInstance("HmacSHA256")
            mac.init(SecretKeySpec(prk, "HmacSHA256"))
            val result = ByteArray(length)
            var t = ByteArray(0)
            var offset = 0
            var counter = 1
            while (offset < length) {
                mac.reset()
                mac.update(t)
                mac.update(info)
                mac.update(counter.toByte())
                t = mac.doFinal()
                val copyLen = minOf(t.size, length - offset)
                System.arraycopy(t, 0, result, offset, copyLen)
                offset += copyLen
                counter++
            }
            return result
        }

        fun encode64Url(bytes: ByteArray): String =
            Base64Codec.encodeUrlNoPadding(bytes)

        fun decode64Url(value: String): ByteArray =
            Base64Codec.decodeUrl(value)

        fun decodeStandardBase64(value: String): ByteArray =
            Base64Codec.decodeStandard(value)
    }
}
