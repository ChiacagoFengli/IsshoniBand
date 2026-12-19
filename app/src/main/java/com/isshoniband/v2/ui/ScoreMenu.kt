package com.isshoniband.v2.ui

import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.isshoniband.v2.sync.RoomPlan
import com.isshoniband.v2.sync.VideoMode
import com.isshoniband.v2.sync.stepTarget

/** 看谱和试手势共用这一列。收起只隐藏菜单，退出只切换视图。 */
@Composable
internal fun ScoreMenu(
    close: () -> Unit, exit: () -> Unit,
    host: Boolean, playing: Boolean,
    muted: Boolean, onMute: (Boolean) -> Unit,
    onStop: () -> Unit, onPlayPause: () -> Unit,
    playback: ScorePlayback, trial: Boolean = false,
    content: @Composable ColumnScope.() -> Unit
) {
    Column(Modifier.fillMaxSize().padding(horizontal = 12.dp)) {
        Row(
            Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            TextButton(onClick = close, colors = textActionColors()) { Text("全屏") }
            TextButton(onClick = exit, colors = textActionColors()) { Text(if (trial) "结束试用" else "退出视频模式") }
        }
        ScrollColumn(Modifier.fillMaxWidth().weight(1f), Modifier.padding(bottom = 12.dp),
            background = MaterialTheme.colorScheme.surface, outer = ScrollGutter,
            verticalArrangement = Arrangement.spacedBy(10.dp)) {
            VideoModeSwitch(playback.mode, playback.changeMode, Modifier.fillMaxWidth())
            if (playback.independent) {
                Text(if (host) "节拍器" else "节拍器 · 跟随主机", style = MaterialTheme.typography.titleSmall)
                SupportingText(when {
                    playback.mode == VideoMode.BEAT && !playing -> if (host) "先启动节拍器，再点画面上的播放键。" else "等主机开始，再点画面上的播放键。"
                    host -> "这里控制节拍器，视频用画面上的播放键。"
                    else -> "画面上的播放键只控制本机视频。"
                })
            }
            TransportControls(host, playing, compact = true, onStop = onStop, onPlayPause = onPlayPause)
            Panel(inset = 12.dp) {
                SwitchLine("视频声音", !muted) { onMute(!it) }
            }
            LocalAdjustVideo.current?.let { adjust ->
                FilledTonalButton(elevation = null, onClick = adjust, modifier = Modifier.fillMaxWidth()) { Text("调整画面") }
            }
            content()
        }
    }
}

@Composable
internal fun ScoreMenuDemo(exit: () -> Unit) {
    var playing by remember { mutableStateOf(false) }
    var mute by remember { mutableStateOf(false) }
    var accent by remember { mutableStateOf(true) }
    val position = remember { mutableDoubleStateOf(0.0) }
    val plan = remember(playing) {
        if (playing) com.isshoniband.v2.sync.PlanMath.planPlay(0, RoomPlan().grid, 0, 1) else RoomPlan()
    }
    LaunchedEffect(playing) {
        while (playing) {
            kotlinx.coroutines.delay(100)
            position.doubleValue = (position.doubleValue + 100_000.0) % 180_000_000.0
        }
    }
    val seek = remember {
        RoomScrub(allowed = { !playing }, submit = { target ->
            position.doubleValue = target.toDouble()
        })
    }
    val toggle = { playing = !playing }
    var mode by remember { mutableStateOf(VideoMode.SYNC) }
    val unlinked = mode != VideoMode.SYNC
    var diff by remember { mutableLongStateOf(0L) }
    val filePosition = remember { mutableDoubleStateOf(0.0) }
    var filePlaying by remember { mutableStateOf(false) }
    LaunchedEffect(unlinked, filePlaying) {
        while (unlinked && filePlaying) {
            kotlinx.coroutines.delay(100)
            filePosition.doubleValue = (filePosition.doubleValue + 100_000.0) % 180_000_000.0
        }
    }
    val fileSeek = remember { RoomScrub({ mode == VideoMode.FREE }) { filePosition.doubleValue = it.toDouble() } }
    val current = if (unlinked) filePosition else position
    val controls = ScorePlayback(true, current, 180_000_000L,
        com.isshoniband.v2.sync.RoomBookmarks(), null, if (unlinked) fileSeek else seek,
        { if (unlinked) filePlaying = !filePlaying else toggle() },
        { step, forward ->
            if (mode == VideoMode.BEAT) {
                val delta = step.beats(plan.grid) * if (forward) 1L else -1L
                val next = current.doubleValue + plan.grid.beatUs * delta
                if (next in 0.0..180_000_000.0) {
                    diff += delta
                    current.doubleValue = next
                }
            } else current.doubleValue = plan.grid.stepTarget(current.doubleValue.toLong(), step, forward,
                if (unlinked) filePlaying else playing, maximumUs = 180_000_000L).toDouble()
        },
        { next ->
            if (!unlinked) {
                filePosition.doubleValue = position.doubleValue
                filePlaying = playing
            }
            if (next == VideoMode.BEAT) {
                diff = kotlin.math.round((filePosition.doubleValue - position.doubleValue) / plan.grid.beatUs).toLong()
                filePosition.doubleValue = position.doubleValue + diff * plan.grid.beatUs
            }
            mode = next
        }, mode = mode, diff = diff)
    ScoreViewer(null, { current.doubleValue }, if (unlinked) filePlaying else playing, 0, SoftwarePrefs.gestures, exit, controls) { close ->
        ScoreMenu(close, exit, true, playing, mute, { mute = it },
            { playing = false; position.doubleValue = 0.0 }, toggle, controls, trial = true) {
            BeatDeck(plan, position, accent, { accent = !accent }, landscape = false, isHost = true)
            SupportingText("手势试用 · 这里的操作不会改变排练房设置。")
        }
    }
}
