package com.isshoniband.v2.rehearsal

import android.content.Context
import android.util.Log
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.isshoniband.v2.audio.Gain
import com.isshoniband.v2.audio.TrackSource
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import com.isshoniband.v2.audio.HapticScheduler
import com.isshoniband.v2.audio.RehearsalPlayer
import com.isshoniband.v2.prefs.LocalPrefs
import com.isshoniband.v2.sync.BackStep
import com.isshoniband.v2.sync.VideoMode
import com.isshoniband.v2.sync.PlanState
import com.isshoniband.v2.sync.VideoAudio
import com.isshoniband.v2.sync.IndependentVideo
import com.isshoniband.v2.sync.Clock
import com.isshoniband.v2.sync.videoFileGrid
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.delay
import kotlinx.coroutines.Job
import com.isshoniband.v2.sync.Grid
import com.isshoniband.v2.sync.ScorePoint
import com.isshoniband.v2.prefs.PresetStore
import com.isshoniband.v2.sync.RoomPlan
import com.isshoniband.v2.sync.Session
import java.io.File

/**
 * 排练房里「本机」这一侧的全部状态与逻辑（界面只负责显示和转发点击）。
 *
 * - 持有本机唯一的 [RehearsalPlayer]（音乐 + 节拍器）和 [HapticScheduler]（震动）；
 * - 把 Session 的房间计划和时钟偏移交给它们（实现 [RehearsalPlayer.TimeBase]）；
 * - 管理本机参数：音量 / 增益 / 静音、延迟补偿、乐谱定位、震动，改了立即生效并持久化；
 * - 负责把本机分轨信息（名字、在时间轴上的结束位置）上报给房间。
 *
 * 生命周期：进房 [start]，离房 [release]。
 */
class RoomController(context: Context) : RehearsalPlayer.TimeBase {

    private val prefs = LocalPrefs(context)
    private val store = PresetStore(context)
    val player = RehearsalPlayer()
    val haptics = HapticScheduler(context)

    // ---------- 分轨 ----------
    private val imports = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var loadId = 0
    private val mediaDir = File(context.applicationContext.filesDir, "tracks")
    // 草稿只驻留在本次房间，按歌曲和分轨隔离，退出工作区不随页面销毁。
    internal val cueDrafts = CueDrafts()
    internal fun openStudio(initial: com.isshoniband.v2.sync.CueRow?) =
        CueStudio(this, mediaDir, imports, initial)
    internal var cueLanes by mutableStateOf<List<com.isshoniband.v2.sync.CueLane>>(emptyList())
        private set
    internal var cueSong by mutableStateOf("")
    private var cueGrid: Grid? = null
    private var cueJob: kotlinx.coroutines.Job? = null
    internal fun applyLanes(next: List<com.isshoniband.v2.sync.CueLane>, grid: Grid) {
        if (next == cueLanes && grid == cueGrid) return
        cueJob?.cancel()
        cueGrid = grid
        cueLanes = next
        player.cueSheet = com.isshoniband.v2.audio.CueSheet.empty
        if (next.isEmpty()) return
        cueJob = imports.launch {
            val sheet = withContext(Dispatchers.IO) {
                runCatching { com.isshoniband.v2.audio.CueSheet.read(mediaDir, next, grid) }.getOrNull()
            }
            if (sheet == null) errorText = "读取提示语音失败" else player.cueSheet = sheet
        }
    }
    var loading by mutableStateOf(false)
        private set
    var trackFile by mutableStateOf<File?>(null)
        private set
    var mediaSong by mutableStateOf("")
        private set
    var hasVideo by mutableStateOf(false)
        private set
    // 视频自带的音轨只在本次打开期间静音，换回音频时恢复原来的分轨偏好。
    private var videoMuted by mutableStateOf(false)
    val trackMuted: Boolean get() = if (hasVideo) videoMuted else musicMuted

    fun setTrackMuted(mute: Boolean) {
        if (hasVideo) videoMuted = mute
        else {
            musicMuted = mute
            prefs.audioMuted = mute
        }
        applyAll()
    }

    var fileName by mutableStateOf("")
        private set
    var loaded by mutableStateOf(false)
        private set
    var trackDurationUs by mutableLongStateOf(0L)
        private set
    var errorText by mutableStateOf("")

    // ---------- 本机参数 ----------
    var audioOffsetMs by mutableIntStateOf(prefs.audioOffsetMs)
        private set
    // null 表示使用默认的 0 秒 = 第 1 小节第 1 拍，直接可以播放。
    var followCenti by mutableStateOf<Int?>(null)
        private set
    var savedPoint by mutableStateOf<ScorePoint?>(null)
        private set
    val scorePoint get() = (savedPoint ?: ScorePoint()).inGrid(plan().grid)
    var trackTiming by mutableStateOf(com.isshoniband.v2.sync.TrackTiming())
        private set
    var invalidPosition by mutableStateOf(false)
        private set
    var musicVolume by mutableIntStateOf(prefs.audioVolume)
        private set
    var musicGainDb by mutableIntStateOf(prefs.audioGainDb)
        private set
    private var musicMuted by mutableStateOf(prefs.audioMuted)
    var metroVolume by mutableIntStateOf(prefs.metronomeVolume)
        private set
    var metroGainDb by mutableIntStateOf(prefs.metronomeGainDb)
        private set
    var accentEnabled by mutableStateOf(prefs.accentEnabled)
        private set

    fun toggleAccent() {
        accentEnabled = !accentEnabled
        prefs.accentEnabled = accentEnabled
        applyAll()
    }

    val personal = Session.state.value.personal
    private var clickChoice by mutableIntStateOf(prefs.clickPreference(personal))
    val countOnly get() = clickChoice == 1
    val metroMuted get() = clickChoice == 2

    fun setClickPreference(choice: Int) {
        clickChoice = choice.coerceIn(0, 2)
        prefs.saveClickPreference(personal, clickChoice)
        applyAll()
    }

    var hapticEnabled by mutableStateOf(prefs.hapticEnabled)
        private set
    var hapticStrength by mutableIntStateOf(prefs.hapticStrength)
        private set
    var hapticOffsetMs by mutableIntStateOf(prefs.hapticOffsetMs)
        private set

    // 独立视频仅对当前分轨和当前看谱页面生效，绝不写 Session 的房间计划。
    private val localVideo = MutableStateFlow<IndependentVideo?>(null)
    internal val videoPlayback = localVideo.asStateFlow()
    private var endVideoJob: Job? = null
    fun independentPlan(): RoomPlan? = localVideo.value?.plan
    override fun videoAudio(): VideoAudio? = localVideo.value?.audio
    internal fun cueMoment(): com.isshoniband.v2.sync.CueMoment {
        val now = Clock.nowUs().toDouble()
        return com.isshoniband.v2.sync.cueMoment(plan(), videoAudio(), trackTiming, now, now - offsetUs())
    }
    internal fun currentFilePosition(video: IndependentVideo) = video.head(Clock.nowUs(), plan(), offsetUs())
    internal fun onRoomPlan(room: RoomPlan) {
        watchGpEnd(room)
        val current = localVideo.value ?: return
        if (room.loop != null) linkVideo() else publishVideo(current.roomChanged(room))
    }

    private fun publishVideo(next: IndependentVideo?) {
        if (next === localVideo.value) return
        endVideoJob?.cancel()
        val wasPlaying = localVideo.value?.playing == true
        localVideo.value = next
        if (!wasPlaying && next?.playing == true && Session.controller.value === this) {
            Session.exchange?.interrupt("本机视频已播放，未完成的传输已取消。")
        }
        endVideoJob = if (next != null && next.playing) imports.launch {
            while (localVideo.value === next) {
                val now = Clock.nowUs()
                val room = plan()
                val remaining = if (next.timing == null) {
                    next.plan.startAtHostUs + next.durationUs - next.plan.positionUs - now
                } else {
                    val end = next.timing.scoreAt(next.durationUs)
                    (room.hostUsAtTimeline(end) + offsetUs() - now).toLong()
                }
                if (remaining <= 0) {
                    localVideo.compareAndSet(next, next.seek(next.durationUs))
                    break
                }
                delay(((remaining + 999L) / 1000L).coerceIn(1L, 2_000L))
            }
        } else null
    }

    internal fun linkVideo() = publishVideo(null)

    internal fun changeVideoMode(mode: VideoMode): String? {
        if (mode == VideoMode.SYNC) {
            linkVideo()
            return null
        }
        val file = trackFile ?: return "视频还没准备好"
        if (!hasVideo || trackDurationUs <= 0L || loading) return "视频还没准备好"
        val room = plan()
        if (Session.state.value.practice != null || room.loop != null) return "请先关闭循环练习"
        val old = localVideo.value
        val source = if (old == null) store.videoSource(file, room.grid) else null
        val now = Clock.nowUs()
        val offset = offsetUs()
        val local = old ?: IndependentVideo.detach(room, now - offset, trackTiming,
            trackDurationUs, source, savedPoint)
        publishVideo(local.switchTo(mode, now, room, offset, fromSync = old == null))
        return null
    }

    /** 画面步进只发布一次本机状态。主机在这里也不能提交房间跳转。 */
    internal fun rescueVideo(step: BackStep, forward: Boolean): String? {
        val room = plan()
        if (!ready() || loading) return "等待房间起拍"
        if (Session.state.value.practice != null || room.loop != null) return "请先关闭循环练习"
        val file = trackFile ?: return "视频还没准备好"
        if (!hasVideo || trackDurationUs <= 0L) return "视频还没准备好"
        val current = localVideo.value
        // 连按时第二个事件可能先于重绘到达，沿用上一次移拍结果。
        if (current != null) {
            if (current.following) moveVideo(step, forward)
            return null
        }
        val source = store.videoSource(file, room.grid)
        val now = Clock.nowUs()
        val offset = offsetUs()
        val local = IndependentVideo.detach(room, now - offset, trackTiming, trackDurationUs, source, savedPoint)
        val moved = if (room.state == PlanState.STOPPED) {
            val waiting = local.switchTo(VideoMode.BEAT, now, room, offset, fromSync = true)!!
            waiting.move(step, forward, now, 0, room, offset).takeIf { it !== waiting }
        } else local.rescue(step, forward, now, room, offset)
        if (moved == null) return "这一步超出视频范围"
        publishVideo(moved)
        return null
    }

    internal fun toggleVideo(): String? {
        val current = localVideo.value ?: return null
        val room = plan()
        if (current.following) return "已跟随房间启停，切换自由可单独暂停"
        if (current.mode == VideoMode.BEAT && !room.isPlaying) return "请先启动房间节拍器"
        val next = current.toggle(Clock.nowUs(), player.videoLeadUs, room, offsetUs())
        publishVideo(next)
        return if (!current.playing && !next.playing) "视频太短，无法对齐当前拍点" else null
    }

    internal fun moveVideo(step: BackStep, forward: Boolean) {
        val current = localVideo.value ?: return
        publishVideo(current.move(step, forward, Clock.nowUs(), player.videoLeadUs, plan(), offsetUs()))
    }

    internal fun scrubVideo(positionUs: Long) {
        val current = localVideo.value ?: return
        if (current.mode != VideoMode.FREE) return
        publishVideo(current.seek(positionUs, current.playing, Clock.nowUs() + player.videoLeadUs))
    }

    internal fun seekVideo(positionUs: Long) {
        val current = localVideo.value ?: return
        publishVideo(current.jump(positionUs, plan(), Clock.nowUs(), offsetUs()))
    }

    // 直接打开文件时，曲库草稿与房间可能用同一个键。在写入单拍前保留原视频谱拍数。
    internal fun preserveVideoMeter(file: File, next: Grid) {
        val before = store.videoSource(file, plan().grid) ?: return
        if (before.beatsPerBar != next.beatsPerBar) store.setVideoMeter(file, before, before.beatsPerBar)
    }

    internal fun videoMeter(beats: Int) {
        val current = localVideo.value ?: return
        if (current.playing || current.grid.beatsPerBar == beats) return
        val file = trackFile ?: return
        val source = store.setVideoMeter(file, current.grid, beats)
        val grid = videoFileGrid(source, savedPoint, plan().grid, trackTiming)
        publishVideo(current.copy(plan = current.plan.copy(grid = grid)).roomChanged(plan()))
    }

    // ---------- TimeBase ----------
    override fun plan(): RoomPlan = Session.plan.value
    override fun offsetUs(): Double = Session.offsetUs()
    override fun ready(): Boolean = Session.clockReady()

    /** 此刻耳朵（应当）听到的房间时间轴位置，界面进度 / 拍点显示用 */
    fun timelineNowUs(): Double = plan().timelineAtHostUs(Clock.nowUs() - offsetUs())

    fun start() {
        player.timeBase = this
        haptics.timeBase = this
        applyAll()
        player.start()
        haptics.start()
        reportTrack()
    }

    /** 释放要等线程退出（最多约 1 秒），放后台做，不卡界面 */
    fun release() {
        player.monitor = null
        cueDrafts.clear()
        linkVideo()
        imports.cancel()
        loadId++
        player.timeBase = null
        haptics.timeBase = null
        Thread({
            haptics.release()
            player.release()
        }, "band-teardown").start()
    }

    private fun applyAll() {
        player.audioOffsetMs = audioOffsetMs
        player.musicGain = Gain.linear(musicVolume, musicGainDb, trackMuted || invalidPosition)
        // 节拍器静音只压音量，震动照样按拍走
        player.accentEnabled = accentEnabled
        haptics.accentEnabled = accentEnabled
        player.clickCountOnly = countOnly
        player.clickGain = Gain.linear(metroVolume, metroGainDb, metroMuted)
        haptics.enabled = hapticEnabled
        haptics.strength = hapticStrength / 100f
        haptics.offsetMs = hapticOffsetMs
    }

    // ---------- 分轨 ----------

    /** 先在后台打开并解出第一块。快速换歌、清除或离房后丢弃迟到的结果。 */
    fun loadTrack(
        file: File,
        song: String = Session.state.value.let {
            if (it.role == com.isshoniband.v2.sync.Role.HOST) it.bookmarks.presetName else ""
        },
        follow: Boolean? = null,
        onReady: () -> Unit = {}
    ) {
        val songId = Session.state.value.bookmarks.songId
        if (!Session.canPickTrack(songId) || Session.controller.value !== this || loading) return
        val id = ++loadId
        loading = true
        errorText = ""
        imports.launch {
            var pending: TrackSource? = null
            try {
                withContext(Dispatchers.IO) { pending = TrackSource.open(file) }
                if (loadId != id || Session.controller.value !== this@RoomController) return@launch
                if (!Session.canPickTrack(songId)) {
                    errorText = "房间已换曲或开始播放，请暂停后重新选分轨。"
                    return@launch
                }
                val source = checkNotNull(pending)
                val scope = song.takeIf { it.isNotBlank() && store.librarySnapshot().files.containsPart(it, file.name) }.orEmpty()
                val point = store.point(file, scope)
                val followSpeed = follow ?: store.speedChoice(file, scope) ?: false
                val sourceTempo = store.sourceGrid(file)?.let { it.autoBpmCenti ?: it.bpm * 100 }
                followCenti = sourceTempo.takeIf { followSpeed }
                linkVideo()
                player.setPreparedSource(source, (point ?: ScorePoint()).timing(plan().grid, followCenti))
                if (follow != null && song.isNotEmpty()) store.setSpeed(file, song, follow)
                pending = null
                trackFile = file
                mediaSong = song
                Session.refreshLanes()
                fileName = file.name
                loaded = true
                trackDurationUs = source.durationUs
                hasVideo = source.canShowVideo
                videoMuted = false
                savedPoint = point
                updateTiming(plan().grid)
                applyAll()
                errorText = if (source.videoUnavailable) "本机无法显示这个视频，仍可播放音轨。" else ""
                onReady()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.w("IsshoniRoom", "加载失败", e)
                if (loadId == id) errorText = e.message ?: "无法打开这个文件"
            } finally {
                pending?.release()
                if (id == loadId) loading = false
            }
        }
    }

    /** 文件解码中断时只重开当前文件，不换歌、不动本机静音或全队播放。 */
    internal fun retryDecoder() {
        val track = trackFile ?: return
        if (!player.decodeFailed.value || loading || Session.controller.value !== this) return
        val songId = Session.state.value.bookmarks.songId
        val id = ++loadId
        loading = true
        errorText = ""
        imports.launch {
            var replacement: TrackSource? = null
            try {
                withContext(Dispatchers.IO) { replacement = TrackSource.open(track) }
                if (id != loadId || trackFile != track || Session.controller.value !== this@RoomController ||
                    Session.state.value.bookmarks.songId != songId) return@launch
                val next = checkNotNull(replacement)
                player.setPreparedSource(next, trackTiming)
                replacement = null
                trackDurationUs = next.durationUs
                reportTrack()
            } catch (cancel: CancellationException) {
                throw cancel
            } catch (_: Exception) {
                if (id == loadId) errorText = "无法重新打开分轨，暂停后可换一个文件。"
            } finally {
                replacement?.release()
                if (id == loadId) loading = false
            }
        }
    }

    fun clearTrack() {
        linkVideo()
        loadId++
        loading = false
        trackFile = null
        Session.refreshLanes()
        mediaSong = ""
        hasVideo = false
        videoMuted = false
        errorText = ""
        applyAll()
        try {
            player.setSource(null)
        } catch (_: Exception) {
        }
        fileName = ""
        loaded = false
        trackDurationUs = 0L
        savedPoint = null
        followCenti = null
        updateTiming(plan().grid)
    }

    internal fun onSongSaved(song: String) {
        if (trackFile != null) mediaSong = song
    }

    fun setPoint(point: ScorePoint?) {
        val file = trackFile ?: return
        if (plan().isPlaying || loading) return
        if (point == savedPoint) return
        Session.exchange?.invalidate(file)
        store.setPoint(file, point)
        savedPoint = point
        updateTiming(plan().grid)
    }

    fun updateTiming(grid: Grid) {
        val point = scorePoint
        trackTiming = point.timing(grid, followCenti)
        player.trackTiming = trackTiming
        invalidPosition = savedPoint?.correctionError(grid) != null
        if (invalidPosition && independentPlan() != null) linkVideo()
        val current = localVideo.value
        val file = trackFile
        if (current != null && file != null) {
            val next = videoFileGrid(store.videoSource(file, grid), savedPoint, grid, trackTiming)
            publishVideo(current.copy(plan = current.plan.copy(grid = next), strict = trackTiming).roomChanged(plan()))
        }
        applyAll()
        reportTrack(grid)
    }

    // A private score can give a solo metronome a finite timeline. It is never a member track.
    // 同曲选音轨和选谱互不干扰。曲目变更后只认新歌的本机记录。
    internal var gpChoice: Pair<String, String?>? = null
    private var gpEndUs = 0L
    private var gpGrid: Pair<Double, Int>? = null
    private var gpEndJob: Job? = null
    internal fun setPracticeScoreLength(endUs: Long) {
        if (!Session.state.value.personal || Session.controller.value !== this) return
        val g = plan().grid
        val key = g.effectiveBpm to g.beatsPerBar
        if (endUs == gpEndUs && (endUs == 0L || key == gpGrid)) return
        gpGrid = key
        gpEndUs = endUs
        if (!loaded) reportTrack()
    }

    private fun watchGpEnd(room: RoomPlan) {
        gpEndJob?.cancel()
        if (gpEndUs == 0L || loaded || !room.isPlaying || room.loop != null || !Session.state.value.personal) return
        val end = gpEndUs
        gpEndJob = imports.launch {
            val deadline = room.startAtHostUs + end - room.positionUs
            delay(((deadline - Clock.nowUs() + 999L) / 1000L).coerceAtLeast(1L))
            if (Session.controller.value === this@RoomController && !loaded && gpEndUs == end)
                Session.finishPersonalScore(room, end)
        }
    }

    private fun reportTrack(grid: Grid = plan().grid) {
        if (gpGrid != (grid.effectiveBpm to grid.beatsPerBar)) gpEndUs = 0L
        val endUs = if (loaded && !invalidPosition) trackTiming.endUs(trackDurationUs)
            else if (Session.state.value.personal) gpEndUs else 0L
        watchGpEnd(plan())
        val review = savedPoint?.correctionError(grid) != null
        Session.reportTrack(fileName, endUs, savedPoint != null && !review, review)
    }

    // ---------- 本机参数 ----------

    fun updateAudioOffset(v: Int) {
        audioOffsetMs = v.coerceIn(0, 2500)
        prefs.audioOffsetMs = audioOffsetMs
        applyAll()
        Session.reportOutputLead()
    }

    fun updateMusicVolume(v: Int) {
        musicVolume = v.coerceIn(0, 100); prefs.audioVolume = musicVolume; applyAll()
    }

    fun updateMusicGain(db: Int) {
        musicGainDb = db.coerceIn(0, 12); prefs.audioGainDb = musicGainDb; applyAll()
    }

    fun updateMetroVolume(v: Int) {
        metroVolume = v.coerceIn(0, 100); prefs.metronomeVolume = metroVolume; applyAll()
    }

    fun updateMetroGain(db: Int) {
        metroGainDb = db.coerceIn(0, 12); prefs.metronomeGainDb = metroGainDb; applyAll()
    }

    fun updateHapticEnabled(on: Boolean) {
        hapticEnabled = on; prefs.hapticEnabled = on; applyAll()
        Session.reportOutputLead()
    }

    fun updateHapticStrength(v: Int) {
        hapticStrength = v.coerceIn(0, 100); prefs.hapticStrength = hapticStrength; applyAll()
    }

    fun updateHapticOffset(v: Int) {
        hapticOffsetMs = v.coerceIn(-300, 300); prefs.hapticOffsetMs = hapticOffsetMs; applyAll()
        Session.reportOutputLead()
    }
}
