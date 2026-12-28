import Foundation
import Combine

@MainActor final class RoomFiles: ObservableObject {
    let room: Room
    let library: Library
    @Published private(set) var busy = false
    @Published private(set) var detail = ""
    @Published private(set) var progress: Double = 0
    @Published private(set) var failed = false
    private var listener: Listener?
    private var offers: [Bool: (ShareListing, SongExport)] = [:]
    private var open: [String: (BandPipe, String?)] = [:]
    private var sequence = identifier()
    private var incoming: BandPipe?

    init(room: Room, library: Library) {
        self.room = room
        self.library = library
        room.didLoseDirectory = { [weak self] in self?.clear() }
    }
    func cancel() {
        sequence = identifier()
        incoming?.close()
        incoming = nil
        if busy { detail = "已取消" }
        busy = false
        progress = 0
    }
    func clear() {
        cancel()
        for (pipe, _) in open.values { pipe.close() }
        open = [:]
        offers = [:]
        listener?.stop()
        listener = nil
        detail = ""
        failed = false
    }
    func withdraw(_ song: Bool) {
        if let entry = offers.removeValue(forKey: song) {
            room.announce(nil, song: song)
            for (pipe, token) in open.values where token == entry.0.token { pipe.close() }
        }
        if offers.isEmpty { listener?.stop(); listener = nil }
    }
    private func serve(_ pipe: BandPipe) async {
        guard Endpoint.local(pipe.ip), open.count < 16 else { pipe.close(); return }
        let id = identifier()
        open[id] = (pipe, nil)
        defer { open[id] = nil; pipe.close() }
        do {
            try await pipe.start()
            let line = try await pipe.line()
            guard let command = String(data: line, encoding: .ascii),
                  let (listing, export) = offers[command.hasPrefix("SONG/")],
                  let segment = command.split(separator: "/").last, let i = Int(segment), export.files.indices.contains(i),
                  command + "\n" == listing.request(i), room.canShare else { return }
            open[id] = (pipe, listing.token)
            let track = listing.data.tracks[i]
            let item = try Outgoing(export.files[i], name: track.name)
            guard item.info.size == track.bytes else { return }
            try await pipe.send(Data("OK \(track.bytes)\n".utf8))
            try await pipe.sendFile(item, digest: false) { _ in }
        } catch { /* Withdrawal and failed downloads end this request only. */ }
    }

    private func begin(_ status: String) -> String {
        sequence = identifier()
        busy = true
        failed = false
        detail = status
        progress = 0
        return sequence
    }

    func publish(_ value: Song, ids: Set<String>, whole: Bool) async {
        guard room.canShare && !busy, whole ? room.role == .host : !ids.isEmpty else { return }
        let key = begin("核对分轨")
        defer { if sequence == key { busy = false } }
        do {
            let export = try library.export(value, selection: ids, parts: !whole)
            if listener == nil {
                let server = try await Listener.listen { [weak self] pipe in
                    Task { @MainActor in await self?.serve(pipe) }
                }
                guard key == sequence, room.canShare, !Task.isCancelled else { server.stop(); return }
                listener = server
            }
            guard let listener, sequence == key, !Task.isCancelled, room.canShare else { return }
            let item = ShareListing(owner: room.selfID, author: room.localName, address: "", port: listener.port,
                                    token: identifier(), song: whole, data: export.package)
            _ = try Wire.line(Message.offer(item, owner: room.selfID, song: whole, songId: room.book.songId))
            if let old = offers[whole]?.0 {
                for (pipe, token) in open.values where token == old.token { pipe.close() }
            }
            offers[whole] = (item, export)
            room.announce(item, song: whole)
            detail = "已共享 \(export.files.count) 条分轨"
        } catch {
            if sequence == key { failed = true; detail = (error as? BandError)?.message ?? "开启共享失败。" }
        }
    }

    func get(_ listing: ShareListing, indices: [Int], saveSong: Bool) async -> Receipt? {
        guard room.canShare, !busy, let remote = room.source(for: listing) else { return nil }
        let key = begin("正在接收")
        defer { if sequence == key { busy = false; incoming = nil } }
        do {
            let data = try listing.data.selecting(indices)
            try Storage.requireSpace(data.totalBytes, at: library.disk.files)
            var files = [VerifiedFile]()
            for i in indices {
                guard key == sequence, room.canShare, room.listings.contains(listing) else { throw CancellationError() }
                let pipe = BandPipe(remote)
                incoming = pipe
                defer { pipe.close() }
                let track = listing.data.tracks[i]
                guard let hash = track.sha256 else { throw BandError("缺少校验信息。") }
                try await pipe.start()
                try await pipe.send(Data(listing.request(i).utf8))
                let header = try await pipe.line(seconds: 15)
                guard header == Data("OK \(track.bytes)".utf8) else { throw BandError("共享已失效，请让对方重新分享。") }
                let n = files.count
                let file = try await pipe.takeFile(FileInfo(name: track.name, size: track.bytes), expected: hash) { [weak self] done in
                    let fraction = (Double(n) + Double(done) / Double(track.bytes)) / Double(indices.count)
                    Task { @MainActor in if self?.sequence == key { self?.progress = fraction } }
                }
                files.append(file)
            }
            guard sequence == key, room.canShare, room.listings.contains(listing) else { throw CancellationError() }
            let receipt = try await library.receiveParts(files, package: data, saveSong: listing.song && saveSong) {
                self.sequence == key && self.room.canShare && self.room.listings.contains(listing)
            }
            guard sequence == key else { return nil }
            detail = receipt.message
            return receipt
        } catch {
            if sequence == key { failed = true; detail = (error as? BandError)?.message ?? "下载中断，尚未导入。请检查共享是否仍有效。" }
            return nil
        }
    }
}
