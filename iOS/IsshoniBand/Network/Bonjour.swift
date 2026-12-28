import Foundation
import Combine
import Darwin

struct Nearby: Equatable, Identifiable {
    let id: String
    let name: String
    let owner: String
    let endpoint: Endpoint
    let version: String
    let compatible: Bool
    var code: String { String(id.dropFirst("isshoni-".count).prefix(4)).uppercased() }
}

private func numericHost(_ address: UnsafePointer<sockaddr>) -> String? {
    var host = [CChar](repeating: 0, count: Int(NI_MAXHOST))
    guard getnameinfo(address, socklen_t(address.pointee.sa_len), &host, socklen_t(host.count), nil, 0, NI_NUMERICHOST) == 0
    else { return nil }
    return String(cString: host)
}

enum LocalAddress {
    static func wifi() -> String? {
        var head: UnsafeMutablePointer<ifaddrs>?
        guard getifaddrs(&head) == 0, let head else { return nil }
        defer { freeifaddrs(head) }
        var candidate: String?
        var next: UnsafeMutablePointer<ifaddrs>? = head
        while let entry = next?.pointee {
            next = entry.ifa_next
            guard let address = entry.ifa_addr, address.pointee.sa_family == UInt8(AF_INET),
                  let ip = numericHost(address), Endpoint.local(ip) else { continue }
            let name = String(cString: entry.ifa_name)
            if name == "en0" { return ip }
            if name.hasPrefix("en") || name.hasPrefix("bridge") { candidate = ip }
        }
        return candidate
    }
}

// Foundation schedules Bonjour delegate calls on the run loop that starts discovery.
// The room and the transfer desk have distinct instances and different service types.
@MainActor final class Bonjour: NSObject, ObservableObject {
    @Published private(set) var nearby: [Nearby] = []
    @Published private(set) var issue: String?
    private var browser: NetServiceBrowser?
    private var publication: NetService?
    private var resolving: [String: NetService] = [:]
    private let permission = "请连接同一 Wi-Fi，在系统设置中允许「本地网络」后重试。"

    func advertise(type: String, id: String, label: String, owner: String = "", port: Int) {
        unpublish()
        issue = nil
        let service = NetService(domain: "local.", type: type, name: id, port: Int32(port))
        let fields = ["label": label.label(), "owner": owner.label(), "app": Wire.app, "ver": String(Wire.version)]
        let values = fields.filter { !$0.value.isEmpty }.mapValues { Data($0.utf8) }
        service.setTXTRecord(NetService.data(fromTXTRecord: values))
        service.delegate = self
        publication = service
        service.publish(options: .noAutoRename)
    }

    func search(_ type: String) {
        stopSearch()
        issue = nil
        let scan = NetServiceBrowser()
        browser = scan
        scan.delegate = self
        scan.searchForServices(ofType: type, inDomain: "local.")
    }
    func stopSearch() {
        browser?.delegate = nil
        browser?.stop()
        browser = nil
        for service in resolving.values { service.delegate = nil; service.stop() }
        resolving.removeAll()
        nearby.removeAll()
    }
    func unpublish() {
        publication?.delegate = nil
        publication?.stop()
        publication = nil
    }
    func stop() { stopSearch(); unpublish() }
}

extension Bonjour: @preconcurrency NetServiceBrowserDelegate, @preconcurrency NetServiceDelegate {
    func netServiceBrowser(_ browser: NetServiceBrowser, didFind service: NetService, moreComing: Bool) {
        guard self.browser === browser, service.name != publication?.name,
              service.name.hasPrefix("isshoni-"), resolving.count < 100 else { return }
        resolving[service.name]?.delegate = nil
        resolving[service.name]?.stop()
        resolving[service.name] = service
        service.delegate = self
        service.resolve(withTimeout: 5)
    }
    func netServiceBrowser(_ browser: NetServiceBrowser, didRemove service: NetService, moreComing: Bool) {
        guard self.browser === browser else { return }
        if let old = resolving.removeValue(forKey: service.name) { old.delegate = nil; old.stop() }
        nearby.removeAll { $0.id == service.name }
    }
    func netServiceBrowser(_ browser: NetServiceBrowser, didNotSearch errorDict: [String: NSNumber]) {
        if self.browser === browser { issue = permission }
    }
    func netService(_ sender: NetService, didNotPublish errorDict: [String: NSNumber]) {
        if publication === sender { issue = permission }
    }
    private func release(_ sender: NetService) {
        guard resolving[sender.name] === sender else { return }
        sender.delegate = nil
        sender.stop()
        resolving[sender.name] = nil
    }
    func netService(_ sender: NetService, didNotResolve errorDict: [String: NSNumber]) {
        release(sender)
    }
    func netServiceDidResolveAddress(_ sender: NetService) {
        guard resolving[sender.name] === sender else { return }
        defer { release(sender) }
        let candidates: [Endpoint] = (sender.addresses ?? []).compactMap { raw in
            raw.withUnsafeBytes { buffer -> Endpoint? in
                guard buffer.count >= MemoryLayout<sockaddr>.size, let address = buffer.baseAddress,
                      let ip = numericHost(address.assumingMemoryBound(to: sockaddr.self)) else { return nil }
                return Endpoint(ip, sender.port)
            }
        }
        guard let endpoint = candidates.first(where: { !$0.host.contains(":") }) ?? candidates.first else { return }
        let fields = sender.txtRecordData().map { NetService.dictionary(fromTXTRecord: $0) } ?? [:]
        func text(_ key: String) -> String { String(decoding: fields[key] ?? Data(), as: UTF8.self).label() }
        let label = text("label")
        let peer = Nearby(id: sender.name, name: label.isEmpty ? "未命名" : label, owner: text("owner"),
                          endpoint: endpoint, version: text("app"), compatible: Wire.compatible(Int(text("ver")), text("app")))
        nearby.removeAll { $0.id == sender.name }
        nearby.append(peer)
        nearby.sort { $0.name.localizedStandardCompare($1.name) == .orderedAscending }
    }
}
