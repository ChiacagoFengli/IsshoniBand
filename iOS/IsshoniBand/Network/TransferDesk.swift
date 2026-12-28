import Foundation
import Combine

@MainActor final class TransferDesk: ObservableObject {
    let discovery = Bonjour()
    let library: Library
    @Published private(set) var service = ""
    @Published private(set) var pending: FileOffer?
    @Published private(set) var detail = ""
    @Published private(set) var busy = false
    @Published private(set) var progress: FileProgress?
    @Published private(set) var failed = false
    @Published private(set) var active = false
    @Published var items = [Outgoing]()
    var code: String { String(service.dropFirst(8).prefix(4)).uppercased() }
    private(set) var port: Int?
    private var listener: Listener?
    private var requests = [String: BandPipe]()
    private var connection: BandPipe?
    private var sender = "队友"
    private var answer: CheckedContinuation<Bool, Never>?
    private var timer: Task<Void, Never>?
    private var operation = identifier()
    private var running: Task<Void, Never>?

    init(library: Library) { self.library = library }

    func start(name: String, advertise: Bool = true) async {
        guard !active else { return }
        stop()
        active = true
        detail = ""
        failed = false
        let key = "isshoni-" + identifier()
        service = key
        sender = name.label().isEmpty ? "队友" : name.label()
        do {
            let server = try await Listener.listen { [weak self] pipe in
                Task { @MainActor in await self?.incoming(pipe, service: key) }
            } failed: { [weak self] in
                Task { @MainActor in
                    guard let self, self.service == key else { return }
                    self.stop()
                    self.error("接收已中断，请重新开启。")
                }
            }
            guard service == key, !Task.isCancelled else { server.stop(); return }
            listener = server
            port = server.port
            if advertise {
                discovery.advertise(type: Wire.desk, id: key, label: sender, port: server.port)
                discovery.search(Wire.desk)
            }
        } catch {
            if service == key { active = false; self.error("请允许本地网络访问，并检查 Wi-Fi。") }
        }
    }

    func stop() {
        cancel()
        service = ""
        active = false
        discovery.stop()
        listener?.stop()
        listener = nil
        port = nil
        for pipe in requests.values { pipe.close() }
        requests.removeAll()
    }
    func cancel() {
        if pending != nil { respond(false) }
        connection?.close()
        connection = nil
        running?.cancel()
        running = nil
        operation = identifier()
        if busy { detail = "已取消，已收好的文件会保留。" }
        progress = nil
        busy = false
    }
    func respond(_ yes: Bool) {
        timer?.cancel()
        timer = nil
        pending = nil
        answer?.resume(returning: yes)
        answer = nil
    }

    func error(_ message: String) { failed = true; detail = message }
    private func begin(_ pipe: BandPipe, _ message: String) -> String {
        operation = identifier()
        connection = pipe
        failed = false
        busy = true
        progress = nil
        detail = message
        return operation
    }
    private func finish(_ key: String, message: String, error: Bool = false) {
        guard key == operation else { return }
        connection?.close()
        connection = nil
        progress = nil
        busy = false
        detail = message
        failed = error
        running = nil
        operation = identifier()
    }
    private func report(_ key: String) -> BatchPipe.Status {
        { [weak self] change in
            Task { @MainActor in
                guard let self, self.operation == key else { return }
                self.progress = change
            }
        }
    }
    private func incoming(_ pipe: BandPipe, service: String) async {
        guard self.service == service, Endpoint.local(pipe.ip), requests.count < 8 else { pipe.close(); return }
        let ticket = identifier()
        requests[ticket] = pipe
        var key: String?
        defer { pipe.close(); requests[ticket] = nil }
        do {
            let offer = try await BatchPipe.inspect(pipe)
            guard service == self.service else { return }
            var reply = offer.validate(service)
            if reply == .accept {
                if busy { reply = .busy }
                else if (try? Storage.requireSpace(offer.bytes, at: library.disk.inbox)) == nil { reply = .noSpace }
            }
            guard reply == .accept else { try await pipe.send(reply.frame); return }
            let token = begin(pipe, "等待确认")
            key = token
            let accepted = await withCheckedContinuation { continuation in
                answer = continuation
                pending = offer
                timer = Task { [weak self] in
                    try? await Task.sleep(for: .seconds(60))
                    if !Task.isCancelled && self?.operation == token { self?.respond(false) }
                }
            }
            guard operation == token else { return }
            guard accepted else {
                try await pipe.send(FileReply.deny.frame)
                finish(token, message: "已拒绝接收。")
                return
            }
            detail = "正在接收"
            let repeats = try await BatchPipe.receive(pipe, offer: offer, library: library, status: report(token))
            finish(token, message: "已收好 \(offer.files.count) 份，复用 \(repeats) 份。")
        } catch {
            if let key { finish(key, message: (error as? BandError)?.message ?? "接收中断，已收好的文件会保留。", error: true) }
        }
    }
    func send(to peer: Nearby) {
        guard active, !busy, !items.isEmpty, peer.compatible, peer.id != service else { return }
        let pipe = BandPipe(peer.endpoint)
        let token = begin(pipe, "等待对方接收")
        let outgoing = items
        running = Task {
            do {
                let duplicates = try await BatchPipe.send(pipe, items: outgoing, sender: sender, target: peer.id, status: report(token))
                guard token == operation else { return }
                items = []
                finish(token, message: "已发送 \(outgoing.count) 份，对方复用 \(duplicates) 份。")
            } catch {
                finish(token, message: (error as? BandError)?.message ?? "发送中断，请检查两台设备的 Wi-Fi。", error: true)
            }
        }
    }
}
