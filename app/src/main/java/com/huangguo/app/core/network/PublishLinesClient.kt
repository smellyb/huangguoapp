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
import kotlinx.coroutines.withTimeoutOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONArray
import java.net.URI
import java.util.concurrent.TimeUnit

data class PublishLinesSyncResult(
    val direct: List<ServerLine>,
    val permanent: List<ServerLine>,
    val fromRemote: Boolean,
    val sourceUrl: String? = null,
    val discoveredFormat: String? = null
)

data class LatencyResult(
    val ok: Boolean,
    val latencyMs: Int,
    val error: String? = null
)

/**
 * Multi-format publish page auto-discovery & line speed probe client.
 *
 * Automatically recognizes all Huangguo publish ecosystems:
 * 1. Classic `publish.js` (`SPEED_LINES` / `PERMANENT_DOMAINS` arrays)
 * 2. Cloudflare Pages wildcard `publish.js` (`urls = [...]` + `subdomains = [...]`)
 * 3. HTML publish mirrors (`data-url="https://..."`, e.g. `huangguoai.ai` / `hgai15.com`)
 * 4. Plain-text / Markdown README link mirrors (e.g. GitLab raw README)
 */
class PublishLinesClient(
    private val baseOkHttpClient: OkHttpClient
) {
    private val probeClient: OkHttpClient by lazy {
        baseOkHttpClient.newBuilder()
            .connectTimeout(3500, TimeUnit.MILLISECONDS)
            .readTimeout(4500, TimeUnit.MILLISECONDS)
            .callTimeout(5500, TimeUnit.MILLISECONDS)
            .build()
    }

    suspend fun syncFromPublishPage(customPublishUrl: String? = null): PublishLinesSyncResult {
        val candidates = buildPublishCandidates(customPublishUrl)
        val result = withTimeoutOrNull(SYNC_TOTAL_BUDGET_MS) {
            for (src in candidates) {
                try {
                    val body = fetchTextBody(src) ?: continue
                    val directParsed = parsePublishContent(body, src)
                    if (directParsed != null) {
                        val (direct, permanent, format) = directParsed
                        return@withTimeoutOrNull PublishLinesSyncResult(
                            direct = direct.ifEmpty { DEFAULT_SPEED_LINES },
                            permanent = permanent.ifEmpty { DEFAULT_PERMANENT_DOMAINS },
                            fromRemote = true,
                            sourceUrl = src,
                            discoveredFormat = format
                        )
                    }

                    // If an HTML page referenced a publish script like <script src="...publish.js">, follow it
                    val discoveredScript = extractPublishScriptUrlFromHtml(src, body)
                    if (discoveredScript != null && discoveredScript !in candidates) {
                        val scriptBody = fetchTextBody(discoveredScript)
                        val fromScript = scriptBody?.let { parsePublishContent(it, discoveredScript) }
                        if (fromScript != null) {
                            val (direct, permanent, format) = fromScript
                            return@withTimeoutOrNull PublishLinesSyncResult(
                                direct = direct.ifEmpty { DEFAULT_SPEED_LINES },
                                permanent = permanent.ifEmpty { DEFAULT_PERMANENT_DOMAINS },
                                fromRemote = true,
                                sourceUrl = discoveredScript,
                                discoveredFormat = format
                            )
                        }
                    }
                } catch (ce: CancellationException) {
                    throw ce
                } catch (_: Exception) {
                    // try next publish source
                }
            }
            null
        }
        return result ?: PublishLinesSyncResult(
            direct = DEFAULT_SPEED_LINES,
            permanent = DEFAULT_PERMANENT_DOMAINS,
            fromRemote = false
        )
    }

    private suspend fun fetchTextBody(url: String): String? {
        val req = Request.Builder()
            .url(url)
            .header("User-Agent", BROWSER_UA)
            .get()
            .build()
        val response = probeClient.newCall(req).awaitResponse()
        return withContext(Dispatchers.IO) {
            response.use { res ->
                if (res.isSuccessful) res.body?.string()?.takeIf { it.isNotBlank() } else null
            }
        }
    }

    fun buildPublishCandidates(customPublishUrl: String?): List<String> {
        val raw = customPublishUrl?.trim().orEmpty()
        val isCustom = raw.isNotEmpty() &&
            !raw.trimEnd('/').equals(OfficialCatalogDefaults.PUBLISH_PAGE_URL.trimEnd('/'), ignoreCase = true)
        return buildList {
            if (raw.startsWith("http://") || raw.startsWith("https://")) {
                val pathOnly = raw.substringBefore("?").substringBefore("#").lowercase()
                val isDirectFile = pathOnly.endsWith(".js") ||
                    pathOnly.endsWith(".md") ||
                    pathOnly.endsWith(".txt") ||
                    pathOnly.endsWith(".json")
                if (isDirectFile) {
                    add(raw)
                } else {
                    val base = raw.trimEnd('/')
                    add("$base/publish.js")
                    add("$base/")
                }
            }
            if (!isCustom) {
                add("${OfficialCatalogDefaults.PUBLISH_PAGE_URL}publish.js")
                addAll(OfficialCatalogDefaults.PUBLISH_CF_PAGES_JS)
                addAll(OfficialCatalogDefaults.PUBLISH_HTML_MIRRORS)
                addAll(OfficialCatalogDefaults.PUBLISH_LINK_MIRRORS)
            }
        }.distinct()
    }

    internal fun extractPublishScriptUrlFromHtml(pageUrl: String, html: String): String? {
        val match = Regex("""<script[^>]+src=["']([^"']*publish[^"']*\.js(?:\?[^"']*)?)["']""", RegexOption.IGNORE_CASE)
            .find(html) ?: return null
        val src = match.groupValues[1].trim()
        if (src.isEmpty()) return null
        return runCatching {
            URI(pageUrl).resolve(src).toString()
        }.getOrNull()
    }

    /**
     * Unified multi-format parser returning `(directLines, permanentLines, formatLabel)`.
     */
    fun parsePublishContent(
        rawContent: String,
        sourceUrl: String = ""
    ): Triple<List<ServerLine>, List<ServerLine>, String>? {
        // 1. Classic publish.js with SPEED_LINES & PERMANENT_DOMAINS
        parsePublishScript(rawContent)?.let { (direct, perm) ->
            return Triple(direct, perm, "publish.js")
        }

        // 2. Cloudflare Pages wildcard publish.js with urls = [...] & subdomains = [...]
        parseWildcardPublishJs(rawContent)?.let { (direct, perm) ->
            return Triple(direct, perm, "wildcard-js")
        }

        // 3. HTML publish mirror with data-url="https://..."
        parseHtmlDataUrlMirror(rawContent)?.let { (direct, perm) ->
            return Triple(direct, perm, "html-mirror")
        }

        // 4. Plain-text / Markdown link scan (README.md, raw text, or HTML anchor fallback)
        if (!sourceUrl.substringBefore("?").endsWith(".js", ignoreCase = true) ||
            rawContent.contains("http://") || rawContent.contains("https://")
        ) {
            parsePlainLinksMirror(rawContent)?.let { (direct, perm) ->
                return Triple(direct, perm, "link-scan")
            }
        }

        return null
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

    /**
     * Parses Cloudflare Pages `publish.js` format:
     * `const urls = ['zekpkeusp.cc', 'kplsifomz.cc']; const subdomains = ['a1b2', 'c3d4'];`
     */
    fun parseWildcardPublishJs(jsCode: String): Pair<List<ServerLine>, List<ServerLine>>? {
        val urlsMatch = WILDCARD_URLS_REGEX.find(jsCode) ?: return null
        val rawUrls = QUOTED_STRING_REGEX.findAll(urlsMatch.groupValues[1])
            .map { it.groupValues[1].trim() }
            .filter { it.isNotBlank() }
            .toList()
        if (rawUrls.isEmpty()) return null

        val subdomains = WILDCARD_SUBS_REGEX.find(jsCode)?.let { m ->
            QUOTED_STRING_REGEX.findAll(m.groupValues[1])
                .map { it.groupValues[1].trim().trim('.') }
                .filter { it.isNotBlank() && it.all { ch -> ch.isLetterOrDigit() || ch == '-' } }
                .distinct()
                .toList()
        }.orEmpty()

        val expandedOrigins = linkedSetOf<String>()
        rawUrls.forEachIndexed { idx, rawEntry ->
            val cleanedHost = rawEntry
                .removePrefix("https://")
                .removePrefix("http://")
                .substringBefore("/")
                .trim()
                .lowercase()
            if (cleanedHost.isEmpty() || !cleanedHost.contains(".")) return@forEachIndexed
            if (isIgnoredHost(cleanedHost)) return@forEachIndexed

            val labelCount = cleanedHost.split('.').size
            if (subdomains.isNotEmpty() && labelCount == 2 && !isPermanentBrandHost(cleanedHost)) {
                val pickCount = minOf(WILDCARD_SUBS_PER_BASE, subdomains.size)
                for (offset in 0 until pickCount) {
                    val sub = subdomains[(idx * pickCount + offset) % subdomains.size]
                    expandedOrigins.add("https://$sub.$cleanedHost")
                }
            } else {
                expandedOrigins.add("https://$cleanedHost")
            }
        }

        return classifyDiscoveredOrigins(expandedOrigins, idPrefix = "cf")
    }

    /**
     * Parses HTML mirror pages containing `data-url="https://..."` attributes
     * (e.g. `https://huangguoai.ai/`, `https://hgai15.com/`).
     */
    fun parseHtmlDataUrlMirror(html: String): Pair<List<ServerLine>, List<ServerLine>>? {
        val origins = linkedSetOf<String>()
        for (match in DATA_URL_REGEX.findAll(html)) {
            normalizeOrigin(match.groupValues[1])?.let { origin ->
                if (!isIgnoredHost(extractHost(origin))) {
                    origins.add(origin)
                }
            }
        }
        return classifyDiscoveredOrigins(origins, idPrefix = "html")
    }

    /**
     * Scans plain-text / Markdown / README mirrors for valid HTTPS origins while
     * filtering out social channels, code hosting, CDNs, and static assets.
     */
    fun parsePlainLinksMirror(content: String): Pair<List<ServerLine>, List<ServerLine>>? {
        val origins = linkedSetOf<String>()
        for (match in PLAIN_URL_REGEX.findAll(content)) {
            val rawUrl = match.value.trimEnd('.', ',', ';', ')', ']', '"', '\'', '>')
            val pathOnly = rawUrl.substringBefore("?").substringBefore("#").lowercase()
            if (IGNORED_ASSET_EXTENSIONS.any { pathOnly.endsWith(it) }) continue
            val origin = normalizeOrigin(rawUrl) ?: continue
            val host = extractHost(origin)
            if (isIgnoredHost(host)) continue
            origins.add(origin)
        }
        return classifyDiscoveredOrigins(origins, idPrefix = "link")
    }

    private fun classifyDiscoveredOrigins(
        origins: Collection<String>,
        idPrefix: String
    ): Pair<List<ServerLine>, List<ServerLine>>? {
        if (origins.isEmpty()) return null
        val direct = mutableListOf<ServerLine>()
        val permanent = mutableListOf<ServerLine>()

        origins.forEach { origin ->
            val host = extractHost(origin)
            if (isPermanentBrandHost(host)) {
                val idx = permanent.size + 1
                permanent.add(
                    ServerLine(
                        id = "perm-$idPrefix-$idx",
                        name = "官方主入口 ${idx.toString().padStart(2, '0')}",
                        url = origin,
                        category = "permanent",
                        tag = "主域",
                        baseMs = 35,
                        isOfficial = true
                    )
                )
            } else {
                val idx = direct.size + 1
                direct.add(
                    ServerLine(
                        id = "speed-$idPrefix-$idx",
                        name = "国内直连线路 ${idx.toString().padStart(2, '0')}",
                        url = origin,
                        category = "direct",
                        tag = "自动发现",
                        baseMs = 28,
                        isOfficial = true
                    )
                )
            }
        }

        return if (direct.isNotEmpty() || permanent.isNotEmpty()) {
            direct.take(12) to permanent.take(8)
        } else null
    }

    private fun normalizeOrigin(rawUrl: String): String? {
        return runCatching {
            val uri = URI(rawUrl.trim())
            val scheme = uri.scheme?.lowercase() ?: return null
            if (scheme != "http" && scheme != "https") return null
            val host = uri.host?.lowercase()?.takeIf { it.contains(".") } ?: return null
            val portPart = if (uri.port > 0 && uri.port != 80 && uri.port != 443) ":${uri.port}" else ""
            "$scheme://$host$portPart"
        }.getOrNull()
    }

    private fun extractHost(origin: String): String =
        runCatching { URI(origin).host?.lowercase().orEmpty() }.getOrDefault("")

    private fun isPermanentBrandHost(host: String): Boolean {
        val h = host.lowercase()
        return h == "huangguoai.com" ||
            h == "huangguoai.ai" ||
            h == "huangguoai.me" ||
            h.matches(Regex("""^hgai\d+\.(com|net|org|ai)$""")) ||
            h.matches(Regex("""^huangguo\d*\.(com|net|org|ai|me)$"""))
    }

    private fun isIgnoredHost(host: String): Boolean {
        val h = host.lowercase()
        if (h.isBlank() || !h.contains(".") || h == "localhost") return true
        return IGNORED_HOST_SUFFIXES.any { suffix -> h == suffix || h.endsWith(".$suffix") }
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
        private const val SYNC_TOTAL_BUDGET_MS = 18_000L
        private const val WILDCARD_SUBS_PER_BASE = 2
        private const val BROWSER_UA =
            "Mozilla/5.0 (Linux; Android 13; Mobile) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/130.0.0.0 Mobile Safari/537.36"

        private val TRAILING_COMMA_REGEX = Regex(""",\s*([}\]])""")
        private val UNQUOTED_KEY_REGEX = Regex("""([{\[,]\s*)([a-zA-Z_][a-zA-Z0-9_]*)\s*:""")
        private val WILDCARD_URLS_REGEX = Regex("""(?:(?:const|let|var)\s+)?urls\s*=\s*\[([\s\S]*?)\]""")
        private val WILDCARD_SUBS_REGEX = Regex("""(?:(?:const|let|var)\s+)?subdomains\s*=\s*\[([\s\S]*?)\]""")
        private val QUOTED_STRING_REGEX = Regex("""['"]([^'"]+)['"]""")
        private val DATA_URL_REGEX = Regex("""data-url\s*=\s*["'](https?://[^"']+)["']""", RegexOption.IGNORE_CASE)
        private val PLAIN_URL_REGEX = Regex("""https?://[a-zA-Z0-9._~:/?#\[\]@!$&'()*+,;=%-]+""")

        private val IGNORED_ASSET_EXTENSIONS = listOf(
            ".js", ".css", ".png", ".jpg", ".jpeg", ".gif", ".webp", ".svg", ".ico", ".woff", ".woff2", ".ttf", ".apk"
        )
        private val IGNORED_HOST_SUFFIXES = setOf(
            "github.com", "github.io", "githubusercontent.com", "gitlab.com", "pages.dev",
            "cloudflare.com", "cloudflareinsights.com", "jsdelivr.net", "unpkg.com", "cdnjs.cloudflare.com",
            "t.me", "telegram.me", "x.com", "twitter.com", "tiktok.com", "youtube.com", "youtu.be",
            "google.com", "googleapis.com", "gstatic.com", "w3.org", "schema.org", "apple.com", "android.com"
        )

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
                URI(baseUrl).host?.takeIf { it.isNotBlank() } ?: "自定义"
            }.getOrDefault("自定义")
        }
    }
}
