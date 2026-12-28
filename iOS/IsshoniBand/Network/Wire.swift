import Foundation
#if canImport(Darwin)
import Darwin
#else
import Glibc
#endif

enum Wire {
    static let app = "3.5.3"
    static let version = 12
    static let room = "_isshoni._tcp."
    static let desk = "_isshonifile._tcp."
    static let lineLimit = 2 * 1024 * 1024

    static func compatible(_ protocolNumber: Int?, _ versionString: String?) -> Bool {
        guard protocolNumber == version, let versionString, (5...32).contains(versionString.utf8.count) else { return false }
        let parts = versionString.split(separator: ".", omittingEmptySubsequences: false)
        let numbers = parts.compactMap { part -> Int32? in
            guard let value = Int32(part), value >= 0, String(value) == part else { return nil }
            return value
        }
        return parts.count == 3 && numbers.count == 3 && !numbers.lexicographicallyPrecedes([3, 5, 1])
    }

    static func line<T: Encodable>(_ value: T) throws -> Data {
        var data = try JSONEncoder().encode(value)
        guard data.count <= lineLimit else { throw BandError("房间消息太大，请减少书签或分轨数量。") }
        data.append(10)
        return data
    }
}

struct Endpoint: Equatable, Hashable {
    let host: String
    let port: Int
    var address: String { host.contains(":") ? "[\(host)]:\(port)" : "\(host):\(port)" }

    init?(_ host: String, _ port: Int) {
        guard Self.local(host), (1...65535).contains(port) else { return nil }
        self.host = host
        self.port = port
    }
    init?(manual: String) {
        let value = manual.trimmed.replacingOccurrences(of: "：", with: ":")
        if value.hasPrefix("["), let end = value.firstIndex(of: "]") {
            let host = String(value[value.index(after: value.startIndex)..<end])
            let tail = value[value.index(after: end)...]
            guard tail.isEmpty || tail.hasPrefix(":") else { return nil }
            self.init(host, tail.isEmpty ? 9090 : Int(tail.dropFirst()) ?? 0)
        } else {
            let parts = value.split(separator: ":", omittingEmptySubsequences: false)
            guard parts.count == 1 || parts.count == 2 else { return nil }
            self.init(String(parts[0]), parts.count == 1 ? 9090 : Int(parts[1]) ?? 0)
        }
    }

    // Room and file sockets never resolve a hostname supplied by another device.
    static func local(_ host: String) -> Bool {
        guard host.utf8.count <= 80, !host.utf8.contains(0) else { return false }
        var v4 = in_addr()
        if inet_pton(AF_INET, host, &v4) == 1 {
            let ip = UInt32(bigEndian: v4.s_addr)
            return ip >> 24 == 10 || ip >> 20 == 0xac1 || ip >> 16 == 0xc0a8 ||
                   ip >> 16 == 0xa9fe || ip >> 24 == 127
        }
        let parts = host.split(separator: "%", omittingEmptySubsequences: false)
        guard !parts.isEmpty, parts.count <= 2, parts.count == 1 ||
                (!parts[1].isEmpty && parts[1].allSatisfy({ $0.isASCII && ($0.isLetter || $0.isNumber) })) else { return false }
        var v6 = in6_addr()
        guard inet_pton(AF_INET6, String(parts[0]), &v6) == 1 else { return false }
        let bytes = withUnsafeBytes(of: &v6) { Array($0) }
        if bytes[0] & 0xfe == 0xfc || (bytes[0] == 0xfe && bytes[1] & 0xc0 == 0x80) { return true }
        if bytes.prefix(15).allSatisfy({ $0 == 0 }) && bytes[15] == 1 { return true }
        return bytes.prefix(10).allSatisfy({ $0 == 0 }) && bytes[10] == 255 && bytes[11] == 255 &&
            local(bytes.suffix(4).map(String.init).joined(separator: "."))
    }
}

struct Member: Codable, Equatable, Identifiable {
    var id: String
    var name: String
    var trackName = ""
    var ready = false
    var endUs: Micros = 0
    var located = false
    var review = false
    var features: [String] = []

    var detail: String {
        if !ready { return "对时中" }
        if review { return "待核对定位" }
        if trackName.isEmpty { return "仅节拍" }
        return located ? "已定位" : "未定位"
    }
}

struct ShareListing: Codable, Equatable, Identifiable {
    var owner: String
    var author: String
    var address: String
    var port: Int
    var token: String
    var song: Bool
    var data: SongPackage
    var id: String { owner + (song ? "/song" : "/parts") }
    var valid: Bool {
        guard !owner.trimmed.isEmpty, owner.utf8.count <= 128, author.utf16.count <= 60,
              owner == "host" || !song, (1024...65535).contains(port),
              UUID(uuidString: token)?.uuidString.lowercased() == token,
              (owner == "host" && address.isEmpty) || Endpoint.local(address),
              (try? data.checked()) != nil, data.tracks.allSatisfy({ $0.sha256 != nil }) else { return false }
        return song || (!data.tracks.isEmpty && data.song.bookmarks.isEmpty && data.loop.isEmpty)
    }
    func request(_ index: Int) -> String {
        "\(song ? "SONG" : "GET")/\(Wire.version) \(token)/\(index)\n"
    }
}

// Nullable fields let Kotlin use its own defaults. Do not require feature flags in a legacy JOIN.
struct Message: Codable, Equatable {
    var type: String
    var from: String?
    var name: String?
    var trackName: String?
    var ver: Int?
    var t1: Micros?
    var t2: Micros?
    var t3: Micros?
    var members: [Member]?
    var reason: String?
    var plan: RoomPlan?
    var ready: Bool?
    var endUs: Micros?
    var bookmarks: RoomMarks?
    var songId: String?
    var outputLeadMs: Int?
    var appVersion: String?
    var located: Bool?
    var review: Bool?
    var roomId: String?
    var share: ShareListing?
    var features: [String]?

    var compatible: Bool { Wire.compatible(ver, appVersion) }
    static func hello(_ type: String, _ name: String, id: String? = nil,
                      roomId: String? = nil, lead: Int? = nil) -> Self {
        Self(type: type, from: type == "join" ? "client" : "host", name: name,
             ver: Wire.version, reason: id, outputLeadMs: lead, appVersion: Wire.app,
             roomId: roomId, features: [])
    }
    static func offer(_ item: ShareListing?, owner: String, song: Bool, songId: String) -> Self {
        Self(type: "song.offer", from: owner, ver: Wire.version, reason: song ? "song" : "parts",
             songId: songId, appVersion: Wire.app, share: item)
    }
}

struct LocalTrack: Equatable {
    var name = ""
    var endUs: Micros = 0
    var located = false
    var review = false
    var leadMs = 0
    func report(_ song: String, ready: Bool) -> Message {
        Message(type: "track", from: "client", trackName: name, ready: ready, endUs: endUs, songId: song,
                outputLeadMs: leadMs, located: located, review: review)
    }
}
