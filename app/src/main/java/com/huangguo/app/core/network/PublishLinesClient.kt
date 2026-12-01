package com.huangguo.app.core.network

import com.huangguo.app.core.util.awaitResponse
import com.huangguo.app.data.model.OfficialCatalogDefaults
import com.huangguo.app.data.model.OfficialChannel
import com.huangguo.app.data.model.ServerLine
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONArray
import java.util.concurrent.TimeUnit

data class PublishLinesSyncResult(
    val direct: List<ServerLine>,
    val permanent: List<ServerLine>,
    val fromRemote: Boolean,
    val sourceUrl: String? = null
)

data class LatencyResult(
    val ok: Boolean,
    val latencyMs: Int,
    val error: String? = null
)

class PublishLinesClient(
    private val baseOkHttpClient: OkHttpClient
) {
    private val probeClient: OkHttpClient by lazy {
        baseOkHttpClient.newBuilder()
            .connectTimeout(4500, TimeUnit.MILLISECONDS)
            .readTimeout(4500, TimeUnit.MILLISECONDS)
            .callTimeout(5000, TimeUnit.MILLISECONDS)
            .build()
    }

    suspend fun syncFromPublishPage(customPublishUrl: String? = null): PublishLinesSyncResult {
        val candidates = buildPublishCandidates(customPublishUrl)
        for (src in candidates) {
            try {
                val req = Request.Builder().url(src).get().build()
                val response = probeClient.newCall(req).awaitResponse()
                val body = withContext(Dispatchers.IO) {
                    response.use { res ->
                        if (res.isSuccessful) res.body?.string() else null
                    }
                }
                if (body.isNullOrBlank()) continue

                val parsed = parsePublishScript(body)
                if (parsed != null && (parsed.first.isNotEmpty() || parsed.second.isNotEmpty())) {
                    return PublishLinesSyncResult(
                        direct = parsed.first.ifEmpty { DEFAULT_SPEED_LINES },
                        permanent = parsed.second.ifEmpty { DEFAULT_PERMANENT_DOMAINS },
                        fromRemote = true,
                        sourceUrl = src
                    )
                }

                // If the custom URL returned HTML, check for referenced script like <script src="...publish.js">
                val discoveredScript = extractPublishScriptUrlFromHtml(src, body)
                if (discoveredScript != null && discoveredScript !in candidates) {
                    val scriptReq = Request.Builder().url(discoveredScript).get().build()
                    val scriptRes = probeClient.newCall(scriptReq).awaitResponse()
                    val scriptBody = withContext(Dispatchers.IO) {
                        scriptRes.use { res -> if (res.isSuccessful) res.body?.string() else null }
                    }
                    val fromDiscovered = scriptBody?.let { parsePublishScript(it) }
                    if (fromDiscovered != null && (fromDiscovered.first.isNotEmpty() || fromDiscovered.second.isNotEmpty())) {
                        return PublishLinesSyncResult(
                            direct = fromDiscovered.first.ifEmpty { DEFAULT_SPEED_LINES },
                            permanent = fromDiscovered.second.ifEmpty { DEFAULT_PERMANENT_DOMAINS },
                            fromRemote = true,
                            sourceUrl = discoveredScript
                        )
                    }
                }
            } catch (ce: CancellationException) {
                throw ce
            } catch (_: Exception) {
                // try next publish source
            }
        }
        return PublishLinesSyncResult(
            direct = DEFAULT_SPEED_LINES,
            permanent = DEFAULT_PERMANENT_DOMAINS,
            fromRemote = false
        )
    }

    fun buildPublishCandidates(customPublishUrl: String?): List<String> {
        val raw = customPublishUrl?.trim().orEmpty()
        val isCustom = raw.isNotEmpty() &&
            !raw.trimEnd('/').equals(OfficialCatalogDefaults.PUBLISH_PAGE_URL.trimEnd('/'), ignoreCase = true)
        return buildList {
            if (raw.startsWith("http://") || raw.startsWith("https://")) {
                val pathOnly = raw.substringBefore("?").substringBefore("#")
                if (pathOnly.endsWith(".js", ignoreCase = true)) {
                    add(raw)
                } else {
                    val base = raw.trimEnd('/')
                    add("$base/publish.js")
                    add("$base/")
                }
            }
            if (!isCustom) {
                add("${OfficialCatalogDefaults.PUBLISH_PAGE_URL}publish.js")
                add("${OfficialCatalogDefaults.PUBLISH_PAGE_FALLBACK}publish.js")
            }
        }.distinct()
    }

    internal fun extractPublishScriptUrlFromHtml(pageUrl: String, html: String): String? {
        val match = Regex("""<script[^>]+src=["']([^"']*publish[^"']*\.js(?:\?[^"']*)?)["']""", RegexOption.IGNORE_CASE)
            .find(html) ?: return null
        val src = match.groupValues[1].trim()
        if (src.isEmpty()) return null
        return runCatching {
            java.net.URI(pageUrl).resolve(src).toString()
        }.getOrNull()
    }

    suspend fun testLineLatency(rawUrl: String): LatencyResult {
        val cleanUrl = rawUrl.trim().trimEnd('/')
        if (!cleanUrl.startsWith("http://") && !cleanUrl.startsWith("https://")) {
            return LatencyResult(ok = false, latencyMs = 0, error = "无效 URL")
        }
        return try {
            val apiStartNs = System.nanoTime()
            val apiReq = Request.Builder()
                .url("$cleanUrl/api/videos?page=1&size=1")
                .header("Accept", "application/json")
                .get()
                .build()
            val apiRes = probeClient.newCall(apiReq).awaitResponse()
            val apiCode = apiRes.code
            val apiOk = apiRes.isSuccessful
            apiRes.close()
            if (apiOk) {
                val elapsedMs = ((System.nanoTime() - apiStartNs) / 1_000_000L).toInt().coerceAtLeast(12)
                return LatencyResult(ok = true, latencyMs = elapsedMs)
            }

            val rootStartNs = System.nanoTime()
            val rootReq = Request.Builder().url(cleanUrl).get().build()
            val rootRes = probeClient.newCall(rootReq).awaitResponse()
            val rootOk = rootRes.isSuccessful
            rootRes.close()
            if (rootOk) {
                val rootElapsed = ((System.nanoTime() - rootStartNs) / 1_000_000L).toInt().coerceAtLeast(15)
                return LatencyResult(ok = true, latencyMs = rootElapsed)
            }
            LatencyResult(ok = false, latencyMs = 0, error = "HTTP $apiCode")
        } catch (ce: CancellationException) {
            throw ce
        } catch (e: Exception) {
            LatencyResult(ok = false, latencyMs = 0, error = e.message ?: "连接失败")
        }
    }

    suspend fun testAllLines(lines: List<ServerLine>): List<ServerLine> = coroutineScope {
        lines.map { line ->
            async {
                val res = testLineLatency(line.url)
                if (res.ok) {
                    line.copy(latencyMs = res.latencyMs, status = "online", errorMessage = null)
                } else {
                    line.copy(latencyMs = null, status = "error", errorMessage = res.error)
                }
            }
        }.awaitAll()
    }

    fun parsePublishScript(jsCode: String): Pair<List<ServerLine>, List<ServerLine>>? {
        val direct = parseJsLineArray(
            jsCode = jsCode,
            varName = "SPEED_LINES",
            idPrefix = "speed-remote-",
            category = "direct",
            defaultNamePrefix = "国内直连线路 ",
            defaultTag = "推荐",
            defaultBaseMs = 25
        )
        val permanent = parseJsLineArray(
            jsCode = jsCode,
            varName = "PERMANENT_DOMAINS",
            idPrefix = "perm-remote-",
            category = "permanent",
            defaultNamePrefix = "官方主入口 ",
            defaultTag = "主域",
            defaultBaseMs = 35
        )
        return if (direct.isNotEmpty() || permanent.isNotEmpty()) direct to permanent else null
    }

    private fun parseJsLineArray(
        jsCode: String,
        varName: String,
        idPrefix: String,
        category: String,
        defaultNamePrefix: String,
        defaultTag: String,
        defaultBaseMs: Int
    ): List<ServerLine> {
        val match = Regex("""(?:const|let|var)\s+$varName\s*=\s*(\[[\s\S]*?\])\s*;?""").find(jsCode)
            ?: return emptyList()
        val arrayLiteral = match.groupValues[1]
        // Convert JS object literal keys/single quotes to JSON safely for standard publish.js format
        val jsonText = arrayLiteral
            .replace(TRAILING_COMMA_REGEX, "$1")
            .replace(UNQUOTED_KEY_REGEX, "$1\"$2\":")
            .replace('\'', '"')
        return try {
            val arr = JSONArray(jsonText)
            buildList {
                for (i in 0 until arr.length()) {
                    val obj = arr.optJSONObject(i) ?: continue
                    val url = obj.optString("url").trim().trimEnd('/')
                    if (url.isEmpty()) continue
                    val ms = when {
                        obj.has("baseMs") -> obj.optInt("baseMs", defaultBaseMs)
                        obj.has("speed") -> obj.optString("speed").filter { it.isDigit() }.toIntOrNull() ?: defaultBaseMs
                        else -> defaultBaseMs
                    }
                    add(
                        ServerLine(
                            id = "$idPrefix${i + 1}",
                            name = obj.optString("name").ifBlank { "$defaultNamePrefix${i + 1}" },
                            url = url,
                            category = category,
                            tag = obj.optString("tag").ifBlank { defaultTag },
                            baseMs = ms,
                            isOfficial = true
                        )
                    )
                }
            }
        } catch (_: Throwable) {
            emptyList()
        }
    }

    companion object {
        private val TRAILING_COMMA_REGEX = Regex(""",\s*([}\]])""")
        private val UNQUOTED_KEY_REGEX = Regex("""([{\[,]\s*)([a-zA-Z_][a-zA-Z0-9_]*)\s*:""")

        val DEFAULT_SPEED_LINES: List<ServerLine> = listOf(
            ServerLine("speed-1", "国内直连线路 01 (极速免翻)", "https://zv8c.zekpkeusp.cc", "direct", "推荐", 22),
            ServerLine("speed-2", "国内直连线路 02 (高速免代理)", "https://bgskg.kplsifomz.cc", "direct", "极速", 28),
            ServerLine("speed-3", "国内直连线路 03 (电信/多线专线)", "https://p8rkne.cqcbvbrwd.cc", "direct", "极速", 31),
            ServerLine("speed-4", "国内直连线路 04 (移动/联通加速)", "https://sz83.cqcbvbrwd.cc", "direct", "流畅", 36),
            ServerLine("speed-5", "国内备用直连 05 (防封容灾线路)", "https://3cf1.gieijzmcp.cc", "direct", "稳定", 42)
        )

        val DEFAULT_PERMANENT_DOMAINS: List<ServerLine> = listOf(
            ServerLine("perm-1", "官方网站 / 内容主站", "https://huangguoai.com", "permanent", "主域", 32),
            ServerLine("perm-2", "最新地址 / 中转入口", "https://huangguoai.ai", "permanent", "中转", 28),
            ServerLine("perm-3", "备用主干 / 官方入口", "https://hgai28.com", "permanent", "备用", 45),
            ServerLine("perm-4", "创作者与商务合作", "https://huangguoai.me", "permanent", "合作", 51)
        )

        val OFFICIAL_CHANNELS: List<OfficialChannel> = listOf(
            OfficialChannel("mail", "官方发信索取最新地址", OfficialCatalogDefaults.OFFICIAL_SUPPORT_EMAIL, "mailto:${OfficialCatalogDefaults.OFFICIAL_SUPPORT_EMAIL}?subject=索取黄果最新地址"),
            OfficialChannel("tg", "Telegram 官方频道", "t.me/huangguofans", "https://t.me/huangguofans"),
            OfficialChannel("x", "X (Twitter) 官方账号", "@huangguoai", "https://x.com/huangguoai"),
            OfficialChannel("tk", "TikTok 官方账号", "@huangguoai", "https://www.tiktok.com/@huangguoai"),
            OfficialChannel("yt", "YouTube 官方频道", "@huangguoaiai", "https://www.youtube.com/@huangguoaiai")
        )

        fun findLineLabel(allLines: List<ServerLine>, baseUrl: String): String {
            val clean = baseUrl.trim().trimEnd('/').lowercase()
            val matched = allLines.firstOrNull { it.url.trim().trimEnd('/').lowercase() == clean }
            if (matched != null) {
                return matched.name.substringBefore(" ").ifBlank { matched.name }
            }
            return runCatching {
                java.net.URI(baseUrl).host?.takeIf { it.isNotBlank() } ?: "自定义"
            }.getOrDefault("自定义")
        }
    }
}
