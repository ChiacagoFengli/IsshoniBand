package com.isshoniband.v2.ui

import android.content.res.Configuration
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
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
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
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

/** 固定导航按钮预留的区域，同时供节拍器标题和曲库页签使用。 */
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
    val colors = MaterialTheme.colorScheme
    Scaffold(
        modifier = Modifier.fillMaxSize(),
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
        BoxWithConstraints(Modifier.fillMaxSize().padding(padding).consumeWindowInsets(padding)) {
            val scale = LocalDensity.current.fontScale
            val anchored = landscape && anchorToRoomDeck &&
                roomLandscapeSplit(maxWidth, maxHeight, scale)
            if (!landscape) {
                content()
            } else if (anchored) {
                // 双栏的节拍器独立固定，导航和它共用圆角圆心。
                content()
                val diameter = roomCapsuleDiameter()
                val inset = roomCapsuleInset(diameter)
                NavigationCapsule(Modifier.align(Alignment.TopStart).padding(
                    start = roomLandscapeDeckStart(maxWidth, maxHeight, scale) + inset,
                    top = RoomLandscapeTopPadding + inset
                ), diameter, backLabel, backDescription, onBack)
            } else if (anchorToRoomDeck) {
                // 极矮、极窄窗口的节拍器会滚走，离开按钮独占固定行，不遮住滚动中的控件。
                Column(Modifier.fillMaxSize()) {
                    NavigationCapsule(Modifier.padding(start = 16.dp, top = 4.dp),
                        roomCapsuleDiameter(), backLabel, backDescription, onBack)
                    Box(Modifier.fillMaxWidth().weight(1f)) { content() }
                }
            } else {
                content()
                NavigationCapsule(Modifier.align(Alignment.TopStart).padding(start = 16.dp, top = 8.dp),
                    capsuleDiameter(), backLabel, backDescription, onBack)
            }
        }
    }
}

@Composable
private fun NavigationCapsule(
    modifier: Modifier, diameter: Dp, label: String, description: String, onClick: () -> Unit
) {
    val colors = MaterialTheme.colorScheme
    Surface(
        modifier = modifier.height(diameter),
        shape = CircleShape,
        color = colors.surface,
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
                    Modifier.size(diameter - 8.dp).background(colors.primaryContainer, CircleShape),
                    contentAlignment = Alignment.Center
                ) {
                    Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = null,
                        modifier = Modifier.size(17.dp), tint = colors.onPrimaryContainer)
                }
            }
            Text(label, Modifier.clearAndSetSemantics {}, color = colors.onSurface,
                style = MaterialTheme.typography.labelMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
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
