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
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.launch

/** 提示依附于可视区域，不占正文高度。末页隐藏翻页箭头，滑块仍显示当前位置。 */
@Composable
private fun ScrollFrame(
    modifier: Modifier, scroll: ScrollableState, background: Color, content: @Composable () -> Unit
) {
    val colors = MaterialTheme.colorScheme
    val scope = rememberCoroutineScope()
    fun pageSize() = when (scroll) {
        is ScrollState -> scroll.viewportSize
        is LazyListState -> scroll.layoutInfo.viewportSize.height
        else -> 0
    }
    Box(modifier.drawWithContent {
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
        val track = size.height - 12.dp.toPx()
        val len = (visible / total.coerceAtLeast(1f) * track).coerceIn(18.dp.toPx(), track * .94f)
        val fraction = if (!scroll.canScrollForward) 1f else (offset / (total - visible).coerceAtLeast(1f)).coerceIn(0f, 1f)
        val top = 6.dp.toPx() + (track - len) * fraction
        val x = size.width - 2.dp.toPx()
        drawLine(colors.onSurface.copy(alpha = .36f), Offset(x, top), Offset(x, top + len), 3.dp.toPx(), StrokeCap.Round)
    }, propagateMinConstraints = true) {
        content()
        if (scroll.canScrollForward) {
            Box(Modifier.matchParentSize(), contentAlignment = Alignment.BottomCenter) {
                Box(Modifier.fillMaxWidth().height(29.dp).background(Brush.verticalGradient(
                    listOf(background.copy(alpha = 0f), background.copy(alpha = .9f)))))
                IconButton(
                    onClick = { scope.launch { scroll.animateScrollBy(pageSize() * .78f) } },
                    modifier = Modifier.size(40.dp)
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
    content: @Composable ColumnScope.() -> Unit
) {
    val scroll = rememberScrollState()
    ScrollFrame(modifier, scroll, background) {
        Column(Modifier.fillMaxWidth().verticalScroll(scroll).then(inside), verticalArrangement, content = content)
    }
}

@Composable
internal fun ScrollList(
    modifier: Modifier, state: LazyListState = rememberLazyListState(),
    contentPadding: PaddingValues = PaddingValues(0.dp), content: LazyListScope.() -> Unit
) {
    ScrollFrame(modifier, state, MaterialTheme.colorScheme.background) {
        LazyColumn(Modifier.fillMaxSize(), state = state, contentPadding = contentPadding, content = content)
    }
}
