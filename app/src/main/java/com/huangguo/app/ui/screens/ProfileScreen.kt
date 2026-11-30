package com.huangguo.app.ui.screens

import android.content.Intent
import android.net.Uri
import android.os.Build
import androidx.compose.foundation.BorderStroke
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
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.KeyboardArrowRight
import androidx.compose.material.icons.automirrored.rounded.OpenInNew
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.DownloadDone
import androidx.compose.material.icons.rounded.ErrorOutline
import androidx.compose.material.icons.rounded.History
import androidx.compose.material.icons.rounded.Palette
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material.icons.rounded.Shield
import androidx.compose.material.icons.rounded.Wifi
import androidx.compose.material3.AssistChip
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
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
import com.huangguo.app.BuildConfig
import com.huangguo.app.core.database.DownloadEpisodeEntity
import com.huangguo.app.core.database.WatchHistoryEntity
import com.huangguo.app.core.datastore.AppSettings
import com.huangguo.app.core.network.PublishLinesClient
import com.huangguo.app.data.model.ApiTestResult
import com.huangguo.app.data.model.AppThemeMode
import com.huangguo.app.data.model.DownloadStatus
import com.huangguo.app.data.model.Drama
import com.huangguo.app.data.model.OfficialCatalogDefaults
import com.huangguo.app.data.model.QualityPreference
import com.huangguo.app.data.model.VersionCheckResult
import com.huangguo.app.data.repository.LibraryRepository
import com.huangguo.app.ui.components.DramaCoverImage
import com.huangguo.app.ui.theme.tabular
import kotlinx.coroutines.launch

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun ProfileScreen(
    settings: AppSettings,
    currentLineLabel: String,
    watchHistory: List<WatchHistoryEntity>,
    downloads: List<DownloadEpisodeEntity>,
    dramasById: Map<String, Drama>,
    versionChecking: Boolean,
    versionResult: VersionCheckResult?,
    libraryRepository: LibraryRepository,
    onEnsureDetail: (String) -> Unit,
    onPlayDrama: (Drama, Int?, Double?) -> Unit,
    onRemoveHistory: (String) -> Unit,
    onClearHistory: () -> Unit,
    onOpenDownloadsSheet: () -> Unit,
    onOpenLineSelector: () -> Unit,
    onSelectQuality: (QualityPreference) -> Unit,
    onSelectSpeed: (Float) -> Unit,
    onSelectTheme: (AppThemeMode) -> Unit,
    onToggleDynamicColor: (Boolean) -> Unit,
    onTestAndApplyUrl: suspend (String) -> ApiTestResult,
    onCheckVersion: (Boolean) -> Unit,
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var customApiInput by remember(settings.apiBaseUrl) { mutableStateOf(settings.apiBaseUrl) }
    var testingCustom by remember { mutableStateOf(false) }
    var testResult by remember { mutableStateOf<ApiTestResult?>(null) }

    val backfilledIds = remember { mutableSetOf<String>() }
    LaunchedEffect(watchHistory) {
        watchHistory
            .filter { dramasById[it.dramaId]?.detailLoaded != true && !backfilledIds.contains(it.dramaId) }
            .take(8)
            .forEach {
                backfilledIds.add(it.dramaId)
                onEnsureDetail(it.dramaId)
            }
    }

    val openExternalUrl: (String) -> Unit = { url ->
        runCatching {
            val intent = Intent(Intent.ACTION_VIEW, Uri.parse(url)).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            context.startActivity(intent)
        }
    }

    val completedDownloads = downloads.count { it.status == DownloadStatus.COMPLETED.value }
    val activeDownloads = downloads.count {
        it.status == DownloadStatus.QUEUED.value || it.status == DownloadStatus.DOWNLOADING.value
    }

    LazyColumn(
        modifier = modifier.fillMaxSize(),
        contentPadding = PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(18.dp)
    ) {
        item {
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text("我的与设置", style = MaterialTheme.typography.headlineSmall)
                Text(
                    text = "历史记录 ${watchHistory.size} 条 · 离线缓存 $completedDownloads 集 · 线路 $currentLineLabel",
                    style = MaterialTheme.typography.bodySmall.tabular(),
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }

        // 1. Offline Download Center Card
        item {
            Surface(
                onClick = onOpenDownloadsSheet,
                shape = RoundedCornerShape(18.dp),
                color = MaterialTheme.colorScheme.surfaceContainer,
                border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant)
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(14.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                        modifier = Modifier.weight(1f)
                    ) {
                        Surface(
                            shape = RoundedCornerShape(12.dp),
                            color = MaterialTheme.colorScheme.primaryContainer,
                            modifier = Modifier.size(40.dp)
                        ) {
                            Box(contentAlignment = Alignment.Center) {
                                Icon(Icons.Rounded.DownloadDone, contentDescription = null, tint = MaterialTheme.colorScheme.primary)
                            }
                        }
                        Column {
                            Text("离线下载与本地缓存", style = MaterialTheme.typography.titleMedium)
                            Text(
                                text = when {
                                    activeDownloads > 0 -> "正在缓存 $activeDownloads 集 · 已完成 $completedDownloads 集"
                                    completedDownloads > 0 -> "已离线缓存 $completedDownloads 集，无网也可播放"
                                    else -> "在剧场选集可缓存 HLS 分片至本地"
                                },
                                style = MaterialTheme.typography.bodySmall.tabular(),
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }
                    Icon(Icons.AutoMirrored.Rounded.KeyboardArrowRight, contentDescription = null)
                }
            }
        }

        // 2. Watch History Section
        item {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Icon(Icons.Rounded.History, contentDescription = null, tint = MaterialTheme.colorScheme.primary)
                        Text("观看历史", style = MaterialTheme.typography.titleMedium)
                    }
                    if (watchHistory.isNotEmpty()) {
                        TextButton(onClick = onClearHistory) {
                            Icon(Icons.Rounded.DeleteOutline, contentDescription = null, modifier = Modifier.size(16.dp))
                            Spacer(Modifier.width(4.dp))
                            Text("一键清空")
                        }
                    }
                }

                if (watchHistory.isEmpty()) {
                    Surface(
                        shape = RoundedCornerShape(16.dp),
                        color = MaterialTheme.colorScheme.surfaceContainer,
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Text(
                            text = "暂无观看历史，看过的剧集会自动保存集数与断点",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.padding(20.dp)
                        )
                    }
                } else {
                    LazyRow(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        items(watchHistory, key = { it.dramaId }) { entry ->
                            val drama = dramasById[entry.dramaId]
                                ?: libraryRepository.historyEntityToDrama(entry)
                            val pct = (entry.progressSeconds / entry.durationSeconds.coerceAtLeast(1.0))
                                .toFloat().coerceIn(0f, 1f)
                            Surface(
                                onClick = { onPlayDrama(drama, entry.episodeNumber, entry.progressSeconds) },
                                shape = RoundedCornerShape(16.dp),
                                color = MaterialTheme.colorScheme.surfaceContainer,
                                border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
                                modifier = Modifier.width(236.dp)
                            ) {
                                Row(
                                    modifier = Modifier.padding(10.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                                ) {
                                    Box(
                                        modifier = Modifier
                                            .width(48.dp)
                                            .aspectRatio(3f / 4f)
                                            .clip(RoundedCornerShape(8.dp))
                                    ) {
                                        DramaCoverImage(url = drama.posterUrl, title = drama.title, modifier = Modifier.fillMaxSize())
                                    }
                                    Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                        Text(
                                            text = drama.title,
                                            style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.SemiBold),
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis
                                        )
                                        Text(
                                            text = "第${entry.episodeNumber}集 · ${(pct * 100).toInt()}%",
                                            style = MaterialTheme.typography.bodySmall.tabular(),
                                            color = MaterialTheme.colorScheme.onSurfaceVariant
                                        )
                                        LinearProgressIndicator(
                                            progress = { pct },
                                            modifier = Modifier.fillMaxWidth().height(3.dp).clip(CircleShape)
                                        )
                                    }
                                    IconButton(
                                        onClick = { onRemoveHistory(entry.dramaId) },
                                        modifier = Modifier.size(32.dp)
                                    ) {
                                        Icon(
                                            Icons.Rounded.DeleteOutline,
                                            contentDescription = "删除历史",
                                            modifier = Modifier.size(16.dp)
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }

        // 3. Playback & Appearance Preferences
        item {
            Surface(
                shape = RoundedCornerShape(18.dp),
                color = MaterialTheme.colorScheme.surfaceContainer,
                border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant)
            ) {
                Column(
                    modifier = Modifier.fillMaxWidth().padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(14.dp)
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Icon(Icons.Rounded.Settings, contentDescription = null, tint = MaterialTheme.colorScheme.primary)
                        Text("播放偏好", style = MaterialTheme.typography.titleMedium)
                    }

                    Text("默认画质", style = MaterialTheme.typography.labelLarge)
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        QualityPreference.entries.forEach { q ->
                            FilterChip(
                                selected = settings.preferredQuality == q,
                                onClick = { onSelectQuality(q) },
                                label = { Text(q.label) }
                            )
                        }
                    }

                    Text("默认倍速", style = MaterialTheme.typography.labelLarge)
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        OfficialCatalogDefaults.PLAYBACK_RATES.forEach { rate ->
                            FilterChip(
                                selected = settings.preferredSpeed == rate,
                                onClick = { onSelectSpeed(rate) },
                                label = { Text("${rate}x", style = MaterialTheme.typography.labelMedium.tabular()) }
                            )
                        }
                    }

                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Icon(Icons.Rounded.Palette, contentDescription = null, tint = MaterialTheme.colorScheme.primary)
                        Text("外观主题", style = MaterialTheme.typography.titleMedium)
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        AppThemeMode.entries.forEach { mode ->
                            FilterChip(
                                selected = settings.themeMode == mode,
                                onClick = { onSelectTheme(mode) },
                                label = { Text(mode.label) }
                            )
                        }
                    }
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text("Material You 动态取色", style = MaterialTheme.typography.bodyMedium)
                                Text(
                                    text = "跟随系统壁纸自动调整主题色阶",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                            Switch(
                                checked = settings.useDynamicColor,
                                onCheckedChange = onToggleDynamicColor
                            )
                        }
                    }
                }
            }
        }

        // 4. Line Speed Selector & Custom API Server
        item {
            Surface(
                shape = RoundedCornerShape(18.dp),
                color = MaterialTheme.colorScheme.surfaceContainer,
                border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant)
            ) {
                Column(
                    modifier = Modifier.fillMaxWidth().padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    Surface(
                        onClick = onOpenLineSelector,
                        shape = RoundedCornerShape(14.dp),
                        color = MaterialTheme.colorScheme.surfaceContainerHigh
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth().padding(12.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween
                        ) {
                            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                                Icon(Icons.Rounded.Wifi, contentDescription = null, tint = MaterialTheme.colorScheme.primary)
                                Column {
                                    Text("当前线路：$currentLineLabel", style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.SemiBold))
                                    Text("点击打开并发测速与极速节点切换", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                }
                            }
                            Icon(Icons.AutoMirrored.Rounded.KeyboardArrowRight, contentDescription = null)
                        }
                    }

                    Text("自定义片源地址", style = MaterialTheme.typography.labelLarge)
                    OutlinedTextField(
                        value = customApiInput,
                        onValueChange = { customApiInput = it },
                        placeholder = { Text(OfficialCatalogDefaults.DEFAULT_BASE_URL) },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )

                    testResult?.let { tr ->
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            Icon(
                                imageVector = if (tr.ok) Icons.Rounded.CheckCircle else Icons.Rounded.ErrorOutline,
                                contentDescription = null,
                                tint = if (tr.ok) MaterialTheme.colorScheme.tertiary else MaterialTheme.colorScheme.error,
                                modifier = Modifier.size(16.dp)
                            )
                            Text(
                                text = tr.message,
                                style = MaterialTheme.typography.bodySmall,
                                color = if (tr.ok) MaterialTheme.colorScheme.tertiary else MaterialTheme.colorScheme.error
                            )
                        }
                    }

                    Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        Button(
                            onClick = {
                                if (testingCustom) return@Button
                                scope.launch {
                                    testingCustom = true
                                    testResult = onTestAndApplyUrl(customApiInput)
                                    testingCustom = false
                                }
                            },
                            enabled = !testingCustom,
                            modifier = Modifier.weight(1f).heightIn(min = 44.dp)
                        ) {
                            Text(if (testingCustom) "检测中..." else "测试并应用")
                        }
                        OutlinedButton(
                            onClick = {
                                customApiInput = OfficialCatalogDefaults.DEFAULT_BASE_URL
                                scope.launch {
                                    testResult = onTestAndApplyUrl(OfficialCatalogDefaults.DEFAULT_BASE_URL)
                                }
                            },
                            modifier = Modifier.heightIn(min = 44.dp)
                        ) {
                            Text("重置主站")
                        }
                    }
                }
            }
        }

        // 5. Official Channels & Real Version Check Footer
        item {
            Surface(
                shape = RoundedCornerShape(18.dp),
                color = MaterialTheme.colorScheme.surfaceContainer,
                border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant)
            ) {
                Column(
                    modifier = Modifier.fillMaxWidth().padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Icon(Icons.Rounded.Shield, contentDescription = null, tint = MaterialTheme.colorScheme.primary)
                        Text("官方防失联渠道", style = MaterialTheme.typography.titleMedium)
                    }
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        PublishLinesClient.OFFICIAL_CHANNELS.forEach { ch ->
                            AssistChip(
                                onClick = { openExternalUrl(ch.link) },
                                label = { Text(ch.title) }
                            )
                        }
                    }

                    Row(
                        modifier = Modifier.fillMaxWidth().padding(top = 6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Column {
                            Text(
                                text = "黄果短剧 v${BuildConfig.VERSION_NAME}",
                                style = MaterialTheme.typography.titleMedium.tabular()
                            )
                            Text(
                                text = "纯原生 Kotlin + Compose + Media3",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                        OutlinedButton(
                            onClick = { onCheckVersion(true) },
                            enabled = !versionChecking
                        ) {
                            if (versionChecking) {
                                CircularProgressIndicator(modifier = Modifier.size(16.dp), strokeWidth = 2.dp)
                            } else {
                                Icon(Icons.Rounded.Refresh, contentDescription = null, modifier = Modifier.size(16.dp))
                            }
                            Spacer(Modifier.width(6.dp))
                            Text(if (versionChecking) "检查中" else "检查更新")
                        }
                    }

                    when {
                        versionResult?.ok == true && versionResult.hasUpdate -> {
                            Surface(
                                shape = RoundedCornerShape(12.dp),
                                color = MaterialTheme.colorScheme.primaryContainer
                            ) {
                                Row(
                                    modifier = Modifier.fillMaxWidth().padding(12.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.SpaceBetween
                                ) {
                                    Column(modifier = Modifier.weight(1f)) {
                                        Text(
                                            text = "发现新版本 ${versionResult.releaseName ?: "v${versionResult.latestVersion}"}",
                                            style = MaterialTheme.typography.labelLarge
                                        )
                                        versionResult.releaseNotes?.takeIf { it.isNotBlank() }?.let {
                                            Text(it, style = MaterialTheme.typography.bodySmall, maxLines = 2, overflow = TextOverflow.Ellipsis)
                                        }
                                    }
                                    (versionResult.downloadUrl ?: versionResult.releaseUrl)?.let { link ->
                                        Button(onClick = { openExternalUrl(link) }) {
                                            Text("下载")
                                            Spacer(Modifier.width(4.dp))
                                            Icon(Icons.AutoMirrored.Rounded.OpenInNew, contentDescription = null, modifier = Modifier.size(14.dp))
                                        }
                                    }
                                }
                            }
                        }
                        versionResult?.ok == true -> {
                            Text(
                                text = "已是最新版本（线上最新 v${versionResult.latestVersion ?: BuildConfig.VERSION_NAME}）",
                                style = MaterialTheme.typography.bodySmall.tabular(),
                                color = MaterialTheme.colorScheme.tertiary
                            )
                        }
                        versionResult != null && !versionResult.ok -> {
                            Text(
                                text = versionResult.error ?: "暂时无法检查更新",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }
                }
            }
        }
    }
}
