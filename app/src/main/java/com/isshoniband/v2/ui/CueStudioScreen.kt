package com.isshoniband.v2.ui

import android.widget.Toast
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.isshoniband.v2.audio.waveformCache
import com.isshoniband.v2.rehearsal.CueEdit
import com.isshoniband.v2.rehearsal.CueStudio
import com.isshoniband.v2.sync.*
import kotlinx.coroutines.*
import kotlin.math.roundToLong

@Composable
internal fun CueStudioScreen(studio: CueStudio, state: SessionState, roomPlaying: Boolean, close: () -> Unit) {
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val ctx = LocalContext.current
    DisposableEffect(studio) {
        studio.enter()
        onDispose { studio.close() }
    }
    DisposableEffect(lifecycle, studio) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_STOP) studio.background()
        }
        lifecycle.addObserver(observer)
        onDispose { lifecycle.removeObserver(observer) }
    }
    fun back() {
        if (studio.capture != null) { studio.finishRecording(); return }
        if (studio.edit?.dirty == true) Toast.makeText(ctx, "已保留草稿，离开本次练习或房间后清除", Toast.LENGTH_SHORT).show()
        close()
    }
    Dialog(onDismissRequest = ::back,
        properties = DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false)) {
        ScreenAwake(studio.playing || studio.capture != null)
        val colors = MaterialTheme.colorScheme
        Surface(Modifier.fillMaxSize(), color = colors.background) {
            Box(Modifier.fillMaxSize().windowInsetsPadding(WindowInsets.safeDrawing), contentAlignment = Alignment.TopCenter) {
                val scale = LocalDensity.current.fontScale.coerceAtLeast(1f)
                val importAudio = rememberVoiceImport(studio)
                val scope = rememberCoroutineScope()
                val feed = rememberLazyListState()
                val controlsPx = with(LocalDensity.current) { (170.dp * scale).roundToPx() }
                val playerScroll = rememberScrollState()
                val sideFeed = rememberLazyListState()
                val issue = studio.issue
                LaunchedEffect(issue) {
                    if (issue.isNotBlank()) {
                        Toast.makeText(ctx, issue, Toast.LENGTH_LONG).show()
                        studio.issue = ""
                    }
                }
                Column(Modifier.widthIn(max = 1080.dp).fillMaxSize().padding(horizontal = 12.dp)) {
                    Row(Modifier.fillMaxWidth().height(maxOf(56.dp, 52.dp * scale)),
                        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        Text("音频提示工作区", style = MaterialTheme.typography.titleMedium,
                            modifier = Modifier.weight(1f), maxLines = 2, overflow = TextOverflow.Ellipsis)
                        if (!state.personal && roomPlaying) {
                            // 顶栏占位不变，主机开排也不能把手指下的录音键挤走。
                            Surface(shape = CircleShape, color = colors.inverseSurface.copy(alpha = .85f),
                                contentColor = colors.inverseOnSurface,
                                modifier = Modifier.widthIn(max = 200.dp).clip(CircleShape)
                                    .clickable(enabled = studio.capture == null, onClick = ::back)) {
                                Column(Modifier.padding(horizontal = 14.dp, vertical = 4.dp),
                                    horizontalAlignment = Alignment.CenterHorizontally) {
                                    Text("房间正在播放", style = MaterialTheme.typography.labelSmall, maxLines = 1)
                                    Text("返回排练 ›", style = MaterialTheme.typography.labelLarge, maxLines = 1)
                                }
                            }
                        } else {
                            ActionPill(::back, enabled = studio.capture == null) {
                                Text(if (state.personal) "返回练习" else "返回排练")
                            }
                        }
                    }
                    val ctrl = studio.ctrl
                    val rows = remember(ctrl.cueLanes, studio.grid) { ctrl.cueLanes.rows(studio.grid) }
                    var manage by remember { mutableStateOf(false) }
                    var timeline by remember { mutableStateOf(false) }
                    val labels = remember(rows, studio.grid) { VisibleLabels(emptyList(), rows, studio.grid) }
                    fun choose(row: CueRow, withPlayer: Boolean) {
                        if (!studio.select(CueEdit(row.cue, row))) return
                        if (withPlayer) {
                            // 从长列表选中后，让录音和试听按钮可见。只切换时间轴不会移动视口。
                            val info = feed.layoutInfo
                            val player = info.visibleItemsInfo.firstOrNull { it.key == "player" }
                            if (player == null || player.offset + player.size < info.viewportStartOffset + controlsPx) {
                                scope.launch {
                                    if (player == null) feed.scrollToItem(0)
                                    val updated = feed.layoutInfo
                                    val height = updated.visibleItemsInfo.firstOrNull { it.key == "player" }?.size ?: 0
                                    feed.scrollToItem(0, (height - updated.viewportEndOffset).coerceAtLeast(0))
                                }
                            }
                        } else if (playerScroll.maxValue in 1 until Int.MAX_VALUE) {
                            scope.launch { playerScroll.animateScrollTo(playerScroll.maxValue) }
                        }
                    }
                    val list: @Composable (Modifier, Boolean) -> Unit = { mod, withPlayer ->
                        val pick: (CueRow) -> Unit = { row -> choose(row, withPlayer) }
                        ScrollList(mod, state = if (withPlayer) feed else sideFeed,
                            outer = ScrollGutter, contentPadding = PaddingValues(bottom = 24.dp)) {
                            if (withPlayer) item(key = "player") { StudioPlayer(studio, rows, importAudio) }
                            item(key = "heading") {
                                Row(Modifier.fillMaxWidth().padding(vertical = 6.dp),
                                    verticalAlignment = Alignment.CenterVertically) {
                                    Text("音轨标签 · " + rows.size, Modifier.weight(1f), style = MaterialTheme.typography.titleSmall)
                                    ActionPill({ timeline = !timeline }, enabled = studio.available) {
                                        Text(if (timeline) "列表" else "时间轴")
                                    }
                                    ActionPill({ studio.pause(); manage = true }, enabled = studio.available) { Text("管理") }
                                }
                            }
                            if (timeline) item(key = "ruler") {
                                Panel(inset = 10.dp) {
                                    LabelTimeline(labels.all, studio.grid, studio.end,
                                        edit = { labels.local[it.id]?.let(pick) }, cueAnchors = labels.anchors,
                                        canEdit = { studio.available })
                                }
                            } else if (rows.isEmpty()) item(key = "empty") {
                                Panel(inset = 12.dp) { SupportingText("保存后的音轨标签会出现在这里。") }
                            } else items(rows, key = { "cue:" + it.key }) { row ->
                                Panel(Modifier.padding(bottom = 4.dp), inset = 6.dp) {
                                    LocalLabelRow(row, studio.grid, studio.available,
                                        selected = studio.edit?.original?.key == row.key,
                                        edit = { location ->
                                            if (studio.select(CueEdit(row.cue, row))) studio.openEditor(location)
                                        }, delete = {
                                            if (studio.select(CueEdit(row.cue, row))) {
                                                studio.wholeLabelOnly = true
                                                studio.deleting = studio.edit
                                            }
                                        }) { pick(row) }
                                }
                            }
                        }
                    }
                    BoxWithConstraints(Modifier.weight(1f).fillMaxWidth()) {
                        val split = maxWidth >= 640.dp * scale
                        if (split) {
                            Row(Modifier.fillMaxSize(), horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                                ScrollColumn(Modifier.weight(1.1f).fillMaxHeight(), Modifier.padding(bottom = 24.dp),
                                    outer = ScrollGutter, scroll = playerScroll) { StudioPlayer(studio, rows, importAudio) }
                                list(Modifier.weight(1f).fillMaxHeight(), false)
                            }
                        } else list(Modifier.fillMaxSize(), true)
                    }
                    StudioLabelDialogs(studio, state, close)
                    if (manage) StudioTracks(studio, state, roomPlaying) { manage = false }
                }
            }
        }
    }
}

@Composable
private fun StudioPlayer(studio: CueStudio, rows: List<CueRow>, importAudio: () -> Unit) {
    val ctrl = studio.ctrl
    val colors = MaterialTheme.colorScheme
    val issue by ctrl.player.outputIssue.collectAsState()
    val at = remember(studio) { mutableLongStateOf(studio.position()) }
    LaunchedEffect(studio.monitor) {
        do {
            at.longValue = studio.position()
            if (!studio.playing) break
            delay(33)
        } while (isActive)
    }
    Panel(inset = 12.dp) {
        Text(ctrl.fileName.ifBlank { "节拍器" }, style = MaterialTheme.typography.titleSmall,
            maxLines = 1, overflow = TextOverflow.Ellipsis)
        val grid = studio.grid
        val click = when {
            !grid.active || ctrl.metroMuted || ctrl.metroVolume == 0 -> "节拍声关闭"
            ctrl.countOnly || grid.countOnly -> "仅预备拍"
            else -> "全程拍声"
        }
        val backing = if (!ctrl.loaded) "" else if (ctrl.trackMuted || ctrl.musicVolume == 0) " · 伴奏关闭" else " · 伴奏开启"
        Text("仅本机 · " + click + backing, style = MaterialTheme.typography.bodySmall,
            color = colors.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
        if (issue != null) ActionPill(ctrl.player::retryOutput) { Text("本机声音输出失败，点此重试") }
        StudioWave(studio, at, rows)
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp),
            verticalAlignment = Alignment.CenterVertically) {
            ActionPill({ studio.pause(0L) }, Modifier.weight(1f).heightIn(min = 48.dp), studio.available) {
                Text("回到开头")
            }
            Button(onClick = studio::toggle, modifier = Modifier.weight(1f).heightIn(min = 48.dp),
                enabled = studio.available && !studio.auditioning, elevation = null, border = buttonEdge()) {
                Text(when {
                    studio.playing -> "暂停"
                    at.longValue <= 0 || at.longValue >= studio.limit -> "播放"
                    else -> "继续"
                })
            }
        }
        BoxWithConstraints(Modifier.fillMaxWidth()) {
            val single = grid.singleBeat
            val full = maxWidth >= (if (single) 4 else 6).dp * 42f
            val count = (if (single) 2 else 4) + (if (full) 2 else 0)
            val width = minOf(54.dp, maxWidth / count)
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceEvenly) {
                for (forward in listOf(false, true)) StepGroup(grid, forward, studio::step, colors.onSurface,
                    width, studio.available, scope = "仅本机", includeFour = full)
            }
        }
        StudioRecording(studio, importAudio)
    }
}

@Composable
private fun StudioWave(studio: CueStudio, position: LongState, rows: List<CueRow>) {
    val ctx = LocalContext.current
    var peaks by remember(studio.file) { mutableStateOf(FloatArray(0)) }
    LaunchedEffect(studio.file) {
        val file = studio.file ?: return@LaunchedEffect
        try {
            scanReference(file, waveformCache(ctx), { false }, { peaks = it }, {}, {}, {})
        } catch (e: CancellationException) { throw e }
        catch (_: Exception) { /* 无音频的视频或无法解码时依旧可用纯拍刻度定位。 */ }
    }
    val grid = studio.grid
    val now = position.longValue
    val end = if (studio.end > 0) studio.end else remember(studio, rows) {
        maxOf(grid.relativeBeats(0, 64.0 * grid.beatsPerBar), rows.lastOrNull()?.cue?.anchor(grid) ?: 0L,
            studio.position()).coerceIn(1L, studio.limit)
    }
    val span = if (studio.end > 0) end else maxOf(end, ((now.coerceAtLeast(0) / end) + 1) * end).coerceAtMost(studio.limit)
    val colors = MaterialTheme.colorScheme
    val anchors = remember(rows, span) { rows.map { progressOnFile(it.cue.anchor(grid), span) } }
    val current = progressOnFile(now, span)
    val selected = studio.edit?.cue?.time(grid)
    Row(Modifier.fillMaxWidth().padding(top = 10.dp), horizontalArrangement = Arrangement.SpaceBetween) {
        Text(if (now < 0) "预备 " + fmtTime(now.toDouble()) else bookmarkTime(now / 1000L),
            color = colors.legible(colors.primary), style = MaterialTheme.typography.labelLarge,
            maxLines = 1, overflow = TextOverflow.Ellipsis)
        Text(if (now < 0) "" else scoreLabel(grid, now), style = MaterialTheme.typography.labelMedium,
            color = colors.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
    BoxWithConstraints(Modifier.fillMaxWidth().padding(vertical = 4.dp)) {
        val n = (maxWidth.value / 3).toInt().coerceAtLeast(1)
        val wave = remember(peaks, n, span, studio.timing) {
            studioWave(peaks, n, span, studio.timing)
        }
        Canvas(Modifier.fillMaxWidth().height(52.dp)) {
            val y = size.height / 2
            for (index in wave.indices) {
                val x = (index + .5f) * size.width / n
                val half = maxOf(1.dp.toPx(), wave[index] * y)
                drawLine(if (x <= current * size.width) colors.legible(colors.primary) else colors.outlineVariant,
                    Offset(x, y - half), Offset(x, y + half), 1.6.dp.toPx())
            }
            for (p in anchors) drawCircle(colors.legible(colors.secondary), 2.5.dp.toPx(), Offset(p * size.width, 3.dp.toPx()))
            if (selected != null && selected in 0..span) {
                val x = progressOnFile(selected, span) * size.width
                drawLine(colors.legible(colors.secondary), Offset(x, 0f), Offset(x, size.height), 2.dp.toPx())
            }
            val x = current * size.width
            drawLine(colors.onSurface, Offset(x, 0f), Offset(x, size.height), 2.dp.toPx())
        }
    }
    Slider(value = current, onValueChange = { studio.pause((it.toDouble() * span).roundToLong()) },
        enabled = studio.available, modifier = Modifier.fillMaxWidth().semantics { contentDescription = "本机播放位置" })
}

/** 按分轨定位换算每一列。迟进、提前和变速都不能按原文件百分比直接画。 */
internal fun studioWave(peaks: FloatArray, columns: Int, duration: Long, timing: TrackTiming): FloatArray {
    if (columns <= 0 || duration <= 0) return FloatArray(0)
    val width = duration.toDouble() / columns
    return FloatArray(columns) { i ->
        val from = kotlin.math.floor(timing.at(i * width) / PEAK_US).toInt().coerceIn(0, peaks.size)
        val to = kotlin.math.ceil(timing.at((i + 1) * width) / PEAK_US).toInt().coerceIn(from, peaks.size)
        var peak = 0f
        for (j in from until to) peak = maxOf(peak, peaks[j])
        kotlin.math.sqrt(peak.coerceIn(0f, 1f))
    }
}
