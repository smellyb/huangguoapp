package com.huangguo.app.data.repository

import com.huangguo.app.core.crypto.Dx150EdgeCrypto
import com.huangguo.app.core.network.ApiClient
import com.huangguo.app.core.util.suspendRunCatching
import com.huangguo.app.data.model.EnvelopeResponse
import com.huangguo.app.data.model.OfficialCatalogDefaults
import com.huangguo.app.data.model.PlaybackDataDto
import com.huangguo.app.data.model.PlaybackTicket
import com.huangguo.app.data.parser.DramaMapper
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import java.net.URLEncoder
import java.util.concurrent.ConcurrentHashMap

class PlaybackRepository(
    private val apiClient: ApiClient,
    private val edgeCrypto: Dx150EdgeCrypto
) {
    private data class CachedTicket(
        val ticket: PlaybackTicket,
        val expiresAtMs: Long
    )

    private val cache = ConcurrentHashMap<String, CachedTicket>()
    private val inFlight = ConcurrentHashMap<String, CompletableDeferred<PlaybackTicket?>>()

    fun invalidate(baseUrl: String, dramaId: String, episodeNumber: Int) {
        val cleanBase = DramaMapper.normalizeBaseUrl(baseUrl).ifBlank { OfficialCatalogDefaults.DEFAULT_BASE_URL }
        cache.remove("$cleanBase::$dramaId::$episodeNumber")
    }

    fun clearAll() {
        cache.clear()
        edgeCrypto.clearSessions()
    }

    suspend fun fetchEpisodePlayback(
        baseUrl: String,
        dramaId: String,
        episodeNumber: Int,
        forceRefresh: Boolean = false
    ): PlaybackTicket? {
        val base = DramaMapper.normalizeBaseUrl(baseUrl).ifBlank { OfficialCatalogDefaults.DEFAULT_BASE_URL }
        val key = "$base::$dramaId::$episodeNumber"

        while (true) {
            currentCoroutineContext().ensureActive()
            val now = System.currentTimeMillis()
            if (forceRefresh) {
                cache.remove(key)
                return resolveAndCache(base, dramaId, episodeNumber, key)
            }

            cache[key]?.let { entry ->
                if (entry.expiresAtMs > now) return entry.ticket
                cache.remove(key, entry)
            }

            val existing = inFlight[key]
            if (existing != null) {
                try {
                    return existing.await()
                } catch (ce: CancellationException) {
                    currentCoroutineContext().ensureActive()
                    continue
                }
            }

            val deferred = CompletableDeferred<PlaybackTicket?>()
            val raced = inFlight.putIfAbsent(key, deferred)
            if (raced != null) {
                try {
                    return raced.await()
                } catch (ce: CancellationException) {
                    currentCoroutineContext().ensureActive()
                    continue
                }
            }

            return try {
                val resolved = resolveAndCache(base, dramaId, episodeNumber, key)
                deferred.complete(resolved)
                resolved
            } catch (t: Throwable) {
                deferred.completeExceptionally(t)
                throw t
            } finally {
                inFlight.remove(key, deferred)
            }
        }
    }

    private suspend fun resolveAndCache(
        base: String,
        dramaId: String,
        episodeNumber: Int,
        key: String
    ): PlaybackTicket? {
        // 1. Primary path: encrypted edge channel (dx150-edge-v1)
        val encryptedTicket = suspendRunCatching {
            edgeCrypto.resolveEncryptedPlayback(base, dramaId, episodeNumber)
        }.getOrNull()
        if (encryptedTicket != null) {
            putCache(key, encryptedTicket)
            return encryptedTicket
        }

        // 2. Fallback: direct POST endpoints (for unencrypted mirrors)
        val encodedId = URLEncoder.encode(dramaId, "UTF-8").replace("+", "%20")
        val postEndpoints = listOf(
            "$base/api/videos/$encodedId/episodes/$episodeNumber/playback",
            "$base/api/videos/$encodedId/playback"
        )
        for (url in postEndpoints) {
            val payload = suspendRunCatching {
                apiClient.postJson(
                    url = url,
                    bodyJson = "",
                    serializer = EnvelopeResponse.serializer(PlaybackDataDto.serializer())
                )
            }.getOrNull()
            val streams = payload?.data?.streams
            val stream = streams?.main?.takeIf { it.isNotBlank() }
                ?: streams?.preview?.takeIf { it.isNotBlank() }
                ?: streams?.hevc?.takeIf { it.isNotBlank() }
            if (stream != null) {
                val ticket = PlaybackTicket(
                    streamUrl = stream.trim(),
                    hevcUrl = streams?.hevc?.trim()?.takeIf { it.isNotEmpty() },
                    previewUrl = streams?.preview?.trim()?.takeIf { it.isNotEmpty() },
                    cdn = payload?.data?.cdn,
                    timestamp = payload?.data?.timestamp
                )
                putCache(key, ticket)
                return ticket
            }
        }

        // 3. Fallback: GET /api/videos/:id/play?ep=:ep
        val playPayload = suspendRunCatching {
            apiClient.getJson(
                url = "$base/api/videos/$encodedId/play?ep=$episodeNumber",
                serializer = EnvelopeResponse.serializer(PlaybackDataDto.serializer()),
                forceRefresh = true
            )
        }.getOrNull()
        val rawUrl = playPayload?.data?.videoUrl?.trim()
        if (playPayload?.status == 1 && !rawUrl.isNullOrEmpty() &&
            (rawUrl.startsWith("http://") || rawUrl.startsWith("https://"))
        ) {
            val ticket = PlaybackTicket(
                streamUrl = rawUrl,
                hevcUrl = playPayload.data?.videoUrlHevc?.trim()?.takeIf { it.isNotEmpty() }
            )
            putCache(key, ticket)
            return ticket
        }

        return null
    }

    private fun putCache(key: String, ticket: PlaybackTicket) {
        val now = System.currentTimeMillis()
        if (cache.size >= MAX_CACHE_ENTRIES) {
            cache.entries.removeIf { it.value.expiresAtMs <= now }
            if (cache.size >= MAX_CACHE_ENTRIES) {
                cache.keys.firstOrNull()?.let { cache.remove(it) }
            }
        }
        cache[key] = CachedTicket(ticket, now + PLAYBACK_TTL_MS)
    }

    companion object {
        private const val PLAYBACK_TTL_MS = 10 * 60_000L
        private const val MAX_CACHE_ENTRIES = 64
    }
}
