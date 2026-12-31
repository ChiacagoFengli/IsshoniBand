package com.isshoniband.v2.net

import com.isshoniband.v2.BuildConfig
import com.isshoniband.v2.ReleaseVersion
import com.isshoniband.v2.sync.RoomBookmarks
import com.isshoniband.v2.sync.RoomPlan
import kotlinx.serialization.Serializable

/**
 * 只有不再兼容已有消息语义、计时或传输格式时才升级协议。
 * 3 = 2.2.0：单调时钟微秒 + 整份 RoomPlan 广播。
 * 4 = 3.2.0：小数速度和节拍书签。旧版不能按相同的网格播放。
 * 5 = 3.3.0：时间轴统一为乐谱坐标，握手还要校验完整应用版本。
 */
// 6 = 3.4.0：全队拍声策略与曲目分享。
// 7 = 3.4.1：分轨所属曲目、输出提前量与主机主动结束房间。
// 8 = 3.4.2：每次建房的时钟标识，成员上报定位复核状态。
// 9 = 3.4.5：主机维护目录，所有成员可共享分轨，传输单独校验版本。
// 10 = 3.4.6：设备上报音频排队余量，共享分轨保留独立的每小节拍数。
// 11 = 3.4.9：成员快照带当前房名，独立文件传输使用单独的发现与连接。
// 12 = 3.5.1 起，同协议的正式版可互联。房内的下载请求只带协议号。
// 13 = 3.5.6。整份计划携带编排，开始前核对已应用的计划和曲目。
const val PROTOCOL_VERSION = 13
internal const val TRANSFER_VERSION = 12
internal fun canTransfer(ver: Int, app: String) = ver == TRANSFER_VERSION &&
    ReleaseVersion.parse(app)?.let { it >= ReleaseVersion(3, 5, 1) } == true
internal const val APP_VERSION = BuildConfig.VERSION_NAME
internal const val SONG_REQUEST = "SONG/$PROTOCOL_VERSION "
internal const val FILE_REQUEST = "GET/$PROTOCOL_VERSION "

private val firstCompatible = ReleaseVersion(3, 5, 6)
internal fun compatible(ver: Int, version: String): Boolean =
    ver == PROTOCOL_VERSION && ReleaseVersion.parse(version)?.let { it >= firstCompatible } == true

internal fun versionNotice(version: String): String {
    val peer = ReleaseVersion.parse(version)
    return when {
        peer == null -> "无法确认对方版本，请更新后重试。"
        peer < firstCompatible -> "对方使用 $version，请对方升级至 3.5.6 或更高版本。"
        else -> "联机版本不兼容。本机 $APP_VERSION，对方 $version，请检查更新。"
    }
}

// 3.5.1 只有基础功能。后续可选功能用固定标识声明，未声明即不支持。
internal val localFeatures = emptySet<String>()

internal fun handshake(type: String, from: String, name: String = "", reason: String = "") =
    Msg(type = type, from = from, name = name, reason = reason, ver = PROTOCOL_VERSION, appVersion = APP_VERSION,
        features = if (type == MsgType.JOIN || type == MsgType.ACCEPTED) localFeatures else emptySet())

internal fun Msg.joinResponse(roomName: String, id: String): Msg =
    if (type == MsgType.JOIN && compatible(ver, appVersion)) handshake(MsgType.ACCEPTED, "host", roomName, id)
    else handshake(MsgType.REJECTED, "host", reason = "主机版本为 $APP_VERSION，联机不兼容，请检查更新。")

internal fun Msg.handshakeError(): String? = when {
    !compatible(ver, appVersion) -> versionNotice(appVersion)
    type == MsgType.REJECTED -> reason.ifBlank { "主机拒绝了连接" }
    type != MsgType.ACCEPTED -> "房间连接异常，请重新加入。"
    else -> null
}

@Serializable
data class MemberInfo(
    val id: String,
    val name: String,
    val trackName: String = "",
    /** 已对上时钟，可以按计划出声 */
    val ready: Boolean = false,
    /** 这名成员的分轨在房间时间轴上的结束位置（微秒），0 = 没选分轨 */
    val endUs: Long = 0L,
    val located: Boolean = false,
    val review: Boolean = false,
    val features: Set<String> = emptySet(),
    val appliedEpoch: Long = -1L,
    // 可选的在场状态。旧版本忽略，不参与对时和开排检查。
    val editingCues: Boolean = false
)

/** 全队操作只允许使用每个在场设备都已声明的功能，成员退出、重连后重新计算。 */
internal fun List<MemberInfo>.commonFeatures(): Set<String> =
    if (isEmpty()) emptySet() else map { it.features }.reduce { a, b -> a intersect b }

@Serializable
data class DiscoveredRoom(
    val name: String,
    val host: String,
    val port: Int,
    val ver: Int = 0,
    val appVersion: String = "",
    val serviceId: String = name,
    val owner: String = ""
) {
    val canSend: Boolean get() = canTransfer(ver, appVersion)
    val canJoin: Boolean get() = compatible(ver, appVersion)
}

/**
 * 一条 JSON Lines 消息。字段用默认值兜底，未知字段忽略。
 * 所有时刻字段都是「发送方的单调时钟微秒」。
 */
@Serializable
data class Msg(
    val type: String,
    val from: String = "",
    val name: String = "",
    val trackName: String = "",
    val ver: Int = 0,
    val t1: Long = 0L,
    val t2: Long = 0L,
    val t3: Long = 0L,
    val members: List<MemberInfo> = emptyList(),
    val reason: String = "",
    val plan: RoomPlan? = null,
    val ready: Boolean = false,
    val endUs: Long = 0L,
    val bookmarks: RoomBookmarks? = null,
    val songId: String = "",
    val outputLeadMs: Int = 0,
    val appVersion: String = "",
    val located: Boolean = false,
    val review: Boolean = false,
    val roomId: String = "",
    // 仅主动分享时提供，普通成员状态不携带文件定位。
    val share: ShareListing? = null,
    // JOIN / ACCEPTED 为本机支持项，MEMBERS 为全队交集。
    val features: Set<String> = emptySet(),
    val appliedEpoch: Long = -1L,
    val editingCues: Boolean = false
)

object MsgType {
    const val RESYNC = "plan.resync"
    const val ROOM_ENDED = "room.ended"
    const val SONG_OFFER = "song.offer"
    /** C→H 第一条：name, ver, appVersion, features */
    const val JOIN = "join"
    /** H→C：name = 房间名，reason = 分配给你的 id */
    const val ACCEPTED = "accepted"
    /** H→C：reason */
    const val REJECTED = "rejected"
    /** H→C：members 和当前房名 */
    const val MEMBERS = "members"
    /** C→H：t1 */
    const val CLOCK_PING = "clockPing"
    /** H→C：t1, t2, t3 */
    const val CLOCK_PONG = "clockPong"
    /** H→C：plan（房间全部播放状态，任何变化都整份重发） */
    const val PLAN = "plan"
    /** H→C：可选的只读书签快照。协议 3 的旧客户端忽略它，跳转仍收到普通 PLAN。 */
    const val BOOKMARKS = "bookmarks"
    /** C→H：trackName, endUs, ready */
    const val TRACK = "track"
}
