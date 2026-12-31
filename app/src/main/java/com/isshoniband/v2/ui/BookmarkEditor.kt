package com.isshoniband.v2.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.heightIn
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.ui.text.style.TextOverflow
import com.isshoniband.v2.sync.*
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.listSaver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.isshoniband.v2.sync.BookmarkDraft
import com.isshoniband.v2.sync.SongBookmark
import com.isshoniband.v2.sync.Grid
import com.isshoniband.v2.sync.issue
import com.isshoniband.v2.sync.withArrangement
import kotlin.math.roundToInt
import com.isshoniband.v2.sync.scoreTimeUs
import com.isshoniband.v2.sync.BookmarkNameLimit
import com.isshoniband.v2.sync.BookmarkArchiveLimitMs
import com.isshoniband.v2.sync.insideSong
import kotlin.math.roundToLong

private val TimeSaver = listSaver<BookmarkTimeInput, String>(
    save = { listOf(it.minutes, it.seconds, it.millis) },
    restore = { BookmarkTimeInput(it[0], it[1], it[2]) }
)

@Composable
internal fun BookmarkEditor(
    request: LabelRequest, grid: Grid, roomEndUs: Long,
    source: Cue? = null, allowSong: Boolean = true, scoreOnly: Boolean = false,
    trackName: String = "", trackEndUs: Long = roomEndUs, inStudio: Boolean = false,
    draftOnly: Boolean = false, hasVoice: Boolean = source?.audio?.isNotEmpty() == true,
    save: (LabelChange) -> Boolean, onDismiss: () -> Unit
) {
    val draft = request.draft
    val mark = draft.mark
    val initial = if (hasVoice) LabelFunction.AUDIO else source?.function ?: mark.function
    var personal by rememberSaveable(mark.id) { mutableStateOf(source != null) }
    var function by rememberSaveable(mark.id) { mutableStateOf(initial) }
    var name by rememberSaveable(mark.id) { mutableStateOf(mark.name) }
    var time by rememberSaveable(mark.id, stateSaver = TimeSaver) {
        mutableStateOf(BookmarkTimeInput.from(mark.positionMs))
    }
    var musical by rememberSaveable(mark.id) { mutableStateOf(mark.followsGrid) }
    var change by rememberSaveable(mark.id) { mutableStateOf(mark.meterChange ?: 3) }
    var once by rememberSaveable(mark.id) { mutableStateOf(mark.oneBar) }
    var target by rememberSaveable(mark.id) {
        mutableStateOf(mark.tempoChange?.let { (it / 100.0).toString().removeSuffix(".0") } ?: grid.tempoLabel)
    }
    var ramp by rememberSaveable(mark.id) { mutableStateOf(mark.rampBeats.toString()) }
    var text by rememberSaveable(mark.id) { mutableStateOf(source?.text.orEmpty()) }
    var duration by rememberSaveable(mark.id) { mutableStateOf((source?.captionLength ?: 2).toString()) }
    var beats by rememberSaveable(mark.id) { mutableStateOf(source?.captionBeats == true) }
    var offset by rememberSaveable(mark.id) { mutableStateOf((source?.offsetMs ?: 0).toString()) }
    val caption = function == LabelFunction.TEXT
    val audio = function == LabelFunction.AUDIO
    val meterActive = function == LabelFunction.METER
    val tempoActive = function == LabelFunction.TEMPO
    val structure = meterActive || tempoActive
    val centi = target.toDoubleOrNull()?.takeIf { it in 30.0..325.0 }?.let { (it * 100).roundToInt() }
    val optionsValid = !tempoActive || (centi != null && ramp.toIntOrNull() in 0..4096 && target.substringAfter('.', "").length <= 2)
    val extraValid = (!caption || text.isNotBlank() && duration.toIntOrNull() in CaptionLengthRange) &&
        (!personal || offset.toIntOrNull() in -60000..60000)
    val initialK = grid.fractionalBeat(mark.positionMs * 1000.0).roundToLong().coerceAtLeast(0L)
    var barText by rememberSaveable(mark.id) { mutableStateOf((mark.bar?.toLong() ?: grid.barOf(initialK)).toString()) }
    var beatText by rememberSaveable(mark.id) { mutableStateOf((mark.beat ?: grid.posInBar(initialK) + 1).toString()) }
    val bar = barText.toIntOrNull()?.takeIf { it in 1..1_000_000 }
    val meter = grid.countAt(grid.firstOf((bar ?: 1).toLong()))
    val originalBeat = musical && mark.followsGrid && bar == mark.bar && beatText.toIntOrNull() == mark.beat
    val beat = beatText.toIntOrNull()?.takeIf { it in 1..meter || originalBeat }
    val rawMs = time.toMillisOrNull()
    val sourceAnchor = source?.anchor(grid)
    val phaseOffset = if (sourceAnchor != null && mark.followsGrid)
        ((sourceAnchor - mark.exactUs(grid)) / 1000.0).roundToInt() else 0
    var shiftText by rememberSaveable(mark.id) { mutableStateOf((mark.offsetMs + phaseOffset).toString()) }
    val canShift = musical && !structure && !personal
    val shift = if (canShift) shiftText.toIntOrNull()?.takeIf { it in -60000..60000 } else 0
    val micros = if (musical && bar != null && beat != null)
        if (personal && originalBeat && sourceAnchor != null) sourceAnchor
        else if (!scoreOnly) mark.copy(bar = bar, beat = beat, offsetMs = 0).exactUs(grid) + (shift ?: 0) * 1000L
        else grid.anchorUs + grid.scoreTimeUs(grid.firstOf(bar.toLong()) + beat.coerceAtMost(meter) - 1) + (shift ?: 0) * 1000L
    else if (!musical) rawMs?.let { it * 1000L } else null
    val moving = !draft.creating && (source != null) != personal
    val unchanged = !moving && ((originalBeat && shift == mark.offsetMs) ||
        (!musical && !mark.followsGrid && rawMs == mark.positionMs))
    val exceeds = micros != null && !micros.insideSong(if (personal) trackEndUs else roomEndUs)
    val position = micros?.takeIf { shift != null && it >= 0 && (unchanged || !exceeds) && it / 1000L <= BookmarkArchiveLimitMs }?.div(1000L)
    val candidate = mark.copy(offsetMs = shift ?: 0, name = name.trim(), positionMs = position ?: mark.positionMs,
        bar = bar.takeIf { musical }, beat = beat.takeIf { musical },
        meterChange = change.takeIf { meterActive }, oneBar = meterActive && once,
        tempoChange = centi.takeIf { tempoActive }, rampBeats = if (!tempoActive) 0 else ramp.toIntOrNull() ?: 0)
    val problem = remember(grid, candidate, personal, position) {
        if (personal || scoreOnly || position == null) null else {
            val others = if (source != null) grid.changes else grid.changes.filterNot { it.id == mark.id }
            val event = candidate.uniqueAgainst(others.map { it.id })
            event.issue(grid.withArrangement(others + event))
        }
    }
    val longName = name.trim().length > BookmarkNameLimit
    val focus = LocalFocusManager.current
    val colors = MaterialTheme.colorScheme
    val canSave = extraValid && position != null && !longName && optionsValid && (personal || allowSong)
    val legacyCombined = mark.meterChange != null && mark.tempoChange != null ||
        hasVoice && !source?.text.isNullOrBlank()
    val recordNext = audio && !hasVoice
    val warning = buildList {
        if (moving) add(if (personal) "标签将移到本机音轨，全队将看不到原曲目标签。"
            else "名称和位置将加入全队曲目，原音轨标签会移除。")
        if (legacyCombined) add("旧标签包含两种功能，保存后只保留本页选中的功能。")
        else if (function != initial) when (initial) {
            LabelFunction.AUDIO -> add("将移除这段提示音频。")
            LabelFunction.TEXT -> add("将移除原文字提示。")
            LabelFunction.METER -> add("将移除原变拍设置。")
            LabelFunction.TEMPO -> add("将移除原变速设置。")
            else -> Unit
        }
    }.joinToString("\n")
    var confirm by remember(mark.id) { mutableStateOf<Boolean?>(null) }
    fun finish(open: Boolean) {
        if (!canSave) return
        val cue = if (!personal) null else {
            val base = source ?: Cue(candidate)
            val point = base.withLabelEdits(candidate, if (caption) text else "", offset.toIntOrNull() ?: 0)
            when {
                caption -> point.withoutRecording().copy(captionLength = duration.toInt(), captionBeats = beats)
                audio -> point.withoutCaption()
                else -> point.withoutCaption().withoutRecording()
            }
        }
        if (save(LabelChange(candidate, cue, audio, open))) onDismiss()
    }
    fun submit(open: Boolean) {
        focus.clearFocus()
        if (warning.isEmpty()) finish(open) else confirm = open
    }
    SheetFrame(title = when {
        scoreOnly -> if (draft.creating) "新建书签" else "编辑书签"
        draft.creating && !draftOnly -> "新建标签"
        else -> "编辑标签"
    }, onDismiss = onDismiss, canSave = canSave, saveLabel = if (draftOnly) "应用" else "保存",
        onSave = { submit(recordNext) }) {
        LabelPages(request.positionFirst, attributes = {
            if (!scoreOnly) {
                SectionLabel("标签归属")
                if (allowSong) Choices(listOf("曲目标签", "音轨标签"), if (personal) 1 else 0) { index ->
                    focus.clearFocus()
                    if (personal != (index == 1)) {
                        personal = index == 1
                        function = if (personal == (source != null)) initial else LabelFunction.PLAIN
                    }
                } else Text("音轨标签 · 仅本机", style = MaterialTheme.typography.titleSmall)
                if (personal && trackName.isNotBlank()) Text("保存到 · " + trackName,
                    modifier = Modifier.padding(top = 6.dp), style = MaterialTheme.typography.bodySmall,
                    color = colors.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
            SectionLabel(if (scoreOnly) "书签名称" else "标签名称")
            Panel(inset = 12.dp) {
                OutlinedTextField(name, { name = it }, colors = fieldColors(), isError = longName,
                    modifier = Modifier.fillMaxWidth().semantics { contentDescription = "名称，选填" },
                    singleLine = true, placeholder = { Text("选填，例如副歌") },
                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
                    keyboardActions = KeyboardActions(onDone = { focus.clearFocus() }))
                if (longName) Text("名称最多 $BookmarkNameLimit 字", color = colors.error)
            }
            if (!scoreOnly) {
                LabelFunctionChoice(personal, function) { focus.clearFocus(); function = it }
                if (function != LabelFunction.PLAIN) {
                    Spacer(Modifier.height(8.dp))
                    Panel(inset = 12.dp) {
                        when (function) {
                            LabelFunction.METER -> MeterOptions(change, once, { change = it }, { once = it })
                            LabelFunction.TEMPO -> TempoOptions(target, ramp, { target = it }, { ramp = it })
                            LabelFunction.TEXT -> {
                                OutlinedTextField(text, { text = it.take(256) }, label = { Text("提示文字") },
                                    modifier = Modifier.fillMaxWidth(), maxLines = 4, colors = fieldColors())
                                Spacer(Modifier.height(10.dp))
                                Text("显示时长", style = MaterialTheme.typography.titleSmall)
                                CaptionDuration(duration, beats, { duration = it }, { beats = it })
                            }
                            LabelFunction.AUDIO -> {
                                if (hasVoice) {
                                    val mode = if (source?.take != null) "录音随编排变速" else "导入语音按原速播放"
                                    SupportingText(mode)
                                    Spacer(Modifier.height(8.dp))
                                    if (!inStudio) ActionPill({ submit(true) }, enabled = canSave,
                                        modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)) { Text("保存并进入工作区试听或重录") }
                                    ActionPill({ function = LabelFunction.PLAIN }, danger = true,
                                        modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)) { Text("仅移除语音") }
                                } else {
                                    SupportingText(if (inStudio) "保存后选中这条标签，按住录音或导入语音。"
                                        else "保存后进入音频提示工作区，按住录音或导入语音。")
                                    ActionPill({ submit(true) }, enabled = canSave,
                                        modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)) { Text("保存并去录音") }
                                }
                            }
                            LabelFunction.PLAIN -> Unit
                        }
                    }
                }
                if (!optionsValid) Text("请输入 30 至 325 BPM（最多两位小数）及 0 至 4096 拍渐变", color = colors.error)
            }
            if (position == null) Text("请在「定位」页检查标记位置", color = colors.error)
            if (exceeds && unchanged) SupportingText("超出当前时长，可保留原位置改名。")
            if (problem != null) Text(problem + if (structure) " · 可先保存，修复后再播放" else " · 暂不可跳转", color = colors.error)
        }, position = {
                SectionLabel("标记位置")
                Choices(listOf("按时间", if (grid.singleBeat) "按拍数" else "按小节"), if (musical) 1 else 0) { index ->
                    focus.clearFocus()
                    if (index == 0 && musical && position != null) time = BookmarkTimeInput.from(position)
                    if (index == 1 && !musical && position != null) {
                        val k = grid.fractionalBeat(position * 1000.0).roundToLong().coerceAtLeast(0L)
                        barText = grid.barOf(k).toString()
                        beatText = (grid.posInBar(k) + 1).toString()
                    }
                    musical = index == 1
                }
                Spacer(Modifier.height(8.dp))
                if (musical) Panel(inset = 14.dp) {
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        TimePart(if (grid.singleBeat) "第几拍" else "第几小节", barText, 6, Modifier.weight(1f),
                            last = grid.singleBeat) { barText = it; if (grid.singleBeat) beatText = "1" }
                        if (!grid.singleBeat) TimePart("第几拍", beatText, 2, Modifier.weight(1f), last = true) { beatText = it }
                    }
                    Spacer(Modifier.height(8.dp))
                    if (canShift) {
                        OffsetInput(shiftText) { shiftText = it }
                    } else if (structure && shiftText.toIntOrNull() != 0) {
                        SupportingText("编排标签使用整拍，保存时清除偏移")
                    }
                    if (originalBeat && mark.beat!! > meter) SupportingText("本小节只有 $meter 拍，保留原来的第 ${mark.beat} 拍。")
                    if (position != null) SupportingText("${bookmarkTime(position)} · 跟随速度和每小节拍数")
                    else Text(when {
                        shift == null -> "偏移请输入 −60000 至 60000 毫秒"
                        bar == null -> if (grid.singleBeat) "拍数从 1 开始" else "小节从 1 开始"
                        beat == null -> "拍数请填 1 到 $meter"
                        else -> "这个拍点在歌曲范围之外"
                    }, style = MaterialTheme.typography.bodySmall, color = colors.error)
                } else Panel(inset = 14.dp) {
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        TimePart("分", time.minutes, 12, Modifier.weight(1f)) { time = time.copy(minutes = it) }
                        TimePart("秒", time.seconds, 2, Modifier.weight(1f)) { time = time.copy(seconds = it) }
                        TimePart("毫秒", time.millis, 3, Modifier.weight(1.25f), last = true) {
                            time = time.copy(millis = it)
                        }
                    }
                    if (position == null) {
                        val message = when {
                            time.minutes.isEmpty() || time.seconds.isEmpty() || time.millis.isEmpty() -> "请填完整时间"
                            (time.seconds.toIntOrNull() ?: 60) > 59 -> "秒数应在 0 到 59 之间"
                            exceeds -> if (!scoreOnly && !personal) "超出全队分轨范围" else "超出本机文件范围"
                            else -> "时间不能超过 24 小时"
                        }
                        Text(message, color = colors.error, style = MaterialTheme.typography.bodySmall,
                            modifier = Modifier.padding(top = 8.dp))
                    }
                    Spacer(Modifier.height(10.dp))
                    StepButtons(listOf(1000, 100, 10), rawMs != null, "毫秒", durationLabels = true) {
                        focus.clearFocus()
                        time = time.shifted(it)
                    }
                    if (position != null) SupportingText(scoreLabel(grid, position * 1000L) + " · 时间固定", Modifier.padding(top = 8.dp))
                }
                if (personal) {
                    SectionLabel("提示偏移")
                    Panel(inset = 12.dp) { OffsetInput(offset) { offset = it } }
                }
                if (problem != null) Text(problem, color = colors.error)
                if (longName || !optionsValid || caption && (text.isBlank() || duration.toIntOrNull() !in CaptionLengthRange))
                    Text("请在「属性」页检查标签内容", color = colors.error)
        })
    }
    confirm?.let { open ->
        AlertDialog(onDismissRequest = { confirm = null }, title = { Text("确认修改标签？") },
            text = { Text(warning) },
            dismissButton = { TextButton(onClick = { confirm = null }) { Text("取消") } },
            confirmButton = { TextButton(onClick = { confirm = null; finish(open) }) {
                Text(if (draftOnly) "应用" else "保存", color = colors.error)
            } })
    }
}

@Composable
internal fun TimePart(
    label: String, value: String, length: Int, modifier: Modifier, last: Boolean = false,
    onChange: (String) -> Unit
) {
    val colors = MaterialTheme.colorScheme
    val shape = MaterialTheme.shapes.small
    val focus = LocalFocusManager.current
    val ink = colors.legible(colors.secondary, colors.surfaceVariant)
    var focused by remember { mutableStateOf(false) }
    var selection by remember { mutableStateOf(TextRange.Zero) }
    LaunchedEffect(focused) {
        if (focused) selection = TextRange(0, value.length)
    }
    Column(modifier, horizontalAlignment = Alignment.CenterHorizontally) {
        Text(label, color = colors.onSurfaceVariant, style = MaterialTheme.typography.labelMedium)
        Spacer(Modifier.height(6.dp))
        BasicTextField(
            value = TextFieldValue(value, selection),
            onValueChange = { next ->
                if (next.text.length <= length && next.text.all { it in '0'..'9' }) {
                    selection = next.selection
                    onChange(next.text)
                }
            },
            modifier = Modifier.fillMaxWidth().background(colors.surfaceVariant, shape)
                .then(if (focused) Modifier.border(1.5.dp, ink, shape) else Modifier)
                .onFocusChanged { focused = it.isFocused }
                .semantics { contentDescription = label }
                .padding(horizontal = 4.dp, vertical = 12.dp),
            textStyle = MaterialTheme.typography.titleMedium.copy(
                textAlign = TextAlign.Center, color = colors.onSurface
            ),
            cursorBrush = SolidColor(ink),
            singleLine = true,
            keyboardOptions = KeyboardOptions(
                keyboardType = KeyboardType.Number, imeAction = if (last) ImeAction.Done else ImeAction.Next
            ),
            keyboardActions = KeyboardActions(onDone = { focus.clearFocus() })
        )
    }
}
