import Foundation

// Stored entries are supported by both Java ZipInputStream and Files. Patch the
// CRC in a seekable header, avoiding a second read of large video tracks.
final class ZipOutput {
    private let file: FileHandle
    private var central = Data()
    private var offset: Int64 = 0
    private var count: UInt16 = 0
    private let limit: Int64 = 0xffff_ffff
    private let invalid = BandError("曲目包写入失败，分轨内容有变化。")
    init(_ url: URL) throws {
        try Data().write(to: url, options: .withoutOverwriting)
        file = try FileHandle(forWritingTo: url)
    }
    deinit { try? file.close() }

    func entry(_ name: String, size: Int64, body: (_ write: (Data) throws -> Void) throws -> Void) throws {
        guard name == (count == 0 ? "isshoni.json" : "media/\(count-1)"), (0...8_589_934_592).contains(size) else {
            throw invalid
        }
        let base = offset
        let length = UInt32(min(size, limit))
        let nameData = Data(name.utf8)
        func extra(_ directory: Bool) -> Data {
            var values = Data()
            if size >= limit { values.le(size); values.le(size) }
            if directory && base >= limit { values.le(base) }
            if values.isEmpty { return Data() }
            var result = Data()
            result.le(UInt16(1))
            result.le(UInt16(values.count))
            result.append(values)
            return result
        }
        func header(_ directory: Bool, _ crc: UInt32) -> Data {
            let extensionFields = extra(directory)
            var h = Data()
            h.le(UInt32(directory ? 0x02014b50 : 0x04034b50))
            if directory { h.le(UInt16(45)) }
            h.le(UInt16(extensionFields.isEmpty ? 20 : 45))
            h.le(UInt16(0x800))
            h.le(UInt16(0))
            h.le(UInt16(0))
            h.le(UInt16(0x21))
            h.le(crc)
            h.le(length)
            h.le(length)
            h.le(UInt16(nameData.count))
            h.le(UInt16(extensionFields.count))
            if directory {
                h.le(UInt16(0))
                h.le(UInt16(0))
                h.le(UInt16(0))
                h.le(UInt32(0))
                h.le(UInt32(min(base, limit)))
            }
            h.append(nameData)
            h.append(extensionFields)
            return h
        }
        let h = header(false, 0)
        try file.write(contentsOf: h)
        var n: Int64 = 0
        var crc: UInt32 = 0
        try body { data in
            try Task.checkCancellation()
            guard data.count <= size - n, data.count <= 1_048_576 else { throw self.invalid }
            crc = data.updatingCRC(crc)
            try self.file.write(contentsOf: data)
            n += Int64(data.count)
        }
        guard size == n else { throw invalid }
        offset += Int64(h.count) + n
        try file.seek(toOffset: UInt64(base + 14))
        var field = Data()
        field.le(crc)
        try file.write(contentsOf: field)
        try file.seek(toOffset: UInt64(offset))
        central.append(header(true, crc))
        count += 1
    }
    func finish() throws {
        try file.write(contentsOf: central)
        var end = Data()
        if offset >= limit {
            end.le(UInt32(0x06064b50))
            end.le(UInt64(44))
            end.le(UInt16(45))
            end.le(UInt16(45))
            end.le(UInt64(0))
            end.le(UInt64(count))
            end.le(UInt64(count))
            end.le(UInt64(central.count))
            end.le(offset)
            end.le(UInt32(0x07064b50))
            end.le(UInt32(0))
            end.le(offset + Int64(central.count))
            end.le(UInt32(1))
        }
        end.le(UInt32(0x06054b50))
        end.le(UInt32(0))
        end.le(count)
        end.le(count)
        end.le(UInt32(central.count))
        end.le(UInt32(min(offset, limit)))
        end.le(UInt16(0))
        try file.write(contentsOf: end)
        try file.synchronize()
        try file.close()
    }
}
