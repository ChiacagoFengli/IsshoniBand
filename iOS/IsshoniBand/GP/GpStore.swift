import Foundation

enum GpContainer {
    static let maxBytes: Int64 = 16 * 1024 * 1024
    static let maxUnpacked: Int64 = 24 * 1024 * 1024
    static func validate(_ url: URL) throws {
        let info = try url.resourceValues(forKeys: [.fileSizeKey, .isRegularFileKey])
        guard info.isRegularFile == true, let size = info.fileSize, (16...maxBytes).contains(Int64(size)) else {
            throw BandError("GP 文件不完整或超过 16 MB。")
        }
        let file = try FileHandle(forReadingFrom: url)
        defer { try? file.close() }
        let header = try file.read(upToCount: 32) ?? Data()
        let magic = String(decoding: header.prefix(4), as: UTF8.self)
        if magic == "BCFS" { return }
        if magic == "BCFZ" {
            let n = Int64(try header.little(UInt32.self, at: 4))
            guard (4...maxUnpacked).contains(n) else { throw BandError("GPX 内容过大或损坏。") }
            return
        }
        if header.starts(with: [0x50, 0x4b, 3, 4]) {
            let zip = try ZipInput(url)
            var total: Int64 = 0, found = false
            while let name = try zip.next() {
                let path = name.replacingOccurrences(of: "\\", with: "/")
                guard !path.hasPrefix("/"), !path.contains(":"), !path.split(separator: "/").contains("..") else {
                    throw BandError("谱包目录异常。")
                }
                let n = try zip.consume(limit: maxUnpacked - total) { _ in }
                if path == "Content/score.gpif" {
                    guard !found && n > 0 else { throw BandError("谱面内容重复或为空。") }
                    found = true
                }
                total += n
            }
            guard found else { throw BandError("谱包里没有找到 GP 乐谱。") }
            return
        }
        let signature = String(decoding: header.dropFirst().prefix(30), as: UTF8.self).uppercased()
        guard [3, 4, 5].contains(where: { signature.hasPrefix("FICHIER GUITAR PRO V\($0).") }) else {
            throw BandError("请选择 GP3、GP4、GP5、GPX 或 GP 乐谱。")
        }
    }
}
