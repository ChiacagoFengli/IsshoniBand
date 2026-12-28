import Foundation

private let invalidZip = BandError("压缩包损坏、内容超出限制或包含不支持的条目。")
private let zipLimit: Int64 = 0xffff_ffff

extension Data {
    mutating func le<T: FixedWidthInteger>(_ number: T) {
        var value = number.littleEndian
        Swift.withUnsafeBytes(of: &value) { append(contentsOf: $0) }
    }
    func updatingCRC(_ value: UInt32) -> UInt32 {
        withUnsafeBytes { raw in ib_crc(value, raw.bindMemory(to: UInt8.self).baseAddress, UInt32(raw.count)) }
    }
    func little<T: FixedWidthInteger>(_ type: T.Type, at offset: Int = 0) throws -> T {
        guard offset >= 0, count >= offset + MemoryLayout<T>.size else { throw invalidZip }
        return withUnsafeBytes { T(littleEndian: $0.loadUnaligned(fromByteOffset: offset, as: T.self)) }
    }
}

// Only sequential entries are exposed. No archive-supplied path is ever written to disk.
// Java ZipOutputStream uses DEFLATE with a trailing descriptor, including at level 0.
final class ZipInput {
    private let file: FileHandle
    private var pending = Data()
    private var ended = false
    private var count = 0
    private var entry: Header?
    private struct Header {
        let method: UInt16
        let flags: UInt16
        let checksum: UInt32
        let packed: Int64
        let size: Int64
        let wide: Bool
        var trailing: Bool { flags & 8 != 0 }
    }
    init(_ url: URL) throws { file = try FileHandle(forReadingFrom: url) }
    deinit { try? file.close() }

    private func fill() throws {
        try Task.checkCancellation()
        guard let data = try file.read(upToCount: 65536), !data.isEmpty else { throw invalidZip }
        if pending.isEmpty { pending = data } else { pending.append(data) }
    }
    private func take(_ n: Int) throws -> Data {
        while pending.count < n { try fill() }
        defer { pending.removeFirst(n) }
        return Data(pending.prefix(n))
    }
    private func number<T: FixedWidthInteger>(_ type: T.Type) throws -> T {
        try take(MemoryLayout<T>.size).little(type)
    }

    func next() throws -> String? {
        guard entry == nil else { throw invalidZip }
        if ended { return nil }
        let magic = try number(UInt32.self)
        if magic == 0x02014b50 && count > 0 {
            try verifyDirectory()
            ended = true
            return nil
        }
        guard magic == 0x04034b50, count < 512 else { throw invalidZip }
        let bytes = try take(26)
        let flags = try bytes.little(UInt16.self, at: 2)
        let method = try bytes.little(UInt16.self, at: 4)
        let crc = try bytes.little(UInt32.self, at: 10)
        var packed = Int64(try bytes.little(UInt32.self, at: 14))
        var size = Int64(try bytes.little(UInt32.self, at: 18))
        let wide = packed == zipLimit || size == zipLimit
        let nameLength = Int(try bytes.little(UInt16.self, at: 22))
        let extraLength = Int(try bytes.little(UInt16.self, at: 24))
        guard flags & 0x2041 == 0, method == 0 || method == 8, method != 0 || flags & 8 == 0,
              (1...4096).contains(nameLength),
              let name = String(data: try take(nameLength), encoding: .utf8), !name.utf8.contains(0) else { throw invalidZip }
        let extra = try take(extraLength)
        if wide {
            var i = 0
            var found = false
            while i + 4 <= extra.count {
                let field = try extra.little(UInt16.self, at: i)
                let length = Int(try extra.little(UInt16.self, at: i + 2))
                let end = i + 4 + length
                guard end <= extra.count else { throw invalidZip }
                if field == 1 {
                    var p = i + 4
                    if size == zipLimit { size = try extra.little(Int64.self, at: p); p += 8 }
                    if packed == zipLimit { packed = try extra.little(Int64.self, at: p); p += 8 }
                    guard p <= end else { throw invalidZip }
                    found = true
                    break
                }
                i = end
            }
            guard found && packed >= 0 && size >= 0 else { throw invalidZip }
        }
        entry = Header(method: method, flags: flags, checksum: crc, packed: packed, size: size, wide: wide)
        count += 1
        localNames.append(name)
        return name
    }

    @discardableResult func consume(limit: Int64, write: (Data) throws -> Void) throws -> Int64 {
        guard let entry, limit >= 0, entry.trailing || entry.size <= limit else { throw invalidZip }
        var crc: UInt32 = 0
        var packed: Int64 = 0
        var size: Int64 = 0
        func emit(_ bytes: Data) throws {
            guard bytes.count <= limit - size else { throw invalidZip }
            if bytes.isEmpty { return }
            size += Int64(bytes.count)
            crc = bytes.updatingCRC(crc)
            try write(bytes)
        }
        if entry.method == 0 {
            guard entry.size == entry.packed else { throw invalidZip }
            while size < entry.size { try emit(take(Int(min(65536, entry.size - size)))) }
            packed = size
        } else {
            guard let decoder = ib_open_inflater() else { throw invalidZip }
            defer { ib_close_inflater(decoder) }
            var out = Data(count: 65536)
            while true {
                try Task.checkCancellation()
                if pending.isEmpty { try fill() }
                // A forged stream must not read into a following track or spin
                // on an arbitrary amount of input that emits no decoded data.
                let maximum = limit + limit / 8 + 1_048_576
                let allowed = entry.trailing ? maximum : min(entry.packed, maximum)
                guard packed < allowed else { throw invalidZip }
                var inputSize = UInt32(min(Int64(pending.count), allowed - packed))
                var outputSize = UInt32(out.count)
                let status = pending.withUnsafeBytes { input in
                    out.withUnsafeMutableBytes { output in
                        ib_inflate(decoder, input.bindMemory(to: UInt8.self).baseAddress, &inputSize,
                                   output.bindMemory(to: UInt8.self).baseAddress, &outputSize)
                    }
                }
                guard status >= 0 else { throw invalidZip }
                pending.removeFirst(Int(inputSize))
                packed += Int64(inputSize)
                try emit(out.prefix(Int(outputSize)))
                if status == 1 { break }
            }
        }
        if entry.trailing {
            let wide = entry.wide || packed >= zipLimit || size >= zipLimit
            var descriptor = Data()
            descriptor.le(crc)
            if wide { descriptor.le(packed); descriptor.le(size) }
            else { descriptor.le(UInt32(packed)); descriptor.le(UInt32(size)) }
            let actual = try take(descriptor.count)
            if actual != descriptor {
                // A CRC may itself equal the optional descriptor signature.
                guard try actual.little(UInt32.self, at: 0) == 0x08074b50,
                      try Data(actual.dropFirst(4)) + take(4) == descriptor else { throw invalidZip }
            }
        } else {
            guard crc == entry.checksum && packed == entry.packed && size == entry.size else { throw invalidZip }
        }
        self.entry = nil
        return size
    }

    private var localNames: [String] = []
    private func verifyDirectory() throws {
        var magic: UInt32 = 0x02014b50
        for expected in localNames {
            guard magic == 0x02014b50 else { throw invalidZip }
            let bytes = try take(42)
            let n = Int(try bytes.little(UInt16.self, at: 24))
            let extra = Int(try bytes.little(UInt16.self, at: 26))
            let comment = Int(try bytes.little(UInt16.self, at: 28))
            guard n <= 4096, try take(n) == Data(expected.utf8) else { throw invalidZip }
            _ = try take(extra + comment)
            magic = try number(UInt32.self)
        }
        if magic == 0x06064b50 {
            let size = try number(Int64.self)
            guard (44...65536).contains(size) else { throw invalidZip }
            _ = try take(Int(size))
            guard try number(UInt32.self) == 0x07064b50 else { throw invalidZip }
            _ = try take(16)
            magic = try number(UInt32.self)
        }
        guard magic == 0x06054b50 else { throw invalidZip }
        let end = try take(18)
        guard try end.little(UInt16.self, at: 6) == count else { throw invalidZip }
        _ = try take(Int(end.little(UInt16.self, at: 16)))
        guard pending.isEmpty, (try file.read(upToCount: 1))?.isEmpty != false else { throw invalidZip }
    }
}
