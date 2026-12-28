import AVFoundation
import XCTest
@testable import IsshoniBand

final class ExchangeTests: XCTestCase {
    @MainActor private func library() -> Library {
        Library(storage: Storage(root: FileManager.default.temporaryDirectory
            .appendingPathComponent(identifier(), isDirectory: true)))
    }

    @MainActor private func until(_ condition: () -> Bool) async throws {
        for _ in 0..<400 {
            if condition() { return }
            try await Task.sleep(for: .milliseconds(25))
        }
        throw BandError("文件传输检查超时")
    }

    @MainActor func testAcceptDeclineDeduplicateAndReopen() async throws {
        let left = TransferDesk(library: library()), right = TransferDesk(library: library())
        defer { left.stop(); right.stop() }
        await left.start(name: "鼓", advertise: false)
        await right.start(name: "吉他", advertise: false)
        let port = try XCTUnwrap(right.port)
        let address = try XCTUnwrap(Endpoint("127.0.0.1", port))
        let peer = Nearby(id: right.service, name: "吉他", owner: "", endpoint: address, version: Wire.app, compatible: true)
        let file = left.library.disk.root.appendingPathComponent("演出资料 01.bin")
        let bytes = Data((0..<198_713).map { UInt8(truncatingIfNeeded: $0 * 13) })
        try bytes.write(to: file)
        let item = try Outgoing(file)
        left.items = [item]
        left.send(to: peer)
        try await until { right.pending != nil }
        XCTAssertTrue(right.library.catalog.mail.isEmpty)
        XCTAssertEqual(right.pending?.sender, "鼓")
        right.respond(false)
        try await until { !left.busy && !right.busy }
        XCTAssertTrue(left.failed)
        XCTAssertEqual(left.items.count, 1)
        XCTAssertTrue(right.library.catalog.mail.isEmpty)
        for _ in 0..<2 {
            left.items = [item]
            left.send(to: peer)
            try await until { right.pending != nil }
            right.respond(true)
            try await until { !left.busy && !right.busy }
            XCTAssertFalse(left.failed, left.detail)
            XCTAssertFalse(right.failed, right.detail)
            XCTAssertTrue(left.items.isEmpty)
            XCTAssertEqual(right.library.catalog.mail.count, 1)
        }
        let reopened = Library(storage: right.library.disk)
        let mail = try XCTUnwrap(reopened.catalog.mail.first)
        XCTAssertEqual(try Data(contentsOf: reopened.disk.url(mail)), bytes)
        XCTAssertEqual(mail.sender, "鼓")
        XCTAssertEqual(mail.name, "演出资料 01.bin")
        XCTAssertTrue(reopened.catalog.files.isEmpty)
        let old = right.service
        right.stop()
        await right.start(name: "吉他", advertise: false)
        XCTAssertNotEqual(old, right.service)
        let pipe = BandPipe(try XCTUnwrap(Endpoint("127.0.0.1", try XCTUnwrap(right.port))))
        defer { pipe.close() }
        try await pipe.start()
        try await pipe.send(FileOffer(sender: "鼓", files: [item.info], target: old).frame())
        let reply = try await pipe.reply()
        XCTAssertEqual(reply, .stale)
        XCTAssertNil(right.pending)
    }

    @MainActor func testCorruptionNeverEntersInbox() async throws {
        let receiver = TransferDesk(library: library())
        await receiver.start(name: "鼓", advertise: false)
        defer { receiver.stop() }
        let ip = try XCTUnwrap(Endpoint("127.0.0.1", try XCTUnwrap(receiver.port)))
        let pipe = BandPipe(ip)
        defer { pipe.close() }
        try await pipe.start()
        let offer = FileOffer(sender: "键盘", files: [FileInfo(name: "示例.bin", size: 3)], target: receiver.service)
        try await pipe.send(offer.frame())
        try await until { receiver.pending != nil }
        receiver.respond(true)
        let accepted = try await pipe.reply()
        XCTAssertEqual(accepted, .accept)
        try await pipe.send(Data(repeating: 0, count: 3 + 32))
        let reply = try await pipe.reply()
        XCTAssertEqual(reply, .invalid)
        try await until { !receiver.busy }
        XCTAssertTrue(receiver.library.catalog.mail.isEmpty)
        XCTAssertTrue(receiver.failed)
    }

    private func impulse(at url: URL) throws {
        let format = try XCTUnwrap(AVAudioFormat(standardFormatWithSampleRate: 48000, channels: 1))
        let file = try AVAudioFile(forWriting: url, settings: format.settings)
        let data = try XCTUnwrap(AVAudioPCMBuffer(pcmFormat: format, frameCapacity: 48000))
        data.frameLength = 48000
        let samples = try XCTUnwrap(data.floatChannelData?[0])
        for i in 0..<48000 { samples[i] = i % 24000 < 50 ? 0.3 : 0 }
        try file.write(from: data)
    }

    @MainActor func testHostSharesSongAndGuestReturnsParts() async throws {
        let host = Room(), guest = Room()
        let sender = RoomFiles(room: host, library: library())
        let receiver = RoomFiles(room: guest, library: library())
        defer { guest.leave(); host.leave() }
        try await host.host(name: "键盘", title: "测试房", advertise: false)
        let address = try XCTUnwrap(host.endpoint)
        let a = Mark(positionMs: 0, name: "开始"), b = Mark(positionMs: 500, name: "结束")
        let song = TrackPreset(name: "检查曲", bpm: 120, bookmarks: [a,b])
        host.load(song)
        guest.join(address, name: "贝斯")
        try await until { guest.ready && host.members.count == 2 }
        let url = sender.library.disk.root.appendingPathComponent("脉冲.wav")
        try impulse(at: url)
        let added = try await sender.library.importURLs([url])
        let file = try XCTUnwrap(added.files.first)
        var original = Song(preset: song, loopIDs: [a.id,b.id])
        original.choose(TrackChoice(id: file.id, point: ScorePoint(fileUs: 25000)))
        await sender.publish(original, ids: [file.id], whole: true)
        XCTAssertFalse(sender.failed, sender.detail)
        try await until { guest.listings.count == 1 }
        let listing = try XCTUnwrap(guest.listings.first)
        let receipt = await receiver.get(listing, indices: [0], saveSong: true)
        let copy = try XCTUnwrap(receipt?.song, receiver.detail)
        XCTAssertEqual(copy.preset, song)
        XCTAssertEqual(copy.loopIDs, [a.id,b.id])
        XCTAssertEqual(copy.tracks.first?.point?.fileUs, 25000)
        XCTAssertEqual(receiver.library.catalog.files.first?.hash, file.hash)
        let copyID = try XCTUnwrap(copy.selectedTrack)
        await receiver.publish(copy, ids: [copyID], whole: false)
        try await until { host.listings.count == 2 }
        let parts = try XCTUnwrap(host.listings.first(where: { !$0.song }))
        XCTAssertTrue(parts.data.song.bookmarks.isEmpty)
        let back = await sender.get(parts, indices: [0], saveSong: false)
        XCTAssertEqual(back?.reused, 1, sender.detail)
        XCTAssertEqual(sender.library.catalog.files.count, 1)
        XCTAssertTrue(sender.library.catalog.songs.isEmpty)
        sender.withdraw(true)
        try await until { !guest.listings.contains(listing) }
        let stale = await receiver.get(listing, indices: [0], saveSong: true)
        XCTAssertNil(stale)
        host.load(TrackPreset(name: "换曲"))
        try await until { guest.listings.isEmpty && host.listings.isEmpty }
    }

    @MainActor func testWithdrawBeforeCommitAndEmptySong() async throws {
        let store = library()
        let info = TrackPreset(name: "只有书签", bookmarks: [Mark(positionMs: 100)])
        let package = SongPackage(song: info, tracks: [])
        do {
            _ = try await store.receiveParts([], package: package, saveSong: true, valid: { false })
            XCTFail("已撤回的曲目不应写入")
        } catch is CancellationError { }
        XCTAssertTrue(store.catalog.songs.isEmpty)
        let receipt = try await store.receiveParts([], package: package, saveSong: true)
        XCTAssertEqual(receipt.song?.preset, info)
        XCTAssertEqual(try store.disk.load(), store.catalog)
    }
}
