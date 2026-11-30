package com.huangguo.app.ui.components

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Speed
import androidx.compose.material.icons.rounded.Wifi
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.huangguo.app.core.datastore.AppSettings
import com.huangguo.app.core.datastore.SettingsStore
import com.huangguo.app.core.network.PublishLinesClient
import com.huangguo.app.data.model.ServerLine
import com.huangguo.app.data.parser.DramaMapper
import com.huangguo.app.ui.theme.tabular
import kotlinx.coroutines.launch

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun LineSelectorSheet(
    settings: AppSettings,
    publishLinesClient: PublishLinesClient,
    settingsStore: SettingsStore,
    onSelectLine: (url: String, label: String) -> Unit,
    onNotify: (String) -> Unit,
    onDismiss: () -> Unit
) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    val scope = rememberCoroutineScope()

    var selectedTab by remember { mutableStateOf("direct") }
    var directLines by remember(settings.syncedDirectLines) {
        mutableStateOf(settings.syncedDirectLines.ifEmpty { PublishLinesClient.DEFAULT_SPEED_LINES })
    }
    var permLines by remember(settings.syncedPermLines) {
        mutableStateOf(settings.syncedPermLines.ifEmpty { PublishLinesClient.DEFAULT_PERMANENT_DOMAINS })
    }
    var customLines by remember(settings.customLines) { mutableStateOf(settings.customLines) }
    var isSyncing by remember { mutableStateOf(false) }
    var isTestingAll by remember { mutableStateOf(false) }
    var customName by remember { mutableStateOf("") }
    var customUrl by remember { mutableStateOf("") }

    LaunchedEffect(Unit) {
        isTestingAll = true
        directLines = publishLinesClient.testAllLines(directLines)
        permLines = publishLinesClient.testAllLines(permLines)
        isTestingAll = false
    }

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        containerColor = MaterialTheme.colorScheme.surfaceContainerLow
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
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Wifi,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.primary
                    )
                    Text(
                        text = "片源线路测速与切换",
                        style = MaterialTheme.typography.titleMedium
                    )
                }
                IconButton(onClick = onDismiss) {
                    Icon(Icons.Rounded.Close, contentDescription = "关闭")
                }
            }

            // Action row: Sync publish page + Test latencies
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                OutlinedButton(
                    onClick = {
                        if (isSyncing) return@OutlinedButton
                        scope.launch {
                            isSyncing = true
                            val synced = publishLinesClient.syncFromPublishPage()
                            directLines = publishLinesClient.testAllLines(synced.direct)
                            permLines = publishLinesClient.testAllLines(synced.permanent)
                            settingsStore.saveSyncedLines(directLines, permLines)
                            isSyncing = false
                            onNotify(if (synced.fromRemote) "已同步发布页最新线路" else "使用本地备用线路")
                        }
                    },
                    modifier = Modifier.weight(1f).heightIn(min = 44.dp),
                    enabled = !isSyncing
                ) {
                    if (isSyncing) {
                        CircularProgressIndicator(modifier = Modifier.size(16.dp), strokeWidth = 2.dp)
                    } else {
                        Icon(Icons.Rounded.Refresh, contentDescription = null, modifier = Modifier.size(16.dp))
                    }
                    Spacer(Modifier.size(6.dp))
                    Text(if (isSyncing) "同步中..." else "同步发布页")
                }

                Button(
                    onClick = {
                        if (isTestingAll) return@Button
                        scope.launch {
                            isTestingAll = true
                            directLines = publishLinesClient.testAllLines(directLines)
                            permLines = publishLinesClient.testAllLines(permLines)
                            customLines = publishLinesClient.testAllLines(customLines)
                            isTestingAll = false
                            val fastest = (directLines + permLines + customLines)
                                .filter { it.status == "online" && it.latencyMs != null }
                                .minByOrNull { it.latencyMs!! }
                            if (fastest != null) {
                                onSelectLine(fastest.url, fastest.name)
                                onDismiss()
                            } else {
                                onNotify("测速完成，暂无在线节点")
                            }
                        }
                    },
                    modifier = Modifier.weight(1f).heightIn(min = 44.dp),
                    enabled = !isTestingAll
                ) {
                    Icon(Icons.Rounded.Speed, contentDescription = null, modifier = Modifier.size(16.dp))
                    Spacer(Modifier.size(6.dp))
                    Text(if (isTestingAll) "测速中..." else "测速并选最优")
                }
            }

            // Tab Switcher
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                listOf("direct" to "极速直连", "permanent" to "官方主站", "custom" to "自定义源").forEach { (id, title) ->
                    FilterChip(
                        selected = selectedTab == id,
                        onClick = { selectedTab = id },
                        label = { Text(title) }
                    )
                }
            }

            val shownLines = when (selectedTab) {
                "permanent" -> permLines
                "custom" -> customLines
                else -> directLines
            }

            LazyColumn(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(max = 320.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
                contentPadding = PaddingValues(vertical = 4.dp)
            ) {
                if (selectedTab == "custom") {
                    item {
                        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            OutlinedTextField(
                                value = customName,
                                onValueChange = { customName = it },
                                label = { Text("线路名称（可选）") },
                                singleLine = true,
                                modifier = Modifier.fillMaxWidth()
                            )
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                OutlinedTextField(
                                    value = customUrl,
                                    onValueChange = { customUrl = it },
                                    label = { Text("https://...") },
                                    singleLine = true,
                                    modifier = Modifier.weight(1f)
                                )
                                Button(
                                    onClick = {
                                        if (!DramaMapper.isValidHttpUrl(customUrl)) {
                                            onNotify("请输入 http:// 或 https:// 开头地址")
                                            return@Button
                                        }
                                        val cleanUrl = DramaMapper.normalizeBaseUrl(customUrl)
                                        val newLine = ServerLine(
                                            id = "custom-${System.currentTimeMillis()}",
                                            name = customName.trim().ifBlank { "自定义片源" },
                                            url = cleanUrl,
                                            category = "custom",
                                            tag = "自建",
                                            isOfficial = false
                                        )
                                        val updated = listOf(newLine) + customLines
                                        customLines = updated
                                        customName = ""
                                        customUrl = ""
                                        scope.launch {
                                            settingsStore.saveCustomLines(updated)
                                        }
                                    },
                                    modifier = Modifier.heightIn(min = 52.dp)
                                ) {
                                    Icon(Icons.Rounded.Add, contentDescription = "添加")
                                }
                            }
                        }
                    }
                }

                items(shownLines, key = { it.id }) { line ->
                    val isSelected = line.url.trimEnd('/').equals(settings.apiBaseUrl.trimEnd('/'), ignoreCase = true)
                    Surface(
                        onClick = {
                            onSelectLine(line.url, line.name)
                            onDismiss()
                        },
                        shape = RoundedCornerShape(14.dp),
                        color = if (isSelected) MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.45f)
                        else MaterialTheme.colorScheme.surfaceContainer,
                        border = if (isSelected) BorderStroke(1.5.dp, MaterialTheme.colorScheme.primary)
                        else BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant)
                    ) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 14.dp, vertical = 12.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween
                        ) {
                            Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                                ) {
                                    Text(
                                        text = line.name,
                                        style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.SemiBold),
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                    if (isSelected) {
                                        Icon(
                                            imageVector = Icons.Rounded.CheckCircle,
                                            contentDescription = "当前选中",
                                            tint = MaterialTheme.colorScheme.primary,
                                            modifier = Modifier.size(16.dp)
                                        )
                                    }
                                }
                                Text(
                                    text = line.url,
                                    style = MaterialTheme.typography.bodySmall.tabular(),
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }

                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(6.dp)
                            ) {
                                val latencyText = when {
                                    line.status == "online" && line.latencyMs != null -> "${line.latencyMs}ms"
                                    line.status == "error" -> line.errorMessage ?: "超时"
                                    else -> "待测速"
                                }
                                val latencyColor = when {
                                    line.status == "online" && (line.latencyMs ?: 999) < 250 -> Color(0xFF10B981)
                                    line.status == "online" -> MaterialTheme.colorScheme.primary
                                    line.status == "error" -> MaterialTheme.colorScheme.error
                                    else -> MaterialTheme.colorScheme.onSurfaceVariant
                                }
                                Surface(shape = CircleShape, color = latencyColor.copy(alpha = 0.14f)) {
                                    Text(
                                        text = latencyText,
                                        style = MaterialTheme.typography.labelSmall.tabular(),
                                        color = latencyColor,
                                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp)
                                    )
                                }
                                if (selectedTab == "custom") {
                                    IconButton(
                                        onClick = {
                                            val updated = customLines.filterNot { it.id == line.id }
                                            customLines = updated
                                            scope.launch { settingsStore.saveCustomLines(updated) }
                                        }
                                    ) {
                                        Icon(
                                            Icons.Rounded.DeleteOutline,
                                            contentDescription = "删除线路",
                                            tint = MaterialTheme.colorScheme.error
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
