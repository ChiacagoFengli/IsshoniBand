package com.isshoniband.v2.net

import com.isshoniband.v2.BuildConfig
import com.isshoniband.v2.sync.RoomBookmarks
import com.isshoniband.v2.sync.RoomPlan
import kotlinx.serialization.Serializable

/**
 * 协议版本。改了消息含义就 +1：版本不一致的设备会被主机拒绝，避免半新半旧地错拍。
 * 3 = 2.2.0：单调时钟微秒 + 整份 RoomPlan 广播。
 * 4 = 3.2.0：小数速度和节拍书签。旧版不能按相同的网格播放。
 * 5 = 3.3.0：时间轴统一为乐谱坐标，握手还要校验完整应用版本。
 */
const val PROTOCOL_VERSION = 5
internal const val APP_VERSION = BuildConfig.VERSION_NAME
internal const val FILE_REQUEST = "GET/$PROTOCOL_VERSION/$APP_VERSION "

internal fun compatible(ver: Int, version: String) = ver == PROTOCOL_VERSION && version == APP_VERSION

internal fun versionNotice(version: String) = if (version.isBlank())
    "对方使用旧版或未提供版本，请两台手机都使用 $APP_VERSION。"
else "版本不一致。本机 $APP_VERSION，对方 $version，请使用相同版本。"

internal fun handshake(type: String, from: String, name: String = "", reason: String = "") =
    Msg(type = type, from = from, name = name, reason = reason, ver = PROTOCOL_VERSION, appVersion = APP_VERSION)

internal fun Msg.joinResponse(roomName: String, id: String): Msg =
    if (type == MsgType.JOIN && compatible(ver, appVersion)) handshake(MsgType.ACCEPTED, "host", roomName, id)
    else handshake(MsgType.REJECTED, "host", reason = "主机版本为 $APP_VERSION，请使用相同版本加入。")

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
    val located: Boolean = false
)

@Serializable
data class DiscoveredRoom(
    val name: String,
    val host: String,
    val port: Int,
    val ver: Int = 0,
    val appVersion: String = ""
) {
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
    val appVersion: String = "",
    val located: Boolean = false
)

object MsgType {
    /** C→H 第一条：name, ver, appVersion */
    const val JOIN = "join"
    /** H→C：name = 房间名，reason = 分配给你的 id */
    const val ACCEPTED = "accepted"
    /** H→C：reason */
    const val REJECTED = "rejected"
    /** H→C：members */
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
