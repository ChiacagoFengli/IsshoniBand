package com.isshoniband.v2.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.isshoniband.v2.sync.PracticeLoop
import com.isshoniband.v2.sync.RoomBookmarks

internal class ScorePlayback(
    val host: Boolean, val position: DoubleState, val endUs: Long,
    val bookmarks: RoomBookmarks, val practice: PracticeLoop?, val seek: RoomScrub,
    val toggle: () -> Unit, val skip: (Long) -> Unit
)

@Composable
internal fun ScoreFloating(player: ScorePlayback, playing: Boolean, touched: () -> Unit, open: () -> Unit) {
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        if (player.host) ScoreKey(if (playing) Key.Pause else Key.Play, true) {
            touched()
            player.toggle()
        }
        ScoreKey(Key.Shrink, true, open)
    }
}

/** 画面保留原比例。控制条叠在下缘，收起菜单时随之退出，不改变解码时间轴。 */
@Composable
internal fun ScoreTransport(player: ScorePlayback, playing: Boolean, expand: () -> Unit) {
    val seek = player.seek
    val duration = player.endUs
    val canSeek = player.host && duration > 0
    Column(
        Modifier.fillMaxWidth().background(Brush.verticalGradient(
            listOf(Color.Transparent, Color.Black.copy(alpha = .55f), Color.Black.copy(alpha = .74f))
        )).padding(start = 6.dp, end = 6.dp, top = 12.dp)
    ) {
        val now = seek.preview?.toDouble() ?: player.position.doubleValue.coerceAtLeast(0.0)
        val empty = duration <= 0
        BoxWithConstraints(Modifier.fillMaxWidth()) {
            val wide = maxWidth >= 215.dp
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                val time = if (wide || empty) fmtTime(now) else fmtTime(now) + " / " + fmtTime(duration.toDouble())
                Text(time, color = Color.White, fontSize = 12.sp, maxLines = 1)
                if (wide && !empty) {
                    TimelineSlider(now, duration, canSeek, player.bookmarks, player.practice,
                        seek, video = true, modifier = Modifier.weight(1f).padding(horizontal = 6.dp))
                    Text(fmtTime(duration.toDouble()), color = Color.White, fontSize = 12.sp, maxLines = 1)
                } else {
                    Spacer(Modifier.weight(1f))
                    ScoreKey(Key.Expand, false, expand)
                }
            }
        }
        BoxWithConstraints(Modifier.fillMaxWidth()) {
            val inline = maxWidth >= 215.dp && !empty
            val balanced = maxWidth >= 252.dp
            Column {
                if (!inline && !empty) TimelineSlider(now, duration, canSeek, player.bookmarks, player.practice, seek, true)
                if (player.host || inline) {
                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                        if (player.host) {
                            if (inline && balanced) Spacer(Modifier.width(48.dp))
                            Spacer(Modifier.weight(1f))
                            if (canSeek) ScoreKey(Key.Back, false) { player.skip(-15_000_000L) }
                            ScoreKey(if (playing) Key.Pause else Key.Play, false, player.toggle)
                            if (canSeek) ScoreKey(Key.Forward, false) { player.skip(15_000_000L) }
                        }
                        Spacer(Modifier.weight(1f))
                        if (inline) ScoreKey(Key.Expand, false, expand)
                    }
                }
            }
        }
    }
}

private enum class Key(val title: String) {
    Play("播放"), Pause("暂停"), Expand("全屏"), Shrink("退出全屏"),
    Back("后退 15 秒"), Forward("前进 15 秒")
}

@Composable
private fun ScoreKey(key: Key, floating: Boolean, action: () -> Unit) {
    val ink = Color.White.copy(alpha = if (floating) .88f else 1f)
    Box(Modifier.size(48.dp).clip(CircleShape)
        .background(if (floating) Color.Black.copy(alpha = .34f) else Color.Transparent)
        .semantics { contentDescription = key.title }
        .clickable(role = Role.Button, onClick = action), contentAlignment = Alignment.Center) {
        Canvas(Modifier.size(26.dp)) {
            val u = size.width / 26
            val pen = 2.1f * u
            when (key) {
                Key.Play -> drawPath(Path().apply {
                    moveTo(6.5f * u, 3.5f * u)
                    lineTo(22.5f * u, center.y)
                    lineTo(6.5f * u, 22.5f * u)
                    close()
                }, ink)
                Key.Pause -> for (x in listOf(6f, 15.5f)) {
                    drawRect(ink, Offset(x * u, 4f * u), Size(4.5f * u, 18f * u))
                }
                Key.Expand, Key.Shrink -> {
                    val outer = key == Key.Expand
                    for (x in listOf(-1, 1)) for (y in listOf(-1, 1)) {
                        val r = if (outer) 9f else 3.5f
                        val span = (if (outer) -5.5f else 5.5f) * u
                        val p = center + Offset(r * u * x, r * u * y)
                        drawLine(ink, p, p + Offset(x * span, 0f), pen, StrokeCap.Round)
                        drawLine(ink, p, p + Offset(0f, y * span), pen, StrokeCap.Round)
                    }
                }
                Key.Back, Key.Forward -> {
                    val dir = if (key == Key.Back) -1f else 1f
                    val tip = Offset(13f * u, 3.5f * u)
                    drawArc(ink, -90f, -dir * 305f, false, Offset(2.5f * u, 3.5f * u),
                        Size(21f * u, 21f * u), style = Stroke(1.8f * u, cap = StrokeCap.Round))
                    drawPath(Path().apply {
                        moveTo(tip.x + dir * 4.2f * u, tip.y)
                        lineTo(tip.x - dir * u, 0f)
                        lineTo(tip.x - dir * u, 7f * u)
                        close()
                    }, ink)
                }
            }
        }
        if (key == Key.Back || key == Key.Forward) {
            val size = with(androidx.compose.ui.platform.LocalDensity.current) { 10.dp.toSp() }
            Text("15", Modifier.offset(y = 1.dp), color = ink, fontSize = size, lineHeight = size,
                fontWeight = androidx.compose.ui.text.font.FontWeight.SemiBold)
        }
    }
}
