package com.isshoniband.v2.rehearsal

import androidx.compose.runtime.*
import com.isshoniband.v2.audio.*
import com.isshoniband.v2.sync.*
import java.io.File
import java.util.UUID
import kotlinx.coroutines.*
import kotlin.math.roundToLong

internal data class DraftKey(val song: String, val media: String, val localSong: String)
internal data class CueEdit(val cue: Cue, val original: CueRow? = null, val pcm: ByteArray? = null,
                           val destination: String? = null) {
    val hasSound get() = pcm != null || cue.audio.isNotEmpty()
    val dirty get() = pcm != null || original?.cue != cue
    val saved get() = original != null && !dirty

    /** 声音是音轨标签的可选附件。保留锚点、拍内位置、文字和该轨原本的偏移。 */
    fun withoutVoice(): CueEdit = copy(cue = cue.copy(audio = "", bytes = 0L, take = null), pcm = null)
    fun withImportedVoice(bytes: ByteArray): CueEdit = copy(cue = cue.withoutRecording().withoutCaption(), pcm = bytes)
    fun discarded(): CueEdit? = original?.let { CueEdit(it.cue, it) }
}

/** 暂离编辑器时保留尚未确认的录音。没有点保存的录音不加入分轨，也不参与文件共享。 */
internal class CueDrafts {
    private val drafts = mutableMapOf<DraftKey, CueEdit>()
    operator fun get(key: DraftKey) = drafts[key]
    operator fun set(key: DraftKey, value: CueEdit?) {
        if (value?.dirty == true) drafts[key] = value else drafts.remove(key)
    }
    fun clear() = drafts.clear()
}

/** 只临时接管本机已有的混音器。Session 仍照常接收并确认房间计划。 */
internal class CueStudio(
    val ctrl: RoomController, private val dir: File, private val owner: CoroutineScope, initial: CueRow?
) {
    private val state get() = Session.state.value
    val key = DraftKey(state.bookmarks.songId, ctrl.trackFile?.name.orEmpty(), ctrl.cueSong)
    val file = ctrl.trackFile
    val timing = ctrl.trackTiming
    val grid = ctrl.plan().grid
    private val saved = ctrl.cueDrafts[key]
    var edit by mutableStateOf(saved ?: initial?.let { CueEdit(it.cue, it) })
        private set
    var destination by mutableStateOf(edit?.original?.lane?.id ?: edit?.destination)
    var positionFirst by mutableStateOf(false)
    var wholeLabelOnly by mutableStateOf(false)
    var changing by mutableStateOf<CueEdit?>(null)
    var deleting by mutableStateOf<CueEdit?>(null)
    var discardedDraft by mutableStateOf<CueEdit?>(null)
        private set
    var importing by mutableStateOf(false)
        private set
    private val initialPosition = (edit?.cue?.anchor(grid) ?: ctrl.cueMoment().position.roundToLong()).coerceAtLeast(0)
    private val player get() = ctrl.player
    val end = maxOf(state.roomEndUs, timing.endUs(ctrl.trackDurationUs)).coerceAtMost(BookmarkArchiveLimitMs * 1000L)
    val limit = end.takeIf { it > 0 } ?: BookmarkArchiveLimitMs * 1000L
    private var epoch = -1L
    var monitor by mutableStateOf(parked(initialPosition.coerceAtMost(limit)))
        private set
    var issue by mutableStateOf(if (initial != null && saved != null && initial != saved.original)
        "已恢复上次草稿，保存或放弃后可切换标签" else "")
    var busy by mutableStateOf(false)
        private set
    var capture by mutableStateOf<VoiceCapture?>(null)
        private set
    var recordingSince by mutableLongStateOf(0L)
        private set
    var active by mutableStateOf(false)
        private set
    private var previewJob: Job? = null
    private var finishJob: Job? = null
    private var micJob: Job? = null
    val playing get() = monitor.plan.isPlaying
    val auditioning get() = playing && monitor.sheet != null
    val available get() = !busy && capture == null && !importing
    fun compatible() = Session.controller.value === ctrl && state.bookmarks.songId == key.song &&
        file == ctrl.trackFile && key.localSong == ctrl.cueSong
    fun position() = monitor.plan.monitorPosition(Clock.nowUs(), monitor.stopUs)
    fun enter() {
        if (active || !compatible()) return
        active = true
        ctrl.haptics.timeBase = null
        player.monitor = monitor
        Session.reportCueEditing(ctrl, true)
    }
    fun close() {
        if (!active) return
        active = false
        previewJob?.cancel()
        finishJob?.cancel()
        capture?.finish()
        ctrl.cueDrafts[key] = edit
        if (player.monitor === monitor) player.monitor = null
        if (Session.controller.value === ctrl) {
            ctrl.haptics.timeBase = ctrl
            Session.reportCueEditing(ctrl, false)
        }
    }
    fun background() {
        if (!active) return
        finishRecording()
        pause()
    }
    private fun parked(us: Long) = CueMonitor(RoomPlan(epoch--, PlanState.PAUSED, us,
        musicFromUs = us, clicksFromUs = us, grid = grid), timing, maxOf(us, limit))
    private fun publish(next: CueMonitor) {
        if (!active) return
        monitor = next
        player.monitor = next
    }
    fun pause(at: Long = position()) {
        previewJob?.cancel()
        finishJob?.cancel()
        if (active) publish(parked(at.coerceIn(0L, limit)))
    }
    fun step(size: BackStep, forward: Boolean) {
        if (!available) return
        val at = grid.stepTarget(position(), size, forward, playing, maximumUs = limit)
        if (playing && !auditioning && at < limit) start(at, limit, false) else pause(at)
    }
    fun toggle() {
        if (!available) return
        if (playing) pause() else {
            val from = position().takeIf { it < limit } ?: 0L
            start(from, limit, from == 0L)
        }
    }
    private fun start(at: Long, stop: Long, lead: Boolean, sheet: CueSheet? = null) {
        if (!active || !compatible()) return
        if (player.outputIssue.value != null) {
            issue = "本机声音输出失败，请重试"
            return
        }
        issue = ""
        finishJob?.cancel()
        // 给现有输出队列、用户延迟和分轨解码定位预留时间。
        val margin = (player.audioOffsetMs + player.outputQueueLeadMs.coerceIn(100, 1500) + 60) * 1000L
        val plan = grid.monitorPlan(at, Clock.nowUs() + margin, epoch--, lead)
        val next = CueMonitor(plan, timing, stop, sheet)
        publish(next)
        finishJob = owner.launch {
            val deadline = plan.startAtHostUs + stop - plan.positionUs
            delay(((deadline - Clock.nowUs() + 999) / 1000).coerceAtLeast(1))
            if (active && monitor === next) {
                finishRecording()
                pause(stop)
            }
        }
    }
    fun select(next: CueEdit?): Boolean {
        if (!available) return false
        if (edit?.dirty == true && next != null && edit != next) {
            issue = "先保存或放弃当前草稿"
            return false
        }
        issue = ""
        discardedDraft = null
        pause(next?.cue?.anchor(grid) ?: position())
        edit = next
        if (next != null) destination = next.original?.lane?.id ?: next.destination
        ctrl.cueDrafts[key] = next
        return true
    }
    fun update(next: CueEdit) {
        discardedDraft = null
        if (auditioning) pause()
        issue = ""
        edit = next
        ctrl.cueDrafts[key] = next
    }
    fun newEdit(): CueEdit {
        val mark = SongBookmark(UUID.randomUUID().toString(), position().coerceIn(0, limit) / 1000L)
        return CueEdit(Cue(mark), destination = destination)
    }
    fun importVoice(read: suspend () -> ByteArray) {
        if (!active || !compatible() || !available) return
        discardedDraft = null
        pause()
        val target = edit ?: newEdit()
        importing = true
        owner.launch {
            try {
                val bytes = read()
                if (active && compatible()) update(target.withImportedVoice(bytes))
            } catch (e: CancellationException) { throw e }
            catch (_: Exception) { issue = "请选用 15 秒、16 MB 以内的有效音频" }
            finally { importing = false }
        }
    }
    fun discard() {
        val pending = edit ?: return
        if (!available || !pending.dirty) return
        pause()
        edit = pending.discarded()
        discardedDraft = pending
        ctrl.cueDrafts[key] = null
        issue = ""
    }
    fun undoDiscard() {
        val pending = discardedDraft ?: return
        if (!available || !active || !compatible()) return
        pause(pending.cue.anchor(grid))
        update(pending)
    }
    fun forgetDiscard() { discardedDraft = null }
    fun openEditor() = openEditor(false)
    fun openEditor(location: Boolean) {
        positionFirst = location
        if (!available || !active) return
        discardedDraft = null
        pause()
        changing = edit ?: newEdit()
    }
    fun applyLabel(working: CueEdit, cue: Cue, keepAudio: Boolean, selectAfter: Boolean): Boolean {
        if (!active || !compatible() || !available || ctrl.loading || working !== changing) return false
        val next = working.copy(cue = cue, pcm = if (keepAudio) working.pcm else null)
        // 修改录音草稿仍需最后确认。新建无声标签或改已有标签只按一次保存。
        if (working.dirty && edit === working) {
            update(next)
            pause(cue.anchor(grid))
            return true
        }
        return commit(next, keepSelected = working.original != null || selectAfter)
    }
    fun removeVoice(): Boolean {
        val current = edit?.takeIf { it.saved && it.hasSound } ?: return false
        return commit(current.withoutVoice(), keepSelected = true)
    }
    fun deleteLabel(): Boolean {
        val current = edit?.takeIf { it.saved } ?: return false
        return commit(current, delete = true)
    }
    fun save(): Boolean {
        val pending = edit?.takeIf { it.dirty } ?: return false
        return commit(pending)
    }
    fun audition() {
        if (!available) return
        if (auditioning) { pause(); return }
        val draft = edit ?: return
        val cue = draft.cue
        val window = cue.audition(grid, end, draft.pcm?.size?.toLong() ?: cue.bytes)
        if (window == null) {
            issue = if (cue.time(grid)?.let { it < 0L } == true) "提示早于首拍，请调整偏移" else "请核对提示位置和语音"
            return
        }
        pause(window.start)
        busy = true
        previewJob = owner.launch {
            try {
                val sheet = withContext(Dispatchers.IO) {
                    val bytes = draft.pcm ?: dir.voice(cue.audio).also {
                        require(it.isFile && it.length() == cue.bytes)
                    }.readBytes()
                    CueSheet.preview(cue, grid, bytes)
                }
                if (active && edit === draft) start(window.start, window.stop, false, sheet)
            } catch (e: CancellationException) { throw e }
            catch (_: Exception) { issue = "读取语音失败，可以重录或导入" }
            finally { busy = false }
        }
    }
    fun beginRecording(): Boolean {
        if (!active || !available || !compatible() || auditioning) return false
        val base = monitor.plan
        if (playing && (Clock.nowUs() < base.startAtHostUs || position() < 0L)) {
            issue = "请在正式首拍后录制"
            return false
        }
        if (end > 0 && position() >= end) {
            issue = "已到结尾，请先往前定位"
            return false
        }
        issue = ""
        val before = edit
        discardedDraft = null
        val mic = VoiceCapture()
        val lane = before?.original?.lane?.id ?: destination
        recordingSince = Clock.nowUs()
        capture = mic
        micJob = owner.launch {
            try {
                val samples = mic.capture()
                val stamp = base.captureAt(samples.firstUs)
                require(stamp.position in 0.0..limit.toDouble()) { "录音起点超出分轨，请重新定位" }
                val old = before?.cue
                // 跟播取第一帧；停着重录沿用原锚点，不因试听末尾的游标位置挪走原标签。
                val placed = if (!base.isPlaying && old != null) old else {
                    val point = stamp.personalCue(old?.mark?.id ?: UUID.randomUUID().toString())
                    point.copy(mark = point.mark.copy(name = old?.mark?.name.orEmpty()),
                        offsetMs = old?.offsetMs ?: 0)
                }
                val start = if (base.isPlaying) stamp.position else placed.anchor(grid).toDouble()
                val take = CueTake.record(grid, start, samples.bytes.size * 1_000_000L / (2 * VOICE_SAMPLE_RATE))
                val next = CueEdit(placed.withoutCaption().copy(audio = "", bytes = 0, take = take),
                    before?.original, samples.bytes, lane)
                if (capture === mic) {
                    if (active) {
                        pause(placed.anchor(grid))
                        update(next)
                    } else ctrl.cueDrafts[key] = next
                }
            } catch (e: CancellationException) { throw e }
            catch (e: Exception) {
                if (capture === mic) issue = e.message?.takeIf { it.any { c -> c in '一'..'龥' } }
                    ?: "录音失败，请检查麦克风权限或重试"
            } finally {
                if (capture === mic) {
                    if (active && playing) pause()
                    capture = null
                    busy = false
                }
            }
        }
        return true
    }
    fun finishRecording(cancel: Boolean = false) {
        val mic = capture ?: return
        mic.finish()
        if (cancel) {
            micJob?.cancel()
            capture = null
            busy = false
            return
        }
        busy = true
        if (playing) pause()
    }
    private fun commit(draft: CueEdit, delete: Boolean = false, keepSelected: Boolean = false): Boolean {
        if (!available || !active || !compatible() || ctrl.loading) return false
        pause()
        val cue = draft.cue
        return try {
            val lanes = ctrl.cueLanes
            val next = if (delete) null else draft.pcm?.let { storeVoice(dir, cue, it) } ?: cue
            if (next != null && !next.singleFunction()) {
                issue = "请只选择一种标签功能"
                return false
            }
            val changed = lanes.editCue(draft.original, next, key.media, draft.destination)
            if (changed == null || !Session.setLanes(changed)) {
                issue = "未保存，请检查分轨、标签数量和语音容量"
                false
            } else {
                ctrl.cueDrafts[key] = null
                discardedDraft = null
                val row = if (keepSelected && next != null) {
                    val lane = ctrl.cueLanes.find {
                        (draft.original?.lane?.id ?: draft.destination)?.let { id -> it.id == id }
                            ?: (it.media == key.media && it.cues.any { c -> c.mark.id == next.mark.id })
                    }
                    lane?.cues?.find { it.mark.id == next.mark.id }?.let { CueRow(lane, it) }
                } else null
                edit = row?.let { CueEdit(it.cue, it) }
                if (next != null) pause(next.anchor(grid))
                issue = ""
                true
            }
        } catch (_: Exception) {
            issue = "保存失败，请重试"
            false
        }
    }
}
