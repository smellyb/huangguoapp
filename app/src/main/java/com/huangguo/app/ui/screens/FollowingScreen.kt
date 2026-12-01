package com.huangguo.app.ui.screens

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Bookmark
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material3.Button
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.huangguo.app.core.database.FollowedDramaEntity
import com.huangguo.app.core.database.WatchHistoryEntity
import com.huangguo.app.data.model.Drama
import com.huangguo.app.data.parser.DramaMapper
import com.huangguo.app.data.repository.LibraryRepository
import com.huangguo.app.ui.components.DramaCoverImage
import com.huangguo.app.ui.theme.tabular

private enum class FollowFilter { ALL, UPDATED, UNFINISHED }

private data class FollowedRowModel(
    val entity: FollowedDramaEntity,
    val drama: Drama,
    val history: WatchHistoryEntity?,
    val updateBadge: String?,
    val progressFraction: Float,
    val isUnfinished: Boolean
)

@Composable
fun FollowingScreen(
    followedEntities: List<FollowedDramaEntity>,
    watchHistory: List<WatchHistoryEntity>,
    dramasById: Map<String, Drama>,
    onEnsureDetail: (String) -> Unit,
    onPlayDrama: (Drama, Int?, Double?) -> Unit,
    onToggleFollow: (String) -> Unit,
    onExploreHome: () -> Unit,
    modifier: Modifier = Modifier
) {
    var filter by remember { mutableStateOf(FollowFilter.ALL) }
    val requestedRefreshIds = remember { mutableSetOf<String>() }

    // Silently backfill/check updates for followed items on screen entry
    LaunchedEffect(followedEntities) {
        followedEntities
            .filter { entity ->
                val live = dramasById[entity.dramaId]
                (live == null || !live.detailLoaded) && !requestedRefreshIds.contains(entity.dramaId)
            }
            .take(10)
            .forEach { entity ->
                requestedRefreshIds.add(entity.dramaId)
                onEnsureDetail(entity.dramaId)
            }
    }

    val historyById = remember(watchHistory) { watchHistory.associateBy { it.dramaId } }

    val rows = remember(followedEntities, dramasById, historyById) {
        followedEntities.map { entity ->
            val live = dramasById[entity.dramaId]
            val drama = live ?: DramaMapper.followedEntityToDrama(entity)
            val hist = historyById[entity.dramaId]
            val updateBadge = LibraryRepository.detectFollowUpdateBadge(live, entity, hist)
            val progressFraction = if (hist != null) {
                (hist.progressSeconds / hist.durationSeconds.coerceAtLeast(1.0)).toFloat().coerceIn(0f, 1f)
            } else 0f
            val latestEp = maxOf(drama.updatedEpisodes, drama.totalEpisodes, 1)
            val isUnfinished = hist == null || hist.episodeNumber < latestEp || progressFraction < 0.9f
            FollowedRowModel(entity, drama, hist, updateBadge, progressFraction, isUnfinished)
        }
    }

    val updatedCount = rows.count { it.updateBadge != null }
    val unfinishedCount = rows.count { it.isUnfinished }
    val visibleRows = when (filter) {
        FollowFilter.ALL -> rows
        FollowFilter.UPDATED -> rows.filter { it.updateBadge != null }
        FollowFilter.UNFINISHED -> rows.filter { it.isUnfinished }
    }

    LazyColumn(
        modifier = modifier.fillMaxSize(),
        contentPadding = PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        item {
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(
                    text = "我的追剧",
                    style = MaterialTheme.typography.headlineSmall
                )
                Text(
                    text = "共追剧 ${rows.size} 部 · 更新提醒 $updatedCount 部",
                    style = MaterialTheme.typography.bodySmall.tabular(),
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }

        if (rows.isEmpty()) {
            item {
                Surface(
                    shape = RoundedCornerShape(20.dp),
                    color = MaterialTheme.colorScheme.surfaceContainer,
                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 24.dp, vertical = 40.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.Bookmark,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.size(36.dp)
                        )
                        Text("还没有收藏追剧", style = MaterialTheme.typography.titleMedium)
                        Text(
                            text = "播放短剧时点击「追剧」，即可在此同步更新提醒与续看断点",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        Spacer(Modifier.height(4.dp))
                        Button(onClick = onExploreHome) {
                            Text("去首页逛逛")
                        }
                    }
                }
            }
        } else {
            item {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    FilterChip(
                        selected = filter == FollowFilter.ALL,
                        onClick = { filter = FollowFilter.ALL },
                        label = { Text("全部 (${rows.size})", style = MaterialTheme.typography.labelMedium.tabular()) }
                    )
                    FilterChip(
                        selected = filter == FollowFilter.UPDATED,
                        onClick = { filter = FollowFilter.UPDATED },
                        label = { Text("有更新 ($updatedCount)", style = MaterialTheme.typography.labelMedium.tabular()) }
                    )
                    FilterChip(
                        selected = filter == FollowFilter.UNFINISHED,
                        onClick = { filter = FollowFilter.UNFINISHED },
                        label = { Text("未看完 ($unfinishedCount)", style = MaterialTheme.typography.labelMedium.tabular()) }
                    )
                }
            }

            if (visibleRows.isEmpty()) {
                item {
                    Surface(
                        shape = RoundedCornerShape(16.dp),
                        color = MaterialTheme.colorScheme.surfaceContainer,
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Text(
                            text = "当前筛选下暂无符合条件的追剧",
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.padding(24.dp)
                        )
                    }
                }
            } else {
                items(visibleRows, key = { it.drama.id }) { row ->
                    Surface(
                        onClick = {
                            onPlayDrama(
                                row.drama,
                                row.history?.episodeNumber ?: 1,
                                row.history?.progressSeconds ?: 0.0
                            )
                        },
                        shape = RoundedCornerShape(18.dp),
                        color = MaterialTheme.colorScheme.surfaceContainer,
                        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant)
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
                                    .width(72.dp)
                                    .aspectRatio(3f / 4f)
                                    .clip(RoundedCornerShape(12.dp))
                            ) {
                                DramaCoverImage(
                                    url = row.drama.posterUrl,
                                    title = row.drama.title,
                                    category = row.drama.category.displayName,
                                    modifier = Modifier.fillMaxSize()
                                )
                            }
                            Column(
                                modifier = Modifier.weight(1f),
                                verticalArrangement = Arrangement.spacedBy(6.dp)
                            ) {
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                                ) {
                                    Text(
                                        text = row.drama.title,
                                        style = MaterialTheme.typography.titleMedium,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                        modifier = Modifier.weight(1f, fill = false)
                                    )
                                }
                                if (row.updateBadge != null) {
                                    Surface(
                                        shape = RoundedCornerShape(6.dp),
                                        color = MaterialTheme.colorScheme.primaryContainer
                                    ) {
                                        Text(
                                            text = row.updateBadge,
                                            style = MaterialTheme.typography.labelSmall.tabular().copy(fontWeight = FontWeight.Bold),
                                            color = MaterialTheme.colorScheme.onPrimaryContainer,
                                            modifier = Modifier.padding(horizontal = 7.dp, vertical = 2.dp)
                                        )
                                    }
                                }
                                val statusLine = if (row.history != null) {
                                    "看到第 ${row.history.episodeNumber} 集 · ${(row.progressFraction * 100).toInt()}%"
                                } else {
                                    "尚未观看 · 共 ${row.drama.updatedEpisodes} 集"
                                }
                                Text(
                                    text = statusLine,
                                    style = MaterialTheme.typography.bodySmall.tabular(),
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                                if (row.history != null) {
                                    LinearProgressIndicator(
                                        progress = { row.progressFraction },
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .height(4.dp)
                                            .clip(CircleShape)
                                    )
                                }
                            }
                            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                                Surface(
                                    shape = CircleShape,
                                    color = MaterialTheme.colorScheme.primary,
                                    modifier = Modifier.size(38.dp)
                                ) {
                                    Box(contentAlignment = Alignment.Center) {
                                        Icon(
                                            imageVector = Icons.Rounded.PlayArrow,
                                            contentDescription = "播放",
                                            tint = MaterialTheme.colorScheme.onPrimary
                                        )
                                    }
                                }
                                Spacer(Modifier.height(4.dp))
                                IconButton(
                                    onClick = { onToggleFollow(row.drama.id) },
                                    modifier = Modifier.size(36.dp)
                                ) {
                                    Icon(
                                        imageVector = Icons.Rounded.DeleteOutline,
                                        contentDescription = "取消追剧",
                                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                        modifier = Modifier.size(18.dp)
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
