package com.isshoniband.v2.sync

import com.isshoniband.v2.rehearsal.RoomController
import android.content.Context
import android.os.Build
import android.util.Log
import com.isshoniband.v2.SessionService
import com.isshoniband.v2.net.ClientLink
import com.isshoniband.v2.net.DiscoveredRoom
import com.isshoniband.v2.net.Discovery
import com.isshoniband.v2.net.RoomNames
import com.isshoniband.v2.net.ShareListing
import com.isshoniband.v2.net.HostServer
import com.isshoniband.v2.net.MemberInfo
import com.isshoniband.v2.net.Msg
import com.isshoniband.v2.net.MsgType
import com.isshoniband.v2.prefs.HostSongBook
import com.isshoniband.v2.prefs.LocalPrefs
import com.isshoniband.v2.prefs.PresetStore
import com.isshoniband.v2.gp.GpFile
import com.isshoniband.v2.prefs.gpDraftKey
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import com.isshoniband.v2.net.localAddresses
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong

enum class Role { NONE, HOST, CLIENT }

private fun defaultDeviceName(): String = Build.MODEL ?: "我的设备"

data class SessionState(
    val screen: String = SCREEN_HOME,
    val role: Role = Role.NONE,
    val roomName: String = "",
    val selfName: String = defaultDeviceName(),
    val members: List<MemberInfo> = emptyList(),
    val connected: Boolean = false,
    /** 客户端：断线后正在自动重连 */
    val reconnecting: Boolean = false,
    /** 客户端：时钟已对上，可以按计划出声（主机恒为 true） */
    val clockReady: Boolean = false,
    val status: String = "",
    val offsetMs: Double = 0.0,
    val rttMs: Double = 0.0,
    val discovered: List<DiscoveredRoom> = emptyList(),
    val discoveryFailed: Boolean = false,
    val error: String = "",
    val hostIps: List<String> = emptyList(),
    val hostPort: Int = 0,
    val lastIp: String = "",
    val lastPort: Int = 0,
    val selfId: String = "",
    val bookmarks: RoomBookmarks = RoomBookmarks(),
    // 播放过程中保留已知最晚终点，成员暂时掉线不会使进度条缩短。
    val playingEndUs: Long = 0L,
    // 循环开启时所有定位限制在同一区间。关闭后仍在曲目里保留两个端点。
    val practice: PracticeLoop? = null,
    val personal: Boolean = false,
    val shares: List<ShareListing> = emptyList(),
    val transferring: Boolean = false,
    val pendingReview: List<MemberInfo> = emptyList(),
    val exchangeStatus: String = ""
) {
    /** 房间时间轴长度：所有人分轨结束位置里最晚的那个 */
    val roomEndUs: Long get() = maxOf(playingEndUs, members.maxOfOrNull { it.endUs } ?: 0L)

    internal fun withMembers(next: List<MemberInfo>, playing: Boolean, reportedEndUs: Long = 0L) =
        copy(members = next, shares = shares.filter { item -> next.any { it.id == item.owner } }, playingEndUs = if (playing) maxOf(roomEndUs, reportedEndUs) else 0L)

    companion object {
        const val SCREEN_HOME = "home"
        const val SCREEN_JOIN = "join"
        const val SCREEN_ROOM = "room"
    }
}

/**
 * 会话：房间、成员、对时、房间计划（RoomPlan）。
 *
 * 主机是唯一权威：所有播放状态变化都由主机生成一份新的 [RoomPlan] 整份广播。
 * 客户端只照着算，不做本地推测。音频 / 节拍器 / 震动怎么按计划出声，见 audio 包。
 */
object Session {

    private var appContext: Context? = null
    private var discovery: Discovery? = null
    @Volatile private var host: HostServer? = null
    private var songs: HostSongBook? = null
    @Volatile private var client: ClientLink? = null
    @Volatile private var acceptNextPlan = false
    @Volatile private var acceptNextBook = false
    internal var exchange: RoomExchange? = null
        private set
    private var scope: CoroutineScope? = null

    /** 广播保序：所有发往网络的消息走同一个单线程 */
    private var netScope: CoroutineScope? = null

    /** 用户主动离开时置 true，阻止自动重连 */
    @Volatile private var leaving = false

    /** 排练中（计划处于 PLAYING）时禁止局域网分发 */
    @Volatile
    var isRehearsing = false
        private set

    private val clockSync = ClockSync()
    private val epochCounter = AtomicLong(0)

    private val _state = MutableStateFlow(SessionState())
    val state = _state.asStateFlow()

    private val _plan = MutableStateFlow(RoomPlan())
    val plan = _plan.asStateFlow()

    /** 客户端最后一次上报的分轨信息，重连 / 对时就绪后要重新报 */
    @Volatile private var lastTrackName = ""
    @Volatile private var lastEndUs = 0L
    @Volatile private var lastLocated = false
    @Volatile private var lastReview = false
    @Volatile private var editingCues = false

    fun init(context: Context) {
        if (appContext == null) {
            val app = context.applicationContext
            appContext = app
            PresetStore(app).migratePoints(File(app.filesDir, "tracks"))
            val storage = com.isshoniband.v2.audio.MediaStorage(app)
            Thread({ runCatching { storage.clearTemp() } }, "isshoni-cleanup").start()
            discovery = Discovery(app)
            val saved = LocalPrefs(app).deviceName
            if (saved.isNotBlank()) {
                _state.update { it.copy(selfName = saved) }
            }
        }
    }

    // ---------- 时钟换算（音频线程会高频调用，保持轻量） ----------

    /** 本机时钟 − 主机时钟（微秒）。主机为 0 */
    fun offsetUs(): Double =
        if (_state.value.role == Role.CLIENT) clockSync.best()?.first ?: 0.0 else 0.0

    /** 时钟能不能用来按计划出声 */
    fun clockReady(): Boolean = when (_state.value.role) {
        Role.HOST -> true
        Role.CLIENT -> clockSync.ready
        Role.NONE -> false
    }

    fun hostNowUs(): Long = (Clock.nowUs() - offsetUs()).toLong()

    // ---------- 导航 ----------

    fun setName(name: String) {
        val trimmed = name.trim()
        if (trimmed.isBlank()) return
        _state.update { it.copy(selfName = trimmed) }
        appContext?.let { LocalPrefs(it).deviceName = trimmed }
    }

    fun goJoin() {
        _state.update { it.copy(screen = SessionState.SCREEN_JOIN, error = "") }
        refreshRooms()
    }

    fun goHome() {
        if (_state.value.role == Role.CLIENT) leaveRoom()
        discovery?.stopDiscovery()
        _state.update { it.copy(screen = SessionState.SCREEN_HOME, error = "") }
    }

    fun refreshRooms() {
        _state.update { it.copy(discovered = emptyList(), discoveryFailed = false) }
        discovery?.startDiscovery(
            onRoom = { room ->
                _state.update { st ->
                    val others = st.discovered.filterNot { it.host == room.host && it.port == room.port }
                    st.copy(discovered = others + room)
                }
            },
            onLost = { name ->
                _state.update { st ->
                    st.copy(discovered = st.discovered.filterNot { it.serviceId == name })
                }
            },
            onFailure = { _state.update { it.copy(discoveryFailed = true) } }
        )
    }

    /** 选择只写入本机曲目。只有经过分享确认才向房间开放文件。 */
    fun chooseTrack(file: File?) {
        if (!isHost() || _plan.value.isPlaying) return
        endLoop()
        // 临时分轨只负责本机播放。名称、BPM 和书签都由当前房间保留。
        if (_state.value.bookmarks.presetName.isNotEmpty()) editSongs { choosePart(file?.name.orEmpty()) }
    }

    // ---------- 建房 / 加入 / 离开 ----------

    @OptIn(ExperimentalCoroutinesApi::class)
    private fun newScopes() {
        scope = CoroutineScope(Dispatchers.Default + SupervisorJob())
        netScope = CoroutineScope(Dispatchers.IO.limitedParallelism(1) + SupervisorJob())
    }

    private fun prepareExchange() {
        val ctx = appContext ?: return
        val owner = scope ?: return
        exchange = RoomExchange(ctx, _state, owner, outgoing = { msg ->
            val server = host
            val peer = client
            netScope?.launch {
                if (owner === scope && msg.songId == _state.value.bookmarks.songId) {
                    if (server != null) server.broadcast(msg)
                    else if (peer != null && peer === client) peer.send(msg)
                }
            }
        }, reload = { library -> songs?.reload(library); refreshLanes() })
    }

    internal fun recordSource(file: File, grid: Grid, point: ScorePoint?) {
        if (_plan.value.isPlaying) return
        val store = PresetStore(appContext ?: return)
        exchange?.invalidate(file)
        if (store.point(file) != point) store.setPoint(file, point)
        (songs ?: store.previewBook(file.name)).recordSource(file.name, grid)
    }

    // 本机复用同一时钟、音频服务和书签，不监听端口，也不注册发现服务。
    fun startPractice() {
        val context = appContext ?: return
        leaveRoom()
        leaving = false
        songs = PresetStore(context).openSongBook(personal = true)
        epochCounter.set(0)
        setPlan(RoomPlan(grid = (songs?.savedGrid ?: Grid()).forPractice()))
        _state.update { it.copy(
            screen = SessionState.SCREEN_ROOM, role = Role.HOST, personal = true,
            roomName = "个人练习", connected = true, clockReady = true, selfId = "host",
            members = listOf(MemberInfo("host", it.selfName, ready = true)),
            bookmarks = songs?.snapshot ?: RoomBookmarks()
        ) }
        startRoomAudio(context)
        SessionService.start(context, "个人练习")
    }

    fun renameRoom(value: String) {
        val server = host ?: return
        val title = RoomNames.label(value)
        if (title.isBlank() || title == _state.value.roomName || _state.value.personal) return
        _state.update { it.copy(roomName = title) }
        discovery?.register(title, server.port, _state.value.selfName)
        appContext?.let { SessionService.start(it, "主持中 · $title") }
        netScope?.launch { if (host === server) server.rename(title) }
    }

    fun createRoom(roomName: String = RoomNames.initial()) {
        if (_state.value.role != Role.NONE) return
        leaveRoom()
        leaving = false
        val selfName = _state.value.selfName

        lateinit var newHost: HostServer
        newHost = HostServer(selfName, roomName, object : HostServer.Listener {
            override fun onMembersChanged(members: List<MemberInfo>): Long {
                if (host !== newHost) return 0L
                _state.update { if (host === newHost) it.withMembers(members, _plan.value.isPlaying) else it }
                scope?.launch(Dispatchers.Main.immediate) { if (host === newHost) exchange?.prune() }
                return _state.value.roomEndUs
            }

            override fun onClientMessage(fromId: String, msg: Msg) {
                if (host !== newHost) return
                when (msg.type) {
                    MsgType.CLOCK_PING -> {
                        val now = Clock.nowUs()
                        newHost.sendTo(
                            fromId,
                            Msg(type = MsgType.CLOCK_PONG, from = "host", t1 = msg.t1, t2 = now, t3 = now)
                        )
                    }

                    MsgType.TRACK -> newHost.updateTrack(fromId, msg)
                    MsgType.RESYNC -> {
                        val b = _state.value.bookmarks
                        newHost.sendTo(fromId, Msg(MsgType.BOOKMARKS, from = "host", bookmarks = b))
                        newHost.sendTo(fromId, Msg(MsgType.PLAN, from = "host", songId = b.songId, plan = _plan.value))
                    }
                    MsgType.SONG_OFFER -> scope?.launch(Dispatchers.Main.immediate) {
                        if (host === newHost) exchange?.receiveDirectory(msg, newHost, fromId)
                    }
                }
            }

            override fun onLog(text: String) {
                if (host === newHost) _state.update { it.copy(status = text) }
            }
        }, currentSongId = { _state.value.bookmarks.songId })

        // 先准备快照再监听。中途加入和断线重连都拿到整份计划与当前歌曲的书签。
        songs = appContext?.let { PresetStore(it).openSongBook() }
        _state.update { it.copy(bookmarks = songs?.snapshot ?: RoomBookmarks()) }
        epochCounter.set(0)
        setPlan(RoomPlan(grid = songs?.savedGrid ?: Grid()))
        host = newHost
        newHost.initialMessages = {
            // 客户端已加入服务端名单，在发送第一条计划前退出单人循环。
            if (host === newHost) exitSoloPractice()
            val snapshot = _state.value
            listOf(
                Msg(type = MsgType.BOOKMARKS, from = "host", bookmarks = snapshot.bookmarks),
                Msg(type = MsgType.PLAN, from = "host", plan = _plan.value,
                    songId = snapshot.bookmarks.songId, endUs = snapshot.roomEndUs)
            ) + snapshot.shares.map { it.message(snapshot.bookmarks.songId) }
        }
        if (!newHost.start()) {
            host = null
            songs = null
            _state.update { it.copy(error = "端口被占用，房间创建失败", bookmarks = RoomBookmarks()) }
            return
        }

        discovery?.register(roomName, newHost.port, selfName)
        newScopes()
        prepareExchange()

        _state.update {
            it.copy(
                screen = SessionState.SCREEN_ROOM,
                role = Role.HOST,
                roomName = roomName,
                connected = true,
                clockReady = true,
                status = "房间里还没有别人",
                members = newHost.membersSnapshot(),
                error = "",
                hostPort = newHost.port,
                selfId = "host"
            )
        }
        netScope?.launch { newHost.broadcastMembers() }
        appContext?.let { context ->
            scope?.launch(Dispatchers.IO) {
                localAddresses(context).collect { ips ->
                    _state.update { if (host === newHost) it.copy(hostIps = ips) else it }
                }
            }
            startRoomAudio(context)
            SessionService.start(context, "主持中 · $roomName")
        }
    }

    fun joinRoom(roomName: String, ip: String, port: Int) {
        if (_state.value.role != Role.NONE) return
        discovery?.stopDiscovery()
        closeSession(stayOnJoin = true)
        leaving = false
        newScopes()
        prepareExchange()
        setPlan(RoomPlan())
        _state.update {
            it.copy(
                screen = SessionState.SCREEN_JOIN,
                role = Role.CLIENT,
                roomName = roomName,
                connected = false,
                clockReady = false,
                status = "连接中…",
                error = "",
                lastIp = ip,
                lastPort = port
            )
        }
        scope?.launch { connectLoop(ip, port, firstAttempt = true) }
    }

    fun cancelJoin() {
        if (_state.value.screen != SessionState.SCREEN_JOIN || _state.value.role != Role.CLIENT) return
        closeSession(stayOnJoin = true)
        refreshRooms()
    }

    /** 连上为止；断线后由 onDisconnected 再次进入 */
    private suspend fun connectLoop(ip: String, port: Int, firstAttempt: Boolean) {
        val owner = scope ?: return
        var attempt = 0
        while (owner === scope && owner.isActive && !leaving && _state.value.role == Role.CLIENT) {
            // 读线程和写失败都可能报断开，同一条连接只处理一次
            val handled = AtomicBoolean(false)
            lateinit var link: ClientLink
            link = ClientLink(ip, port, _state.value.selfName, object : ClientLink.Listener {
                override fun onMessage(msg: Msg) {
                    if (client !== link || leaving) return
                    // 收包即取时间戳。所有消息按同一顺序生效，避免旧连接的样本越过新握手。
                    val receivedUs = Clock.nowUs()
                    if (msg.type == MsgType.ROOM_ENDED) handled.set(true)
                    owner.launch(Dispatchers.Main.immediate) {
                        if (client === link && !leaving) handleHostMessage(msg, receivedUs)
                    }
                }

                override fun onDisconnected(reason: String) {
                    if (client !== link || leaving || !handled.compareAndSet(false, true)) return
                    Log.w(TAG, "连接断开：$reason")
                    // 不清对时样本、不停计划：短暂断网时照旧按原计划出声，排练不中断
                    _state.update {
                        it.copy(connected = false, reconnecting = !leaving, shares = emptyList(), exchangeStatus = "", status = "已断开，正在重连…")
                    }
                    owner.launch(Dispatchers.Main.immediate) { if (client === link) exchange?.clear() }
                    if (!leaving) owner.launch {
                        delay(1_000)
                        if (client === link && owner === scope) connectLoop(ip, port, firstAttempt = false)
                    }
                }

                override fun onLog(text: String) {
                    if (client === link && !leaving) _state.update { it.copy(status = text) }
                }
            }, outputLeadMs = localLeadMs())
            withContext(Dispatchers.Main.immediate) {
                if (owner !== scope || leaving) return@withContext
                acceptNextPlan = true
                acceptNextBook = true
                client = link
            }
            if (client !== link) return
            val ok = withContext(Dispatchers.IO) {
                link.connect().also { if (client !== link || leaving) link.close() }
            }
            if (client !== link || leaving || handled.get()) return
            if (ok) {
                // 主机可能已经重开过房间（epoch 从头算），重连后的第一份计划无条件接受
                withContext(Dispatchers.Main.immediate) {
                    if (client !== link || leaving || handled.get()) return@withContext
                    appContext?.let {
                        if (_state.value.screen == SessionState.SCREEN_JOIN) startRoomAudio(it)
                        // 断线期间主机可能改了房名，重连后通知也应使用最新名称。
                        SessionService.start(it, "已加入 · ${_state.value.roomName}")
                    }
                    _state.update { it.copy(screen = SessionState.SCREEN_ROOM, connected = true,
                        reconnecting = false, status = "已连接，对时中…", error = "") }
                }
                if (client !== link || leaving || handled.get()) return
                startClientClock(link)
                return
            }
            attempt++
            if (firstAttempt && attempt == 1) {
                _state.update { it.copy(error = "连不上 $ip:$port，正在重试…", reconnecting = true) }
            }
            delay(2_000)
        }
    }

    private val _controller = MutableStateFlow<RoomController?>(null)
    val controller = _controller.asStateFlow()

    fun startRoomAudio(context: Context) {
        if (_controller.value == null && _state.value.role != Role.NONE) {
            _controller.value = RoomController(context.applicationContext).also { it.start() }
            refreshLanes()
            reportOutputLead()
        }
    }

    fun releaseRoomAudio() {
        _controller.value?.release()
        _controller.value = null
    }

    fun leaveRoom() = closeSession()

    fun finishRoom() = closeSession(announceEnd = isHost() && !_state.value.personal)

    private fun closeSession(announceEnd: Boolean = false, stayOnJoin: Boolean = false) {
        leaving = true
        releaseRoomAudio()
        appContext?.let { SessionService.stop(it) }
        exchange?.clear()
        exchange = null
        scope?.cancel()
        scope = null
        netScope?.cancel()
        netScope = null
        val previous = host
        host = null
        previous?.stop(announceEnd)
        songs = null
        client?.close()
        client = null
        discovery?.unregister()
        clockSync.reset()
        lastTrackName = ""
        lastEndUs = 0L
        lastLocated = false
        lastReview = false
        editingCues = false
        setPlan(RoomPlan())
        _state.update { SessionState(selfName = it.selfName,
            screen = if (stayOnJoin) SessionState.SCREEN_JOIN else SessionState.SCREEN_HOME) }
    }

    // ---------- 主机：播放控制 ----------

    private fun isHost() = _state.value.role == Role.HOST

    /** 书签只由主机写入。列表更新不重发播放计划，也不改变音频 epoch。 */
    private fun editSongs(edit: HostSongBook.() -> Unit) {
        if (!isHost()) return
        val book = songs ?: return
        val server = host
        val before = book.snapshot
        book.edit()
        refreshLanes()
        val next = book.snapshot
        if (next === before) return
        if (before.changedSong(next)) exchange?.clear() else exchange?.withdraw(true)
        _state.update { it.copy(bookmarks = next, playingEndUs = if (before.changedSong(next)) 0L else it.playingEndUs) }
        if (before.changedSong(next) && _state.value.personal) _controller.value?.setPracticeScoreLength(0L)
        refreshPractice()
        if (server == null) return
        netScope?.launch {
            server.broadcast(Msg(type = MsgType.BOOKMARKS, from = "host", bookmarks = next))
            if (before.changedSong(next)) server.broadcastMembers()
        }
    }

    @Synchronized
    private fun refreshPractice() {
        val old = _state.value.practice ?: return
        val range = songs?.rememberedLoop(_plan.value.grid, lastEndUs)
        if (range == null || !isSolo()) return endLoop()
        if (range == old) return
        if (_plan.value.loop != null && _plan.value.isPlaying) pause()
        _state.update { it.copy(practice = range) }
        if (_plan.value.positionUs !in range) rewind()
    }

    // 从本地曲库明确选择入口。分轨启动只读独立草稿，绝不反查并打开某个关联曲目。
    internal fun isGpDraft(id: String) = isHost() && songs?.isDraftFor(gpDraftKey(id)) == true

    internal fun startFromLibrary(solo: Boolean, song: String, part: File?,
                                  score: GpFile? = null) {
        if (score != null) {
            if (_state.value.role != Role.NONE || song.isNotBlank() || part != null) return
            if (solo) startPractice() else createRoom(RoomNames.initial(score.name.substringBeforeLast('.'), null))
            val ctrl = _controller.value ?: return
            if (!isHost()) return
            editSongs { openGp(score.id) }
            ctrl.gpChoice = _state.value.bookmarks.songId to score.id
            setGrid(songs?.savedGrid ?: score.grid() ?: Grid())
            return
        }
        if (_state.value.role != Role.NONE || (part == null && song.isBlank())) return
        if (solo) startPractice() else createRoom(RoomNames.initial(song, part))
        val ctrl = _controller.value ?: return
        if (!isHost()) return
        if (part == null) {
            openSong(song)
        } else {
            ctrl.loadTrack(part, "") {
                editSongs { openFile(part.name) }
                setGrid(songs?.savedGrid ?: Grid())
                chooseTrack(part)
            }
        }
    }

    fun openSong(name: String) {
        val ctrl = _controller.value ?: return
        if (!isHost() || _plan.value.isPlaying || ctrl.loading) return
        val context = appContext ?: return
        val catalog = PresetStore(context).librarySnapshot()
        if (name.isNotEmpty() && catalog.tracks.none { it.name == name }) return
        val selected = if (name.isBlank()) "" else catalog.files.selection(name, _state.value.personal)
        endLoop()
        rewind()
        ctrl.clearTrack()
        editSongs {
            if (name.isEmpty()) resetSong() else openSong(name)
        }
        setGrid(songs?.savedGrid ?: Grid())
        if (selected.isNotEmpty() && catalog.files.containsPart(name, selected) && File(selected).name == selected) {
            val file = File(File(context.filesDir, "tracks"), selected)
            if (file.isFile) ctrl.loadTrack(file) { chooseTrack(file) }
            else ctrl.errorText = "找不到原来的分轨，请重新选择。"
        }
    }

    internal fun createSong(
        title: String, file: File?, audition: Grid?, point: ScorePoint?, score: GpFile? = null
    ) {
        val ctrl = _controller.value ?: return
        if (!isHost() || _plan.value.isPlaying || ctrl.loading || title.isBlank()) return
        endLoop()
        rewind()
        ctrl.clearTrack()
        if (file != null && audition != null) appContext?.let { PresetStore(it).setPoint(file, point) }
        editSongs { newSong(title, file?.name.orEmpty(), Grid(), audition) }
        val song = _state.value.bookmarks
        if (score != null && song.presetName.isNotBlank()) {
            appContext?.let { PresetStore(it).gp.attach(score.id, song.presetName) }
            ctrl.gpChoice = song.songId to score.id
        }
        // 同时选了分轨时，以试听或已有的音视频编排为准，GP 单独定位。
        val scoreGrid = if (file == null) score?.grid() else null
        setGrid(scoreGrid ?: songs?.savedGrid ?: Grid())
        if (file != null) ctrl.loadTrack(file) { chooseTrack(file) }
    }

    fun selectSong(name: String) {
        if (!isHost() || _plan.value.isPlaying) return
        endLoop()
        var target: Grid? = null
        editSongs { target = select(name)?.grid() }
        target?.let { setGrid(it); editSongs { regrid(_plan.value.grid) } }
    }

    internal fun canPickTrack(songId: String): Boolean =
        _state.value.role != Role.NONE && _state.value.bookmarks.songId == songId && !_plan.value.isPlaying

    internal fun saveReferencePoint(file: File, point: ScorePoint?) {
        if (!isHost() || _plan.value.isPlaying) return
        val store = PresetStore(appContext ?: return)
        val song = _state.value.bookmarks.presetName
        val files = store.librarySnapshot().files
        val scope = song.takeIf { files.containsPart(it, file.name) }.orEmpty()
        if (!files.maySaveReference(song, file.name) || store.point(file, scope) == point) return
        exchange?.invalidate(file)
        store.setPoint(file, point)
    }

    fun applyPreview(grid: Grid, source: File? = null) {
        if (!isHost() || _plan.value.isPlaying) return
        // 独立分轨与当前房间草稿可能共用同一份网格。先按旧拍数换算书签，再写入新值。
        if (source != null && songs?.isDraftFor(source.name) != true) songs?.recordSource(source.name, grid)
        setGrid(grid)
    }

    fun saveSong(name: String) {
        if (!isHost() || _plan.value.isPlaying || _state.value.bookmarks.presetName.isNotEmpty()) return
        val ctrl = _controller.value ?: return
        if (ctrl.loading) return
        editSongs { saveWithPart(name, _plan.value.grid, ctrl.trackFile?.name.orEmpty()) }
        if (_state.value.bookmarks.presetName == name) ctrl.onSongSaved(name)
    }
    private fun personalBook(): HostSongBook? {
        val ctrl = _controller.value ?: return null
        return songs ?: PresetStore(appContext ?: return null).previewBook(ctrl.trackFile?.name ?: ("/member/" + _state.value.bookmarks.songId), ctrl.cueSong)
    }

    internal fun refreshLanes() {
        val ctrl = _controller.value ?: return
        ctrl.applyLanes(personalBook()?.lanes.orEmpty(), _plan.value.grid)
    }

    internal fun setLanes(next: List<CueLane>): Boolean {
        val book = personalBook() ?: return false
        if (runCatching { next.validateLanes(next.map { it.media }.toSet()) }.isFailure) return false
        val media = next.map { it.media }.filter { it.isNotEmpty() }
        // 个人提示的媒体关联不属于公共编排。不要改书签修订号、广播或重置排练。
        book.includeParts(media, localOnly = true)
        if (book.lanes != next) {
            exchange?.withdraw(true)
            exchange?.withdraw(false)
        }
        book.setLanes(next)
        refreshLanes()
        return true
    }

    internal fun copyRoomArrangement(): String {
        val ctrl = _controller.value ?: return ""
        if (songs != null || _plan.value.isPlaying) return ""
        val store = PresetStore(appContext ?: return "")
        val copy = store.previewBook("")
        val room = _state.value.bookmarks
        copy.newSong(room.presetName.ifEmpty { "房间编排" }, "", _plan.value.grid)
        copy.replaceLabels(room.items.singleFunctionMarks(), _plan.value.grid)
        copy.includeParts(listOfNotNull(ctrl.trackFile?.name) + ctrl.cueLanes.map { it.media })
        copy.setLanes(ctrl.cueLanes)
        ctrl.cueSong = copy.snapshot.presetName
        refreshLanes()
        return ctrl.cueSong
    }

    fun deleteSong(name: String) = editSongs { delete(name) }

    // 每次点击都用最新书签列表和主机时钟，连续点击不依赖上一帧的界面快照。
    internal fun addBookmark(): String? {
        if (!isHost()) return null
        val st = _state.value
        val plan = _plan.value
        val now = Clock.nowUs()
        val point = plan.videoTimeUs(now.toDouble()).toLong()
        if (point < 0L) return "正式首拍后可以添加书签。"
        if (!point.insideSong(st.roomEndUs)) return "已超出全队分轨范围，无法添加书签。"
        if (point / 1000L > BookmarkArchiveLimitMs) return "书签位置不能超过 24 小时。"
        if (st.bookmarks.items.size >= BookmarkCountLimit) return "书签已满，请先删除不用的书签。"
        editSongs { add(snapshot.capture(plan, now)) }
        return null
    }

    internal fun editBookmark(draft: BookmarkDraft, name: String, positionMs: Long, bar: Int?, beat: Int?) =
        editSongs { edit(draft, name, positionMs, bar, beat) }

    internal fun newLabel(): BookmarkDraft = _state.value.bookmarks.capture(_plan.value, hostNowUs()).copy(creating = true)

    internal fun saveLabel(draft: BookmarkDraft, mark: SongBookmark?): String? {
        val book = _state.value.bookmarks
        if (!isHost() || draft.revision != book.revision) return "标签已更新，请重新打开"
        if (mark != null && (mark.id != draft.mark.id || (mark.meterChange != null && mark.tempoChange != null)))
            return "每个标签只能选一种功能"
        val old = book.items.find { it.id == draft.mark.id }
        if (draft.creating && old != null) return "标签已存在，请重新打开"
        if (draft.creating && book.items.size >= BookmarkCountLimit) return "标签数量已达上限"
        if (!draft.creating && old == null) return "找不到原标签"
        val marks = book.items.filterNot { it.id == draft.mark.id } + listOfNotNull(mark)
        val current = _plan.value
        val g = current.grid.withArrangement(marks)
        if (current.isPlaying && g != current.grid) return "请暂停后再调整编排"
        editSongs { replaceLabels(marks, g) }
        if (g != current.grid) {
            publish(current.copy(grid = g, epoch = epochCounter.incrementAndGet(), loop = null))
            refreshPractice()
        }
        return null
    }

    internal fun deleteBookmark(draft: BookmarkDraft) = saveLabel(draft, null)

    /** 只把曲目标签随房间广播。音频和屏幕文字永远由本机保存。 */
    internal fun moveLabel(draft: BookmarkDraft, row: CueRow?, song: SongBookmark?, cue: Cue?): String? {
        val book = _state.value.bookmarks
        val ctrl = _controller.value ?: return "请重新打开标签"
        if (!isHost() || ctrl.loading || draft.revision != book.revision || draft.creating ||
            _plan.value.isPlaying) return "请暂停后重新打开标签"
        val current = _plan.value
        val lanes = ctrl.cueLanes
        val media = ctrl.trackFile?.name.orEmpty()
        val marks: List<SongBookmark>
        val next: List<CueLane>
        if (row == null) {
            if (song != null || cue == null || !cue.singleFunction() || draft.mark !in book.items ||
                cue.mark.id != draft.mark.id) return "原标签已变化"
            marks = book.items.filterNot { it.id == draft.mark.id }
            val ids = lanes.firstOrNull { it.enabled && it.media == media }?.cues.orEmpty().map { it.mark.id }
            next = lanes.withPersonalCue(media, cue.copy(mark = cue.mark.uniqueAgainst(ids)))
        } else {
            if (song == null || cue != null || song.id != row.cue.mark.id ||
                (song.meterChange != null && song.tempoChange != null)) return "标签内容无效"
            if (book.items.size >= BookmarkCountLimit) return "曲目标签数量已达上限"
            marks = book.items + song.uniqueAgainst(book.items.map { it.id })
            next = lanes.editCue(row, null, media) ?: return "原音轨标签已变化"
        }
        val g = current.grid.withArrangement(marks)
        var saved = false
        editSongs { saved = moveLabel(book, lanes, marks, next, g) }
        if (!saved) return "未转换，请检查标签数量、语音容量和当前分轨"
        exchange?.withdraw(false)
        if (g != current.grid) {
            publish(current.copy(grid = g, epoch = epochCounter.incrementAndGet(), loop = null))
            refreshPractice()
        }
        return null
    }

    fun jumpToBookmark(id: String): String? {
        if (!isHost()) return null
        val mark = songs?.snapshot?.items?.find { it.id == id } ?: return null
        val state = _state.value
        mark.issue(_plan.value.grid)?.let { return it }
        val point = mark.exactUs(_plan.value.grid)
        if (!point.insideSong(state.roomEndUs)) return "书签已超出当前分轨范围。"
        if (state.practice != null && point !in state.practice) return "请先关闭循环练习，再跳到区间外。"
        publish(PlanMath.planBookmark(_plan.value, mark, epochCounter.incrementAndGet()))
        return null
    }

    private fun isSolo(): Boolean = isHost() && _state.value.members.size == 1 && (_state.value.personal || host?.membersSnapshot()?.size == 1)

    @Synchronized
    fun useSavedLoop(): Boolean {
        val range = songs?.rememberedLoop(_plan.value.grid, lastEndUs) ?: return false
        return configureLoop(range.a, range.b)
    }

    @Synchronized
    fun configureLoop(aId: String, bId: String): Boolean {
        if (!isSolo()) return false
        val book = songs ?: return false
        val cur = _plan.value
        val range = book.snapshot.range(aId, bId, cur.grid, lastEndUs) ?: return false
        if (book.rememberLoop(range)) exchange?.withdraw(true)
        _state.update { it.copy(practice = range) }
        if (cur.isPlaying) {
            publish(PlanMath.loopPlay(cur.grid, range, launchTimeUs(), epochCounter.incrementAndGet()))
        } else {
            publish(PlanMath.planSeek(cur, range.startUs, epochCounter.incrementAndGet()))
        }
        return _state.value.practice != null
    }

    @Synchronized
    private fun exitSoloPractice() {
        _state.update { it.copy(practice = null) }
        val current = _plan.value
        if (current.loop != null) publish(PlanMath.withoutLoop(current, Clock.nowUs(), epochCounter.incrementAndGet()))
    }

    @Synchronized
    fun endLoop() {
        val cur = _plan.value
        if (!isHost() || (_state.value.practice == null && cur.loop == null)) return
        exitSoloPractice()
    }

    private fun localLeadMs(): Int {
        val ctrl = _controller.value
        if (ctrl != null) return outputLeadMs(ctrl.audioOffsetMs, ctrl.hapticEnabled, ctrl.hapticOffsetMs, ctrl.player.outputQueueLeadMs)
        val prefs = LocalPrefs(appContext ?: return 0)
        return outputLeadMs(prefs.audioOffsetMs, prefs.hapticEnabled, prefs.hapticOffsetMs, 350)
    }

    // 只在下发新计划时计算。各自的耳机和震动补偿仍在各自的输出端完成。
    private fun launchTimeUs(): Long {
        val lead = startLeadUs(localLeadMs(), host?.maxOutputLeadMs() ?: 0)
        return Clock.nowUs() + lead
    }

    fun reportOutputLead() {
        if (_state.value.role == Role.CLIENT) sendTrackInfo()
    }

    @Synchronized
    fun play() = requestPlay(false)

    fun resolveReview(proceed: Boolean, quiet: Boolean) {
        val pending = _state.value.pendingReview
        _state.update { it.copy(pendingReview = emptyList()) }
        if (!proceed || pending.isEmpty()) return
        if (quiet) appContext?.getSharedPreferences("arrangement", 0)?.edit()
            ?.putLong("ignoreUntil", System.currentTimeMillis() + 86_400_000L)?.apply()
        requestPlay(true)
    }

    @Synchronized private fun requestPlay(confirmed: Boolean) {
        if (!isHost() || _controller.value?.loading == true) return
        val cur = _plan.value
        val state = _state.value
        val problem = cur.grid.arrangement?.errors?.values?.firstOrNull()
        fun notice(text: String) { _controller.value?.errorText = text }
        if (problem != null) return notice("编排未能播放 · $problem")
        val members = host?.membersSnapshot() ?: state.members
        val waiting = members.filter { it.id != "host" && (!it.ready || it.appliedEpoch != cur.epoch) }
        if (waiting.isNotEmpty()) {
            val server = host
            netScope?.launch {
                val b = _state.value.bookmarks
                for (member in waiting) {
                    server?.sendTo(member.id, Msg(MsgType.BOOKMARKS, from = "host", bookmarks = b))
                    server?.sendTo(member.id, Msg(MsgType.PLAN, from = "host", plan = _plan.value, songId = b.songId))
                }
            }
            return notice("正在同步 " + waiting.joinToString("、") { it.name } + " 的编排和时钟，请稍后再开始")
        }
        val invalid = members.map {
            if (it.id == "host") it.copy(trackName = lastTrackName, review = lastReview) else it
        }.filter { it.review && it.trackName.isNotBlank() }
        val until = appContext?.getSharedPreferences("arrangement", 0)?.getLong("ignoreUntil", 0L) ?: 0L
        if (!confirmed && invalid.isNotEmpty() && until <= System.currentTimeMillis()) {
            _state.update { it.copy(pendingReview = invalid) }
            return
        }
        if (_controller.value?.errorText?.startsWith("正在同步 ") == true) notice("")
        val scoreEnded = state.personal && _controller.value?.loaded == false && state.roomEndUs > 0L &&
            cur.positionUs >= state.roomEndUs && state.practice == null
        if (!cur.isPlaying) startFrom(if (scoreEnded) 0L else cur.positionUs, direct = false)
    }

    @Synchronized
    internal fun finishPersonalScore(expected: RoomPlan, endUs: Long) {
        val state = _state.value
        if (!state.personal || _plan.value !== expected || !expected.isPlaying || expected.loop != null ||
            _controller.value?.loaded != false || state.roomEndUs != endUs || endUs <= 0L) return
        publish(PlanMath.planSeek(expected, endUs, epochCounter.incrementAndGet()))
    }

    private fun startFrom(targetUs: Long, direct: Boolean) {
        val range = _state.value.practice
        if (range != null && !isSolo()) return exitSoloPractice()
        publish(PlanMath.startAt(targetUs, _plan.value.grid, range,
            launchTimeUs(), epochCounter.incrementAndGet(), direct))
    }

    @Synchronized
    fun pause() {
        if (!isHost()) return
        val cur = _plan.value
        if (!cur.isPlaying) return
        publish(PlanMath.planPause(cur, Clock.nowUs(), epochCounter.incrementAndGet()))
    }

    /** 回到起点总是停住。循环开启时回 A。 */
    @Synchronized
    fun rewind() {
        if (!isHost()) return
        val cur = _plan.value
        val epoch = epochCounter.incrementAndGet()
        val range = _state.value.practice
        publish(if (range == null) PlanMath.planStop(cur, epoch)
            else PlanMath.planSeek(cur, range.startUs, epoch).copy(state = PlanState.PAUSED))
    }

    /** 进度条仅在暂停时接受定位。房间步进在播放时直接跳转，暂停时只记录位置。 */
    @Synchronized
    fun seekTo(positionUs: Long) {
        if (!isHost() || _plan.value.isPlaying) return
        moveTo(positionUs, resume = false)
    }

    private fun moveTo(positionUs: Long, resume: Boolean) {
        val end = _state.value.roomEndUs
        if (end <= 0L) return
        val target = _state.value.practice?.constrain(positionUs) ?: positionUs.coerceIn(0L, end)
        if (resume && target < end) startFrom(target, direct = true)
        else publish(PlanMath.planSeek(_plan.value, target, epochCounter.incrementAndGet()))
    }

    @Synchronized
    internal fun stepBy(step: BackStep, forward: Boolean): String? {
        if (!isHost() || _controller.value?.loading == true) return null
        val plan = _plan.value
        val state = _state.value
        val now = plan.videoTimeUs(Clock.nowUs().toDouble()).toLong()
        return when (val stepResult = plan.roomStep(now, step, forward, state.roomEndUs, state.practice)) {
            RoomStep.Inactive -> null
            RoomStep.End -> "这一步会到曲尾，已保持播放"
            is RoomStep.Move -> {
                moveTo(stepResult.targetUs, plan.isPlaying)
                null
            }
        }
    }

    /** 主机控制房间节拍。任何文件上的时间点都只保存在对应设备。 */
    fun setGrid(grid: Grid) {
        if (!isHost()) return
        val cur = _plan.value
        if (cur.isPlaying) return
        val personal = _state.value.personal
        val g = (if (personal) grid.forPractice() else grid).withArrangement(_state.value.bookmarks.items).copy(
            anchorUs = 0L, previewBeat = 1, previewRate = 1.0,
            autoBpmCenti = grid.autoBpmCenti?.takeIf { it in 3000..32500 },
            bpm = grid.bpm.coerceIn(RoomBpmRange),
            beatsPerBar = grid.beatsPerBar.coerceIn(BeatsPerBarRange),
            countInBars = grid.countInBars.coerceIn(0, 8),
            countInBeats = grid.countInBeats?.coerceIn(CountInBeatRange)
        )
        if (cur.grid == g) {
            // Reopening a different song with identical tempo still requires a plan for its new ID.
            if (host != null) publish(cur.copy(epoch = epochCounter.incrementAndGet()))
            return
        }
        val ctrl = _controller.value
        val currentVideo = ctrl?.trackFile?.takeIf { ctrl.hasVideo && songs?.isDraftFor(it.name) == true }
        if (ctrl != null && currentVideo != null && cur.grid.beatsPerBar != g.beatsPerBar) {
            ctrl.preserveVideoMeter(currentVideo, g)
        }
        editSongs { applyPreview(g, personal) }
        val next = _plan.value.copy(epoch = epochCounter.incrementAndGet(), grid = g.withArrangement(_state.value.bookmarks.items), loop = null)
        publish(next)
        refreshPractice()
    }

    @Synchronized
    private fun publish(p: RoomPlan) {
        if (p.loop != null) {
            // 循环计划只在主机本地生效，不排入广播队列，避免进房时收到迟到的循环包。
            if (isSolo()) {
                setPlan(p)
                return
            }
            exitSoloPractice()
            return
        }
        setPlan(p)
        val server = host ?: return
        val songId = _state.value.bookmarks.songId
        netScope?.launch {
            server.broadcast(Msg(type = MsgType.PLAN, from = "host", plan = p, songId = songId))
        }
    }

    private fun setPlan(p: RoomPlan) {
        val before = _plan.value.grid
        _plan.value = p
        _controller.value?.onRoomPlan(p)
        _state.update { it.copy(playingEndUs = if (p.isPlaying) it.roomEndUs else 0L) }
        if (before.effectiveBpm != p.grid.effectiveBpm || before.beatsPerBar != p.grid.beatsPerBar || before.changes != p.grid.changes) {
            _controller.value?.updateTiming(p.grid)
            _controller.value?.let { it.applyLanes(it.cueLanes, p.grid) }
        }
        val rehearsing = p.isPlaying
        if (isRehearsing != rehearsing) {
            isRehearsing = rehearsing
            if (rehearsing) exchange?.interrupt("已开始排练，未完成的传输已取消。")
            Log.i(TAG, if (rehearsing) "进入排练状态，分发停止" else "退出排练状态，可以分发")
        }
    }

    // ---------- 成员分轨上报 ----------

    /** @param endUs 本机分轨在房间时间轴上的结束位置，0 = 没有分轨 */
    fun reportTrack(trackName: String, endUs: Long, located: Boolean, review: Boolean) {
        lastReview = review
        lastLocated = located
        lastTrackName = trackName
        lastEndUs = endUs
        if (endUs > 0 && (_state.value.practice?.endUs ?: 0L) > endUs) endLoop()
        when (_state.value.role) {
            Role.HOST -> {
                // 换分轨和调对齐从界面发起。名单也要从网络队列发，避免主线程写 socket 断开成员。
                if (_state.value.personal) {
                    _state.update { st -> st.withMembers(listOf(MemberInfo(
                        "host", st.selfName, trackName, true, endUs, located, review)), _plan.value.isPlaying) }
                    return
                }
                val server = host ?: return
                netScope?.launch { server.updateHostTrack(trackName, endUs, located, review) }
            }
            Role.CLIENT -> sendTrackInfo()
            Role.NONE -> Unit
        }
    }

    @Volatile private var reportedLeadMs = -1

    /** 沿用分轨状态上报。重连后的第一份上报也带上编辑状态，不改 ready 或计划。 */
    internal fun reportCueEditing(owner: RoomController, active: Boolean) {
        if (_controller.value !== owner || leaving || editingCues == active || _state.value.personal) return
        editingCues = active
        if (isHost()) {
            val server = host ?: return
            netScope?.launch { if (host === server) server.updateHostEditing(active) }
        } else sendTrackInfo()
    }

    private fun sendTrackInfo() {
        val link = client ?: return
        if (acceptNextBook || leaving) return
        val lead = localLeadMs()
        reportedLeadMs = lead
        val msg = Msg(type = MsgType.TRACK, from = "client", trackName = lastTrackName, endUs = lastEndUs,
            appliedEpoch = if (acceptNextPlan) -1 else _plan.value.epoch,
            editingCues = editingCues,
            ready = clockSync.ready, located = lastLocated, review = lastReview, songId = _state.value.bookmarks.songId, outputLeadMs = lead)
        netScope?.launch { if (client === link && !leaving) link.send(msg) }
    }

    // ---------- 客户端 ----------

    private fun handleHostMessage(msg: Msg, receivedUs: Long) {
        when (msg.type) {
            MsgType.ACCEPTED -> {
                clockSync.connectRoom(msg.roomId)
                val knownClock = clockSync.ready
                _state.update { st ->
                    st.copy(
                        connected = true, clockReady = knownClock,
                        offsetMs = if (knownClock) st.offsetMs else 0.0,
                        rttMs = if (knownClock) st.rttMs else 0.0,
                        status = "已加入房间，对时中…",
                        roomName = msg.name.ifBlank { st.roomName },
                        selfId = msg.reason,
                        shares = emptyList(), exchangeStatus = ""
                    )
                }
            }

            MsgType.ROOM_ENDED -> {
                leaveRoom()
                appContext?.let { android.widget.Toast.makeText(it, "主机已结束排练", android.widget.Toast.LENGTH_SHORT).show() }
            }

            MsgType.REJECTED -> {
                // 重试遇到另一版本的主机不代表原房间主动结束，不能中断本地播放。
                if (_state.value.screen == SessionState.SCREEN_ROOM) {
                    _state.update { it.copy(status = msg.reason, reconnecting = true, connected = false) }
                } else {
                    closeSession(stayOnJoin = true)
                    _state.update { it.copy(error = msg.reason) }
                    refreshRooms()
                }
            }

            MsgType.SONG_OFFER -> exchange?.receiveDirectory(msg)
            MsgType.MEMBERS -> {
                val title = RoomNames.label(msg.name)
                if (title.isNotBlank() && title != _state.value.roomName) {
                    _state.update { it.copy(roomName = title) }
                    if (_state.value.screen == SessionState.SCREEN_ROOM)
                        appContext?.let { SessionService.start(it, "已加入 · $title") }
                }
                _state.update {
                    if (msg.songId == it.bookmarks.songId) it.withMembers(msg.members, _plan.value.isPlaying, msg.endUs) else it
                }
                exchange?.prune()
            }

            MsgType.BOOKMARKS -> {
                val next = msg.bookmarks ?: return
                val previous = _state.value.bookmarks
                val first = acceptNextBook
                val accepted = previous.receive(next, first)
                if (!first && accepted === previous) return
                val switched = previous.changedSong(accepted)
                if (switched) _controller.value?.cueSong = ""
                if (switched) {
                    exchange?.clear()
                    val ctrl = _controller.value
                    if (ctrl != null && (ctrl.loaded || ctrl.loading)) {
                        ctrl.clearTrack()
                        ctrl.errorText = "主机已换曲，请重新选择本机分轨。"
                    }
                }
                _state.update { st ->
                    if (switched) st.copy(bookmarks = accepted, playingEndUs = 0,
                        shares = emptyList(), exchangeStatus = "",
                        members = st.members.map { it.copy(endUs = 0, trackName = "", located = false,
                            review = false, editingCues = false) })
                    else st.copy(bookmarks = accepted)
                }
                if (switched) _controller.value?.applyLanes(emptyList(), _plan.value.grid)
                acceptNextBook = false
                if (switched || (first && _plan.value.isPlaying)) {
                    acceptNextPlan = true
                    setPlan(RoomPlan(epoch = _plan.value.epoch))
                }
                if (first || switched) sendTrackInfo()
            }

            MsgType.CLOCK_PONG -> {
                val t4 = receivedUs
                val wasReady = clockSync.ready
                clockSync.onPong(msg.t1, msg.t2, msg.t3, t4)
                val nowReady = clockSync.ready
                clockSync.best()?.let { (offset, rtt) ->
                    _state.update { st ->
                        st.copy(
                            offsetMs = offset / 1000.0,
                            rttMs = rtt / 1000.0,
                            clockReady = nowReady,
                            status = if (nowReady) "已同步" else "对时中…"
                        )
                    }
                }
                if (nowReady != wasReady || reportedLeadMs != localLeadMs()) sendTrackInfo()
            }

            MsgType.PLAN -> {
                val p = msg.plan ?: return
                if (!acceptNextPlan && p.epoch < _plan.value.epoch) return
                val book = _state.value.bookmarks
                if (acceptNextBook || msg.songId != book.songId ||
                    p.grid.withArrangement(book.items).changes != p.grid.changes) {
                    val link = client
                    netScope?.launch { link?.send(Msg(MsgType.RESYNC)) }
                    return
                }
                // 只接受更新的计划，迟到的旧消息直接忽略
                if (acceptNextPlan || p.epoch >= _plan.value.epoch) {
                    acceptNextPlan = false
                    setPlan(if (p.grid.arrangement?.errors?.isNotEmpty() == true) p.copy(state = PlanState.PAUSED) else p)
                    sendTrackInfo()
                    if (p.isPlaying && msg.endUs > 0) _state.update { it.copy(playingEndUs = maxOf(it.roomEndUs, msg.endUs)) }
                    Log.i(TAG, "收到计划 epoch=${p.epoch} ${p.state} pos=${p.positionUs}us")
                }
            }
        }
    }

    /** 进房先连发一串对时（尽快就绪），之后每 500ms 一次，同时充当心跳 */
    private fun startClientClock(link: ClientLink) {
        scope?.launch {
            var n = 0
            while (isActive && client === link) {
                if (!_state.value.connected) break
                val ok = link.send(Msg(type = MsgType.CLOCK_PING, from = "client", t1 = Clock.nowUs()))
                if (!ok) break
                n++
                delay(if (n < 10) 60L else 500L)
            }
        }
    }

    private const val TAG = "IsshoniSession"
}
