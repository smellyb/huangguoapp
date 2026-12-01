package com.huangguo.app.ui.screens

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.ScrollableTabRow
import androidx.compose.material3.Tab
import androidx.compose.material3.Text
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.huangguo.app.core.database.WatchHistoryEntity
import com.huangguo.app.data.model.Drama
import com.huangguo.app.data.model.DramaCategory
import com.huangguo.app.data.model.OfficialCatalogDefaults
import com.huangguo.app.data.model.RankingType
import com.huangguo.app.data.model.Topic
import com.huangguo.app.data.parser.DramaMapper
import com.huangguo.app.ui.components.SectionHeader
import com.huangguo.app.ui.components.TopicBannerCard
import com.huangguo.app.ui.state.HomeBrowseState
import com.huangguo.app.ui.state.HomeUiState

private val DISCOVER_CHANNELS = listOf(
    DramaCategory.ALL to "首页",
    DramaCategory.ORIGINAL to "黄果原创",
    DramaCategory.DUANJU to "AI短剧",
    DramaCategory.MANJU to "AI漫剧",
    DramaCategory.TOPICS to "专题",
    DramaCategory.RANKINGS to "排行榜"
)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun HomeScreen(
    homeState: HomeUiState,
    browseState: HomeBrowseState,
    currentLineLabel: String,
    latestHistory: WatchHistoryEntity?,
    dramasById: Map<String, Drama>,
    onRefresh: () -> Unit,
    onRefreshFeatured: () -> Unit,
    onSelectChannel: (DramaCategory, String?) -> Unit,
    onSelectSubFilter: (String) -> Unit,
    onLoadMoreChannel: () -> Unit,
    onSelectRankingTab: (RankingType) -> Unit,
    onSelectTag: (String?) -> Unit,
    onSelectTagSort: (String) -> Unit,
    onLoadMoreTag: () -> Unit,
    onSelectTopic: (Topic?) -> Unit,
    onLoadMoreTopic: () -> Unit,
    onResetBrowse: () -> Unit,
    onPlayDrama: (drama: Drama, ep: Int?, resumeSec: Double?) -> Unit,
    onOpenSearch: () -> Unit,
    onOpenLineSelector: () -> Unit,
    modifier: Modifier = Modifier
) {
    var showAllTagsSheet by remember { mutableStateOf(false) }

    BackHandler(
        enabled = browseState.selectedTopic != null ||
            browseState.selectedTag != null ||
            browseState.activeChannel != DramaCategory.ALL
    ) {
        when {
            browseState.selectedTopic != null -> onSelectTopic(null)
            browseState.selectedTag != null -> onSelectTag(null)
            browseState.activeChannel != DramaCategory.ALL -> onSelectChannel(DramaCategory.ALL, null)
        }
    }

    Column(modifier = modifier.fillMaxSize()) {
        HomeTopBar(
            currentLineLabel = currentLineLabel,
            onLogoClick = onResetBrowse,
            onOpenSearch = onOpenSearch,
            onOpenLineSelector = onOpenLineSelector
        )

        // Topic Drilldown Mode
        browseState.selectedTopic?.let { topic ->
            TopicDrilldownView(
                topic = topic,
                dramas = browseState.topicDramas,
                isLoading = browseState.isTopicLoading,
                isLoadingMore = browseState.isTopicLoadingMore,
                hasMore = browseState.topicHasMore,
                onBack = { onSelectTopic(null) },
                onLoadMore = onLoadMoreTopic,
                onPlayDrama = { onPlayDrama(it, null, null) }
            )
            return@Column
        }

        // Tag Drilldown Mode
        browseState.selectedTag?.let { tag ->
            TagDrilldownView(
                tag = tag,
                sortMode = browseState.tagSort,
                dramas = browseState.tagDramas,
                totalCount = browseState.tagTotal,
                isLoading = browseState.isTagLoading,
                isLoadingMore = browseState.isTagLoadingMore,
                hasMore = browseState.tagHasMore,
                onBack = { onSelectTag(null) },
                onSwitchTag = { onSelectTag(it) },
                onSelectSort = onSelectTagSort,
                onOpenAllTags = { showAllTagsSheet = true },
                onLoadMore = onLoadMoreTag,
                onPlayDrama = { onPlayDrama(it, null, null) }
            )
        } ?: run {
            val selectedIdx = DISCOVER_CHANNELS
                .indexOfFirst { it.first == browseState.activeChannel }
                .coerceAtLeast(0)
            ScrollableTabRow(
                selectedTabIndex = selectedIdx,
                edgePadding = 12.dp,
                containerColor = Color.Transparent,
                divider = {}
            ) {
                DISCOVER_CHANNELS.forEach { (cat, label) ->
                    Tab(
                        selected = browseState.activeChannel == cat,
                        onClick = { onSelectChannel(cat, null) },
                        text = {
                            Text(
                                text = label,
                                style = MaterialTheme.typography.labelLarge.copy(
                                    fontWeight = if (browseState.activeChannel == cat) FontWeight.Bold else FontWeight.Medium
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
                    homeState.errorMessage?.let { errMsg ->
                        item {
                            HomeErrorBanner(
                                errorMessage = errMsg,
                                onRetry = onRefresh,
                                onOpenLineSelector = onOpenLineSelector
                            )
                        }
                    }

                    when {
                        homeState.loading && homeState.sections.latest.isEmpty() -> {
                            item {
                                Box(
                                    Modifier
                                        .fillMaxWidth()
                                        .padding(48.dp),
                                    contentAlignment = Alignment.Center
                                ) {
                                    CircularProgressIndicator()
                                }
                            }
                        }

                        browseState.activeChannel == DramaCategory.ALL -> {
                            if (latestHistory != null) {
                                val resumeDrama = dramasById[latestHistory.dramaId]
                                    ?: DramaMapper.historyEntityToDrama(latestHistory)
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

                            // 1. 热门标签 (aligned with website .hg-tagrow__scroll)
                            item {
                                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                                    val catCount = homeState.tagCategories.size.takeIf { it > 0 } ?: 9
                                    SectionHeader(
                                        title = "热门标签",
                                        actionLabel = "全部${catCount}大类",
                                        onAction = { showAllTagsSheet = true }
                                    )
                                    LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                        items(OfficialCatalogDefaults.POPULAR_TAGS, key = { it }) { tag ->
                                            FilterChip(
                                                selected = false,
                                                onClick = { onSelectTag(tag) },
                                                label = { Text(tag) }
                                            )
                                        }
                                    }
                                }
                            }

                            // 2. 黄果原创
                            if (homeState.sections.original.isNotEmpty()) {
                                item {
                                    SectionHeader(
                                        title = "黄果原创",
                                        actionLabel = "查看全部",
                                        onAction = { onSelectChannel(DramaCategory.ORIGINAL, null) }
                                    )
                                }
                                items(homeState.sections.original.take(6).chunked(3)) { rowItems ->
                                    DramaGridRow(rowItems, columns = 3, onClick = { onPlayDrama(it, null, null) })
                                }
                            }

                            // 3. 精选推荐
                            if (homeState.sections.featured.isNotEmpty()) {
                                item {
                                    SectionHeader(
                                        title = "精选推荐",
                                        secondaryActionLabel = "换一批",
                                        secondaryActionLoading = homeState.isFeaturedRefreshing,
                                        onSecondaryAction = onRefreshFeatured,
                                        actionLabel = "更多推荐",
                                        onAction = { onSelectChannel(DramaCategory.DUANJU, "random") }
                                    )
                                }
                                items(homeState.sections.featured.take(6).chunked(3)) { rowItems ->
                                    DramaGridRow(rowItems, columns = 3, onClick = { onPlayDrama(it, null, null) })
                                }
                            }

                            // 4. 最近上新
                            if (homeState.sections.latest.isNotEmpty()) {
                                item {
                                    SectionHeader(
                                        title = "最近上新",
                                        actionLabel = "全部上新",
                                        onAction = { onSelectChannel(DramaCategory.DUANJU, "latest") }
                                    )
                                }
                                item {
                                    HorizontalDramaRow(
                                        dramas = homeState.sections.latest,
                                        onSelect = { onPlayDrama(it, null, null) }
                                    )
                                }
                            }

                            // 5. 热播短剧
                            val hotList = homeState.sections.hot
                                .ifEmpty { homeState.rankingsCache[RankingType.HOT].orEmpty() }
                            if (hotList.isNotEmpty()) {
                                item {
                                    SectionHeader(
                                        title = "热播短剧",
                                        actionLabel = "完整榜单",
                                        onAction = { onSelectChannel(DramaCategory.RANKINGS, null) }
                                    )
                                }
                                itemsIndexed(hotList.take(6), key = { _, d -> "hot_${d.id}" }) { index, drama ->
                                    RankingItemCard(
                                        rank = drama.rank ?: (index + 1),
                                        drama = drama,
                                        onClick = { onPlayDrama(drama, null, null) }
                                    )
                                }
                            }

                            // 6. 专题推荐
                            val shownTopics = homeState.sections.topics.ifEmpty { homeState.allTopics }
                            if (shownTopics.isNotEmpty()) {
                                item {
                                    SectionHeader(
                                        title = "专题推荐",
                                        actionLabel = "查看全部",
                                        onAction = { onSelectChannel(DramaCategory.TOPICS, null) }
                                    )
                                }
                                items(shownTopics.take(3), key = { it.id }) { topic ->
                                    TopicBannerCard(topic = topic, onClick = { onSelectTopic(topic) })
                                }
                            }
                        }

                        browseState.activeChannel == DramaCategory.RANKINGS -> {
                            item {
                                LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                    items(RankingType.OFFICIAL_TABS, key = { it.apiKey }) { rt ->
                                        FilterChip(
                                            selected = browseState.selectedRankingTab == rt,
                                            onClick = { onSelectRankingTab(rt) },
                                            label = { Text(rt.label) }
                                        )
                                    }
                                }
                            }
                            if (homeState.rankingsLoading) {
                                item {
                                    Box(
                                        Modifier
                                            .fillMaxWidth()
                                            .padding(32.dp),
                                        contentAlignment = Alignment.Center
                                    ) {
                                        CircularProgressIndicator()
                                    }
                                }
                            } else {
                                val list = homeState.rankingsCache[browseState.selectedRankingTab].orEmpty()
                                itemsIndexed(list, key = { _, d -> "rank_${browseState.selectedRankingTab.apiKey}_${d.id}" }) { idx, drama ->
                                    RankingItemCard(
                                        rank = drama.rank ?: (idx + 1),
                                        drama = drama,
                                        onClick = { onPlayDrama(drama, null, null) }
                                    )
                                }
                            }
                        }

                        browseState.activeChannel == DramaCategory.TOPICS -> {
                            items(homeState.allTopics, key = { it.id }) { topic ->
                                TopicBannerCard(topic = topic, onClick = { onSelectTopic(topic) })
                            }
                        }

                        else -> {
                            item {
                                val subFilters = if (browseState.activeChannel == DramaCategory.ORIGINAL) {
                                    listOf("all" to "全部原创", "manju" to "原创漫剧", "duanju" to "原创短剧")
                                } else {
                                    listOf("latest" to "最新更新", "hot" to "当前热播", "random" to "精选推荐")
                                }
                                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                    subFilters.forEach { (key, label) ->
                                        val isSelected = browseState.channelSubFilter == key
                                        val isRandomActive = isSelected && key == "random"
                                        FilterChip(
                                            selected = isSelected,
                                            onClick = { onSelectSubFilter(key) },
                                            leadingIcon = if (isRandomActive) {
                                                {
                                                    Icon(
                                                        imageVector = Icons.Rounded.Refresh,
                                                        contentDescription = "换一批",
                                                        modifier = Modifier.size(16.dp)
                                                    )
                                                }
                                            } else null,
                                            label = { Text(if (isRandomActive) "换一批" else label) }
                                        )
                                    }
                                }
                            }

                            if (browseState.isChannelLoading) {
                                item {
                                    Box(
                                        Modifier
                                            .fillMaxWidth()
                                            .padding(36.dp),
                                        contentAlignment = Alignment.Center
                                    ) {
                                        CircularProgressIndicator()
                                    }
                                }
                            } else {
                                items(browseState.channelDramas.chunked(2)) { pair ->
                                    DramaGridRow(pair, onClick = { onPlayDrama(it, null, null) })
                                }
                                if (browseState.channelHasMore) {
                                    item {
                                        Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
                                            OutlinedButton(
                                                onClick = onLoadMoreChannel,
                                                enabled = !browseState.isChannelLoadingMore
                                            ) {
                                                Text(
                                                    if (browseState.isChannelLoadingMore) "加载中..."
                                                    else "加载更多 (${browseState.channelDramas.size}/${browseState.channelTotal})"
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
        AllTagsBottomSheet(
            tagCategories = homeState.tagCategories,
            selectedTag = browseState.selectedTag,
            onSelectTag = { tag ->
                onSelectTag(tag)
                showAllTagsSheet = false
            },
            onDismiss = { showAllTagsSheet = false }
        )
    }
}
