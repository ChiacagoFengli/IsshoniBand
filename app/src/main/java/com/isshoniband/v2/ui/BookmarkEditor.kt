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
import kotlin.math.roundToLong
import com.isshoniband.v2.sync.Session

private val TimeSaver = listSaver<BookmarkTimeInput, String>(
    save = { listOf(it.minutes, it.seconds, it.millis) },
    restore = { BookmarkTimeInput(it[0], it[1], it[2]) }
)

@Composable
internal fun BookmarkEditor(draft: BookmarkDraft, grid: Grid, roomEndUs: Long, onDismiss: () -> Unit) {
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
    var beatText by rememberSaveable(mark.id) { mutableStateOf((mark.beat?.coerceAtMost(meter) ?: (initialK % meter).toInt() + 1).toString()) }
    val bar = barText.toIntOrNull()?.takeIf { it > 0 }
    val beat = beatText.toIntOrNull()?.takeIf { it in 1..meter }
    val micros = if (bar != null && beat != null) grid.beatTimeUs((bar - 1L) * meter + beat - 1L) else null
    val position = if (!musical) time.toMillisOrNull() else
        micros?.takeIf { it >= 0 && (roomEndUs <= 0 || it <= roomEndUs) }?.toLong()?.div(1000L)
    val focus = LocalFocusManager.current
    val colors = MaterialTheme.colorScheme
    SettingsSheet(
        title = "编辑书签", onDismiss = onDismiss, canSave = position != null,
        onSave = {
            position?.let { ms ->
                Session.editBookmark(draft, name, ms, bar.takeIf { musical }, beat.takeIf { musical })
                onDismiss()
            }
        }
    ) {
        SheetColumns(
            first = {
                SectionLabel("标记位置")
                Choices(listOf("按时间", "按小节"), if (musical) 1 else 0) { index ->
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
                        TimePart("第几小节", barText, 6, Modifier.weight(1f)) { barText = it }
                        TimePart("第几拍", beatText, 2, Modifier.weight(1f), last = true) { beatText = it }
                    }
                    Spacer(Modifier.height(8.dp))
                    if (position != null) SupportingText("${bookmarkTime(position)} · 跟随速度和拍号")
                    else Text(when {
                        bar == null -> "小节从 1 开始"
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
                            else -> "时间太长了"
                        }
                        Text(message, color = colors.error, style = MaterialTheme.typography.bodySmall,
                            modifier = Modifier.padding(top = 8.dp))
                    }
                    Spacer(Modifier.height(10.dp))
                    StepButtons(listOf(1000, 100, 10), position != null, "毫秒", durationLabels = true) {
                        focus.clearFocus()
                        time = time.shifted(it)
                    }
                    SupportingText("改速度或拍号时，时间保持不变。", Modifier.padding(top = 8.dp))
                }
                Spacer(Modifier.height(12.dp))
            },
            second = {
                SectionLabel("段落名")
                Panel(inset = 14.dp) {
                    OutlinedTextField(
                        value = name, onValueChange = { name = it }, colors = fieldColors(),
                        modifier = Modifier.fillMaxWidth().semantics { contentDescription = "段落名，选填" },
                        singleLine = true, placeholder = { Text("留空时只显示时间") },
                        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
                        keyboardActions = KeyboardActions(onDone = { focus.clearFocus() })
                    )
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
            Session.deleteBookmark(draft)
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
