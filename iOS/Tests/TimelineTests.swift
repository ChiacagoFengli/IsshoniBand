import XCTest
@testable import IsshoniBand

final class TimelineTests: XCTestCase {
    func testDecimalGridAndCountIn() {
        for centi in [3000, 8543, 11973, 12000, 24301, 32500] {
            for meter in 1...12 {
                let grid = BeatGrid(beatsPerBar: meter, autoBpmCenti: centi, countInBeats: 7)
                for k in -13...97 {
                    let us = grid.time(k)
                    XCTAssertEqual(grid.index(at: us), k)
                    XCTAssertEqual(grid.index(at: us - 1), k - 1)
                    if k >= 0 { XCTAssertEqual(grid.barStart(us), grid.time(k - k % meter)) }
                    XCTAssertLessThanOrEqual(abs(grid.countStart(us) - grid.time(k - 7)), 1)
                }
            }
        }
    }
    func testExactLoopAndJoiningMidRepeat() throws {
        let grid = BeatGrid(countInBars: 1)
        let a = Mark(positionMs: 8500)
        let b = Mark(positionMs: 13980)
        let range = try XCTUnwrap(PracticeLoop.between(a, b, grid))
        let plan = RoomPlan(grid: grid).started(at: 2_000_000, point: 9_600_000, range: range)
        XCTAssertEqual(plan.targetUs, 8_500_000)
        XCTAssertEqual(plan.moment(2_000_000).us, 6_500_000)
        XCTAssertEqual(plan.paused(at: 2_100_000).positionUs, 8_500_000)
        let now: Micros = 9_480_000
        XCTAssertEqual(plan.moment(now).turn, 1)
        XCTAssertEqual(plan.moment(now).us, 6_500_000)
        XCTAssertEqual(plan.withoutLoop(at: now).moment(now + 1_000_000).us, 7_500_000)
        XCTAssertEqual(plan.moment(now + 7_480_000).turn, 2)
        XCTAssertNil(PracticeLoop.between(a, a, grid))
    }
    func testClockAndRoomIdentity() {
        var f = ClockFilter()
        f.connect("first")
        for i in 0..<5 {
            let start = Micros(i + 1) * 500_000
            f.measure(start, start - 99_500, start - 99_450, start + 1050)
        }
        XCTAssertTrue(f.ready)
        XCTAssertEqual(f.offset, 100_000)
        f.measure(9_000_000, 3_000_000, 3_000_100, 9_001_100)
        XCTAssertEqual(f.offset, 100_000)
        f.connect("first")
        XCTAssertTrue(f.ready)
        f.connect("second")
        XCTAssertFalse(f.ready)
        XCTAssertEqual(RoomPlan.lead(900), 1_100_000)
    }
    func testSharedReaderResources() throws {
        for file in ["gp/index.html","gp/alphaTab.min.js","gp/Bravura.woff2","gp/flow.js","help/topics.json"] {
            let url = try XCTUnwrap(Bundle.main.resourceURL).appendingPathComponent(file)
            XCTAssertTrue(FileManager.default.fileExists(atPath: url.path), file)
        }
    }
}
