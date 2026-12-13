package com.isshoniband.v2.ui

import android.content.res.Configuration
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ProvideTextStyle
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalAccessibilityManager
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.delay

/** 只在同一行避开悬浮按键，显隐时正文不会移动。 */
@Composable
internal fun Modifier.besideNavigationCapsule(roomDeck: Boolean = false): Modifier {
    if (LocalConfiguration.current.orientation != Configuration.ORIENTATION_LANDSCAPE) return this
    val diameter = if (roomDeck) roomCapsuleDiameter() else capsuleDiameter()
    val clearance = diameter + with(LocalDensity.current) { 16.dp + 28.sp.toDp() }
    val height = if (roomDeck) maxOf(52.dp, roomCapsuleInset(diameter) + diameter + 6.dp) else 52.dp
    return padding(start = clearance).heightIn(min = height)
}

@Composable
internal fun NavigationScaffold(
    title: @Composable () -> Unit,
    onBack: () -> Unit,
    backLabel: String = "返回",
    backDescription: String = backLabel,
    action: @Composable () -> Unit = {},
    bottomBar: @Composable () -> Unit = {},
    anchorToRoomDeck: Boolean = false,
    content: @Composable () -> Unit
) {
    androidx.activity.compose.BackHandler(onBack = onBack)
    val landscape = LocalConfiguration.current.orientation == Configuration.ORIENTATION_LANDSCAPE
    var visible by remember(landscape) { mutableStateOf(true) }
    var touching by remember(landscape) { mutableStateOf(false) }
    var releases by remember(landscape) { mutableIntStateOf(0) }
    val timeout = LocalAccessibilityManager.current?.calculateRecommendedTimeoutMillis(
        originalTimeoutMillis = 4000L, containsIcons = true, containsText = true, containsControls = true
    ) ?: 4000L
    LaunchedEffect(landscape, touching, releases, timeout) {
        if (landscape && !touching) {
            delay(timeout)
            visible = false
        }
    }

    val observeTouch = if (landscape) Modifier.pointerInput(Unit) {
        // 在子控件之前观察触摸。第一次点击仍交给原按钮或滑杆处理。
        awaitEachGesture {
            awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
            touching = true
            visible = true
            do {
                val event = awaitPointerEvent(PointerEventPass.Initial)
            } while (event.changes.any { it.pressed })
            touching = false
            releases++
        }
    } else Modifier

    val colors = MaterialTheme.colorScheme
    Scaffold(
        modifier = Modifier.fillMaxSize().then(observeTouch),
        contentWindowInsets = WindowInsets.safeDrawing,
        containerColor = colors.background,
        topBar = {
            if (!landscape) {
                Row(
                    Modifier.fillMaxWidth()
                        .windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Top + WindowInsetsSides.Horizontal))
                        .heightIn(min = 66.dp)
                        .padding(horizontal = 14.dp, vertical = 6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Surface(onClick = onBack, shape = CircleShape, color = colors.surface) {
                        Box(Modifier.size(42.dp), contentAlignment = Alignment.Center) {
                            Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = backDescription, modifier = Modifier.size(21.dp))
                        }
                    }
                    Column(Modifier.weight(1f)) {
                        ProvideTextStyle(MaterialTheme.typography.titleLarge, title)
                    }
                    action()
                }
            }
        },
        bottomBar = bottomBar
    ) { padding ->
        Box(Modifier.fillMaxSize().padding(padding).consumeWindowInsets(padding)) {
            content()
            if (landscape && visible && anchorToRoomDeck) {
                RoomLeaveCapsule(Modifier.matchParentSize(), backLabel, backDescription, onBack)
            } else if (landscape && visible) {
                Surface(
                    onClick = onBack,
                    shape = CircleShape,
                    shadowElevation = 3.dp,
                    color = colors.surface,
                    modifier = Modifier.align(Alignment.TopStart).padding(start = 16.dp, top = 8.dp)
                        .semantics { contentDescription = backDescription }
                ) {
                    val diameter = capsuleDiameter()
                    Row(
                        Modifier.padding(end = 12.dp).clearAndSetSemantics {},
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(3.dp)
                    ) {
                        // 正方形紧贴胶囊起始端。内圆、箭头与外弧共用同一个中心。
                        Canvas(Modifier.size(diameter)) {
                            drawCircle(colors.primaryContainer, size.minDimension / 2f - 4.dp.toPx())
                            val half = 6.dp.toPx()
                            val tip = center - Offset(half, 0f)
                            fun line(end: Offset) {
                                drawLine(colors.onPrimaryContainer, tip, end, 1.8.dp.toPx(), StrokeCap.Round)
                            }
                            line(center + Offset(half, 0f))
                            line(center + Offset(-0.08f * half, -0.92f * half))
                            line(center + Offset(-0.08f * half, 0.92f * half))
                        }
                        Text(backLabel, style = MaterialTheme.typography.labelMedium, maxLines = 1)
                    }
                }
            }
        }
    }
}

@Composable
private fun RoomLeaveCapsule(modifier: Modifier, label: String, description: String, onClick: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    val diameter = roomCapsuleDiameter()
    val inset = roomCapsuleInset(diameter)
    val fontScale = LocalDensity.current.fontScale
    BoxWithConstraints(modifier) {
        val deckStart = roomLandscapeDeckStart(maxWidth, maxHeight, fontScale)
        // 非点击 Surface 采用实际直径，避免最小触摸尺寸改变圆弧的位置。
        Surface(
            modifier = Modifier.align(Alignment.TopStart)
                .padding(start = deckStart + inset, top = RoomLandscapeTopPadding + inset)
                .height(diameter),
            shape = CircleShape,
            color = colors.surface,
            shadowElevation = 3.dp,
            border = BorderStroke(1.dp, colors.outlineVariant)
        ) {
            Row(
                Modifier.clip(CircleShape).clickable(role = Role.Button, onClick = onClick)
                    .semantics { contentDescription = description }
                    .padding(end = 12.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(3.dp)
            ) {
                Box(Modifier.size(diameter).clearAndSetSemantics {}, contentAlignment = Alignment.Center) {
                    Box(
                        Modifier.size(diameter - 8.dp).background(colors.surfaceVariant, CircleShape),
                        contentAlignment = Alignment.Center
                    ) {
                        Icon(
                            Icons.AutoMirrored.Filled.ArrowBack, contentDescription = null,
                            modifier = Modifier.size(17.dp), tint = colors.onSurface
                        )
                    }
                }
                Text(
                    label, Modifier.clearAndSetSemantics {}, color = colors.onSurface,
                    style = MaterialTheme.typography.labelMedium,
                    maxLines = 1, overflow = TextOverflow.Ellipsis
                )
            }
        }
    }
}

// 胶囊外弧与节拍器圆角的圆心相同。字体变大时只扩充内侧圆弧。
internal val RoomDeckCornerRadius = 28.dp
internal fun roomCapsuleInset(diameter: Dp) = RoomDeckCornerRadius - diameter / 2

@Composable
private fun roomCapsuleDiameter() = capsuleDiameter().coerceAtMost(RoomDeckCornerRadius * 2)

@Composable
private fun capsuleDiameter() = with(LocalDensity.current) {
    maxOf(36.dp, MaterialTheme.typography.labelMedium.lineHeight.toDp() + 10.dp)
}
