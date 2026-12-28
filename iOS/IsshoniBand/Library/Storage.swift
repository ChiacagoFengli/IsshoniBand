import Foundation
import CryptoKit

struct Storage {
    let root: URL
    var files: URL { root.appendingPathComponent("分轨", isDirectory: true) }
    var inbox: URL { root.appendingPathComponent("收件箱", isDirectory: true) }
    var index: URL { root.appendingPathComponent("catalog.json") }
    func url(_ file: LocalFile) -> URL { files.appendingPathComponent(file.path) }
    func url(_ mail: Mail) -> URL { inbox.appendingPathComponent(mail.id, isDirectory: true).appendingPathComponent(mail.name) }

    init(root: URL? = nil) {
        self.root = root ?? FileManager.default.urls(for: .applicationSupportDirectory, in: .userDomainMask)[0]
            .appendingPathComponent("Band", isDirectory: true)
    }
    func load() throws -> Catalog {
        for url in [files, inbox] { try FileManager.default.createDirectory(at: url, withIntermediateDirectories: true) }
        guard FileManager.default.fileExists(atPath: index.path) else { return Catalog() }
        let data = try Data(contentsOf: index)
        return try JSONDecoder().decode(Catalog.self, from: data).checked()
    }
    func save(_ catalog: Catalog) throws {
        try JSONEncoder().encode(catalog.checked()).write(to: index, options: .atomic)
    }
    static func requireSpace(_ bytes: Int64, at url: URL) throws {
        let stats = try FileManager.default.attributesOfFileSystem(forPath: url.path)
        if let free = stats[.systemFreeSize] as? NSNumber, free.int64Value - 16_777_216 < bytes {
            throw BandError("本机可用空间不足。")
        }
    }
    static func length(_ url: URL) throws -> Int64 {
        let data = try url.resourceValues(forKeys: [.isRegularFileKey, .fileSizeKey, .isSymbolicLinkKey])
        guard data.isSymbolicLink != true, data.isRegularFile == true, let bytes = data.fileSize else {
            throw BandError("请选择一个本地文件。")
        }
        return Int64(bytes)
    }
    static func read(_ url: URL, consume: (Data) throws -> Void) throws {
        let file = try FileHandle(forReadingFrom: url)
        defer { try? file.close() }
        while let data = try file.read(upToCount: 65536), !data.isEmpty {
            try Task.checkCancellation()
            try consume(data)
        }
    }
}

extension Sequence where Element == UInt8 {
    var hex: String { map { String(format: "%02x", $0) }.joined() }
}

// Owns only the app's newly allocated staging file. A cancelled transaction
// never removes a user's original or a pre-existing library item.
final class Stage: @unchecked Sendable {
    let url: URL
    let name: String
    private let directory: URL
    init(name: String) throws {
        guard name.safeName() else { throw BandError("文件名包含不支持的字符。") }
        self.name = name
        directory = FileManager.default.temporaryDirectory.appendingPathComponent(identifier(), isDirectory: true)
        url = directory.appendingPathComponent(name)
        try FileManager.default.createDirectory(at: directory, withIntermediateDirectories: true)
    }
    deinit { try? FileManager.default.removeItem(at: directory) }
    func start() throws -> FileHandle {
        try Data().write(to: url, options: .withoutOverwriting)
        return try FileHandle(forWritingTo: url)
    }
    static func copy(_ source: URL, name: String? = nil, limit: Int64 = 8_589_934_592) throws -> VerifiedFile {
        let access = source.startAccessingSecurityScopedResource()
        defer { if access { source.stopAccessingSecurityScopedResource() } }
        let item = try Stage(name: name ?? source.lastPathComponent)
        let bytes = try Storage.length(source)
        guard (1...limit).contains(bytes) else { throw BandError("文件为空或超过大小限制。") }
        try Storage.requireSpace(bytes, at: item.directory)
        let target = try item.start()
        defer { try? target.close() }
        var digest = SHA256()
        var written: Int64 = 0
        try Storage.read(source) { chunk in
            written += Int64(chunk.count)
            guard written <= bytes else { throw BandError("复制时文件有变化。") }
            try target.write(contentsOf: chunk)
            digest.update(data: chunk)
        }
        guard written == bytes else { throw BandError("文件未复制完整。") }
        return VerifiedFile(stage: item, bytes: written, hash: digest.finalize().hex)
    }
}

struct VerifiedFile {
    let stage: Stage
    let bytes: Int64
    let hash: String
    var url: URL { stage.url }
    var name: String { stage.name }
}

struct SongExport {
    let package: SongPackage
    let files: [URL]
    func export() throws -> Stage {
        let checked = try package.checked()
        guard files.count == checked.tracks.count else { throw BandError("请重新选择分轨。") }
        let base = checked.song.name.replacingOccurrences(of: "/", with: "·")
            .replacingOccurrences(of: "\\", with: "·").label()
        let item = try Stage(name: base + ".isshoni.zip")
        try Storage.requireSpace(checked.totalBytes + 1_048_576, at: FileManager.default.temporaryDirectory)
        let output = try ZipOutput(item.url)
        let data = try JSONEncoder().encode(checked)
        guard data.count <= 1_048_576 else { throw BandError("书签信息过多，无法导出。") }
        try output.entry("isshoni.json", size: Int64(data.count)) { try $0(data) }
        for (i, url) in files.enumerated() {
            let track = checked.tracks[i]
            var digest = SHA256()
            try output.entry("media/\(i)", size: track.bytes) { write in
                try Storage.read(url) { chunk in
                    digest.update(data: chunk)
                    try write(chunk)
                }
            }
            if let expected = track.sha256, expected != digest.finalize().hex { throw BandError("分轨内容有变化。") }
        }
        try output.finish()
        return item
    }

    static func unpack(_ source: URL) throws -> (SongPackage, [VerifiedFile]) {
        let access = source.startAccessingSecurityScopedResource()
        defer { if access { source.stopAccessingSecurityScopedResource() } }
        guard try Storage.length(source) <= 18_253_611_008 else { throw BandError("曲目包超过 17 GB。") }
        let zip = try ZipInput(source)
        guard try zip.next() == "isshoni.json" else { throw BandError("请选择一休尼帮多导出的曲目包。") }
        var header = Data()
        try zip.consume(limit: 1_048_576) { header.append($0) }
        let package = try JSONDecoder().decode(SongPackage.self, from: header).checked()
        try Storage.requireSpace(package.totalBytes, at: FileManager.default.temporaryDirectory)
        var verified: [VerifiedFile] = []
        for (i, track) in package.tracks.enumerated() {
            guard try zip.next() == "media/\(i)" else { throw BandError("曲目包缺少分轨。") }
            let stage = try Stage(name: track.name)
            let handle = try stage.start()
            defer { try? handle.close() }
            var sha = SHA256()
            let count = try zip.consume(limit: track.bytes) { part in
                try handle.write(contentsOf: part)
                sha.update(data: part)
            }
            let hash = sha.finalize().hex
            guard count == track.bytes, track.sha256 == nil || track.sha256 == hash else {
                throw BandError("曲目包分轨与清单不符。")
            }
            verified.append(VerifiedFile(stage: stage, bytes: count, hash: hash))
        }
        guard try zip.next() == nil else { throw BandError("曲目包中有未登记的文件。") }
        return (package, verified)
    }
}
