package com.isshoniband.v2.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.indication
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.ripple
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DoubleState
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.structuralEqualityPolicy
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.isshoniband.v2.sync.PlanState
import com.isshoniband.v2.sync.RoomPlan
import com.isshoniband.v2.sync.Session
import kotlin.math.ceil

private data class BeatReading(val active: Int, val caption: String)

/** 和音频共用 Grid。首拍前可以已经有音乐，界面不显示负小节。 */
private fun readBeat(plan: RoomPlan, now: Double): BeatReading {
    val grid = plan.grid
    val beat = grid.beatIndexAtOrBefore(now)
    val started = plan.isPlaying && now >= plan.positionUs
    val hits = started && plan.clickAllowed(grid.beatTimeUs(beat))
    val active = if (hits) grid.posInBar(beat) else -1
    val caption = when {
        plan.state == PlanState.STOPPED -> "已停止"
        plan.state == PlanState.PAUSED -> "已暂停"
        !started -> "准备起拍"
        !grid.active -> "节拍器已关"
        now < plan.musicFromUs -> {
            val left = ceil((plan.musicFromUs - now) / grid.beatUs).toInt().coerceAtLeast(1)
            "预备 · $left 拍"
        }
        beat < 0 -> "前奏"
        else -> "第 ${beat / grid.beatsPerBar.coerceAtLeast(1) + 1} 小节"
    }
    return BeatReading(active, caption)
}

@Composable
internal fun BeatDeck(
    plan: RoomPlan,
    position: DoubleState,
    accentEnabled: Boolean,
    onToggleAccent: () -> Unit,
    landscape: Boolean,
    isHost: Boolean,
    modifier: Modifier = Modifier
) {
    // 进度条每秒刷新约 30 次。只在拍点或阶段变化时重画面板。
    val reading by remember(plan, position) {
        derivedStateOf(structuralEqualityPolicy()) { readBeat(plan, position.doubleValue) }
    }
    val colors = MaterialTheme.colorScheme
    Surface(modifier.fillMaxWidth(), shape = MaterialTheme.shapes.extraLarge, color = colors.surface) {
        BoxWithConstraints(Modifier.fillMaxWidth()) {
            val pinned = landscape && constraints.hasBoundedHeight
            val short = pinned && maxHeight < 285.dp
            val inset = if (maxWidth < 276.dp || short) 12.dp else 20.dp
            val compact = maxWidth < 280.dp || short
            val compactTransport = short || maxWidth < 264.dp
            val maxPadDiameter = when {
                !pinned -> 62.dp
                short -> (maxHeight - 185.dp).coerceIn(26.dp, 52.dp)
                else -> (maxHeight - 235.dp).coerceIn(50.dp, 82.dp)
            }
            val caption: @Composable () -> Unit = {
                Row(
                    Modifier.fillMaxWidth().besideNavigationCapsule(roomDeck = true),
                    horizontalArrangement = if (landscape) Arrangement.End else Arrangement.Center,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Box(
                        Modifier.size(7.dp).background(
                            if (plan.isPlaying) colors.primary else colors.onSurfaceVariant, CircleShape
                        ).colorEdge(if (plan.isPlaying) colors.primary else colors.onSurfaceVariant, CircleShape)
                    )
                    Spacer(Modifier.width(7.dp))
                    Text(
                        reading.caption, color = if (plan.isPlaying) colors.onSurface else colors.onSurfaceVariant,
                        style = MaterialTheme.typography.labelLarge,
                        maxLines = 1, overflow = TextOverflow.Ellipsis
                    )
                }
            }
            Column(
                modifier = (if (pinned) Modifier.fillMaxSize() else Modifier.fillMaxWidth())
                    .padding(horizontal = inset)
                    .padding(top = if (landscape) 0.dp else 18.dp, bottom = if (short) 12.dp else 18.dp),
                horizontalAlignment = Alignment.CenterHorizontally
            ) {
                if (landscape) caption()
                if (pinned) Spacer(Modifier.weight(0.6f))
                TempoRow(
                    bpm = plan.grid.bpm, active = plan.grid.active,
                    accentEnabled = accentEnabled, onToggle = onToggleAccent, compact = compact
                )
                if (pinned) Spacer(Modifier.weight(1f)) else Spacer(Modifier.height(14.dp))
                BeatPads(
                    count = plan.grid.beatsPerBar.coerceIn(1, 12),
                    active = reading.active,
                    accentEnabled = plan.grid.active && accentEnabled,
                    maxDiameter = maxPadDiameter
                )
                if (pinned) Spacer(Modifier.weight(1.5f)) else Spacer(Modifier.height(16.dp))
                if (landscape) {
                    TransportControls(isHost, plan.isPlaying, compact = compactTransport)
                } else {
                    caption()
                }
            }
        }
    }
}

@Composable
private fun TempoRow(bpm: Int, active: Boolean, accentEnabled: Boolean, onToggle: () -> Unit, compact: Boolean) {
    val colors = MaterialTheme.colorScheme
    BoxWithConstraints(Modifier.fillMaxWidth()) {
        val density = LocalDensity.current
        val shortLabel = maxWidth < 244.dp * density.fontScale.coerceAtLeast(1f)
        val number = with(density) {
            minOf(maxWidth * 0.174f, if (compact) 38.dp else 60.dp).toSp()
        }
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Row(Modifier.weight(1f), verticalAlignment = Alignment.CenterVertically) {
                Text(
                    bpm.toString(), fontSize = number, lineHeight = number * 1.12f,
                    fontWeight = FontWeight.Bold, letterSpacing = number * -0.045f,
                    color = if (active) colors.onSurface else colors.onSurfaceVariant,
                    modifier = Modifier.alignByBaseline(), maxLines = 1
                )
                Spacer(Modifier.width(5.dp))
                Text(
                    "BPM", color = colors.onSurfaceVariant, fontWeight = FontWeight.SemiBold,
                    fontSize = if (compact || shortLabel) 11.sp else 14.sp,
                    modifier = Modifier.alignByBaseline(), maxLines = 1
                )
            }
            val tint = if (accentEnabled) colors.onSecondary else colors.onSurface
            val press = remember { MutableInteractionSource() }
            Box(
                // 触控范围保留 48dp。只在里面有底色的胶囊上绘制波纹。
                Modifier.heightIn(min = 48.dp)
                    .toggleable(
                        value = accentEnabled, role = Role.Switch,
                        interactionSource = press, indication = null,
                        onValueChange = { onToggle() }
                    )
                    .semantics { contentDescription = "本机首拍重音" },
                contentAlignment = Alignment.Center
            ) {
                Row(
                    modifier = Modifier
                        .background(if (accentEnabled) colors.secondary else colors.surfaceVariant, CircleShape)
                        .then(if (accentEnabled) Modifier.colorEdge(colors.secondary, CircleShape) else Modifier)
                        .clip(CircleShape)
                        .indication(press, ripple(color = tint))
                        .padding(horizontal = if (shortLabel) 9.dp else 13.dp, vertical = 9.dp)
                        .clearAndSetSemantics {},
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(5.dp)
                ) {
                    if (accentEnabled) {
                        Icon(Icons.Filled.Check, null, Modifier.size(16.dp), tint = tint)
                    } else {
                        Canvas(Modifier.size(16.dp)) {
                            drawCircle(colors.onSurfaceVariant, radius = size.width * 0.36f, style = Stroke(1.5.dp.toPx()))
                        }
                    }
                    Text(
                        if (shortLabel) "重音" else "首拍重音", color = tint,
                        style = MaterialTheme.typography.labelMedium, maxLines = 1
                    )
                }
            }
        }
    }
}

@Composable
internal fun BeatPads(count: Int, active: Int, accentEnabled: Boolean, maxDiameter: Dp) {
    val colors = MaterialTheme.colorScheme
    val primaryEdge = colors.needsEdge(colors.primary)
    val secondaryEdge = colors.needsEdge(colors.secondary, colors.surfaceVariant)
    val firstNumber = colors.legible(colors.secondary, colors.surfaceVariant)
    val description = if (active >= 0) "第 ${active + 1} 拍，共 $count 拍" else "每小节 $count 拍"
    BoxWithConstraints(
        modifier = Modifier.fillMaxWidth().clearAndSetSemantics { contentDescription = description },
        contentAlignment = Alignment.Center
    ) {
        val cell = minOf(maxWidth / count, maxDiameter * 1.26f)
        val diameter = cell * 0.79f
        val digit = with(LocalDensity.current) { (diameter * if (count > 9) 0.36f else 0.45f).toSp() }
        Row(Modifier.widthIn(max = cell * count).fillMaxWidth()) {
            repeat(count) { index ->
                val current = index == active
                val first = accentEnabled && index == 0
                Box(Modifier.weight(1f).height(cell * 0.96f), contentAlignment = Alignment.Center) {
                    Canvas(Modifier.size(cell * 0.96f)) {
                        val radius = diameter.toPx() / 2f
                        if (current) {
                            drawCircle(colors.primary, radius)
                            if (primaryEdge) drawCircle(colors.outline, radius, style = Stroke(1.dp.toPx()))
                            drawCircle(colors.primary, radius * 1.15f, style = Stroke(1.dp.toPx()))
                        } else {
                            drawCircle(colors.surfaceVariant, radius)
                            if (first) {
                                val width = minOf(2.dp.toPx(), radius * 0.22f)
                                if (secondaryEdge) {
                                    drawCircle(colors.outline, radius - width / 2f, style = Stroke(width + 1.6.dp.toPx()))
                                }
                                drawCircle(colors.secondary, radius - width / 2f, style = Stroke(width))
                            }
                        }
                    }
                    if (diameter >= 17.dp) {
                        Text(
                            (index + 1).toString(), maxLines = 1,
                            color = when {
                                current -> colors.onPrimary
                                first -> firstNumber
                                else -> colors.onSurfaceVariant
                            },
                            fontSize = digit, lineHeight = digit * 1.1f, fontWeight = FontWeight.Bold
                        )
                    }
                }
            }
        }
    }
}

@Composable
internal fun TransportControls(isHost: Boolean, playing: Boolean, compact: Boolean) {
    val colors = MaterialTheme.colorScheme
    val primary = colors.primary
    val onPrimary = colors.onPrimary
    val neutral = colors.surfaceVariant
    val onNeutral = colors.onSurface
    val height = if (compact) 48.dp else 62.dp
    if (!isHost) {
        Row(
            Modifier.fillMaxWidth().heightIn(min = 48.dp),
            horizontalArrangement = Arrangement.spacedBy(10.dp, Alignment.CenterHorizontally),
            verticalAlignment = Alignment.CenterVertically
        ) {
            BandIcon(Symbol.Radio, Modifier.size(21.dp), colors.legible(primary))
            Text(
                if (playing) "跟随主机播放" else "等待主机播放",
                color = onNeutral, style = MaterialTheme.typography.titleSmall
            )
        }
        return
    }
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(if (compact) 8.dp else 12.dp)) {
        val button = Modifier.weight(1f).height(height)
        Surface(
            onClick = Session::stop, modifier = button, shape = CircleShape,
            color = neutral, contentColor = onNeutral
        ) {
            Row(
                horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.CenterHorizontally),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Box(Modifier.size(15.dp).background(onNeutral, RoundedCornerShape(3.dp)))
                Text("停止", style = MaterialTheme.typography.titleSmall, maxLines = 1)
            }
        }
        Surface(
            onClick = { if (playing) Session.pause() else Session.play() },
            modifier = button.colorEdge(primary, CircleShape), shape = CircleShape, color = primary, contentColor = onPrimary
        ) {
            Row(
                horizontalArrangement = Arrangement.spacedBy(6.dp, Alignment.CenterHorizontally),
                verticalAlignment = Alignment.CenterVertically
            ) {
                if (playing) {
                    Row(Modifier.size(24.dp), verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(4.dp, Alignment.CenterHorizontally)) {
                        repeat(2) {
                            Box(Modifier.size(5.dp, 17.dp).background(onPrimary, RoundedCornerShape(1.dp)))
                        }
                    }
                } else {
                    Icon(Icons.Filled.PlayArrow, contentDescription = null, modifier = Modifier.size(24.dp))
                }
                Text(if (playing) "暂停" else "播放", style = MaterialTheme.typography.titleSmall, maxLines = 1)
            }
        }
    }
}
