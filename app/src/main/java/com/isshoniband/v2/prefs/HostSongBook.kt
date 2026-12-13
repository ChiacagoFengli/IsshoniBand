package com.isshoniband.v2.prefs

import com.isshoniband.v2.sync.BookmarkDraft
import com.isshoniband.v2.sync.Grid
import com.isshoniband.v2.sync.MaxBookmarkMs
import com.isshoniband.v2.sync.RoomBookmarks
import com.isshoniband.v2.sync.SongBookmark
import kotlinx.serialization.Serializable

/** 还没存成曲目预设的书签按主机文件分开。空键只给纯节拍器草稿。 */
@Serializable
internal data class SongFiles(
    val drafts: Map<String, List<SongBookmark>> = emptyMap(),
    val presets: Map<String, String> = emptyMap()
)

internal data class SongLibrary(
    val tracks: List<TrackPreset> = emptyList(),
    val files: SongFiles = SongFiles()
) {
    fun without(name: String) = copy(
        tracks = tracks.filterNot { it.name == name },
        files = files.copy(presets = files.presets.filterValues { it != name })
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

    var snapshot = snapshotOfCurrentSong()
        private set

    private fun snapshotOfCurrentSong(): RoomBookmarks {
        val marks = active?.bookmarks ?: library.files.drafts[file].orEmpty()
        return RoomBookmarks(++revision, selected, marks.sortedBy { it.positionMs })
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
            firstTrack && active != null && key !in library.files.drafts -> bind(selected)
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
            bpm = grid.bpm, beatsPerBar = grid.beatsPerBar,
            anchorUs = grid.anchorUs, countInBars = grid.countInBars,
            bookmarks = if (adoptDraft) snapshot.items else existing?.bookmarks.orEmpty()
        )
        val files = library.files
        library = library.copy(
            tracks = library.tracks.filterNot { it.name == name } + preset,
            files = if (adoptDraft) files.copy(drafts = files.drafts - file) else files
        )
        bind(name)
        commit()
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

    fun edit(draft: BookmarkDraft, name: String, positionMs: Long) {
        if (draft.revision != snapshot.revision || positionMs !in 0L..MaxBookmarkMs) return
        val edited = draft.mark.copy(name = name.trim(), positionMs = positionMs)
        update(snapshot.items.map { if (it.id == edited.id) edited else it })
    }

    fun remove(draft: BookmarkDraft) {
        if (draft.revision != snapshot.revision) return
        update(snapshot.items.filterNot { it.id == draft.mark.id })
    }

    private fun update(marks: List<SongBookmark>) {
        if (marks == snapshot.items) return
        val sorted = marks.sortedBy { it.positionMs }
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
