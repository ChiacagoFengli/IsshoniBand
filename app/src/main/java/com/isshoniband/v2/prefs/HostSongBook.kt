package com.isshoniband.v2.prefs
import com.isshoniband.v2.sync.*

import com.isshoniband.v2.sync.BookmarkDraft
import com.isshoniband.v2.sync.BookmarkCountLimit
import com.isshoniband.v2.sync.BookmarkNameLimit
import com.isshoniband.v2.sync.BookmarkArchiveLimitMs
import com.isshoniband.v2.sync.withArrangement
import com.isshoniband.v2.sync.Grid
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
    val loopMarks: Map<String, List<String>> = emptyMap(),
    val chosen: Map<String, String> = emptyMap(),
    val personalChosen: Map<String, String> = emptyMap(),
    // 3.4.2 的 presets 保留首个关联，其他曲目只增加引用，不再复制媒体。
    val extraSongs: Map<String, Set<String>> = emptyMap(),
    val cueDrafts: Map<String, List<CueLane>> = emptyMap()
) {
    fun owners(key: String): Set<String> = setOfNotNull(presets[key]) + extraSongs[key].orEmpty()
    fun containsPart(name: String, key: String) =
        presets[key] == name || extraSongs[key]?.contains(name) == true
    fun parts(name: String) = presets.keys.filter { containsPart(name, it) }

    fun attach(name: String, key: String): SongFiles = when {
        key.isBlank() || name.isBlank() || containsPart(name, key) -> this
        key !in presets -> copy(presets = presets + (key to name))
        else -> copy(extraSongs = extraSongs + (key to (extraSongs[key].orEmpty() + name)))
    }

    fun detach(name: String, key: String): SongFiles {
        if (!containsPart(name, key)) return this
        val keep = owners(key) - name
        val first = keep.firstOrNull()
        return copy(
            presets = if (first == null) presets - key else presets + (key to first),
            extraSongs = if (keep.size < 2) extraSongs - key else extraSongs + (key to (keep - checkNotNull(first))),
            chosen = if (chosen[name] == key) chosen - name else chosen,
            personalChosen = if (personalChosen[name] == key) personalChosen - name else personalChosen
        )
    }

    fun moveFile(old: String, new: String): SongFiles {
        fun <T : Any> Map<String,T>.move(from: String, to: String): Map<String,T> =
            get(from)?.let { (this - from) + (to to it) } ?: this
        return copy(
            presets = presets.move(old, new), extraSongs = extraSongs.move(old, new),
            chosen = chosen.mapValues { if (it.value == old) new else it.value },
            personalChosen = personalChosen.mapValues { if (it.value == old) new else it.value },
            cueDrafts = cueDrafts.move(old, new).mapValues { it.value.moveMedia(old, new) },
            drafts = drafts.move(old, new), grids = grids.move(old, new),
            loopMarks = loopMarks.move("file:$old", "file:$new")
        )
    }

    fun selection(name: String, personal: Boolean): String {
        val saved = if (personal) personalChosen[name] ?: chosen[name] else chosen[name]
        return saved?.takeIf { it.isEmpty() || containsPart(name, it) }
            ?: parts(name).firstOrNull().orEmpty()
    }

    fun withSelection(name: String, key: String, personal: Boolean): SongFiles {
        if (key.isEmpty()) return this
        val linked = attach(name, key)
        return if (personal) linked.copy(personalChosen = personalChosen + (name to key))
            else linked.copy(chosen = chosen + (name to key))
    }

    fun maySaveReference(song: String, key: String): Boolean = key !in presets || containsPart(song, key)
}

internal fun TrackPreset.singleFunctionLabels() = copy(
    bookmarks = bookmarks.singleFunctionMarks(), lanes = lanes.singleFunctionLanes()
)

internal data class SongLibrary(
    val tracks: List<TrackPreset> = emptyList(),
    val files: SongFiles = SongFiles()
) {
    /** 旧首拍在本机文件上。只认明确的文件绑定，绝不把某个同名或共享预设套给其他分轨。 */
    fun legacyPoint(key: String): ScorePoint? {
        val preset = files.presets[key]
        val anchor = if (preset != null) {
            if (files.owners(key).size != 1 || files.parts(preset).size != 1) return null
            tracks.firstOrNull { it.name == preset }?.anchorUs
        } else files.grids[key]?.anchorUs
        return anchor?.takeIf { it != 0L }?.let { ScorePoint(it) }
    }

    fun audioKeys() = (tracks.flatMap { it.lanes } + files.cueDrafts.values.flatten()).voices().keys

    fun unusedName(base: String): String {
        val stem = base.trim().take(150).ifBlank { "新曲目" }
        var candidate = stem
        var i = 2
        while (tracks.any { it.name == candidate }) candidate = "$stem (${i++})"
        return candidate
    }

    fun restore(data: SongPackage, names: List<String>): Pair<SongLibrary, String> {
        val name = unusedName(data.song.name)
        val song = data.song.copy(name = name, lanes = data.song.lanes.remapMedia(data.tracks.map { it.name }.zip(names).toMap()))
            .singleFunctionLabels()
        val chosen = data.chosen?.let { names[it] }.orEmpty()
        val updated = files.copy(
            grids = files.grids + names.mapIndexedNotNull { i, key ->
                data.tracks[i].sourceGrid(data.song.beatsPerBar)?.takeIf { key !in files.grids }?.let {
                    key to it
                }
            }.toMap(),
            chosen = files.chosen + (name to chosen),
            loopMarks = if (data.loop.isEmpty()) files.loopMarks else files.loopMarks + ("preset:$name" to data.loop)
        )
        return copy(tracks = tracks + song,
            files = names.fold(updated) { links, key -> links.attach(name, key) }) to name
    }

    // 整理曲库时只改关联。移出分轨不会删文件，也不会挪用另一首曲目的分轨。
    fun assignPart(name: String, key: String, add: Boolean): SongLibrary {
        if (key.isBlank() || tracks.none { it.name == name }) return this
        if (files.containsPart(name, key) == add) return this
        val next = if (add) files.attach(name, key) else files.detach(name, key)
        return copy(tracks = if (add) tracks else tracks.map { track ->
            if (track.name != name) track else track.copy(lanes = track.lanes.map {
                if (it.media == key) it.copy(media = "") else it
            })
        }, files = if (add && name !in next.chosen) next.copy(chosen = next.chosen + (name to key)) else next)
    }

    /** 书签和网格不可变。复制曲目后，任何编辑都只替换目标曲目的记录。 */
    fun duplicateOrRename(source: String, target: String, rename: Boolean): SongLibrary {
        val song = tracks.firstOrNull { it.name == source } ?: return this
        if (target.isBlank() || target.length > 180 || target.any { it.isISOControl() } ||
            tracks.any { it.name == target }) return this
        val links = files.parts(source).fold(files) { all, file -> all.attach(target, file) }
        fun <T : Any> Map<String,T>.duplicate(prefix: String = ""): Map<String,T> =
            get(prefix + source)?.let { this + (prefix + target to it) } ?: this
        val next = copy(
            tracks = tracks + song.copy(name = target),
            files = links.copy(chosen = files.chosen.duplicate(), personalChosen = files.personalChosen.duplicate(),
                loopMarks = files.loopMarks.duplicate("preset:"))
        )
        return if (rename) next.without(source) else next
    }

    fun without(name: String): SongLibrary {
        val keep = files.parts(name).fold(files) { all, key -> all.detach(name, key) }
        return copy(
            tracks = tracks.filterNot { it.name == name },
            files = keep.copy(chosen = keep.chosen - name, personalChosen = keep.personalChosen - name,
                loopMarks = keep.loopMarks - "preset:$name")
        )
    }
}

internal fun gpDraftKey(id: String) = "/gp/$id"

/** 每个主机房间一份，只在主线程响应操作。成员只有 RoomBookmarks 的只读快照。 */
internal class HostSongBook(
    private var library: SongLibrary,
    private val personal: Boolean = false,
    private val persist: (SongLibrary, String) -> Unit
) {
    private var file = ""
    private var scoreDraft: String? = null
    private var selected = ""
    private var revision = 0L
    private var songId = java.util.UUID.randomUUID().toString()
    private val active: TrackPreset? get() = library.tracks.find { it.name == selected }

    // “/” 不会出现在分轨文件名中，个人节拍器草稿也不会吃掉合排的临时书签。
    private val draftKey get() = scoreDraft ?: if (personal && file.isEmpty()) "/personal" else file
    val lanes get() = active?.lanes ?: library.files.cueDrafts[draftKey].orEmpty()
    fun setLanes(next: List<CueLane>) {
        stageLanes(next)
        persist(library, selected)
    }

    private fun stageLanes(next: List<CueLane>) {
        val links = library.files
        library = if (active == null) library.copy(files = links.copy(cueDrafts =
            if (next.isEmpty()) links.cueDrafts - draftKey else links.cueDrafts + (draftKey to next)))
        else library.copy(tracks = library.tracks.map { if (it.name == selected) it.copy(lanes = next) else it })
    }

    // 跨归属转换必须一次提交。先校验源和目标，复用 update 的循环清理、网格解析与唯一一次 persist。
    internal fun moveLabel(expected: RoomBookmarks, expectedLanes: List<CueLane>,
                           marks: List<SongBookmark>, next: List<CueLane>, grid: Grid): Boolean {
        if (snapshot != expected || lanes != expectedLanes || marks == snapshot.items ||
            marks.size > BookmarkCountLimit || marks.distinctBy { it.id }.size != marks.size ||
            runCatching { next.validateLanes(next.map { it.media }.toSet()) }.isFailure) return false
        val before = library
        try {
            if (active != null) for (lane in next) {
                if (lane.media.isNotEmpty()) library = library.assignPart(selected, lane.media, true)
            }
            stageLanes(next)
            replaceLabels(marks, grid)
        } catch (e: Exception) {
            library = before
            throw e
        }
        return true
    }
    val savedGrid: Grid? get() {
        val marks = library.files.drafts[draftKey].orEmpty()
        val base = library.files.grids[draftKey] ?: Grid().takeIf { marks.any { it.structural } }
        return (active?.grid() ?: base?.withArrangement(marks))?.copy(anchorUs = 0L)
    }

    var snapshot = snapshotOfCurrentSong()
        private set

    private fun snapshotOfCurrentSong(): RoomBookmarks {
        val marks = active?.bookmarks ?: library.files.drafts[draftKey].orEmpty()
        return RoomBookmarks(++revision, selected, marks.sortedBy { it.positionMs }, songId)
    }

    // 只存书签 ID。改变时间或网格后重新解析，开关只属于本次单人练习。
    private val loopKey get() = if (selected.isEmpty()) "file:$draftKey" else "preset:$selected"

    fun rememberedLoop(grid: Grid, durationUs: Long): PracticeLoop? {
        val ids = library.files.loopMarks[loopKey]?.takeIf { it.size == 2 } ?: return null
        return snapshot.range(ids[0], ids[1], grid, durationUs)
    }

    fun rememberLoop(range: PracticeLoop): Boolean {
        val files = library.files
        val ids = listOf(range.a, range.b)
        if (files.loopMarks[loopKey] == ids) return false
        library = library.copy(files = files.copy(loopMarks = files.loopMarks + (loopKey to ids)))
        persist(library, selected)
        return true
    }

    private fun commit() {
        persist(library, selected)
        snapshot = snapshotOfCurrentSong()
    }

    private fun bind(name: String) {
        scoreDraft = null
        selected = name
        if (file.isNotEmpty()) {
            val files = library.files
            library = library.copy(files = files.withSelection(name, file, personal))
        }
    }

    // 单独打开文件只读取它自己的临时编排，即使文件已在一首或多首曲目中。
    fun openFile(key: String) {
        if (file == key && selected.isBlank() && scoreDraft == null) return
        selected = ""
        scoreDraft = null
        file = key
        commit()
    }

    // 直接从曲库打开 GP 也要隔离草稿，不能把内部键当成音视频分轨保存或分享。
    fun openGp(id: String) {
        selected = ""
        file = ""
        scoreDraft = gpDraftKey(id)
        commit()
    }

    // 从空房临时选分轨时不切换曲目，也不改变房间的编排和书签。
    // 只有明确「存为曲目」才把当前分轨和房间草稿一起写入新曲目。
    fun saveWithPart(title: String, grid: Grid, currentKey: String) {
        if (selected.isNotEmpty() || title.isBlank() || library.tracks.any { it.name == title }) return
        save(title, grid, currentKey)
    }

    // 打开曲目不改变旧分轨的归属。分轨只在明确添加时绑定。
    fun resetSong() {
        songId = java.util.UUID.randomUUID().toString()
        selected = ""
        scoreDraft = null
        file = ""
        commit()
    }

    fun openSong(name: String): TrackPreset? {
        val song = library.tracks.firstOrNull { it.name == name } ?: return null
        if (name != selected) songId = java.util.UUID.randomUUID().toString()
        selected = name
        scoreDraft = null
        file = library.files.selection(name, personal)
        commit()
        return song
    }

    fun choosePart(key: String) {
        val song = active ?: return
        val files = library.files
        file = key
        // 清空本次分轨只卸载，保留再次开曲时的上次选择。
        library = library.copy(files = files.withSelection(song.name, key, personal))
        commit()
    }

    fun reload(next: SongLibrary) {
        library = next
        if (selected.isNotEmpty() && active == null) {
            selected = ""
            snapshot = snapshotOfCurrentSong()
        }
    }

    fun isDraftFor(key: String) = active == null && draftKey == key

    fun recordSource(key: String, grid: Grid) {
        if (key.isEmpty()) return
        val old = library.files
        val source = grid.copy(anchorUs = 0, previewBeat = 1, previewRate = 1.0)
        if (old.grids[key] == source) return
        val draft = old.drafts[key]
        val drafts = if (draft.isNullOrEmpty()) old.drafts else old.drafts +
            (key to draft.map { it.resolve(source, old.grids[key] ?: Grid()) }.sortedBy { it.positionMs })
        library = library.copy(files = old.copy(grids = old.grids + (key to source), drafts = drafts))
        if (active == null && draftKey == key && drafts != old.drafts) snapshot = snapshotOfCurrentSong()
        persist(library, selected)
    }

    fun includeParts(keys: List<String>, localOnly: Boolean = false) {
        val name = active?.name ?: return
        val changed = keys.fold(library) { db, part -> db.assignPart(name, part, true) }
        if (changed != library) {
            library = changed
            if (localOnly) persist(library, selected) else commit()
        }
    }

    fun newSong(title: String, key: String, grid: Grid, audition: Grid? = null) {
        songId = java.util.UUID.randomUUID().toString()
        selected = ""
        scoreDraft = null
        file = key
        val name = library.unusedName(title)
        if (key.isEmpty()) {
            library = library.copy(tracks = library.tracks + TrackPreset(name))
            selected = name
        }
        snapshot = snapshotOfCurrentSong()
        if (key.isNotEmpty() && audition != null) {
            val old = library.files
            val marks = snapshot.items.map { it.resolve(audition, savedGrid ?: grid) }.sortedBy { it.positionMs }
            snapshot = snapshot.copy(items = marks)
            library = library.copy(files = old.copy(grids = old.grids + (key to audition)))
        }
        save(name, if (key.isEmpty()) grid else audition ?: savedGrid ?: grid)
    }

    fun select(name: String): TrackPreset? {
        val target = library.tracks.find { it.name == name } ?: return null
        bind(name)
        commit()
        return target
    }

    fun save(name: String, grid: Grid, part: String = file) {
        if (name.isBlank()) return
        val existing = library.tracks.find { it.name == name }
        // 修改节拍参数保留目标歌曲原来的书签。只有首次把草稿存成新曲目时才迁移草稿。
        val adoptDraft = existing == null && selected.isEmpty()
        val previous = existing?.grid() ?: savedGrid ?: grid
        val preset = (existing ?: TrackPreset(name)).copy(
            bpm = grid.bpm, autoBpmCenti = grid.autoBpmCenti, beatsPerBar = grid.beatsPerBar,
            anchorUs = 0L, countInBars = grid.countInBars, countInBeats = grid.countInBeats,
            clickEnabled = grid.active, countOnly = grid.countOnly,
            lanes = if (adoptDraft) lanes else existing?.lanes.orEmpty(),
            bookmarks = (if (adoptDraft) snapshot.items else existing?.bookmarks.orEmpty())
                .map { it.resolve(grid, previous) }.sortedBy { it.positionMs }
        )
        val files = library.files
        val saved = files.loopMarks[loopKey]
        val moved = if (adoptDraft && saved != null)
            (files.loopMarks - loopKey) + ("preset:$name" to saved) else files.loopMarks
        library = library.copy(
            tracks = library.tracks.filterNot { it.name == name } + preset,
            files = if (adoptDraft) files.copy(cueDrafts = files.cueDrafts - draftKey, drafts = files.drafts - draftKey, grids = if (file.isEmpty() && scoreDraft == null) files.grids - draftKey else files.grids, loopMarks = moved) else files
        )
        if (adoptDraft) {
            val linked = preset.lanes.map { it.media }.filter { it.isNotEmpty() }
            library = library.copy(files = linked.fold(library.files) { db, key -> db.attach(name, key) })
        }
        // 曲库试听和编排只改节拍，不抢走排练或个人的分轨选择。
        if (existing == null || selected != name) {
            file = part
            bind(name)
        }
        commit()
    }

    /** 歌曲的拍号或速度变动时，固定时间不动，按小节标记的书签重新计算。 */
    fun regrid(grid: Grid, previous: Grid = grid) {
        update(snapshot.items.map { it.resolve(grid, previous) })
    }

    fun applyPreview(next: Grid, personal: Boolean = false) {
        // 个人练习不继承、也不覆盖这首曲目的合排拍声策略。
        val team = savedGrid ?: Grid()
        val grid = if (personal) next.copy(active = team.active, countOnly = team.countOnly) else next
        if (active != null) {
            save(selected, grid)
        } else {
            val files = library.files
            library = library.copy(files = files.copy(grids = files.grids + (draftKey to grid)))
            val prev = snapshot
            regrid(grid, team)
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
        if (snapshot.items.size >= BookmarkCountLimit || name.trim().length > BookmarkNameLimit ||
            draft.mark.positionMs !in 0L..BookmarkArchiveLimitMs) return
        val mark = draft.mark.copy(name = name.trim())
        update(snapshot.items + mark)
    }

    fun edit(draft: BookmarkDraft, name: String, positionMs: Long, bar: Int? = null, beat: Int? = null) {
        if ((bar == null) != (beat == null) || (bar != null && bar < 1) || (beat != null && beat < 1)) return
        if (draft.revision != snapshot.revision || positionMs !in 0L..BookmarkArchiveLimitMs ||
            name.trim().length > BookmarkNameLimit || (beat ?: 1) > 12 || (bar ?: 1) > 1_000_000) return
        val edited = draft.mark.copy(name = name.trim(), positionMs = positionMs, bar = bar, beat = beat)
        update(snapshot.items.map { if (it.id == edited.id) edited else it })
    }

    fun remove(draft: BookmarkDraft) {
        if (draft.revision != snapshot.revision) return
        update(snapshot.items.filterNot { it.id == draft.mark.id })
    }

    internal fun replaceLabels(marks: List<SongBookmark>, base: Grid) {
        val grid = base.withArrangement(marks)
        if (active == null && grid.changes != library.files.grids[draftKey]?.changes.orEmpty()) {
            val links = library.files
            library = library.copy(files = links.copy(grids = links.grids + (draftKey to grid)))
        }
        update(marks.map { it.resolve(grid) })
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
            val drafts = if (sorted.isEmpty()) files.drafts - draftKey else files.drafts + (draftKey to sorted)
            library.copy(files = files.copy(drafts = drafts))
        }
        commit()
    }
}
