import Foundation
import Network

/// Says why something doesn't play while Control D is on: what the resolver answers for each address on
/// the way to the stream, compared with Control D's unfiltered resolver.
enum ControlDCheck {
    enum Finding: Equatable {
        case blocked(String)
        case redirected(String)
        case refused(String, Int)
        case homeName(String)
        case clean

        var text: String {
            switch self {
            case .blocked(let host): return "Your Control D profile blocks \(host). Add it there as a Bypass rule, or play without Control D."
            case .redirected(let host): return "Your Control D profile sends \(host) to an address that doesn't answer. Add it there as a Bypass rule, or play without Control D."
            case .refused(let host, let code): return "\(host) refused this device (error \(code))."
            case .homeName(let host): return "Control D doesn't know the home name \(host). Use the server's IP address, or play without Control D."
            case .clean: return "Control D doesn't block this address, so the problem is likely elsewhere."
            }
        }

        /// For the playback report, which names no addresses.
        var label: String {
            switch self {
            case .blocked: return "blocked"
            case .redirected: return "redirected, no answer"
            case .refused(_, let code): return "refused \(code)"
            case .homeName: return "home name"
            case .clean: return "not blocked"
            }
        }
    }

    /// Follows the address like the player does: redirects, then an HLS playlist to its first stream and
    /// segment. Nil when nothing can be said (no connection, not a web address).
    static func diagnose(_ url: URL, with resolver: ControlDResolver) async -> Finding? {
        var next = url
        var seen = Set<String>()
        for _ in 0..<8 {
            guard !Task.isCancelled, let scheme = next.scheme?.lowercased(), scheme == "http" || scheme == "https",
                  let host = next.host(percentEncoded: false)?.lowercased() else { return nil }
            let port = UInt16(exactly: next.port ?? (scheme == "https" ? 443 : 80)) ?? 443
            if !isAddress(host), seen.insert("\(host):\(port)").inserted {
                if isHomeName(host) { return .homeName(host) }
                async let mine = addresses(of: host, from: resolver)
                async let plain = addresses(of: host, from: unfiltered)
                guard let own = await mine else { return nil }
                let others = await plain ?? []
                let usable = own.filter { !isNowhere($0) }
                if usable.isEmpty {
                    // A name that doesn't exist for anyone isn't blocked.
                    return own.isEmpty && others.isEmpty ? nil : .blocked(host)
                }
                if Set(usable).isDisjoint(with: others), !others.isEmpty, !(await answers(usable, port)), await answers(others, port) {
                    return .redirected(host)
                }
            }
            switch await open(next) {
            case .moved(let to): next = to
            case .status(let code): return [401, 403, 451].contains(code) ? .refused(host, code) : .clean
            case .playing: return .clean
            case .failed: return nil
            }
        }
        return .clean
    }

    // MARK: Names

    private static let unfiltered = ControlDResolver("p0")!

    static func isAddress(_ host: String) -> Bool { IPv4Address(host) != nil || IPv6Address(host) != nil }

    static func isHomeName(_ host: String) -> Bool {
        !host.contains(".") ? host != "localhost" : [".local", ".lan", ".home", ".internal", ".localdomain", ".home.arpa"].contains { host.hasSuffix($0) }
    }

    /// Control D answers a blocked name with 0.0.0.0 and ::.
    static func isNowhere(_ address: String) -> Bool { address == "0.0.0.0" || address == "::" }

    /// Nil when the resolver couldn't be reached; empty when the name has no address.
    private static func addresses(of host: String, from resolver: ControlDResolver) async -> [String]? {
        async let v4 = ask(host, 1, resolver)
        async let v6 = ask(host, 28, resolver)
        let (a, b) = await (v4, v6)
        return a == nil && b == nil ? nil : (a ?? []) + (b ?? [])
    }

    private static func ask(_ host: String, _ type: UInt8, _ resolver: ControlDResolver) async -> [String]? {
        var request = URLRequest(url: resolver.url, timeoutInterval: 6)
        request.httpMethod = "POST"
        request.setValue("application/dns-message", forHTTPHeaderField: "Content-Type")
        request.setValue("application/dns-message", forHTTPHeaderField: "Accept")
        request.httpBody = ControlD.query(host, type: type)
        guard let (data, response) = try? await URLSession.shared.data(for: request),
              (response as? HTTPURLResponse)?.statusCode == 200 else { return nil }
        return addresses(in: data)
    }

    /// The A and AAAA records of a DNS answer. Nil when it can't be read.
    static func addresses(in data: Data) -> [String]? {
        let b = [UInt8](data)
        guard b.count >= 12, b[2] & 0x80 != 0 else { return nil }
        func word(_ i: Int) -> Int { Int(b[i]) << 8 | Int(b[i + 1]) }
        func skipName(_ start: Int) -> Int? {
            var i = start
            while i < b.count {
                if b[i] == 0 { return i + 1 }
                if b[i] & 0xC0 == 0xC0 { return i + 2 }
                i += Int(b[i]) + 1
            }
            return nil
        }
        var at = 12
        for _ in 0..<word(4) {
            guard let end = skipName(at) else { return nil }
            at = end + 4
        }
        var out: [String] = []
        for _ in 0..<word(6) {
            guard let end = skipName(at), end + 10 <= b.count else { return nil }
            let type = word(end), length = word(end + 8), from = end + 10
            guard from + length <= b.count else { return nil }
            let raw = Data(b[from..<(from + length)])
            if type == 1, let ip = IPv4Address(raw) { out.append("\(ip)") }
            if type == 28, let ip = IPv6Address(raw) { out.append("\(ip)") }
            at = from + length
        }
        return out
    }

    // MARK: Connections

    /// Whether any of the first addresses takes a connection.
    private static func answers(_ addresses: [String], _ port: UInt16) async -> Bool {
        await withTaskGroup(of: Bool.self) { group in
            for address in addresses.prefix(4) { group.addTask { await connects(address, port) } }
            for await ok in group where ok {
                group.cancelAll()
                return true
            }
            return false
        }
    }

    private static func connects(_ address: String, _ port: UInt16) async -> Bool {
        let options = NWProtocolTCP.Options()
        options.connectionTimeout = 5
        let connection = NWConnection(host: NWEndpoint.Host(address), port: NWEndpoint.Port(rawValue: port) ?? 443,
                                      using: NWParameters(tls: nil, tcp: options))
        defer { connection.cancel() }
        let states = AsyncStream<Bool> { stream in
            connection.stateUpdateHandler = { state in
                switch state {
                case .ready: stream.yield(true); stream.finish()
                case .waiting, .failed, .cancelled: stream.yield(false); stream.finish()
                default: break
                }
            }
            connection.start(queue: .global())
        }
        for await ok in states { return ok }
        return false
    }

    private enum Step { case moved(URL), status(Int), playing, failed }

    private static func open(_ url: URL) async -> Step {
        var request = URLRequest(url: url, timeoutInterval: 8)
        request.cachePolicy = .reloadIgnoringLocalCacheData
        guard let (bytes, response) = try? await URLSession.shared.bytes(for: request, delegate: StayPut()),
              let http = response as? HTTPURLResponse else { return .failed }
        defer { bytes.task.cancel() }
        if (300..<400).contains(http.statusCode) {
            guard let to = http.value(forHTTPHeaderField: "Location").flatMap({ URL(string: $0, relativeTo: url)?.absoluteURL }) else { return .failed }
            return .moved(to)
        }
        guard (200..<300).contains(http.statusCode) else { return .status(http.statusCode) }
        // An HLS playlist names further addresses, often on another host.
        var head: [UInt8] = []
        do {
            for try await byte in bytes {
                head.append(byte)
                if head.count == 7, String(decoding: head, as: UTF8.self) != "#EXTM3U" { return .playing }
                if head.count >= 64 * 1024 { break }
            }
        } catch { return .failed }
        return firstEntry(String(decoding: head, as: UTF8.self), relativeTo: url).map { .moved($0) } ?? .playing
    }

    static func firstEntry(_ playlist: String, relativeTo url: URL) -> URL? {
        for line in playlist.split(whereSeparator: \.isNewline) {
            let entry = line.trimmingCharacters(in: .whitespaces)
            if !entry.isEmpty, !entry.hasPrefix("#") { return URL(string: entry, relativeTo: url)?.absoluteURL }
        }
        return nil
    }

    private final class StayPut: NSObject, URLSessionTaskDelegate {
        func urlSession(_ session: URLSession, task: URLSessionTask, willPerformHTTPRedirection response: HTTPURLResponse,
                        newRequest request: URLRequest, completionHandler: @escaping (URLRequest?) -> Void) {
            completionHandler(nil)
        }
    }
}
