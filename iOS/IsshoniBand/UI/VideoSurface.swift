import SwiftUI
import AVFoundation

final class PictureLayer: UIView {
    override class var layerClass: AnyClass { AVPlayerLayer.self }
    var video: AVPlayerLayer { layer as! AVPlayerLayer }
}

struct VideoSurface: UIViewRepresentable {
    let source: MediaSource
    let fileUs: Micros
    let rate: Double
    let fill: Bool
    let movement: Int64
    var issue: (String) -> Void

    func makeCoordinator() -> Driver { Driver(source: source) }
    func makeUIView(context: Context) -> PictureLayer {
        let view = PictureLayer()
        view.video.player = context.coordinator.player
        view.backgroundColor = .black
        return view
    }
    func updateUIView(_ view: PictureLayer, context: Context) {
        view.video.videoGravity = fill ? .resizeAspectFill : .resizeAspect
        context.coordinator.align(fileUs, rate: rate, movement: movement, issue: issue)
    }
    static func dismantleUIView(_ view: PictureLayer, coordinator: Driver) {
        coordinator.player.pause()
        coordinator.player.replaceCurrentItem(with: nil)
        view.video.player = nil
    }

    @MainActor final class Driver {
        let player: AVPlayer
        let duration: Micros
        private var lastEpoch: Int64?
        private var lastTime: Micros?
        private var lastSeek: Micros = 0
        private var fault = false
        init(source: MediaSource) {
            player = AVPlayer(playerItem: AVPlayerItem(asset: source.asset))
            player.isMuted = true
            player.automaticallyWaitsToMinimizeStalling = false
            player.actionAtItemEnd = .pause
            duration = source.duration
        }

        func align(_ fileUs: Micros, rate: Double, movement: Int64, issue: @escaping (String) -> Void) {
            guard let item = player.currentItem else { return }
            if item.status == .failed && !fault {
                fault = true
                Task { @MainActor in issue("视频画面无法解码，请检查文件。") }
            }
            guard item.status == .readyToPlay else { return }
            let now = monotonicUs()
            let target = fileUs.limited(0, max(0, duration - 1000))
            let value = CMTime(value: target, timescale: 1_000_000)
            let change = lastEpoch != movement
            lastEpoch = movement
            defer { lastTime = target }
            if rate <= 0 || fileUs < 0 || fileUs >= duration {
                let running = player.rate != 0
                if running { player.pause() }
                if change || target != lastTime || running {
                    player.seek(to: value, toleranceBefore: .zero, toleranceAfter: .zero)
                }
                return
            }
            let current = player.currentTime()
            let difference = current.isNumeric ? Double(target) / 1e6 - current.seconds : 1
            if change || (abs(difference) > 0.090 || player.rate == 0) && now - lastSeek > 180_000 {
                let host = CMClockGetTime(CMClockGetHostTimeClock())
                player.setRate(Float(rate), time: value, atHostTime: host)
                lastSeek = now
            } else if player.rate > 0 && now - lastSeek > 180_000 {
                let adjust = abs(difference) < 0.015 ? 0 : (difference * 0.4).limited(-0.025, 0.025)
                let next = Float(rate * (1 + adjust))
                if abs(player.rate - next) > 0.002 { player.rate = next }
            }
        }
    }
}

struct ScoreGestures: UIViewRepresentable {
    var enabled: Bool
    var action: () -> Void
    func makeCoordinator() -> Monitor { Monitor() }
    func makeUIView(context: Context) -> UIView {
        let view = UIView()
        view.isUserInteractionEnabled = false
        return view
    }
    func updateUIView(_ view: UIView, context: Context) {
        let monitor = context.coordinator
        monitor.action = action
        monitor.enabled = enabled
        DispatchQueue.main.async { [weak view] in monitor.attach(view?.window) }
    }
    static func dismantleUIView(_ view: UIView, coordinator: Monitor) { coordinator.attach(nil) }

    @MainActor final class Monitor: NSObject, UIGestureRecognizerDelegate {
        weak var window: UIWindow?
        var enabled = true
        var action: (() -> Void)?
        private var recognizers = [UIGestureRecognizer]()
        func attach(_ next: UIWindow?) {
            if next === window { return }
            for gesture in recognizers { window?.removeGestureRecognizer(gesture) }
            recognizers.removeAll()
            window = next
            guard let window else { return }
            let tap = UITapGestureRecognizer(target: self, action: #selector(open(_:)))
            tap.numberOfTouchesRequired = 2
            let press = UILongPressGestureRecognizer(target: self, action: #selector(open(_:)))
            let swipe = UISwipeGestureRecognizer(target: self, action: #selector(open(_:)))
            swipe.numberOfTouchesRequired = 2
            swipe.direction = .down
            recognizers = [tap, press, swipe]
            for gesture in recognizers {
                gesture.delegate = self
                gesture.cancelsTouchesInView = false
                window.addGestureRecognizer(gesture)
            }
        }
        func gestureRecognizer(_ gestureRecognizer: UIGestureRecognizer,
                               shouldRecognizeSimultaneouslyWith otherGestureRecognizer: UIGestureRecognizer) -> Bool { true }
        @objc private func open(_ gesture: UIGestureRecognizer) {
            if enabled && (gesture is UILongPressGestureRecognizer ? gesture.state == .began : gesture.state == .ended) { action?() }
        }
    }
}
