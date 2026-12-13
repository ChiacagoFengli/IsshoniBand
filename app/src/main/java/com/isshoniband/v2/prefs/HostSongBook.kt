package com.isshoniband.v2.prefs

import com.isshoniband.v2.sync.BookmarkDraft
import com.isshoniband.v2.sync.Grid
import com.isshoniband.v2.sync.MaxBookmarkMs
import com.isshoniband.v2.sync.RoomBookmarks
import com.isshoniband.v2.sync.PracticeLoop
import com.isshoniband.v2.sync.SongBookmark
import com.isshoniband.v2.sync.ScorePoint
import kotlinx.serialization.Serializable

/** 还没存成曲目预设的书签按主机文件分开。空键只给纯节拍器草稿。 */
@Serializable
internal data class SongFiles(
    val drafts: Map<String, List<SongBookmark>> = emptyMap(),
    val presets: Map<String, String> = emptyMap(),
    val grids: Map<String, Grid> = emptyMap(),
    val loopMarks: Map<String, List<String>> = emptyMap()
)

internal data class SongLibrary(
    val tracks: List<TrackPreset> = emptyList(),
    val files: SongFiles = SongFiles()
) {
    /** 旧首拍在本机文件上。只认明确的文件绑定，绝不把某个同名或共享预设套给其他分轨。 */
    fun legacyPoint(key: String): ScorePoint? {
        val preset = files.presets[key]
        val anchor = if (preset != null) {
            if (files.presets.values.count { it == preset } != 1) return null
            tracks.firstOrNull { it.name == preset }?.anchorUs
        } else files.grids[key]?.anchorUs
        return anchor?.takeIf { it != 0L }?.let { ScorePoint(it) }
    }

    fun without(name: String) = copy(
        tracks = tracks.filterNot { it.name == name },
        files = files.copy(presets = files.presets.filterValues { it != name }, loopMarks = files.loopMarks - "preset:$name")
    )
}

/** 每个主机房间一份，只在主线程响应操作。成员只有 RoomBookmarks 的只读快照。 */
internal class HostSongBook(
    private var library: SongLibrary,
    private val persist: (SongLibrary, String) -> Unit
) {
    private var file = ""
    private var selected = ""
    private var revision = 0L
    private val active: TrackPreset? get() = library.tracks.find { it.name == selected }

    val savedGrid: Grid? get() = (active?.grid() ?: library.files.grids[file])?.copy(anchorUs = 0L)

    var snapshot = snapshotOfCurrentSong()
        private set

    private fun snapshotOfCurrentSong(): RoomBookmarks {
        val marks = active?.bookmarks ?: library.files.drafts[file].orEmpty()
        return RoomBookmarks(++revision, selected, marks.sortedBy { it.positionMs })
    }

    // 只存书签 ID。改变时间或网格后重新解析，开关只属于本次单人练习。
    private val loopKey get() = if (selected.isEmpty()) "file:$file" else "preset:$selected"

    fun rememberedLoop(grid: Grid, durationUs: Long): PracticeLoop? {
        val ids = library.files.loopMarks[loopKey]?.takeIf { it.size == 2 } ?: return null
        return snapshot.range(ids[0], ids[1], grid, durationUs)
    }

    fun rememberLoop(range: PracticeLoop) {
        val files = library.files
        val ids = listOf(range.a, range.b)
        if (files.loopMarks[loopKey] == ids) return
        library = library.copy(files = files.copy(loopMarks = files.loopMarks + (loopKey to ids)))
        persist(library, selected)
    }

    private fun commit() {
        persist(library, selected)
        snapshot = snapshotOfCurrentSong()
    }

    private fun bind(name: String) {
        selected = name
        if (file.isNotEmpty()) {
            val files = library.files
            library = library.copy(files = files.copy(presets = files.presets + (file to name)))
        }
    }

    fun openFile(key: String) {
        if (file == key) return
        val firstTrack = file.isEmpty()
        file = key
        val bound = library.files.presets[key]
        when {
            bound != null && library.tracks.any { it.name == bound } -> selected = bound
            // 先套用预设再选第一条分轨时，保留刚才的选择。已有的分轨草稿优先恢复。
            firstTrack && active != null && key !in library.files.drafts && key !in library.files.grids -> bind(selected)
            else -> selected = ""
        }
        commit()
    }

    fun select(name: String): TrackPreset? {
        val target = library.tracks.find { it.name == name } ?: return null
        bind(name)
        commit()
        return target
    }

    fun save(name: String, grid: Grid) {
        if (name.isBlank()) return
        val existing = library.tracks.find { it.name == name }
        // 修改节拍参数保留目标歌曲原来的书签。只有首次把草稿存成新曲目时才迁移草稿。
        val adoptDraft = existing == null && selected.isEmpty()
        val preset = (existing ?: TrackPreset(name)).copy(
            bpm = grid.bpm, autoBpmCenti = grid.autoBpmCenti, beatsPerBar = grid.beatsPerBar,
            anchorUs = 0L, countInBars = grid.countInBars,
            bookmarks = (if (adoptDraft) snapshot.items else existing?.bookmarks.orEmpty())
                .map { it.resolve(grid) }.sortedBy { it.positionMs }
        )
        val files = library.files
        val saved = files.loopMarks[loopKey]
        val moved = if (adoptDraft && saved != null)
            (files.loopMarks - loopKey) + ("preset:$name" to saved) else files.loopMarks
        library = library.copy(
            tracks = library.tracks.filterNot { it.name == name } + preset,
            files = if (adoptDraft) files.copy(drafts = files.drafts - file, grids = files.grids - file, loopMarks = moved) else files
        )
        bind(name)
        commit()
    }

    /** 歌曲的拍号或速度变动时，固定时间不动，按小节标记的书签重新计算。 */
    fun regrid(grid: Grid) {
        update(snapshot.items.map { it.resolve(grid) })
    }

    fun applyPreview(grid: Grid) {
        if (active != null) {
            save(selected, grid)
        } else if (file.isNotEmpty()) {
            val files = library.files
            library = library.copy(files = files.copy(grids = files.grids + (file to grid)))
            val prev = snapshot
            regrid(grid)
            if (snapshot === prev) commit()
        }
    }

    fun delete(name: String) {
        library = library.without(name)
        if (selected == name) selected = ""
        commit()
    }

    fun add(draft: BookmarkDraft, name: String = "") {
        if (draft.revision != snapshot.revision) return
        val mark = draft.mark.copy(name = name.trim())
        update(snapshot.items + mark)
    }

    fun edit(draft: BookmarkDraft, name: String, positionMs: Long, bar: Int? = null, beat: Int? = null) {
        if ((bar == null) != (beat == null) || (bar != null && bar < 1) || (beat != null && beat < 1)) return
        if (draft.revision != snapshot.revision || positionMs !in 0L..MaxBookmarkMs) return
        val edited = draft.mark.copy(name = name.trim(), positionMs = positionMs, bar = bar, beat = beat)
        update(snapshot.items.map { if (it.id == edited.id) edited else it })
    }

    fun remove(draft: BookmarkDraft) {
        if (draft.revision != snapshot.revision) return
        update(snapshot.items.filterNot { it.id == draft.mark.id })
    }

    private fun update(marks: List<SongBookmark>) {
        if (marks == snapshot.items) return
        val sorted = marks.sortedBy { it.positionMs }
        val stored = library.files
        if (stored.loopMarks[loopKey]?.any { id -> sorted.none { it.id == id } } == true) {
            library = library.copy(files = stored.copy(loopMarks = stored.loopMarks - loopKey))
        }
        library = if (active != null) {
            library.copy(tracks = library.tracks.map {
                if (it.name == selected) it.copy(bookmarks = sorted) else it
            })
        } else {
            val files = library.files
            val drafts = if (sorted.isEmpty()) files.drafts - file else files.drafts + (file to sorted)
            library.copy(files = files.copy(drafts = drafts))
        }
        commit()
    }
}
