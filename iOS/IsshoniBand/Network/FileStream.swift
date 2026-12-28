import Foundation
import CryptoKit

struct Outgoing: Identifiable {
    let id = identifier()
    let url: URL
    let info: FileInfo
    let stage: Stage?
    init(_ url: URL, name: String? = nil, stage: Stage? = nil) throws {
        self.url = url
        self.stage = stage
        let access = url.startAccessingSecurityScopedResource()
        defer { if access { url.stopAccessingSecurityScopedResource() } }
        info = FileInfo(name: name ?? url.lastPathComponent, size: try Storage.length(url))
        guard info.valid else { throw BandError("文件名无效或文件太大。") }
    }
}

extension BandPipe {
    func reply(seconds: Int = 30) async throws -> FileReply {
        let data = try await read(1, seconds: seconds)
        return FileReply(rawValue: data.first ?? 0) ?? .invalid
    }
    func sendFile(_ file: Outgoing, digest: Bool, progress: (Int64) -> Void) async throws {
        let access = file.url.startAccessingSecurityScopedResource()
        defer { if access { file.url.stopAccessingSecurityScopedResource() } }
        let stream = try FileHandle(forReadingFrom: file.url)
        defer { try? stream.close() }
        var hash = SHA256()
        var n: Int64 = 0
        while n < file.info.size {
            try Task.checkCancellation()
            let size = Int(min(file.info.size - n, 65536))
            guard let bytes = try stream.read(upToCount: size), !bytes.isEmpty else {
                throw BandError("源文件未读完。")
            }
            if digest { hash.update(data: bytes) }
            try await send(bytes)
            n += Int64(bytes.count)
            progress(n)
        }
        guard (try stream.read(upToCount: 1))?.isEmpty != false else { throw BandError("源文件长度已变化。") }
        if digest { try await send(Data(hash.finalize())) }
    }
    func takeFile(_ info: FileInfo, expected: String? = nil, progress: (Int64) -> Void) async throws -> VerifiedFile {
        guard info.valid else { throw BandError("文件名或长度无效。") }
        let stage = try Stage(name: info.name)
        let target = try stage.start()
        defer { try? target.close() }
        var digest = SHA256()
        var done: Int64 = 0
        while done < info.size {
            try Task.checkCancellation()
            let data = try await read(Int(min(65536, info.size - done)), seconds: expected == nil ? 30 : 15)
            try target.write(contentsOf: data)
            digest.update(data: data)
            done += Int64(data.count)
            progress(done)
        }
        let hash = Data(digest.finalize())
        if let expected {
            guard hash.hex == expected else { throw BandError("分轨与共享清单不符。") }
        } else {
            let check = try await read(32)
            guard check == hash else {
                try? await send(FileReply.invalid.frame)
                throw BandError("文件校验失败，已拒绝保存。")
            }
        }
        try Task.checkCancellation()
        return VerifiedFile(stage: stage, bytes: done, hash: hash.hex)
    }
}

struct FileProgress {
    let index: Int
    let name: String
    let fraction: Double
}

enum BatchPipe {
    typealias Status = @Sendable (FileProgress) -> Void

    private static func progress(_ files: [FileInfo], _ index: Int, _ start: Int64,
                                 _ total: Int64, _ update: @escaping Status) -> (Int64) -> Void {
        var last = -1
        return { n in
            let value = Int((start + n) * 1000 / max(1, total))
            guard value != last else { return }
            last = value
            update(FileProgress(index: index, name: files[index].name, fraction: Double(value) / 1000))
        }
    }
    static func send(_ pipe: BandPipe, items: [Outgoing], sender: String, target: String,
                     status: @escaping Status) async throws -> Int {
        try await pipe.start(seconds: 6)
        let name = sender.label()
        let offer = FileOffer(sender: name.isEmpty ? "队友" : name, files: items.map(\.info), target: target)
        try await pipe.send(offer.frame())
        let decision = try await pipe.reply(seconds: 70)
        guard decision == .accept else { throw decision.error }
        var repeats = 0
        var done: Int64 = 0
        for (i, item) in items.enumerated() {
            let update = progress(offer.files, i, done, offer.bytes, status)
            update(0)
            try await pipe.sendFile(item, digest: true, progress: update)
            let result = try await pipe.reply()
            if result == .reused { repeats += 1 }
            else if result != .saved { throw result.error }
            done += item.info.size
        }
        return repeats
    }
    static func inspect(_ pipe: BandPipe) async throws -> FileOffer {
        try await pipe.start(seconds: 8)
        let size = try FileOffer.length(try await pipe.read(8, seconds: 8))
        let data = try await pipe.read(size, seconds: 8)
        return try JSONDecoder().decode(FileOffer.self, from: data)
    }
    static func receive(_ pipe: BandPipe, offer: FileOffer, library: Library,
                        status: @escaping Status) async throws -> Int {
        try await pipe.send(FileReply.accept.frame)
        var done: Int64 = 0
        var reused = 0
        for (index, info) in offer.files.enumerated() {
            let update = progress(offer.files, index, done, offer.bytes, status)
            update(0)
            let data = try await pipe.takeFile(info, progress: update)
            let added = try await library.receive(data, sender: offer.sender)
            if !added { reused += 1 }
            try await pipe.send((added ? FileReply.saved : FileReply.reused).frame)
            done += info.size
        }
        return reused
    }
}
