package com.huangguo.app.player.offline

import android.content.Context
import android.net.Uri
import androidx.annotation.OptIn
import androidx.core.content.FileProvider
import androidx.media3.common.C
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.PlaceholderDataSource
import androidx.media3.datasource.cache.CacheDataSource
import androidx.media3.datasource.cache.SimpleCache
import com.huangguo.app.core.database.DownloadEpisodeEntity
import com.huangguo.app.player.pool.Media3Caches
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.net.URI
import java.nio.ByteBuffer
import javax.crypto.Cipher
import javax.crypto.spec.IvParameterSpec
import javax.crypto.spec.SecretKeySpec

data class ExportedVideoResult(
    val file: File,
    val contentUri: Uri,
    val mimeType: String,
    val displayTitle: String
)

data class HlsEncryptionKey(
    val method: String,
    val uri: String? = null,
    val ivHex: String? = null
)

data class HlsByteRange(
    val length: Long,
    val offset: Long
)

data class HlsSegment(
    val uri: String,
    val mediaSequence: Long,
    val key: HlsEncryptionKey? = null,
    val byteRange: HlsByteRange? = null
)

data class HlsParsedPlaylist(
    val isMaster: Boolean,
    val variantUris: List<String> = emptyList(),
    val initMapUri: String? = null,
    val initMapByteRange: HlsByteRange? = null,
    val mediaSequence: Long = 0L,
    val segments: List<HlsSegment> = emptyList()
)

/**
 * Pure Kotlin HLS playlist parser (master & media playlists, relative URI resolution,
 * `#EXT-X-MAP`, `#EXT-X-KEY` AES-128, `#EXT-X-BYTERANGE`) kept decoupled for unit tests.
 */
object HlsPlaylistParser {

    fun parse(playlistUrl: String, content: String): HlsParsedPlaylist {
        val lines = content.lineSequence()
            .map { it.trim() }
            .filter { it.isNotEmpty() }
            .toList()

        val variants = mutableListOf<Pair<Int, String>>()
        val segments = mutableListOf<HlsSegment>()
        var isMaster = false
        var pendingBandwidth = 0
        var expectVariantUri = false
        var mediaSequence = 0L
        var currentKey: HlsEncryptionKey? = null
        var initMapUri: String? = null
        var initMapByteRange: HlsByteRange? = null
        var pendingByteRange: HlsByteRange? = null
        var lastByteRangeEnd = 0L

        for (line in lines) {
            when {
                line.startsWith("#EXT-X-STREAM-INF:") -> {
                    isMaster = true
                    expectVariantUri = true
                    val attrs = parseAttributes(line.substringAfter(":"))
                    pendingBandwidth = attrs["BANDWIDTH"]?.toIntOrNull() ?: 0
                }
                line.startsWith("#EXT-X-MEDIA-SEQUENCE:") -> {
                    mediaSequence = line.substringAfter(":").trim().toLongOrNull() ?: 0L
                }
                line.startsWith("#EXT-X-KEY:") -> {
                    val attrs = parseAttributes(line.substringAfter(":"))
                    val method = attrs["METHOD"]?.uppercase().orEmpty()
                    currentKey = if (method == "NONE" || method.isBlank()) {
                        null
                    } else {
                        val rawUri = attrs["URI"]
                        HlsEncryptionKey(
                            method = method,
                            uri = rawUri?.let { resolveUri(playlistUrl, it) },
                            ivHex = attrs["IV"]
                        )
                    }
                }
                line.startsWith("#EXT-X-MAP:") -> {
                    val attrs = parseAttributes(line.substringAfter(":"))
                    attrs["URI"]?.let { rawUri ->
                        initMapUri = resolveUri(playlistUrl, rawUri)
                    }
                    attrs["BYTERANGE"]?.let { rawRange ->
                        initMapByteRange = parseByteRange(rawRange, 0L)
                    }
                }
                line.startsWith("#EXT-X-BYTERANGE:") -> {
                    val range = parseByteRange(line.substringAfter(":").trim(), lastByteRangeEnd)
                    if (range != null) {
                        pendingByteRange = range
                        lastByteRangeEnd = range.offset + range.length
                    }
                }
                line.startsWith("#") -> {
                    // Other HLS tags (#EXTINF, #EXTM3U, #EXT-X-TARGETDURATION, etc.)
                }
                else -> {
                    val resolved = resolveUri(playlistUrl, line)
                    if (expectVariantUri) {
                        variants.add(pendingBandwidth to resolved)
                        expectVariantUri = false
                        pendingBandwidth = 0
                    } else if (!isMaster) {
                        val seq = mediaSequence + segments.size
                        segments.add(
                            HlsSegment(
                                uri = resolved,
                                mediaSequence = seq,
                                key = currentKey,
                                byteRange = pendingByteRange
                            )
                        )
                        pendingByteRange = null
                    }
                }
            }
        }

        val sortedVariants = variants
            .sortedByDescending { it.first }
            .map { it.second }
            .distinct()

        return HlsParsedPlaylist(
            isMaster = isMaster && sortedVariants.isNotEmpty(),
            variantUris = sortedVariants,
            initMapUri = initMapUri,
            initMapByteRange = initMapByteRange,
            mediaSequence = mediaSequence,
            segments = segments
        )
    }

    fun resolveUri(baseUrl: String, relativeOrAbsolute: String): String {
        val clean = relativeOrAbsolute.trim()
        if (clean.startsWith("http://", ignoreCase = true) ||
            clean.startsWith("https://", ignoreCase = true)
        ) {
            return clean
        }
        return runCatching {
            URI(baseUrl).resolve(clean).toString()
        }.getOrElse {
            val baseDir = baseUrl.substringBefore("?").substringBeforeLast("/")
            "$baseDir/${clean.trimStart('/')}"
        }
    }

    fun buildIvBytes(ivHex: String?, mediaSequence: Long): ByteArray {
        if (!ivHex.isNullOrBlank()) {
            val clean = ivHex.trim().removePrefix("0x").removePrefix("0X")
            val padded = clean.padStart(32, '0').takeLast(32)
            val result = ByteArray(16)
            for (i in 0 until 16) {
                result[i] = padded.substring(i * 2, i * 2 + 2).toInt(16).toByte()
            }
            return result
        }
        val buf = ByteBuffer.allocate(16)
        buf.putLong(0L)
        buf.putLong(mediaSequence)
        return buf.array()
    }

    internal fun parseAttributes(raw: String): Map<String, String> {
        val result = linkedMapOf<String, String>()
        var i = 0
        val n = raw.length
        while (i < n) {
            while (i < n && (raw[i] == ',' || raw[i].isWhitespace())) i++
            if (i >= n) break
            val eqIdx = raw.indexOf('=', i)
            if (eqIdx == -1) break
            val key = raw.substring(i, eqIdx).trim().uppercase()
            i = eqIdx + 1
            if (i >= n) break
            val value = if (raw[i] == '"') {
                i++
                val endQuote = raw.indexOf('"', i)
                if (endQuote == -1) {
                    val v = raw.substring(i)
                    i = n
                    v
                } else {
                    val v = raw.substring(i, endQuote)
                    i = endQuote + 1
                    v
                }
            } else {
                val commaIdx = raw.indexOf(',', i)
                if (commaIdx == -1) {
                    val v = raw.substring(i).trim()
                    i = n
                    v
                } else {
                    val v = raw.substring(i, commaIdx).trim()
                    i = commaIdx + 1
                    v
                }
            }
            if (key.isNotEmpty()) {
                result[key] = value
            }
        }
        return result
    }

    private fun parseByteRange(raw: String, defaultOffset: Long): HlsByteRange? {
        val parts = raw.split("@")
        val length = parts.getOrNull(0)?.trim()?.toLongOrNull() ?: return null
        val offset = parts.getOrNull(1)?.trim()?.toLongOrNull() ?: defaultOffset
        if (length <= 0L || offset < 0L) return null
        return HlsByteRange(length = length, offset = offset)
    }
}

/**
 * Exports completed episodes stored in Media3's internal `SimpleCache` (`.v3.exo` chunks)
 * into a standard `.mp4` or `.ts` file shared via `FileProvider` so external Android players
 * (VLC, MX Player, MPV, system player, etc.) can open and play them directly.
 */
@OptIn(UnstableApi::class)
object OfflineVideoExporter {

    private const val EXPORT_DIR_NAME = "exported_videos"

    private fun exportDir(context: Context): File =
        File(context.applicationContext.filesDir, EXPORT_DIR_NAME).apply {
            if (!exists()) mkdirs()
        }

    private fun baseFilePrefix(dramaId: String, episodeNumber: Int): String {
        val safeDramaId = dramaId.replace(Regex("[^a-zA-Z0-9_-]"), "_")
        return "hg_${safeDramaId}_ep${episodeNumber}"
    }

    fun deleteExportedFile(context: Context, dramaId: String, episodeNumber: Int) {
        val dir = File(context.applicationContext.filesDir, EXPORT_DIR_NAME)
        if (!dir.exists()) return
        val prefix = baseFilePrefix(dramaId, episodeNumber)
        dir.listFiles()?.forEach { file ->
            if (file.name == "$prefix.mp4" || file.name == "$prefix.ts" || file.name.startsWith("$prefix.")) {
                runCatching { file.delete() }
            }
        }
    }

    fun exportedDirSize(context: Context): Long {
        val dir = File(context.applicationContext.filesDir, EXPORT_DIR_NAME)
        if (!dir.exists()) return 0L
        return dir.listFiles()?.sumOf { if (it.isFile) it.length() else 0L } ?: 0L
    }

    suspend fun exportEpisode(
        context: Context,
        entity: DownloadEpisodeEntity,
        fallbackStreamUrl: String? = null
    ): ExportedVideoResult = withContext(Dispatchers.IO) {
        val appContext = context.applicationContext
        val dir = exportDir(appContext)
        val prefix = baseFilePrefix(entity.dramaId, entity.episodeNumber)
        val displayTitle = "${entity.dramaTitle} ${entity.episodeTitle}".trim()

        // Reuse an already-exported file if present and non-empty
        listOf(
            File(dir, "$prefix.mp4") to "video/mp4",
            File(dir, "$prefix.ts") to "video/mp2t"
        ).firstOrNull { (file, _) -> file.exists() && file.length() > 1024L }?.let { (existing, mime) ->
            return@withContext ExportedVideoResult(
                file = existing,
                contentUri = toContentUri(appContext, existing),
                mimeType = mime,
                displayTitle = displayTitle
            )
        }

        val cache = Media3Caches.getOfflineCache(appContext)
        val streamUrl = entity.streamUrl.ifBlank { fallbackStreamUrl.orEmpty() }
        val customKey = Media3Caches.episodeCacheKey(entity.dramaId, entity.episodeNumber)

        val isHls = streamUrl.isNotBlank() && Media3Caches.isHlsStream(streamUrl)
        val exportedFileAndMime = if (isHls) {
            exportHlsFromCache(cache, streamUrl, dir, prefix)
        } else {
            exportProgressiveFromCache(cache, streamUrl, customKey, dir, prefix)
        }

        ExportedVideoResult(
            file = exportedFileAndMime.first,
            contentUri = toContentUri(appContext, exportedFileAndMime.first),
            mimeType = exportedFileAndMime.second,
            displayTitle = displayTitle
        )
    }

    private fun toContentUri(context: Context, file: File): Uri =
        FileProvider.getUriForFile(
            context,
            "${context.packageName}.fileprovider",
            file
        )

    private fun buildCacheOnlyDataSource(cache: SimpleCache): CacheDataSource {
        return CacheDataSource.Factory()
            .setCache(cache)
            .setUpstreamDataSourceFactory(PlaceholderDataSource.FACTORY)
            .setCacheWriteDataSinkFactory(null)
            .createDataSource()
    }

    private fun readCachedBytes(
        cache: SimpleCache,
        uriString: String,
        customKey: String? = null,
        byteRange: HlsByteRange? = null
    ): ByteArray {
        val dataSource = buildCacheOnlyDataSource(cache)
        val specBuilder = DataSpec.Builder()
            .setUri(Uri.parse(uriString))
        if (!customKey.isNullOrBlank()) {
            specBuilder.setKey(customKey)
        }
        if (byteRange != null) {
            specBuilder.setPosition(byteRange.offset).setLength(byteRange.length)
        }
        val out = ByteArrayOutputStream()
        val buffer = ByteArray(64 * 1024)
        try {
            dataSource.open(specBuilder.build())
            while (true) {
                val read = dataSource.read(buffer, 0, buffer.size)
                if (read == C.RESULT_END_OF_INPUT || read < 0) break
                if (read > 0) out.write(buffer, 0, read)
            }
        } finally {
            runCatching { dataSource.close() }
        }
        return out.toByteArray()
    }

    private fun exportProgressiveFromCache(
        cache: SimpleCache,
        streamUrl: String,
        customKey: String,
        dir: File,
        prefix: String
    ): Pair<File, String> {
        val targetFile = File(dir, "$prefix.mp4")
        val tempFile = File(dir, "$prefix.mp4.tmp")

        val keyToUse = when {
            cache.getCachedSpans(customKey).isNotEmpty() -> customKey
            streamUrl.isNotBlank() && cache.getCachedSpans(streamUrl).isNotEmpty() -> streamUrl
            else -> throw IOException("未在本地缓存中找到该剧集视频数据")
        }

        val dataSource = buildCacheOnlyDataSource(cache)
        val spec = DataSpec.Builder()
            .setUri(Uri.parse(streamUrl.ifBlank { "https://offline.local/$keyToUse" }))
            .setKey(keyToUse)
            .build()

        var totalWritten = 0L
        try {
            dataSource.open(spec)
            FileOutputStream(tempFile).use { fos ->
                val buffer = ByteArray(128 * 1024)
                while (true) {
                    val read = dataSource.read(buffer, 0, buffer.size)
                    if (read == C.RESULT_END_OF_INPUT || read < 0) break
                    if (read > 0) {
                        fos.write(buffer, 0, read)
                        totalWritten += read
                    }
                }
                fos.flush()
            }
        } catch (e: Exception) {
            runCatching { tempFile.delete() }
            throw IOException("导出缓存视频失败: ${e.message}", e)
        } finally {
            runCatching { dataSource.close() }
        }

        if (totalWritten <= 0L) {
            runCatching { tempFile.delete() }
            throw IOException("缓存视频文件为空，请重新缓存后再试")
        }
        if (targetFile.exists()) targetFile.delete()
        if (!tempFile.renameTo(targetFile)) {
            tempFile.copyTo(targetFile, overwrite = true)
            tempFile.delete()
        }
        return targetFile to "video/mp4"
    }

    private fun exportHlsFromCache(
        cache: SimpleCache,
        playlistUrl: String,
        dir: File,
        prefix: String
    ): Pair<File, String> {
        val rootPlaylistBytes = runCatching {
            readCachedBytes(cache, playlistUrl)
        }.getOrElse {
            throw IOException("未在本地缓存中找到播放列表，请确认该集已完成缓存", it)
        }

        var activePlaylistUrl = playlistUrl
        var parsed = HlsPlaylistParser.parse(activePlaylistUrl, rootPlaylistBytes.toString(Charsets.UTF_8))

        if (parsed.isMaster) {
            val cachedVariant = parsed.variantUris.firstOrNull { variantUrl ->
                cache.getCachedSpans(variantUrl).isNotEmpty()
            } ?: parsed.variantUris.firstOrNull()
                ?: throw IOException("未找到已缓存的清晰度流")

            val variantBytes = runCatching {
                readCachedBytes(cache, cachedVariant)
            }.getOrElse {
                throw IOException("未能读取已缓存的清晰度列表", it)
            }
            activePlaylistUrl = cachedVariant
            parsed = HlsPlaylistParser.parse(activePlaylistUrl, variantBytes.toString(Charsets.UTF_8))
        }

        if (parsed.segments.isEmpty()) {
            throw IOException("缓存分片列表为空，无法导出")
        }

        val isFmp4 = !parsed.initMapUri.isNullOrBlank() ||
            parsed.segments.first().uri.substringBefore("?").endsWith(".m4s", ignoreCase = true)
        val ext = if (isFmp4) "mp4" else "ts"
        val mime = if (isFmp4) "video/mp4" else "video/mp2t"

        val targetFile = File(dir, "$prefix.$ext")
        val tempFile = File(dir, "$prefix.$ext.tmp")
        val keyCache = HashMap<String, ByteArray>()

        var totalWritten = 0L
        try {
            FileOutputStream(tempFile).use { fos ->
                parsed.initMapUri?.let { initUri ->
                    val initBytes = readCachedBytes(cache, initUri, byteRange = parsed.initMapByteRange)
                    fos.write(initBytes)
                    totalWritten += initBytes.size
                }

                for (seg in parsed.segments) {
                    val rawSegBytes = readCachedBytes(cache, seg.uri, byteRange = seg.byteRange)
                    val finalBytes = decryptSegmentIfNeeded(cache, rawSegBytes, seg, keyCache)
                    fos.write(finalBytes)
                    totalWritten += finalBytes.size
                }
                fos.flush()
            }
        } catch (e: Exception) {
            runCatching { tempFile.delete() }
            throw IOException("合并离线视频分片失败: ${e.message}", e)
        }

        if (totalWritten <= 0L) {
            runCatching { tempFile.delete() }
            throw IOException("导出的视频文件为空，请重新缓存后再试")
        }
        if (targetFile.exists()) targetFile.delete()
        if (!tempFile.renameTo(targetFile)) {
            tempFile.copyTo(targetFile, overwrite = true)
            tempFile.delete()
        }
        return targetFile to mime
    }

    private fun decryptSegmentIfNeeded(
        cache: SimpleCache,
        segmentBytes: ByteArray,
        segment: HlsSegment,
        keyCache: MutableMap<String, ByteArray>
    ): ByteArray {
        val key = segment.key ?: return segmentBytes
        if (!key.method.equals("AES-128", ignoreCase = true)) return segmentBytes
        val keyUri = key.uri ?: return segmentBytes

        val keyBytes = keyCache.getOrPut(keyUri) {
            readCachedBytes(cache, keyUri)
        }
        if (keyBytes.size != 16) return segmentBytes

        val ivBytes = HlsPlaylistParser.buildIvBytes(key.ivHex, segment.mediaSequence)
        val cipher = Cipher.getInstance("AES/CBC/PKCS5Padding")
        cipher.init(Cipher.DECRYPT_MODE, SecretKeySpec(keyBytes, "AES"), IvParameterSpec(ivBytes))
        return cipher.doFinal(segmentBytes)
    }
}
