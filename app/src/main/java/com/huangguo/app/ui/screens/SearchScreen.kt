package com.huangguo.app.ui.screens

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
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.DeleteOutline
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material.icons.rounded.Whatshot
import androidx.compose.material3.AssistChip
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.InputChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp
import com.huangguo.app.data.model.Drama
import com.huangguo.app.data.model.OfficialCatalogDefaults
import com.huangguo.app.ui.components.DramaPosterCard
import com.huangguo.app.ui.state.SearchUiState

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun SearchScreen(
    searchState: SearchUiState,
    dramasById: Map<String, Drama>,
    searchHistory: List<String>,
    hotKeywords: List<String>,
    onQueryChange: (String) -> Unit,
    onAddSearchTerm: (String) -> Unit,
    onRemoveSearchTerm: (String) -> Unit,
    onClearSearchHistory: () -> Unit,
    onPlayDrama: (Drama) -> Unit,
    modifier: Modifier = Modifier
) {
    val query = searchState.query
    val focusRequester = remember { FocusRequester() }

    LaunchedEffect(Unit) {
        if (query.isEmpty()) {
            focusRequester.requestFocus()
        }
    }

    val localMatches = remember(query, dramasById) {
        val q = query.trim().lowercase()
        if (q.isEmpty()) emptyList()
        else dramasById.values.filter { d ->
            d.title.lowercase().contains(q) ||
                d.synopsis.lowercase().contains(q) ||
                d.genres.any { it.lowercase().contains(q) } ||
                d.category.displayName.lowercase().contains(q)
        }
    }

    val mergedResults = remember(searchState.remoteResults, localMatches) {
        val seen = linkedMapOf<String, Drama>()
        searchState.remoteResults.forEach { seen[it.id] = it }
        localMatches.forEach { seen.putIfAbsent(it.id, it) }
        seen.values.toList()
    }

    Column(
        modifier = modifier
            .fillMaxSize()
            .padding(horizontal = 16.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        OutlinedTextField(
            value = query,
            onValueChange = onQueryChange,
            placeholder = { Text("输入剧名、关键词或题材...") },
            leadingIcon = { Icon(Icons.Rounded.Search, contentDescription = null) },
            trailingIcon = {
                if (query.isNotEmpty()) {
                    IconButton(onClick = { onQueryChange("") }) {
                        Icon(Icons.Rounded.Close, contentDescription = "清除")
                    }
                }
            },
            singleLine = true,
            shape = RoundedCornerShape(14.dp),
            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
            keyboardActions = KeyboardActions(onSearch = {
                val trimmed = query.trim()
                if (trimmed.isNotEmpty()) onAddSearchTerm(trimmed)
            }),
            modifier = Modifier
                .fillMaxWidth()
                .focusRequester(focusRequester)
        )

        if (query.trim().isEmpty()) {
            LazyColumn(
                modifier = Modifier.fillMaxSize(),
                verticalArrangement = Arrangement.spacedBy(18.dp),
                contentPadding = PaddingValues(bottom = 24.dp)
            ) {
                if (searchHistory.isNotEmpty()) {
                    item {
                        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Text("搜索历史", style = MaterialTheme.typography.titleMedium)
                                TextButton(onClick = onClearSearchHistory) {
                                    Icon(Icons.Rounded.DeleteOutline, contentDescription = null, modifier = Modifier.size(16.dp))
                                    Spacer(Modifier.size(4.dp))
                                    Text("清空")
                                }
                            }
                            FlowRow(
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                                verticalArrangement = Arrangement.spacedBy(6.dp)
                            ) {
                                searchHistory.forEach { term ->
                                    InputChip(
                                        selected = false,
                                        onClick = {
                                            onQueryChange(term)
                                            onAddSearchTerm(term)
                                        },
                                        label = { Text(term) },
                                        trailingIcon = {
                                            IconButton(
                                                onClick = { onRemoveSearchTerm(term) },
                                                modifier = Modifier.size(18.dp)
                                            ) {
                                                Icon(Icons.Rounded.Close, contentDescription = "移除", modifier = Modifier.size(14.dp))
                                            }
                                        }
                                    )
                                }
                            }
                        }
                    }
                }

                item {
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            Icon(Icons.Rounded.Whatshot, contentDescription = null, tint = MaterialTheme.colorScheme.primary)
                            Text("大家都在搜", style = MaterialTheme.typography.titleMedium)
                        }
                        FlowRow(
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            val words = hotKeywords.ifEmpty { OfficialCatalogDefaults.HOT_SEARCH_TERMS }
                            words.forEach { word ->
                                AssistChip(
                                    onClick = {
                                        onQueryChange(word)
                                        onAddSearchTerm(word)
                                    },
                                    label = { Text(word) }
                                )
                            }
                        }
                    }
                }
            }
        } else if (searchState.isSearching && mergedResults.isEmpty()) {
            Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                CircularProgressIndicator()
            }
        } else if (mergedResults.isEmpty()) {
            Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                Text(
                    text = "没有找到与 \"$query\" 相关的短剧",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        } else {
            val chunkedResults = remember(mergedResults) { mergedResults.chunked(2) }
            LazyColumn(
                modifier = Modifier.fillMaxSize(),
                verticalArrangement = Arrangement.spacedBy(14.dp),
                contentPadding = PaddingValues(bottom = 24.dp)
            ) {
                items(
                    count = chunkedResults.size,
                    key = { idx -> chunkedResults[idx].first().id }
                ) { rowIdx ->
                    val pair = chunkedResults[rowIdx]
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(12.dp)
                    ) {
                        pair.forEach { drama ->
                            DramaPosterCard(
                                drama = drama,
                                onClick = {
                                    onAddSearchTerm(query.trim())
                                    onPlayDrama(drama)
                                },
                                modifier = Modifier.weight(1f)
                            )
                        }
                        if (pair.size == 1) {
                            Spacer(modifier = Modifier.weight(1f))
                        }
                    }
                }
            }
        }
    }
}
