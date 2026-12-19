package com.isshoniband.v2.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

@Composable
internal fun Panel(
    modifier: Modifier = Modifier,
    inset: Dp = 0.dp,
    content: @Composable ColumnScope.() -> Unit
) {
    Surface(
        modifier = modifier.fillMaxWidth(),
        shape = MaterialTheme.shapes.large,
        color = MaterialTheme.colorScheme.surface
    ) {
        Column(Modifier.padding(inset), content = content)
    }
}

@Composable
internal fun PanelDivider(start: Dp = 54.dp) {
    HorizontalDivider(
        modifier = Modifier.padding(start = start, end = 16.dp),
        color = MaterialTheme.colorScheme.outlineVariant,
        thickness = 0.5.dp
    )
}

@Composable
internal fun StableLoadingLine(loading: Boolean) {
    Box(Modifier.fillMaxWidth().height(4.dp)) {
        if (loading) androidx.compose.material3.LinearProgressIndicator(Modifier.fillMaxWidth())
    }
}

@Composable
internal fun SettingRow(
    title: String,
    symbol: Symbol? = null,
    detail: String = "",
    value: String = "",
    leading: (@Composable () -> Unit)? = null,
    selected: Boolean = false,
    enabled: Boolean = true,
    onClick: (() -> Unit)? = null
) {
    val colors = MaterialTheme.colorScheme
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .alpha(if (enabled) 1f else .46f)
            .then(if (selected) Modifier.background(colors.primary.copy(alpha = .18f))
                .semantics { this.selected = true } else Modifier)
            .then(if (onClick == null) Modifier else Modifier.clickable(enabled = enabled, role = Role.Button, onClick = onClick))
            .heightIn(min = 60.dp)
            .padding(horizontal = 16.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        if (leading != null || symbol != null) {
            Box(Modifier.size(24.dp), contentAlignment = Alignment.Center) {
                if (leading != null) leading()
                else if (symbol != null) BandIcon(symbol)
            }
            Spacer(Modifier.width(14.dp))
        }
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(title, style = MaterialTheme.typography.titleSmall)
            if (detail.isNotBlank()) {
                Text(detail, style = MaterialTheme.typography.bodySmall, color = colors.onSurfaceVariant)
            }
        }
        if (value.isNotBlank()) {
            Spacer(Modifier.width(6.dp))
            Text(
                value, style = MaterialTheme.typography.labelMedium, color = colors.onSurfaceVariant,
                maxLines = 1, overflow = TextOverflow.Ellipsis
            )
        }
        if (onClick != null) {
            Spacer(Modifier.width(4.dp))
            Icon(Icons.AutoMirrored.Filled.KeyboardArrowRight, null, Modifier.size(20.dp), tint = colors.onSurfaceVariant)
        }
    }
}

@Composable
internal fun SectionLabel(title: String, modifier: Modifier = Modifier) {
    Text(
        title, modifier = modifier.padding(start = 4.dp, top = 16.dp, bottom = 8.dp),
        style = MaterialTheme.typography.titleSmall,
        color = MaterialTheme.colorScheme.onSurface
    )
}

@Composable
internal fun SupportingText(text: String, modifier: Modifier = Modifier) {
    Text(
        text, modifier = modifier, style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant
    )
}

@Composable
internal fun Notice(text: String, error: Boolean = false) {
    val colors = MaterialTheme.colorScheme
    Surface(
        color = if (error) colors.errorContainer else colors.secondaryContainer,
        contentColor = if (error) colors.onErrorContainer else colors.onSecondaryContainer,
        shape = MaterialTheme.shapes.small,
        modifier = Modifier.fillMaxWidth().then(if (error) Modifier else Modifier.colorEdge(colors.secondary, MaterialTheme.shapes.small))
    ) {
        Text(
            text, style = MaterialTheme.typography.bodySmall,
            modifier = Modifier.padding(horizontal = 14.dp, vertical = 12.dp)
        )
    }
}

/** 等分的单选项。大字模式或分屏时按完整选项折行。 */
@Composable
internal fun Choices(
    labels: List<String>,
    selected: Int,
    enabled: Boolean = true,
    onSelect: (Int) -> Unit
) {
    val colors = MaterialTheme.colorScheme
    BoxWithConstraints(Modifier.fillMaxWidth()) {
        val longest = labels.maxOf { it.length }
        val minCell = maxOf(48.dp, with(LocalDensity.current) { (longest * 13).sp.toDp() } + 12.dp)
        val capacity = ((maxWidth - 8.dp) / minCell).toInt().coerceAtLeast(1)
        val lines = (labels.size + capacity - 1) / capacity
        val columns = (labels.size + lines - 1) / lines
        Column(
            Modifier.fillMaxWidth().clip(MaterialTheme.shapes.small)
                .background(colors.surfaceVariant).padding(4.dp).selectableGroup()
        ) {
            labels.indices.chunked(columns).forEach { indices ->
                Row(Modifier.fillMaxWidth()) {
                    indices.forEach { index ->
                        val active = index == selected
                        val fg = if (active) colors.onPrimary else colors.onSurface
                        Box(
                            Modifier.weight(1f)
                                .clip(RoundedCornerShape(10.dp))
                                .background(if (active) colors.primary else colors.surfaceVariant)
                                .then(if (active) Modifier.colorEdge(colors.primary, RoundedCornerShape(10.dp)) else Modifier)
                                .selectable(
                                    selected = active, enabled = enabled, role = Role.RadioButton,
                                    onClick = { onSelect(index) }
                                )
                                .heightIn(min = 42.dp)
                                .padding(horizontal = 2.dp, vertical = 7.dp),
                            contentAlignment = Alignment.Center
                        ) {
                            Text(
                                labels[index], style = MaterialTheme.typography.labelMedium,
                                color = if (enabled) fg else fg.copy(alpha = 0.64f),
                                textAlign = TextAlign.Center
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
internal fun ConfirmDeletion(
    kind: String,
    name: String,
    onDismiss: () -> Unit,
    onConfirm: () -> Unit
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("删除$kind？") },
        text = { Text("「$name」删除后无法恢复。", maxLines = 5, overflow = TextOverflow.Ellipsis) },
        confirmButton = {
            TextButton(colors = textActionColors(), onClick = onConfirm) { Text("删除", color = MaterialTheme.colorScheme.error) }
        },
        dismissButton = { TextButton(colors = textActionColors(), onClick = onDismiss) { Text("取消") } }
    )
}

@Composable
internal fun EmptyState(symbol: Symbol, title: String, detail: String) {
    val colors = MaterialTheme.colorScheme
    Panel {
        Column(
            Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 26.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Box(Modifier.size(58.dp).background(colors.primaryContainer, CircleShape).colorEdge(colors.primary, CircleShape), contentAlignment = Alignment.Center) {
                BandIcon(symbol, Modifier.size(29.dp), tint = colors.onPrimaryContainer)
            }
            Text(title, style = MaterialTheme.typography.titleMedium, textAlign = TextAlign.Center)
            Text(
                detail, color = colors.onSurfaceVariant, style = MaterialTheme.typography.bodySmall,
                textAlign = TextAlign.Center
            )
        }
    }
}
