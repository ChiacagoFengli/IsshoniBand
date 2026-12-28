import Foundation

final class RenderBuffer: @unchecked Sendable {
    let ref: OpaquePointer
    init() {
        guard let mixer = ib_create() else { preconditionFailure("无法分配音频缓冲") }
        ref = mixer
    }
    deinit { ib_destroy(ref) }
}

final class BufferFeeder: @unchecked Sendable {
    private let queue = DispatchQueue(label: "band.decode", qos: .userInitiated)
    private let buffer: RenderBuffer
    private var primary: PCMStream?
    private var entry: PCMStream?
    private var failedToken: Int64?
    private let gate = NSLock()
    private var working = false

    init(_ buffer: RenderBuffer) { self.buffer = buffer }

    func reset() {
        queue.async { [self] in
            primary = nil
            entry = nil
            failedToken = nil
        }
    }

    func preload(_ source: MediaSource, fileUs: Micros, loopUs: Micros?, error: @escaping (String) -> Void) {
        guard source.audio != nil else { return }
        gate.lock()
        guard !working else { gate.unlock(); return }
        working = true
        gate.unlock()
        queue.async { [self] in
            defer { gate.lock(); working = false; gate.unlock() }
            if failedToken == source.token { return }
            do {
                if primary?.source.token != source.token { primary = PCMStream(source); entry = nil }
                if let primary { try fill(primary, fileUs, count: 9) }
                if let loopUs {
                    if entry == nil { entry = PCMStream(source) }
                    if let entry { try fill(entry, loopUs, count: 4) }
                }
            } catch let issue {
                failedToken = source.token
                error((issue as? BandError)?.message ?? "音频解码失败，请更换本地分轨。")
            }
        }
    }

    private func fill(_ stream: PCMStream, _ at: Micros, count: Int) throws {
        let start = max(0, at) / 500_000
        let id = stream.source.token
        for page in start..<(start + Int64(count)) {
            if page * 500_000 >= stream.source.duration || ib_has(buffer.ref, id, page) { continue }
            let pcm = try stream.read(block: page)
            _ = pcm.withUnsafeBufferPointer { samples in ib_store(buffer.ref, id, page, samples.baseAddress) }
        }
    }
}
