package com.huangguo.app.data.parser

import com.huangguo.app.data.model.Drama
import com.huangguo.app.data.model.DramaCategory
import com.huangguo.app.data.model.Episode
import com.huangguo.app.data.model.HomeSections
import com.huangguo.app.data.model.HuangguoTopicItem
import com.huangguo.app.data.model.HuangguoVideoItem
import com.huangguo.app.data.model.OfficialCatalogDefaults
import com.huangguo.app.data.model.OfficialTagCategory
import com.huangguo.app.data.model.RankingType
import com.huangguo.app.data.model.TagCatalogResult
import com.huangguo.app.data.model.Topic
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.intOrNull
import java.net.URI
import java.util.concurrent.ConcurrentHashMap

object DramaMapper {
    val topicIdToSlugCache = ConcurrentHashMap<String, String>()

    private val tagNameToSlug = ConcurrentHashMap<String, String>()
    private val tagSlugToName = ConcurrentHashMap<String, String>()

    fun registerOfficialTags(categories: List<OfficialTagCategory>) {
        categories.forEach { cat ->
            cat.tags.forEach { t ->
                if (t.name.isNotBlank() && t.slug.isNotBlank()) {
                    tagNameToSlug[t.name] = t.slug
                    tagSlugToName[t.slug.lowercase()] = t.name
                }
            }
        }
    }

    fun parseOfficialTagsJson(rawJson: String, json: Json): List<OfficialTagCategory> =
        runCatching {
            val list = json.decodeFromString(ListSerializer(OfficialTagCategory.serializer()), rawJson)
            registerOfficialTags(list)
            list
        }.getOrDefault(emptyList())

    fun getTagSlug(tag: String): String {
        val trimmed = tag.trim()
        return tagNameToSlug[trimmed] ?: trimmed.lowercase()
    }

    fun getTagNameBySlug(slug: String): String {
        val trimmed = slug.trim().lowercase()
        return tagSlugToName[trimmed] ?: slug.trim()
    }

    fun isValidHttpUrl(rawUrl: String): Boolean {
        val trimmed = rawUrl.trim()
        if (!trimmed.startsWith("http://") && !trimmed.startsWith("https://")) return false
        return runCatching {
            val uri = URI(trimmed)
            !uri.host.isNullOrBlank()
        }.getOrDefault(false)
    }

    fun normalizeBaseUrl(rawUrl: String): String =
        rawUrl.trim().trimEnd('/')

    fun normalizeImageUrl(rawUrl: String?): String {
        if (rawUrl.isNullOrBlank()) return ""
        val trimmed = rawUrl.trim().replace("\\", "/")
        if (trimmed.isEmpty()) return ""
        return when {
            trimmed.startsWith("data:") || trimmed.startsWith("blob:") -> trimmed
            trimmed.startsWith("//") -> "https:$trimmed"
            trimmed.startsWith("http://") ->
                if (trimmed.contains("pic.qnlycc.cn")) trimmed.replaceFirst("http://", "https://") else trimmed
            trimmed.startsWith("https://") -> trimmed
            trimmed.startsWith("/") -> "${OfficialCatalogDefaults.DEFAULT_IMAGE_CDN}$trimmed"
            else -> "${OfficialCatalogDefaults.DEFAULT_IMAGE_CDN}/$trimmed"
        }
    }

    fun cleanCoverUrl(rawUrl: String?): String {
        val normalized = normalizeImageUrl(rawUrl)
        if (normalized.isEmpty()) return ""
        val signatureParams = setOf("auth_key", "sign", "token", "wsSecret", "wsTime", "t", "_t")
        val idx = normalized.indexOf('?')
        if (idx < 0) return normalized
        val base = normalized.substring(0, idx)
        val query = normalized.substring(idx + 1)
        val kept = query.split("&").filter { param ->
            val key = param.substringBefore("=")
            key.isNotEmpty() && key !in signatureParams
        }
        return if (kept.isEmpty()) base else "$base?${kept.joinToString("&")}"
    }

    fun formatHeatLabel(heat: Double?): String? {
        if (heat == null || !heat.isFinite() || heat <= 0.0) return null
        return when {
            heat >= 10_000_000.0 -> "${"%.1f".format(heat / 10_000_000.0)}千万热度"
            heat >= 10_000.0 -> "${"%.1f".format(heat / 10_000.0)}万热度"
            else -> "${Math.round(heat)}热度"
        }
    }

    fun jsonElementAsString(el: JsonElement?): String {
        val prim = el as? JsonPrimitive ?: return ""
        return prim.content
    }

    fun jsonElementAsInt(el: JsonElement?): Int? {
        val prim = el as? JsonPrimitive ?: return null
        return prim.intOrNull ?: prim.doubleOrNull?.toInt() ?: prim.content.toIntOrNull()
    }

    fun deriveCategory(item: HuangguoVideoItem): DramaCategory {
        val tagsStr = item.tags.joinToString(" ")
        val title = item.title
        val cateId = jsonElementAsInt(item.cateId)
        val cateName = item.cateName.orEmpty()
        return when {
            tagsStr.contains("魔改") || cateId == 27 || cateName == "AI魔改" || title.contains("魔改") ->
                DramaCategory.AI_MOD
            tagsStr.contains("换脸") || cateId == 26 || cateName == "AI换脸" || title.contains("换脸") ->
                DramaCategory.AI_FACE
            tagsStr.contains("漫剧") || cateId == 25 || cateName == "漫剧" || title.contains("漫剧") ->
                DramaCategory.MANJU
            item.isOriginal == 1 || item.badge == "黄果原创" ->
                DramaCategory.ORIGINAL
            else -> DramaCategory.DUANJU
        }
    }

    fun deriveGenres(item: HuangguoVideoItem): List<String> {
        val cleanTags = item.tags.map { it.trim() }.filter { it.isNotEmpty() }
        if (cleanTags.isNotEmpty()) return cleanTags

        val combined = "${item.title} ${item.desc.orEmpty()} ${item.description.orEmpty()}"
        val detected = OfficialCatalogDefaults.POPULAR_TAGS.filter { combined.contains(it) }
        if (detected.isNotEmpty()) return detected

        return when {
            combined.contains("古") || combined.contains("仙侠") || combined.contains("武侠") -> listOf("古风")
            combined.contains("悬疑") || combined.contains("灵异") || combined.contains("恐怖") -> listOf("悬疑")
            combined.contains("科幻") || combined.contains("机甲") -> listOf("科幻")
            combined.contains("系统") || combined.contains("脑洞") || combined.contains("游戏") -> listOf("系统")
            combined.contains("逆袭") || combined.contains("打脸") || combined.contains("战神") -> listOf("逆袭")
            combined.contains("职场") || combined.contains("商战") -> listOf("职场")
            else -> listOf("都市")
        }
    }

    fun transformVideoItem(item: HuangguoVideoItem): Drama {
        val id = jsonElementAsString(item.id).ifEmpty { jsonElementAsString(item.videoId) }
        val posterUrl = normalizeImageUrl(item.cover)
        val totalEpisodes = listOf(
            item.totalEpisodes ?: 0,
            item.episodeCount ?: 0,
            item.episodes.size,
            1
        ).first { it > 0 }

        val durationSec = jsonElementAsInt(item.duration)?.takeIf { it > 0 } ?: 90
        val episodes = if (item.episodes.isNotEmpty()) {
            item.episodes.map { ep ->
                Episode(
                    number = ep.epNum,
                    title = ep.title.ifBlank { "第 ${ep.epNum} 集" },
                    durationSeconds = jsonElementAsInt(ep.duration)?.takeIf { it > 0 } ?: durationSec,
                    posterUrl = posterUrl.ifEmpty { null }
                )
            }
        } else {
            (1..totalEpisodes).map { num ->
                Episode(
                    number = num,
                    title = "第 $num 集",
                    durationSeconds = durationSec,
                    posterUrl = posterUrl.ifEmpty { null }
                )
            }
        }

        val rawHeat = item.hot
            ?: item.metrics?.play
            ?: item.counts?.hot
            ?: item.metricValue
        val heatScore = rawHeat?.takeIf { it.isFinite() && it >= 0.0 }
        val playCountLabel = formatHeatLabel(heatScore)
        val rating = item.score?.takeIf { it.isFinite() && it > 0.0 }
        val likesBase = item.likeCount
            ?: item.metrics?.like?.toInt()
            ?: item.counts?.like?.toInt()
            ?: 0

        val genres = deriveGenres(item)
        val tagline = genres.take(3).joinToString(" · ")
        val year = item.playAt?.take(4)?.takeIf { it.length == 4 }
            ?: item.createdAt?.take(4)?.takeIf { it.length == 4 }
            ?: "2026"

        return Drama(
            id = id,
            title = item.title.ifBlank { "短剧 $id" },
            tagline = tagline,
            category = deriveCategory(item),
            genres = genres,
            posterUrl = posterUrl,
            heroUrl = posterUrl,
            status = if (item.isFinished == true) "已完结" else "连载中",
            totalEpisodes = totalEpisodes,
            updatedEpisodes = item.episodeCount?.takeIf { it > 0 } ?: totalEpisodes,
            heatScore = heatScore,
            playCountLabel = playCountLabel,
            likesBase = likesBase,
            rating = rating,
            metricLabel = item.metricLabel,
            metricValue = item.metricValue,
            rank = item.rank,
            releaseYear = year,
            studio = item.author?.name?.takeIf { it.isNotBlank() }
                ?: if (item.isOriginal == 1) "黄果原创" else "黄果短剧",
            synopsis = (item.desc ?: item.description).orEmpty(),
            isFeatured = item.isHot == 1,
            isNew = (item.newAt ?: 0L) > 0L,
            detailLoaded = item.episodes.isNotEmpty(),
            episodes = episodes
        )
    }

    fun transformTopicItem(item: HuangguoTopicItem, index: Int): Topic {
        val numericId = jsonElementAsString(item.id)
        val slug = item.slug?.trim()?.takeIf { it.isNotEmpty() }
        val stableId = slug ?: numericId.ifEmpty { "topic-${index + 1}" }
        if (numericId.isNotEmpty() && slug != null) {
            topicIdToSlugCache[numericId] = slug
        }
        val intro = item.intro.orEmpty().trim()
        val subtitle = if (intro.length > 60) "${intro.take(60)}..." else intro
        val count = item.videoCount?.takeIf { it >= 0 }

        return Topic(
            id = stableId,
            slug = slug,
            title = item.title,
            subtitle = subtitle,
            coverUrl = normalizeImageUrl(item.cover),
            dramaIds = emptyList(),
            videoCount = count,
            accentNote = count?.let { "共 $it 部短剧" } ?: "精选专题"
        )
    }

    fun deriveRankings(dramas: List<Drama>, type: RankingType): List<Drama> = when (type) {
        RankingType.COMIC -> dramas.sortedWith(
            compareByDescending<Drama> { it.category == DramaCategory.MANJU }
                .thenByDescending { it.heatScore ?: 0.0 }
        )
        RankingType.NEW, RankingType.POTENTIAL -> dramas.sortedWith(
            compareByDescending<Drama> { it.isNew }
                .thenByDescending { it.updatedEpisodes }
        )
        RankingType.RECOMMEND -> dramas.sortedWith(
            compareByDescending<Drama> { it.isFeatured }
                .thenByDescending { it.rating ?: 0.0 }
        )
        RankingType.HOT -> dramas.sortedByDescending { it.heatScore ?: 0.0 }
    }
}

object HomeHtmlFallback {
    private val sectionRegex = Regex("""<section\b[^>]*class=["']([^"']*)["'][^>]*>([\s\S]*?)</section>""")
    private val h2Regex = Regex("""<h2>([^<]+)</h2>""")
    private val cardRegex = Regex("""<div class=["']hg-drama-card["'][\s\S]*?</div>\s*</div>\s*</div>""")
    private val topicRegex = Regex("""<a class=["']hg-topic-card["'][\s\S]*?</a>""")

    fun parseHomeSectionsFromHtml(html: String): HomeSections? {
        var original = emptyList<Drama>()
        var featured = emptyList<Drama>()
        var latest = emptyList<Drama>()
        var hot = emptyList<Drama>()
        var topics = emptyList<Topic>()

        sectionRegex.findAll(html).forEach { match ->
            val content = match.groupValues[2]
            val title = h2Regex.find(content)?.groupValues?.get(1)?.trim() ?: return@forEach
            when (title) {
                "黄果原创" -> original = parseCardsFromSection(content, DramaCategory.ORIGINAL)
                "精选推荐" -> featured = parseCardsFromSection(content)
                "最近上新" -> latest = parseCardsFromSection(content)
                "热播短剧" -> hot = parseCardsFromSection(content)
                "专题推荐" -> topics = parseTopicsFromSection(content)
            }
        }

        return if (original.isNotEmpty() || featured.isNotEmpty() || latest.isNotEmpty() || hot.isNotEmpty()) {
            HomeSections(original, featured, latest, hot, topics)
        } else {
            null
        }
    }

    fun parseCardsFromSection(
        htmlChunk: String,
        defaultCategory: DramaCategory = DramaCategory.DUANJU
    ): List<Drama> = cardRegex.findAll(htmlChunk).mapNotNull { m ->
        val card = m.value
        val id = (Regex("""data-track-item-id=["']([^"']+)["']""").find(card)
            ?: Regex("""href=["']/video/(\d+)/?["']""").find(card))
            ?.groupValues?.get(1)?.trim().orEmpty()
        val title = (Regex("""data-track-item-name=["']([^"']+)["']""").find(card)
            ?: Regex("""class=["']hg-drama-card__title["'][^>]*><a[^>]*>([^<]+)</a>""").find(card)
            ?: Regex("""alt=["']([^"']+)["']""").find(card))
            ?.groupValues?.get(1)?.trim().orEmpty()
        if (id.isEmpty() || title.isEmpty()) return@mapNotNull null

        val coverRaw = (Regex("""data-src=["']([^"']+)["']""").find(card)
            ?: Regex("""src=["']([^"']+)["']""").find(card))
            ?.groupValues?.get(1)
        val posterUrl = DramaMapper.normalizeImageUrl(coverRaw)
        val rating = Regex("""class=["']hg-drama-card__score["']>([^<]+)</span>""").find(card)
            ?.groupValues?.get(1)?.replace("分", "")?.toDoubleOrNull()?.takeIf { it > 0.0 }
        val epText = Regex("""class=["']hg-drama-card__episode["']>([^<]+)</span>""").find(card)
            ?.groupValues?.get(1)?.trim().orEmpty()
        val totalEpisodes = Regex("""\d+""").find(epText)?.value?.toIntOrNull()?.coerceAtLeast(1) ?: 1
        val views = Regex("""class=["']hg-drama-card__views["'][^>]*>([\s\S]*?)</span>""").find(card)
            ?.groupValues?.get(1)?.replace(Regex("""<[^>]+>"""), "")?.trim()?.takeIf { it.isNotEmpty() }

        val tags = Regex("""<(?:span|a) class=["']hg-tag["'][^>]*>([^<]+)</(?:span|a)>""")
            .findAll(card).map { it.groupValues[1].trim() }.filter { it.isNotEmpty() }.toList()
        val isOriginal = card.contains("原创") || defaultCategory == DramaCategory.ORIGINAL
        val category = when {
            defaultCategory == DramaCategory.ORIGINAL -> DramaCategory.ORIGINAL
            tags.contains("漫剧") -> DramaCategory.MANJU
            else -> DramaCategory.DUANJU
        }
        val effectiveGenres = tags.ifEmpty { listOf("都市") }

        Drama(
            id = id,
            title = title,
            tagline = effectiveGenres.take(3).joinToString(" · "),
            category = category,
            genres = effectiveGenres,
            posterUrl = posterUrl,
            heroUrl = posterUrl,
            status = if (epText.contains("全") || epText.contains("完结")) "已完结" else "连载中",
            totalEpisodes = totalEpisodes,
            updatedEpisodes = totalEpisodes,
            playCountLabel = views,
            rating = rating,
            studio = if (isOriginal) "黄果原创" else "黄果短剧",
            isFeatured = isOriginal,
            isNew = card.contains("新片"),
            episodes = (1..totalEpisodes).map { Episode(it, "第 $it 集", 90, posterUrl.ifEmpty { null }) }
        )
    }.toList()

    fun parseTopicsFromSection(htmlChunk: String): List<Topic> = topicRegex.findAll(htmlChunk).mapNotNull { m ->
        val tHtml = m.value
        val slug = Regex("""href=["']/topics/([^"'/]+)/?["']""").find(tHtml)?.groupValues?.get(1)?.trim()
        val title = Regex("""class=["']hg-topic-card__title["']>([^<]+)</h3>""").find(tHtml)?.groupValues?.get(1)?.trim()
            ?: return@mapNotNull null
        val countText = Regex("""class=["']hg-topic-card__meta["'][^>]*><span>([^<]+)</span>""").find(tHtml)?.groupValues?.get(1)?.trim()
        val desc = Regex("""class=["']hg-topic-card__desc["']>([^<]+)</p>""").find(tHtml)?.groupValues?.get(1)?.trim().orEmpty()
        val cover = (Regex("""data-src=["']([^"']+)["']""").find(tHtml) ?: Regex("""src=["']([^"']+)["']""").find(tHtml))
            ?.groupValues?.get(1)
        Topic(
            id = slug ?: title,
            slug = slug,
            title = title,
            subtitle = desc,
            coverUrl = DramaMapper.normalizeImageUrl(cover),
            accentNote = countText ?: "精选专辑"
        )
    }.toList()

    fun parseTagPageFallback(html: String, tagName: String, slug: String): TagCatalogResult? {
        val total = Regex("""全部[^·]+·\s*共\s*(\d+)\s*部""").find(html)?.groupValues?.get(1)?.toIntOrNull()
        val intro = Regex("""class="hg-channel-page__intro">([^<]+)</p>""").find(html)?.groupValues?.get(1)?.trim()
        val dramas = parseCardsFromSection(html).map {
            it.copy(
                genres = if (it.genres == listOf("都市")) listOf(tagName) else it.genres,
                synopsis = intro ?: it.synopsis
            )
        }
        return if (dramas.isNotEmpty()) {
            TagCatalogResult(tagName, slug, total ?: dramas.size, intro, dramas)
        } else null
    }
}
