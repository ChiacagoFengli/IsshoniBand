package com.isshoniband.v2.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Delete
import androidx.compose.material3.Icon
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
import com.isshoniband.v2.sync.Grid
import com.isshoniband.v2.sync.scoreTimeUs
import com.isshoniband.v2.sync.BookmarkNameLimit
import com.isshoniband.v2.sync.BookmarkArchiveLimitMs
import com.isshoniband.v2.sync.insideSong
import kotlin.math.roundToLong
import com.isshoniband.v2.sync.Session

private val TimeSaver = listSaver<BookmarkTimeInput, String>(
    save = { listOf(it.minutes, it.seconds, it.millis) },
    restore = { BookmarkTimeInput(it[0], it[1], it[2]) }
)

@Composable
internal fun BookmarkEditor(
    draft: BookmarkDraft, grid: Grid, roomEndUs: Long,
    localSave: ((com.isshoniband.v2.sync.SongBookmark?) -> Unit)? = null,
    onDismiss: () -> Unit
) {
    val mark = draft.mark
    var name by rememberSaveable(mark.id) { mutableStateOf(mark.name) }
    var time by rememberSaveable(mark.id, stateSaver = TimeSaver) {
        mutableStateOf(BookmarkTimeInput.from(mark.positionMs))
    }
    var deleting by remember(mark.id) { mutableStateOf(false) }
    var musical by rememberSaveable(mark.id) { mutableStateOf(mark.followsGrid) }
    val meter = grid.beatsPerBar.coerceAtLeast(1)
    val initialK = ((mark.positionMs * 1000.0 - grid.anchorUs) / grid.beatUs).roundToLong().coerceAtLeast(0L)
    var barText by rememberSaveable(mark.id) { mutableStateOf((mark.bar?.toLong() ?: (initialK / meter + 1)).toString()) }
    var beatText by rememberSaveable(mark.id) { mutableStateOf((mark.beat ?: (initialK % meter).toInt() + 1).toString()) }
    val bar = barText.toIntOrNull()?.takeIf { it in 1..1_000_000 }
    val originalBeat = musical && mark.followsGrid && bar == mark.bar && beatText.toIntOrNull() == mark.beat
    val beat = beatText.toIntOrNull()?.takeIf { it in 1..meter || originalBeat }
    val rawMs = time.toMillisOrNull()
    val micros = if (musical && bar != null && beat != null)
        if (localSave == null) mark.copy(bar = bar, beat = beat).exactUs(grid)
        else grid.anchorUs + grid.scoreTimeUs((bar - 1L) * meter + beat.coerceAtMost(meter) - 1)
    else if (!musical) rawMs?.let { it * 1000L } else null
    val unchanged = originalBeat || (!musical && !mark.followsGrid && rawMs == mark.positionMs)
    val exceeds = micros != null && !micros.insideSong(roomEndUs)
    val position = micros?.takeIf { (unchanged || !exceeds) && it / 1000L <= BookmarkArchiveLimitMs }?.div(1000L)
    val longName = name.trim().length > BookmarkNameLimit
    val focus = LocalFocusManager.current
    val colors = MaterialTheme.colorScheme
    SettingsSheet(
        title = "编辑书签", onDismiss = onDismiss, canSave = position != null && !longName,
        onSave = {
            position?.let { ms ->
                if (localSave == null) Session.editBookmark(draft, name, ms, bar.takeIf { musical }, beat.takeIf { musical })
                else localSave(mark.copy(name = name.trim(), positionMs = ms,
                    bar = bar.takeIf { musical }, beat = beat.takeIf { musical }))
                onDismiss()
            }
        }
    ) {
        SheetColumns(
            first = {
                SectionLabel("标记位置")
                Choices(listOf("按时间", if (grid.singleBeat) "按拍数" else "按小节"), if (musical) 1 else 0) { index ->
                    focus.clearFocus()
                    if (index == 0 && musical && position != null) time = BookmarkTimeInput.from(position)
                    if (index == 1 && !musical && position != null) {
                        val k = ((position * 1000.0 - grid.anchorUs) / grid.beatUs).roundToLong().coerceAtLeast(0L)
                        barText = (k / meter + 1).toString()
                        beatText = (k % meter + 1).toString()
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
                    if (originalBeat && mark.beat!! > meter) SupportingText("当前按第 $meter 拍定位，保留原来的第 ${mark.beat} 拍。")
                    if (position != null) SupportingText("${bookmarkTime(position)} · 跟随速度和每小节拍数")
                    else Text(when {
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
                            exceeds -> if (localSave == null) "超出全队分轨范围" else "超出本机视频范围"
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
                    SupportingText("改速度或每小节拍数时，时间保持不变。", Modifier.padding(top = 8.dp))
                }
                Spacer(Modifier.height(12.dp))
            },
            second = {
                if (exceeds && unchanged) SupportingText("超出当前时长，可保留原位置改名。")
                SectionLabel("段落名")
                Panel(inset = 14.dp) {
                    OutlinedTextField(
                        value = name, onValueChange = { name = it }, colors = fieldColors(), isError = longName,
                        modifier = Modifier.fillMaxWidth().semantics { contentDescription = "段落名，选填" },
                        singleLine = true, placeholder = { Text("留空时只显示时间") },
                        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
                        keyboardActions = KeyboardActions(onDone = { focus.clearFocus() })
                    )
                    if (longName) Text("段落名最多 ${BookmarkNameLimit} 字", color = colors.error)
                }
                Spacer(Modifier.height(8.dp))
                TextButton(onClick = { focus.clearFocus(); deleting = true }) {
                    Icon(Icons.Outlined.Delete, null, tint = colors.error)
                    Text("删除书签", color = colors.error, modifier = Modifier.padding(start = 6.dp))
                }
            }
        )
    }
    if (deleting) {
        ConfirmDeletion("书签", mark.name.ifBlank { bookmarkTime(mark.positionMs) }, onDismiss = { deleting = false }) {
            if (localSave == null) Session.deleteBookmark(draft) else localSave(null)
            onDismiss()
        }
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
