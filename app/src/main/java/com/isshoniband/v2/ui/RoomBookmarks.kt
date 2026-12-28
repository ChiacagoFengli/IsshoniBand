package com.isshoniband.v2.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.isshoniband.v2.sync.BookmarkDraft
import com.isshoniband.v2.sync.Grid
import com.isshoniband.v2.sync.insideSong
import androidx.compose.ui.platform.LocalContext
import android.widget.Toast
import com.isshoniband.v2.sync.RoomBookmarks
import com.isshoniband.v2.sync.Session
import java.util.Locale

internal fun bookmarkTime(ms: Long): String =
    String.format(Locale.US, "%d:%02d.%03d", ms / 60_000, ms / 1000 % 60, ms % 1000)

@Composable
internal fun BookmarkSection(
    book: RoomBookmarks,
    host: Boolean,
    file: String,
    grid: Grid,
    solo: Boolean,
    picker: PracticePicker,
    endUs: Long,
    edit: (BookmarkDraft) -> Unit,
    local: LocalScoreBookmarks? = null
) {
    val count = book.items.size
    if (!host && count == 0) return
    var expanded by remember(file, book.presetName) { mutableStateOf(true) }
    val colors = MaterialTheme.colorScheme
    val context = LocalContext.current
    fun feedback(message: String?) {
        if (message != null) Toast.makeText(context, message, Toast.LENGTH_SHORT).show()
    }
    val toggle = if (count == 0) Modifier else Modifier.clickable(
        role = Role.Button, onClickLabel = if (expanded) "收起书签" else "展开书签"
    ) { expanded = !expanded }
    Row(
        Modifier.fillMaxWidth().padding(top = 4.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Row(
            Modifier.weight(1f).then(toggle).heightIn(min = 44.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            val title = if (local != null) local.title + "书签" else "书签"
            Text(if (count == 0) title else "$title · $count", style = MaterialTheme.typography.titleSmall)
            if (count > 0) {
                Icon(
                    Icons.Default.KeyboardArrowDown, null, Modifier.size(20.dp).rotate(if (expanded) 180f else 0f),
                    tint = colors.onSurfaceVariant
                )
            }
            if (book.presetName.isNotBlank()) {
                Text(
                    book.presetName, modifier = Modifier.weight(1f).padding(horizontal = 6.dp),
                    style = MaterialTheme.typography.bodySmall, color = colors.onSurfaceVariant,
                    maxLines = 1, overflow = TextOverflow.Ellipsis
                )
            }
        }
        if (host) {
            Button(
                colors = ButtonDefaults.buttonColors(containerColor = colors.secondary, contentColor = colors.onSecondary),
                border = buttonEdge(secondary = true), elevation = null,
                contentPadding = androidx.compose.foundation.layout.PaddingValues(horizontal = 14.dp, vertical = 6.dp),
                onClick = { feedback(if (local != null) local.add() else Session.addBookmark()) }
            ) {
                Icon(Icons.Default.Add, contentDescription = null, modifier = Modifier.size(17.dp))
                Spacer(Modifier.width(3.dp))
                Text("添加")
            }
        }
    }
    if (solo && count >= 1) PracticeControls(picker, book) { expanded = true }
    if (!expanded) return
    book.items.forEach { mark ->
        key(mark.id) {
            val fileUs = local?.target(mark)
            val time = if (fileUs != null && fileUs < 0L) "片头前" else bookmarkTime(mark.positionMs)
            val badge = when (mark.id) {
                picker.a -> "A"
                picker.b -> "B"
                else -> null
            }
            val selecting = solo && picker.picking != null
            val jump = if (!host) Modifier else Modifier
                .clip(MaterialTheme.shapes.small)
                .clickable(role = Role.Button, onClickLabel = if (selecting) "选为 ${picker.picking}" else "暂停并跳到 $time") {
                    when {
                        selecting -> picker.pick(mark.id, book, grid, endUs)
                        local != null -> feedback(local.jump(mark))
                        else -> feedback(Session.jumpToBookmark(mark.id))
                    }
                }
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Row(
                    Modifier.weight(1f).then(jump).heightIn(min = if (host) 48.dp else 40.dp),
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        time, style = MaterialTheme.typography.labelMedium,
                        color = if (host) colors.onPrimaryContainer else colors.onSurfaceVariant,
                        modifier = Modifier.background(
                            if (host) colors.primaryContainer else colors.surfaceVariant, CircleShape
                        ).then(if (host) Modifier.colorEdge(colors.primary, CircleShape) else Modifier)
                            .padding(horizontal = 10.dp, vertical = 5.dp)
                    )
                    Column(Modifier.weight(1f)) {
                        if (mark.name.isNotEmpty()) Text(
                            mark.name, style = MaterialTheme.typography.bodyMedium,
                            maxLines = 1, overflow = TextOverflow.Ellipsis
                        )
                        if (!(local?.target(mark) ?: mark.exactUs(grid)).insideSong(endUs)) SupportingText("超出当前时长")
                        if (mark.followsGrid) SupportingText(if (grid.singleBeat) "第 ${mark.bar} 拍" else "第 ${mark.bar} 小节 · 第 ${mark.beat?.coerceAtMost(grid.beatsPerBar)} 拍")
                    }
                    if (badge != null) {
                        Text(badge, style = MaterialTheme.typography.labelMedium, color = colors.onPrimary,
                            modifier = Modifier.background(colors.primary, CircleShape).padding(horizontal = 8.dp, vertical = 3.dp))
                    }
                }
                if (host) {
                    IconButton(onClick = { edit(BookmarkDraft(book.revision, mark)) }) {
                        Icon(
                            Icons.Default.Edit, "编辑书签 ${mark.name.ifBlank { time }}",
                            Modifier.size(18.dp), tint = colors.onSurfaceVariant
                        )
                    }
                }
            }
        }
    }
}
