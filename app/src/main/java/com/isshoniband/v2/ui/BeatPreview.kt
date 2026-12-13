package com.isshoniband.v2.ui

import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.background
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.isshoniband.v2.prefs.LocalPrefs
import com.isshoniband.v2.sync.*
import kotlinx.coroutines.*
import java.io.File
import java.util.Locale
import kotlin.math.*

internal fun stamp(us: Long): String {
    val ms = (abs(us) / 1000.0).roundToLong()
    return (if (us < 0) "−" else "") + String.format(
        Locale.ROOT, "%d:%02d.%03d", ms / 60000, ms / 1000 % 60, ms % 1000
    )
}

private enum class Scan { WAVE, BEATS }

@Composable
internal fun BeatPreview(
    file: File, initial: Grid, saved: ScorePoint?, bookmarks: List<SongBookmark>,
    autoStart: Boolean, canEditTempo: Boolean = true, otherReference: Boolean = false,
    onApply: (Grid, ScorePoint?) -> Unit, onDismiss: () -> Unit
) = key(file) {
    val context = LocalContext.current
    val audio = remember { PreviewAudio(LocalPrefs(context).audioOffsetMs) }
    val original = saved ?: ScorePoint()
    var bar by remember { mutableIntStateOf(original.bar) }
    var selectedBeat by remember { mutableIntStateOf(original.beat) }
    var reset by remember { mutableStateOf(false) }
    var grid by remember { mutableStateOf(initial.copy(anchorUs = original.fileUs, previewBeat = original.beatIn(initial))) }
    val point = ScorePoint(grid.anchorUs, bar, selectedBeat)
    val base = remember(grid) { previewPlan(grid) }
    var position by remember { mutableLongStateOf(base.positionUs) }
    var playing by remember { mutableStateOf(false) }
    var clicks by remember { mutableStateOf(true) }
    var duration by remember { mutableLongStateOf(0) }
    var failed by remember { mutableStateOf(false) }
    var scan by remember { mutableStateOf<Scan?>(if (autoStart) Scan.BEATS else Scan.WAVE) }
    var progress by remember { mutableIntStateOf(0) }
    var peaks by remember { mutableStateOf(FloatArray(0)) }
    var status by remember { mutableStateOf("") }
    var suggestion by remember { mutableStateOf<Grid?>(null) }
    val detecting = scan == Scan.BEATS

    fun park(us: Long) {
        playing = false
        position = us
        audio.seek(us)
    }
    fun edit(value: Grid) {
        // 拖动和手动选拍必须优先于未返回的自动结果。
        if (scan == Scan.BEATS) scan = null
        suggestion = null
        status = ""
        reset = false
        grid = value
        park(previewPlan(value).positionUs)
    }
    fun anchor(us: Long) {
        if (duration <= 0) return
        edit(grid.copy(anchorUs = us.coerceIn(-30_000_000L, duration - 1)))
    }
    fun locate(next: ScorePoint) {
        bar = next.bar
        selectedBeat = next.beat
        edit(grid.copy(anchorUs = next.fileUs, previewBeat = next.beatIn(grid)))
    }
    fun play(us: Long) {
        position = us
        audio.play(previewPlan(grid), us)
        playing = true
    }

    LaunchedEffect(initial) {
        if (!canEditTempo && initial.copy(anchorUs = grid.anchorUs, previewBeat = point.beatIn(initial)) != grid) {
            park(position)
            grid = initial.copy(anchorUs = grid.anchorUs, previewBeat = point.beatIn(initial))
            suggestion = null
            status = "主机调整了歌曲设置，试听已跟随房间。"
        }
    }
    LaunchedEffect(audio) {
        try {
            audio.hold(file) { end ->
                duration = end
                failed = end <= 0
                audio.seek(position)
            }
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            failed = true
        }
    }
    val owner = LocalLifecycleOwner.current
    DisposableEffect(owner, audio) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_PAUSE && playing) park(audio.position())
        }
        owner.lifecycle.addObserver(observer)
        onDispose {
            owner.lifecycle.removeObserver(observer)
            audio.seek(0)
        }
    }
    LaunchedEffect(playing) {
        while (playing) {
            position = audio.position()
            if (position >= duration) park(duration)
            delay(32)
        }
    }

    LaunchedEffect(scan) {
        val task = scan ?: return@LaunchedEffect
        progress = 0
        suggestion = null
        status = ""
        try {
            val result = scanReference(file, task == Scan.BEATS) { progress = it }
            if (scan != task) return@LaunchedEffect
            peaks = result.peaks
            if (task == Scan.BEATS) {
                val guess = result.estimate
                if (guess != null && (guess.reliable || guess.confidence >= .32) &&
                    guess.beatUs >= -30_000_000L && (duration == 0L || guess.beatUs < duration)) {
                    val detected = grid.withAutoTempo(guess.bpmCenti)
                    val candidate = (if (canEditTempo) detected else grid).copy(anchorUs = guess.beatUs)
                    if (guess.reliable) edit(candidate) else suggestion = candidate
                    status = when {
                        !canEditTempo -> "识别约 ${detected.tempoLabel} BPM，试听按主机的 ${grid.tempoLabel} BPM。"
                        guess.reliable -> "已找到拍点。请试听并选好它在谱上的位置。"
                        else -> "有些段落拍点不稳，先听听候选拍点。"
                    }
                } else status = "没找到稳定拍点，原设置已保留。可以手动选拍，或换鼓轨再试。"
            }
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            status = "无法分析这条音轨，请检查文件或换一条音轨。"
        }
        scan = null
    }

    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false)
    ) {
        ScreenAwake(playing)
        val colors = MaterialTheme.colorScheme
        Surface(Modifier.fillMaxSize(), color = colors.surface) {
            Box(Modifier.fillMaxSize().windowInsetsPadding(WindowInsets.safeDrawing),
                contentAlignment = Alignment.TopCenter) {
                BoxWithConstraints(Modifier.widthIn(max = 1040.dp).fillMaxSize()
                    .padding(horizontal = 14.dp, vertical = 4.dp)) {
                    val scale = LocalDensity.current.fontScale
                    val sizing = remember(maxWidth, maxHeight, scale) {
                        PreviewSizing(maxWidth.value, maxHeight.value, scale)
                    }
                    Column(Modifier.fillMaxSize()) {
                        PreviewHeader(
                            sizing, ready = duration > 0,
                            canApply = !detecting && duration > 0 && grid.anchorUs < duration,
                            action = when {
                                playing -> "暂停"
                                position == base.positionUs || position >= duration -> "试听"
                                else -> "继续"
                            },
                            clicks = clicks, onToggleClicks = { clicks = it; audio.clicks(it) },
                            onPlay = {
                                if (playing) park(audio.position())
                                else play(if (position >= duration) base.positionUs else position)
                            },
                            onReplay = { play(base.positionUs) }, onDismiss = onDismiss,
                            onApply = {
                                park(position)
                                val song = if (canEditTempo) grid.copy(anchorUs = 0L, previewBeat = 1) else initial
                                onApply(song, point.takeUnless { reset })
                            }
                        )
                        BoxWithConstraints(Modifier.fillMaxWidth().weight(1f)) {
                            val dockHeight = sizing.dockHeight(maxHeight.value).dp
                            val meter: @Composable () -> Unit = {
                                if (duration > 0) {
                                    PositionLabels(grid, position, playing, bar)
                                    BeatDock(grid, peaks, 0, position, duration, playing, dockHeight, ::anchor)
                                    SupportingText("对应乐谱 · 点数字可直接输入", Modifier.padding(top = 6.dp, bottom = 6.dp))
                                    ScoreCoordinatePanel(point, grid, duration, onEdit = { park(position) }, onChange = ::locate)
                                    AnchorControls(grid, duration, ::anchor)
                                } else if (failed) {
                                    Notice("无法试听，请检查文件是否能在本机播放。", error = true)
                                } else {
                                    SupportingText("正在打开音轨…", Modifier.padding(vertical = 12.dp))
                                }
                            }
                            val tools: @Composable () -> Unit = {
                                if (!canEditTempo) SupportingText("速度跟随主机，定位只改本机分轨。")
                                if (otherReference) SupportingText("定位保存到这条参考音轨，房间只采用它的速度。")
                                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                                    Text("${grid.tempoLabel} BPM", Modifier.weight(1f),
                                        style = MaterialTheme.typography.titleMedium)
                                    TextButton(onClick = {
                                        if (detecting) {
                                            scan = null
                                            status = "已取消识别"
                                        } else {
                                            park(position)
                                            scan = Scan.BEATS
                                        }
                                    }, colors = textActionColors()) {
                                        Text(if (detecting) "取消识别 $progress%" else "识别节拍")
                                    }
                                }
                                if (scan != null) {
                                    LinearProgressIndicator(progress = { progress / 100f }, modifier = Modifier.fillMaxWidth())
                                    if (scan == Scan.WAVE) SupportingText("正在绘制波形 $progress%")
                                }
                                if (status.isNotEmpty()) SupportingText(status)
                                suggestion?.let { candidate ->
                                    TextButton({
                                        edit(candidate)
                                        play(previewPlan(candidate).positionUs)
                                        status = "正在试听候选拍点，点「应用」才会保存。"
                                    }, enabled = duration > 0, colors = textActionColors()) {
                                        Text(if (canEditTempo) "试听 ${candidate.tempoLabel} BPM" else "试听候选拍点")
                                    }
                                }
                                if (duration > 0) {
                                    if (canEditTempo) TempoButtons(grid, ::edit)
                                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                                        SupportingText("全曲 · ${stamp(duration)}", Modifier.weight(1f))
                                        TextButton({ anchor(if (playing) audio.position() else position) },
                                            colors = textActionColors()) { Text("选中此刻") }
                                    }
                                    PreviewSlider(
                                        position.toFloat().coerceIn(0f, duration.toFloat()), { park(it.roundToLong()) },
                                        modifier = Modifier.semantics { contentDescription = "全曲进度" },
                                        valueRange = 0f..duration.toFloat()
                                    )
                                    if (bookmarks.isNotEmpty()) {
                                        SupportingText("从书签取文件位置")
                                        Row(Modifier.horizontalScroll(rememberScrollState()),
                                            horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                            bookmarks.forEach { mark ->
                                                val at = mark.exactUs(initial)
                                                val us = at + original.offsetUs(initial)
                                                PreviewPill(mark.name.ifBlank { stamp(at) }, { anchor(us) },
                                                    enabled = us in 0L until duration)
                                            }
                                        }
                                    }
                                }
                                if (duration > 0) TextButton({
                                    locate(ScorePoint())
                                    reset = true
                                    status = "已回到默认起点，点「应用」保存。"
                                }, colors = textActionColors()) { Text("恢复默认定位") }
                                Text(file.name, maxLines = 1, overflow = TextOverflow.Ellipsis,
                                    style = MaterialTheme.typography.bodySmall, color = colors.onSurfaceVariant)
                                SupportingText("仅本机试听。变速歌曲建议提前把节拍声混入音轨。")
                            }
                            val inner = Modifier.padding(horizontal = 4.dp).padding(bottom = 10.dp)
                            if (sizing.split) {
                                Row(Modifier.fillMaxSize(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                                    ScrollColumn(Modifier.weight(1.08f).fillMaxHeight(), inner,
                                        background = colors.surface) { meter() }
                                    VerticalDivider(color = colors.outlineVariant)
                                    ScrollColumn(Modifier.weight(1f).fillMaxHeight(), inner,
                                        background = colors.surface) { tools() }
                                }
                            } else {
                                ScrollColumn(Modifier.fillMaxSize(), inner, background = colors.surface) {
                                    meter()
                                    HorizontalDivider(Modifier.padding(vertical = 4.dp), color = colors.outlineVariant)
                                    tools()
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
private fun AnchorControls(grid: Grid, duration: Long, anchor: (Long) -> Unit) {
    val scale = LocalDensity.current.fontScale.coerceAtLeast(1f)
    BoxWithConstraints(Modifier.fillMaxWidth()) {
        val showHint = maxWidth >= 236.dp * scale
        val tiny = maxWidth < 218.dp * scale
        Column {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                TextButton({ anchor(grid.beatTimeUs(-1).roundToLong()) },
                    enabled = grid.anchorUs > -30_000_000L, colors = textActionColors()) { Text("前一拍") }
                Box(Modifier.weight(1f), contentAlignment = Alignment.Center) {
                    if (showHint) SupportingText("滑动竖线选拍")
                }
                TextButton({ anchor(grid.beatTimeUs(1).roundToLong()) },
                    enabled = grid.beatTimeUs(1) < duration, colors = textActionColors()) { Text("后一拍") }
            }
            var origin by remember { mutableStateOf<Long?>(null) }
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                PreviewPill(if (tiny) "−1" else "−1 ms", { anchor(grid.anchorUs - 1000) },
                    Modifier.semantics { contentDescription = "拍点提前 1 毫秒" },
                    enabled = grid.anchorUs > -30_000_000L)
                PreviewSlider(
                    value = (grid.anchorUs - (origin ?: grid.anchorUs)) / 1000f,
                    onValueChange = { delta ->
                        val start = origin ?: grid.anchorUs
                        origin = start
                        anchor(start + delta.roundToLong() * 1000)
                    },
                    modifier = Modifier.weight(1f).semantics { contentDescription = "拍点微调，单位毫秒" },
                    valueRange = -200f..200f, onValueChangeFinished = { origin = null }
                )
                PreviewPill(if (tiny) "+1" else "+1 ms", { anchor(grid.anchorUs + 1000) },
                    Modifier.semantics { contentDescription = "拍点推后 1 毫秒" },
                    enabled = grid.anchorUs < duration - 1)
            }
        }
    }
}

/** 播放控制在安全区内独立测量，滚动正文永远只分到剩余高度。 */
@Composable
private fun PreviewHeader(
    sizing: PreviewSizing, ready: Boolean, canApply: Boolean, action: String,
    clicks: Boolean, onToggleClicks: (Boolean) -> Unit,
    onPlay: () -> Unit, onReplay: () -> Unit, onDismiss: () -> Unit, onApply: () -> Unit
) {
    val colors = MaterialTheme.colorScheme
    val controls: @Composable RowScope.() -> Unit = {
        val compact = sizing.compactControls
        val space = if (compact) 4.dp else 8.dp
        Button(
            onClick = onPlay, enabled = ready, border = buttonEdge(),
            contentPadding = PaddingValues(horizontal = if (compact) 8.dp else 16.dp)
        ) { Text(action, maxLines = 1) }
        Spacer(Modifier.width(space))
        if (compact) {
            IconButton(onClick = onReplay, enabled = ready) {
                Icon(Icons.Filled.Refresh, "重听")
            }
        } else {
            PreviewPill("重听", onReplay, enabled = ready)
        }
        Spacer(if (sizing.inlineControls) Modifier.width(16.dp) else Modifier.weight(1f))
        Row(
            Modifier.heightIn(min = 48.dp)
                .toggleable(value = clicks, role = Role.Switch, onValueChange = onToggleClicks)
                .semantics { contentDescription = "节拍器" },
            verticalAlignment = Alignment.CenterVertically
        ) {
            if (compact) BandIcon(Symbol.Metronome, Modifier.size(19.dp))
            else Text("节拍器", style = MaterialTheme.typography.labelMedium, maxLines = 1)
            Spacer(Modifier.width(space))
            Switch(checked = clicks, onCheckedChange = null,
                colors = SwitchDefaults.colors(
                    checkedBorderColor = if (colors.needsEdge(colors.primary)) colors.outline else colors.primary
                ))
        }
    }
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        IconButton(onClick = onDismiss) {
            Icon(Icons.AutoMirrored.Filled.ArrowBack, "返回")
        }
        Text("乐谱定位", Modifier.weight(1f),
            style = if (sizing.compactTitle) MaterialTheme.typography.titleSmall else MaterialTheme.typography.titleLarge,
            maxLines = 1, overflow = TextOverflow.Ellipsis)
        if (sizing.inlineControls) {
            controls()
            Spacer(Modifier.width(20.dp))
        }
        Button(onClick = onApply, enabled = canApply, border = buttonEdge(),
            contentPadding = PaddingValues(horizontal = if (sizing.compactTitle) 10.dp else 18.dp)) {
            Text("应用", maxLines = 1)
        }
    }
    if (!sizing.inlineControls) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, content = controls)
    }
    HorizontalDivider(Modifier.padding(top = 4.dp), color = colors.outlineVariant)
}

@Composable
private fun PreviewPill(
    label: String, onClick: () -> Unit, modifier: Modifier = Modifier, enabled: Boolean = true
) {
    val colors = MaterialTheme.colorScheme
    Button(
        onClick = onClick, enabled = enabled, modifier = modifier,
        contentPadding = PaddingValues(horizontal = 8.dp, vertical = 6.dp),
        colors = ButtonDefaults.buttonColors(
            containerColor = colors.surfaceVariant, contentColor = colors.legible(colors.primary, colors.surfaceVariant)
        )
    ) {
        Text(label, style = MaterialTheme.typography.labelMedium, maxLines = 1)
    }
}

@Composable
private fun TempoButtons(grid: Grid, edit: (Grid) -> Unit) {
    val centi = (grid.effectiveBpm * 100).roundToInt()
    fun scale(target: Int) = edit(if (grid.autoBpmCenti != null)
        grid.withAutoTempo(target) else grid.withManualTempo((target / 100.0).roundToInt()))
    BoxWithConstraints(Modifier.fillMaxWidth()) {
        val single = maxWidth >= 264.dp * LocalDensity.current.fontScale.coerceAtLeast(1f)
        val pair: @Composable RowScope.(Boolean) -> Unit = { multiply ->
            if (multiply) {
                PreviewPill("半倍", { scale((centi + 1) / 2) }, Modifier.weight(1f),
                    centi >= RoomBpmRange.first * 200)
                PreviewPill("双倍", { scale(centi * 2) }, Modifier.weight(1f),
                    centi <= RoomBpmRange.last * 50)
            } else {
                PreviewPill("− BPM", { edit(grid.stepTempo(-1)) }, Modifier.weight(1f),
                    grid.effectiveBpm > RoomBpmRange.first)
                PreviewPill("+ BPM", { edit(grid.stepTempo(1)) }, Modifier.weight(1f),
                    grid.effectiveBpm < RoomBpmRange.last)
            }
        }
        val gap = Arrangement.spacedBy(6.dp)
        Column {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = gap) {
                pair(true)
                if (single) pair(false)
            }
            if (!single) Row(Modifier.fillMaxWidth(), horizontalArrangement = gap) { pair(false) }
        }
    }
}

@Composable
private fun PositionLabels(grid: Grid, position: Long, playing: Boolean, bar: Int) {
    val colors = MaterialTheme.colorScheme
    val beat = grid.beatIndexAtOrBefore(position.toDouble())
    val now = when {
        !playing -> "当前位置"
        position < grid.anchorUs -> "定位前"
        else -> "第 ${bar + (beat + grid.previewBeat - 1) / grid.beatsPerBar.coerceAtLeast(1)} 小节 · 第 ${grid.posInBar(beat) + 1} 拍"
    }
    BoxWithConstraints(Modifier.fillMaxWidth().padding(top = 8.dp, bottom = 4.dp)) {
        val small = maxWidth < 248.dp * LocalDensity.current.fontScale.coerceAtLeast(1f)
        val style = if (small) MaterialTheme.typography.labelMedium else MaterialTheme.typography.titleMedium
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            Column(Modifier.weight(1f)) {
                Text(now, style = MaterialTheme.typography.labelSmall, color = colors.onSurfaceVariant,
                    maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text(stamp(position), style = style)
            }
            Column(Modifier.weight(1f), horizontalAlignment = Alignment.End) {
                Text("所选拍点", style = MaterialTheme.typography.labelSmall, color = colors.onSurfaceVariant)
                Text(stamp(grid.anchorUs), style = style, color = colors.legible(colors.primary))
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun PreviewSlider(
    value: Float, onValueChange: (Float) -> Unit, modifier: Modifier = Modifier,
    valueRange: ClosedFloatingPointRange<Float>, onValueChangeFinished: (() -> Unit)? = null
) {
    val colors = MaterialTheme.colorScheme
    val fraction = ((value - valueRange.start) / (valueRange.endInclusive - valueRange.start)).coerceIn(0f, 1f)
    Slider(value, onValueChange, modifier.fillMaxWidth(), valueRange = valueRange,
        onValueChangeFinished = onValueChangeFinished,
        thumb = {
            Box(Modifier.size(16.dp).background(colors.primary, CircleShape).colorEdge(colors.primary, CircleShape))
        },
        track = {
            Canvas(Modifier.fillMaxWidth().height(8.dp)) {
                val start = Offset(0f, center.y)
                drawLine(colors.onSurface.copy(alpha = .2f), start, Offset(size.width, center.y), 4.dp.toPx(), StrokeCap.Round)
                drawLine(colors.primary, start, Offset(size.width * fraction, center.y), 4.dp.toPx(), StrokeCap.Round)
            }
        })
}
