package com.isshoniband.v2.ui

import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.ScrollableState
import androidx.compose.foundation.gestures.animateScrollBy
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.layout.layout
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.launch

internal val ScrollGutter = 12.dp

// 宽度只取决于父级已留出的安全边距。滑块出现、消失或滚动时，都不重新排正文。
internal fun scrollInset(outer: Dp) = ScrollGutter - outer.coerceIn(0.dp, ScrollGutter)

internal fun needsPageRow(fullHeight: Int, minHeight: Int, viewport: Int, overflow: Int): Boolean =
    fullHeight >= minHeight && viewport > 0 && overflow != Int.MAX_VALUE &&
        overflow > (fullHeight - viewport).coerceAtLeast(0)

/** 复用父级空白，滑块只画在右侧专道。翻页键在独立底栏，不覆盖内容。 */
@Composable
private fun ScrollFrame(
    modifier: Modifier, scroll: ScrollableState, background: Color, outer: Dp, content: @Composable () -> Unit
) {
    val colors = MaterialTheme.colorScheme
    val scope = rememberCoroutineScope()
    fun pageSize() = when (scroll) {
        is ScrollState -> scroll.viewportSize
        is LazyListState -> scroll.layoutInfo.viewportSize.height
        else -> 0
    }
    val borrowed = ScrollGutter - scrollInset(outer)
    var fullHeight by remember { mutableIntStateOf(0) }
    val minimum = with(androidx.compose.ui.platform.LocalDensity.current) { 164.dp.roundToPx() }
    val footer by remember(scroll, minimum) { derivedStateOf {
        val overflow = when (scroll) {
            is ScrollState -> scroll.maxValue
            is LazyListState -> {
                val layout = scroll.layoutInfo
                val rows = layout.visibleItemsInfo
                if (rows.isEmpty()) 0
                else if (rows.size < layout.totalItemsCount) Int.MAX_VALUE - 1
                else rows.maxOf { it.offset + it.size } - rows.minOf { it.offset } +
                    layout.beforeContentPadding + layout.afterContentPadding - pageSize()
            }
            else -> 0
        }
        needsPageRow(fullHeight, minimum, pageSize(), overflow)
    } }
    val footerHeight = if (footer) 40.dp else 0.dp
    Box(modifier.onSizeChanged { fullHeight = it.height }.layout { measurable, constraints ->
        val margin = borrowed.roundToPx()
        val child = measurable.measure(constraints.offset(horizontal = margin * 2))
        layout((child.width - margin * 2).coerceAtLeast(0), child.height) { child.place(-margin, 0) }
    }.drawWithContent {
        drawContent()
        if ((!scroll.canScrollForward && !scroll.canScrollBackward) || size.height < 48.dp.toPx()) return@drawWithContent
        val visible = pageSize().coerceAtLeast(1)
        val (offset, total) = when (scroll) {
            is ScrollState -> scroll.value.toFloat() to visible + scroll.maxValue.toFloat()
            is LazyListState -> {
                val info = scroll.layoutInfo
                val rows = info.visibleItemsInfo
                if (rows.isEmpty()) return@drawWithContent
                val avg = (rows.last().offset + rows.last().size - rows.first().offset).toFloat() / rows.size
                (scroll.firstVisibleItemIndex * avg + scroll.firstVisibleItemScrollOffset) to
                    (avg * info.totalItemsCount + info.beforeContentPadding + info.afterContentPadding)
            }
            else -> return@drawWithContent
        }
        val track = size.height - footerHeight.toPx() - 12.dp.toPx()
        if (track < 20.dp.toPx()) return@drawWithContent
        val len = (visible / total.coerceAtLeast(1f) * track).coerceIn(18.dp.toPx(), track * .94f)
        val fraction = if (!scroll.canScrollForward) 1f else (offset / (total - visible).coerceAtLeast(1f)).coerceIn(0f, 1f)
        val top = 6.dp.toPx() + (track - len) * fraction
        val x = size.width - ScrollGutter.toPx() / 2f
        drawLine(colors.onSurface.copy(alpha = .36f), Offset(x, top), Offset(x, top + len), 3.dp.toPx(), StrokeCap.Round)
    }.padding(horizontal = ScrollGutter), propagateMinConstraints = true) {
        Box(Modifier.padding(bottom = footerHeight), propagateMinConstraints = true) { content() }
        if (footer && scroll.canScrollForward) {
            Box(Modifier.matchParentSize(), contentAlignment = Alignment.BottomCenter) {
                IconButton(
                    onClick = { scope.launch { scroll.animateScrollBy(pageSize() * .78f) } },
                    modifier = Modifier.size(40.dp).background(background, CircleShape)
                ) {
                    Icon(Icons.Default.KeyboardArrowDown, "向下翻页",
                        modifier = Modifier.size(25.dp).background(colors.surfaceVariant, CircleShape),
                        tint = colors.onSurface)
                }
            }
        }
    }
}

@Composable
internal fun ScrollColumn(
    modifier: Modifier = Modifier, inside: Modifier = Modifier,
    verticalArrangement: Arrangement.Vertical = Arrangement.Top,
    background: Color = MaterialTheme.colorScheme.background,
    outer: Dp = 0.dp,
    scroll: ScrollState = rememberScrollState(),
    content: @Composable ColumnScope.() -> Unit
) {
    ScrollFrame(modifier, scroll, background, outer) {
        Column(Modifier.fillMaxWidth().verticalScroll(scroll).then(inside), verticalArrangement, content = content)
    }
}

@Composable
internal fun ScrollList(
    modifier: Modifier, state: LazyListState = rememberLazyListState(),
    contentPadding: PaddingValues = PaddingValues(0.dp), outer: Dp = 0.dp, content: LazyListScope.() -> Unit
) {
    ScrollFrame(modifier, state, MaterialTheme.colorScheme.background, outer) {
        LazyColumn(Modifier.fillMaxSize(), state = state, contentPadding = contentPadding, content = content)
    }
}
