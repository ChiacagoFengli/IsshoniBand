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

internal fun speedLabel(rate: Double): String = String.format(Locale.ROOT, "%.5f×", rate)

// 取消识别不替换任务，解码仍会跑完波形。再次识别才创建新任务。
private class Scan(detect: Boolean) {
    var detecting by mutableStateOf(detect)
    var building by mutableStateOf(false)
}

@Composable
internal fun BeatPreview(
    file: File, initial: Grid, saved: ScorePoint?, bookmarks: List<SongBookmark>,
    autoStart: Boolean, canEditTempo: Boolean = true, otherReference: Boolean = false, tempoOnly: Boolean = false,
    followCenti: Int? = null, scopeNote: String = "",
    onApply: (Grid, ScorePoint?) -> Unit, onDismiss: () -> Unit
) = key(file) {
    val context = LocalContext.current
    val cache = remember { com.isshoniband.v2.audio.waveformCache(context) }
    val audio = remember { PreviewAudio(LocalPrefs(context).audioOffsetMs) }
    val issue by audio.issue.collectAsState()
    val decoderFailed by audio.decodeFailed.collectAsState()
    val original = saved?.inGrid(initial) ?: ScorePoint()
    var bar by remember { mutableIntStateOf(original.bar) }
    var selectedBeat by remember { mutableIntStateOf(original.beat) }
    var reset by remember { mutableStateOf(false) }
    var grid by remember { mutableStateOf(initial.copy(anchorUs = original.fileUs, previewBeat = original.beatIn(initial))) }
    var other by remember { mutableStateOf(original.second?.point()) }
    var editingSecond by remember { mutableStateOf(false) }
    val point = ScorePoint(grid.anchorUs, bar, selectedBeat)
    fun combined(active: ScorePoint): ScorePoint {
        val opposite = other ?: return active
        val first = if (editingSecond) opposite else active
        val last = if (editingSecond) active else opposite
        return first.copy(second = SecondPoint(last.fileUs, last.bar, last.beat))
    }
    val pair = combined(point)
    val audition = grid.copy(previewRate = pair.timing(grid, followCenti).rate)
    val base = remember(audition) { previewPlan(audition) }
    var position by remember { mutableLongStateOf(base.positionUs) }
    var playing by remember { mutableStateOf(false) }
    var clicks by remember { mutableStateOf(true) }
    var duration by remember { mutableLongStateOf(0) }
    var failed by remember { mutableStateOf(false) }
    var ready by remember { mutableStateOf(false) }
    var measuredDuration by remember { mutableLongStateOf(0L) }
    var scan by remember { mutableStateOf<Scan?>(Scan(autoStart)) }
    var progress by remember { mutableIntStateOf(0) }
    var peaks by remember { mutableStateOf(FloatArray(0)) }
    var status by remember { mutableStateOf("") }
    var barHints by remember { mutableStateOf(emptyMap<Int, com.isshoniband.v2.analysis.BarHint>()) }
    var suggestion by remember { mutableStateOf<Grid?>(null) }
    var tempos by remember { mutableStateOf(emptyList<Int>()) }
    val detecting = scan?.detecting == true
    val correctionIssue = when {
        duration <= 0 -> null
        pair.fileUs >= duration || (pair.second?.fileUs ?: 0L) >= duration -> "拍点超出文件，请重新选择时间。"
        pair.second != null && pair.second.fileUs < 0 -> "请在文件内选第二点。"
        else -> pair.correctionError(grid)
    }

    fun park(us: Long) {
        playing = false
        position = us
        audio.seek(us)
    }
    fun edit(value: Grid) {
        // 拖动和手动选拍必须优先于未返回的自动结果。
        scan?.detecting = false
        barHints = emptyMap()
        if (suggestion != null || other != null || value.autoBpmCenti != grid.autoBpmCenti) tempos = emptyList()
        suggestion = null
        status = ""
        reset = false
        grid = value.copy(previewRate = 1.0)
        park(previewPlan(grid).positionUs)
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
    fun switchPoint() {
        val target = other ?: point.suggestLater(grid, duration)
        if (target == null) {
            status = "后面不足 ${grid.minCorrectionBeats} 拍，请把第一点放在更靠前的位置。"
            return
        }
        other = point
        editingSecond = !editingSecond
        locate(target)
    }
    fun play(us: Long) {
        if (issue != null || decoderFailed || !ready) return
        position = us
        val combinedPoint = combined(ScorePoint(grid.anchorUs, bar, selectedBeat))
        audio.play(previewPlan(grid.copy(previewRate = combinedPoint.timing(grid, followCenti).rate)), us)
        playing = true
    }
    fun changeBeats(count: Int) {
        val next = grid.withBeats(count)
        if (next.beatsPerBar == grid.beatsPerBar) return
        val resume = playing
        val cursor = if (resume) audio.position().coerceIn(0L, duration) else position
        fun remap(p: ScorePoint): ScorePoint = p.copy(savedBeatsPerBar = grid.beatsPerBar).inGrid(next)
        val selected = remap(point)
        bar = selected.bar
        selectedBeat = selected.beat
        other = other?.let { remap(it) }
        grid = next.copy(previewBeat = selected.beatIn(next))
        suggestion = suggestion?.copy(beatsPerBar = count, previewBeat = grid.previewBeat)
        if (resume) play(cursor)
    }
    fun auditionTempo(centi: Int) {
        val candidate = suggestion
        if (candidate == null && grid.autoBpmCenti == centi) return
        val cursor = when {
            candidate != null -> previewPlan(candidate).positionUs
            playing -> audio.position().coerceAtMost(duration)
            else -> position
        }
        grid = (candidate ?: grid).withAutoTempo(centi)
        suggestion = null
        status = ""
        reset = false
        if (playing || candidate != null) play(cursor) else park(cursor)
    }
    fun adjustTempo(next: Grid) {
        val centi = next.autoBpmCenti
        // 原有半倍/双倍按钮命中候选时复用同一试听路径，防止来回取整损失 0.01 BPM。
        val option = if (centi == null || suggestion != null) null else tempos.find { abs(it - centi) <= 1 }
        if (option != null) auditionTempo(option) else edit(next)
    }

    LaunchedEffect(issue, decoderFailed) {
        if ((issue != null || decoderFailed) && playing) park(audio.position())
    }
    LaunchedEffect(initial) {
        if (!canEditTempo && initial.copy(anchorUs = grid.anchorUs, previewBeat = point.beatIn(initial)) != grid) {
            park(position)
            changeBeats(initial.beatsPerBar)
            grid = initial.copy(anchorUs = grid.anchorUs, previewBeat = selectedBeat.coerceIn(1, initial.beatsPerBar))
            barHints = emptyMap()
            suggestion = null
            tempos = emptyList()
            status = "主机调整了编排，试听已跟随房间。"
        }
    }
    LaunchedEffect(audio) {
        try {
            audio.hold(file) { end ->
                ready = true
                duration = end.takeIf { it > 0 } ?: measuredDuration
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
        try {
            val guess = scanReference(file, cache, detect = { task.detecting }, building = { task.building = true },
                wave = { if (scan === task && it.size > peaks.size) peaks = it },
                progress = { if (scan === task) progress = it },
                measured = { size -> if (scan === task) {
                    measuredDuration = size
                    if (ready && duration == 0L) duration = size
                } })
            if (scan !== task) return@LaunchedEffect
            if (task.detecting) {
                if (guess != null && (guess.reliable || guess.confidence >= .32) &&
                    guess.beatUs >= -30_000_000L && (duration == 0L || guess.beatUs < duration)) {
                    val detected = grid.withAutoTempo(guess.bpmCenti)
                    val candidate = (if (canEditTempo) detected else grid).copy(anchorUs = guess.beatUs)
                    if (guess.reliable) edit(candidate) else suggestion = candidate
                    if (canEditTempo && other == null) barHints = guess.barHints
                    if (canEditTempo && guess.alternateBpmCenti != null) {
                        tempos = listOf(guess.bpmCenti, guess.alternateBpmCenti).sorted()
                    }
                    status = when {
                        !canEditTempo -> "识别约 ${detected.tempoLabel} BPM，试听按编排的 ${grid.tempoLabel} BPM。"
                        guess.reliable -> "已找到拍点。请试听并选好它在谱上的位置。"
                        else -> "有些段落拍点不稳，先听听候选拍点。"
                    }
                } else status = "没找到稳定拍点，原设置已保留。可以手动选拍，或换鼓轨再试。"
            }
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            if (scan !== task) return@LaunchedEffect
            status = if (task.detecting) "无法分析这条音轨，请检查文件或换一条音轨。" else "波形未能完整绘制。"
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
                BoxWithConstraints(Modifier.widthIn(max = 1040.dp).fillMaxSize().padding(horizontal = 12.dp)) {
                    val scale = LocalDensity.current.fontScale
                    val sizing = remember(maxWidth, maxHeight, scale) {
                        PreviewSizing(maxWidth.value, maxHeight.value, scale)
                    }
                    val controls: @Composable () -> Unit = {
                        PreviewControls(sizing, ready = duration > 0 && issue == null && !decoderFailed,
                            action = when {
                                playing -> "暂停"
                                position == base.positionUs || position >= duration -> "播放"
                                else -> "继续"
                            },
                            clicks = clicks, onToggleClicks = { clicks = it; audio.clicks(it) },
                            onPlay = {
                                if (playing) park(audio.position())
                                else play(if (position >= duration) base.positionUs else position)
                            },
                            onReplay = {
                                val at = grid.anchorUs
                                if (playing) play(at) else park(at)
                            })
                    }
                    Column(Modifier.fillMaxSize()) {
                        PreviewHeader(sizing, canApply = !detecting && duration > 0 && correctionIssue == null,
                            onDismiss = onDismiss, onApply = {
                                park(position)
                                val song = if (canEditTempo) grid.copy(anchorUs = 0L, previewBeat = 1, previewRate = 1.0) else initial
                                val updated = when {
                                    reset -> null
                                    saved != null && pair == original.copy(savedBeatsPerBar = null) &&
                                        grid.beatsPerBar == initial.beatsPerBar && (!grid.singleBeat || saved.savedBeatsPerBar != null) -> saved
                                    else -> pair.copy(savedBeatsPerBar = grid.beatsPerBar)
                                }
                                onApply(song, updated)
                            }, inline = if (sizing.inlineControls) controls else null)
                        if (!sizing.inlineControls && !sizing.split) controls()
                        BoxWithConstraints(Modifier.fillMaxWidth().weight(1f)) {
                            val dockHeight = sizing.dockHeight(maxHeight.value).dp
                            val meter: @Composable () -> Unit = {
                                if (decoderFailed) Notice("音轨解码中断，请重新打开试听定位。", error = true)
                                if (issue != null) {
                                    Notice("试听音频输出失败，请重试。", error = true)
                                    TextButton({ audio.retry() }, colors = textActionColors()) { Text("恢复试听输出") }
                                }
                                if (duration > 0) {
                                    PositionLabels(audition, position, duration, playing, bar)
                                    PreviewSlider(position.toFloat().coerceIn(0f, duration.toFloat()), {
                                        scan?.detecting = false
                                        park(it.roundToLong())
                                    }, modifier = Modifier.semantics { contentDescription = "全曲进度" },
                                        valueRange = 0f..duration.toFloat())
                                    BeatDock(audition, peaks, 0, position, duration, playing, dockHeight,
                                        onDragStart = { scan?.detecting = false }, onPick = ::anchor)
                                    AnchorControls(audition, duration, ::anchor) {
                                        anchor(if (playing) audio.position() else position)
                                    }
                                } else if (failed || (ready && scan == null)) {
                                    Notice("无法试听，请检查文件是否能在本机播放。", error = true)
                                } else {
                                    SupportingText("正在打开音轨…", Modifier.padding(vertical = 12.dp))
                                }
                            }
                            val tools: @Composable () -> Unit = {
                                if (scopeNote.isNotEmpty()) SupportingText(scopeNote)
                                if (followCenti != null && pair.second == null && audition.previewRate != 1.0)
                                    SupportingText("分轨跟随曲目 · " + speedLabel(audition.previewRate))
                                if (!canEditTempo) SupportingText("按主机的 BPM 和每小节拍数试听。")
                                if (otherReference && !tempoOnly) SupportingText("调整参考分轨的拍点，应用后才会更新。")
                                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                                    TempoInput(grid, canEditTempo && other == null && duration > 0,
                                        Modifier.weight(1f), onOpen = { scan?.detecting = false }) {
                                        edit(grid.withManualTempo(it))
                                    }
                                    TextButton(onClick = {
                                        if (detecting) {
                                            scan?.detecting = false
                                            status = "已取消识别"
                                        } else {
                                            park(position)
                                            progress = 0
                                            suggestion = null
                                            tempos = emptyList()
                                            barHints = emptyMap()
                                            status = ""
                                            scan = Scan(true)
                                        }
                                    }, enabled = other == null, colors = textActionColors()) {
                                        Text(if (detecting) "取消识别 $progress%" else "识别节拍")
                                    }
                                }
                                BeatsPerBarPicker(grid, canEditTempo) { changeBeats(it) }
                                if (detecting || scan?.building == true) {
                                    LinearProgressIndicator(progress = { progress / 100f }, modifier = Modifier.fillMaxWidth())
                                    if (!detecting) SupportingText("正在绘制波形 $progress%")
                                }
                                if (status.isNotEmpty()) SupportingText(status)
                                val hint = barHints[grid.beatsPerBar]
                                if (hint != null && other == null && hint.timeUs in 0L until duration &&
                                    (grid.anchorUs != hint.timeUs || grid.previewBeat != 1 || grid.autoBpmCenti != hint.bpmCenti)) {
                                    val head = grid.withAutoTempo(hint.bpmCenti).copy(anchorUs = hint.timeUs, previewBeat = 1)
                                    TextButton({
                                        selectedBeat = 1
                                        edit(head)
                                        play(previewPlan(head).positionUs)
                                        status = "正在试听建议首拍，点「应用」才会保存。"
                                    }, colors = textActionColors()) {
                                        Text("试听建议首拍 · ${head.tempoLabel} BPM · ${stamp(head.anchorUs)}")
                                    }
                                }
                                if (tempos.isNotEmpty() && canEditTempo && other == null) {
                                    SupportingText("两种速度都可能合拍，切换试听后点「应用」保存。")
                                    val options = tempos
                                    Choices(options.map { "${grid.withAutoTempo(it).tempoLabel} BPM" },
                                        if (suggestion == null) options.indexOf(grid.autoBpmCenti ?: -1) else -1,
                                        enabled = duration > 0) { index -> auditionTempo(options[index]) }
                                } else suggestion?.let { candidate ->
                                    TextButton({
                                        edit(candidate)
                                        play(previewPlan(candidate).positionUs)
                                        status = "正在试听候选拍点，点「应用」才会保存。"
                                    }, enabled = duration > 0, colors = textActionColors()) {
                                        Text(if (canEditTempo) "试听 ${candidate.tempoLabel} BPM" else "试听候选拍点")
                                    }
                                }
                                if (duration > 0) {
                                    if (other != null) SupportingText("按当前 BPM 对拍。移除第二点后可重新识别或调整速度。")
                                    if (canEditTempo && other == null) TempoButtons(grid, ::adjustTempo,
                                        onPress = { scan?.detecting = false }) {
                                        edit(grid.stepTempo(it))
                                    }
                                    HorizontalDivider(Modifier.padding(vertical = 8.dp), color = colors.outlineVariant)
                                    if (!tempoOnly) {
                                        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                                            Text("对应乐谱", style = MaterialTheme.typography.titleSmall, modifier = Modifier.weight(1f))
                                            Text(stamp(grid.anchorUs), color = colors.legible(colors.primary),
                                                style = MaterialTheme.typography.titleSmall)
                                        }
                                        ScoreCoordinatePanel(point, grid, duration,
                                            onEdit = { scan?.detecting = false; park(position) }, onChange = ::locate)
                                        if (other != null) {
                                            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically,
                                                horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                                Box(Modifier.weight(1f)) {
                                                    Choices(listOf("第一点", "第二点"), if (editingSecond) 1 else 0, enabled = !detecting) {
                                                        if ((it == 1) != editingSecond) switchPoint()
                                                    }
                                                }
                                                TextButton({
                                                    val first = if (editingSecond) other!! else point
                                                    other = null
                                                    editingSecond = false
                                                    locate(first)
                                                }, colors = textActionColors()) { Text("移除第二点") }
                                            }
                                            if (correctionIssue == null) {
                                                SupportingText("正在调第${if (editingSecond) "二" else "一"}点 · 本机 ${speedLabel(audition.previewRate)}")
                                            }
                                        }
                                        if (correctionIssue != null) Notice(correctionIssue, error = true)
                                        if (other == null) {
                                            PreviewPill("两点校正", ::switchPoint,
                                                Modifier.fillMaxWidth(), enabled = !detecting)
                                            SupportingText("越往后越偏？再对准后面的一拍，微调这份音视频的速度。")
                                        } else SupportingText("调整两处拍点后，仅本机音视频速度和音高会略变。")
                                    } else SupportingText("只应用 BPM 和每小节拍数，不改参考分轨的定位。")
                                    if (bookmarks.isNotEmpty()) {
                                        SupportingText("从书签取文件位置")
                                        Row(Modifier.horizontalScroll(rememberScrollState()),
                                            horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                            bookmarks.forEach { mark ->
                                                val at = mark.exactUs(initial)
                                                val us = original.timing(initial, followCenti).at(at.toDouble()).roundToLong()
                                                PreviewPill(mark.name.ifBlank { stamp(at) }, { anchor(us) },
                                                    enabled = us in 0L until duration)
                                            }
                                        }
                                    }
                                }
                                if (duration > 0 && !tempoOnly) TextButton({
                                    other = null
                                    editingSecond = false
                                    locate(ScorePoint())
                                    reset = true
                                    status = "已回到默认起点，点「应用」保存。"
                                }, colors = textActionColors()) { Text("恢复默认定位") }
                                Text(file.name, maxLines = 1, overflow = TextOverflow.Ellipsis,
                                    style = MaterialTheme.typography.bodySmall, color = colors.onSurfaceVariant)
                                SupportingText("仅本机试听。变速歌曲建议提前把节拍声混入音轨。")
                            }
                            val inner = Modifier.padding(bottom = 10.dp)
                            if (sizing.split) {
                                Row(Modifier.fillMaxSize(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                                    Column(Modifier.weight(sizing.leftFraction).fillMaxHeight()) {
                                        if (!sizing.inlineControls) controls()
                                        ScrollColumn(Modifier.fillMaxWidth().weight(1f), inner,
                                            outer = 8.dp, background = colors.surface) { meter() }
                                    }
                                    VerticalDivider(color = colors.outlineVariant)
                                    ScrollColumn(Modifier.weight(1f - sizing.leftFraction).fillMaxHeight(), inner,
                                        outer = 8.dp, background = colors.surface) { tools() }
                                }
                            } else {
                                ScrollColumn(Modifier.fillMaxSize(), inner, outer = 8.dp, background = colors.surface) {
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
private fun AnchorControls(grid: Grid, duration: Long, anchor: (Long) -> Unit, selectNow: () -> Unit) {
    val scale = LocalDensity.current.fontScale.coerceAtLeast(1f)
    BoxWithConstraints(Modifier.fillMaxWidth()) {
        val tiny = maxWidth < 242.dp * scale
        Column {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                TextButton({ anchor(grid.beatTimeUs(-1).roundToLong()) },
                    enabled = grid.anchorUs > -30_000_000L, colors = textActionColors()) { Text("前一拍") }
                Box(Modifier.weight(1f), contentAlignment = Alignment.Center) {
                    TextButton(selectNow, colors = textActionColors(), contentPadding = PaddingValues(2.dp)) {
                        Text(if (tiny) "选中" else "选中此刻", maxLines = 1)
                    }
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

@Composable
private fun PreviewControls(
    sizing: PreviewSizing, ready: Boolean, action: String,
    clicks: Boolean, onToggleClicks: (Boolean) -> Unit,
    onPlay: () -> Unit, onReplay: () -> Unit
) {
    val colors = MaterialTheme.colorScheme
    Row(if (sizing.inlineControls) Modifier else Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically) {
        val compact = sizing.compactControls
        val space = if (compact) 4.dp else 8.dp
        Button(
            elevation = null, onClick = onPlay, enabled = ready, border = buttonEdge(),
            contentPadding = PaddingValues(horizontal = if (compact) 8.dp else 16.dp)
        ) { Text(action, maxLines = 1) }
        Spacer(Modifier.width(space))
        if (compact) {
            IconButton(onClick = onReplay, enabled = ready) {
                Icon(Icons.Filled.Refresh, "回到首拍")
            }
        } else {
            PreviewPill("回到首拍", onReplay, enabled = ready)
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
}

@Composable
private fun PreviewHeader(
    sizing: PreviewSizing, canApply: Boolean, onDismiss: () -> Unit,
    onApply: () -> Unit, inline: (@Composable () -> Unit)?
) {
    val colors = MaterialTheme.colorScheme
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        IconButton(onClick = onDismiss) {
            Icon(Icons.AutoMirrored.Filled.ArrowBack, "返回")
        }
        Text("乐谱定位", Modifier.weight(1f),
            style = if (sizing.compactTitle) MaterialTheme.typography.titleSmall else MaterialTheme.typography.titleLarge,
            maxLines = 1, overflow = TextOverflow.Ellipsis)
        if (inline != null) {
            inline()
            Spacer(Modifier.width(20.dp))
        }
        Button(elevation = null, onClick = onApply, enabled = canApply, border = buttonEdge(),
            contentPadding = PaddingValues(horizontal = if (sizing.compactTitle) 10.dp else 18.dp)) {
            Text("应用", maxLines = 1)
        }
    }
    HorizontalDivider(Modifier.padding(top = 4.dp), color = colors.outlineVariant)
}

@Composable
private fun PreviewPill(
    label: String, onClick: () -> Unit, modifier: Modifier = Modifier, enabled: Boolean = true
) {
    val colors = MaterialTheme.colorScheme
    Button(
        elevation = null, onClick = onClick, enabled = enabled, modifier = modifier,
        contentPadding = PaddingValues(horizontal = 8.dp, vertical = 6.dp),
        colors = ButtonDefaults.buttonColors(
            containerColor = colors.surfaceVariant, contentColor = colors.legible(colors.primary, colors.surfaceVariant)
        )
    ) {
        Text(label, style = MaterialTheme.typography.labelMedium, maxLines = 1)
    }
}

@Composable
private fun TempoButtons(grid: Grid, edit: (Grid) -> Unit, onPress: () -> Unit, step: (Int) -> Unit) {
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
                TempoStep(-1, grid, Modifier.weight(1f), onPress = onPress, step = step)
                TempoStep(1, grid, Modifier.weight(1f), onPress = onPress, step = step)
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
private fun PositionLabels(grid: Grid, position: Long, duration: Long, playing: Boolean, bar: Int) {
    val colors = MaterialTheme.colorScheme
    val beat = grid.beatIndexAtOrBefore(position.toDouble())
    val now = when {
        !playing -> "当前位置"
        position < grid.anchorUs -> "定位前"
        grid.singleBeat -> "第 ${bar + beat} 拍"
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
                Text("全曲", style = MaterialTheme.typography.labelSmall, color = colors.onSurfaceVariant)
                Text(stamp(duration), style = style)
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
