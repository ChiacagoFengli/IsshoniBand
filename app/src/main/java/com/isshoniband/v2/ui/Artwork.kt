package com.isshoniband.v2.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.unit.dp

internal enum class Symbol {
    Tools, Transfer, Tuner, Microphone, Radio, Library, Sliders, Headphones, Pulse, Align, Metronome, Person, People
}

/** 24 × 24 的线性图标。相邻文字负责提供无障碍标签。 */
@Composable
internal fun BandIcon(
    symbol: Symbol,
    modifier: Modifier = Modifier,
    tint: Color = MaterialTheme.colorScheme.onSurface
) {
    Canvas(modifier.size(24.dp)) {
        val pen = Stroke(width = 1.8f, cap = StrokeCap.Round, join = StrokeJoin.Round)
        scale(size.minDimension / 24f, pivot = Offset.Zero) {
            fun line(x: Float, y: Float, endX: Float, endY: Float) =
                drawLine(tint, Offset(x, y), Offset(endX, endY), pen.width, StrokeCap.Round)
            fun ring(x: Float, y: Float, radius: Float) =
                drawCircle(tint, radius, Offset(x, y), style = pen)
            fun path(block: Path.() -> Unit) = drawPath(Path().apply(block), tint, style = pen)

            when (symbol) {
                Symbol.Tools -> {
                    for (x in listOf(3f, 13.5f)) for (y in listOf(3f, 13.5f)) {
                        if (x > 10f && y > 10f) {
                            line(17.25f, 13.5f, 17.25f, 21f)
                            line(13.5f, 17.25f, 21f, 17.25f)
                        } else drawRoundRect(tint, Offset(x, y), Size(7.5f, 7.5f),
                            androidx.compose.ui.geometry.CornerRadius(2f), style = pen)
                    }
                }
                Symbol.Microphone -> {
                    drawRoundRect(tint, Offset(8.75f, 2f), Size(6.5f, 12f),
                        androidx.compose.ui.geometry.CornerRadius(3.25f), style = pen)
                    path {
                        moveTo(5.5f, 10.5f)
                        cubicTo(5.5f, 20f, 18.5f, 20f, 18.5f, 10.5f)
                    }
                    line(12f, 17.8f, 12f, 22f)
                    line(9f, 22f, 15f, 22f)
                }
                Symbol.Tuner -> {
                    path {
                        moveTo(6.5f, 2.5f)
                        lineTo(6.5f, 10f)
                        cubicTo(6.5f, 17f, 17.5f, 17f, 17.5f, 10f)
                        lineTo(17.5f, 2.5f)
                    }
                    line(12f, 15.5f, 12f, 19f)
                    ring(12f, 20.5f, 1.5f)
                }
                Symbol.Transfer -> {
                    line(3f, 7.5f, 21f, 7.5f)
                    line(16.5f, 3f, 21f, 7.5f)
                    line(3f, 16.5f, 21f, 16.5f)
                    line(3f, 16.5f, 7.5f, 21f)
                }
                Symbol.Radio -> {
                    drawCircle(tint, 2.3f, Offset(12f, 12f))
                    for (r in listOf(5.7f, 9.5f)) {
                        for (start in listOf(-48f, 132f)) {
                            drawArc(tint, start, 96f, false, Offset(12f - r, 12f - r), Size(2 * r, 2 * r), style = pen)
                        }
                    }
                }
                Symbol.Library -> {
                    path {
                        moveTo(8f, 17f)
                        lineTo(8f, 6f)
                        lineTo(20f, 3.5f)
                        lineTo(20f, 14.5f)
                    }
                    line(8f, 10f, 20f, 7.5f)
                    ring(5.3f, 17.5f, 2.7f)
                    ring(17.3f, 15f, 2.7f)
                }
                Symbol.Sliders -> {
                    for ((x, y) in listOf(9f to 5f, 15f to 12f, 9f to 19f)) {
                        line(3f, y, x - 2.2f, y)
                        ring(x, y, 2.2f)
                        line(x + 2.2f, y, 21f, y)
                    }
                }
                Symbol.Headphones -> {
                    path {
                        moveTo(3f, 16f)
                        lineTo(3f, 12f)
                        cubicTo(3f, 0f, 21f, 0f, 21f, 12f)
                        lineTo(21f, 16f)
                    }
                    path {
                        moveTo(3f, 13f)
                        lineTo(7.5f, 13f)
                        lineTo(7.5f, 20f)
                        lineTo(5.5f, 20f)
                        quadraticTo(3f, 20f, 3f, 17.5f)
                        close()
                    }
                    path {
                        moveTo(21f, 13f)
                        lineTo(16.5f, 13f)
                        lineTo(16.5f, 20f)
                        lineTo(18.5f, 20f)
                        quadraticTo(21f, 20f, 21f, 17.5f)
                        close()
                    }
                }
                Symbol.Pulse -> path {
                    moveTo(2f, 12f)
                    lineTo(6f, 12f)
                    lineTo(9.5f, 4f)
                    lineTo(14f, 20f)
                    lineTo(17.5f, 12f)
                    lineTo(22f, 12f)
                }
                Symbol.Align -> {
                    line(12f, 3f, 12f, 21f)
                    line(3f, 8f, 8f, 8f)
                    line(16f, 8f, 18f, 8f)
                    line(6f, 16f, 8f, 16f)
                    line(16f, 16f, 21f, 16f)
                }
                Symbol.Metronome -> {
                    path {
                        moveTo(4f, 20f)
                        lineTo(9f, 4f)
                        lineTo(13.5f, 4f)
                        lineTo(14.5f, 7f)
                        moveTo(17f, 13.5f)
                        lineTo(19f, 20f)
                    }
                    line(4f, 20f, 19f, 20f)
                    line(11f, 16f, 20f, 5f)
                    line(15f, 8f, 18f, 10.5f)
                }
                Symbol.Person -> {
                    ring(12f, 8f, 3.5f)
                    drawArc(tint, 180f, 180f, false, Offset(5.5f, 14f), Size(13f, 10f), style = pen)
                }
                Symbol.People -> {
                    ring(9f, 8f, 3.5f)
                    path {
                        moveTo(2.5f, 19f)
                        cubicTo(3f, 12f, 15f, 12f, 15.5f, 19f)
                        moveTo(16f, 4.8f)
                        cubicTo(20f, 5f, 20f, 11f, 16f, 11.2f)
                        moveTo(17.5f, 14.5f)
                        quadraticTo(21f, 15.5f, 21.5f, 19f)
                    }
                }
            }
        }
    }
}

@Composable
internal fun BandMark(modifier: Modifier = Modifier) {
    val colors = MaterialTheme.colorScheme
    val outlinePlay = colors.needsEdge(colors.primary)
    val outlineRails = colors.needsEdge(colors.secondary)
    Canvas(modifier.size(40.dp).clip(RoundedCornerShape(27))) {
        drawRect(colors.surface)
        // 桌面矢量稿中央的 72 × 72 区域，原样保留播放键与三条分轨的留白。
        scale(size.minDimension / 72f, pivot = Offset.Zero) {
            fun rail(x1: Float, x2: Float, y: Float) {
                if (outlineRails) drawLine(colors.outline, Offset(x1, y), Offset(x2, y), 8f, StrokeCap.Round)
                drawLine(colors.secondary, Offset(x1, y), Offset(x2, y), 6f, StrokeCap.Round)
            }
            rail(16f, 25f, 24f)
            rail(45f, 52f, 24f)
            rail(12f, 24f, 36f)
            rail(54f, 60f, 36f)
            rail(20f, 25f, 48f)
            rail(45f, 56f, 48f)
            val play = Path().apply {
                moveTo(31f, 25f)
                cubicTo(31f, 23.6f, 32.7f, 23.2f, 33.8f, 23.9f)
                lineTo(48f, 34f)
                cubicTo(49.5f, 35.1f, 49.5f, 36.9f, 48f, 38f)
                lineTo(33.8f, 48.1f)
                cubicTo(32.7f, 48.8f, 31f, 48.4f, 31f, 47f)
                close()
            }
            if (outlinePlay) drawPath(play, colors.outline, style = Stroke(2f))
            drawPath(play, colors.primary)
        }
    }
}

/** 唱片只在尺寸或配色变化时重新计算高光和刻纹，位置由父容器裁切。 */
@Composable
internal fun Vinyl(modifier: Modifier, label: Color = MaterialTheme.colorScheme.secondary) {
    Box(modifier.drawWithCache {
        val radius = size.minDimension / 2f
        val center = Offset(size.width / 2f, size.height / 2f)
        val grooves = if (radius < 32.dp.toPx()) 6 else 27
        val reflection = Brush.sweepGradient(
            0f to Color(0xFF1B1D24), 0.08f to Color(0xFF111318),
            0.15f to Color(0xFF343842), 0.18f to Color(0xFF50545F),
            0.22f to Color(0xFF262933), 0.31f to Color(0xFF101216),
            0.49f to Color(0xFF1A1C22), 0.59f to Color(0xFF111318),
            0.65f to Color(0xFF373B46), 0.68f to Color(0xFF565A64),
            0.72f to Color(0xFF2C3038), 0.81f to Color(0xFF111318),
            1f to Color(0xFF1B1D24), center = center
        )
        onDrawBehind {
            drawCircle(Ink, radius, center)
            drawCircle(reflection, radius * 0.982f, center)
            for (i in 1..grooves) {
                val edge = radius * (0.405f + 0.555f * i / grooves)
                val alpha = if (i % 7 == 0) 0.29f else 0.105f
                drawCircle(Color.White.copy(alpha), edge, center, style = Stroke(radius * 0.006f))
            }
            drawCircle(Ink, radius * 0.39f, center)
            drawCircle(label, radius * 0.335f, center)
            drawCircle(Ink.copy(alpha = 0.28f), radius * 0.274f, center, style = Stroke(radius * 0.009f))
            drawCircle(Ink, radius * 0.064f, center)
            drawCircle(Color.White.copy(alpha = 0.8f), radius * 0.028f, center)
        }
    })
}
