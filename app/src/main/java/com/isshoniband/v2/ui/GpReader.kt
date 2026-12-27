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
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.window.DialogWindowProvider
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import com.isshoniband.v2.gp.GpPlay
import com.isshoniband.v2.gp.GpSource
import com.isshoniband.v2.sync.RoomPlan
import com.isshoniband.v2.sync.SessionState
import com.isshoniband.v2.sync.VideoMode
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive

@Composable
internal fun GpReader(
    desk: GpDesk, source: GpSource, room: SessionState?, plan: RoomPlan, onClose: () -> Unit
) {
    val context = LocalContext.current
    val reader = remember(desk, source) { GpReading(desk, source) {
        Toast.makeText(context, it, Toast.LENGTH_SHORT).show()
    } }
    val back: () -> Unit = {
        when {
            reader.pane != null -> reader.pane = null
            reader.full -> reader.full = false
            else -> onClose()
        }
    }
    DisposableEffect(reader) {
        onDispose {
            reader.bridge.dispose()
            source.discard()
        }
    }
    LaunchedEffect(reader) {
        delay(25000)
        if (!reader.loaded) reader.error("读谱超时，请换一份文件或更新 Android 系统 WebView。")
    }
    LaunchedEffect(room?.practice, plan.grid.beatsPerBar, plan.grid.effectiveBpm) {
        if (room != null && (room.practice != null || !reader.aligned && reader.play.mode == VideoMode.BEAT)) {
            reader.play = GpPlay()
            reader.follow()
        }
    }
    LaunchedEffect(plan.isPlaying) {
        if (plan.isPlaying) {
            reader.previewRoom = null
            if (reader.pane == GpPane.Align) reader.pane = null
        }
    }
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    LaunchedEffect(reader, reader.loaded, reader.failure) {
        if (!reader.loaded || reader.failure.isNotEmpty()) return@LaunchedEffect
        lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
            while (isActive) {
                reader.repaint()
                delay(if (reader.play.sinceUs != null || reader.syncRunning) 33 else 80)
            }
        }
    }
    Dialog(onDismissRequest = back, properties = DialogProperties(
        usePlatformDefaultWidth = false, dismissOnClickOutside = false, decorFitsSystemWindows = false
    )) {
        val view = LocalView.current
        val window = (view.parent as? DialogWindowProvider)?.window
        DisposableEffect(window, reader.full) {
            val system = window?.let { WindowCompat.getInsetsController(it, view) }
            val bars = WindowInsetsCompat.Type.systemBars()
            if (reader.full) {
                system?.systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
                system?.hide(bars)
            } else system?.show(bars)
            onDispose { if (reader.full) system?.show(bars) }
        }
        ScreenAwake(reader.play.sinceUs != null || reader.syncRunning)
        Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
            Column(Modifier.fillMaxSize().windowInsetsPadding(
                if (reader.full) WindowInsets.displayCutout else WindowInsets.safeDrawing
            )) {
                if (!reader.full) GpHeader(reader, onClose)
                Box(Modifier.weight(1f).fillMaxWidth().background(Color.White)) {
                    if (reader.failure.isEmpty()) {
                        AndroidView(
                            factory = { ctx ->
                                try { reader.bridge.create(ctx, reader.view) }
                                catch (_: Exception) {
                                    reader.error("无法启动读谱组件，请启用或更新 Android 系统 WebView。")
                                    View(ctx)
                                }
                            }, modifier = Modifier.fillMaxSize(), onReset = null,
                            onRelease = { reader.bridge.dispose() }
                        )
                    }
                    if (reader.failure.isNotEmpty() || !reader.loaded) {
                        Column(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background).padding(20.dp),
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.spacedBy(12.dp, Alignment.CenterVertically)) {
                            if (reader.failure.isEmpty()) {
                                CircularProgressIndicator()
                                Text("正在排版…")
                            } else Text(reader.failure)
                            TextButton(onClick = onClose) { Text(if (reader.failure.isEmpty()) "取消" else "返回") }
                        }
                    } else {
                        if (reader.full) {
                            FilledTonalButton(modifier = Modifier.align(Alignment.TopEnd).padding(6.dp),
                                onClick = { reader.full = false }) { Text("控制") }
                        }
                        if (reader.browsing && reader.canNavigate && (reader.aligned || !reader.play.follows)) {
                            Button(onClick = reader::follow, modifier = Modifier.align(Alignment.BottomCenter).padding(8.dp)) {
                                Text("回到当前拍")
                            }
                        }
                    }
                }
                if (reader.loaded && reader.failure.isEmpty()) {
                    GpControls(reader, room, plan)
                }
            }
        }
        if (reader.loaded && reader.failure.isEmpty()) GpMenus(reader, room, plan)
    }
}

@Composable
private fun GpHeader(r: GpReading, close: () -> Unit) {
    val track = r.doc?.chart?.tracks?.getOrNull(r.view.track)
    Row(Modifier.fillMaxWidth().padding(horizontal = 4.dp), verticalAlignment = Alignment.CenterVertically) {
        TextButton(onClick = close) { Text("返回") }
        TextButton(onClick = { r.pane = GpPane.Tracks }, enabled = r.loaded, modifier = Modifier.weight(1f)) {
            Text(if (track == null) "GP 乐谱" else "声部 · " + track.name, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        TextButton(onClick = { r.full = true }, enabled = r.loaded) { Text("全屏") }
        TextButton(onClick = { r.pane = GpPane.Settings }, enabled = r.loaded) { Text("设置") }
    }
}
