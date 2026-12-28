import Foundation
import Combine

enum ClickMode: String, Codable, CaseIterable, Identifiable {
    case every = "全程"
    case count = "仅预备"
    case muted = "关闭"
    var id: String { rawValue }
}

struct MixSettings: Codable, Equatable {
    var trackVolume = 100.0
    var clickVolume = 70.0
    var trackGain = 0
    var clickGain = 0
    var muteTrack = false
    var accent = true
    var roomClicks = ClickMode.every
    var practiceClicks = ClickMode.every
    var audioDelay = 0
    var haptics = false
    var hapticStrength = 100.0
    var hapticDelay = 0
    var initialOffset = 0

    func lead(_ queueMS: Int) -> Int {
        max(audioDelay.limited(0, 2500) + queueMS.limited(0, 1500), haptics ? -hapticDelay.limited(-300, 0) : 0)
    }
    private func gain(_ volume: Double, _ db: Int) -> Float {
        Float(volume.limited(0, 100) * 0.01 * pow(10, Double(db.limited(0, 12)) / 20))
    }
    var trackLevel: Float { muteTrack ? 0 : gain(trackVolume, trackGain) }
    var clickLevel: Float { gain(clickVolume, clickGain) }
}

enum Theme: String, Codable, CaseIterable, Identifiable {
    case system = "跟随系统"
    case light = "浅色"
    case dark = "深色"
    var id: String { rawValue }
}

struct ViewSettings: Codable, Equatable {
    var name = "乐手"
    var theme = Theme.system
    var accent = Palette.sea
    var keepAwake = true
    var leftHanded = false
    var largeControls = false
    var gestures = true
    var showPosition = true
    var autoHide = true
    var hideSeconds = 4
    var showBarSteps = true
    var showBeatSteps = true
    var showSeconds = true
    var showMarks = true
}

@MainActor final class Preferences: ObservableObject {
    @Published var mix: MixSettings { didSet { save(mix, "audio"); changed?() } }
    @Published var view: ViewSettings { didSet { save(view, "view"); changed?() } }
    var changed: (() -> Void)?
    private let store: UserDefaults
    init(_ storage: UserDefaults = .standard) {
        store = storage
        mix = storage.data(forKey: "audio").flatMap { try? JSONDecoder().decode(MixSettings.self, from: $0) } ?? MixSettings()
        view = storage.data(forKey: "view").flatMap { try? JSONDecoder().decode(ViewSettings.self, from: $0) } ?? ViewSettings()
    }
    private func save<T: Encodable>(_ value: T, _ key: String) {
        if let data = try? JSONEncoder().encode(value) { store.set(data, forKey: key) }
    }
}
