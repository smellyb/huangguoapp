package com.huangguo.app.ui.screens

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.History
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.Tune
import androidx.compose.material.icons.rounded.Wifi
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.ScrollableTabRow
import androidx.compose.material3.Surface
import androidx.compose.material3.Tab
import androidx.compose.material3.Text
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.huangguo.app.core.database.WatchHistoryEntity
import com.huangguo.app.data.model.Drama
import com.huangguo.app.data.model.DramaCategory
import com.huangguo.app.data.model.OfficialCatalogDefaults
import com.huangguo.app.data.model.RankingType
import com.huangguo.app.data.model.Topic
import com.huangguo.app.data.repository.CatalogRepository
import com.huangguo.app.data.repository.LibraryRepository
import com.huangguo.app.ui.components.BrandLogo
import com.huangguo.app.ui.components.DramaCoverImage
import com.huangguo.app.ui.components.DramaPosterCard
import com.huangguo.app.ui.components.SectionHeader
import com.huangguo.app.ui.components.TopicBannerCard
import com.huangguo.app.ui.state.HomeUiState
import com.huangguo.app.ui.theme.tabular
import kotlinx.coroutines.launch

private val DISCOVER_CHANNELS = listOf(
    DramaCategory.ALL to "推荐",
    DramaCategory.DUANJU to "短剧",
    DramaCategory.MANJU to "漫剧",
    DramaCategory.ORIGINAL to "黄果原创",
    DramaCategory.AI_FACE to "AI换脸",
    DramaCategory.AI_MOD to "AI魔改",
    DramaCategory.RANKINGS to "排行榜",
    DramaCategory.TOPICS to "专题"
)

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun HomeScreen(
    homeState: HomeUiState,
    apiBaseUrl: String,
    currentLineLabel: String,
    latestHistory: WatchHistoryEntity?,
    dramasById: Map<String, Drama>,
    catalogRepository: CatalogRepository,
    libraryRepository: LibraryRepository,
    onRefresh: () -> Unit,
    onLoadRanking: (RankingType) -> Unit,
    onMergeDramas: (List<Drama>) -> Unit,
    onPlayDrama: (drama: Drama, ep: Int?, resumeSec: Double?) -> Unit,
    onOpenSearch: () -> Unit,
    onOpenLineSelector: () -> Unit,
    modifier: Modifier = Modifier
) {
    val scope = rememberCoroutineScope()
    var activeChannel by remember { mutableStateOf(DramaCategory.ALL) }
    var channelSubFilter by remember { mutableStateOf("latest") }
    var selectedRankingTab by remember { mutableStateOf(RankingType.HOT) }
    var selectedTag by remember { mutableStateOf<String?>(null) }
    var selectedTopic by remember { mutableStateOf<Topic?>(null) }
    var showAllTagsSheet by remember { mutableStateOf(false) }

    // Channel pagination state
    var channelDramas by remember { mutableStateOf<List<Drama>>(emptyList()) }
    var channelPage by remember { mutableIntStateOf(1) }
    var channelTotal by remember { mutableIntStateOf(0) }
    var channelHasMore by remember { mutableStateOf(false) }
    var isChannelLoading by remember { mutableStateOf(false) }
    var isChannelLoadingMore by remember { mutableStateOf(false) }

    // Tag detail state
    var tagDramas by remember { mutableStateOf<List<Drama>>(emptyList()) }
    var isTagLoading by remember { mutableStateOf(false) }

    // Topic detail state
    var topicDramas by remember { mutableStateOf<List<Drama>>(emptyList()) }
    var topicPage by remember { mutableIntStateOf(1) }
    var topicHasMore by remember { mutableStateOf(false) }
    var isTopicLoading by remember { mutableStateOf(false) }

    // Intercept back press for sub-views inside Home before popping bottom navigation
    BackHandler(enabled = selectedTopic != null || selectedTag != null || activeChannel != DramaCategory.ALL) {
        when {
            selectedTopic != null -> selectedTopic = null
            selectedTag != null -> selectedTag = null
            activeChannel != DramaCategory.ALL -> activeChannel = DramaCategory.ALL
        }
    }

    // Fetch channel list whenever channel or subfilter changes
    LaunchedEffect(activeChannel, channelSubFilter, apiBaseUrl) {
        if (activeChannel == DramaCategory.ALL ||
            activeChannel == DramaCategory.RANKINGS ||
            activeChannel == DramaCategory.TOPICS
        ) {
            return@LaunchedEffect
        }
        isChannelLoading = true
        channelPage = 1
        val res = runCatching {
            catalogRepository.fetchChannelDramas(
                baseUrl = apiBaseUrl,
                channel = activeChannel,
                page = 1,
                sortMode = channelSubFilter,
                subFilter = channelSubFilter,
                size = 24
            )
        }.getOrNull()
        if (res != null) {
            channelDramas = res.dramas
            channelTotal = res.total
            channelHasMore = res.hasMore
            onMergeDramas(res.dramas)
        } else {
            channelDramas = emptyList()
            channelHasMore = false
        }
        isChannelLoading = false
    }

    // Fetch tag dramas
    LaunchedEffect(selectedTag, apiBaseUrl) {
        val tag = selectedTag ?: return@LaunchedEffect
        isTagLoading = true
        val res = runCatching { catalogRepository.fetchDramasByTag(apiBaseUrl, tag, page = 1, size = 36) }.getOrNull()
        tagDramas = res?.dramas.orEmpty()
        if (tagDramas.isNotEmpty()) onMergeDramas(tagDramas)
        isTagLoading = false
    }

    // Fetch topic detail
    LaunchedEffect(selectedTopic, apiBaseUrl) {
        val topic = selectedTopic ?: return@LaunchedEffect
        isTopicLoading = true
        topicPage = 1
        val res = runCatching {
            catalogRepository.fetchTopicDetail(apiBaseUrl, topic.slug ?: topic.id, page = 1, size = 24)
        }.getOrNull()
        topicDramas = res?.dramas.orEmpty()
        topicHasMore = res?.hasMore == true
        if (topicDramas.isNotEmpty()) onMergeDramas(topicDramas)
        isTopicLoading = false
    }

    // Fetch rankings when needed
    LaunchedEffect(activeChannel, selectedRankingTab, apiBaseUrl) {
        if (activeChannel == DramaCategory.ALL || activeChannel == DramaCategory.RANKINGS) {
            onLoadRanking(selectedRankingTab)
        }
    }

    Column(modifier = modifier.fillMaxSize()) {
        // Compact single-row top bar
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            BrandLogo(
                compact = true,
                modifier = Modifier.clickable {
                    selectedTopic = null
                    selectedTag = null
                    activeChannel = DramaCategory.ALL
                }
            )
            Surface(
                onClick = onOpenSearch,
                shape = RoundedCornerShape(12.dp),
                color = MaterialTheme.colorScheme.surfaceContainer,
                border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
                modifier = Modifier
                    .weight(1f)
                    .heightIn(min = 42.dp)
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Search,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.size(18.dp)
                    )
                    Text(
                        text = "搜短剧、漫剧、题材...",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }
            Surface(
                onClick = onOpenLineSelector,
                shape = RoundedCornerShape(12.dp),
                color = MaterialTheme.colorScheme.surfaceContainer,
                border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
                modifier = Modifier.heightIn(min = 42.dp)
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Wifi,
                        contentDescription = "切换线路",
                        tint = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.size(15.dp)
                    )
                    Text(
                        text = currentLineLabel,
                        style = MaterialTheme.typography.labelMedium,
                        maxLines = 1
                    )
                }
            }
        }

        // Topic Drilldown Mode
        if (selectedTopic != null) {
            val topic = selectedTopic!!
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 8.dp, vertical = 4.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                IconButton(onClick = { selectedTopic = null }) {
                    Icon(Icons.AutoMirrored.Rounded.ArrowBack, contentDescription = "返回")
                }
                Text(
                    text = topic.title,
                    style = MaterialTheme.typography.titleMedium,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
            LazyColumn(
                modifier = Modifier.fillMaxSize(),
                contentPadding = PaddingValues(16.dp),
                verticalArrangement = Arrangement.spacedBy(14.dp)
            ) {
                item {
                    TopicBannerCard(topic = topic, onClick = {})
                }
                if (isTopicLoading) {
                    item {
                        Box(Modifier.fillMaxWidth().padding(32.dp), contentAlignment = Alignment.Center) {
                            CircularProgressIndicator()
                        }
                    }
                } else {
                    items(topicDramas.chunked(2)) { pair ->
                        DramaGridRow(pair, onClick = { onPlayDrama(it, null, null) })
                    }
                    if (topicHasMore) {
                        item {
                            Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
                                OutlinedButton(
                                    onClick = {
                                        scope.launch {
                                            val next = topicPage + 1
                                            val res = runCatching {
                                                catalogRepository.fetchTopicDetail(apiBaseUrl, topic.slug ?: topic.id, page = next, size = 24)
                                            }.getOrNull()
                                            if (res != null) {
                                                topicPage = next
                                                topicDramas = topicDramas + res.dramas
                                                topicHasMore = res.hasMore
                                                onMergeDramas(res.dramas)
                                            }
                                        }
                                    }
                                ) { Text("加载更多专题剧集") }
                            }
                        }
                    }
                }
            }
            return@Column
        }

        // Tag Drilldown Mode
        if (selectedTag != null) {
            val tag = selectedTag!!
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 8.dp, vertical = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    IconButton(onClick = { selectedTag = null }) {
                        Icon(Icons.AutoMirrored.Rounded.ArrowBack, contentDescription = "返回")
                    }
                    Text(
                        text = "标签 · $tag",
                        style = MaterialTheme.typography.titleMedium
                    )
                }
                OutlinedButton(
                    onClick = { showAllTagsSheet = true },
                    modifier = Modifier.padding(end = 8.dp)
                ) {
                    Text("全部分类标签")
                }
            }
            LazyColumn(
                modifier = Modifier.fillMaxSize(),
                contentPadding = PaddingValues(16.dp),
                verticalArrangement = Arrangement.spacedBy(14.dp)
            ) {
                if (isTagLoading) {
                    item {
                        Box(Modifier.fillMaxWidth().padding(32.dp), contentAlignment = Alignment.Center) {
                            CircularProgressIndicator()
                        }
                    }
                } else if (tagDramas.isEmpty()) {
                    item {
                        Text(
                            text = "该标签下暂无剧集",
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.padding(vertical = 24.dp)
                        )
                    }
                } else {
                    items(tagDramas.chunked(2)) { pair ->
                        DramaGridRow(pair, onClick = { onPlayDrama(it, null, null) })
                    }
                }
            }
        } else {
            // Horizontal Channel Tabs
            val selectedIdx = DISCOVER_CHANNELS.indexOfFirst { it.first == activeChannel }.coerceAtLeast(0)
            ScrollableTabRow(
                selectedTabIndex = selectedIdx,
                edgePadding = 12.dp,
                containerColor = Color.Transparent,
                divider = {}
            ) {
                DISCOVER_CHANNELS.forEach { (cat, label) ->
                    Tab(
                        selected = activeChannel == cat,
                        onClick = {
                            activeChannel = cat
                            channelSubFilter = if (cat == DramaCategory.ORIGINAL) "all" else "latest"
                        },
                        text = {
                            Text(
                                text = label,
                                style = MaterialTheme.typography.labelLarge.copy(
                                    fontWeight = if (activeChannel == cat) FontWeight.Bold else FontWeight.Medium
                                )
                            )
                        }
                    )
                }
            }

            PullToRefreshBox(
                isRefreshing = homeState.refreshing,
                onRefresh = onRefresh,
                modifier = Modifier.fillMaxSize()
            ) {
                LazyColumn(
                    modifier = Modifier.fillMaxSize(),
                    contentPadding = PaddingValues(16.dp),
                    verticalArrangement = Arrangement.spacedBy(20.dp)
                ) {
                    // Error Recovery Banner (Retry + Switch Line directly exposed)
                    homeState.errorMessage?.let { errMsg ->
                        item {
                            Surface(
                                shape = RoundedCornerShape(16.dp),
                                color = MaterialTheme.colorScheme.errorContainer.copy(alpha = 0.35f),
                                border = BorderStroke(1.dp, MaterialTheme.colorScheme.error.copy(alpha = 0.4f))
                            ) {
                                Column(
                                    modifier = Modifier.fillMaxWidth().padding(14.dp),
                                    verticalArrangement = Arrangement.spacedBy(10.dp)
                                ) {
                                    Text(
                                        text = errMsg,
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurface
                                    )
                                    Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                                        Button(onClick = onRefresh, modifier = Modifier.weight(1f)) {
                                            Icon(Icons.Rounded.Refresh, contentDescription = null, modifier = Modifier.size(16.dp))
                                            Spacer(Modifier.width(6.dp))
                                            Text("重试加载")
                                        }
                                        OutlinedButton(onClick = onOpenLineSelector, modifier = Modifier.weight(1f)) {
                                            Icon(Icons.Rounded.Wifi, contentDescription = null, modifier = Modifier.size(16.dp))
                                            Spacer(Modifier.width(6.dp))
                                            Text("切换线路")
                                        }
                                    }
                                }
                            }
                        }
                    }

                    when {
                        homeState.loading && homeState.sections.latest.isEmpty() -> {
                            item {
                                Box(Modifier.fillMaxWidth().padding(48.dp), contentAlignment = Alignment.Center) {
                                    CircularProgressIndicator()
                                }
                            }
                        }

                        activeChannel == DramaCategory.ALL -> {
                            // 1. Continue Watching Resume Card
                            if (latestHistory != null) {
                                val resumeDrama = dramasById[latestHistory.dramaId]
                                    ?: libraryRepository.historyEntityToDrama(latestHistory)
                                val pct = (latestHistory.progressSeconds / latestHistory.durationSeconds.coerceAtLeast(1.0))
                                    .toFloat().coerceIn(0f, 1f)
                                item {
                                    ContinueWatchingCard(
                                        history = latestHistory,
                                        drama = resumeDrama,
                                        progressFraction = pct,
                                        onClick = {
                                            onPlayDrama(resumeDrama, latestHistory.episodeNumber, latestHistory.progressSeconds)
                                        }
                                    )
                                }
                            }

                            // 2. Latest Dramas
                            if (homeState.sections.latest.isNotEmpty()) {
                                item {
                                    SectionHeader(
                                        title = "最近上新",
                                        actionLabel = "全部上新",
                                        onAction = {
                                            activeChannel = DramaCategory.DUANJU
                                            channelSubFilter = "latest"
                                        }
                                    )
                                }
                                item {
                                    HorizontalDramaRow(
                                        dramas = homeState.sections.latest,
                                        onSelect = { onPlayDrama(it, null, null) }
                                    )
                                }
                            }

                            // 3. Popular Official Tags Strip
                            item {
                                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                                    SectionHeader(
                                        title = "题材与分类",
                                        actionLabel = "全部9大类",
                                        onAction = { showAllTagsSheet = true }
                                    )
                                    LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                        items(OfficialCatalogDefaults.POPULAR_TAGS) { tag ->
                                            FilterChip(
                                                selected = false,
                                                onClick = { selectedTag = tag },
                                                label = { Text(tag) }
                                            )
                                        }
                                    }
                                }
                            }

                            // 4. Huangguo Original
                            if (homeState.sections.original.isNotEmpty()) {
                                item {
                                    SectionHeader(
                                        title = "黄果原创",
                                        actionLabel = "查看全部",
                                        onAction = { activeChannel = DramaCategory.ORIGINAL }
                                    )
                                }
                                items(homeState.sections.original.take(6).chunked(3)) { rowItems ->
                                    DramaGridRow(rowItems, columns = 3, onClick = { onPlayDrama(it, null, null) })
                                }
                            }

                            // 5. Featured Recommendations
                            if (homeState.sections.featured.isNotEmpty()) {
                                item {
                                    SectionHeader(
                                        title = "精选推荐",
                                        actionLabel = "更多推荐",
                                        onAction = {
                                            activeChannel = DramaCategory.DUANJU
                                            channelSubFilter = "recommended"
                                        }
                                    )
                                }
                                items(homeState.sections.featured.take(6).chunked(3)) { rowItems ->
                                    DramaGridRow(rowItems, columns = 3, onClick = { onPlayDrama(it, null, null) })
                                }
                            }

                            // 6. Hot Rankings Preview
                            val hotList = homeState.rankingsCache[RankingType.HOT].orEmpty()
                                .ifEmpty { homeState.sections.hot }
                            if (hotList.isNotEmpty()) {
                                item {
                                    SectionHeader(
                                        title = "热播短剧榜",
                                        actionLabel = "完整榜单",
                                        onAction = { activeChannel = DramaCategory.RANKINGS }
                                    )
                                }
                                itemsIndexed(hotList.take(6)) { index, drama ->
                                    RankingItemCard(
                                        rank = drama.rank ?: (index + 1),
                                        drama = drama,
                                        onClick = { onPlayDrama(drama, null, null) }
                                    )
                                }
                            }

                            // 7. Topics Preview
                            val shownTopics = homeState.sections.topics.ifEmpty { homeState.allTopics }
                            if (shownTopics.isNotEmpty()) {
                                item {
                                    SectionHeader(
                                        title = "专题合集",
                                        actionLabel = "查看全部",
                                        onAction = { activeChannel = DramaCategory.TOPICS }
                                    )
                                }
                                items(shownTopics.take(3)) { topic ->
                                    TopicBannerCard(topic = topic, onClick = { selectedTopic = topic })
                                }
                            }
                        }

                        activeChannel == DramaCategory.RANKINGS -> {
                            item {
                                LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                    items(RankingType.entries) { rt ->
                                        FilterChip(
                                            selected = selectedRankingTab == rt,
                                            onClick = { selectedRankingTab = rt },
                                            label = { Text(rt.label) }
                                        )
                                    }
                                }
                            }
                            if (homeState.rankingsLoading) {
                                item {
                                    Box(Modifier.fillMaxWidth().padding(32.dp), contentAlignment = Alignment.Center) {
                                        CircularProgressIndicator()
                                    }
                                }
                            } else {
                                val list = homeState.rankingsCache[selectedRankingTab].orEmpty()
                                itemsIndexed(list) { idx, drama ->
                                    RankingItemCard(
                                        rank = drama.rank ?: (idx + 1),
                                        drama = drama,
                                        onClick = { onPlayDrama(drama, null, null) }
                                    )
                                }
                            }
                        }

                        activeChannel == DramaCategory.TOPICS -> {
                            items(homeState.allTopics) { topic ->
                                TopicBannerCard(topic = topic, onClick = { selectedTopic = topic })
                            }
                        }

                        else -> {
                            // Dedicated Channel View
                            item {
                                val subFilters = if (activeChannel == DramaCategory.ORIGINAL) {
                                    listOf("all" to "全部原创", "manju" to "原创漫剧", "duanju" to "原创短剧")
                                } else {
                                    listOf("latest" to "最近更新", "hot" to "当前热播", "recommended" to "精选推荐")
                                }
                                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                    subFilters.forEach { (key, label) ->
                                        FilterChip(
                                            selected = channelSubFilter == key,
                                            onClick = { channelSubFilter = key },
                                            label = { Text(label) }
                                        )
                                    }
                                }
                            }

                            if (isChannelLoading) {
                                item {
                                    Box(Modifier.fillMaxWidth().padding(36.dp), contentAlignment = Alignment.Center) {
                                        CircularProgressIndicator()
                                    }
                                }
                            } else {
                                items(channelDramas.chunked(2)) { pair ->
                                    DramaGridRow(pair, onClick = { onPlayDrama(it, null, null) })
                                }
                                if (channelHasMore) {
                                    item {
                                        Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
                                            OutlinedButton(
                                                onClick = {
                                                    if (isChannelLoadingMore) return@OutlinedButton
                                                    scope.launch {
                                                        isChannelLoadingMore = true
                                                        val next = channelPage + 1
                                                        val res = runCatching {
                                                            catalogRepository.fetchChannelDramas(
                                                                baseUrl = apiBaseUrl,
                                                                channel = activeChannel,
                                                                page = next,
                                                                sortMode = channelSubFilter,
                                                                subFilter = channelSubFilter,
                                                                size = 24
                                                            )
                                                        }.getOrNull()
                                                        if (res != null) {
                                                            channelPage = next
                                                            channelDramas = channelDramas + res.dramas
                                                            channelHasMore = res.hasMore
                                                            onMergeDramas(res.dramas)
                                                        }
                                                        isChannelLoadingMore = false
                                                    }
                                                },
                                                enabled = !isChannelLoadingMore
                                            ) {
                                                Text(
                                                    if (isChannelLoadingMore) "加载中..."
                                                    else "加载更多 (${channelDramas.size}/$channelTotal)"
                                                )
                                            }
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }

    if (showAllTagsSheet) {
        ModalBottomSheet(
            onDismissRequest = { showAllTagsSheet = false },
            sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp)
                    .padding(bottom = 28.dp),
                verticalArrangement = Arrangement.spacedBy(14.dp)
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Icon(Icons.Rounded.Tune, contentDescription = null, tint = MaterialTheme.colorScheme.primary)
                        Text("全部分类标签", style = MaterialTheme.typography.titleMedium)
                    }
                    IconButton(onClick = { showAllTagsSheet = false }) {
                        Icon(Icons.Rounded.Close, contentDescription = "关闭")
                    }
                }
                LazyColumn(
                    modifier = Modifier.heightIn(max = 420.dp),
                    verticalArrangement = Arrangement.spacedBy(14.dp)
                ) {
                    items(homeState.tagCategories) { cat ->
                        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                            Text(
                                text = cat.name,
                                style = MaterialTheme.typography.labelLarge.copy(fontWeight = FontWeight.Bold),
                                color = MaterialTheme.colorScheme.primary
                            )
                            FlowRow(
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                                verticalArrangement = Arrangement.spacedBy(6.dp)
                            ) {
                                cat.tags.forEach { tag ->
                                    FilterChip(
                                        selected = selectedTag == tag.name,
                                        onClick = {
                                            selectedTag = tag.name
                                            showAllTagsSheet = false
                                        },
                                        label = { Text(tag.name) }
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun ContinueWatchingCard(
    history: WatchHistoryEntity,
    drama: Drama,
    progressFraction: Float,
    onClick: () -> Unit
) {
    Surface(
        onClick = onClick,
        shape = RoundedCornerShape(18.dp),
        color = MaterialTheme.colorScheme.surfaceContainer,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.primary.copy(alpha = 0.25f))
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(12.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Box(
                modifier = Modifier
                    .width(56.dp)
                    .aspectRatio(3f / 4f)
                    .clip(RoundedCornerShape(10.dp))
            ) {
                DramaCoverImage(
                    url = drama.posterUrl,
                    title = drama.title,
                    modifier = Modifier.fillMaxSize()
                )
            }
            Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    Icon(
                        imageVector = Icons.Rounded.History,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.size(14.dp)
                    )
                    Text(
                        text = "继续观看",
                        style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.SemiBold),
                        color = MaterialTheme.colorScheme.primary
                    )
                }
                Text(
                    text = drama.title,
                    style = MaterialTheme.typography.titleMedium,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                Text(
                    text = "看到第 ${history.episodeNumber} 集 · ${(progressFraction * 100).toInt()}%",
                    style = MaterialTheme.typography.bodySmall.tabular(),
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                LinearProgressIndicator(
                    progress = { progressFraction },
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(4.dp)
                        .clip(CircleShape)
                )
            }
            Surface(
                shape = CircleShape,
                color = MaterialTheme.colorScheme.primary,
                modifier = Modifier.size(40.dp)
            ) {
                Box(contentAlignment = Alignment.Center) {
                    Icon(
                        imageVector = Icons.Rounded.PlayArrow,
                        contentDescription = "继续播放",
                        tint = MaterialTheme.colorScheme.onPrimary
                    )
                }
            }
        }
    }
}

@Composable
private fun HorizontalDramaRow(
    dramas: List<Drama>,
    onSelect: (Drama) -> Unit
) {
    LazyRow(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        items(dramas, key = { it.id }) { drama ->
            DramaPosterCard(
                drama = drama,
                onClick = { onSelect(drama) },
                modifier = Modifier.width(126.dp)
            )
        }
    }
}

@Composable
private fun DramaGridRow(
    rowItems: List<Drama>,
    columns: Int = 2,
    onClick: (Drama) -> Unit
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        rowItems.forEach { drama ->
            DramaPosterCard(
                drama = drama,
                onClick = { onClick(drama) },
                modifier = Modifier.weight(1f)
            )
        }
        repeat((columns - rowItems.size).coerceAtLeast(0)) {
            Spacer(modifier = Modifier.weight(1f))
        }
    }
}

@Composable
private fun RankingItemCard(
    rank: Int,
    drama: Drama,
    onClick: () -> Unit
) {
    Surface(
        onClick = onClick,
        shape = RoundedCornerShape(16.dp),
        color = MaterialTheme.colorScheme.surfaceContainer,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant)
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            val rankColor = when (rank) {
                1 -> Color(0xFFF59E0B)
                2 -> Color(0xFF94A3B8)
                3 -> Color(0xFFB45309)
                else -> MaterialTheme.colorScheme.onSurfaceVariant
            }
            Text(
                text = String.format("%02d", rank),
                style = MaterialTheme.typography.titleMedium.tabular().copy(fontWeight = FontWeight.Bold),
                color = rankColor,
                modifier = Modifier.width(28.dp)
            )
            Box(
                modifier = Modifier
                    .width(54.dp)
                    .aspectRatio(3f / 4f)
                    .clip(RoundedCornerShape(10.dp))
            ) {
                DramaCoverImage(
                    url = drama.posterUrl,
                    title = drama.title,
                    modifier = Modifier.fillMaxSize()
                )
            }
            Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(
                    text = drama.title,
                    style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.SemiBold),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                val meta = buildList {
                    add(drama.category.displayName)
                    add("${drama.updatedEpisodes}集")
                    drama.playCountLabel?.let { add(it) }
                    drama.rating?.let { add("${"%.1f".format(it)}分") }
                }
                Text(
                    text = meta.joinToString(" · "),
                    style = MaterialTheme.typography.bodySmall.tabular(),
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
        }
    }
}
