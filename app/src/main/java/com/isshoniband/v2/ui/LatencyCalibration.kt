package com.isshoniband.v2.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.isshoniband.v2.audio.RehearsalPlayer
import com.isshoniband.v2.prefs.DevicePreset
import com.isshoniband.v2.prefs.LocalPrefs
import com.isshoniband.v2.prefs.PresetStore
import com.isshoniband.v2.sync.Clock
import com.isshoniband.v2.sync.Grid
import com.isshoniband.v2.sync.PlanState
import com.isshoniband.v2.sync.RoomPlan
import kotlinx.coroutines.delay

private class LocalTimeBase : RehearsalPlayer.TimeBase {
    @Volatile var current = RoomPlan()
    override fun plan() = current
    override fun offsetUs() = 0.0
    override fun ready() = true
}

private enum class Stage { INTRO, TAPPING, RESULT, PREVIEW }

@Composable
fun LatencyTestDialog(onDismiss: () -> Unit) {
    val context = LocalContext.current
    val prefs = remember { LocalPrefs(context) }
    val store = remember { PresetStore(context) }
    val original = remember { prefs.audioOffsetMs }
    val clock = remember { LocalTimeBase() }
    val player = remember { RehearsalPlayer().apply {
        timeBase = clock
        clickGain = prefs.metronomeVolume.coerceIn(10, 100) / 100f
    } }
    var stage by remember { mutableStateOf(Stage.INTRO) }
    var estimator by remember { mutableStateOf(LatencyEstimator()) }
    var progress by remember { mutableIntStateOf(0) }
    var startUs by remember { mutableLongStateOf(0L) }
    var draft by remember { mutableIntStateOf(original) }
    var before by remember { mutableStateOf(false) }
    var saving by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }

    fun stop() {
        clock.current = RoomPlan()
        startUs = 0L
    }

    val owner = LocalLifecycleOwner.current
    DisposableEffect(owner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_STOP && startUs != 0L) {
                stop()
                stage = if (stage == Stage.PREVIEW) Stage.RESULT else Stage.INTRO
            }
        }
        owner.lifecycle.addObserver(observer)
        onDispose {
            owner.lifecycle.removeObserver(observer)
            clock.current = RoomPlan()
            Thread({ player.release() }, "band-cal-teardown").start()
        }
    }

    val outputIssue by player.outputIssue.collectAsState()
    LaunchedEffect(outputIssue) {
        if (outputIssue != null) {
            stop()
            stage = Stage.INTRO
            saving = false
            error = "音频输出失败，请重新开始。"
        }
    }

    fun play(bpm: Int, offset: Int, leadMs: Long) {
        stop()
        error = null
        player.audioOffsetMs = offset
        player.accentEnabled = stage == Stage.PREVIEW
        try {
            if (player.outputIssue.value != null) player.retryOutput() else player.start()
            check(player.isStarted)
        } catch (_: Exception) {
            error = "无法启动音频，请检查输出设备后重试。"
            stage = Stage.INTRO
            return
        }
        startUs = Clock.nowUs() + (leadMs + offset) * 1000L
        clock.current = RoomPlan(
            epoch = startUs, state = PlanState.PLAYING, startAtHostUs = startUs,
            grid = Grid(bpm = bpm, beatsPerBar = 4, anchorUs = 0L, active = true)
        )
    }

    fun measure() {
        estimator = LatencyEstimator()
        progress = 0
        stage = Stage.TAPPING
        play(estimator.bpm, 0, 700L)
    }

    fun preview() {
        before = false
        stage = Stage.PREVIEW
        play(60, draft, 700L)
    }

    fun apply(name: String? = null) {
        stop()
        if (name != null) {
            store.saveDevice(DevicePreset(
                name = name, audioOffsetMs = draft, hapticOffsetMs = prefs.hapticOffsetMs
            ))
        }
        prefs.audioOffsetMs = draft
        onDismiss()
    }

    LaunchedEffect(stage, startUs) {
        if (stage == Stage.TAPPING) {
            val roundStart = startUs
            delay(25_000L)
            if (stage == Stage.TAPPING && startUs == roundStart) {
                stop()
                error = "稳定的跟拍样本不足。等听清节奏后再试。"
                stage = Stage.INTRO
            }
        }
    }

    val short = LocalConfiguration.current.screenHeightDp < 480
    val result = estimator.estimate
    val title = when (stage) {
        Stage.INTRO -> "延迟校准"
        Stage.TAPPING -> "跟拍校准"
        Stage.RESULT -> "确认补偿"
        Stage.PREVIEW -> "试听微调"
    }
    SettingsSheet(title, onDismiss, closeLabel = "关闭") {
        ScreenAwake(stage == Stage.TAPPING || stage == Stage.PREVIEW)
        key(stage) {
            when (stage) {
                Stage.INTRO -> {
                    error?.let { Notice(it, error = true) }
                    Panel(inset = 16.dp) {
                        Text("当前补偿  $original ms", style = MaterialTheme.typography.titleMedium)
                        Spacer(Modifier.height(8.dp))
                        SupportingText("戴上排练时用的耳机，跟着两组不同速度的拍声轻点。每组听稳了再开始，漏拍可以继续。")
                        Spacer(Modifier.height(8.dp))
                        SupportingText("建议值包含个人跟拍误差，只适用于当前输出设备。换主机无需重测。")
                    }
                    Spacer(Modifier.height(12.dp))
                    Button(elevation = null, onClick = { measure() }, border = buttonEdge(), modifier = Modifier.fillMaxWidth()) {
                        Text("跟拍校准")
                    }
                    TextButton(onClick = {
                        estimator = LatencyEstimator()
                        draft = original
                        preview()
                    }, colors = textActionColors(), modifier = Modifier.fillMaxWidth()) {
                        Text("从当前值试听微调")
                    }
                }
                Stage.TAPPING -> {
                    val roundStart = startUs
                    val round = estimator.round
                    val pad = MaterialTheme.colorScheme
                    Text("第 $round / 2 组  ·  ${estimator.bpm} BPM", style = MaterialTheme.typography.titleMedium)
                    SupportingText(if (round == 1) "只跟着拍声点，漏拍就等下一拍。" else "换慢速了，听稳后接着点。")
                    Spacer(Modifier.height(12.dp))
                    Surface(
                        color = pad.primary, contentColor = inkFor(pad.primary),
                        shape = MaterialTheme.shapes.large,
                        modifier = Modifier.fillMaxWidth().height(if (short) 92.dp else 180.dp)
                            .pointerInput(roundStart) {
                                awaitEachGesture {
                                    val down = awaitFirstDown()
                                    down.consume()
                                    if (stage != Stage.TAPPING || startUs != roundStart) return@awaitEachGesture
                                    // Android 触摸事件 uptimeMillis 和 Clock.nowUs() 均用 CLOCK_MONOTONIC。
                                    estimator.tap((down.uptimeMillis - roundStart / 1000L).toInt())
                                    progress = estimator.progress
                                    if (estimator.complete) {
                                        stop()
                                        val measured = estimator.estimate
                                        if (measured == null) {
                                            error = "两组拍点对不上，无法判断相差几拍。请重新跟拍或直接试听。"
                                            stage = Stage.INTRO
                                        } else {
                                            draft = measured.offsetMs
                                            stage = Stage.RESULT
                                        }
                                    } else if (round != estimator.round) {
                                        play(estimator.bpm, 0, 1500L)
                                    }
                                }
                            }
                    ) {
                        Box(contentAlignment = Alignment.Center) {
                            Text(if (progress == 0) "跟着拍声轻点" else "有效跟拍  $progress / ${LatencyEstimator.REQUIRED}",
                                style = MaterialTheme.typography.titleLarge)
                        }
                    }
                    TextButton(onClick = { stop(); stage = Stage.INTRO }, colors = textActionColors(),
                        modifier = Modifier.fillMaxWidth()) { Text("取消跟拍") }
                }
                Stage.RESULT, Stage.PREVIEW -> {
                    val listening = stage == Stage.PREVIEW
                    SheetColumns(
                        first = {
                            Panel(inset = 14.dp) {
                                if (listening) {
                                    Pulse(startUs, short)
                                    Text(if (before) "正在试听原值  $original ms" else "正在试听调整值  $draft ms")
                                    SupportingText("双圈对应重拍。拍声比闪光晚就加，早就减。调整后听几拍再判断。")
                                } else {
                                    Text("待应用  $draft ms", style = MaterialTheme.typography.headlineSmall)
                                    SupportingText("点下方应用才会保存，直接关闭会放弃本次调整。")
                                }
                                Spacer(Modifier.height(8.dp))
                                SupportingText("当前 $original ms" + (result?.let { "  ·  建议 ${it.offsetMs} ms" } ?: ""))
                                if (result != null) {
                                    SupportingText("跟拍${if (result.jitterMs <= 20) "稳定" else "略有波动"}  ·  偏差约 ${result.jitterMs} ms")
                                    if (result.offsetMs >= 750) {
                                        Notice("测得的延迟较大，可能跟错了一拍。建议重新跟拍，或试听确认后再应用。")
                                    }
                                }
                            }
                            Spacer(Modifier.height(10.dp))
                        },
                        second = {
                            if (listening) {
                                Panel(inset = 12.dp) {
                                    OffsetStepper(label = "调整值", value = draft, signed = false,
                                        max = 2500, bigStep = 100, smallStep = 10, fineStep = 1,
                                        onValueChange = {
                                            draft = it.coerceIn(0, 2500)
                                            before = false
                                            player.audioOffsetMs = draft
                                        })
                                    TextButton(onClick = {
                                        before = !before
                                        player.audioOffsetMs = if (before) original else draft
                                    }, enabled = original != draft, colors = textActionColors(),
                                        modifier = Modifier.fillMaxWidth()) {
                                        Text(if (before) "听调整值  $draft ms" else "听原值  $original ms")
                                    }
                                }
                            }
                            FilledTonalButton(elevation = null, onClick = {
                                if (listening) { stop(); stage = Stage.RESULT } else preview()
                            }, border = buttonEdge(secondary = true), modifier = Modifier.fillMaxWidth()) {
                                Text(if (listening) "结束试听" else "试听微调")
                            }
                            if (!listening) {
                                Button(elevation = null, onClick = { apply() }, border = buttonEdge(), modifier = Modifier.fillMaxWidth()) {
                                    Text("应用到本机")
                                }
                                TextButton(onClick = { saving = true }, colors = textActionColors(),
                                    modifier = Modifier.fillMaxWidth()) { Text("应用并保存为耳机预设") }
                                TextButton(onClick = { measure() }, colors = textActionColors(),
                                    modifier = Modifier.fillMaxWidth()) { Text("重新跟拍") }
                            }
                        }
                    )
                }
            }
        }
    }
    if (saving) {
        SaveDevicePresetDialog(devices = store.devices(), onSave = { apply(it) }, onDismiss = { saving = false })
    }
}

/** 固定在计划时刻闪光，补偿只改变播放器的音频时间轴。 */
@Composable
private fun Pulse(startUs: Long, short: Boolean) {
    val pulse = remember { mutableFloatStateOf(0f) }
    val accent = remember { mutableStateOf(false) }
    LaunchedEffect(startUs) {
        while (true) {
            withFrameNanos {
                val elapsed = Clock.nowUs() - startUs
                accent.value = elapsed >= 0 && elapsed / 1_000_000L % 4 == 0L
                pulse.floatValue = if (elapsed < 0) 0f else
                    (1f - (elapsed % 1_000_000L) / 220_000f).coerceAtLeast(0f)
            }
        }
    }
    val colors = MaterialTheme.colorScheme
    val light = colors.legible(colors.primary)
    Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
        Canvas(Modifier.size(if (short) 76.dp else 124.dp)) {
            val radius = size.minDimension / 2 - 2.dp.toPx()
            drawCircle(light.copy(alpha = .35f), radius, style = Stroke(2.dp.toPx()))
            val flash = light.copy(alpha = pulse.floatValue)
            drawCircle(flash, radius * .72f)
            if (accent.value) drawCircle(flash, radius, style = Stroke(4.dp.toPx()))
        }
    }
}
