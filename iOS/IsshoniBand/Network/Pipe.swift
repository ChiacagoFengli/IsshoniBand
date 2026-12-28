import Foundation
import Network

private let networkQueue = DispatchQueue(label: "band.wire", qos: .userInitiated)
private func parameters() -> NWParameters {
    let tcp = NWProtocolTCP.Options()
    tcp.noDelay = true
    let params = NWParameters(tls: nil, tcp: tcp)
    params.prohibitedInterfaceTypes = [.cellular]
    return params
}

// Only the network queue completes a pending start. In particular, a late .cancelled
// after .ready must not resume the same continuation twice.
private final class StartGate<T> {
    private var waiter: CheckedContinuation<T, Error>?
    init(_ waiter: CheckedContinuation<T, Error>) { self.waiter = waiter }
    func finish(_ result: Result<T, Error>) {
        let current = waiter
        waiter = nil
        current?.resume(with: result)
    }
}

final class Listener {
    let port: Int
    private let server: NWListener
    private init(_ listener: NWListener, port: Int) {
        server = listener
        self.port = port
    }
    func stop() { server.cancel() }
    deinit { stop() }

    static func listen(port: Int = 0, incoming: @escaping (BandPipe) -> Void,
                       failed: @escaping () -> Void = {}) async throws -> Listener {
        guard (0...65535).contains(port), let number = NWEndpoint.Port(rawValue: UInt16(port)) else {
            throw BandError("端口不可用。")
        }
        let server = try NWListener(using: parameters(), on: number)
        server.newConnectionHandler = { incoming(BandPipe($0)) }
        return try await withTaskCancellationHandler {
            try await withCheckedThrowingContinuation { waiter in
                let gate = StartGate<Listener>(waiter)
                server.stateUpdateHandler = { [weak server] state in
                    switch state {
                    case .ready:
                        guard let server, let value = server.port?.rawValue else {
                            gate.finish(.failure(BandError("端口不可用。")))
                            return
                        }
                        gate.finish(.success(Listener(server, port: Int(value))))
                    case .failed(let error):
                        gate.finish(.failure(error))
                        failed()
                    case .cancelled: gate.finish(.failure(CancellationError()))
                    default: break
                    }
                }
                server.start(queue: networkQueue)
                networkQueue.asyncAfter(deadline: .now() + 5) { [weak server] in
                    if let server, case .waiting = server.state { server.cancel() }
                }
            }
        } onCancel: { server.cancel() }
    }
}

// Each pipe has one sequential reader. A room can enqueue small messages without
// blocking the UI. Bulk data, on a separate pipe, always awaits back pressure.
final class BandPipe: @unchecked Sendable {
    private let connection: NWConnection
    private let lock = NSLock()
    private var queued = 0
    private var buffer = Data()
    private var hasEnded = false
    private var receivedAt: Micros = 0
    private let closed = BandError("连接已中断。")

    init(_ connection: NWConnection) { self.connection = connection }
    convenience init(_ remote: Endpoint) {
        self.init(NWConnection(host: NWEndpoint.Host(remote.host),
                               port: NWEndpoint.Port(rawValue: UInt16(remote.port))!, using: parameters()))
    }
    var ip: String {
        guard case let .hostPort(host, _) = connection.endpoint else { return "" }
        let value = String(describing: host)
        if !value.contains(":") { return String(value.prefix { $0 != "%" }) }
        if value.hasPrefix("::ffff:") { return String(value.dropFirst(7)) }
        return value
    }

    func start(seconds: Int = 4) async throws {
        let timer = deadline(seconds)
        defer { timer.cancel() }
        try await withTaskCancellationHandler {
            try await withCheckedThrowingContinuation { (waiter: CheckedContinuation<Void, Error>) in
                let gate = StartGate<Void>(waiter)
                connection.stateUpdateHandler = { state in
                    switch state {
                    case .ready: gate.finish(.success(()))
                    case .failed(let error): gate.finish(.failure(error))
                    case .cancelled: gate.finish(.failure(BandError("连接已取消或超时。")))
                    default: break
                    }
                }
                connection.start(queue: networkQueue)
            }
        } onCancel: { self.close() }
    }
    func close() { connection.cancel() }
    deinit { close() }

    // A stalled operation cancels the socket, which unblocks the one waiting callback.
    private func deadline(_ seconds: Int) -> DispatchWorkItem {
        let task = DispatchWorkItem { [weak self] in self?.close() }
        networkQueue.asyncAfter(deadline: .now() + .seconds(seconds), execute: task)
        return task
    }

    func send(_ data: Data, seconds: Int = 30) async throws {
        try Task.checkCancellation()
        let timer = deadline(seconds)
        defer { timer.cancel() }
        try await withTaskCancellationHandler {
            try await withCheckedThrowingContinuation { (waiter: CheckedContinuation<Void, Error>) in
                connection.send(content: data, completion: .contentProcessed { error in
                    if let error { waiter.resume(throwing: error) } else { waiter.resume() }
                })
            }
        } onCancel: { self.close() }
    }

    @discardableResult func post(_ message: Message, thenClose: Bool = false) -> Bool {
        guard let data = try? Wire.line(message) else { close(); return false }
        lock.lock()
        queued += data.count
        let full = queued > 4 * Wire.lineLimit
        lock.unlock()
        if full { close(); return false }
        let timer = deadline(thenClose ? 1 : 8)
        let length = data.count
        connection.send(content: data, completion: .contentProcessed { [self] error in
            timer.cancel()
            lock.lock()
            queued -= length
            lock.unlock()
            if error != nil || thenClose { close() }
        })
        return true
    }

    private func fill(seconds: Int) async throws {
        guard !hasEnded else { throw closed }
        try Task.checkCancellation()
        let timer = deadline(seconds)
        defer { timer.cancel() }
        let result: (Data, Bool, Micros) = try await withTaskCancellationHandler {
            try await withCheckedThrowingContinuation { waiter in
                connection.receive(minimumIncompleteLength: 1, maximumLength: 64 * 1024) { data, _, done, error in
                    if let data, !data.isEmpty { waiter.resume(returning: (data, done, monotonicUs())) }
                    else if let error { waiter.resume(throwing: error) }
                    else { waiter.resume(throwing: self.closed) }
                }
            }
        } onCancel: { self.close() }
        buffer.append(result.0)
        hasEnded = result.1
        receivedAt = result.2
    }
    func read(_ count: Int, seconds: Int = 30) async throws -> Data {
        guard (0...Wire.lineLimit).contains(count) else { throw BandError("接收长度无效。") }
        while buffer.count < count { try await fill(seconds: seconds) }
        let bytes = Data(buffer.prefix(count))
        buffer.removeFirst(count)
        return bytes
    }
    func line(limit: Int = 128, seconds: Int = 8) async throws -> Data {
        var line = Data()
        while true {
            if buffer.isEmpty { try await fill(seconds: seconds) }
            let prefix = buffer.prefix { $0 != 10 }
            guard line.count + prefix.count <= limit else { throw BandError("接收数据超出限制。") }
            line.append(prefix)
            buffer.removeFirst(prefix.count)
            if !buffer.isEmpty {
                buffer.removeFirst()
                return line
            }
        }
    }
    func message(seconds: Int = 8) async throws -> (Message, Micros) {
        for _ in 0..<16 {
            let data = try await line(limit: Wire.lineLimit, seconds: seconds)
            if let message = try? JSONDecoder().decode(Message.self, from: data) { return (message, receivedAt) }
        }
        throw BandError("收到的房间消息无效。")
    }
}
