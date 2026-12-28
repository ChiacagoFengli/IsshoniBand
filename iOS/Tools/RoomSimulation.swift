import Foundation

// Only built by Tools/test-core.sh. The iOS app uses Combine, Bonjour and
// Network.framework, and its hosted tests exercise actual loopback TCP sockets.
#if !canImport(Combine)
protocol ObservableObject: AnyObject {}
@propertyWrapper struct Published<Value> { var wrappedValue: Value }
#endif

enum LocalAddress { static func wifi() -> String? { nil } }
final class Bonjour {
    func stop() {}
    func advertise(type: String, id: String, label: String, owner: String, port: Int) {}
}

@MainActor final class Listener {
    static var ports = [Int: Listener]()
    let port: Int
    let incoming: (BandPipe) -> Void

    init(port: Int, incoming: @escaping (BandPipe) -> Void) {
        self.port = port
        self.incoming = incoming
    }
    static func listen(port: Int, incoming: @escaping (BandPipe) -> Void,
                       failed: @escaping () -> Void) async throws -> Listener {
        if ports[port] != nil { throw CancellationError() }
        let server = Listener(port: port, incoming: incoming)
        ports[port] = server
        return server
    }
    func stop() { if Self.ports[port] === self { Self.ports[port] = nil } }
}

// Keep real serialization and session state. Only the transport is replaced.
@MainActor final class BandPipe {
    let ip = "127.0.0.1"
    private let channel = AsyncStream<Data>.makeStream()
    private var iterator: AsyncStream<Data>.Iterator
    private let target: Endpoint?
    private weak var peer: BandPipe?
    private var ended = false
    init(_ endpoint: Endpoint? = nil) {
        target = endpoint
        iterator = channel.stream.makeAsyncIterator()
    }
    func start() async throws {
        guard let target else { return }
        guard let server = Listener.ports[target.port] else { throw BandError("无人监听") }
        let other = BandPipe()
        other.peer = self
        peer = other
        server.incoming(other)
    }
    func close() {
        ended = true
        peer?.channel.continuation.finish()
        channel.continuation.finish()
    }
    @discardableResult func post(_ message: Message, thenClose: Bool = false) -> Bool {
        guard !ended, let data = try? Wire.line(message), let peer, !peer.ended else { return false }
        peer.channel.continuation.yield(data)
        if thenClose { close() }
        return true
    }
    func send(_ data: Data, seconds: Int) async throws {
        guard !ended, let peer, !peer.ended else { throw BandError("连接已断开") }
        peer.channel.continuation.yield(data)
    }
    func message(seconds: Int = 8) async throws -> (Message, Micros) {
        var current = iterator
        let value = await current.next()
        iterator = current
        guard let value else { throw BandError("连接已断开") }
        return try (JSONDecoder().decode(Message.self, from: value), monotonicUs())
    }
}

enum RoomSimulation {
    @MainActor private static func wait(_ condition: () -> Bool) async throws {
        for _ in 0..<300 {
            if condition() { return }
            try await Task.sleep(for: .milliseconds(15))
        }
        throw BandError("排练房模拟超时")
    }

    @MainActor static func verify() async throws {
        let host = Room(), second = Room(), electric = Room(), bass = Room()
        defer { host.leave(); second.leave(); electric.leave(); bass.leave() }
        try await host.host(name: "鼓", title: "合排", advertise: false)
        try await second.host(name: "键盘", title: "另一个房间", advertise: false)
        guard let address = host.endpoint else { fatalError("Host") }
        precondition(address.port == 9090 && second.endpoint?.port == 9091)
        second.leave()
        let a = Mark(positionMs: 500, name: "A"), b = Mark(positionMs: 4500, name: "B")
        host.load(TrackPreset(name: "合奏", bookmarks: [a,b], countInBeats: 3))
        host.setLoop(a.id, b.id)
        precondition(host.range != nil)
        electric.join(address, name: "电吉他")
        bass.join(address, name: "贝斯")
        try await wait { host.members.count == 3 && host.members.allSatisfy(\.ready) }
        precondition(electric.book == host.book && bass.book == host.book && host.range == nil)
        electric.play()
        precondition(!electric.plan.playing)
        electric.report(LocalTrack(name: "GP", endUs: 60_000_000, located: true, leadMs: 900))
        bass.report(LocalTrack(name: "视频", endUs: 50_000_000, located: true, leadMs: 1100))
        try await wait { host.duration == 60_000_000 && host.lead == 1_300_000 }
        host.seek(60_000_000)
        precondition(host.nextEntry(host.position()) == 0)
        host.seek(3_500_000)
        let entry = host.nextEntry(host.position())
        host.play()
        try await wait { electric.plan == host.plan && bass.plan == host.plan }
        precondition(entry == 2_000_000 && host.plan.targetUs == entry)
        let id = electric.selfID
        electric.interruptLinkForTesting()
        try await wait { !electric.connected && host.members.count == 2 }
        precondition(electric.ready && electric.plan.playing && host.duration == 60_000_000)
        host.pause()
        try await wait { electric.connected && electric.selfID != id && electric.plan == host.plan }
        try await wait { host.members.count == 3 && host.members.allSatisfy(\.ready) }
        host.load(TrackPreset(name: "第二首"))
        try await wait { bass.book == host.book && electric.book == host.book && electric.duration == 0 }
        host.leave()
        try await wait { bass.role == .idle && electric.role == .idle }
        precondition(bass.notice != nil && electric.notice != nil)
        print("Room simulation verified: fallback port, three members, shared play, disconnect, resume, song change and host exit")
    }
}
