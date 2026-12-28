import XCTest
@testable import IsshoniBand

final class RoomTests: XCTestCase {
    func testProtocolAndAddresses() throws {
        for version in ["3.5.1", "3.5.2", "3.5.3", "4.0.0", "12.0.0"] {
            XCTAssertTrue(Wire.compatible(12, version))
        }
        for version in ["3.5.0", "3.5.3-beta", "3.5.01", "+3.5.1", "3 .5.2", "3.5.1.", "2147483648.0.0", ""] {
            XCTAssertFalse(Wire.compatible(12, version))
        }
        XCTAssertFalse(Wire.compatible(11, "3.5.3"))
        XCTAssertEqual(Endpoint(manual: " 192.168.2.3：9093 ")?.port, 9093)
        XCTAssertEqual(Endpoint(manual: "10.8.1.2")?.port, 9090)
        XCTAssertEqual(Endpoint(manual: "[fd00::1]:9091")?.host, "fd00::1")
        for unsafe in ["localhost", "example.org", "1.2.3.4", "192.168.1.1:65536", "172.32.0.1", "10.0.1.1/2"] {
            XCTAssertNil(Endpoint(manual: unsafe))
        }
        let hello = Data(#"{"type":"join","ver":12,"appVersion":"3.5.1","unknown":1}"#.utf8)
        XCTAssertTrue(try JSONDecoder().decode(Message.self, from: hello).compatible)
        let wire = try Wire.line(Message.hello("join", "乐手"))
        XCTAssertEqual(wire.last, 10)
        XCTAssertEqual(try JSONDecoder().decode(Message.self, from: wire).appVersion, "3.5.3")
    }

    func testTwoPointAndMeterConversion() {
        let g = BeatGrid()
        let b = SecondPoint(fileUs: 3_020_000, bar: 2, beat: 1)
        let a = ScorePoint(fileUs: 1_000_000, second: b, savedBeatsPerBar: 4)
        XCTAssertNil(a.correctionIssue(g))
        XCTAssertEqual(a.timing(g).rate, 1.01, accuracy: 0.000001)
        XCTAssertEqual(a.timing(g).score(at: b.fileUs), 2_000_000)
        XCTAssertEqual(a.resolved(BeatGrid(beatsPerBar: 1)).second?.bar, 5)
        XCTAssertNotNil(a.correctionIssue(BeatGrid(bpm: 100)))
        XCTAssertEqual(ScorePoint().timing(g, followCenti: 10000).rate, 1)
        XCTAssertFalse(ScorePoint(fileUs: .min).valid)
    }

    @MainActor func testPersonalMarksAndLoop() {
        let room = Room()
        room.practice(name: "贝斯")
        let a = Mark(positionMs: 1000, bar: 1, beat: 3)
        let b = Mark(positionMs: 2000, bar: 2, beat: 1)
        room.edit([b, a])
        room.setLoop(a.id, b.id)
        XCTAssertEqual(room.position(), 1_000_000)
        room.updateGrid(BeatGrid(bpm: 60, beatsPerBar: 1))
        XCTAssertEqual(room.range?.startUs, 2_000_000)
        XCTAssertEqual(room.book.items.first?.bar, 3)
        room.play()
        let epoch = room.plan.epoch
        room.seek(0)
        XCTAssertEqual(room.plan.epoch, epoch)
        room.rewind()
        XCTAssertEqual(room.position(), 2_000_000)
        room.endLoop()
        room.rewind()
        XCTAssertEqual(room.position(), 0)
        room.leave()
    }

    @MainActor private func until(_ condition: () -> Bool) async throws {
        for _ in 0..<240 {
            if condition() { return }
            try await Task.sleep(for: .milliseconds(25))
        }
        throw BandError("本机联机检查超时")
    }

    @MainActor func testHostAndMemberOverTCP() async throws {
        let host = Room(), guest = Room()
        defer { host.leave(); guest.leave() }
        try await host.host(name: "鼓", title: "合排", advertise: false)
        let endpoint = try XCTUnwrap(host.endpoint)
        host.load(TrackPreset(name: "练习", bpm: 115))
        guest.join(endpoint, name: "琴")
        try await until { guest.ready && host.members.count == 2 && host.members.last?.ready == true }
        XCTAssertEqual(guest.book, host.book)
        XCTAssertEqual(guest.plan, host.plan)
        guest.play()
        XCTAssertFalse(guest.plan.playing)
        guest.report(LocalTrack(name: "本机", endUs: 99_000_000, located: true, leadMs: 1000))
        try await until { host.duration == 99_000_000 }
        XCTAssertEqual(host.lead, 1_200_000)
        host.play()
        try await until { guest.plan == host.plan }
        let oldID = guest.selfID
        guest.interruptLinkForTesting()
        try await until { !guest.connected }
        XCTAssertTrue(guest.plan.playing)
        XCTAssertTrue(guest.ready)
        XCTAssertEqual(host.duration, 99_000_000)
        host.pause()
        try await until { guest.connected && guest.plan == host.plan && guest.selfID != oldID }
        host.load(TrackPreset(name: "换曲"))
        try await until { guest.book.presetName == "换曲" && guest.duration == 0 }
        host.leave()
        try await until { guest.role == .idle }
        XCTAssertNotNil(guest.notice)
    }

    @MainActor func testRealHandshakeRejectsOlderPeerAndIgnoresBadLine() async throws {
        let room = Room()
        defer { room.leave() }
        try await room.host(name: "琴", title: "核对", advertise: false)
        let pipe = BandPipe(try XCTUnwrap(room.endpoint))
        defer { pipe.close() }
        try await pipe.start()
        var hello = Message.hello("join", "旧版")
        hello.appVersion = "3.5.0"
        try await pipe.send(Data("bad-json\n".utf8) + Wire.line(hello))
        let (response, _) = try await pipe.message()
        XCTAssertEqual(response.type, "rejected")
        XCTAssertEqual(room.members.count, 1)
    }
}
