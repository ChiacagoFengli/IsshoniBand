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
import com.isshoniband.v2.sync.Session

private val TimeSaver = listSaver<BookmarkTimeInput, String>(
    save = { listOf(it.minutes, it.seconds, it.millis) },
    restore = { BookmarkTimeInput(it[0], it[1], it[2]) }
)

@Composable
internal fun BookmarkEditor(draft: BookmarkDraft, onDismiss: () -> Unit) {
    val mark = draft.mark
    var name by rememberSaveable(mark.id) { mutableStateOf(mark.name) }
    var time by rememberSaveable(mark.id, stateSaver = TimeSaver) {
        mutableStateOf(BookmarkTimeInput.from(mark.positionMs))
    }
    var deleting by remember(mark.id) { mutableStateOf(false) }
    val position = time.toMillisOrNull()
    val focus = LocalFocusManager.current
    val colors = MaterialTheme.colorScheme
    SettingsSheet(
        title = "编辑书签", onDismiss = onDismiss, canSave = position != null,
        onSave = {
            time.toMillisOrNull()?.let { ms ->
                Session.editBookmark(draft, name, ms)
                onDismiss()
            }
        }
    ) {
        SheetColumns(
            first = {
                SectionLabel("时间")
                Panel(inset = 14.dp) {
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
private fun TimePart(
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
                .semantics { contentDescription = "书签时间，$label" }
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
