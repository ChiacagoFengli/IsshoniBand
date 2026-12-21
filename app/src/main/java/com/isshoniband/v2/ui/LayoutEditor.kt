package com.isshoniband.v2.ui

import android.app.Activity
import android.content.ContextWrapper
import android.content.pm.ActivityInfo
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import com.isshoniband.v2.sync.*

private data class DragGroup(val group: ControlGroup, val box: ControlBox)
private data class EditorState(val wide: ControlLayout, val tall: ControlLayout) {
    fun get(landscape: Boolean) = if (landscape) wide else tall
    fun put(landscape: Boolean, v: ControlLayout) = if (landscape) copy(wide = v) else copy(tall = v)
}

/** 编辑器不接触文件、音频或 Session。退出前仅持有两份内存草稿。 */
@Composable
internal fun LayoutEditor(close: () -> Unit) {
    val context = LocalContext.current
    val activity = remember(context) {
        generateSequence(context) { (it as? ContextWrapper)?.baseContext }.filterIsInstance<Activity>().first()
    }
    val view = LocalView.current
    var state by remember { mutableStateOf(EditorState(SoftwarePrefs.layout(true), SoftwarePrefs.layout(false))) }
    val history = remember { mutableStateListOf<EditorState>() }
    var menu by remember { mutableStateOf(true) }
    var edit by remember { mutableStateOf<ControlGroup?>(null) }
    var orientation by remember { mutableIntStateOf(ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE) }
    val canRotate = !activity.isInMultiWindowMode
    val bars = WindowInsetsCompat.Type.systemBars()
    DisposableEffect(activity, view) {
        val previous = activity.requestedOrientation
        val window = WindowCompat.getInsetsController(activity.window, view)
        val behavior = window.systemBarsBehavior
        window.systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        window.hide(bars)
        onDispose {
            window.systemBarsBehavior = behavior
            window.show(bars)
            activity.requestedOrientation = previous
        }
    }
    LaunchedEffect(orientation, canRotate) { if (canRotate) activity.requestedOrientation = orientation }
    BackHandler { if (!menu) menu = true else close() }

    val player = remember {
        val pos = mutableDoubleStateOf(66_000_000.0)
        val plan = RoomPlan(grid = Grid(182, 4), state = PlanState.PLAYING)
        ScorePlayback(true, pos, 222_000_000, RoomBookmarks(), null, RoomScrub({ false }, {}),
            {}, { _, _ -> }, {}, ScoreRoom(plan, pos, pos, true, false, true),
            mode = VideoMode.BEAT, diff = 1L)
    }
    Box(Modifier.fillMaxSize().background(Color.Black), contentAlignment = Alignment.Center) {
        SampleScore()
        Box(Modifier.fillMaxSize().background(Color.Black.copy(alpha = .22f))
            .clickable(interactionSource = null, indication = null) { menu = !menu })
        BoxWithConstraints(Modifier.fillMaxSize().displayCutoutPadding()
            .windowInsetsPadding(WindowInsets.systemGestures).padding(horizontal = 8.dp, vertical = 4.dp)) {
            val width = maxWidth.value
            val height = maxHeight.value
            val landscape = width >= height
            val draft = state.get(landscape)
            val geo = remember(width, height, draft) { safeControls(width, height, draft) }
            val density = LocalDensity.current.density
            var drag by remember(width, height) { mutableStateOf<DragGroup?>(null) }
            val conflict = drag?.let { geo.conflict(it.group, it.box) } == true
            fun update(layout: ControlLayout) {
                if (layout != draft) {
                    if (history.size >= 32) history.removeAt(0)
                    history.add(state)
                    state = state.put(landscape, layout)
                }
            }
            if (geo.valid) {
                for (group in ControlGroup.entries) key(group) {
                    val source = geo.boxes.getValue(group)
                    val moving = drag?.takeIf { it.group == group }
                    val box = moving?.box ?: source
                    val stroke = if (moving != null && conflict) Color(0xffff726f) else Color(0xffb8d9ff)
                    val dim = if (group == ControlGroup.PULSE && !draft.showPulse) .56f else 1f
                    val select = { edit = group }
                    Box(Modifier.controlBox(box).alpha(dim)
                        .border(2.dp, stroke, RoundedCornerShape(18.dp))
                        .clearAndSetSemantics {
                            contentDescription = "调整" + group.title
                            onClick { select(); true }
                        }) {
                        ScoreGroup(group, geo.layout[group], geo.split, player, true, {}, {}, {}, Modifier.fillMaxSize())
                        // 上层拦截点击，预览中的播放和切模式均不会执行。
                        Box(Modifier.fillMaxSize().clickable(onClick = select)
                            .pointerInput(geo, density) {
                                var delta = Offset.Zero
                                detectDragGestures(
                                    onDragStart = {
                                        delta = Offset.Zero
                                        drag = DragGroup(group, source)
                                    },
                                    onDragCancel = { drag = null },
                                    onDragEnd = {
                                        val item = drag
                                        if (item != null && item.group == group && !geo.conflict(group, item.box)) {
                                            update(geo.layout.change(group,
                                                item.box.place(geo.layout[group], width, height)))
                                        }
                                        drag = null
                                    }
                                ) { change, amount ->
                                    change.consume()
                                    delta += amount
                                    drag = DragGroup(group, source.at(source.x + delta.x / density,
                                        source.y + delta.y / density, width, height))
                                }
                            })
                    }
                }
            }
            if (drag != null) {
                EditorLabel(if (conflict) "位置重叠，松手撤回" else drag!!.group.title,
                    Modifier.align(Alignment.Center))
            } else if (menu || !geo.valid) {
                val top = if (landscape && width > 560) Alignment.TopEnd else Alignment.Center
                Surface(Modifier.align(top).widthIn(max = 380.dp).fillMaxWidth(),
                    color = ScoreInk.copy(alpha = .96f), contentColor = Color.White, shape = RoundedCornerShape(18.dp)) {
                    Column(Modifier.padding(horizontal = 6.dp, vertical = 4.dp)
                        .verticalScroll(rememberScrollState()), horizontalAlignment = Alignment.CenterHorizontally) {
                        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceEvenly) {
                            EditorButton("取消", action = close)
                            if (canRotate) EditorButton(if (landscape) "切竖屏" else "切横屏") {
                                orientation = if (landscape) ActivityInfo.SCREEN_ORIENTATION_SENSOR_PORTRAIT
                                    else ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
                            }
                            EditorButton("还原") { update(ControlLayout()) }
                            EditorButton("撤销", history.isNotEmpty()) { state = history.removeAt(history.lastIndex) }
                            EditorButton("完成", highlight = true) {
                                SoftwarePrefs.saveLayouts(state.wide, state.tall)
                                close()
                            }
                        }
                        Text(when {
                            !geo.valid -> "空间不足，请放大窗口后再编辑"
                            geo.layout != draft -> "窗口变小，暂用默认位置。调整后覆盖当前方向布局。"
                            else -> "拖动移位 · 点按调大小和透明度 · 点空白收起菜单"
                        }, color = Color(0xffd5deef), fontSize = 11.sp, lineHeight = 16.sp,
                            modifier = Modifier.padding(horizontal = 6.dp, vertical = 5.dp))
                    }
                }
            }
            edit?.let { group ->
                key(group, width, height) {
                    GroupSettings(group, geo, { edit = null }) { changed ->
                        update(changed)
                        edit = null
                        menu = true
                    }
                }
            }
        }
    }
}

@Composable
private fun EditorButton(text: String, enabled: Boolean = true, highlight: Boolean = false, action: () -> Unit) {
    TextButton(onClick = action, enabled = enabled, contentPadding = PaddingValues(horizontal = 5.dp),
        modifier = Modifier.sizeIn(minWidth = 44.dp, minHeight = 48.dp),
        colors = ButtonDefaults.textButtonColors(contentColor = if (highlight) Color(0xffaacfff) else Color.White,
            disabledContentColor = Color.White.copy(alpha = .4f))) {
        Text(text, fontSize = 13.sp)
    }
}

@Composable
private fun EditorLabel(label: String, modifier: Modifier) {
    Text(label, modifier.background(ScoreInk, RoundedCornerShape(14.dp))
        .padding(horizontal = 12.dp, vertical = 6.dp), color = Color.White, fontSize = 13.sp)
}

@Composable
private fun GroupSettings(
    group: ControlGroup, geo: ControlGeometry, cancel: () -> Unit, apply: (ControlLayout) -> Unit
) {
    val layout = geo.layout
    var placement by remember { mutableStateOf(layout[group]) }
    var show by remember { mutableStateOf(layout.showPulse) }
    val next = layout.change(group, placement).copy(showPulse = show)
    val fits = arrangeControls(geo.width, geo.height, next).valid
    AlertDialog(onDismissRequest = cancel, title = { Text(group.title) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                if (group == ControlGroup.PULSE) SwitchLine("全屏显示拍点", show) { show = it }
                Text("大小  ${placement.size}%")
                Slider(placement.size.toFloat(), { placement = placement.copy(size = it.toInt()) },
                    valueRange = 75f..140f, steps = 12, colors = sliderColors())
                Text("不透明度  ${placement.opacity}%")
                Slider(placement.opacity.toFloat(), { placement = placement.copy(opacity = it.toInt()) },
                    valueRange = 35f..100f, steps = 12, colors = sliderColors())
                if (fits) SupportingText("按钮触摸区保留最小尺寸，文字保留对比度。")
                else Text("当前大小会与另一组重叠或超出屏幕，请缩小或先移开。", color = MaterialTheme.colorScheme.error)
            }
        }, confirmButton = {
            TextButton(onClick = { apply(next) }, enabled = fits, colors = textActionColors()) { Text("应用") }
        }, dismissButton = { TextButton(onClick = cancel, colors = textActionColors()) { Text("取消") } })
}
