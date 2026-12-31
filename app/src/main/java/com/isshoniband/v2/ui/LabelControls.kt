package com.isshoniband.v2.ui

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.Place
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import com.isshoniband.v2.sync.CaptionLengthRange
import com.isshoniband.v2.sync.LabelFunction
import kotlinx.coroutines.launch

@Composable
internal fun ColumnScope.LabelPages(positionFirst: Boolean, attributes: @Composable ColumnScope.() -> Unit,
                                    position: @Composable ColumnScope.() -> Unit) {
    val pages = rememberPagerState(initialPage = if (positionFirst) 1 else 0) { 2 }
    val scope = rememberCoroutineScope()
    val focus = LocalFocusManager.current
    LaunchedEffect(pages.isScrollInProgress) {
        if (pages.isScrollInProgress) focus.clearFocus()
    }
    HorizontalPager(pages, modifier = Modifier.fillMaxWidth().weight(1f), pageSpacing = 12.dp,
        verticalAlignment = Alignment.Top) { index ->
        ScrollColumn(Modifier.fillMaxSize(), Modifier.padding(top = 6.dp, bottom = 18.dp),
            outer = ScrollGutter, content = if (index == 0) attributes else position)
    }
    val colors = MaterialTheme.colorScheme
    HorizontalDivider(color = colors.outlineVariant)
    Row(Modifier.fillMaxWidth().selectableGroup().padding(vertical = 6.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        for (i in 0..1) {
            val chosen = pages.currentPage == i
            val fill = if (chosen) colors.primary else colors.surfaceVariant
            val ink = if (chosen) colors.onPrimary else colors.onSurfaceVariant
            Surface(Modifier.weight(1f).clip(CircleShape).selectable(selected = chosen, role = Role.Tab,
                onClick = {
                    focus.clearFocus()
                    scope.launch { pages.animateScrollToPage(i) }
                }).then(if (chosen) Modifier.colorEdge(fill, CircleShape) else Modifier),
                shape = CircleShape, color = fill, contentColor = ink) {
                Row(Modifier.heightIn(min = 48.dp).padding(vertical = 6.dp),
                    horizontalArrangement = Arrangement.spacedBy(6.dp, Alignment.CenterHorizontally),
                    verticalAlignment = Alignment.CenterVertically) {
                    Icon(if (i == 0) Icons.Default.Edit else Icons.Default.Place, null, Modifier.size(20.dp))
                    Text(if (i == 0) "属性" else "定位", style = MaterialTheme.typography.titleSmall)
                }
            }
        }
    }
}

@Composable
internal fun LabelFunctionChoice(personal: Boolean, selected: LabelFunction, choose: (LabelFunction) -> Unit) {
    val left = if (personal) LabelFunction.AUDIO else LabelFunction.METER
    val right = if (personal) LabelFunction.TEXT else LabelFunction.TEMPO
    val plain = selected == LabelFunction.PLAIN
    Row(Modifier.fillMaxWidth().heightIn(min = 52.dp), verticalAlignment = Alignment.CenterVertically) {
        Text("标签功能", Modifier.weight(1f), style = MaterialTheme.typography.titleSmall)
        if (plain) SupportingText("普通标签")
        else ActionPill({ choose(LabelFunction.PLAIN) }) { Text("改为普通标签") }
    }
    Choices(if (personal) listOf("音频标记", "文字提示") else listOf("变拍", "变速"),
        when (selected) { left -> 0; right -> 1; else -> -1 }) { choose(if (it == 0) left else right) }
}

@Composable
internal fun CaptionDuration(value: String, beats: Boolean, change: (String) -> Unit, unit: (Boolean) -> Unit) {
    val count = value.toIntOrNull()
    val focus = LocalFocusManager.current
    val stepper: @Composable () -> Unit = {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(3.dp),
            verticalAlignment = Alignment.CenterVertically) {
            fun step(delta: Int) {
                focus.clearFocus()
                change(((count ?: 0) + delta).coerceIn(CaptionLengthRange).toString())
            }
            ActionPill({ step(-1) }, Modifier.size(48.dp), enabled = (count ?: 0) > 1,
                contentPadding = PaddingValues(0.dp)) { Text("−") }
            OutlinedTextField(value, { if (it.length <= 4 && it.all { c -> c in '0'..'9' }) change(it) },
                modifier = Modifier.weight(1f), singleLine = true, colors = fieldColors(),
                isError = count !in CaptionLengthRange, label = { Text("时长") },
                textStyle = MaterialTheme.typography.bodyLarge.copy(textAlign = androidx.compose.ui.text.style.TextAlign.Center),
                keyboardOptions = androidx.compose.foundation.text.KeyboardOptions(
                    keyboardType = androidx.compose.ui.text.input.KeyboardType.Number,
                    imeAction = androidx.compose.ui.text.input.ImeAction.Done))
            ActionPill({ step(1) }, Modifier.size(48.dp), enabled = (count ?: 0) < CaptionLengthRange.last,
                contentPadding = PaddingValues(0.dp)) { Text("＋") }
        }
    }
    val units: @Composable () -> Unit = { Choices(listOf("秒", "拍"), if (beats) 1 else 0) {
        focus.clearFocus()
        unit(it == 1)
    } }
    BoxWithConstraints(Modifier.fillMaxWidth()) {
        val scale = LocalDensity.current.fontScale.coerceAtLeast(1f)
        if (maxWidth >= 289.dp + 58.dp * (scale - 1f)) {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalAlignment = Alignment.CenterVertically) {
                Box(Modifier.weight(1f)) { stepper() }
                Box(Modifier.width(108.dp)) { units() }
            }
        } else Column(verticalArrangement = Arrangement.spacedBy(6.dp)) { stepper(); units() }
    }
    if (count !in CaptionLengthRange) Text("显示时长请输入 1 至 9999 的整数", color = MaterialTheme.colorScheme.error)
}
