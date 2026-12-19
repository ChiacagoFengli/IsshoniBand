package com.isshoniband.v2.ui

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.*
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.isshoniband.v2.sync.Grid
import kotlin.math.*

private val stickHeights = floatArrayOf(68f, 12f, 21f, 31f, 37f, 39f)

private fun stickHeight(distance: Float, boost: Float): Float {
    val i = distance.toInt()
    if (i >= stickHeights.lastIndex) return stickHeights.last()
    val mix = (1f - cos((distance - i) * PI.toFloat())) / 2
    val h = stickHeights[i] + if (i == 0) 8 * boost else 0f
    return h + mix * (stickHeights[i + 1] - h)
}

@Composable
internal fun BeatDock(
    grid: Grid, peaks: FloatArray, offsetMs: Int, position: Long, end: Long,
    playing: Boolean, height: Dp, onDragStart: () -> Unit, onPick: (Long) -> Unit
) {
    val colors = MaterialTheme.colorScheme
    val ink = colors.primary
    val marker = colors.secondary
    val waveform = colors.legible(ink).copy(alpha = .53f)
    val pick by rememberUpdatedState(onPick)
    val dragStart by rememberUpdatedState(onDragStart)
    BoxWithConstraints(Modifier.fillMaxWidth().height(height)) {
        val half = visibleHalf(maxWidth.value)
        val lens = remember(half) { BeatLens(half) }
        var hover by remember(grid, half) { mutableStateOf<Int?>(null) }
        // 播放时整段翻页。选拍期间固定当页，防止落点在抬手前跳到另一页。
        val cursor = (position - grid.anchorUs) / grid.beatUs
        val start = remember(grid) { previewPlan(grid).positionUs }
        val page = if (position == start && !playing) 0L
            else Math.floorDiv(cursor.roundToLong() + half, lens.count.toLong()) * lens.count
        var heldPage by remember(grid, half) { mutableStateOf<Long?>(null) }
        val window = heldPage ?: page
        val focus by animateFloatAsState(
            (hover ?: if (window == 0L) 0 else -lens.count).toFloat(), tween(95), label = "beat"
        )
        val zoom by animateFloatAsState(if (hover == null) 0f else 1f, tween(120), label = "zoom")
        val columns = (maxWidth.value / 2f).roundToInt().coerceAtLeast(1)
        val wave = remember(peaks, grid, window, offsetMs, columns, lens) {
            projectWave(peaks, grid, offsetMs, window, lens, columns)
        }
        fun tickColor(i: Int): androidx.compose.ui.graphics.Color {
            val time = grid.beatTimeUs(window + i)
            return when {
                time < -30_000_000.0 || time >= end -> colors.onSurface.copy(alpha = .14f)
                i == focus.roundToInt() -> ink
                grid.isDownbeat(window + i) -> marker
                else -> colors.onSurfaceVariant.copy(alpha = .52f)
            }
        }

        Column(Modifier.fillMaxSize()) {
            // 波形没有手势处理器。即使从这里滑进下方拍尺，也不会改动定位。
            Canvas(Modifier.fillMaxWidth().weight(.43f)) {
                for (i in wave.indices) {
                    val h = maxOf(1.dp.toPx(), wave[i] * center.y * .88f)
                    val x = (i + .5f) * size.width / columns
                    drawLine(waveform, Offset(x, center.y - h), Offset(x, center.y + h), 1.4.dp.toPx())
                }
                for (i in -half..half) {
                    val x = lens.tick(i).toFloat() * size.width
                    val color = tickColor(i).copy(alpha = if (i == focus.roundToInt()) .82f else .20f)
                    drawLine(color, Offset(x, 0f), Offset(x, size.height), 1.dp.toPx())
                }
                val playhead = lens.fraction(cursor - window).toFloat() * size.width
                if (playhead in 0f..size.width) {
                    drawLine(colors.onSurface, Offset(playhead, 0f), Offset(playhead, size.height), 2.dp.toPx())
                    drawCircle(colors.onSurface, 3.dp.toPx(), Offset(playhead, size.height))
                }
            }
            Spacer(Modifier.height(4.dp))
            Canvas(Modifier.fillMaxWidth().weight(.57f)
                .semantics { contentDescription = "拍尺，轻点或左右滑动选拍" }
                .pointerInput(grid, lens, end, window) {
                    awaitEachGesture {
                        val down = awaitFirstDown()
                        fun index(x: Float) = lens.nearest(x.toDouble() / size.width.coerceAtLeast(1))
                        val slop = viewConfiguration.touchSlop
                        var dragging = false
                        heldPage = window
                        try {
                            while (true) {
                                val change = awaitPointerEvent().changes.singleOrNull() ?: break
                                if (change.isConsumed || change.id != down.id) break
                                if (!dragging) {
                                    val delta = change.position - down.position
                                    if (delta.getDistance() > slop) {
                                        if (abs(delta.y) >= abs(delta.x)) break
                                        dragging = true
                                        dragStart()
                                    }
                                }
                                val i = index(change.position.x)
                                if (dragging) hover = i
                                if (dragging || !change.pressed) change.consume()
                                if (!change.pressed) {
                                    val time = grid.beatTimeUs(window + i).roundToLong()
                                    if (time in -30_000_000L until end) pick(time)
                                    break
                                }
                            }
                        } finally {
                            hover = null
                            heldPage = null
                        }
                    }
                }
            ) {
                for (i in -half..half) {
                    val hot = i == focus.roundToInt()
                    val x = lens.tick(i).toFloat() * size.width
                    val h = stickHeight(abs(i - focus), zoom) / 76f * (center.y - 4.dp.toPx())
                    val gap = abs(lens.tick(i) - lens.tick(if (i < 0) i + 1 else i - 1)).toFloat() * size.width
                    val width = if (hot) min((5 + zoom * 2).dp.toPx(), gap * .85f)
                        else min(3.dp.toPx(), gap * .46f)
                    val color = tickColor(i)
                    val from = Offset(x, center.y - h)
                    val to = Offset(x, center.y + h)
                    if ((color == ink || color == marker) && colors.needsEdge(color)) {
                        drawLine(colors.outline, from, to, width + 1.5.dp.toPx(), StrokeCap.Round)
                    }
                    drawLine(color, from, to, width, StrokeCap.Round)
                }
            }
        }
    }
}
