package com.isshoniband.v2.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.isshoniband.v2.sync.Grid
import com.isshoniband.v2.sync.ScorePoint

/** 小节与拍数只修改标记的乐谱坐标，不改变试听位置。 */
@Composable
internal fun ScoreCoordinatePanel(
    point: ScorePoint, grid: Grid, duration: Long,
    onEdit: () -> Unit, onChange: (ScorePoint) -> Unit
) {
    var editing by remember { mutableStateOf(false) }
    val open = { onEdit(); editing = true }
    val beat = point.beat
    val meter = grid.countAt(grid.firstOf(point.bar.toLong()))
    BoxWithConstraints(Modifier.fillMaxWidth()) {
        val wide = maxWidth >= 184.dp + (94 + 10 * point.bar.toString().length).dp * LocalDensity.current.fontScale.coerceAtLeast(1f)
        val barField: @Composable (Modifier) -> Unit = { modifier ->
            CoordinateStepper("小节", point.bar, 999999, modifier, open) {
                onChange(point.copy(bar = it))
            }
        }
        val beatField: @Composable (Modifier) -> Unit = { modifier ->
            CoordinateStepper("拍", beat, meter, modifier, open) {
                onChange(point.copy(beat = it))
            }
        }
        if (grid.singleBeat) {
            CoordinateStepper("拍", point.bar, 999999, Modifier.fillMaxWidth(), open) {
                onChange(point.copy(bar = it, beat = 1))
            }
        } else if (wide) Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            barField(Modifier.weight(1.12f))
            beatField(Modifier.weight(1f))
        } else Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            barField(Modifier.fillMaxWidth())
            beatField(Modifier.fillMaxWidth())
        }
    }
    if (point.beat > meter) SupportingText("当前每小节只有 $meter 拍，请重新指定拍位。")
    if (editing) {
        CoordinateEditor(point, grid, duration, { editing = false }) {
            editing = false
            onChange(it)
        }
    }
}

@Composable
private fun CoordinateStepper(
    unit: String, value: Int, max: Int, modifier: Modifier, edit: () -> Unit, update: (Int) -> Unit
) {
    val colors = MaterialTheme.colorScheme
    Surface(modifier, shape = CircleShape, color = colors.surfaceVariant) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            @Composable fun step(delta: Int) {
                val label = if (delta < 0) "减少" else "增加"
                val enabled = value + delta in 1..max || (value > max && delta < 0)
                Box(Modifier.size(42.dp).clickable(enabled = enabled, role = Role.Button) { update((value + delta).coerceIn(1,max)) }
                    .semantics { contentDescription = "${label}一$unit" }, contentAlignment = Alignment.Center) {
                    Text(if (delta < 0) "−" else "+", style = MaterialTheme.typography.titleMedium,
                        color = if (enabled) colors.legible(colors.primary, colors.surfaceVariant)
                            else colors.onSurface.copy(alpha = .28f))
                }
            }
            step(-1)
            Box(Modifier.weight(1f).heightIn(min = 42.dp)
                .clickable(role = Role.Button, onClickLabel = "输入时间、小节和拍数", onClick = edit),
                contentAlignment = Alignment.Center) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                Text("$value $unit", style = MaterialTheme.typography.labelLarge,
                    color = colors.onSurface, maxLines = 1, overflow = TextOverflow.Ellipsis)
                EditHint()
                }
            }
            step(1)
        }
    }
}

@Composable
private fun CoordinateEditor(
    point: ScorePoint, grid: Grid, duration: Long, cancel: () -> Unit, confirm: (ScorePoint) -> Unit
) {
    val original = remember { BookmarkTimeInput.from((point.fileUs / 1000).coerceAtLeast(0L)) }
    var time by remember { mutableStateOf(original) }
    var timeEdited by remember { mutableStateOf(false) }
    var barText by remember { mutableStateOf(point.bar.toString()) }
    var beatText by remember { mutableStateOf(point.beat.toString()) }
    val bar = barText.toIntOrNull()?.takeIf { it > 0 }
    val meter = grid.countAt(grid.firstOf((bar ?: point.bar).toLong()))
    val beat = if (meter == 1) 1 else beatText.toIntOrNull()?.takeIf { it in 1..meter }
    val fileUs = if (!timeEdited) point.fileUs else time.toMillisOrNull()?.times(1000)
    val error = when {
        fileUs == null -> "请填完整时间，秒数应小于 60"
        fileUs >= duration -> "这个位置已超出文件长度"
        bar == null -> if (meter == 1) "拍数从 1 开始" else "小节从 1 开始"
        beat == null -> "拍数请填 1 到 $meter"
        else -> null
    }
    AlertDialog(
        onDismissRequest = cancel,
        title = { Text("设置对应位置") },
        text = {
            ScrollColumn(outer = ScrollGutter, verticalArrangement = Arrangement.spacedBy(10.dp)) {
                SupportingText(if (!timeEdited && point.fileUs < 0) "原定位 ${stamp(point.fileUs)}，输入时间可改到文件内" else "文件时间")
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    TimePart("分", time.minutes, 6, Modifier.weight(1f)) { timeEdited = true; time = time.copy(minutes = it) }
                    TimePart("秒", time.seconds, 2, Modifier.weight(1f)) { timeEdited = true; time = time.copy(seconds = it) }
                    TimePart("毫秒", time.millis, 3, Modifier.weight(1.25f)) { timeEdited = true; time = time.copy(millis = it) }
                }
                SupportingText("对应乐谱")
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    TimePart(if (meter == 1) "第几拍" else "第几小节", barText, 6, Modifier.weight(1f),
                        last = meter == 1) { barText = it }
                    if (meter > 1) TimePart("第几拍", beatText, 2, Modifier.weight(1f), last = true) { beatText = it }
                }
                if (error != null) Text(error, color = MaterialTheme.colorScheme.error)
            }
        },
        confirmButton = {
            TextButton(onClick = {
                if (fileUs != null && bar != null && beat != null) confirm(ScorePoint(fileUs, bar, beat))
            }, enabled = error == null, colors = textActionColors()) { Text("确定") }
        },
        dismissButton = { TextButton(cancel, colors = textActionColors()) { Text("取消") } }
    )
}
