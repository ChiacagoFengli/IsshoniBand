import SwiftUI
import WebKit
import XCTest
@testable import IsshoniBand

final class ScreenTests: XCTestCase {
    @MainActor private func model() throws -> BandModel {
        let store = try XCTUnwrap(UserDefaults(suiteName: "test-" + identifier()))
        let disk = Storage(root: FileManager.default.temporaryDirectory.appendingPathComponent(identifier()))
        return BandModel(preferences: Preferences(store), library: Library(storage: disk))
    }

    @MainActor private func hasScore(_ view: UIView) -> Bool {
        if let reader = view as? WKWebView, let bridge = reader.navigationDelegate as? GpBridge, bridge.ready {
            return true
        }
        for child in view.subviews where hasScore(child) { return true }
        return false
    }

    @MainActor private func capture<Content: View>(_ name: String, _ screen: Content, model: BandModel,
                                                size: CGSize, dark: Bool = false) async throws {
        let scene = try XCTUnwrap(UIApplication.shared.connectedScenes.compactMap { $0 as? UIWindowScene }.first)
        let preview = UIWindow(windowScene: scene)
        let controller = UIHostingController(rootView: screen.bandEnvironment(model)
            .tint(model.prefs.view.accent.tint)
            .environment(\.colorScheme, dark ? .dark : .light))
        preview.rootViewController = controller
        preview.overrideUserInterfaceStyle = dark ? .dark : .light
        preview.frame = CGRect(origin: .zero, size: size)
        preview.isHidden = false
        defer { preview.isHidden = true; preview.rootViewController = nil }
        try await Task.sleep(for: .milliseconds(450))
        let view = try XCTUnwrap(controller.view)
        view.setNeedsLayout()
        view.layoutIfNeeded()
        if name == "gp" {
            for _ in 0..<250 {
                if hasScore(view) { break }
                try await Task.sleep(for: .milliseconds(100))
            }
            XCTAssertTrue(hasScore(view), "GP reader did not signal a completed layout")
            try await Task.sleep(for: .milliseconds(200))
        }
        XCTAssertGreaterThan(view.bounds.width, 0)
        XCTAssertGreaterThan(view.bounds.height, 0)
        let config = UIGraphicsImageRendererFormat()
        config.scale = 2
        config.opaque = true
        let image = UIGraphicsImageRenderer(bounds: view.bounds, format: config).image { _ in
            view.drawHierarchy(in: view.bounds, afterScreenUpdates: true)
        }
        let png = try XCTUnwrap(image.pngData())
        XCTAssertGreaterThan(png.count, 2500, name)
        let root = try XCTUnwrap(FileManager.default.urls(for: .documentDirectory, in: .userDomainMask).first)
            .appendingPathComponent("Snapshots", isDirectory: true)
        try FileManager.default.createDirectory(at: root, withIntermediateDirectories: true)
        try png.write(to: root.appendingPathComponent(name + ".png"))
    }

    @MainActor func testHomeRoomLibraryAndGuide() async throws {
        let band = try model()
        defer { band.room.leave() }
        let size = try XCTUnwrap(UIApplication.shared.connectedScenes.compactMap { $0 as? UIWindowScene }.first).coordinateSpace.bounds.size
        try await capture("home", HomeView(), model: band, size: size)
        band.prefs.view.name = "弹吉他的乐手"
        band.prefs.view.accent = .lilac
        try await capture("home-dark", HomeView(), model: band, size: size, dark: true)
        band.prefs.view.accent = .sea
        let a = Mark(positionMs: 1000, name: "A · 入口"), b = Mark(positionMs: 42000, name: "B · 结束")
        let song = Song(preset: TrackPreset(name: "排练示例", bpm: 123, bookmarks: [a,b],
                                            autoBpmCenti: 12345, countInBeats: 4))
        try band.library.storeSong(song)
        band.beginPractice()
        await band.openSong(song)
        XCTAssertEqual(band.openedID, song.id)
        XCTAssertTrue(band.room.authority)
        try await capture("practice", RehearsalView(), model: band, size: size)
        try await capture("library", Modal(title: "本地曲库") { LibraryView() }, model: band, size: size)
        try await capture("bookmarks", Modal(title: "书签与循环") { MarksView() }, model: band, size: size, dark: true)
        try await capture("arrange", Modal(title: "编排") { ArrangementView() }, model: band, size: size)
        try await capture("mix", Modal(title: "本机混音") { MixerView() }, model: band, size: size)
        try await capture("settings", Modal(title: "软件设置") { SettingsView() }, model: band, size: size)
        try await capture("help", NavigationStack { HelpView(initial: "gpanchor") }, model: band, size: size)
        XCTAssertEqual(GuideTopic.all.count, 49)
        for key in ["gpflow", "rescue", "join", "play", "gpview", "mode"] {
            XCTAssertTrue(GuideTopic.all.contains { $0.id == key })
        }
        XCTAssertNil(band.warning)
    }

    @MainActor func testGPSelectionPersistenceAndPreview() async throws {
        let band = try model()
        defer { band.room.leave() }
        let url = band.library.disk.root.appendingPathComponent("排版示例.gp")
        try EmptyBars.gp.write(to: url)
        let added = try await band.library.importURLs([url])
        let file = try XCTUnwrap(added.files.first)
        band.beginPractice()
        await band.pick(file)
        XCTAssertNil(band.track)
        XCTAssertTrue(band.scoreReady)
        XCTAssertEqual(band.scoreFile?.name, file.name)
        band.openViewer(.gp)
        XCTAssertEqual(band.viewer, .gp)
        let grid = band.room.plan.grid
        let course = try XCTUnwrap(band.course)
        let point = try XCTUnwrap(course.align(visit: 1, beat: 0, bar: 1, count: 1, grid: grid))
        band.align(point)
        band.changeView(GpViewState(layout: .horizontal))
        let scene = try XCTUnwrap(UIApplication.shared.connectedScenes.compactMap { $0 as? UIWindowScene }.first)
        try await capture("gp", ScoreViewer(kind: .gp), model: band, size: scene.coordinateSpace.bounds.size)
        band.closeViewer()
        band.save(as: "定位后")
        let copy = try XCTUnwrap(band.opened)
        await band.openSong(nil)
        XCTAssertNil(band.score)
        await band.openSong(copy)
        XCTAssertEqual(band.score?.alignment, point)
        XCTAssertEqual(band.scoreFile?.display.layout, .horizontal)
        XCTAssertGreaterThan(band.room.duration, 0)
        band.room.seek(band.room.duration)
        XCTAssertEqual(band.room.nextEntry(band.room.position()), 0)
        XCTAssertNil(band.warning)
    }
}
