import Foundation

@main struct Portable {
    @MainActor static func main() async throws {
        try AndroidFixtures.verify()
        try await RoomSimulation.verify()
        for app in ["3.5.1", "3.5.2", "3.5.3", "3.6.0"] { precondition(Wire.compatible(12, app)) }
        for app in ["3.5.0", "3.5.-1", "3.5.03", "3.5.3-beta", "99999999999.1.1"] { precondition(!Wire.compatible(12, app)) }
        precondition(Endpoint(manual: "192.168.18.1：9091")?.port == 9091)
        precondition(Endpoint(manual: "8.8.8.8:80") == nil)
        var focus = AudioFocus()
        focus.begin(playing: true)
        precondition(focus.blocked && !focus.needsResume)
        focus.end(playing: true, mayResume: false)
        precondition(focus.blocked && focus.needsResume)
        focus.resume()
        precondition(!focus.blocked)
        focus.begin(playing: true)
        focus.end(playing: true, mayResume: true)
        precondition(!focus.blocked)
        let guide = try GuideTopic.load(URL(fileURLWithPath: "IsshoniBand/Help/Guide.json"))
        precondition(guide.count == 49 && guide.contains { $0.matches("gp 横向") })
        let offer = FileOffer(sender: "乐手", files: [FileInfo(name: "练习 🥁.wav", size: 21035)], target: "ABCD")
        let frame = try offer.frame()
        let length = try FileOffer.length(frame.prefix(8))
        let offerBack = try JSONDecoder().decode(FileOffer.self, from: frame.dropFirst(8))
        precondition(frame.starts(with: Data("IBF1".utf8)) && length == frame.count - 8 && offerBack == offer)
        precondition(offer.validate("ABCD") == .accept && offer.validate("ABCE") == .stale)
        for prefix in [Data(), Data("IBF10000".utf8), Data(repeating: 0, count: 8),
                       FileOffer.magic + Data([0, 1, 0, 1]), FileOffer.magic + Data([0, 0, 0, 0])] {
            precondition((try? FileOffer.length(prefix)) == nil)
        }
        var bad = offer
        for files in [[], [FileInfo(name: "../x.wav", size: 1)],
                      [FileInfo(name: "a", size: -1)], [FileInfo(name: "b", size: .max)],
                      Array(repeating: FileInfo(name: "dup", size: FileOffer.limit), count: 2),
                      Array(repeating: FileInfo(name: "small", size: 0), count: 33)] {
            bad.files = files
            precondition(bad.validate("ABCD") == .invalid)
        }
        for string in GuitarString.standard {
            let hz = string.hz
            let samples = (0..<1200).map { i in Float(sin(2.0 * Double.pi * Double(i) * hz / 12000.0)) }
            guard let match = PitchTracker.estimate(samples, rate: 12000) else { fatalError("String \(string.id)") }
            precondition(abs(string.cents(match)) < 3 && GuitarString.nearest(match) == string)
        }
        precondition(PitchTracker.estimate(Array(repeating: 0, count: 1200), rate: 12000) == nil)
        var clicks = [Double](repeating: 0, count: 3600)
        precondition(TempoResult.estimate(clicks) == nil)
        for n in stride(from: 17, to: clicks.count, by: 100) { clicks[n] = 1 }
        guard let tempo = TempoResult.estimate(clicks) else { fatalError("Tempo") }
        precondition(abs(tempo.bpm - 120) < 0.05 && abs(tempo.pulseUs - 85_000) < 1000)
        print("Help, file transfer framing, tuning and BPM verified")
        let g = BeatGrid(autoBpmCenti: 12436, countInBeats: 4)
        let plan = RoomPlan(grid: g).started(at: 2_000_000, point: 0)
        let encoded = try Wire.line(Message(type: "plan", from: "host", plan: plan))
        let echo = try JSONDecoder().decode(Message.self, from: encoded)
        precondition(echo.plan == plan)
        for i in -96..<40000 { precondition(g.index(at: g.time(i)) == i) }
        let score = GpScore(bpm: 120, tempoChange: false,
                            bars: [[4,4,0,0,0], [3,4,1,0,0], [5,8,0,2,0]],
                            tracks: [GpTrack(name: "吉他", detail: "示例", canTab: true, active: [0,1,2], tuning: "")],
                            ticks: [480, 2880, 2400], tempoBar: 0, numbers: ["弱起", "1", "2"])
        let course = try score.course()
        precondition(course.order == [0,1,2,1,2] && course.warning == nil && course.meter == 1)
        precondition(course.at(6)?.pass == 2 && course.at(6)?.bar == 1)
        for delay in stride(from: 0, through: 2500, by: 25) {
            var meter = LatencyMeter()
            for k in 0..<9 { meter.tap(k * 750 + delay) }
            for k in 0..<9 { meter.tap(k * 1000 + delay) }
            precondition(meter.result?.delay == delay)
        }
        let paths = CommandLine.arguments.dropFirst().map { URL(fileURLWithPath: $0) }
        let sample = paths[0].deletingLastPathComponent().appendingPathComponent("rests.gp")
        try EmptyBars.gp.write(to: sample)
        try GpContainer.validate(sample)
        var motion = ScoreMotion(duration: 3_000_000, fileGrid: FileGrid(anchor: 0, step: 500000, meter: 4), mapping: TrackTiming())
        let ctx = ScoreContext(room: RoomPlan().started(at: 0, point: 0), now: 2_125_000, offset: 125_000)
        precondition(!motion.move(by: 4, ctx) && motion.mode == .sync)
        precondition(motion.move(by: 1, ctx) && motion.following && motion.head(ctx) == 2_500_000)
        precondition(motion.move(by: -1, ctx) && motion.shift == 0 && motion.following)
        var book = Catalog()
        let file = LocalFile(name: "鼓.wav", suffix: "wav", bytes: 100, hash: String(repeating: "0", count: 64), duration: 10000)
        book.files.append(file)
        var song = Song(preset: TrackPreset(name: "合奏"))
        song.choose(TrackChoice(id: file.id))
        book.put(song)
        _ = try book.checked()
        book.removeFile(file.id)
        precondition(book.songs.first?.selectedTrack == nil)
        print("GP archive, score rescue and library verified")
        let input = try ZipInput(paths[0])
        let name = try input.next()
        precondition(name == "isshoni.json")
        var header = Data(), track = Data()
        try input.consume(limit: 1_048_576) { header.append($0) }
        let package = try JSONDecoder().decode(SongPackage.self, from: header).checked()
        let media = try input.next()
        precondition(media == "media/0")
        try input.consume(limit: package.tracks[0].bytes) { track.append($0) }
        let extra = try input.next()
        precondition(extra == nil && track.count == 200123)
        precondition(track.enumerated().allSatisfy { UInt8(truncatingIfNeeded: $0.offset * 13) == $0.element })
        print("java.util.zip -> Swift verified")
        let output = try ZipOutput(paths[1])
        let newHeader = try JSONEncoder().encode(package)
        try output.entry("isshoni.json", size: Int64(newHeader.count)) { try $0(newHeader) }
        try output.entry("media/0", size: Int64(track.count)) { try $0(track) }
        try output.finish()
        let back = try ZipInput(paths[1])
        for expected in [newHeader, track] {
            _ = try back.next()
            var bytes = Data()
            try back.consume(limit: Int64(expected.count)) { bytes.append($0) }
            precondition(expected == bytes)
        }
        let end = try back.next()
        precondition(end == nil)
        print("Clock, protocol, archive, GP timing and calibration verified")
    }
}
