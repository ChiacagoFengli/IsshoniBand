package com.isshoniband.v2.ui

import android.graphics.BitmapFactory
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.rememberTransformableState
import androidx.compose.foundation.gestures.transformable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import kotlinx.serialization.decodeFromString
import kotlinx.serialization.json.Json

@Composable
internal fun HelpManual(onClose: () -> Unit) {
    val assets = LocalContext.current.assets
    val topics = remember(assets) {
        assets.open("help/topics.json").bufferedReader().use { Json.decodeFromString<List<HelpTopic>>(it.readText()) }
    }
    val directory = remember(topics) { topics.associateBy { it.id } }
    var query by rememberSaveable { mutableStateOf("") }
    var group by rememberSaveable { mutableStateOf("") }
    var history by rememberSaveable { mutableStateOf(listOf<String>()) }
    val list = rememberLazyListState()
    val resultsList = key(query, group) { rememberLazyListState() }
    val groups = remember(topics) { topics.groupBy { it.group } }
    val focus = LocalFocusManager.current
    val topic = directory[history.lastOrNull()]
    val back: () -> Unit = {
        when {
            history.isNotEmpty() -> history = history.dropLast(1)
            query.isNotEmpty() -> { query = ""; focus.clearFocus() }
            group.isNotEmpty() -> group = ""
            else -> onClose()
        }
    }
    val show: (String) -> Unit = { id ->
        focus.clearFocus()
        history = (history + id).takeLast(32)
    }
    SheetFrame("使用说明", back, closeLabel = "返回") {
        BackHandler(enabled = history.isNotEmpty() || query.isNotEmpty() || group.isNotEmpty(), onBack = back)
        if (topic != null) {
            key(topic.id) { HelpArticle(topic, directory, show) }
        } else {
            OutlinedTextField(query, { query = it.take(100) }, modifier = Modifier.fillMaxWidth(),
                label = { Text("搜功能或问题") }, placeholder = { Text("例如，视频慢一拍") },
                singleLine = true, trailingIcon = if (query.isNotEmpty()) ({
                    TextButton(onClick = { query = "" }) { Text("清空") }
                }) else null)
            val results = remember(query, group) {
                if (query.isNotBlank()) topics.searchHelp(query) else groups[group].orEmpty()
            }
            if (group.isBlank() && query.isBlank()) {
                LazyColumn(state = list, modifier = Modifier.weight(1f), contentPadding = PaddingValues(vertical = 12.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    item {
                        Panel {
                            SettingRow("第一次和队友排练", Symbol.People, value = "快速入门") { show("start") }
                            PanelDivider()
                            SettingRow("第一次用 GP 乐谱", Symbol.Library, value = "看图操作") { show("gp") }
                        }
                    }
                    items(groups.keys.toList(), key = { it }) { name ->
                        val section = groups.getValue(name)
                        Panel { SettingRow(name, detail = section.take(3).joinToString(" · ") { it.title },
                            value = "${section.size} 篇") { group = name } }
                    }
                }
            } else {
                SectionLabel(if (query.isBlank()) group else "搜索结果 · ${results.size}")
                if (results.isEmpty()) EmptyState(Symbol.Library, "没有找到", "试试按钮名，或换成「没声音」「第二遍」")
                key(group, query) {
                    LazyColumn(Modifier.weight(1f), state = resultsList, verticalArrangement = Arrangement.spacedBy(8.dp),
                        contentPadding = PaddingValues(bottom = 22.dp)) {
                        items(results, key = { it.id }) { row ->
                            Panel { SettingRow(row.title, detail = row.entry, onClick = { show(row.id) }) }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun HelpArticle(topic: HelpTopic, directory: Map<String, HelpTopic>, show: (String) -> Unit) {
    val colors = MaterialTheme.colorScheme
    val assets = LocalContext.current.assets
    var zoom by remember { mutableStateOf(false) }
    val labels = remember(topic.art) { guidePoints(topic.art) }
    val picture = remember(topic.art) {
        assets.open("help/" + topic.art + ".webp").use { BitmapFactory.decodeStream(it).asImageBitmap() }
    }
    LazyColumn(Modifier.fillMaxSize(), verticalArrangement = Arrangement.spacedBy(12.dp),
        contentPadding = PaddingValues(top = 6.dp, bottom = 30.dp)) {
        item {
            Text(topic.group, color = colors.primary, style = MaterialTheme.typography.labelLarge)
            Text(topic.title, style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold)
            Spacer(Modifier.height(6.dp))
            Text(topic.entry, style = MaterialTheme.typography.bodyMedium, color = colors.onSurfaceVariant)
        }
        item {
            BoxWithConstraints(Modifier.fillMaxWidth()) {
                val figure: @Composable (Modifier) -> Unit = { modifier ->
                    Panel(modifier.clip(MaterialTheme.shapes.large).clickable(
                        role = Role.Button, onClickLabel = "放大图示", onClick = { zoom = true }), inset = 10.dp) {
                        HelpImage(picture, topic.caption, labels, Modifier.fillMaxWidth().heightIn(max = 320.dp)
                            .clip(RoundedCornerShape(10.dp)))
                        Spacer(Modifier.height(8.dp))
                        Text(guideLegend(labels), style = MaterialTheme.typography.labelMedium,
                            color = colors.legible(colors.primary))
                        Spacer(Modifier.height(5.dp))
                        SupportingText(topic.caption)
                        Text("点图放大", color = colors.legible(colors.primary), style = MaterialTheme.typography.labelMedium)
                    }
                }
                val steps: @Composable (Modifier) -> Unit = { modifier ->
                    Column(modifier, verticalArrangement = Arrangement.spacedBy(12.dp)) {
                        topic.steps.forEachIndexed { i, step ->
                            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                                Box(Modifier.size(26.dp).background(colors.primary, CircleShape), contentAlignment = Alignment.Center) {
                                    Text((i + 1).toString(), color = inkFor(colors.primary), style = MaterialTheme.typography.labelLarge)
                                }
                                Text(step, modifier = Modifier.weight(1f), style = MaterialTheme.typography.bodyLarge)
                            }
                        }
                    }
                }
                if (maxWidth >= 580.dp) {
                    Row(horizontalArrangement = Arrangement.spacedBy(18.dp)) {
                        figure(Modifier.weight(.94f))
                        steps(Modifier.weight(1.06f))
                    }
                } else Column(verticalArrangement = Arrangement.spacedBy(16.dp)) {
                    figure(Modifier.fillMaxWidth())
                    steps(Modifier.fillMaxWidth())
                }
            }
        }
        if (topic.id in listOf("gpanchor", "gprepeat", "resume")) item {
            if (topic.id == "resume") StartIllustration() else RepeatIllustration()
        }
        item { Panel(inset = 15.dp) { Text(topic.tip, style = MaterialTheme.typography.bodyMedium) } }
        item { SectionLabel("相关功能") }
        items(topic.related) { id ->
            Panel { SettingRow(directory.getValue(id).title, value = "查看", onClick = { show(id) }) }
        }
    }
    if (zoom) Dialog(onDismissRequest = { zoom = false }, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        var scale by remember { mutableFloatStateOf(1f) }
        var offset by remember { mutableStateOf(Offset.Zero) }
        Column(Modifier.fillMaxSize().background(Color.Black).safeDrawingPadding()) {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                TextButton(onClick = { zoom = false }) { Text("返回", color = Color.White) }
                Text("双指缩放", color = Color.White)
                TextButton(onClick = { scale = 1f; offset = Offset.Zero }) { Text("还原", color = Color.White) }
            }
            BoxWithConstraints(Modifier.weight(1f).fillMaxWidth().clipToBounds()) {
                val w = constraints.maxWidth
                val h = constraints.maxHeight
                val state = rememberTransformableState { z, delta, _ ->
                    scale = (scale * z).coerceIn(1f, 6f)
                    val x = (scale - 1) * w / 2f
                    val y = (scale - 1) * h / 2f
                    offset = Offset((offset.x + delta.x).coerceIn(-x, x), (offset.y + delta.y).coerceIn(-y, y))
                }
                HelpImage(picture, topic.caption, labels, Modifier.fillMaxSize().transformable(state)
                    .graphicsLayer { scaleX = scale; scaleY = scale; translationX = offset.x; translationY = offset.y })
            }
            Text(guideLegend(labels), Modifier.padding(12.dp), color = Color.White, style = MaterialTheme.typography.bodyMedium)
        }
    }
}
