package com.isshoniband.v2.ui

import android.content.pm.ActivityInfo
import android.graphics.SurfaceTexture
import android.view.Surface
import android.view.TextureView
import android.widget.Toast
import androidx.activity.compose.BackHandler
import android.app.Activity
import android.content.ContextWrapper
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.unit.IntSize
import androidx.compose.material3.Button
import androidx.compose.material3.TextButton
import androidx.compose.material3.Surface
import androidx.compose.foundation.shape.RoundedCornerShape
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
    mediaSong: String = "",
    marks: (@Composable () -> Unit)? = null,
    gp: GpReading? = null,
    menu: @Composable (close: () -> Unit) -> Unit
) {
    val context = LocalContext.current
    val activity = remember(context) {
        generateSequence(context) { (it as? ContextWrapper)?.baseContext }
            .filterIsInstance<Activity>().first()
    }
    val view = LocalView.current
    val owner = LocalLifecycleOwner.current
    val window = activity.window
    val realScore = file != null || gp != null
    var visible by remember(file, gp) { mutableStateOf(realScore && !SoftwarePrefs.startFullscreen) }
    var marksOpen by remember(file, playback.bookmarks.songId, marks != null, playback.independent) { mutableStateOf(false) }
    val store = remember(context) { com.isshoniband.v2.prefs.PresetStore(context) }
    var framing by remember(file, mediaSong) { mutableStateOf(
        if (file == null) VideoFraming() else VideoFraming.read(store.frame(file, mediaSong))
    ) }
    var candidate by remember(file, mediaSong) { mutableStateOf<VideoFraming?>(null) }
    var extent by remember { mutableStateOf(IntSize.Zero) }
    var mediaAspect by remember(file) { mutableFloatStateOf(16f / 9f) }
    var mediaSize by remember(file) { mutableStateOf(IntSize.Zero) }
    var gpDeckHeight by remember(gp) { mutableIntStateOf(0) }
    val framingNow = candidate ?: framing
    val adjust = { candidate = framing; marksOpen = false }
    var active by remember { mutableStateOf(false) }
    var buttons by remember { mutableStateOf(true) }
    var lastAction by remember { mutableIntStateOf(0) }
    fun showButtons() { buttons = true; lastAction++ }
    val close = { visible = false; marksOpen = false; showButtons() }
    val timeout = SoftwarePrefs.controlsSeconds
    val dragging = playback.seek.preview != null
    LaunchedEffect(buttons, lastAction, visible, active, marksOpen, candidate != null, timeout, dragging) {
        if (active && buttons && !dragging && !visible && !marksOpen && candidate == null && timeout > 0) {
            kotlinx.coroutines.delay(timeout * 1000L)
            buttons = false
        }
    }
    LaunchedEffect(gp?.requestMenu) {
        if (gp != null && gp.requestMenu > 0) visible = true
    }
    val back: () -> Unit = {
        when {
            candidate != null -> candidate = null
            marksOpen -> { marksOpen = false; showButtons() }
            !visible && realScore -> visible = true
            else -> onExit()
        }
    }
    BackHandler(onBack = back)
    DisposableEffect(activity, view, owner, window) {
        val orientation = activity.requestedOrientation
        val controller = WindowCompat.getInsetsController(window, view)
        val behavior = controller.systemBarsBehavior
        val bars = WindowInsetsCompat.Type.systemBars()
        fun hideBars() {
            controller.systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
            controller.hide(bars)
        }
        // 两种谱共用方向偏好。系统未切换方向时按实际可用窗口排版。
        if (!activity.isInMultiWindowMode) {
            activity.requestedOrientation = if (SoftwarePrefs.followOrientation) ActivityInfo.SCREEN_ORIENTATION_FULL_SENSOR
                else ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
        }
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
        val font = LocalDensity.current.fontScale
        val layout = scoreLayout(maxWidth.value, maxHeight.value, font)
        val panel = layout.menu.dp
        val sidebar = visible && candidate == null
        val inset = if (sidebar) panel else 0.dp
        val stage = Modifier.fillMaxSize()
            .padding(start = if (layout.side) inset else 0.dp, bottom = if (layout.side) 0.dp else inset)
            .displayCutoutPadding().clipToBounds()
        Box(stage.onSizeChanged { extent = it }, contentAlignment = Alignment.Center) {
            // 用原始画面计算平移边界，黑边不参与缩放。
            if (gp != null) {
                val deckDp = with(LocalDensity.current) { gpDeckHeight.toDp() }
                GpPaper(gp, playback, sidebar, deckDp, timeout == 0)
            } else Box(Modifier.aspectRatio(mediaAspect).onSizeChanged { mediaSize = it }.graphicsLayer {
                scaleX = framingNow.zoom
                scaleY = framingNow.zoom
                translationX = size.width * framingNow.x
                translationY = size.height * framingNow.y
            }, contentAlignment = Alignment.Center) {
                if (file == null) SampleScore()
                else if (active) key(file) { VideoScore(file, timelineUs, playing, offsetUs) { mediaAspect = it } }
            }
        }
        // 画面调整、书签和普通看谱各自接管手势，不在切换布局时销毁视频解码器。
        val input = when {
            candidate != null -> Modifier.pointerInput(file) {
                detectTransformGestures { focus, pan, zoom, _ ->
                    val origin = Offset((extent.width - mediaSize.width) * .5f, (extent.height - mediaSize.height) * .5f)
                    candidate = candidate?.change(mediaSize, focus - origin, pan, zoom)
                }
            }
            marksOpen -> Modifier.pointerInput(Unit) { detectTapGestures { marksOpen = false; showButtons() } }
            sidebar -> Modifier // 分栏下只允许用明确的全屏按钮进入全屏。
            else -> Modifier.scoreInput(gestures, page = gp, onTap = { if (buttons && timeout > 0) buttons = false else showButtons() }) {
                visible = true
                if (!realScore) Toast.makeText(context, "已识别：" + it.label, Toast.LENGTH_SHORT).show()
            }
        }
        if (gp == null || gp.loaded) Box(stage.then(input))
        if (gp?.browsing == true && gp.canNavigate && (gp.aligned || !gp.follows) && !marksOpen) {
            Box(stage.padding(6.dp), contentAlignment = Alignment.CenterEnd) {
                Button(onClick = gp::follow) { Text("回到当前拍") }
            }
        }
        if (candidate == null && (sidebar || marksOpen) && (playback.trackStartUs > 0 || playback.following)) {
            // 等待状态独立于可自动收起的浮动按钮。
            Box(stage.padding(10.dp), contentAlignment = Alignment.TopCenter) {
                ScoreEntryNotice(playback)
            }
        }
        Box(stage.windowInsetsPadding(WindowInsets.systemGestures)
            .padding(horizontal = 8.dp, vertical = 4.dp), contentAlignment = Alignment.BottomEnd) {
            when {
                candidate != null -> {
                    Surface(shape = RoundedCornerShape(22.dp), color = MaterialTheme.colorScheme.surface) {
                        Column(Modifier.padding(horizontal = 10.dp, vertical = 4.dp)) {
                            SupportingText("双指缩放 · 单指移动  ${(framingNow.zoom * 100).toInt()}%")
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                TextButton(onClick = { candidate = null; showButtons() }) { Text("取消") }
                                TextButton(onClick = { candidate = VideoFraming() }) { Text("还原") }
                                Button(elevation = null, onClick = {
                                    framing = framingNow
                                    if (file != null) store.setFrame(file, framing.encode())
                                    candidate = null
                                    showButtons()
                                }) { Text("完成") }
                            }
                        }
                    }
                }
                gp != null && !gp.loaded -> Unit
                gp != null && !playback.ready -> GpAwaitControls(gp, sidebar, buttons, close) { visible = true }
                sidebar -> Box(Modifier.onSizeChanged { if (gp != null) gpDeckHeight = it.height }) {
                    ScoreTransport(playback, playing, close)
                }
                marksOpen && marks != null -> {
                    Surface(modifier = Modifier.widthIn(max = 360.dp).heightIn(max = 400.dp),
                        shape = RoundedCornerShape(22.dp), color = MaterialTheme.colorScheme.surface) {
                        Column(Modifier.padding(horizontal = 12.dp, vertical = 4.dp)) {
                            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                                TextButton(onClick = { marksOpen = false; showButtons() }) { Text("收起") }
                            }
                            ScrollColumn(Modifier.fillMaxWidth().weight(1f, fill = false), outer = ScrollGutter) { marks() }
                        }
                    }
                }
                else -> ScoreOverlay(playback, playing, buttons, { showButtons() }, { visible = true },
                    if (marks == null) null else { { marksOpen = true } })
            }
        }
        if (sidebar) {
            val placement = if (layout.side) Modifier.align(Alignment.CenterStart).fillMaxHeight().width(panel)
                else Modifier.align(Alignment.BottomCenter).fillMaxWidth().height(panel)
            Box(placement.clipToBounds().background(MaterialTheme.colorScheme.surface)
                .pointerInput(Unit) { detectTapGestures {} }.displayCutoutPadding()) {
                CompositionLocalProvider(LocalAdjustVideo provides (if (file == null) null else adjust)) {
                    menu(close)
                }
            }
        }
    }
}

internal fun scoreEntryLabel(startUs: Double, positionUs: Double): String? {
    if (startUs <= 0 || positionUs >= startUs) return null
    val seconds = kotlin.math.ceil((startUs - positionUs) / 1_000_000.0)
    return "视频将在 ${fmtTime(seconds * 1_000_000.0)} 后进入"
}

@Composable
private fun ScoreEntryNotice(playback: ScorePlayback) {
    val label by remember(playback) {
        derivedStateOf(structuralEqualityPolicy()) {
            playback.entryLabel()
        }
    }
    label?.let {
        Text(it, color = Color.White, style = MaterialTheme.typography.labelMedium,
            modifier = Modifier.background(Color.Black.copy(alpha = .72f), RoundedCornerShape(18.dp))
                .padding(horizontal = 14.dp, vertical = 7.dp))
    }
}

internal val LocalAdjustVideo = staticCompositionLocalOf<(() -> Unit)?> { null }

internal data class ScoreLayout(val side: Boolean, val menu: Float)

internal fun scoreLayout(w: Float, h: Float, scale: Float): ScoreLayout {
    val target = 320f * scale.coerceIn(1f, 1.3f)
    val side = w >= target + 245f || w >= 460f && w > h * 1.3f
    return if (side) ScoreLayout(true, minOf(target, w * .52f))
    else ScoreLayout(false, minOf(h * .59f, maxOf(180f, h - w * 9f / 16f)))
}

internal data class VideoFraming(val zoom: Float = 1f, val x: Float = 0f, val y: Float = 0f) {
    fun change(size: IntSize, focal: Offset, pan: Offset, factor: Float): VideoFraming {
        if (size.width <= 0 || size.height <= 0 || !factor.isFinite()) return this
        val next = (zoom * factor).coerceIn(1f, 6f)
        val ratio = next / zoom
        val edge = (next - 1f) * .5f
        fun axis(old: Float, focus: Float, delta: Float, span: Int) =
            (old * ratio + (focus / span - .5f) * (1f - ratio) + delta / span).coerceIn(-edge, edge)
        return VideoFraming(next, axis(x, focal.x, pan.x, size.width), axis(y, focal.y, pan.y, size.height))
    }
    fun encode() = "$zoom,$x,$y"
    companion object {
        fun read(raw: String?): VideoFraming {
            val v = raw?.split(',')?.map { it.toFloatOrNull() ?: return VideoFraming() } ?: return VideoFraming()
            if (v.size != 3 || v.any { !it.isFinite() } || v[0] !in 1f..6f) return VideoFraming()
            val edge = (v[0] - 1f) * .5f
            return VideoFraming(v[0], v[1].coerceIn(-edge, edge), v[2].coerceIn(-edge, edge))
        }
    }
}

@Composable
private fun VideoScore(file: File, timelineUs: () -> Double, playing: Boolean, offsetUs: Long, onAspect: (Float) -> Unit) {
    val clock by rememberUpdatedState(timelineUs)
    val running by rememberUpdatedState(playing)
    val offset by rememberUpdatedState(offsetUs)
    val reportAspect by rememberUpdatedState(onAspect)
    var failed by remember { mutableStateOf(false) }
    val listener = remember {
        object : TextureView.SurfaceTextureListener {
            private var worker: ScoreDecoder? = null
            override fun onSurfaceTextureAvailable(texture: SurfaceTexture, width: Int, height: Int) {
                worker?.close()
                worker = ScoreDecoder(file, Surface(texture), { clock() }, { offset }, { running },
                    { if (it.isFinite() && it > 0f) reportAspect(it) }, { failed = true }).also { it.start() }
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
        Text("这段视频无法显示，请检查文件或更换分轨。", color = Color.White)
    } else {
        AndroidView(
            factory = { TextureView(it).apply { surfaceTextureListener = listener } },
            modifier = Modifier.fillMaxSize()
        )
    }
}

@Composable
internal fun SampleScore() {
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
