import SwiftUI
@preconcurrency import WebKit

enum GpEvent {
    case loaded(GpScore, GpCourse), ready, error(String), picked(Int, Int, Int)
    case zoom(Int), browse, blank, missing
}

private final class GpResources: NSObject, WKURLSchemeHandler, @unchecked Sendable {
    private nonisolated static let files = ["index.html": "text/html", "alphaTab.min.js": "text/javascript",
                                "reader.js": "text/javascript", "flow.js": "text/javascript",
                                "parse.js": "text/javascript", "Bravura.woff2": "font/woff2"]
    private nonisolated let source: URL
    init(source: URL) { self.source = source }
    nonisolated func bytes(_ name: String) throws -> Data {
        if name == "source" {
            let bytes = try Data(contentsOf: source, options: .mappedIfSafe)
            guard bytes.count <= GpContainer.maxBytes else { throw BandError("谱面超过 16 MB。") }
            return bytes
        }
        guard Self.files[name] != nil, let directory = Bundle.main.resourceURL else { throw BandError("未知资源。") }
        let url = directory.appendingPathComponent("gp").appendingPathComponent(name)
        if name == "reader.js" {
            // WKWebView does not consistently support fetch() on a custom scheme.
            // Only the three fixed worker inputs can cross the reply channel.
            let script = try String(contentsOf: url, encoding: .utf8)
            let original = "const response = await fetch(name);"
            let replacement = """
            const encoded=await window.webkit.messageHandlers.bandBytes.postMessage(name);
            const bin=atob(encoded), bytes=new Uint8Array(bin.length);
            for(let i=0;i<bin.length;i++) bytes[i]=bin.charCodeAt(i);
            const response={ok:true,arrayBuffer:()=>bytes.buffer};
            """
            guard script.contains(original) else { throw BandError("谱面组件版本不匹配。") }
            return Data(script.replacingOccurrences(of: original, with: replacement)
                .replacingOccurrences(of: "请更新 Android 系统 WebView", with: "请更新 iOS")
                .replacingOccurrences(of: "更新 Android 系统 WebView", with: "更新 iOS").utf8)
        }
        return try Data(contentsOf: url, options: .mappedIfSafe)
    }

    func webView(_ webView: WKWebView, start task: WKURLSchemeTask) {
        guard let url = task.request.url, url.scheme == "isshonigp", url.host == "local",
              task.request.httpMethod == "GET", url.path == "/" + url.lastPathComponent,
              let mime = Self.files[url.lastPathComponent] else {
            task.didFailWithError(BandError("谱面资源不存在。"))
            return
        }
        do {
            let data = try bytes(url.lastPathComponent)
            task.didReceive(URLResponse(url: url, mimeType: mime, expectedContentLength: data.count,
                                        textEncodingName: mime.hasPrefix("text") ? "utf-8" : nil))
            task.didReceive(data)
            task.didFinish()
        } catch { task.didFailWithError(error) }
    }
    func webView(_ webView: WKWebView, stop task: WKURLSchemeTask) {}
}

@MainActor final class GpBridge: NSObject, WKNavigationDelegate, WKScriptMessageHandler, WKScriptMessageHandlerWithReply {
    private static let origin = URL(string: "isshonigp://local/index.html")!
    private let resources: GpResources
    private var options: GpViewState
    private var watchdog: Task<Void, Never>?
    private weak var web: WKWebView?
    var receive: (GpEvent) -> Void
    private(set) var ready = false
    private var requested: GpViewState?
    private var started = false
    private var disposed = false
    private var last: GpFrame?
    private var inFlight = false
    private var pending: GpFrame?
    private var shouldResume = false
    private var deferredReveal: Int?

    init(source: URL, options: GpViewState, receive: @escaping (GpEvent) -> Void) {
        self.resources = GpResources(source: source)
        self.options = options
        self.receive = receive
    }

    func open() -> WKWebView {
        let config = WKWebViewConfiguration()
        config.websiteDataStore = .nonPersistent()
        config.preferences.javaScriptCanOpenWindowsAutomatically = false
        config.userContentController.add(self, name: "bandReader")
        config.userContentController.addScriptMessageHandler(self, contentWorld: .page, name: "bandBytes")
        config.setURLSchemeHandler(resources, forURLScheme: "isshonigp")
        let view = WKWebView(frame: .zero, configuration: config)
        view.navigationDelegate = self
        view.allowsLinkPreview = false
        view.scrollView.bounces = false
        view.scrollView.contentInsetAdjustmentBehavior = .never
        view.scrollView.pinchGestureRecognizer?.isEnabled = false
        self.web = view
        watch()
        view.load(URLRequest(url: Self.origin))
        return view
    }
    private func watch() {
        watchdog?.cancel()
        watchdog = Task { @MainActor [weak self] in
            try? await Task.sleep(for: .seconds(25))
            guard !Task.isCancelled, let self, !self.ready, !self.disposed else { return }
            self.fail("谱面排版超时，请尝试较小的乐谱。")
        }
    }
    func close() {
        guard !disposed else { return }
        disposed = true
        watchdog?.cancel()
        web?.configuration.userContentController.removeScriptMessageHandler(forName: "bandReader")
        web?.configuration.userContentController.removeScriptMessageHandler(forName: "bandBytes", contentWorld: .page)
        web?.navigationDelegate = nil
        web?.stopLoading()
        web = nil
        receive = { _ in }
    }

    func webView(_ webView: WKWebView, decidePolicyFor action: WKNavigationAction) async -> WKNavigationActionPolicy {
        action.request.url == Self.origin && action.targetFrame?.isMainFrame == true ? .allow : .cancel
    }
    func webView(_ webView: WKWebView, didFinish navigation: WKNavigation!) {
        guard webView.url == Self.origin, !started, !disposed else { return }
        started = true
        let script = """
        (() => {
            const channel = new MessageChannel();
            const pipe = channel.port1;
            pipe.onmessage = event => window.webkit.messageHandlers.bandReader.postMessage(event.data);
            pipe.start();
            window.bandPost = value => pipe.postMessage(value);
            window.postMessage('gp-start','*',[channel.port2]);
        })();
        """
        webView.evaluateJavaScript(script) { [weak self] _, error in
            if error != nil { self?.fail("谱面窗口初始化失败。") }
        }
    }
    func webViewWebContentProcessDidTerminate(_ webView: WKWebView) { fail("谱面窗口已关闭，请重新打开。") }
    func webView(_ webView: WKWebView, didFail navigation: WKNavigation!, withError error: Error) { fail("谱面加载失败。") }
    func webView(_ webView: WKWebView, didFailProvisionalNavigation navigation: WKNavigation!, withError error: Error) {
        fail("谱面资源不可用。")
    }
    private func trusted(_ message: WKScriptMessage) -> Bool {
        !disposed && message.webView === web && message.frameInfo.isMainFrame && web?.url == Self.origin
    }

    func userContentController(_ userContentController: WKUserContentController, didReceive message: WKScriptMessage,
                               replyHandler: @escaping @MainActor @Sendable (Any?, String?) -> Void) {
        guard trusted(message), message.name == "bandBytes", let name = message.body as? String,
              ["alphaTab.min.js", "parse.js", "source"].contains(name) else {
            replyHandler(nil, "不可用的资源")
            return
        }
        let resources = self.resources
        Task {
            let result = await Task.detached(priority: .userInitiated) { try? resources.bytes(name).base64EncodedString() }.value
            replyHandler(result, result == nil ? "资源不可用" : nil)
        }
    }
    func userContentController(_ controller: WKUserContentController, didReceive message: WKScriptMessage) {
        guard trusted(message), message.name == "bandReader", let text = message.body as? String,
              text.utf16.count <= 800000 else { return }
        let data = Data(text.utf8)
        guard let event = try? JSONSerialization.jsonObject(with: data) as? [String: Any],
              let type = event["type"] as? String else { return }
        switch type {
        case "hello": configure("load")
        case "score":
            do {
                let score = try JSONDecoder().decode(GpScore.self, from: data)
                let course = try score.course()
                send(["type": "course", "order": course.order, "manual": course.warning != nil])
                receive(.loaded(score, course))
            } catch { fail((error as? BandError)?.message ?? "谱面节拍数据无效。") }
        case "ready":
            if requested != options {
                // Preserve a late part/layout choice while the initial layout is in flight.
                watch()
                configure("render")
                return
            }
            watchdog?.cancel()
            ready = true
            last = nil
            receive(.ready)
            if let bar = deferredReveal { reveal(bar) }
            flush()
        case "error": fail((event["message"] as? String)?.label(limit: 140) ?? "读取乐谱失败。")
        case "tap":
            if let bar = event["bar"] as? Int, let beat = event["beat"] as? Int {
                receive(.picked(bar, beat, event["visit"] as? Int ?? -1))
            }
        case "zoom": if let zoom = event["value"] as? Int { receive(.zoom(zoom.limited(55, 180))) }
        case "browse": receive(.browse)
        case "blank": receive(.blank)
        case "noBounds": receive(.missing)
        default: break
        }
    }
    private func fail(_ reason: String) {
        guard !disposed else { return }
        receive(.error(reason))
        close()
    }
    private func send(_ value: [String: Any]) {
        guard let bytes = try? JSONSerialization.data(withJSONObject: value),
              let text = String(data: bytes, encoding: .utf8) else { return }
        post(text)
    }
    private func post(_ json: String, done: (() -> Void)? = nil) {
        guard let web, !disposed else { return }
        web.callAsyncJavaScript("window.bandPost(payload)", arguments: ["payload": json], in: nil, in: .page) {
            [weak self] result in
            if case .failure = result { self?.fail("与谱面窗口的连接中断。") }
            done?()
        }
    }
    private func configure(_ type: String) {
        requested = options
        send(["type": type, "track": options.track, "zoom": options.zoom, "profile": options.profile,
              "layout": options.layout.rawValue, "x": 0.5, "y": 0.5])
    }
    func render(_ next: GpViewState) {
        guard options != next, next.valid else { return }
        options = next
        guard ready else { return }
        ready = false
        watch()
        configure("render")
    }
    func frame(_ value: GpFrame) {
        pending = value
        shouldResume = shouldResume || value.resume
        flush()
    }
    private func flush() {
        guard ready, !inFlight, var value = pending, !disposed else { return }
        pending = nil
        value.resume = shouldResume
        shouldResume = false
        guard last != value, let data = try? JSONEncoder().encode(value) else { return }
        last = value
        inFlight = true
        post(String(decoding: data, as: UTF8.self)) { [weak self] in self?.inFlight = false; self?.flush() }
    }
    func reveal(_ bar: Int) {
        guard ready else { deferredReveal = bar; return }
        deferredReveal = nil
        send(["type": "reveal", "bar": bar])
    }
}

struct GpReaderView: UIViewRepresentable {
    var url: URL
    var options: GpViewState
    var frame: GpFrame
    var reveal: Int? = nil
    var receive: (GpEvent) -> Void

    func makeCoordinator() -> GpBridge { GpBridge(source: url, options: options, receive: receive) }
    func makeUIView(context: Context) -> WKWebView { context.coordinator.open() }
    func updateUIView(_ view: WKWebView, context: Context) {
        context.coordinator.receive = receive
        context.coordinator.render(options)
        context.coordinator.frame(frame)
        if let reveal { context.coordinator.reveal(reveal) }
    }
    static func dismantleUIView(_ view: WKWebView, coordinator: GpBridge) { coordinator.close() }
}
