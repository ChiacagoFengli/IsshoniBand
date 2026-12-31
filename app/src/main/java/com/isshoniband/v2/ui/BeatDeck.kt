package com.isshoniband.v2.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.indication
import androidx.compose.foundation.clickable
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.saveable.rememberSaveable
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
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.Color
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
import com.isshoniband.v2.sync.beatAt
import kotlin.math.ceil

internal data class BeatReading(val active: Int, val caption: String, val count: Int = 4, val tempo: String = "")

/** 和音频共用 Grid。首拍前可以已经有音乐，界面不显示负小节。 */
internal fun readBeat(plan: RoomPlan, now: Double, timeMode: Boolean = false, showPosition: Boolean = false): BeatReading {
    val grid = plan.grid
    // 定位落在向下取整的微秒上。与进退拍及起播提示同一边界，音频仍按精确拍头调度。
    val beat = if (plan.isPlaying) grid.beatIndexAtOrBefore(now) else grid.beatAt(now.toLong())
    val turn = if (plan.loop == null) 0L else plan.turnAt(com.isshoniband.v2.sync.Clock.nowUs().toDouble())
    val music = plan.nominalEntry(turn)
    val started = plan.isPlaying && now >= plan.turnStart(turn)
    val hits = started && plan.clickAllowed(grid.beatTimeUs(beat), turn)
    // 单拍只有一个灯，亮一小段再熄灭，下一拍才能看出跳动。
    val count = grid.countAt(beat)
    val lit = count != 1 || now - grid.beatTimeUs(beat) < minOf(105_000.0, 30e6 / grid.speedAt(beat))
    val active = if (hits && lit) grid.posInBar(beat) else -1
    val caption = when {
        !showPosition && plan.state == PlanState.STOPPED -> "已停止"
        !showPosition && plan.state == PlanState.PAUSED -> if (timeMode) "已暂停 · ${fmtTime(now.coerceAtLeast(0.0))}" else "已暂停"
        plan.isPlaying && !started -> "准备起拍"
        !grid.active && !showPosition -> "节拍器已关"
        started && (now < music || (hits && beat < 0 && grid.totalCountInBeats > 0 && plan.loop == null)) -> {
            val entry = if (now < music) music else grid.anchorUs
            val left = ceil(grid.fractionalBeat(entry.toDouble()) - grid.fractionalBeat(now + 1.0)).toInt().coerceAtLeast(1)
            "预备 · $left 拍"
        }
        timeMode -> "练习 · ${fmtTime(now.coerceAtLeast(0.0))}"
        beat < 0 -> "前奏"
        grid.singleBeat && grid.changes.isEmpty() -> "第 ${beat + 1} 拍"
        showPosition -> "第 ${grid.barOf(beat)} 小节 · 第 ${grid.posInBar(beat) + 1} 拍"
        else -> "第 ${grid.barOf(beat)} 小节"
    }
    val tempo = if (grid.changes.isEmpty()) grid.tempoLabel
        else java.lang.String.format(java.util.Locale.US, "%.2f", grid.speedAt(beat)).removeSuffix(".00")
    return BeatReading(active, caption, count, tempo)
}

@Composable
internal fun BeatDeck(
    plan: RoomPlan,
    position: DoubleState,
    accentEnabled: Boolean,
    onToggleAccent: () -> Unit,
    landscape: Boolean,
    isHost: Boolean,
    modifier: Modifier = Modifier,
    embeddedControls: Boolean = false,
    metronomeOnly: Boolean = false,
    looping: Boolean = false
) {
    // 进度条每秒刷新约 30 次。只在拍点或阶段变化时重画面板。
    var timeMode by rememberSaveable(metronomeOnly) { mutableStateOf(metronomeOnly) }
    val reading by remember(plan, position, timeMode) {
        derivedStateOf(structuralEqualityPolicy()) { readBeat(plan, position.doubleValue, timeMode) }
    }
    val colors = MaterialTheme.colorScheme
    Surface(modifier.fillMaxWidth(), shape = MaterialTheme.shapes.extraLarge, color = colors.surface) {
        BoxWithConstraints(Modifier.fillMaxWidth()) {
            val pinned = embeddedControls && constraints.hasBoundedHeight
            val short = pinned && maxHeight < 285.dp
            val inset = if (maxWidth < 276.dp || short) 12.dp else 20.dp
            val compact = maxWidth < 280.dp || short
            val compactTransport = short || maxWidth < 264.dp
            val maxPadDiameter = when {
                !pinned -> 62.dp
                maxHeight > 580.dp -> 110.dp
                short -> (maxHeight - 185.dp).coerceIn(26.dp, 52.dp)
                else -> (maxHeight - 235.dp).coerceIn(50.dp, 82.dp)
            }
            val caption: @Composable () -> Unit = {
                Row(
                    Modifier.fillMaxWidth().then(if (pinned && landscape) Modifier.besideNavigationCapsule(roomDeck = true) else Modifier)
                        .clip(CircleShape).clickable(enabled = plan.isPlaying && plan.grid.active,
                            onClickLabel = if (!timeMode) "显示时间" else if (plan.grid.singleBeat) "显示拍数" else "显示小节") { timeMode = !timeMode }
                        .heightIn(min = if (pinned && !landscape) 44.dp else 28.dp),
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
                if (pinned || landscape) caption()
                if (pinned) Spacer(Modifier.weight(0.6f))
                TempoRow(
                    bpm = reading.tempo, active = plan.grid.active, single = reading.count == 1,
                    accentEnabled = accentEnabled, onToggle = onToggleAccent, compact = compact
                )
                if (pinned) Spacer(Modifier.weight(1f)) else Spacer(Modifier.height(14.dp))
                BeatPads(
                    count = reading.count.coerceIn(1, 12),
                    active = reading.active,
                    accentEnabled = reading.count > 1 && plan.grid.active && accentEnabled,
                    maxDiameter = maxPadDiameter
                )
                if (pinned) Spacer(Modifier.weight(1.5f)) else Spacer(Modifier.height(16.dp))
                if (pinned) {
                    TransportControls(isHost, plan.isPlaying, compact = compactTransport, looping = looping)
                } else if (!landscape) {
                    caption()
                }
            }
        }
    }
}

@Composable
private fun TempoRow(bpm: String, active: Boolean, single: Boolean, accentEnabled: Boolean, onToggle: () -> Unit, compact: Boolean) {
    val colors = MaterialTheme.colorScheme
    // 速度位数、单拍与重音开关切换时，保持拍灯和下方菜单原位。
    BoxWithConstraints(Modifier.fillMaxWidth().heightIn(min = if (compact) 48.dp else 70.dp),
        contentAlignment = Alignment.CenterStart) {
        val density = LocalDensity.current
        val minimumWidth = if (bpm.length > 3) 300.dp else 244.dp
        val shortLabel = maxWidth < minimumWidth * density.fontScale.coerceAtLeast(1f)
        val diameter = with(density) { maxOf(36.dp, MaterialTheme.typography.labelMedium.lineHeight.toDp() + 12.dp) }
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            BoxWithConstraints(Modifier.weight(1f).padding(end = 4.dp)) {
                val unit = with(density) { minOf(maxWidth * 0.105f, if (compact || shortLabel) 11.dp else 14.dp) }
                val number = with(density) {
                    minOf((maxWidth - unit * 2.6f - 4.dp) / (0.62f * bpm.length),
                        if (compact) 38.dp else 60.dp).coerceAtLeast(1.dp).toSp()
                }
                Row {
                    Text(
                        bpm, fontSize = number, lineHeight = number * 1.12f,
                        fontWeight = FontWeight.Bold, letterSpacing = number * -0.045f,
                        color = if (active) colors.onSurface else colors.onSurfaceVariant,
                        modifier = Modifier.alignByBaseline(), maxLines = 1
                    )
                    Spacer(Modifier.width(4.dp))
                    Text(
                        "BPM", color = colors.onSurfaceVariant, fontWeight = FontWeight.SemiBold,
                        fontSize = with(density) { unit.toSp() },
                        modifier = Modifier.alignByBaseline(), maxLines = 1
                    )
                }
            }
            if (single) {
                Text("单拍", style = MaterialTheme.typography.labelLarge, color = colors.onSurfaceVariant,
                    modifier = Modifier.background(colors.surfaceVariant, CircleShape).padding(14.dp, 8.dp))
                return@Row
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
                        .height(diameter).padding(end = 12.dp)
                        .clearAndSetSemantics {},
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(3.dp)
                ) {
                    EndDisc(diameter, tint) {
                        if (accentEnabled) {
                            Icon(Icons.Filled.Check, null, Modifier.size(16.dp), tint = tint)
                        } else {
                            Canvas(Modifier.size(16.dp)) {
                                drawCircle(colors.onSurfaceVariant, radius = size.width * 0.36f, style = Stroke(1.5.dp.toPx()))
                            }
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

internal fun beatPadRowCount(count: Int, widthDp: Float, maxDiameterDp: Float): Int =
    if (count >= 7 && widthDp / count < 32f && maxDiameterDp >= 48f) 2 else 1

@Composable
internal fun BeatPads(count: Int, active: Int, accentEnabled: Boolean, maxDiameter: Dp) {
    val colors = MaterialTheme.colorScheme
    val primaryEdge = colors.needsEdge(colors.primary)
    val secondaryEdge = colors.needsEdge(colors.secondary, colors.surfaceVariant)
    val firstNumber = colors.legible(colors.secondary, colors.surfaceVariant)
    val description = if (count == 1) "单拍" else if (active >= 0) "第 ${active + 1} 拍，共 $count 拍" else "每小节 $count 拍"
    BoxWithConstraints(
        modifier = Modifier.fillMaxWidth().height(maxDiameter * 1.22f)
            .clearAndSetSemantics { contentDescription = description },
        contentAlignment = Alignment.Center
    ) {
        // 一行放不下可读的两位数字时，按顺序分两行。每行的拍点同样大，尾行居中。
        val rows = beatPadRowCount(count, maxWidth.value, maxDiameter.value)
        val columns = (count + rows - 1) / rows
        val cell = minOf(maxWidth / columns, maxDiameter * 1.26f / rows, maxHeight / rows)
        val diameter = cell * 0.79f
        val digit = with(LocalDensity.current) { (diameter * if (count > 9) 0.38f else 0.45f).toSp() }
        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            repeat(rows) { row ->
                val firstIndex = row * columns
                val inRow = minOf(columns, count - firstIndex)
                Row(Modifier.width(cell * inRow)) {
                    repeat(inRow) { offset ->
                        val index = firstIndex + offset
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
                            if (count > 1 && diameter >= 17.dp) {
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
    }
}

@Composable
internal fun TransportControls(
    isHost: Boolean, playing: Boolean, compact: Boolean,
    looping: Boolean = false,
    onStop: () -> Unit = Session::rewind,
    onPlayPause: () -> Unit = { if (playing) Session.pause() else Session.play() }
) {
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
    BoxWithConstraints(Modifier.fillMaxWidth()) {
        val gap = if (compact) 8.dp else 12.dp
        val width = (maxWidth - gap) / 2
        val diameter = if (width < 118.dp) 48.dp else height
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(gap)) {
            val button = Modifier.weight(1f).height(diameter)
            TransportButton(button, diameter, neutral, onNeutral, if (looping) "回到 A 点" else "回到开头", onStop) {
                Canvas(Modifier.size(20.dp, 18.dp)) {
                    val bar = size.width * .15f
                    drawRect(onNeutral, size = androidx.compose.ui.geometry.Size(bar, size.height))
                    drawPath(Path().apply {
                        moveTo(size.width * .25f, center.y)
                        lineTo(size.width, 0f)
                        lineTo(size.width, size.height)
                        close()
                    }, onNeutral)
                }
            }
            TransportButton(
                button.colorEdge(primary, CircleShape), diameter, primary, onPrimary,
                if (playing) "暂停" else "播放", onPlayPause
            ) {
                if (playing) {
                    Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                        repeat(2) {
                            Box(Modifier.size(5.dp, 17.dp).background(onPrimary, RoundedCornerShape(1.dp)))
                        }
                    }
                } else {
                    Canvas(Modifier.size(16.dp, 18.dp)) {
                        drawPath(Path().apply {
                            moveTo(0f, 0f)
                            lineTo(size.width, center.y)
                            lineTo(0f, size.height)
                            close()
                        }, onPrimary)
                    }
                }
            }
        }
    }
}

@Composable
private fun TransportButton(
    modifier: Modifier, diameter: Dp, fill: Color, ink: Color,
    label: String, onClick: () -> Unit, glyph: @Composable () -> Unit
) {
    Surface(onClick = onClick, modifier = modifier, shape = CircleShape, color = fill, contentColor = ink) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            EndDisc(diameter, ink, glyph)
            BoxWithConstraints(Modifier.weight(1f).padding(end = 8.dp), contentAlignment = Alignment.Center) {
                val shown = if (label.length > 2 && maxWidth < 48.dp) (if (label.contains("A")) "A 点" else "起点") else label
                val font = with(LocalDensity.current) { minOf(15.sp.toDp(), maxWidth / (shown.length + 0.2f)).coerceAtLeast(1.dp).toSp() }
                Text(shown, style = MaterialTheme.typography.titleSmall, fontSize = font,
                    lineHeight = font * 1.3f, maxLines = 1)
            }
        }
    }
}

// 固定端部正方形与胶囊等高，文字宽度和按压状态不参与圆心计算。
@Composable
internal fun EndDisc(diameter: Dp, ink: Color, glyph: @Composable () -> Unit) {
    Box(Modifier.size(diameter).padding(4.dp).background(ink.copy(alpha = 0.10f), CircleShape),
        contentAlignment = Alignment.Center) { glyph() }
}
