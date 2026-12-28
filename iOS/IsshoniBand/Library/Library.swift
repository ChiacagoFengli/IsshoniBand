import Foundation
import Combine

struct Receipt {
    var files: [LocalFile] = []
    var song: Song?
    var reused = 0
    var message: String {
        if let song { return "已收藏「\(song.name)」" }
        return reused > 0 ? "已添加 \(files.count - reused) 份，复用 \(reused) 份" : "已添加 \(files.count) 份"
    }
}

func taskValue<T>(_ job: Task<T, Error>) async throws -> T {
    try await withTaskCancellationHandler { try await job.value } onCancel: { job.cancel() }
}

@MainActor final class Library: ObservableObject {
    let disk: Storage
    @Published private(set) var catalog = Catalog()
    @Published private(set) var loadError: String?
    @Published private(set) var importing = false
    @Published private(set) var progress = ""

    init(storage: Storage = Storage()) {
        disk = storage
        do { catalog = try disk.load() }
        catch { loadError = "曲库暂时无法打开，原文件已保留。请检查可用空间后重试。" }
    }

    func retry() {
        do { catalog = try disk.load(); loadError = nil }
        catch { loadError = "曲库仍不可用，未覆盖原索引。" }
    }
    private func update(_ value: Catalog) throws {
        guard loadError == nil else { throw BandError("为保留原文件，请先恢复曲库。") }
        try disk.save(value)
        catalog = value
    }

    func storeSong(_ song: Song) throws {
        var value = catalog
        value.put(song)
        try update(value)
    }
    func removeSong(_ id: String) throws {
        var value = catalog
        value.songs.removeAll { $0.id == id }
        try update(value)
    }
    func modify(_ id: String, _ body: (inout LocalFile) -> Void) throws {
        guard let i = catalog.files.firstIndex(where: { $0.id == id }) else { throw BandError("文件已移除。") }
        var value = catalog
        body(&value.files[i])
        try update(value)
    }
    func renameFile(_ id: String, title: String) throws {
        guard !title.trimmed.isEmpty, let file = catalog.file(id) else { throw BandError("请填写文件名。") }
        let ext = file.suffix.isEmpty ? "" : "." + file.suffix
        let updated = catalog.uniqueFile(title.trimmed + ext, except: id)
        guard updated.safeName(235) else { throw BandError("文件名不可用。") }
        try modify(id) { $0.name = updated }
    }
    private func removing(_ url: URL, index: Catalog) throws {
        let previous = catalog
        try update(index)
        guard FileManager.default.fileExists(atPath: url.path) else { return }
        do { try FileManager.default.removeItem(at: url) }
        catch {
            do { try update(previous) }
            catch { throw BandError("未能移除文件或还原索引。请检查可用空间。") }
            throw error
        }
    }
    func removeFile(_ file: LocalFile) throws {
        guard catalog.file(file.id) == file else { return }
        var value = catalog
        value.removeFile(file.id)
        try removing(disk.url(file), index: value)
    }
    func removeMail(_ mail: Mail) throws {
        guard catalog.mail.contains(mail) else { return }
        var value = catalog
        value.mail.removeAll { $0.id == mail.id }
        try removing(disk.url(mail), index: value)
    }

    func receive(_ bytes: VerifiedFile, sender: String) throws -> Bool {
        try Task.checkCancellation()
        if let same = catalog.mail.first(where: { $0.bytes == bytes.bytes && $0.hash == bytes.hash }),
           FileManager.default.fileExists(atPath: disk.url(same).path) { return false }
        let entry = Mail(name: bytes.name, bytes: bytes.bytes, hash: bytes.hash, sender: sender.label(limit: 60))
        guard entry.valid else { throw BandError("接收文件无效。") }
        let target = disk.url(entry)
        try FileManager.default.createDirectory(at: target.deletingLastPathComponent(), withIntermediateDirectories: true)
        try FileManager.default.moveItem(at: bytes.url, to: target)
        do {
            var value = catalog
            value.mail.insert(entry, at: 0)
            try update(value)
        } catch {
            try? FileManager.default.moveItem(at: target, to: bytes.url)
            throw error
        }
        return true
    }

    func export(_ song: Song, selection: Set<String>? = nil, parts: Bool = false) throws -> SongExport {
        let package = try song.pack(catalog.files, ids: selection, partsOnly: parts)
        let files = try song.tracks.filter { selection?.contains($0.id) ?? true }.map { choice -> URL in
            guard let file = catalog.file(choice.id) else { throw BandError("分轨不存在。") }
            return disk.url(file)
        }
        return SongExport(package: package, files: files)
    }

    func importURLs(_ urls: [URL]) async throws -> Receipt {
        guard !importing else { throw BandError("请等待当前导入完成。") }
        guard (1...32).contains(urls.count) else { throw BandError("每次可导入 1 到 32 份文件。") }
        importing = true
        defer { importing = false; progress = "" }
        if urls.count == 1, let url = urls.first, url.lastPathComponent.isSongZip {
            progress = "正在核对曲目包"
            let (package, parts) = try await taskValue(Task.detached { try SongExport.unpack(url) })
            return try await commit(parts, package: package, saveSong: true)
        }
        guard !urls.contains(where: { $0.lastPathComponent.isSongZip }) else { throw BandError("请单独导入曲目包。") }
        var bytes = [VerifiedFile]()
        for (i, url) in urls.enumerated() {
            progress = "正在复制 \(i + 1) / \(urls.count)"
            let limit: Int64 = url.lastPathComponent.isGP ? GpContainer.maxBytes : 8_589_934_592
            bytes.append(try await taskValue(Task.detached { try Stage.copy(url, limit: limit) }))
        }
        return try await commit(bytes)
    }
    func receiveParts(_ files: [VerifiedFile], package: SongPackage, saveSong: Bool,
                      valid: () -> Bool = { true }) async throws -> Receipt {
        guard !importing else { throw BandError("曲库正在导入文件。") }
        importing = true
        defer { importing = false; progress = "" }
        return try await commit(files, package: package, saveSong: saveSong, valid: valid)
    }
    private func describe(_ bytes: VerifiedFile, allowGP: Bool) async throws -> LocalFile {
        var item = LocalFile(name: bytes.name, suffix: Catalog.suffix(of: bytes.name), bytes: bytes.bytes, hash: bytes.hash)
        if bytes.name.isGP {
            guard allowGP else { throw BandError("音视频分轨中不能混入 GP 文件，请单独接收乐谱。") }
            try await taskValue(Task.detached { try GpContainer.validate(bytes.url) })
            item.gp = try await GpProbe().load(bytes.url)
        } else {
            let media = try await MediaSource.open(bytes.url)
            item.video = media.video
            item.duration = media.duration
        }
        return item
    }

    private func commit(_ bytes: [VerifiedFile], package: SongPackage? = nil, saveSong: Bool = false,
                        valid: () -> Bool = { true }) async throws -> Receipt {
        if let package {
            _ = try package.checked()
            guard bytes.count == package.tracks.count else { throw BandError("分轨数量不符。") }
        }
        var prepared = [LocalFile]()
        for (i, file) in bytes.enumerated() {
            try Task.checkCancellation()
            progress = "正在核对 \(i + 1) / \(bytes.count)"
            if let header = package?.tracks[i] {
                guard header.bytes == file.bytes, header.sha256 == nil || header.sha256 == file.hash else {
                    throw BandError("分轨校验失败，已取消导入。")
                }
            }
            if let old = catalog.files.first(where: { $0.hash == file.hash && $0.bytes == file.bytes }),
               FileManager.default.fileExists(atPath: disk.url(old).path), package == nil || !old.isScore {
                prepared.append(old)
            } else { prepared.append(try await describe(file, allowGP: package == nil)) }
        }

        // No suspension between snapshot, file moves and atomic index replacement.
        try Task.checkCancellation()
        guard valid() else { throw CancellationError() }
        var value = catalog
        var receipt = Receipt()
        var added = [(URL, URL)]()
        var draft = package.map { Song(preset: $0.song, loopIDs: $0.loop) }
        do {
            for (i, file) in bytes.enumerated() {
                var item = prepared[i]
                let same = value.files.first { candidate in
                    guard candidate.hash == file.hash, candidate.bytes == file.bytes, candidate.isScore == item.isScore else { return false }
                    if package != nil, draft?.tracks.contains(where: { $0.id == candidate.id }) == true { return false }
                    return FileManager.default.fileExists(atPath: disk.url(candidate).path)
                }
                if let same { item = same; receipt.reused += 1 }
                else {
                    if value.file(item.id) != nil { item.id = identifier(); item.track = nil }
                    item.name = value.uniqueFile(file.name)
                    if let package {
                        item.track = .unpack(package.tracks[i], id: item.id, meter: package.song.beatsPerBar)
                    }
                    let target = disk.url(item)
                    try FileManager.default.moveItem(at: file.url, to: target)
                    added.append((file.url, target))
                    value.files.insert(item, at: 0)
                }
                receipt.files.append(item)
                if let package {
                    draft?.tracks.append(.unpack(package.tracks[i], id: item.id, meter: package.song.beatsPerBar))
                    if package.chosen == i { draft?.selectedTrack = item.id }
                }
            }
            if saveSong, let song = draft {
                value.put(song)
                receipt.song = value.song(song.id)
            }
            try update(value)
        } catch {
            for (from, to) in added.reversed() { try? FileManager.default.moveItem(at: to, to: from) }
            throw error
        }
        return receipt
    }
}
