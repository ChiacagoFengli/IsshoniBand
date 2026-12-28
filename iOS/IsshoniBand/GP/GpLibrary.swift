import UIKit
import WebKit

// Validate the file in the same isolated WebKit renderer used on stage. A signature
// alone is not sufficient: don't commit a file until the first system has rendered.
@MainActor final class GpProbe {
    private var waiter: CheckedContinuation<GpScore, Error>?
    private var bridge: GpBridge?
    private var web: WKWebView?
    private var chart: GpScore?

    func load(_ url: URL) async throws -> GpScore {
        try Task.checkCancellation()
        return try await withTaskCancellationHandler {
            try await withCheckedThrowingContinuation { (continuation: CheckedContinuation<GpScore, Error>) in
                waiter = continuation
                let reader = GpBridge(source: url, options: GpViewState()) { [weak self] event in
                    guard let self else { return }
                    switch event {
                    case .loaded(let score, _): self.chart = score
                    case .ready:
                        if let score = self.chart { self.finish(.success(score)) }
                        else { self.finish(.failure(BandError("没有读取到谱面。"))) }
                    case .error(let reason): self.finish(.failure(BandError(reason)))
                    default: break
                    }
                }
                bridge = reader
                let view = reader.open()
                web = view
                let window = UIApplication.shared.connectedScenes.compactMap { $0 as? UIWindowScene }
                    .flatMap(\.windows).first(where: { $0.isKeyWindow })
                view.frame = window?.bounds ?? CGRect(x: 0, y: 0, width: 390, height: 680)
                view.isUserInteractionEnabled = false
                view.accessibilityElementsHidden = true
                view.alpha = 0.01
                window?.insertSubview(view, at: 0)
                if Task.isCancelled { finish(.failure(CancellationError())) }
            }
        } onCancel: {
            Task { @MainActor in self.finish(.failure(CancellationError())) }
        }
    }
    private func finish(_ result: Result<GpScore, Error>) {
        let completion = waiter
        waiter = nil
        web?.removeFromSuperview()
        web = nil
        bridge?.close()
        bridge = nil
        completion?.resume(with: result)
    }
}
