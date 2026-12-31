package com.isshoniband.v2.ui

import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.ui.geometry.Offset
import kotlin.math.roundToInt
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.unit.dp
import com.isshoniband.v2.net.MemberInfo
import com.isshoniband.v2.sync.*
import java.util.Locale

@Composable
internal fun TrackWarning(items: List<MemberInfo>) {
    var quiet by remember(items) { mutableStateOf(false) }
    fun close() = Session.resolveReview(false, false)
    AlertDialog(onDismissRequest = ::close, title = { Text("有 ${items.size} 名成员的分轨无法播放") },
        text = {
            ScrollColumn(outer = ScrollGutter, verticalArrangement = Arrangement.spacedBy(10.dp)) {
                items.forEach { Text("${it.name} · 分轨定位失效") }
                Text("继续排练后，以上成员的播放进度仍将与全队保持同步。")
                Row(Modifier.clickable { quiet = !quiet }, verticalAlignment = Alignment.CenterVertically) {
                    Checkbox(quiet, { quiet = it })
                    Text("24 小时内不再在本设备提醒")
                }
            }
        },
        confirmButton = { TextButton({ Session.resolveReview(true, quiet) }) { Text("继续排练") } },
        dismissButton = { TextButton(::close) { Text("等待修复") } })
}

internal fun SongBookmark.summary(): String = listOfNotNull(
    meterChange?.let { "每小节 $it 拍 · " + if (oneBar) "仅本小节" else "持续" },
    tempoChange?.let {
        (if (rampBeats == 0) "立即 " else "$rampBeats 拍渐变至 ") +
            String.format(Locale.US,"%.2f",it/100.0).removeSuffix(".00") + " BPM"
    }
).joinToString(" · ")

@Composable
internal fun MeterOptions(meter: Int, once: Boolean, change: (Int) -> Unit, only: (Boolean) -> Unit) {
    Row(Modifier.fillMaxWidth().padding(vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
        Text("每小节", Modifier.weight(1f))
        ActionPill({ change(meter - 1) }, enabled = meter > 1, modifier = Modifier.size(48.dp),
            contentPadding = PaddingValues(0.dp)) { Text("−") }
        Text("$meter 拍", Modifier.padding(horizontal = 8.dp))
        ActionPill({ change(meter + 1) }, enabled = meter < 12, modifier = Modifier.size(48.dp),
            contentPadding = PaddingValues(0.dp)) { Text("＋") }
    }
    Choices(listOf("持续生效", "仅本小节"), if (once) 1 else 0) { only(it == 1) }
    Spacer(Modifier.height(6.dp))
    SupportingText(if (once) "仅本小节为 $meter 拍，下一小节恢复原拍数。"
        else "从本小节首拍起，每小节 $meter 拍，直到下次变拍。")
}

@Composable
internal fun TempoOptions(tempo: String, ramp: String, change: (String) -> Unit, span: (String) -> Unit) {
    OutlinedTextField(tempo, { if (it.length <= 6 && it.all { c -> c in '0'..'9' || c == '.' }) change(it) },
        modifier = Modifier.fillMaxWidth(), singleLine = true, label = { Text("目标 BPM") },
        keyboardOptions = androidx.compose.foundation.text.KeyboardOptions(keyboardType = androidx.compose.ui.text.input.KeyboardType.Decimal))
    Spacer(Modifier.height(8.dp))
    TimePart("渐变拍数 · 0 代表立即变速", ramp, 4, Modifier.fillMaxWidth(), last = true, onChange = span)
    SupportingText("只调整曲目拍点，保留原音视频速度。")
}

internal fun timelineLength(grid: Grid, endUs: Long, lastLabel: Long): Int {
    val last = if (endUs > 0) grid.barOf(grid.beatAt(endUs - 1)) else 0L
    return maxOf(1L, last, lastLabel).coerceAtMost(1_000_000L).toInt()
}

internal fun zoomedOffset(offset: Int, oldWidth: Int, newWidth: Int): Int =
    (offset.toDouble() * newWidth / oldWidth.coerceAtLeast(1)).roundToInt().coerceIn(0, newWidth - 1)

@Composable
internal fun LabelTimeline(items: List<SongBookmark>, grid: Grid, endUs: Long, edit: ((SongBookmark) -> Unit)?,
                           cueAnchors: Map<String, Long> = emptyMap(),
                           canEdit: (SongBookmark) -> Boolean = { edit != null }) {
    var zoom by remember { mutableIntStateOf(0) }
    val scroll = rememberLazyListState()
    var overflow by remember(items, grid) { mutableStateOf<Long?>(null) }
    fun time(mark: SongBookmark) = cueAnchors[mark.id] ?: mark.exactUs(grid)
    val grouped = remember(items, grid, cueAnchors) {
        items.groupBy { grid.barOf(grid.beatAt(time(it))).coerceIn(1, 1_000_000) }
    }
    val total = remember(grouped, endUs, grid) { timelineLength(grid, endUs, grouped.keys.maxOrNull() ?: 0L) }
    val density = androidx.compose.ui.platform.LocalDensity.current
    fun width(level: Int) = (100 + level * 44).dp * density.fontScale.coerceAtLeast(1f)
    fun resize(next: Int) = with(density) {
        val offset = zoomedOffset(scroll.firstVisibleItemScrollOffset, width(zoom).roundToPx(), width(next).roundToPx())
        scroll.requestScrollToItem(scroll.firstVisibleItemIndex, offset)
        zoom = next
    }
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
        SupportingText("共 $total " + (if (grid.singleBeat) "拍" else "小节") + " · 左右滑动", Modifier.weight(1f))
        ActionPill({ resize(zoom - 1) }, enabled = zoom > 0) { Text("−") }
        ActionPill({ resize(zoom + 1) }, enabled = zoom < 3) { Text("＋") }
    }
    val colors = MaterialTheme.colorScheme
    // 每个小节都有刻度。只绘制可见小节，远处只有一个标签时也能从头浏览。
    LazyRow(Modifier.fillMaxWidth().padding(vertical = 8.dp), state = scroll) {
        items(total) { index ->
            val bar = index + 1L
            val beats = grid.countAt(grid.firstOf(bar))
            val marks = grouped[bar].orEmpty()
            val line = if (marks.isEmpty()) colors.outline else colors.primary
            Column(Modifier.width(width(zoom))) {
                Text(if (grid.singleBeat) "第 $bar 拍" else "第 $bar 小节",
                    style = MaterialTheme.typography.labelMedium, color = colors.onSurfaceVariant, maxLines = 1)
                Canvas(Modifier.fillMaxWidth().height(22.dp)) {
                    val y = 17.dp.toPx()
                    drawLine(colors.outlineVariant, Offset(0f, y), Offset(size.width, y), 1.dp.toPx())
                    repeat(beats) { beat ->
                        val x = size.width * beat / beats + 1.dp.toPx()
                        drawLine(if (beat == 0) line else colors.outlineVariant,
                            Offset(x, (if (beat == 0) 3 else 10).dp.toPx()), Offset(x, y),
                            (if (beat == 0) 2 else 1).dp.toPx())
                    }
                }
                // 固定一张卡的空间，空小节也占同样高度，左右滑动时上下控件不会跳。
                Column(Modifier.fillMaxWidth().height(84.dp * density.fontScale.coerceAtLeast(1f)).padding(end = 4.dp),
                    verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    val limit = if (marks.size > 2) 1 else marks.size
                    for (mark in marks.take(limit)) {
                        val issue = mark.issue(grid)
                        val local = mark.id in cueAnchors
                        val bg = when {
                            issue != null -> colors.errorContainer
                            local -> colors.secondaryContainer
                            else -> colors.primaryContainer
                        }
                        Column(Modifier.fillMaxWidth().weight(1f).clip(MaterialTheme.shapes.small)
                            .background(bg).then(if (edit != null && canEdit(mark)) Modifier.clickable { edit(mark) } else Modifier)
                            .padding(horizontal = 7.dp, vertical = 3.dp), verticalArrangement = Arrangement.Center) {
                            Text(mark.name.ifBlank { bookmarkTime(time(mark) / 1000) },
                                style = MaterialTheme.typography.labelLarge, color = contentColorFor(bg),
                                maxLines = if (marks.size == 1) 2 else 1,
                                overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis)
                            if (marks.size == 1) Text(issue ?: mark.summary().ifBlank { scoreLabel(grid, time(mark)) },
                                style = MaterialTheme.typography.bodySmall, maxLines = 1, color = contentColorFor(bg),
                                overflow = androidx.compose.ui.text.style.TextOverflow.Ellipsis)
                        }
                    }
                    if (marks.size > 2) Box(Modifier.fillMaxWidth().weight(1f).clip(MaterialTheme.shapes.small)
                        .background(colors.surfaceVariant).clickable { overflow = bar }, contentAlignment = Alignment.Center) {
                        Text("另 " + (marks.size - 1) + " 条 ›", style = MaterialTheme.typography.labelMedium)
                    }
                }
            }
        }
    }
    overflow?.let { bar ->
        val rest = grouped[bar].orEmpty().drop(1)
        SettingsSheet(if (grid.singleBeat) "第 $bar 拍" else "第 $bar 小节", { overflow = null }) {
            rest.forEach { mark ->
                ActionPill(onClick = { overflow = null; edit?.invoke(mark) },
                    enabled = edit != null && canEdit(mark), modifier = Modifier.fillMaxWidth()) {
                    Text(listOf(bookmarkTime(time(mark) / 1000), mark.name, mark.issue(grid) ?: mark.summary())
                        .filter { it.isNotBlank() }.joinToString(" · "))
                }
            }
        }
    }
}
