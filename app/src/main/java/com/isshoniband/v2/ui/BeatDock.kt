package com.isshoniband.v2.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.isshoniband.v2.sync.Grid
import kotlin.math.*

// 圆点和小旗共用文件时间轴。只有滑杆可拖动，波形和标记没有横向手势。
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun PreviewTimeline(
    grid: Grid, peaks: FloatArray, position: Long, duration: Long, bar: Int, height: Dp,
    seek: (Long) -> Unit, finish: () -> Unit
) {
    val colors = MaterialTheme.colorScheme
    val cursor = progressOnFile(position, duration)
    val mark = progressOnFile(grid.anchorUs, duration)
    val playColor = colors.legible(colors.primary)
    val flagColor = colors.legible(colors.secondary)
    val index = grid.previewIndex(position)
    val currentBeat = grid.posInBar(index)
    val currentMeter = grid.countAt(index + grid.previewOrigin)
    val currentBar = grid.previewBarAt(bar, position)
    val before = index + grid.previewBeat - 1 + grid.firstOf(bar.toLong()) < 0
    val label = when {
        before -> "乐谱开始前"
        grid.singleBeat -> "第 $currentBar 拍"
        else -> "第 $currentBar 小节 · 第 ${currentBeat + 1} 拍"
    }
    Row(Modifier.fillMaxWidth().padding(top = 5.dp), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
        @Composable fun RowScope.time(marked: Boolean) {
            val tint = if (marked) flagColor else playColor
            Column(Modifier.weight(1f), horizontalAlignment = if (marked) Alignment.End else Alignment.Start) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Canvas(Modifier.size(12.dp)) {
                        if (marked) {
                            drawLine(tint, Offset(1f, 0f), Offset(1f, size.height), 1.5.dp.toPx())
                            drawRect(tint, size = size.copy(height = size.height * .57f))
                        } else drawCircle(tint, radius = size.minDimension * .39f)
                    }
                    Spacer(Modifier.width(5.dp))
                    Text(if (marked) "标记位置" else "当前播放位置",
                        style = MaterialTheme.typography.labelMedium, color = colors.onSurfaceVariant)
                }
                Text(stamp(if (marked) grid.anchorUs else position),
                    style = MaterialTheme.typography.titleLarge, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
        }
        time(false)
        time(true)
    }
    BoxWithConstraints(Modifier.fillMaxWidth().padding(horizontal = 8.dp)) {
        val columns = (maxWidth.value / 3.2f).roundToInt().coerceIn(1, 512)
        val wave = remember(peaks, duration, columns) { projectWave(peaks, duration, columns) }
        Canvas(Modifier.fillMaxWidth().height(height)) {
            val dx = size.width / columns
            val y = size.height * .56f
            val maxY = size.height * .37f
            val px = cursor * size.width
            val mx = mark * size.width
            val step = size.width * grid.beatUs / duration
            // 只在拍线有可见间隔时绘制。长曲不叠出大片灰色底纹。
            if (step >= 9.dp.toPx()) {
                val n = grid.beatIndexAtOrAfter(0.0)
                for (i in 0..(grid.beatIndexAtOrBefore(duration.toDouble()) - n).coerceAtMost(4096).toInt()) {
                    val t = grid.beatTimeUs(n + i)
                    if (t > duration) break
                    val x = (size.width * t / duration).toFloat()
                    drawLine(colors.onSurface.copy(alpha = if (grid.isDownbeat(n + i)) .19f else .08f),
                        Offset(x, y - maxY), Offset(x, y + maxY), 1.dp.toPx())
                }
            }
            wave.forEachIndexed { i, v ->
                val x = (i + .5f) * dx
                val peak = max(1.dp.toPx(), maxY * v)
                drawLine(if (x <= px) colors.primary else colors.onSurface.copy(alpha = .24f),
                    Offset(x, y - peak), Offset(x, y + peak), dx * .59f, StrokeCap.Round)
            }
            val base = size.height + 20.dp.toPx()
            drawLine(playColor, Offset(px, 14.dp.toPx()), Offset(px, base), 1.6.dp.toPx())
            val w = 13.dp.toPx() * if (mark > .92f) -1f else 1f
            val h = 10.dp.toPx()
            drawLine(colors.surface, Offset(mx, 0f), Offset(mx, size.height), 4.dp.toPx())
            drawLine(flagColor, Offset(mx, 0f), Offset(mx, size.height), 2.dp.toPx())
            drawPath(Path().apply {
                moveTo(mx, 0f); lineTo(mx + w, 0f); lineTo(mx + .72f * w, h * .5f)
                lineTo(mx + w, h); lineTo(mx, h); close()
            }, flagColor)
        }
    }
    Slider(cursor, { seek((duration * it.toDouble()).roundToLong().coerceIn(0, duration)) },
        modifier = Modifier.fillMaxWidth().semantics { contentDescription = "全曲进度" },
        onValueChangeFinished = finish,
        thumb = { Box(Modifier.size(16.dp).background(colors.primary, CircleShape).colorEdge(colors.primary, CircleShape)) },
        track = {
            Canvas(Modifier.fillMaxWidth().height(6.dp)) {
                val start = Offset(0f, center.y)
                drawLine(colors.onSurface.copy(alpha = .16f), start, Offset(size.width, center.y), 4.dp.toPx(), StrokeCap.Round)
                drawLine(colors.primary, start, Offset(size.width * cursor, center.y), 4.dp.toPx(), StrokeCap.Round)
            }
        })
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        if (!before && !grid.singleBeat && currentMeter <= 6) {
            repeat(currentMeter) { i ->
                Box(Modifier.padding(end = 3.dp).size(if (i == currentBeat) 7.dp else 5.dp)
                    .background(if (i == currentBeat) flagColor else colors.onSurface.copy(alpha = .22f), CircleShape))
            }
            Spacer(Modifier.width(4.dp))
        }
        Text(label, style = MaterialTheme.typography.labelSmall, modifier = Modifier.weight(1f))
        Text("全长 ${stamp(duration)}", style = MaterialTheme.typography.labelSmall, color = colors.onSurfaceVariant)
    }
}
