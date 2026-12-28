import SwiftUI

@main @MainActor
struct IsshoniBandApp: App {
    @StateObject private var model = BandModel()
    var body: some Scene {
        WindowGroup {
            BandRoot().bandEnvironment(model)
        }
    }
}

struct BandRoot: View {
    @EnvironmentObject private var model: BandModel
    @EnvironmentObject private var room: Room
    @EnvironmentObject private var prefs: Preferences
    @Environment(\.scenePhase) private var phase

    var body: some View {
        Group {
            if room.joined { RehearsalView() }
            else { HomeView() }
        }
        .preferredColorScheme(prefs.view.theme == .system ? nil : (prefs.view.theme == .light ? .light : .dark))
        .tint(prefs.view.accent.tint)
        .onChange(of: room.joined, initial: true) { _, _ in model.screen(phase == .active) }
        .onChange(of: phase) { _, value in model.screen(value == .active) }
        .onChange(of: room.notice) { _, next in
            if let next { model.warning = next; room.notice = nil }
        }
        .bandAlert()
    }
}
