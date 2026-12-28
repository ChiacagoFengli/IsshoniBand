import XCTest
import WebKit
@testable import IsshoniBand

final class ScoreTests: XCTestCase {
    private let score = GpScore(bpm: 126, tempoChange: false,
                                bars: [[4, 4, 0, 0, 0], [3, 4, 1, 0, 0], [5, 8, 0, 2, 0], [4, 4, 0, 0, 0]],
                                tracks: [GpTrack(name: "吉他", detail: "六弦", canTab: true, active: [2, 3], tuning: "")],
                                ticks: [480, 2880, 2400, 3840], tempoBar: 0, numbers: ["弱起", "1", "2", "3"])
    func testIrregularBarsRepeatInOrder() throws {
        let c = try score.course()
        XCTAssertEqual(c.order, [0, 1, 2, 1, 2, 3])
        XCTAssertNil(c.warning)
        XCTAssertEqual(c.meter, 1)
        XCTAssertEqual(c.length, 15.5)
        XCTAssertNil(c.point(0, 1))
        XCTAssertEqual(c.point(2, 4), 5.5)
        XCTAssertEqual(c.at(6)?.bar, 1)
        XCTAssertEqual(c.at(6)?.pass, 2)
        XCTAssertEqual(c.at(5.5)?.printed, 4)
        XCTAssertEqual(c.at(0)?.number, "弱起")
        XCTAssertEqual(c.nextActive(track: score.tracks[0], after: 0), 2)
        let grid = BeatGrid(beatsPerBar: 4, autoBpmCenti: 10927)
        let a = try XCTUnwrap(c.align(visit: 3, beat: 1, bar: 2, count: 2, grid: grid))
        XCTAssertEqual(a.offset, 2)
        XCTAssertTrue(a.fits(grid, c))
        XCTAssertFalse(a.fits(BeatGrid(), c))
        XCTAssertEqual(GpCourse.beat(Micros(floor(grid.step * 0.5)), grid), 0.5)
    }
    func testManualFallbackOnlyForAmbiguity() throws {
        var s = score
        s.tempoChange = true
        XCTAssertNotNil(try s.course().warning)
        s = score
        s.bars[0][2] = 1
        XCTAssertNotNil(try s.course().warning)
        s = score
        s.bars[0][3] = 50000
        XCTAssertNotNil(try s.course().warning)
        s = score
        s.ticks[1] = 2881
        XCTAssertNotNil(try s.course().warning)
        s = score
        s.bars[0] = []
        XCTAssertThrowsError(try s.course())
    }

    @MainActor func testGPImportHeaderAndActualWKRenderer() async throws {
        let url = FileManager.default.temporaryDirectory.appendingPathComponent(identifier() + ".gp")
        try EmptyBars.gp.write(to: url)
        try GpContainer.validate(url)
        let parsed = try await GpProbe().load(url)
        XCTAssertEqual(parsed.bars.count, 2)
        XCTAssertEqual(try parsed.course().order, [0, 1])
        XCTAssertEqual(parsed.tracks.count, 1)
    }

    func testLocalMoveNeverAltersGlobalPlan() {
        let room = RoomPlan().started(at: 0, point: 0)
        let now = ScoreContext(room: room, now: 2_125_000, offset: 125_000)
        var motion = ScoreMotion(duration: 3_000_000, fileGrid: FileGrid(anchor: 0, step: 500000, meter: 4), mapping: TrackTiming())
        XCTAssertFalse(motion.move(by: 4, now))
        XCTAssertEqual(motion.mode, .sync)
        XCTAssertTrue(motion.move(by: 1, now))
        XCTAssertEqual(motion.mode, .beat)
        XCTAssertEqual(motion.head(now), 2_500_000)
        XCTAssertEqual(now.moment.video, 2_000_000)
        XCTAssertFalse(motion.move(by: 1, now))
        XCTAssertTrue(motion.move(by: -1, now))
        XCTAssertEqual(motion.shift, 0)
        XCTAssertTrue(motion.following)
        let pause = room.paused(at: 2_000_000)
        let frozen = ScoreContext(room: pause, now: 9_000_000, offset: 125_000)
        motion.roomChanged(pause)
        motion.toggle(frozen)
        XCTAssertEqual(motion.head(frozen), 2_000_000)
        XCTAssertTrue(motion.following)
        motion.roomChanged(RoomPlan())
        XCTAssertFalse(motion.following)
        XCTAssertEqual(motion.mode, .beat)
    }
    func testGPFrameUsesPerformedCycleAndMilliseconds() throws {
        let c = try score.course()
        let grid = BeatGrid(countInBars: 1)
        let range = PracticeLoop(a: "a", b: "b", startUs: 2_000_000, endUs: 4_000_000)
        let plan = RoomPlan(grid: grid).started(at: 0, point: range.startUs, range: range)
        let ctx = ScoreContext(room: plan, now: 7_000_000, offset: 0)
        let motion = ScoreMotion(duration: 9_000_000, fileGrid: FileGrid(anchor: 0, step: grid.step, meter: 1), mapping: TrackTiming())
        let frame = c.frame(motion, ctx, offset: 0, source: grid, browsing: false, resume: false, enabled: true)
        XCTAssertEqual(frame.period, 500)
        XCTAssertTrue(frame.wrapped)
        XCTAssertEqual(frame.loop, [0, 8, 4])
        XCTAssertEqual(frame.visit, 3)
    }
}
