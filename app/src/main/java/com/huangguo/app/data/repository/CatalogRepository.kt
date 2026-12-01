package com.huangguo.app.data.repository

import android.content.Context
import com.huangguo.app.core.network.ApiClient
import com.huangguo.app.core.util.suspendRunCatching
import com.huangguo.app.data.model.ApiTestResult
import com.huangguo.app.data.model.ChannelDramasResult
import com.huangguo.app.data.model.Drama
import com.huangguo.app.data.model.DramaCategory
import com.huangguo.app.data.model.HomePayload
import com.huangguo.app.data.model.HomeSections
import com.huangguo.app.data.model.HotSearchPayload
import com.huangguo.app.data.model.HuangguoVideoItem
import com.huangguo.app.data.model.OfficialCatalogDefaults
import com.huangguo.app.data.model.OfficialTagCategory
import com.huangguo.app.data.model.OfficialTagItem
import com.huangguo.app.data.model.RankingType
import com.huangguo.app.data.model.TagApiCategoriesPayload
import com.huangguo.app.data.model.TagCatalogResult
import com.huangguo.app.data.model.Topic
import com.huangguo.app.data.model.TopicDetailPayload
import com.huangguo.app.data.model.TopicDetailResult
import com.huangguo.app.data.model.TopicsListPayload
import com.huangguo.app.data.model.VideosListPayload
import com.huangguo.app.data.parser.DramaMapper
import com.huangguo.app.data.parser.HomeHtmlFallback
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withContext
import java.net.URLEncoder

class CatalogRepository(
    private val context: Context,
    private val apiClient: ApiClient
) {
    @Volatile
    private var cachedBundledTags: List<OfficialTagCategory>? = null

    private suspend fun getBundledTagCategories(): List<OfficialTagCategory> {
        cachedBundledTags?.let { return it }
        return withContext(Dispatchers.IO) {
            cachedBundledTags?.let { return@withContext it }
            val raw = runCatching {
                context.assets.open("official_tags.json").bufferedReader().use { it.readText() }
            }.getOrDefault("[]")
            DramaMapper.parseOfficialTagsJson(raw, apiClient.json).also {
                cachedBundledTags = it
            }
        }
    }

    suspend fun loadHomeSections(
        baseUrl: String,
        forceRefresh: Boolean = false
    ): HomeSections = coroutineScope {
        val base = DramaMapper.normalizeBaseUrl(baseUrl).ifBlank { OfficialCatalogDefaults.DEFAULT_BASE_URL }
        val htmlDef = async {
            suspendRunCatching {
                val html = apiClient.getText("$base/", ttlMs = CATALOG_TTL_MS, forceRefresh = forceRefresh)
                HomeHtmlFallback.parseHomeSectionsFromHtml(html)
            }.getOrNull()
        }
        val homeDef = async {
            suspendRunCatching {
                apiClient.getEnvelope(
                    url = "$base/api/home",
                    dataSerializer = HomePayload.serializer(),
                    ttlMs = CATALOG_TTL_MS,
                    forceRefresh = forceRefresh
                )
            }.getOrNull()
        }
        val origDef = async {
            suspendRunCatching {
                apiClient.getEnvelope(
                    url = "$base/api/videos?is_original=1&page=1&size=6&sort=new",
                    dataSerializer = VideosListPayload.serializer(),
                    ttlMs = CATALOG_TTL_MS,
                    forceRefresh = forceRefresh
                )
            }.getOrNull()
        }
        val hotDef = async {
            suspendRunCatching {
                fetchRankings(base, RankingType.HOT, page = 1, size = 8, forceRefresh = forceRefresh)
            }.getOrDefault(emptyList())
        }
        val rotatedFeaturedDef = if (forceRefresh) {
            async<List<Drama>> {
                suspendRunCatching {
                    fetchFreshFeaturedDramas(base, limit = 12)
                }.getOrDefault(emptyList())
            }
        } else null

        val htmlSections = htmlDef.await()
        val homePayload = homeDef.await()
        val origPayload = origDef.await()
        val hotList = hotDef.await()
        val rotatedFeatured = rotatedFeaturedDef?.await().orEmpty()

        val apiFeatured = homePayload?.featured.orEmpty().map { DramaMapper.transformVideoItem(it) }.distinctBy { it.id }
        val apiLatest = homePayload?.latest.orEmpty().map { DramaMapper.transformVideoItem(it) }.distinctBy { it.id }
        val apiOriginal = origPayload?.items.orEmpty().map { DramaMapper.transformVideoItem(it) }.distinctBy { it.id }
        val apiTopics = homePayload?.topicRec.orEmpty().mapIndexed { i, t -> DramaMapper.transformTopicItem(t, i) }.distinctBy { it.id }

        // Prefer live website SSR sections so homepage matches huangguoai.com 1:1
        // and "精选推荐" is distinct from "热播短剧". On pull-to-refresh, rotate featured picks.
        val original = htmlSections?.original?.takeIf { it.isNotEmpty() } ?: apiOriginal
        val featured = rotatedFeatured.takeIf { it.isNotEmpty() }
            ?: htmlSections?.featured?.takeIf { it.isNotEmpty() }
            ?: apiFeatured
        val latest = htmlSections?.latest?.takeIf { it.isNotEmpty() } ?: apiLatest
        val hot = htmlSections?.hot?.takeIf { it.isNotEmpty() } ?: hotList.take(8)
        val topics = apiTopics.ifEmpty { htmlSections?.topics.orEmpty() }

        if (original.isNotEmpty() || featured.isNotEmpty() || latest.isNotEmpty() || hot.isNotEmpty()) {
            return@coroutineScope HomeSections(
                original = original,
                featured = featured,
                latest = latest,
                hot = hot,
                topics = topics
            )
        }

        throw IllegalStateException("无法获取首页数据，请检查网络连接或切换其他线路")
    }

    suspend fun fetchFreshFeaturedDramas(
        baseUrl: String,
        excludeIds: Set<String> = emptySet(),
        limit: Int = 12
    ): List<Drama> {
        val base = DramaMapper.normalizeBaseUrl(baseUrl).ifBlank { OfficialCatalogDefaults.DEFAULT_BASE_URL }
        val nonce = System.currentTimeMillis()

        val randomHtmlCards = suspendRunCatching {
            val html = apiClient.getText(
                url = "$base/ai-duanju/random/?_t=$nonce",
                ttlMs = 0L,
                forceRefresh = true
            )
            HomeHtmlFallback.parseChannelPanelFromHtml(
                html = html,
                panelName = "random",
                defaultCategory = DramaCategory.DUANJU
            ).dramas
        }.getOrDefault(emptyList())

        val candidates = if (randomHtmlCards.isNotEmpty()) {
            randomHtmlCards
        } else {
            val randomTag = OfficialCatalogDefaults.POPULAR_TAGS.random()
            suspendRunCatching {
                val url = buildTagApiUrl(base, randomTag, page = 1, size = limit.coerceAtLeast(12), sortMode = "random", nonce = nonce)
                apiClient.getEnvelope(
                    url = url,
                    dataSerializer = VideosListPayload.serializer(),
                    ttlMs = 0L,
                    forceRefresh = true
                )?.items.orEmpty().map { DramaMapper.transformVideoItem(it) }.distinctBy { it.id }
            }.getOrDefault(emptyList())
        }

        return prioritizeFreshItems(candidates, excludeIds, limit)
    }

    suspend fun fetchChannelDramas(
        baseUrl: String,
        channel: DramaCategory,
        page: Int = 1,
        sortMode: String = "hot", // "hot" | "latest" | "random" | "all" | "manju" | "duanju"
        subFilter: String? = null,
        size: Int = 24,
        forceRefresh: Boolean = false
    ): ChannelDramasResult {
        val base = DramaMapper.normalizeBaseUrl(baseUrl).ifBlank { OfficialCatalogDefaults.DEFAULT_BASE_URL }
        val effectiveSub = subFilter ?: sortMode
        val isRandom = effectiveSub == "random" || effectiveSub == "recommended"
        val nonce = if (isRandom) System.currentTimeMillis() else null

        val htmlSpec = buildChannelHtmlSpec(base, channel, effectiveSub, page, nonce)
        if (htmlSpec != null) {
            val panelResult = suspendRunCatching {
                val html = apiClient.getText(
                    url = htmlSpec.url,
                    ttlMs = if (isRandom) 0L else DETAIL_TTL_MS,
                    forceRefresh = forceRefresh || isRandom
                )
                HomeHtmlFallback.parseChannelPanelFromHtml(
                    html = html,
                    panelName = htmlSpec.panelName,
                    defaultCategory = htmlSpec.defaultCategory
                )
            }.getOrNull()
            if (panelResult != null && panelResult.dramas.isNotEmpty()) {
                val items = panelResult.dramas
                val total = (panelResult.total ?: items.size).coerceAtLeast(items.size)
                val hasMore = panelResult.total != null && page * items.size < total
                return ChannelDramasResult(
                    dramas = items,
                    total = total,
                    page = page,
                    hasMore = hasMore
                )
            }
        }

        val effectiveSort = when (effectiveSub) {
            "hot", "recommended", "random" -> "hot"
            "latest", "new", "all", "manju", "duanju" -> "new"
            else -> if (sortMode == "hot" || sortMode == "recommended" || sortMode == "random") "hot" else "new"
        }

        val params = buildList {
            add("page=$page")
            add("size=$size")
            when (channel) {
                DramaCategory.DUANJU -> {
                    add("cate_id=24")
                    add("sort=$effectiveSort")
                }
                DramaCategory.MANJU -> {
                    add("cate_id=25")
                    add("sort=$effectiveSort")
                }
                DramaCategory.AI_FACE -> {
                    add("cate_id=26")
                    add("sort=$effectiveSort")
                }
                DramaCategory.AI_MOD -> {
                    add("cate_id=27")
                    add("sort=$effectiveSort")
                }
                DramaCategory.ORIGINAL -> {
                    add("is_original=1")
                    if (effectiveSub == "manju") add("cate_id=25")
                    else if (effectiveSub == "duanju") add("cate_id=24")
                    add("sort=$effectiveSort")
                }
                DramaCategory.RANKINGS -> add("sort=hot")
                else -> add("sort=$effectiveSort")
            }
        }
        val url = "$base/api/videos?${params.joinToString("&")}"
        val data = apiClient.getEnvelope(
            url = url,
            dataSerializer = VideosListPayload.serializer(),
            ttlMs = DETAIL_TTL_MS,
            forceRefresh = forceRefresh
        )
        val items = data?.items.orEmpty().map { DramaMapper.transformVideoItem(it) }.distinctBy { it.id }
        val total = data?.pagination?.total ?: items.size
        return ChannelDramasResult(
            dramas = items,
            total = total,
            page = page,
            hasMore = page * size < total
        )
    }

    suspend fun fetchTopics(baseUrl: String, forceRefresh: Boolean = false): List<Topic> {
        val base = DramaMapper.normalizeBaseUrl(baseUrl).ifBlank { OfficialCatalogDefaults.DEFAULT_BASE_URL }
        val data = suspendRunCatching {
            apiClient.getEnvelope(
                url = "$base/api/topics",
                dataSerializer = TopicsListPayload.serializer(),
                ttlMs = CATALOG_TTL_MS,
                forceRefresh = forceRefresh
            )
        }.getOrNull()
        return data?.items.orEmpty()
            .mapIndexed { idx, item -> DramaMapper.transformTopicItem(item, idx) }
            .distinctBy { it.id }
    }

    suspend fun fetchTopicDetail(
        baseUrl: String,
        slugOrId: String,
        page: Int = 1,
        size: Int = 24
    ): TopicDetailResult? {
        val base = DramaMapper.normalizeBaseUrl(baseUrl).ifBlank { OfficialCatalogDefaults.DEFAULT_BASE_URL }
        var resolvedSlug = DramaMapper.topicIdToSlugCache[slugOrId] ?: slugOrId
        if (resolvedSlug.all { it.isDigit() } && !DramaMapper.topicIdToSlugCache.containsKey(resolvedSlug)) {
            val all = fetchTopics(base)
            all.firstOrNull { it.id == slugOrId || it.slug == slugOrId }?.slug?.let { resolvedSlug = it }
        }

        val url = "$base/api/topics/${encodePathSegment(resolvedSlug)}?page=$page&size=$size"
        val data = suspendRunCatching {
            apiClient.getEnvelope(url, TopicDetailPayload.serializer(), ttlMs = CATALOG_TTL_MS)
        }.getOrNull() ?: return null

        val topicItem = data.topic ?: return null
        val dramas = data.videos?.items.orEmpty().map { DramaMapper.transformVideoItem(it) }.distinctBy { it.id }
        val topic = DramaMapper.transformTopicItem(topicItem, 0).copy(dramaIds = dramas.map { it.id })
        val pagination = data.videos?.pagination
        val total = pagination?.total ?: topic.videoCount ?: dramas.size
        val currentPage = pagination?.page ?: page
        val totalPages = pagination?.pages ?: ((total + size - 1) / size)
        val related = data.related.mapIndexed { idx, rt -> DramaMapper.transformTopicItem(rt, idx) }.distinctBy { it.id }
        return TopicDetailResult(
            topic = topic,
            dramas = dramas,
            total = total,
            page = currentPage,
            hasMore = currentPage < totalPages,
            relatedTopics = related
        )
    }

    suspend fun fetchRankings(
        baseUrl: String,
        type: RankingType,
        page: Int = 1,
        size: Int = 20,
        forceRefresh: Boolean = false
    ): List<Drama> {
        val base = DramaMapper.normalizeBaseUrl(baseUrl).ifBlank { OfficialCatalogDefaults.DEFAULT_BASE_URL }
        val endpoint = when (type) {
            RankingType.HOT, RankingType.RECOMMEND, RankingType.POTENTIAL -> "$base/api/ranks/${type.apiKey}"
            RankingType.COMIC -> "$base/api/videos?page=$page&size=$size&cate_id=25&sort=hot"
            RankingType.NEW -> "$base/api/videos?page=$page&size=$size&sort=new"
        }

        val items = suspendRunCatching {
            apiClient.getEnvelope(endpoint, VideosListPayload.serializer(), ttlMs = CATALOG_TTL_MS, forceRefresh = forceRefresh)?.items.orEmpty()
        }.getOrDefault(emptyList())

        if (items.isNotEmpty()) {
            return items.take(size).map { DramaMapper.transformVideoItem(it) }.distinctBy { it.id }
        }

        if (type == RankingType.HOT || type == RankingType.RECOMMEND || type == RankingType.POTENTIAL) {
            val fallbackSort = if (type == RankingType.POTENTIAL) "new" else "hot"
            val fallbackItems = suspendRunCatching {
                apiClient.getEnvelope(
                    "$base/api/videos?page=$page&size=$size&sort=$fallbackSort",
                    VideosListPayload.serializer(),
                    ttlMs = CATALOG_TTL_MS,
                    forceRefresh = forceRefresh
                )?.items.orEmpty()
            }.getOrDefault(emptyList())
            return fallbackItems.map { DramaMapper.transformVideoItem(it) }.distinctBy { it.id }
        }
        return emptyList()
    }

    suspend fun fetchDramasByTag(
        baseUrl: String,
        tag: String,
        page: Int = 1,
        size: Int = 24,
        sortMode: String = TAG_SORT_DEFAULT,
        forceRefresh: Boolean = false
    ): TagCatalogResult? {
        val base = DramaMapper.normalizeBaseUrl(baseUrl).ifBlank { OfficialCatalogDefaults.DEFAULT_BASE_URL }
        val slug = DramaMapper.getTagSlug(tag)
        val tagName = DramaMapper.getTagNameBySlug(tag)
        val normalizedSort = normalizeTagSort(sortMode)

        // Default mode aligns 1:1 with the website's SSR /tag/{slug}/?page=N page
        if (normalizedSort == TAG_SORT_DEFAULT) {
            val html = suspendRunCatching {
                apiClient.getText(
                    url = buildTagPageHtmlUrl(base, slug, page),
                    ttlMs = CATALOG_TTL_MS,
                    forceRefresh = forceRefresh
                )
            }.getOrNull()
            val htmlResult = html?.let { HomeHtmlFallback.parseTagPageFallback(it, tagName, slug) }
            if (htmlResult != null) return htmlResult
        }

        val isRandom = normalizedSort == TAG_SORT_RANDOM
        val nonce = if (isRandom) System.currentTimeMillis() else null
        val url = buildTagApiUrl(
            base = base,
            tagName = tagName,
            page = page,
            size = size,
            sortMode = normalizedSort,
            nonce = nonce
        )
        val jsonResult = suspendRunCatching {
            val data = apiClient.getEnvelope(
                url = url,
                dataSerializer = VideosListPayload.serializer(),
                ttlMs = if (isRandom) 0L else CATALOG_TTL_MS,
                forceRefresh = forceRefresh || isRandom
            )
            val items = data?.items.orEmpty()
            if (items.isNotEmpty()) {
                val dramas = items.map { DramaMapper.transformVideoItem(it) }.distinctBy { it.id }
                TagCatalogResult(
                    tagName = tagName,
                    tagSlug = slug,
                    totalCount = data?.pagination?.total ?: dramas.size,
                    dramas = dramas
                )
            } else null
        }.getOrNull()
        if (jsonResult != null) return jsonResult

        if (normalizedSort != TAG_SORT_DEFAULT) {
            val html = suspendRunCatching {
                apiClient.getText(
                    url = buildTagPageHtmlUrl(base, slug, page),
                    ttlMs = CATALOG_TTL_MS,
                    forceRefresh = forceRefresh
                )
            }.getOrNull() ?: return null
            return HomeHtmlFallback.parseTagPageFallback(html, tagName, slug)
        }
        return null
    }

    suspend fun fetchOfficialTags(baseUrl: String): List<OfficialTagCategory> {
        val base = DramaMapper.normalizeBaseUrl(baseUrl).ifBlank { OfficialCatalogDefaults.DEFAULT_BASE_URL }
        val remote = suspendRunCatching {
            val data = apiClient.getEnvelope(
                "$base/api/tags/",
                TagApiCategoriesPayload.serializer(),
                ttlMs = TAGS_TTL_MS,
                validateEnvelope = false
            )
            data?.categories.orEmpty().filter { it.tags.isNotEmpty() }.map { cat ->
                OfficialTagCategory(
                    id = cat.id,
                    name = cat.name,
                    code = cat.code,
                    tags = cat.tags.map {
                        OfficialTagItem(
                            id = it.id,
                            name = it.name,
                            slug = it.slug,
                            isHot = it.isHot == true,
                            hotScore = it.hotScore ?: 0
                        )
                    }
                )
            }.also { DramaMapper.registerOfficialTags(it) }
        }.getOrNull()
        return if (!remote.isNullOrEmpty()) remote else getBundledTagCategories()
    }

    suspend fun fetchDramaDetail(baseUrl: String, dramaId: String, forceRefresh: Boolean = false): Drama? {
        val base = DramaMapper.normalizeBaseUrl(baseUrl).ifBlank { OfficialCatalogDefaults.DEFAULT_BASE_URL }
        val url = "$base/api/videos/${encodePathSegment(dramaId)}"
        val data = suspendRunCatching {
            apiClient.getEnvelope(url, HuangguoVideoItem.serializer(), ttlMs = DETAIL_TTL_MS, forceRefresh = forceRefresh)
        }.getOrNull() ?: return null
        return DramaMapper.transformVideoItem(data).copy(detailLoaded = true)
    }

    suspend fun searchRemoteDramas(baseUrl: String, query: String): List<Drama> {
        val q = query.trim()
        if (q.isEmpty()) return emptyList()
        val base = DramaMapper.normalizeBaseUrl(baseUrl).ifBlank { OfficialCatalogDefaults.DEFAULT_BASE_URL }
        val encoded = URLEncoder.encode(q, "UTF-8")
        val data = suspendRunCatching {
            apiClient.getEnvelope("$base/api/search?q=$encoded", VideosListPayload.serializer(), ttlMs = 30_000L)
        }.getOrNull()
        return data?.items.orEmpty().map { DramaMapper.transformVideoItem(it) }.distinctBy { it.id }
    }

    suspend fun fetchHotSearchKeywords(baseUrl: String): List<String> {
        val base = DramaMapper.normalizeBaseUrl(baseUrl).ifBlank { OfficialCatalogDefaults.DEFAULT_BASE_URL }
        val remote = suspendRunCatching {
            val data = apiClient.getEnvelope(
                "$base/api/search/hot",
                HotSearchPayload.serializer(),
                ttlMs = 5 * 60_000L,
                validateEnvelope = false
            )
            data?.items.orEmpty().map { it.word.trim() }.filter { it.isNotEmpty() }.distinct()
        }.getOrNull()
        return if (!remote.isNullOrEmpty()) remote else OfficialCatalogDefaults.HOT_SEARCH_TERMS
    }

    suspend fun testCustomApiEndpoint(rawUrl: String): ApiTestResult {
        if (!DramaMapper.isValidHttpUrl(rawUrl)) {
            return ApiTestResult(ok = false, message = "请输入以 http:// 或 https:// 开头的有效片源地址")
        }
        val base = DramaMapper.normalizeBaseUrl(rawUrl)
        val startNs = System.nanoTime()
        return try {
            val data = apiClient.getEnvelope(
                url = "$base/api/videos?page=1&size=5",
                dataSerializer = VideosListPayload.serializer(),
                forceRefresh = true,
                validateEnvelope = false
            )
            val latencyMs = ((System.nanoTime() - startNs) / 1_000_000L).toInt().coerceAtLeast(10)
            val items = data?.items.orEmpty()
            val total = data?.pagination?.total ?: items.size
            if (items.isNotEmpty()) {
                ApiTestResult(
                    ok = true,
                    message = "成功连通黄果短剧 API（共收录 $total 部短剧，耗时 ${latencyMs}ms）",
                    count = total,
                    latencyMs = latencyMs
                )
            } else {
                ApiTestResult(
                    ok = false,
                    message = "接口可访问（${latencyMs}ms），但未返回剧集列表",
                    latencyMs = latencyMs
                )
            }
        } catch (ce: CancellationException) {
            throw ce
        } catch (e: Exception) {
            ApiTestResult(ok = false, message = e.message ?: "接口连接失败，请检查网络或代理")
        }
    }

    data class ChannelHtmlSpec(
        val url: String,
        val panelName: String,
        val defaultCategory: DramaCategory
    )

    companion object {
        private const val CATALOG_TTL_MS = 2 * 60 * 1000L
        private const val DETAIL_TTL_MS = 60 * 1000L
        private const val TAGS_TTL_MS = 10 * 60 * 1000L

        const val TAG_SORT_DEFAULT = "default"
        const val TAG_SORT_HOT = "hot"
        const val TAG_SORT_LATEST = "latest"
        const val TAG_SORT_RANDOM = "random"

        fun normalizeTagSort(sortMode: String?): String = when (sortMode?.trim()?.lowercase()) {
            TAG_SORT_HOT -> TAG_SORT_HOT
            TAG_SORT_LATEST, "new" -> TAG_SORT_LATEST
            TAG_SORT_RANDOM -> TAG_SORT_RANDOM
            else -> TAG_SORT_DEFAULT
        }

        fun buildChannelHtmlSpec(
            base: String,
            channel: DramaCategory,
            subFilter: String?,
            page: Int = 1,
            nonce: Long? = null
        ): ChannelHtmlSpec? {
            val normalizedBase = DramaMapper.normalizeBaseUrl(base)
            val safePage = page.coerceAtLeast(1)
            val sub = subFilter?.trim()?.lowercase().orEmpty()
            return when (channel) {
                DramaCategory.ORIGINAL -> when (sub) {
                    "manju", "comic" -> ChannelHtmlSpec(
                        url = "$normalizedBase/original/manju/?page=$safePage",
                        panelName = "comic",
                        defaultCategory = DramaCategory.ORIGINAL
                    )
                    "duanju", "short" -> ChannelHtmlSpec(
                        url = "$normalizedBase/original/duanju/?page=$safePage",
                        panelName = "short",
                        defaultCategory = DramaCategory.ORIGINAL
                    )
                    else -> ChannelHtmlSpec(
                        url = "$normalizedBase/original/?page=$safePage",
                        panelName = "drama",
                        defaultCategory = DramaCategory.ORIGINAL
                    )
                }
                DramaCategory.DUANJU, DramaCategory.MANJU -> when (sub) {
                    "latest", "new" -> ChannelHtmlSpec(
                        url = "$normalizedBase/${channel.route}/?page=$safePage",
                        panelName = "latest",
                        defaultCategory = channel
                    )
                    "random", "recommended" -> {
                        val suffix = if (nonce != null) "&_t=$nonce" else ""
                        ChannelHtmlSpec(
                            url = "$normalizedBase/${channel.route}/random/?page=$safePage$suffix",
                            panelName = "random",
                            defaultCategory = channel
                        )
                    }
                    else -> ChannelHtmlSpec(
                        url = "$normalizedBase/${channel.route}/hot/?page=$safePage",
                        panelName = "hot",
                        defaultCategory = channel
                    )
                }
                else -> null
            }
        }

        fun buildTagPageHtmlUrl(base: String, slug: String, page: Int = 1): String {
            val normalizedBase = DramaMapper.normalizeBaseUrl(base)
            val safePage = page.coerceAtLeast(1)
            val encodedSlug = encodePathSegment(slug)
            return if (safePage > 1) "$normalizedBase/tag/$encodedSlug/?page=$safePage"
            else "$normalizedBase/tag/$encodedSlug/"
        }

        fun buildTagApiUrl(
            base: String,
            tagName: String,
            page: Int = 1,
            size: Int = 24,
            sortMode: String = TAG_SORT_DEFAULT,
            nonce: Long? = null
        ): String {
            val normalizedBase = DramaMapper.normalizeBaseUrl(base)
            val safePage = page.coerceAtLeast(1)
            val normalizedSort = normalizeTagSort(sortMode)
            val params = buildList {
                add("page=$safePage")
                add("size=$size")
                if (normalizedSort != TAG_SORT_DEFAULT) {
                    add("sort=$normalizedSort")
                }
                if (nonce != null) {
                    add("_t=$nonce")
                }
            }
            return "$normalizedBase/api/videos/tag/${encodePathSegment(tagName)}?${params.joinToString("&")}"
        }

        fun prioritizeFreshItems(
            candidates: List<Drama>,
            excludeIds: Set<String>,
            limit: Int
        ): List<Drama> {
            val unique = candidates.distinctBy { it.id }
            if (unique.isEmpty() || excludeIds.isEmpty()) return unique.take(limit)
            val fresh = unique.filterNot { it.id in excludeIds }
            val fallback = unique.filter { it.id in excludeIds }
            return (fresh + fallback).take(limit)
        }

        private fun encodePathSegment(seg: String): String =
            URLEncoder.encode(seg, "UTF-8").replace("+", "%20")
    }
}
