import Foundation

/// The session may be interrupted during a shared song. Only silence this
/// device. A local resume must rejoin the current beat, never restart the band.
struct AudioFocus: Equatable {
    private(set) var interrupted = false
    private(set) var needsResume = false
    private var wantedBefore = false
    var blocked: Bool { interrupted || needsResume }

    mutating func begin(playing: Bool) {
        if !interrupted { wantedBefore = playing }
        interrupted = true
    }
    mutating func end(playing: Bool, mayResume: Bool) {
        guard interrupted else { return }
        interrupted = false
        needsResume = playing && (needsResume || (wantedBefore && !mayResume))
        wantedBefore = false
    }
    mutating func stopped() {
        wantedBefore = false
        needsResume = false
    }
    mutating func resume() {
        if !interrupted { needsResume = false }
    }
}
