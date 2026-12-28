package com.isshoniband.v2.ui

import android.view.View
import android.widget.Toast
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import com.isshoniband.v2.gp.*
import com.isshoniband.v2.sync.*
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive

/** The importer does not replace an existing selection until the first layout has succeeded. */
@Composable
internal fun ValidateGp(desk: GpDesk, source: GpSource, cancel: (String) -> Unit, accept: (GpFile) -> Unit) {
    val abort by rememberUpdatedState(cancel)
    val done by rememberUpdatedState(accept)
    val bridge = remember(source) {
        GpBridge(source.file, object : GpListener {
            private var settled = false
            override fun loaded(chart: GpChart) {
                if (settled) return
                val item = try { desk.files.accept(source, chart).info }
                catch (_: Exception) { return error("无法保存乐谱，请核对文件和剩余空间") }
                settled = true
                done(item)
            }
            override fun error(reason: String) {
                if (settled) return
                settled = true
                abort(reason)
            }
            override fun picked(bar: Int, beat: Int) = Unit
            override fun zoom(value: Int) = Unit
            override fun browse() = Unit
            override fun toggle() = Unit
            override fun missingBar() = Unit
        })
    }
    DisposableEffect(bridge) {
        onDispose { bridge.dispose(); source.discard() }
    }
    LaunchedEffect(bridge) { delay(25000); abort("读谱超时，请换一份文件或更新 Android 系统 WebView。") }
    Dialog(onDismissRequest = { abort("") }, properties = DialogProperties(dismissOnClickOutside = false)) {
        Surface(shape = MaterialTheme.shapes.extraLarge) {
            Box(Modifier.fillMaxWidth().height(180.dp)) {
                AndroidView(factory = { ctx ->
                    try { bridge.create(ctx, GpViewOptions()) }
                    catch (_: Exception) { abort("无法启动读谱组件，请启用或更新 Android 系统 WebView。"); View(ctx) }
                }, modifier = Modifier.fillMaxSize(), onReset = null, onRelease = { bridge.dispose() })
                Column(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.surface),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(12.dp, Alignment.CenterVertically)) {
                    CircularProgressIndicator()
                    Text("正在检查乐谱…")
                    TextButton(onClick = { abort("") }) { Text("取消") }
                }
            }
        }
    }
}

@Composable
internal fun GpPreview(desk: GpDesk, source: GpSource, close: () -> Unit) {
    val context = LocalContext.current
    val r = remember(desk, source) { GpReading(desk, source) { Toast.makeText(context, it, Toast.LENGTH_SHORT).show() } }
    val plan = remember { RoomPlan() }
    GpReader(r, null, ScoreRoom(plan, r.clock, r.display, false, true, false), close)
}

@Composable
internal fun GpReader(
    r: GpReading, state: SessionState?, room: ScoreRoom, onClose: () -> Unit,
    cancelPicker: () -> Unit = {}, roomMarks: (@Composable () -> Unit)? = null,
    content: @Composable ColumnScope.(ScorePanel) -> Unit = {}
) {
    val plan = room.plan
    val ctrl = r.desk.controller
    DisposableEffect(r) { onDispose { r.bridge.dispose(); r.source.discard() } }
    LaunchedEffect(r) {
        delay(25000)
        if (!r.loaded) r.error("读谱超时，请换一份文件或更新 Android 系统 WebView。")
    }
    LaunchedEffect(r, r.loaded, state?.practice, plan) { r.roomChanged(plan) }
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    LaunchedEffect(r, r.loaded, r.failure) {
        if (!r.loaded || r.failure.isNotEmpty()) return@LaunchedEffect
        lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
            while (isActive) {
                r.repaint()
                delay(if (r.local?.playing == true || r.syncRunning) 33 else 80)
            }
        }
    }
    val viewer = gpPanel(r, state, room, cancelPicker, roomMarks)
    val video = r.local
    val running = video?.playing ?: (plan.isPlaying && state?.clockReady == true)
    ScreenAwake(running || r.syncRunning)
    var confirm by remember(r) { mutableStateOf(false) }
    val exit: () -> Unit = {
        if (state != null && (r.mode == VideoMode.FREE || (r.local?.diff ?: 0L) != 0L)) confirm = true
        else onClose()
    }
    if (confirm) AlertDialog(onDismissRequest = { confirm = false },
        title = { Text("退出乐谱并恢复同步？") },
        text = { Text(if (r.mode == VideoMode.FREE) "本机乐谱将结束自由播放，伴奏不变。"
            else "本机乐谱的临时拍差将清除。原来的乐谱定位会保留。") },
        confirmButton = { TextButton(onClick = onClose) { Text("恢复同步并退出") } },
        dismissButton = { TextButton(onClick = { confirm = false }) { Text("继续看谱") } })
    ScoreViewer(file = null, timelineUs = { 0.0 }, playing = running, offsetUs = 0L,
        gestures = SoftwarePrefs.gestures, onExit = exit, playback = viewer.playback,
        marks = viewer.marks, gp = r) { closeMenu ->
        ScoreMenu(closeMenu, exit, room.host, plan.isPlaying, false, {}, Session::rewind,
            { if (Session.plan.value.isPlaying) Session.pause() else Session.play() }, viewer.playback,
            scoreTools = { GpTools(r) }) {
            if (ctrl != null && ctrl.loaded) Panel(inset = 12.dp) { TrackSoundSwitch(ctrl) }
            if (video != null) viewer.marks?.invoke()
            content(viewer)
        }
    }
    if (r.loaded && r.failure.isEmpty()) GpMenus(r, state, plan)
    if (r.desk.picking) {
        if (state != null && plan.isPlaying) LaunchedEffect(r) { r.desk.picking = false }
        else SheetFrame("选择 GP 乐谱", { r.desk.picking = false }, closeLabel = "返回") {
            GpLibraryList(r.desk, true, Modifier.weight(1f).fillMaxWidth(), r.desk.scope) { item ->
                if (r.desk.choose(item)) r.desk.open(r.desk.files.open(item))
            }
        }
    }
}

@Composable
private fun GpTools(r: GpReading) {
    val doc = r.doc ?: return
    if (!r.loaded) return
    val track = doc.chart.tracks.getOrNull(r.view.track) ?: return
    Panel {
        SettingRow("选择声部", Symbol.Person, detail = track.name) { r.pane = GpPane.Tracks }
        if (r.desk.isRoom && r.canNavigate) {
            PanelDivider()
            SettingRow("乐谱定位", Symbol.Align, value = if (r.aligned) "已对齐" else "待核对",
                enabled = !r.syncRunning, onClick = r::alignAt)
        }
        PanelDivider()
        SettingRow("乐谱设置", Symbol.Sliders, value = r.view.zoom.toString() + "%") { r.pane = GpPane.Settings }
    }
    if (r.manual.isNotEmpty()) Notice(r.manual + "，请手动翻谱。")
    if (track.active.isEmpty()) Notice("当前声部没有音符，可换一个声部。")
}

@Composable
internal fun GpPaper(
    r: GpReading, playback: ScorePlayback, sidebar: Boolean,
    deck: androidx.compose.ui.unit.Dp, permanent: Boolean
) {
    BoxWithConstraints(Modifier.fillMaxSize().background(Color.White)) {
        val system = WindowInsets.systemGestures.asPaddingValues()
        val upper = system.calculateTopPadding() + 4.dp
        val lower = system.calculateBottomPadding() + 4.dp
        val direction = androidx.compose.ui.platform.LocalLayoutDirection.current
        val w = (maxWidth - system.calculateLeftPadding(direction) - system.calculateRightPadding(direction) - 16.dp).value
        val h = (maxHeight - upper - lower).value
        val layout = SoftwarePrefs.layout(w >= h)
        val margins = remember(w, h, layout, permanent, playback.standalone) {
            safeControls(w.coerceAtLeast(1f), h.coerceAtLeast(1f), layout).pageInsets(permanent, playback.standalone)
        }
        val top = if (!sidebar && playback.ready && margins.top > 0) margins.top.dp + upper else 0.dp
        val bottom = when {
            !r.loaded -> 0.dp
            !playback.ready -> if (sidebar || permanent) 52.dp + lower else 0.dp
            sidebar -> deck + lower
            margins.bottom > 0 -> margins.bottom.dp + lower
            else -> 0.dp
        }
        val room = (maxHeight - 112.dp).coerceAtLeast(0.dp)
        val cap = top.coerceAtMost(room)
        Box(Modifier.fillMaxSize().padding(top = cap, bottom = bottom.coerceAtMost(room - cap))) {
            GpPage(r)
        }
    }
}

@Composable
private fun GpPage(r: GpReading) {
    Box(Modifier.fillMaxSize().background(Color.White)) {
        if (r.failure.isEmpty()) {
            AndroidView(factory = { ctx ->
                try { r.bridge.create(ctx, r.view) }
                catch (_: Exception) {
                    r.error("无法启动读谱组件，请启用或更新 Android 系统 WebView。")
                    View(ctx)
                }
            }, modifier = Modifier.fillMaxSize(), onReset = null, onRelease = { r.bridge.dispose() })
        }
        if (r.failure.isNotEmpty() || !r.loaded) {
            Column(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background).padding(16.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(10.dp, Alignment.CenterVertically)) {
                if (r.failure.isEmpty()) {
                    CircularProgressIndicator()
                    Text("正在排版…")
                } else Text(r.failure)
                TextButton(onClick = { r.desk.showing = null }) { Text(if (r.failure.isEmpty()) "取消" else "返回") }
            }
        }
    }
}
