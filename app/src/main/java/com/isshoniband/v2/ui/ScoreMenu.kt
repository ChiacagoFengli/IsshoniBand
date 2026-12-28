package com.isshoniband.v2.ui

import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.isshoniband.v2.sync.*

/** 看谱和试手势共用这一列。收起只隐藏菜单，退出只切换视图。 */
@Composable
internal fun ScoreMenu(
    close: () -> Unit, exit: () -> Unit,
    host: Boolean, playing: Boolean,
    muted: Boolean, onMute: (Boolean) -> Unit,
    onStop: () -> Unit, onPlayPause: () -> Unit,
    playback: ScorePlayback, trial: Boolean = false,
    scoreTools: (@Composable ColumnScope.() -> Unit)? = null,
    content: @Composable ColumnScope.() -> Unit
) {
    Column(Modifier.fillMaxSize().padding(horizontal = 12.dp)) {
        Row(
            Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            TextButton(onClick = close, colors = textActionColors()) { Text("全屏") }
            TextButton(onClick = exit, colors = textActionColors()) {
                Text(when {
                    trial -> "结束试用"
                    playback.standalone -> "返回曲库"
                    playback.isGp -> "退出 GP 模式"
                    else -> "退出视频模式"
                })
            }
        }
        ScrollColumn(Modifier.fillMaxWidth().weight(1f), Modifier.padding(bottom = 12.dp),
            background = MaterialTheme.colorScheme.surface, outer = ScrollGutter,
            verticalArrangement = Arrangement.spacedBy(10.dp)) {
            if (!playback.standalone && (playback.ready || !playback.isGp)) VideoModeSwitch(playback.mode, playback.changeMode, Modifier.fillMaxWidth())
            scoreTools?.invoke(this)
            if (!playback.standalone) {
                val subject = playback.kind.title
                Text(if (host) (if (playback.room.personal) "个人练习" else "全队播放")
                    else "房间节拍器 · 跟随主机", style = MaterialTheme.typography.titleSmall)
                if (playback.ready) SupportingText(when {
                    playback.following && !playing ->
                        if (host) "启动节拍器，" + subject + "会自动跟上。" else "等主机继续，" + subject + "会自动跟上。"
                    playback.following -> subject + "跟随房间启停，进退只调本机。切到自由可单独暂停。"
                    playback.mode == VideoMode.BEAT && !playing ->
                        if (host) "启动节拍器后，点画面上的播放键进场。" else "等主机起拍，再点本机播放进场。"
                    playback.mode == VideoMode.BEAT -> "点画面上的播放键进场，此后跟随房间启停。"
                    playback.mode == VideoMode.FREE -> "画面上的播放键只控制" + playback.localTitle + "。"
                    playback.practice != null -> "循环练习中，回到 A 点后停住。"
                    playback.rescue -> "画面上进退会自动切到对拍，只调整" + playback.localTitle + "。"
                    else -> "同步播放时，画面上进退可单独调整" + playback.localTitle + "。"
                })
                TransportControls(host, playing, compact = true, looping = playback.practice != null,
                    onStop = onStop, onPlayPause = onPlayPause)
                if (!playing && host) SupportingText(startHint(playback.room.plan.grid,
                    playback.room.plan.positionUs, playback.practice))
            }
            if (!playback.isGp) Panel(inset = 12.dp) {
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
    val duration = 180_000_000L
    var plan by remember { mutableStateOf(RoomPlan()) }
    var local by remember { mutableStateOf<IndependentVideo?>(null) }
    var mute by remember { mutableStateOf(false) }
    var accent by remember { mutableStateOf(true) }
    val position = remember { mutableDoubleStateOf(0.0) }
    val currentFile = remember { mutableDoubleStateOf(0.0) }
    fun publish(next: RoomPlan) {
        plan = next
        local = local?.roomChanged(next)
        position.doubleValue = next.positionUs.toDouble()
    }
    val toggle: () -> Unit = {
        val now = Clock.nowUs()
        publish(if (plan.isPlaying) PlanMath.planPause(plan, now, plan.epoch + 1)
            else PlanMath.planPlay(plan.positionUs, plan.grid, now, plan.epoch + 1))
    }
    LaunchedEffect(local, plan) {
        do {
            val now = Clock.nowUs()
            position.doubleValue = plan.videoTimeUs(now.toDouble())
            if (position.doubleValue >= duration) publish(PlanMath.planStop(plan, plan.epoch + 1))
            local?.let {
                currentFile.doubleValue = it.head(now, plan, 0.0).toDouble()
                if (it.playing && currentFile.doubleValue >= duration) local = it.seek(duration)
            }
            if (!plan.isPlaying && local?.playing != true) break
            kotlinx.coroutines.delay(33)
        } while (true)
    }
    fun detached(now: Long) = IndependentVideo.detach(plan, now.toDouble(), TrackTiming(), duration, plan.grid, null)
    val video = local
    val seek = remember {
        RoomScrub({ !plan.isPlaying }) { publish(PlanMath.planSeek(plan, it, plan.epoch + 1)) }
    }
    val fileSeek = remember {
        RoomScrub({ local?.mode == VideoMode.FREE }) { local = local?.seek(it, local?.playing == true, Clock.nowUs()) }
    }
    val current = if (video == null) position else currentFile
    val controls = ScorePlayback(true, current, duration, RoomBookmarks(), null,
        if (video == null) seek else fileSeek,
        {
            if (local != null) local = local?.toggle(Clock.nowUs(), 0, plan) else toggle()
        },
        { step, forward ->
            val now = Clock.nowUs()
            val active = local
            when {
                active != null -> local = active.move(step, forward, now, 0L, plan)
                plan.isPlaying -> local = detached(now).rescue(step, forward, now, plan, 0.0)
                else -> {
                    val target = plan.roomStep(plan.positionUs, step, forward, duration, null)
                    if (target is RoomStep.Move) publish(PlanMath.planSeek(plan, target.targetUs, plan.epoch + 1))
                }
            }
        },
        { next ->
            val now = Clock.nowUs()
            local = (local ?: detached(now)).switchTo(next, now, plan, 0.0, fromSync = local == null)
        },
        ScoreRoom(plan, position, position, host = true, personal = false, accent = accent),
        mode = video?.mode ?: VideoMode.SYNC, diff = video?.diff, trackStartUs = video?.timing?.scoreAt(0) ?: 0.0)
    ScoreViewer(null, { current.doubleValue }, video?.playing ?: plan.isPlaying, 0, SoftwarePrefs.gestures, exit, controls) { close ->
        ScoreMenu(close, exit, true, plan.isPlaying, mute, { mute = it },
            { publish(PlanMath.planStop(plan, plan.epoch + 1)) }, toggle, controls, trial = true) {
            BeatDeck(plan, position, accent, { accent = !accent }, landscape = false, isHost = true)
            SupportingText("手势试用 · 这里的操作不会改变排练房设置。")
        }
    }
}
