package com.isshoniband.v2.ui

import android.content.pm.ActivityInfo
import android.graphics.SurfaceTexture
import android.view.Surface
import android.view.TextureView
import android.widget.Toast
import androidx.activity.compose.BackHandler
import android.app.Activity
import android.content.ContextWrapper
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.*
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.isshoniband.v2.video.ScoreDecoder
import java.io.File

@Composable
internal fun ScoreViewer(
    file: File?,
    timelineUs: () -> Double,
    playing: Boolean,
    offsetUs: Long,
    gestures: Set<ScoreGesture>,
    onExit: () -> Unit,
    playback: ScorePlayback,
    menu: @Composable (close: () -> Unit) -> Unit
) {
    val context = LocalContext.current
    val activity = remember(context) {
        generateSequence(context) { (it as? ContextWrapper)?.baseContext }
            .filterIsInstance<Activity>().first()
    }
    val view = LocalView.current
    val owner = LocalLifecycleOwner.current
    var visible by remember { mutableStateOf(false) }
    var active by remember { mutableStateOf(false) }
    var buttons by remember { mutableStateOf(true) }
    var lastAction by remember { mutableIntStateOf(0) }
    fun showButtons() { buttons = true; lastAction++ }
    val close = remember { { visible = false; showButtons() } }
    LaunchedEffect(buttons, lastAction, visible, active) {
        if (active && buttons && !visible) {
            kotlinx.coroutines.delay(3000)
            buttons = false
        }
    }
    BackHandler { if (visible) close() else onExit() }
    DisposableEffect(activity, view, owner) {
        val orientation = activity.requestedOrientation
        val controller = WindowCompat.getInsetsController(activity.window, view)
        val behavior = controller.systemBarsBehavior
        val bars = WindowInsetsCompat.Type.systemBars()
        fun hideBars() {
            controller.systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
            controller.hide(bars)
        }
        activity.requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
        hideBars()
        val observer = LifecycleEventObserver { _, event ->
            when (event) {
                Lifecycle.Event.ON_START -> active = true
                Lifecycle.Event.ON_RESUME -> hideBars()
                Lifecycle.Event.ON_STOP -> active = false
                else -> Unit
            }
        }
        owner.lifecycle.addObserver(observer)
        onDispose {
            owner.lifecycle.removeObserver(observer)
            controller.systemBarsBehavior = behavior
            controller.show(bars)
            activity.requestedOrientation = orientation
        }
    }

    BoxWithConstraints(Modifier.fillMaxSize().background(Color.Black)) {
        val panel = (320 * LocalDensity.current.fontScale.coerceIn(1f, 1.3f)).dp
            .coerceAtMost(maxWidth * 0.62f)
        val inset by animateDpAsState(if (visible) panel else 0.dp, tween(210), label = "score panel")
        Box(
            Modifier.fillMaxSize().padding(start = inset).displayCutoutPadding(),
            contentAlignment = Alignment.Center
        ) {
            if (file == null) SampleScore()
            else if (active) key(file) { VideoScore(file, timelineUs, playing, offsetUs) }
        }
        // The transparent input layer keeps TextureView out of touch handling.
        Box(Modifier.matchParentSize().then(
            if (visible) Modifier.pointerInput(Unit) { detectTapGestures { close() } }
            else Modifier.scoreInput(gestures, onTap = { if (buttons) buttons = false else showButtons() }) {
                visible = true
                if (file == null) Toast.makeText(context, "已识别：" + it.label, Toast.LENGTH_SHORT).show()
            }
        ))
        Box(Modifier.fillMaxSize().padding(start = inset)
            .windowInsetsPadding(WindowInsets.displayCutout.union(WindowInsets.systemGestures))
            .padding(horizontal = 10.dp, vertical = 6.dp), contentAlignment = Alignment.BottomEnd) {
            if (visible) {
                ScoreTransport(playback, playing, close)
            } else {
                androidx.compose.animation.AnimatedVisibility(
                    visible = buttons, enter = fadeIn(tween(130)), exit = fadeOut(tween(170))
                ) {
                    ScoreFloating(playback, playing, { showButtons() }, { visible = true })
                }
            }
        }
        if (visible || inset > 0.dp) {
            Box(
                Modifier.fillMaxHeight().width(panel).offset(x = inset - panel)
                    .clipToBounds().background(MaterialTheme.colorScheme.surface)
                    .pointerInput(Unit) { detectTapGestures {} }
                    .displayCutoutPadding()
            ) { menu(close) }
        }
    }
}

@Composable
private fun VideoScore(file: File, timelineUs: () -> Double, playing: Boolean, offsetUs: Long) {
    val clock by rememberUpdatedState(timelineUs)
    val running by rememberUpdatedState(playing)
    val offset by rememberUpdatedState(offsetUs)
    var aspect by remember { mutableFloatStateOf(16f / 9f) }
    var failed by remember { mutableStateOf(false) }
    val listener = remember {
        object : TextureView.SurfaceTextureListener {
            private var worker: ScoreDecoder? = null
            override fun onSurfaceTextureAvailable(texture: SurfaceTexture, width: Int, height: Int) {
                worker?.close()
                worker = ScoreDecoder(file, Surface(texture), { clock() }, { offset }, { running },
                    { aspect = it }, { failed = true }).also { it.start() }
            }

            fun release() {
                worker?.close()
                worker = null
            }

            override fun onSurfaceTextureDestroyed(texture: SurfaceTexture): Boolean {
                release()
                return true
            }

            override fun onSurfaceTextureUpdated(texture: SurfaceTexture) = Unit
            override fun onSurfaceTextureSizeChanged(texture: SurfaceTexture, width: Int, height: Int) = Unit
        }
    }
    DisposableEffect(listener) { onDispose { listener.release() } }
    if (failed) {
        Text("无法显示这段视频，按返回键回到排练房", color = Color.White)
    } else {
        AndroidView(
            factory = { TextureView(it).apply { surfaceTextureListener = listener } },
            modifier = Modifier.aspectRatio(aspect)
        )
    }
}

@Composable
private fun SampleScore() {
    val ink = Color(0xff293344)
    val accent = MaterialTheme.colorScheme.primaryContainer
    Canvas(Modifier.aspectRatio(16f / 9f).background(Color(0xfffaf8f2))) {
        val u = size.width / 100
        val pitches = listOf(1, 3, 5, 4, 2, 1, 0, 2, 4, 6, 7, 5, 3, 1, 2, 0)
        repeat(3) { row ->
            val y = (9 + row * 17) * u
            if (row == 1) drawRect(accent, Offset(27.5f * u, y - 4 * u), Size(22.5f * u, 13 * u))
            repeat(5) { i ->
                val line = y + i * 1.2f * u
                drawLine(ink, Offset(5 * u, line), Offset(95 * u, line), 0.09f * u)
                val x = (5 + 22.5f * i) * u
                drawLine(ink, Offset(x, y), Offset(x, y + 4.8f * u), 0.14f * u)
            }
            repeat(16) { i ->
                val pitch = pitches[(i + row * 5) % 16]
                val center = Offset((7.8f + i * 5.625f) * u, y + (8 - pitch) * 0.6f * u)
                rotate(-20f, center) {
                    drawOval(ink, center - Offset(0.83f * u, 0.57f * u), Size(1.66f * u, 1.14f * u))
                }
                val dir = if (pitch < 4) 1f else -1f
                val base = center + Offset(dir * 0.72f * u, 0f)
                drawLine(ink, base, base - Offset(0f, dir * 4 * u), 0.15f * u)
            }
        }
    }
}
