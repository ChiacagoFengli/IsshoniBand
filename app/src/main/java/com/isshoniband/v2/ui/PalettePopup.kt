package com.isshoniband.v2.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.border
import androidx.compose.foundation.indication
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.ripple
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.paneTitle
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntRect
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Popup
import androidx.compose.ui.window.PopupPositionProvider
import androidx.compose.ui.window.PopupProperties

@Composable
internal fun PalettePopup(
    options: List<Palette>, selected: Palette, onChoose: (Int) -> Unit, onDismiss: () -> Unit
) {
    val edge = with(LocalDensity.current) { 8.dp.roundToPx() }
    val gap = with(LocalDensity.current) { 4.dp.roundToPx() }
    val position = remember(edge, gap) { PalettePopupPosition(edge, gap) }
    val colors = MaterialTheme.colorScheme
    val shape = MaterialTheme.shapes.large
    Popup(
        popupPositionProvider = position,
        onDismissRequest = onDismiss,
        properties = PopupProperties(focusable = true)
    ) {
        Surface(
            modifier = Modifier.semantics { paneTitle = "配色搭配" },
            shape = shape,
            color = colors.surface,
            border = BorderStroke(1.dp, colors.outlineVariant)
        ) {
            Column(
                Modifier.selectableGroup().padding(6.dp),
                verticalArrangement = Arrangement.spacedBy(2.dp)
            ) {
                options.withIndex().chunked(3).forEach { row ->
                    Row(horizontalArrangement = Arrangement.spacedBy(2.dp)) {
                        row.forEach { (index, palette) ->
                            val active = palette == selected
                            val interaction = remember { MutableInteractionSource() }
                            Box(
                                Modifier.size(48.dp).selectable(
                                    selected = active,
                                    interactionSource = interaction,
                                    indication = null,
                                    role = Role.RadioButton,
                                    onClick = { onChoose(index) }
                                ).semantics { contentDescription = palette.label },
                                contentAlignment = Alignment.Center
                            ) {
                                val ring = if (active) Modifier.border(2.dp, colors.onSurface, CircleShape) else Modifier
                                ColorSample(
                                    palette,
                                    Modifier.size(42.dp).then(ring).padding(5.dp)
                                        .border(1.dp, colors.onSurface.copy(alpha = 0.28f), CircleShape)
                                        .clip(CircleShape).indication(interaction, ripple(bounded = false))
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

internal class PalettePopupPosition(private val edge: Int, private val gap: Int) : PopupPositionProvider {
    override fun calculatePosition(
        anchorBounds: IntRect,
        windowSize: IntSize,
        layoutDirection: LayoutDirection,
        popupContentSize: IntSize
    ): IntOffset {
        val above = anchorBounds.top - gap - popupContentSize.height
        val below = anchorBounds.bottom + gap
        val maxTop = windowSize.height - popupContentSize.height - edge
        val top = when {
            above >= edge -> above
            below <= maxTop -> below
            anchorBounds.top > windowSize.height - anchorBounds.bottom -> above
            else -> below
        }
        val left = anchorBounds.left + (anchorBounds.width - popupContentSize.width) / 2
        return IntOffset(
            fitBetweenEdges(left, windowSize.width, popupContentSize.width),
            fitBetweenEdges(top, windowSize.height, popupContentSize.height)
        )
    }

    private fun fitBetweenEdges(position: Int, windowSize: Int, contentSize: Int): Int {
        val max = (windowSize - contentSize).coerceAtLeast(0)
        val margin = edge.coerceAtMost(max / 2)
        return position.coerceIn(margin, max - margin)
    }
}
