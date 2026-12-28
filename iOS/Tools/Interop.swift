import Foundation

/// AndroidContract generates this data with JsonLineLink and PlanMath from
/// Android. It also consumes the Swift output on the Android test classpath.
struct AndroidFixtures: Decodable {
    let messages: [Message]
    let timing: [[Int64]]

    static func verify() throws {
        let url = URL(fileURLWithPath: "Tools/AndroidFixtures.json")
        let input = try JSONDecoder().decode(Self.self, from: Data(contentsOf: url))
        precondition(input.messages.map(\.type) == ["join", "accepted", "members", "bookmarks", "song.offer"])
        precondition(input.messages[0].compatible && input.messages[1].compatible)
        precondition(input.messages[2].members?.first?.ready == true)
        precondition(input.messages[3].bookmarks?.items.last?.beat == 2)
        guard let share = input.messages[4].share, share.valid else { fatalError("Android song offer") }
        precondition(share.data.tracks.first?.point?.savedBeatsPerBar == 3)
        let path = ProcessInfo.processInfo.environment["IB_REPORT_DIR"] ?? "Report"
        let folder = URL(fileURLWithPath: path, isDirectory: true).appendingPathComponent("Interop", isDirectory: true)
        try FileManager.default.createDirectory(at: folder, withIntermediateDirectories: true)
        let track = LocalTrack(name: "分轨", endUs: 50_000_000, located: true, leadMs: 900)
        let plan = RoomPlan(grid: share.data.song.grid).started(at: 7_000_000, point: 8_000_000)
        let messages: [Message] = [
            .hello("join", "乐手"),
            .hello("accepted", "合奏", id: "member", roomId: "ios-room"),
            Message(type: "members", from: "host", members: input.messages[2].members, songId: "song"),
            Message(type: "bookmarks", from: "host", bookmarks: input.messages[3].bookmarks),
            .offer(share, owner: "host", song: true, songId: "song"),
            track.report("song", ready: true),
            Message(type: "plan", from: "host", plan: plan, songId: "song")
        ]
        var encoded = Data()
        for message in messages { encoded.append(try Wire.line(message)) }
        try encoded.write(to: folder.appendingPathComponent("swift.frames"))
        try JSONEncoder().encode(share.data).write(to: folder.appendingPathComponent("swift.package"))
        try Data(share.request(0).utf8).write(to: folder.appendingPathComponent("swift.request"))
        let offer = FileOffer(sender: "键盘", files: [FileInfo(name: "调音.bin", size: 60000),
                                                     FileInfo(name: "资料 02.pdf", size: 10000)], target: "isshoni-ios")
        try offer.frame().write(to: folder.appendingPathComponent("swift.offer"))
        var timing = Data()
        precondition(input.timing.count == 150)
        for row in input.timing {
            let centi = Int(row[0]), meter = Int(row[1]), point = row[2]
            let grid = BeatGrid(bpm: Int((Double(centi) / 100).rounded()), beatsPerBar: meter,
                                autoBpmCenti: centi, countInBeats: 5)
            let next = RoomPlan(epoch: 5, grid: grid).started(at: 7_000_000, point: point)
            precondition(next.positionUs == row[3] && next.targetUs == row[4], "Kotlin/Swift timing: \(row), \(next)")
            timing.append(Data("\(point)\t".utf8))
            timing.append(try Wire.line(Message(type: "plan", from: "host", plan: next, songId: "song")))
        }
        try timing.write(to: folder.appendingPathComponent("swift.timing"))
        print("Android messages and \(input.timing.count) count-in and entry positions verified")
    }
}
