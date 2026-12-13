package com.isshoniband.v2.ui

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.indication
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.ripple
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp

@Composable
internal fun AppearanceSheet(mode: Int, onDismiss: () -> Unit) {
    val context = LocalContext.current.applicationContext
    val selected = LocalPalette.current
    val applyPalette: (Palette) -> Unit = { Appearance.tapPalette(context, it.id) }
    val choosePalette: (String, Int) -> Unit = { id, position -> Appearance.choosePalette(context, id, position) }
    // 这次打开面板时的展开状态与已保存的配色相互独立。
    var classicOpen by rememberSaveable { mutableStateOf(true) }
    var moreOpen by rememberSaveable { mutableStateOf(false) }
    SheetFrame("外观", onDismiss) {
        BoxWithConstraints(Modifier.weight(1f).fillMaxWidth()) {
            val font = LocalDensity.current.fontScale.coerceAtLeast(1f)
            val wide = maxWidth >= 560.dp || (maxWidth >= 516.dp && maxHeight < 360.dp)
            val controls: @Composable () -> Unit = {
                Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    Choices(listOf("跟随系统", "浅色", "深色"), mode) { Appearance.set(context, it) }
                    PalettePreview(selected)
                }
            }
            val picker: @Composable (Boolean) -> Unit = { inlineControls ->
                PaletteList(
                    selected, applyPalette, choosePalette,
                    classicOpen, { classicOpen = !classicOpen },
                    moreOpen, { moreOpen = !moreOpen },
                    header = if (inlineControls) controls else null
                )
            }
            if (wide) {
                val leftWidth = minOf((maxWidth - 16.dp) * 0.44f, maxWidth - 304.dp)
                Row(Modifier.fillMaxSize(), horizontalArrangement = Arrangement.spacedBy(16.dp)) {
                    Box(Modifier.width(leftWidth).verticalScroll(rememberScrollState()).padding(bottom = 12.dp)) {
                        controls()
                    }
                    Box(Modifier.weight(1f).fillMaxHeight()) {
                        picker(false)
                    }
                }
            } else if (maxHeight >= 356.dp + 48.dp * (font - 1f) && maxWidth >= 206.dp * font) {
                Column(Modifier.fillMaxSize(), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    controls()
                    Box(Modifier.weight(1f)) { picker(false) }
                }
            } else {
                // 分屏或大字模式下让预览一起滚动，给每行颜色留出完整高度。
                picker(true)
            }
        }
    }
}

@Composable
private fun PalettePreview(palette: Palette) {
    val hint = if (palette.secondaryName != null || ClassicPalettes.any { it.id == palette.id }) {
        "再点轮换搭配，长按直接选择"
    } else {
        "沿用旧版配色，长按色卡查看搭配"
    }
    Surface(
        shape = MaterialTheme.shapes.large, color = MaterialTheme.colorScheme.surface,
        modifier = Modifier.fillMaxWidth().clearAndSetSemantics {
            contentDescription = "配色预览，${palette.label}，第一拍重音，当前第二拍。$hint"
        }
    ) {
        Column(
            Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 10.dp),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            Row(
                horizontalArrangement = Arrangement.spacedBy(14.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                ColorSample(palette, Modifier.size(34.dp))
                Spacer(Modifier.width(1.dp).height(30.dp)
                    .background(MaterialTheme.colorScheme.outlineVariant))
                Box(Modifier.weight(1f)) {
                    BeatPads(count = 4, active = 1, accentEnabled = true, maxDiameter = 42.dp)
                }
            }
            Text(
                hint, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                textAlign = TextAlign.Center, modifier = Modifier.padding(top = 6.dp)
            )
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun PaletteList(
    selected: Palette, onSelect: (Palette) -> Unit, onChoose: (String, Int) -> Unit,
    classicOpen: Boolean, toggleClassic: () -> Unit,
    moreOpen: Boolean, toggleMore: () -> Unit,
    header: (@Composable () -> Unit)?
) {
    val scroll = rememberLazyListState()
    val minSpace = with(LocalDensity.current) { 96.dp.roundToPx() }
    LaunchedEffect(moreOpen) {
        if (moreOpen) {
            // 展开时只在下方放不下两排色卡的短屏上移动列表。
            val layout = scroll.layoutInfo
            val toggle = layout.visibleItemsInfo.firstOrNull { it.key == "more" }
            if (toggle != null && layout.viewportEndOffset - toggle.offset - toggle.size < minSpace) {
                scroll.animateScrollToItem(toggle.index)
            }
        } else if (scroll.canScrollBackward) {
            scroll.scrollToItem(0)
        }
    }
    val classicSelected = ClassicPalettes.any { it.id == selected.id }
    val extraSelected = SwatchRows.any { row -> row.shades.any { it.id == selected.id } }
    LazyColumn(Modifier.fillMaxSize(), state = scroll) {
        if (header != null) {
            item(key = "controls") { Box(Modifier.padding(bottom = 12.dp)) { header() } }
        }
        item(key = "classic") {
            PaletteHeader("经典配色", classicOpen, classicSelected, toggleClassic)
            if (classicOpen) {
                PaletteRow(ClassicPalettes, selected, onSelect, onChoose, last = true)
            }
            Spacer(Modifier.height(12.dp))
        }
        stickyHeader(key = "more") {
            PaletteHeader("更多颜色", moreOpen, extraSelected, toggleMore)
        }
        if (moreOpen) {
            itemsIndexed(SwatchRows, key = { _, row -> row.legacy.id }) { index, row ->
                PaletteRow(row.shades, selected, onSelect, onChoose, last = index == SwatchRows.lastIndex)
            }
        }
        item(key = "bottom") { Spacer(Modifier.height(18.dp)) }
    }
}

@Composable
private fun PaletteHeader(title: String, open: Boolean, active: Boolean, onClick: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    val status = if (open) "已展开" else "已收起"
    val shape = if (open) RoundedCornerShape(topStart = 22.dp, topEnd = 22.dp) else MaterialTheme.shapes.large
    val rotation by animateFloatAsState(if (open) 180f else 0f, label = "展开配色")
    Row(
        Modifier.fillMaxWidth().background(colors.background).clip(shape).background(colors.surface)
            .clickable(role = Role.Button, onClick = onClick)
            .semantics { stateDescription = status }
            .heightIn(min = 52.dp).padding(horizontal = 16.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(title, Modifier.weight(1f), style = MaterialTheme.typography.titleSmall)
        if (active && !open) {
            Text("使用中", style = MaterialTheme.typography.labelMedium, color = colors.onSurfaceVariant)
            Spacer(Modifier.width(6.dp))
        }
        Icon(Icons.Default.KeyboardArrowDown, null, Modifier.rotate(rotation), tint = colors.onSurfaceVariant)
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun PaletteRow(
    choices: List<Palette>, selected: Palette, onSelect: (Palette) -> Unit,
    onChoose: (String, Int) -> Unit, last: Boolean
) {
    val colors = MaterialTheme.colorScheme
    val selection = LocalPaletteSelection.current
    val bottom = if (last) 22.dp else 0.dp
    Row(
        Modifier.fillMaxWidth()
            .background(colors.surface, RoundedCornerShape(bottomStart = bottom, bottomEnd = bottom))
            .padding(bottom = if (last) 8.dp else 0.dp)
            .selectableGroup(),
        verticalAlignment = Alignment.CenterVertically
    ) {
        choices.forEach { base ->
            val palette = selection.show(base)
            val active = palette.id == selected.id
            var popupOpen by remember(base.id) { mutableStateOf(false) }
            val interaction = remember(base.id) { MutableInteractionSource() }
            Box(
                Modifier.weight(1f).height(48.dp)
                    .combinedClickable(
                        interactionSource = interaction,
                        indication = null,
                        role = Role.RadioButton,
                        onLongClickLabel = "查看搭配",
                        onLongClick = { popupOpen = true },
                        onClick = { onSelect(palette) }
                    )
                    .semantics {
                        contentDescription = palette.label
                        this.selected = active
                        if (active) stateDescription = "已选中，再点切换搭配"
                    },
                contentAlignment = Alignment.Center
            ) {
                val ring = if (active) Modifier.border(2.dp, colors.onSurface, CircleShape) else Modifier
                ColorSample(
                    palette,
                    Modifier.size(42.dp).then(ring).padding(5.dp)
                        .border(1.dp, colors.onSurface.copy(alpha = 0.08f), CircleShape)
                        .clip(CircleShape).indication(interaction, ripple(bounded = false))
                )
                if (popupOpen) {
                    PalettePopup(
                        options = selection.options(base.id),
                        selected = selected,
                        onChoose = { position ->
                            onChoose(base.id, position)
                            popupOpen = false
                        },
                        onDismiss = { popupOpen = false }
                    )
                }
            }
        }
        // 短行仍按五列对齐，不补色块或添加空白按钮。
        val remaining = PaletteColumns - choices.size
        if (remaining > 0) Spacer(Modifier.weight(remaining.toFloat()))
    }
}

/** 斜边从右上到左下。这里展示两种原色，明暗模式不会改变它们。 */
@Composable
internal fun ColorSample(palette: Palette, modifier: Modifier) {
    Canvas(modifier.clip(CircleShape)) {
        drawRect(palette.companion)
        drawPath(Path().apply {
            moveTo(0f, 0f)
            lineTo(size.width, 0f)
            lineTo(0f, size.height)
            close()
        }, palette.swatch)
    }
}
