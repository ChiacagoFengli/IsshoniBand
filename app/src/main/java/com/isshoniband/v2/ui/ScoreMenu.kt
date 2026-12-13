package com.isshoniband.v2.ui

import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.isshoniband.v2.sync.RoomPlan

/** 看谱和试手势共用这一列。收起只隐藏菜单，退出只切换视图。 */
@Composable
internal fun ScoreMenu(
    close: () -> Unit, exit: () -> Unit,
    host: Boolean, playing: Boolean,
    muted: Boolean, onMute: (Boolean) -> Unit,
    onStop: () -> Unit, onPlayPause: () -> Unit,
    content: @Composable ColumnScope.() -> Unit
) {
    Column(Modifier.fillMaxSize().padding(horizontal = 12.dp)) {
        Row(
            Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            TextButton(onClick = close, colors = textActionColors()) { Text("收起") }
            TextButton(onClick = exit, colors = textActionColors()) { Text("退出看谱") }
        }
        ScrollColumn(Modifier.fillMaxWidth().weight(1f), Modifier.padding(bottom = 12.dp),
            background = MaterialTheme.colorScheme.surface,
            verticalArrangement = Arrangement.spacedBy(10.dp)) {
            TransportControls(host, playing, compact = true, onStop = onStop, onPlayPause = onPlayPause)
            Panel(inset = 12.dp) {
                SwitchLine("视频静音", muted, onChange = onMute)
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
        RoomScrub(begin = { val was = playing; playing = false; was }, submit = { target, resume ->
            position.doubleValue = target.toDouble()
            playing = resume
        })
    }
    val toggle = { playing = !playing }
    val controls = ScorePlayback(true, position, 180_000_000L,
        com.isshoniband.v2.sync.RoomBookmarks(), null, seek, toggle) { delta ->
        position.doubleValue = (position.doubleValue + delta).coerceIn(0.0, 180_000_000.0)
    }
    ScoreViewer(null, { position.doubleValue }, playing, 0, SoftwarePrefs.gestures, exit, controls) { close ->
        ScoreMenu(close, exit, true, playing, mute, { mute = it },
            { playing = false; position.doubleValue = 0.0 }, toggle) {
            BeatDeck(plan, position, accent, { accent = !accent }, landscape = false, isHost = true)
            SupportingText("手势试用 · 这里的操作不会改变排练房设置。")
        }
    }
}
