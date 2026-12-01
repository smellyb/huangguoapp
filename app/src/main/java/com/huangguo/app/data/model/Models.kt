package com.huangguo.app.data.model

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonElement

// ========================
// UI & Domain Enums
// ========================

enum class DramaCategory(val displayName: String, val route: String, val cateId: Int?) {
    ALL("首页", "all", null),
    DUANJU("AI短剧", "ai-duanju", 24),
    MANJU("AI漫剧", "ai-manju", 25),
    AI_FACE("AI换脸", "ai-huanlian", 26),
    AI_MOD("AI魔改", "ai-mogai", 27),
    ORIGINAL("黄果原创", "original", 101),
    TOPICS("专题", "topics", 102),
    RANKINGS("排行榜", "ranks", 103);

    companion object {
        fun fromName(name: String?): DramaCategory = when (name?.trim()) {
            "首页", "全部" -> ALL
            "短剧", "AI短剧" -> DUANJU
            "漫剧", "AI漫剧" -> MANJU
            else -> entries.firstOrNull { it.displayName == name } ?: DUANJU
        }
    }
}

enum class RankingType(val apiKey: String, val label: String) {
    HOT("hot", "热播榜"),
    RECOMMEND("recommend", "推荐榜"),
    POTENTIAL("potential", "飙升榜"),
    NEW("new", "新剧榜"),
    COMIC("comic", "漫剧榜");

    companion object {
        val OFFICIAL_TABS: List<RankingType> = listOf(HOT, RECOMMEND, POTENTIAL)
    }
}

enum class QualityPreference(val key: String, val label: String) {
    AUTO("auto", "自动"),
    Q1080P("1080p", "1080P"),
    Q720P("720p", "720P"),
    Q480P("480p", "480P");

    companion object {
        fun fromKey(key: String?): QualityPreference =
            entries.firstOrNull { it.key.equals(key, ignoreCase = true) } ?: AUTO
    }
}

enum class FitMode(val key: String, val label: String) {
    CONTAIN("contain", "完整显示"),
    COVER("cover", "铺满屏幕"),
    AUTO("auto", "智能适配")
}

enum class AppThemeMode(val key: String, val label: String) {
    SYSTEM("system", "跟随系统"),
    LIGHT("light", "浅色"),
    DARK("dark", "深色");

    companion object {
        fun fromKey(key: String?): AppThemeMode =
            entries.firstOrNull { it.key.equals(key, ignoreCase = true) } ?: SYSTEM
    }
}

enum class DownloadStatus(val value: Int, val label: String) {
    QUEUED(0, "排队中"),
    DOWNLOADING(1, "下载中"),
    COMPLETED(2, "已缓存"),
    PAUSED(3, "已暂停"),
    FAILED(4, "下载失败");

    companion object {
        fun fromValue(value: Int): DownloadStatus =
            entries.firstOrNull { it.value == value } ?: FAILED
    }
}

object OfficialCatalogDefaults {
    const val DEFAULT_BASE_URL = "https://huangguoai.com"
    const val DEFAULT_IMAGE_CDN = "https://pic.qnlycc.cn"
    const val GITHUB_REPO = "smellyb/huangguoapp"
    const val PUBLISH_PAGE_URL = "https://huangguotv.github.io/"
    const val PUBLISH_PAGE_FALLBACK = "https://huangguo88.pages.dev/"
    val PUBLISH_CF_PAGES_JS: List<String> = listOf(
        "https://huangguoai.pages.dev/publish.js",
        "https://huang-guo.pages.dev/publish.js",
        "https://huangguo88.pages.dev/publish.js"
    )
    val PUBLISH_HTML_MIRRORS: List<String> = listOf(
        "https://huangguoai.ai/",
        "https://hgai15.com/"
    )
    val PUBLISH_LINK_MIRRORS: List<String> = listOf(
        "https://gitlab.com/huangguotv/huangguotv/-/raw/main/README.md"
    )
    const val OFFICIAL_SUPPORT_EMAIL = "huangguoaiai@gmail.com"

    val POPULAR_TAGS: List<String> = listOf(
        "现代", "都市", "乱伦", "大男主", "熟女", "绿帽", "后宫", "母子", "系统", "校园",
        "古风", "职场", "甜宠", "逆袭", "奇幻", "脑洞", "大女主", "ntr", "穿越", "年下"
    )

    val HOT_SEARCH_TERMS: List<String> = listOf(
        "女校唯一男教師", "前期太乖了", "选妃宴上，太子夜夜春", "开局审问精灵女王",
        "猩红入侵", "神瞳觉醒", "少妇白洁", "短剧", "漫剧", "都市", "古风",
        "时停手表", "黄果原创", "逆袭"
    )

    val PLAYBACK_RATES: List<Float> = listOf(0.75f, 1.0f, 1.25f, 1.5f, 2.0f)
}

// ========================
// Domain Entities
// ========================

@Serializable
data class CdnAuthConfig(
    @SerialName("m3u8Enabled") val m3u8Enabled: Boolean? = null,
    @SerialName("otherEnabled") val otherEnabled: Boolean? = null,
    @SerialName("authKey") val authKey: String? = null,
    @SerialName("authValue") val authValue: String? = null,
    @SerialName("app") val app: String? = null,
    @SerialName("imgEnabled") val imgEnabled: Boolean? = null,
    @SerialName("imgAuthKey") val imgAuthKey: String? = null,
    @SerialName("imgAuthValue") val imgAuthValue: String? = null
)

data class PlaybackTicket(
    val streamUrl: String,
    val hevcUrl: String? = null,
    val previewUrl: String? = null,
    val cdn: CdnAuthConfig? = null,
    val timestamp: Long? = null
) {
    fun resolveUrlForQuality(quality: QualityPreference): String = when (quality) {
        QualityPreference.Q1080P -> hevcUrl?.takeIf { it.isNotBlank() } ?: streamUrl
        QualityPreference.Q480P -> previewUrl?.takeIf { it.isNotBlank() } ?: streamUrl
        else -> streamUrl
    }

    fun toHeaders(): Map<String, String> {
        val headers = linkedMapOf<String, String>()
        val key = cdn?.authKey?.trim()
        val value = cdn?.authValue?.trim()
        if (!key.isNullOrEmpty() && !value.isNullOrEmpty()) {
            headers[key] = value
        }
        val appName = cdn?.app?.trim()
        if (!appName.isNullOrEmpty()) {
            headers["x-cdn-app"] = appName
        }
        return headers
    }
}

data class Episode(
    val number: Int,
    val title: String,
    val durationSeconds: Int = 90,
    val posterUrl: String? = null
)

data class Drama(
    val id: String,
    val title: String,
    val tagline: String = "",
    val category: DramaCategory = DramaCategory.DUANJU,
    val genres: List<String> = emptyList(),
    val posterUrl: String = "",
    val heroUrl: String = "",
    val status: String = "连载中",
    val totalEpisodes: Int = 1,
    val updatedEpisodes: Int = 1,
    val heatScore: Double? = null,
    val playCountLabel: String? = null,
    val likesBase: Int = 0,
    val rating: Double? = null,
    val metricLabel: String? = null,
    val metricValue: Double? = null,
    val rank: Int? = null,
    val releaseYear: String = "2026",
    val studio: String = "黄果短剧",
    val synopsis: String = "",
    val isFeatured: Boolean = false,
    val isNew: Boolean = false,
    val detailLoaded: Boolean = false,
    val episodes: List<Episode> = listOf(Episode(number = 1, title = "第 1 集"))
)

data class Topic(
    val id: String,
    val slug: String? = null,
    val title: String,
    val subtitle: String = "",
    val coverUrl: String = "",
    val dramaIds: List<String> = emptyList(),
    val videoCount: Int? = null,
    val accentNote: String = "精选专题"
)

data class HomeSections(
    val original: List<Drama> = emptyList(),
    val featured: List<Drama> = emptyList(),
    val latest: List<Drama> = emptyList(),
    val hot: List<Drama> = emptyList(),
    val topics: List<Topic> = emptyList()
)

data class TopicDetailResult(
    val topic: Topic,
    val dramas: List<Drama>,
    val total: Int,
    val page: Int,
    val hasMore: Boolean,
    val relatedTopics: List<Topic> = emptyList()
)

data class ChannelDramasResult(
    val dramas: List<Drama>,
    val total: Int,
    val page: Int,
    val hasMore: Boolean
)

data class TagCatalogResult(
    val tagName: String,
    val tagSlug: String,
    val totalCount: Int? = null,
    val intro: String? = null,
    val dramas: List<Drama> = emptyList()
)

@Serializable
data class OfficialTagItem(
    val id: Int,
    val name: String,
    val slug: String,
    val isHot: Boolean = false,
    val hotScore: Int = 0
)

@Serializable
data class OfficialTagCategory(
    val id: Int,
    val name: String,
    val code: String,
    val tags: List<OfficialTagItem> = emptyList()
)

@Serializable
data class ServerLine(
    val id: String,
    val name: String,
    val url: String,
    val category: String = "direct", // "direct" | "permanent" | "custom"
    val tag: String = "推荐",
    val baseMs: Int = 30,
    val latencyMs: Int? = null,
    val status: String = "idle", // "idle" | "testing" | "online" | "error"
    val isOfficial: Boolean = true,
    val errorMessage: String? = null
)

data class OfficialChannel(
    val type: String,
    val title: String,
    val handle: String,
    val link: String
)

data class VersionCheckResult(
    val ok: Boolean,
    val currentVersion: String,
    val latestVersion: String? = null,
    val hasUpdate: Boolean = false,
    val releaseName: String? = null,
    val releaseNotes: String? = null,
    val releaseUrl: String? = null,
    val downloadUrl: String? = null,
    val publishedAt: String? = null,
    val error: String? = null
)

data class ApiTestResult(
    val ok: Boolean,
    val message: String,
    val count: Int? = null,
    val latencyMs: Int? = null
)

// ========================
// Network Wire DTOs
// ========================

@Serializable
data class EnvelopeResponse<T>(
    val status: Int? = null,
    val msg: String? = null,
    val data: T? = null
)

@Serializable
data class PaginationDto(
    val page: Int? = null,
    val pages: Int? = null,
    val size: Int? = null,
    val total: Int? = null
)

@Serializable
data class VideosListPayload(
    val items: List<HuangguoVideoItem> = emptyList(),
    val pagination: PaginationDto? = null
)

@Serializable
data class HomePayload(
    val featured: List<HuangguoVideoItem> = emptyList(),
    val latest: List<HuangguoVideoItem> = emptyList(),
    @SerialName("topic_rec") val topicRec: List<HuangguoTopicItem> = emptyList()
)

@Serializable
data class TopicsListPayload(
    val items: List<HuangguoTopicItem> = emptyList()
)

@Serializable
data class TopicDetailPayload(
    val topic: HuangguoTopicItem? = null,
    val videos: VideosListPayload? = null,
    val related: List<HuangguoTopicItem> = emptyList()
)

@Serializable
data class HuangguoTopicItem(
    val id: JsonElement? = null,
    val title: String = "",
    val slug: String? = null,
    val cover: String? = null,
    val intro: String? = null,
    @SerialName("video_count") val videoCount: Int? = null
)

@Serializable
data class HuangguoEpisodeDto(
    @SerialName("ep_num") val epNum: Int = 1,
    val title: String = "",
    val duration: JsonElement? = null,
    val status: Int? = null
)

@Serializable
data class HuangguoAuthorDto(
    val name: String? = null,
    val avatar: String? = null
)

@Serializable
data class HuangguoMetricsDto(
    val play: Double? = null,
    val like: Double? = null,
    val collect: Double? = null,
    val comment: Double? = null
)

@Serializable
data class HuangguoCountsDto(
    val hot: Double? = null,
    val like: Double? = null,
    val collect: Double? = null,
    val comment: Double? = null
)

@Serializable
data class HuangguoVideoItem(
    val id: JsonElement? = null,
    @SerialName("video_id") val videoId: JsonElement? = null,
    val title: String = "",
    val desc: String? = null,
    val description: String? = null,
    val cover: String? = null,
    val hot: Double? = null,
    val duration: JsonElement? = null,
    @SerialName("cate_id") val cateId: JsonElement? = null,
    @SerialName("cate_name") val cateName: String? = null,
    val score: Double? = null,
    val tags: List<String> = emptyList(),
    val badge: String? = null,
    @SerialName("is_hot") val isHot: Int? = null,
    @SerialName("is_original") val isOriginal: Int? = null,
    @SerialName("new_at") val newAt: Long? = null,
    @SerialName("episode_count") val episodeCount: Int? = null,
    @SerialName("total_episodes") val totalEpisodes: Int? = null,
    @SerialName("is_finished") val isFinished: Boolean? = null,
    val episodes: List<HuangguoEpisodeDto> = emptyList(),
    val author: HuangguoAuthorDto? = null,
    @SerialName("play_at") val playAt: String? = null,
    @SerialName("created_at") val createdAt: String? = null,
    val metrics: HuangguoMetricsDto? = null,
    val counts: HuangguoCountsDto? = null,
    val rank: Int? = null,
    @SerialName("metric_label") val metricLabel: String? = null,
    @SerialName("metric_value") val metricValue: Double? = null,
    @SerialName("like_count") val likeCount: Int? = null
)

@Serializable
data class HotSearchWordDto(
    val word: String = ""
)

@Serializable
data class HotSearchPayload(
    val items: List<HotSearchWordDto> = emptyList()
)

@Serializable
data class TagApiTagDto(
    val id: Int,
    val name: String,
    val slug: String,
    @SerialName("is_hot") val isHot: Boolean? = null,
    @SerialName("hot_score") val hotScore: Int? = null
)

@Serializable
data class TagApiCategoryDto(
    val id: Int,
    val name: String,
    val code: String,
    val tags: List<TagApiTagDto> = emptyList()
)

@Serializable
data class TagApiCategoriesPayload(
    val categories: List<TagApiCategoryDto> = emptyList()
)

@Serializable
data class PlaybackStreamsDto(
    val main: String? = null,
    val hevc: String? = null,
    val preview: String? = null
)

@Serializable
data class PlaybackDataDto(
    val mode: Int? = null,
    val timestamp: Long? = null,
    @SerialName("manifest_method") val manifestMethod: String? = null,
    val streams: PlaybackStreamsDto? = null,
    val cdn: CdnAuthConfig? = null,
    @SerialName("video_url") val videoUrl: String? = null,
    @SerialName("video_url_hevc") val videoUrlHevc: String? = null
)

@Serializable
data class GitHubReleaseAssetDto(
    val name: String? = null,
    @SerialName("browser_download_url") val browserDownloadUrl: String? = null
)

@Serializable
data class GitHubReleaseDto(
    @SerialName("tag_name") val tagName: String? = null,
    val name: String? = null,
    val body: String? = null,
    @SerialName("html_url") val htmlUrl: String? = null,
    @SerialName("published_at") val publishedAt: String? = null,
    val assets: List<GitHubReleaseAssetDto> = emptyList()
)
