package com.huangguo.app.ui.screens

import android.content.ActivityNotFoundException
import android.content.ClipData
import android.content.Context
import android.content.Intent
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
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.OpenInNew
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.DownloadDone
import androidx.compose.material.icons.rounded.Pause
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.huangguo.app.core.database.DownloadEpisodeEntity
import com.huangguo.app.data.model.DownloadStatus
import com.huangguo.app.data.model.Drama
import com.huangguo.app.data.parser.DramaMapper
import com.huangguo.app.player.offline.ExportedVideoResult
import com.huangguo.app.ui.components.DramaCoverImage
import com.huangguo.app.ui.theme.tabular
import kotlinx.coroutines.launch
import java.util.Locale

private fun formatBytes(bytes: Long): String {
    if (bytes <= 0L) return "0 MB"
    val mb = bytes / (1024.0 * 1024.0)
    return if (mb >= 1024.0) {
        "${String.format(Locale.US, "%.2f", mb / 1024.0)} GB"
    } else {
        "${String.format(Locale.US, "%.1f", mb)} MB"
    }
}

private fun launchExternalVideoPlayer(
    context: Context,
    exported: ExportedVideoResult
): Boolean {
    fun buildIntent(mimeType: String): Intent = Intent(Intent.ACTION_VIEW).apply {
        setDataAndType(exported.contentUri, mimeType)
        addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        clipData = ClipData.newUri(context.contentResolver, exported.displayTitle, exported.contentUri)
        putExtra(Intent.EXTRA_TITLE, exported.displayTitle)
        putExtra("title", exported.displayTitle)
    }

    val candidates = listOf(exported.mimeType, "video/*").distinct()
    for (mime in candidates) {
        val viewIntent = buildIntent(mime)
        val chooser = Intent.createChooser(viewIntent, "选择外部播放器播放")
        try {
            context.startActivity(chooser)
            return true
        } catch (_: ActivityNotFoundException) {
            // Try fallback MIME type
        }
    }
    return false
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun OfflineDownloadsSheet(
    downloads: List<DownloadEpisodeEntity>,
    occupiedBytes: Long,
    dramasById: Map<String, Drama>,
    onPlayOffline: (Drama, Int) -> Unit,
    onExportForExternalPlayer: suspend (DownloadEpisodeEntity) -> Result<ExportedVideoResult>,
    onNotify: (String) -> Unit,
    onPause: (String) -> Unit,
    onResume: (String) -> Unit,
    onDelete: (String) -> Unit,
    onDismiss: () -> Unit
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var exportingId by remember { mutableStateOf<String?>(null) }

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
        containerColor = MaterialTheme.colorScheme.surfaceContainerLow
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp)
                .padding(bottom = 28.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column {
                    Text("离线下载与缓存", style = MaterialTheme.typography.titleMedium)
                    Text(
                        text = "共 ${downloads.size} 个任务 · 占用本地空间 ${formatBytes(occupiedBytes)} · 支持外部播放器打开",
                        style = MaterialTheme.typography.bodySmall.tabular(),
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                IconButton(onClick = onDismiss) {
                    Icon(Icons.Rounded.Close, contentDescription = "关闭")
                }
            }

            if (downloads.isEmpty()) {
                Surface(
                    shape = RoundedCornerShape(16.dp),
                    color = MaterialTheme.colorScheme.surfaceContainer,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Column(
                        modifier = Modifier.fillMaxWidth().padding(28.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.DownloadDone,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.size(32.dp)
                        )
                        Text("暂无离线下载剧集", style = MaterialTheme.typography.titleMedium)
                        Text(
                            text = "在播放器点按「缓存」或「选集 → 缓存全集」即可下载至本地，支持应用内或外部播放器观看",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
            } else {
                LazyColumn(
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(max = 440.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                    contentPadding = PaddingValues(vertical = 4.dp)
                ) {
                    items(downloads, key = { it.id }) { item ->
                        val status = DownloadStatus.fromValue(item.status)
                        val drama = dramasById[item.dramaId] ?: DramaMapper.downloadEntityToDrama(item)
                        val isExportingThis = exportingId == item.id

                        Surface(
                            onClick = {
                                if (status == DownloadStatus.COMPLETED && exportingId == null) {
                                    onDismiss()
                                    onPlayOffline(drama, item.episodeNumber)
                                }
                            },
                            shape = RoundedCornerShape(16.dp),
                            color = MaterialTheme.colorScheme.surfaceContainer,
                            border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant)
                        ) {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(10.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(10.dp)
                            ) {
                                Box(
                                    modifier = Modifier
                                        .width(50.dp)
                                        .aspectRatio(3f / 4f)
                                        .clip(RoundedCornerShape(10.dp))
                                ) {
                                    DramaCoverImage(
                                        url = item.dramaPosterUrl,
                                        title = item.dramaTitle,
                                        modifier = Modifier.fillMaxSize()
                                    )
                                }
                                Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                    Text(
                                        text = "${item.dramaTitle} · ${item.episodeTitle}",
                                        style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.SemiBold),
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                    val subText = when {
                                        isExportingThis -> "正在准备本地视频文件..."
                                        status == DownloadStatus.COMPLETED -> "已缓存 · ${formatBytes(item.bytesDownloaded)}"
                                        status == DownloadStatus.DOWNLOADING -> "下载中 · ${item.percent.toInt()}% (${formatBytes(item.bytesDownloaded)})"
                                        status == DownloadStatus.QUEUED -> "排队等待鉴权..."
                                        status == DownloadStatus.PAUSED -> "已暂停 · ${item.percent.toInt()}%"
                                        else -> item.errorMessage ?: "下载失败"
                                    }
                                    Text(
                                        text = subText,
                                        style = MaterialTheme.typography.bodySmall.tabular(),
                                        color = if (status == DownloadStatus.FAILED) MaterialTheme.colorScheme.error
                                        else if (status == DownloadStatus.COMPLETED) MaterialTheme.colorScheme.tertiary
                                        else MaterialTheme.colorScheme.onSurfaceVariant,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                    if (status == DownloadStatus.DOWNLOADING || status == DownloadStatus.PAUSED) {
                                        LinearProgressIndicator(
                                            progress = { (item.percent / 100f).coerceIn(0f, 1f) },
                                            modifier = Modifier.fillMaxWidth().height(3.dp).clip(CircleShape)
                                        )
                                    }
                                }
                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    when (status) {
                                        DownloadStatus.COMPLETED -> {
                                            IconButton(
                                                enabled = exportingId == null,
                                                onClick = {
                                                    onDismiss()
                                                    onPlayOffline(drama, item.episodeNumber)
                                                }
                                            ) {
                                                Icon(
                                                    Icons.Rounded.PlayArrow,
                                                    contentDescription = "应用内播放",
                                                    tint = MaterialTheme.colorScheme.primary
                                                )
                                            }
                                            IconButton(
                                                enabled = exportingId == null,
                                                onClick = {
                                                    exportingId = item.id
                                                    scope.launch {
                                                        val res = onExportForExternalPlayer(item)
                                                        exportingId = null
                                                        res.onSuccess { exported ->
                                                            val launched = launchExternalVideoPlayer(context, exported)
                                                            if (!launched) {
                                                                onNotify("未检测到支持该视频格式的外部播放器")
                                                            }
                                                        }.onFailure { err ->
                                                            onNotify(err.message ?: "导出本地缓存视频失败")
                                                        }
                                                    }
                                                }
                                            ) {
                                                if (isExportingThis) {
                                                    CircularProgressIndicator(
                                                        modifier = Modifier.size(18.dp),
                                                        strokeWidth = 2.dp
                                                    )
                                                } else {
                                                    Icon(
                                                        Icons.AutoMirrored.Rounded.OpenInNew,
                                                        contentDescription = "外部播放器播放",
                                                        tint = MaterialTheme.colorScheme.secondary
                                                    )
                                                }
                                            }
                                        }
                                        DownloadStatus.DOWNLOADING -> IconButton(onClick = { onPause(item.id) }) {
                                            Icon(Icons.Rounded.Pause, contentDescription = "暂停下载")
                                        }
                                        DownloadStatus.PAUSED, DownloadStatus.FAILED -> IconButton(onClick = { onResume(item.id) }) {
                                            Icon(Icons.Rounded.Refresh, contentDescription = "继续下载", tint = MaterialTheme.colorScheme.primary)
                                        }
                                        DownloadStatus.QUEUED -> Spacer(Modifier.size(8.dp))
                                    }
                                    IconButton(
                                        enabled = !isExportingThis,
                                        onClick = { onDelete(item.id) }
                                    ) {
                                        Icon(Icons.Rounded.DeleteOutline, contentDescription = "删除缓存")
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
