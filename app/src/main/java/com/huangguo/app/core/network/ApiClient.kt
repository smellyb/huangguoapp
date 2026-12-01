package com.huangguo.app.core.network

import com.huangguo.app.core.util.awaitResponse
import com.huangguo.app.data.model.EnvelopeResponse
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import kotlinx.serialization.KSerializer
import kotlinx.serialization.json.Json
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.io.IOException
import java.net.SocketTimeoutException
import java.util.concurrent.ConcurrentHashMap

enum class ApiErrorCode {
    TIMEOUT,
    NETWORK,
    HTTP_ERROR,
    PARSE_ERROR,
    API_ERROR,
    INVALID_URL
}

class ApiException(
    val code: ApiErrorCode,
    override val message: String,
    val status: Int? = null,
    val url: String? = null,
    cause: Throwable? = null
) : Exception(message, cause)

class ApiClient(
    val okHttpClient: OkHttpClient,
    val json: Json = Json {
        ignoreUnknownKeys = true
        isLenient = true
        coerceInputValues = true
    }
) {
    private data class CacheEntry(
        val value: String,
        val expiresAtMs: Long
    )

    private val cache = ConcurrentHashMap<String, CacheEntry>()
    private val inFlight = ConcurrentHashMap<String, CompletableDeferred<String>>()

    fun invalidate(cacheKey: String) {
        cache.remove(cacheKey)
    }

    fun clearCache() {
        cache.clear()
    }

    suspend fun getText(
        url: String,
        ttlMs: Long = 0L,
        forceRefresh: Boolean = false,
        headers: Map<String, String> = emptyMap(),
        cacheKey: String = "GET::$url"
    ): String {
        while (true) {
            currentCoroutineContext().ensureActive()
            val now = System.currentTimeMillis()
            if (!forceRefresh && ttlMs > 0) {
                cache[cacheKey]?.let { entry ->
                    if (entry.expiresAtMs > now) return entry.value
                    cache.remove(cacheKey, entry)
                }
            } else if (forceRefresh) {
                cache.remove(cacheKey)
                val result = executeRaw("GET", url, null, headers)
                if (ttlMs > 0) {
                    pruneIfNeeded()
                    cache[cacheKey] = CacheEntry(result, System.currentTimeMillis() + ttlMs)
                }
                return result
            }

            val existing = inFlight[cacheKey]
            if (existing != null) {
                try {
                    return existing.await()
                } catch (ce: CancellationException) {
                    // Only rethrow if THIS caller was cancelled; if the owner cancelled, retry!
                    currentCoroutineContext().ensureActive()
                    continue
                }
            }

            val deferred = CompletableDeferred<String>()
            val raced = inFlight.putIfAbsent(cacheKey, deferred)
            if (raced != null) {
                try {
                    return raced.await()
                } catch (ce: CancellationException) {
                    currentCoroutineContext().ensureActive()
                    continue
                }
            }

            return try {
                val result = executeRaw("GET", url, null, headers)
                if (ttlMs > 0) {
                    pruneIfNeeded()
                    cache[cacheKey] = CacheEntry(result, System.currentTimeMillis() + ttlMs)
                }
                deferred.complete(result)
                result
            } catch (t: Throwable) {
                deferred.completeExceptionally(t)
                throw t
            } finally {
                inFlight.remove(cacheKey, deferred)
            }
        }
    }

    suspend fun <T> getJson(
        url: String,
        serializer: KSerializer<T>,
        ttlMs: Long = 0L,
        forceRefresh: Boolean = false,
        headers: Map<String, String> = mapOf("Accept" to "application/json")
    ): T {
        val raw = getText(url, ttlMs = ttlMs, forceRefresh = forceRefresh, headers = headers)
        return try {
            json.decodeFromString(serializer, raw)
        } catch (e: Exception) {
            throw ApiException(ApiErrorCode.PARSE_ERROR, "响应 JSON 解析失败: ${e.message}", url = url, cause = e)
        }
    }

    suspend fun <T> getEnvelope(
        url: String,
        dataSerializer: KSerializer<T>,
        ttlMs: Long = 0L,
        forceRefresh: Boolean = false,
        validateEnvelope: Boolean = true
    ): T? {
        val envelope = getJson(url, EnvelopeResponse.serializer(dataSerializer), ttlMs, forceRefresh)
        if (validateEnvelope && envelope.status == 0) {
            throw ApiException(
                ApiErrorCode.API_ERROR,
                envelope.msg ?: "接口返回异常状态",
                url = url
            )
        }
        return envelope.data
    }

    suspend fun <T> postJson(
        url: String,
        bodyJson: String = "",
        serializer: KSerializer<T>,
        headers: Map<String, String> = mapOf("Accept" to "application/json")
    ): T {
        val raw = executeRaw("POST", url, bodyJson, headers)
        return try {
            json.decodeFromString(serializer, raw)
        } catch (e: Exception) {
            throw ApiException(ApiErrorCode.PARSE_ERROR, "响应 JSON 解析失败: ${e.message}", url = url, cause = e)
        }
    }

    private suspend fun executeRaw(
        method: String,
        url: String,
        bodyJson: String?,
        headers: Map<String, String>
    ): String {
        if (!url.startsWith("http://") && !url.startsWith("https://")) {
            throw ApiException(ApiErrorCode.INVALID_URL, "无效的网络请求地址: $url", url = url)
        }

        val builder = Request.Builder().url(url)
        headers.forEach { (k, v) -> builder.header(k, v) }
        if (method == "POST") {
            builder.post((bodyJson ?: "").toRequestBody(JSON_MEDIA_TYPE))
        } else {
            builder.get()
        }

        return try {
            val response = okHttpClient.newCall(builder.build()).awaitResponse()
            withContext(Dispatchers.IO) {
                response.use { res ->
                    val text = res.body?.string().orEmpty()
                    if (!res.isSuccessful) {
                        throw ApiException(
                            ApiErrorCode.HTTP_ERROR,
                            "HTTP ${res.code}",
                            status = res.code,
                            url = url
                        )
                    }
                    text
                }
            }
        } catch (ce: CancellationException) {
            throw ce
        } catch (e: ApiException) {
            throw e
        } catch (e: SocketTimeoutException) {
            throw ApiException(ApiErrorCode.TIMEOUT, "网络请求超时", url = url, cause = e)
        } catch (e: IOException) {
            throw ApiException(
                ApiErrorCode.NETWORK,
                e.message ?: "网络连接失败",
                url = url,
                cause = e
            )
        }
    }

    private fun pruneIfNeeded() {
        if (cache.size < MAX_CACHE_ENTRIES) return
        val now = System.currentTimeMillis()
        cache.entries.removeIf { it.value.expiresAtMs <= now }
        if (cache.size >= MAX_CACHE_ENTRIES) {
            val iterator = cache.keys.iterator()
            repeat(cache.size - MAX_CACHE_ENTRIES + 1) {
                if (iterator.hasNext()) {
                    cache.remove(iterator.next())
                }
            }
        }
    }

    companion object {
        private const val MAX_CACHE_ENTRIES = 128
        private val JSON_MEDIA_TYPE = "application/json; charset=utf-8".toMediaType()
    }
}
