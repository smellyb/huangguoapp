package com.huangguo.app.player.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.VolumeMute
import androidx.compose.material.icons.automirrored.rounded.VolumeUp
import androidx.compose.material.icons.rounded.BrightnessMedium
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Download
import androidx.compose.material.icons.rounded.DownloadDone
import androidx.compose.material.icons.rounded.FastForward
import androidx.compose.material.icons.rounded.Movie
import androidx.compose.material.icons.rounded.Pause
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Wifi
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.huangguo.app.data.model.DownloadStatus
import com.huangguo.app.data.model.Drama
import com.huangguo.app.data.model.FitMode
import com.huangguo.app.data.model.OfficialCatalogDefaults
import com.huangguo.app.data.model.QualityPreference
import com.huangguo.app.ui.theme.tabular
import java.util.Locale

fun formatPlayerTime(seconds: Double): String {
    val safe = seconds.toInt().coerceAtLeast(0)
    val m = safe / 60
    val s = safe % 60
    return String.format(Locale.US, "%02d:%02d", m, s)
}

@Composable
fun PlaybackErrorOverlay(
    message: String,
    currentLineLabel: String,
    onRetry: () -> Unit,
    onSwitchLine: () -> Unit,
    onExit: () -> Unit,
    modifier: Modifier = Modifier
) {
    Box(
        modifier = modifier
            .fillMaxSize()
            .background(Color.Black.copy(alpha = 0.80f)),
        contentAlignment = Alignment.Center
    ) {
        Surface(
            shape = RoundedCornerShape(22.dp),
            color = Color(0xFF14161D),
            border = BorderStroke(1.dp, Color.White.copy(alpha = 0.12f)),
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 28.dp)
        ) {
            Column(
                modifier = Modifier.padding(22.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(14.dp)
            ) {
                Surface(
                    shape = CircleShape,
                    color = Color(0xFFF59E0B).copy(alpha = 0.16f),
                    modifier = Modifier.size(48.dp)
                ) {
                    Box(contentAlignment = Alignment.Center) {
                        Icon(
                            imageVector = Icons.Rounded.Movie,
                            contentDescription = null,
                            tint = Color(0xFFF59E0B)
                        )
                    }
                }

                Text(
                    text = "视频加载受阻",
                    style = MaterialTheme.typography.titleMedium,
                    color = Color.White
                )
                Text(
                    text = message,
                    style = MaterialTheme.typography.bodySmall,
                    color = Color.White.copy(alpha = 0.78f),
                    textAlign = TextAlign.Center
                )

                Button(
                    onClick = onRetry,
                    modifier = Modifier.fillMaxWidth().heightIn(min = 46.dp)
                ) {
                    Icon(Icons.Rounded.Refresh, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(8.dp))
                    Text("重试播放（刷新凭证）")
                }

                OutlinedButton(
                    onClick = onSwitchLine,
                    border = BorderStroke(1.dp, Color(0xFFF59E0B).copy(alpha = 0.55f)),
                    modifier = Modifier.fillMaxWidth().heightIn(min = 46.dp)
                ) {
                    Icon(Icons.Rounded.Wifi, contentDescription = null, tint = Color(0xFFFBBF24), modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(8.dp))
                    Text(
                        text = "切换线路（当前：$currentLineLabel）",
                        color = Color(0xFFFBBF24)
                    )
                }

                TextButton(onClick = onExit) {
                    Text("返回列表", color = Color.White.copy(alpha = 0.65f))
                }
            }
        }
    }
}

@Composable
fun SpeedBoostBadge(rate: Float = 2.0f, modifier: Modifier = Modifier) {
    Surface(
        modifier = modifier,
        shape = CircleShape,
        color = Color.Black.copy(alpha = 0.82f),
        border = BorderStroke(1.dp, Color(0xFFF59E0B).copy(alpha = 0.45f))
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            Icon(
                imageVector = Icons.Rounded.FastForward,
                contentDescription = null,
                tint = Color(0xFFFCD34D),
                modifier = Modifier.size(16.dp)
            )
            Text(
                text = "${String.format(Locale.US, "%.1f", rate)}x 倍速播放中",
                style = MaterialTheme.typography.labelLarge.tabular(),
                color = Color(0xFFFCD34D)
            )
        }
    }
}

@Composable
fun SeekPreviewHud(
    targetSeconds: Double,
    durationSeconds: Double,
    deltaSeconds: Double,
    modifier: Modifier = Modifier
) {
    Surface(
        modifier = modifier,
        shape = RoundedCornerShape(18.dp),
        color = Color.Black.copy(alpha = 0.85f),
        border = BorderStroke(1.dp, Color.White.copy(alpha = 0.15f))
    ) {
        Column(
            modifier = Modifier.padding(horizontal = 20.dp, vertical = 14.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Row(verticalAlignment = Alignment.Bottom, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(
                    text = formatPlayerTime(targetSeconds),
                    style = MaterialTheme.typography.titleLarge.tabular(),
                    color = Color.White
                )
                Text(
                    text = "/ ${formatPlayerTime(durationSeconds)}",
                    style = MaterialTheme.typography.bodySmall.tabular(),
                    color = Color.White.copy(alpha = 0.65f)
                )
            }
            val rounded = deltaSeconds.toInt()
            Text(
                text = if (rounded == 0) "拖动定位" else if (rounded > 0) "+${rounded}s" else "${rounded}s",
                style = MaterialTheme.typography.labelMedium.tabular(),
                color = if (rounded >= 0) Color(0xFFFBBF24) else Color.White.copy(alpha = 0.85f)
            )
            val pct = if (durationSeconds > 0) (targetSeconds / durationSeconds).toFloat().coerceIn(0f, 1f) else 0f
            LinearProgressIndicator(
                progress = { pct },
                color = Color(0xFFF59E0B),
                trackColor = Color.White.copy(alpha = 0.2f),
                modifier = Modifier.width(140.dp).height(4.dp).clip(CircleShape)
            )
        }
    }
}

@Composable
fun AdjustmentSliderHud(
    isBrightness: Boolean,
    fraction: Float,
    modifier: Modifier = Modifier
) {
    val pct = (fraction.coerceIn(0f, 1f) * 100).toInt()
    Surface(
        modifier = modifier,
        shape = RoundedCornerShape(18.dp),
        color = Color.Black.copy(alpha = 0.82f),
        border = BorderStroke(1.dp, Color.White.copy(alpha = 0.15f))
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 16.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Icon(
                imageVector = when {
                    isBrightness -> Icons.Rounded.BrightnessMedium
                    pct == 0 -> Icons.AutoMirrored.Rounded.VolumeMute
                    else -> Icons.AutoMirrored.Rounded.VolumeUp
                },
                contentDescription = null,
                tint = Color(0xFFF59E0B),
                modifier = Modifier.size(20.dp)
            )
            LinearProgressIndicator(
                progress = { fraction.coerceIn(0f, 1f) },
                color = Color(0xFFF59E0B),
                trackColor = Color.White.copy(alpha = 0.2f),
                modifier = Modifier.width(100.dp).height(5.dp).clip(CircleShape)
            )
            Text(
                text = "$pct%",
                style = MaterialTheme.typography.labelMedium.tabular(),
                color = Color.White
            )
        }
    }
}

@Composable
fun PlayPausePulseHud(
    isPlaying: Boolean,
    modifier: Modifier = Modifier
) {
    Surface(
        modifier = modifier,
        shape = CircleShape,
        color = Color.Black.copy(alpha = 0.72f),
        border = BorderStroke(1.dp, Color.White.copy(alpha = 0.16f))
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 18.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Icon(
                imageVector = if (isPlaying) Icons.Rounded.PlayArrow else Icons.Rounded.Pause,
                contentDescription = null,
                tint = Color(0xFFF59E0B),
                modifier = Modifier.size(20.dp)
            )
            Text(
                text = if (isPlaying) "继续播放" else "已暂停",
                style = MaterialTheme.typography.labelLarge,
                color = Color.White
            )
        }
    }
}

@Composable
fun EpisodeSwipeHud(
    isNext: Boolean,
    modifier: Modifier = Modifier
) {
    Surface(
        modifier = modifier,
        shape = RoundedCornerShape(18.dp),
        color = Color.Black.copy(alpha = 0.82f),
        border = BorderStroke(1.dp, Color(0xFFF59E0B).copy(alpha = 0.45f))
    ) {
        Text(
            text = if (isNext) "松手切换下一集" else "松手切换上一集",
            style = MaterialTheme.typography.labelLarge,
            color = Color(0xFFFCD34D),
            modifier = Modifier.padding(horizontal = 18.dp, vertical = 10.dp)
        )
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun EpisodeSelectorSheet(
    drama: Drama,
    currentEpisodeNumber: Int,
    downloadedEpisodes: Map<Int, Int>, // epNum -> DownloadStatus.value
    onSelectEpisode: (Int) -> Unit,
    onCacheEpisode: (Int) -> Unit,
    onCacheAll: () -> Unit,
    onDismiss: () -> Unit
) {
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
        containerColor = Color(0xFF14161D),
        contentColor = Color.White
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp)
                .padding(bottom = 24.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = drama.title,
                        style = MaterialTheme.typography.titleMedium,
                        color = Color.White,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    Text(
                        text = "${drama.status} · 共 ${drama.episodes.size} 集",
                        style = MaterialTheme.typography.bodySmall.tabular(),
                        color = Color.White.copy(alpha = 0.65f)
                    )
                }
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
                    OutlinedButton(
                        onClick = onCacheAll,
                        border = BorderStroke(1.dp, Color(0xFFF59E0B).copy(alpha = 0.5f))
                    ) {
                        Icon(Icons.Rounded.Download, contentDescription = null, tint = Color(0xFFFBBF24), modifier = Modifier.size(16.dp))
                        Spacer(Modifier.width(4.dp))
                        Text("缓存全集", color = Color(0xFFFBBF24))
                    }
                    IconButton(onClick = onDismiss) {
                        Icon(Icons.Rounded.Close, contentDescription = "关闭", tint = Color.White)
                    }
                }
            }

            if (drama.synopsis.isNotBlank()) {
                Text(
                    text = drama.synopsis,
                    style = MaterialTheme.typography.bodySmall,
                    color = Color.White.copy(alpha = 0.72f),
                    maxLines = 3,
                    overflow = TextOverflow.Ellipsis
                )
            }

            LazyVerticalGrid(
                columns = GridCells.Fixed(4),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
                contentPadding = PaddingValues(vertical = 6.dp),
                modifier = Modifier.heightIn(max = 320.dp)
            ) {
                items(drama.episodes, key = { it.number }) { ep ->
                    val active = ep.number == currentEpisodeNumber
                    val dlStatus = downloadedEpisodes[ep.number]
                    val isCached = dlStatus == DownloadStatus.COMPLETED.value
                    val isDownloading = dlStatus == DownloadStatus.DOWNLOADING.value || dlStatus == DownloadStatus.QUEUED.value

                    Surface(
                        onClick = {
                            onSelectEpisode(ep.number)
                            onDismiss()
                        },
                        shape = RoundedCornerShape(12.dp),
                        color = if (active) Color(0xFFF59E0B) else Color(0xFF1D202A),
                        border = if (isCached && !active) BorderStroke(1.dp, Color(0xFF34D399).copy(alpha = 0.55f)) else null
                    ) {
                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .heightIn(min = 48.dp)
                                .padding(horizontal = 6.dp, vertical = 10.dp),
                            contentAlignment = Alignment.Center
                        ) {
                            Text(
                                text = "第${ep.number}集",
                                style = MaterialTheme.typography.labelLarge.tabular().copy(
                                    fontWeight = if (active) FontWeight.Bold else FontWeight.Medium
                                ),
                                color = if (active) Color(0xFF0B0C10) else Color.White
                            )
                            if (isCached || isDownloading) {
                                Icon(
                                    imageVector = if (isCached) Icons.Rounded.DownloadDone else Icons.Rounded.Download,
                                    contentDescription = null,
                                    tint = if (active) Color(0xFF0B0C10) else if (isCached) Color(0xFF34D399) else Color(0xFFFBBF24),
                                    modifier = Modifier
                                        .align(Alignment.TopEnd)
                                        .padding(2.dp)
                                        .size(12.dp)
                                )
                            }
                        }
                    }
                }
            }

            // Quick single-episode offline cache trigger for currently playing episode
            val curCached = downloadedEpisodes[currentEpisodeNumber] == DownloadStatus.COMPLETED.value
            OutlinedButton(
                onClick = { onCacheEpisode(currentEpisodeNumber) },
                enabled = !curCached,
                modifier = Modifier.fillMaxWidth().heightIn(min = 44.dp)
            ) {
                Icon(
                    imageVector = if (curCached) Icons.Rounded.CheckCircle else Icons.Rounded.Download,
                    contentDescription = null,
                    modifier = Modifier.size(16.dp)
                )
                Spacer(Modifier.width(6.dp))
                Text(if (curCached) "第 $currentEpisodeNumber 集已离线缓存" else "缓存当前第 $currentEpisodeNumber 集到本地")
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun PlayerMoreSheet(
    playbackRate: Float,
    quality: QualityPreference,
    fitMode: FitMode,
    currentLineLabel: String,
    onSelectRate: (Float) -> Unit,
    onSelectQuality: (QualityPreference) -> Unit,
    onSelectFitMode: (FitMode) -> Unit,
    onSwitchLine: () -> Unit,
    onDismiss: () -> Unit
) {
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
        containerColor = Color(0xFF14161D),
        contentColor = Color.White
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp)
                .padding(bottom = 28.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp)
        ) {
            Text("播放调节", style = MaterialTheme.typography.titleMedium, color = Color.White)

            Text("播放倍速", style = MaterialTheme.typography.labelLarge, color = Color.White.copy(alpha = 0.78f))
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OfficialCatalogDefaults.PLAYBACK_RATES.forEach { rate ->
                    FilterChip(
                        selected = playbackRate == rate,
                        onClick = { onSelectRate(rate) },
                        label = { Text("${rate}x", style = MaterialTheme.typography.labelMedium.tabular()) }
                    )
                }
            }

            Text("画质选择", style = MaterialTheme.typography.labelLarge, color = Color.White.copy(alpha = 0.78f))
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                QualityPreference.entries.forEach { q ->
                    FilterChip(
                        selected = quality == q,
                        onClick = { onSelectQuality(q) },
                        label = { Text(q.label) }
                    )
                }
            }

            Text("画面比例", style = MaterialTheme.typography.labelLarge, color = Color.White.copy(alpha = 0.78f))
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                FitMode.entries.forEach { fm ->
                    FilterChip(
                        selected = fitMode == fm,
                        onClick = { onSelectFitMode(fm) },
                        label = { Text(fm.label) }
                    )
                }
            }

            OutlinedButton(
                onClick = {
                    onDismiss()
                    onSwitchLine()
                },
                modifier = Modifier.fillMaxWidth().heightIn(min = 44.dp)
            ) {
                Icon(Icons.Rounded.Wifi, contentDescription = null, modifier = Modifier.size(16.dp))
                Spacer(Modifier.width(6.dp))
                Text("切换片源线路（当前：$currentLineLabel）")
            }
        }
    }
}
