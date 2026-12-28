import Foundation

struct FileInfo: Codable, Equatable {
    var name: String
    var size: Int64
    var valid: Bool { name.safeName() && (0...FileOffer.limit).contains(size) }
}

struct FileOffer: Codable, Equatable {
    static let limit: Int64 = 17 * 1024 * 1024 * 1024
    static let maxHeader = 65536
    static let magic = Data([0x49, 0x42, 0x46, 0x31])
    var sender: String
    var files: [FileInfo]
    var target: String
    var version = Wire.app
    var protocolNumber = Wire.version
    private enum CodingKeys: String, CodingKey {
        case sender, files, target, version
        case protocolNumber = "protocol"
    }
    var bytes: Int64 { files.reduce(0) { $0 + $1.size } }
    func validate(_ receiver: String) -> FileReply {
        guard Wire.compatible(protocolNumber, version) else { return .badVersion }
        guard target == receiver else { return .stale }
        guard !sender.isEmpty, sender.label() == sender, (1...32).contains(files.count),
              files.allSatisfy(\.valid), bytes <= Self.limit else { return .invalid }
        return .accept
    }
    func frame() throws -> Data {
        guard validate(target) == .accept else { throw BandError("一次可发 1 至 32 份文件，总计不超过 17 GB。") }
        let content = try JSONEncoder().encode(self)
        guard content.count <= Self.maxHeader else { throw BandError("文件清单过长。") }
        var prefix = Self.magic
        var length = UInt32(content.count).bigEndian
        withUnsafeBytes(of: &length) { prefix.append(contentsOf: $0) }
        prefix.append(content)
        return prefix
    }
    static func length(_ prefix: Data) throws -> Int {
        guard prefix.count == 8 && prefix.starts(with: magic) else { throw BandError("文件清单格式无效。") }
        let n = Int(prefix.suffix(4).reduce(UInt32(0)) { ($0 << 8) | UInt32($1) })
        guard (1...maxHeader).contains(n) else { throw BandError("文件清单长度无效。") }
        return n
    }
}

enum FileReply: UInt8 {
    case accept = 1, deny, busy, noSpace, badVersion, stale, saved, reused, invalid
    var frame: Data { Data([rawValue]) }
    var error: BandError {
        switch self {
        case .deny: return BandError("对方未接收或等待超时。")
        case .busy: return BandError("对方正在传输其他文件。")
        case .noSpace: return BandError("对方收件箱空间不足。")
        case .badVersion: return BandError("文件传输协议不兼容，请检查版本。")
        case .stale: return BandError("对方已重新打开文件传输，请重新选择。")
        default: return BandError("校验或保存失败，请重新发送。")
        }
    }
}
