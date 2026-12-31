import Foundation
import Network

/// One Control D DNS-over-HTTPS endpoint: the user's own resolver, or one of the free ones.
struct ControlDResolver: Equatable {
    static let personalHost = "dns.controld.com"
    static let freeHost = "freedns.controld.com"
    private static let freeNames: Set<String> = ["p0", "p1", "p2", "p3", "family", "uncensored"]

    let host: String
    let path: String

    var url: URL { URL(string: "https://\(host)/\(path)")! }

    /// Accepts what Control D shows: a resolver ID ("abcd1234"), a DoH link
    /// ("https://dns.controld.com/abcd1234/living-room"), a DoT name ("abcd1234-living-room.dns.controld.com")
    /// or a free filter ("p2", "x-hagezi-pro"). Nil for anything else.
    init?(_ raw: String) {
        var s = raw.trimmed
        for scheme in ["https://", "tls://", "quic://"] where s.lowercased().hasPrefix(scheme) {
            s = String(s.dropFirst(scheme.count))
            break
        }
        while s.hasSuffix("/") { s.removeLast() }
        guard !s.isEmpty else { return nil }
        let pieces = s.components(separatedBy: "/")
        let first = pieces[0].lowercased()
        if !first.contains(".") {
            // A bare ID, optionally with a client name.
            let free = Self.freeNames.contains(first) || first.hasPrefix("x-")
            self.init(host: free ? Self.freeHost : Self.personalHost, parts: free ? [first] + pieces.dropFirst() : pieces)
            return
        }
        for known in [Self.personalHost, Self.freeHost] {
            if first == known {
                self.init(host: known, parts: Array(pieces.dropFirst()))
                return
            }
            if first.hasSuffix("." + known), pieces.count == 1 {
                let label = String(s.dropLast(known.count + 1))
                // DoT joins the ID and the client name with a dash; free names contain dashes themselves.
                let parts = known == Self.personalHost
                    ? label.split(separator: "-", maxSplits: 1, omittingEmptySubsequences: false).map(String.init)
                    : [label.lowercased()]
                self.init(host: known, parts: parts)
                return
            }
        }
        return nil
    }

    private init?(host: String, parts: [String]) {
        let allowed = Set("abcdefghijklmnopqrstuvwxyzABCDEFGHIJKLMNOPQRSTUVWXYZ0123456789-")
        guard (1...2).contains(parts.count), parts.allSatisfy({ !$0.isEmpty && $0.allSatisfy(allowed.contains) }) else { return nil }
        self.host = host
        self.path = parts.joined(separator: "/")
    }

    /// Control D's published bootstrap addresses, so finding the resolver doesn't need the system DNS.
    static func bootstrap(_ host: String) -> [NWEndpoint] {
        let n = host == freeHost ? "11" : "22"
        return ["76.76.2.\(n)", "76.76.10.\(n)", "2606:1a40::\(n)", "2606:1a40:1::\(n)"].map {
            .hostPort(host: NWEndpoint.Host($0), port: 443)
        }
    }
}

enum ControlDError: LocalizedError {
    case invalid, noAnswer

    var errorDescription: String? {
        switch self {
        case .invalid: return "That isn't a Control D resolver ID or link"
        case .noAnswer: return "Control D didn't answer for this resolver. Check the ID and your connection."
        }
    }
}

/// Optional Control D DNS, for live TV only: channels, their previews and recordings, catch-up, and what the app
/// asks a channel itself. All of that goes through `LiveProxy`, which asks here where a name leads; torrents, films,
/// add-ons, artwork and downloads keep the device's own DNS. iOS has a DNS setting for apps too, but only one for
/// everything an app does (`PrivacyContext.default`; it takes no notice of one on another context).
enum ControlD {
    private static let key = "controld.resolver"

    /// Stays on this device (not synced).
    static var current: ControlDResolver? { Keychain.get(key).flatMap { ControlDResolver($0) } }

    /// "Play without Control D": off until the app starts again or it is turned back on in Settings.
    private(set) static var paused = false
    /// The resolver live TV uses right now.
    static var active: ControlDResolver? { paused ? nil : current }

    static func pause() { paused = true }
    static func resume() { paused = false }

    /// Checks the resolver answers before switching to it, so a typo can't cut the channels off.
    static func enable(_ raw: String) async throws {
        guard let resolver = ControlDResolver(raw) else { throw ControlDError.invalid }
        // Unknown IDs still resolve controld.com itself, so ask for another name.
        guard let found = await addresses(of: "example.com", from: resolver), !found.isEmpty else { throw ControlDError.noAnswer }
        Keychain.set(resolver.url.absoluteString, for: key)
        paused = false
    }

    static func disable() {
        Keychain.set(nil, for: key)
        paused = false
    }

    // MARK: Live TV

    /// For mpv's `http-proxy` when it plays live TV; "" when Control D is off.
    static var playerProxy: String { active == nil ? "" : LiveProxy.shared.url }

    /// For the app's own requests to a channel.
    static func cover(_ configuration: URLSessionConfiguration) {
        if active != nil { configuration.proxyConfigurations = [LiveProxy.shared.configuration] }
    }

    /// Where a connection of live TV may go, the best first. Empty when Control D blocks the name or can't be
    /// reached: there is no fallback to the device's DNS, which would go around the person's own rules.
    static func places(_ host: String, _ port: NWEndpoint.Port) async -> [NWEndpoint] {
        let name = host.lowercased()
        for known in [ControlDResolver.personalHost, ControlDResolver.freeHost] where name == known {
            return ControlDResolver.bootstrap(known)
        }
        guard let resolver = active, name != "localhost", !ControlDCheck.isAddress(name), !ControlDCheck.isHomeName(name) else {
            return [.hostPort(host: NWEndpoint.Host(host), port: port)]
        }
        return await Known.addresses(of: name, from: resolver).map { .hostPort(host: NWEndpoint.Host($0), port: port) }
    }

    /// Answers are kept for a minute, and for longer when Control D can't be asked again.
    private enum Known {
        private static let lock = NSLock()
        private static var all: [String: (at: Date, addresses: [String])] = [:]

        static func addresses(of name: String, from resolver: ControlDResolver) async -> [String] {
            let key = "\(resolver.url) \(name)"
            let known = lock.withLock { all[key] }
            if let known, (0..<60).contains(Date().timeIntervalSince(known.at)) { return known.addresses }
            guard let found = await ControlD.addresses(of: name, from: resolver) else { return known?.addresses ?? [] }
            // A blocked name gets 0.0.0.0, which would lead to this device.
            let usable = found.filter { !ControlDCheck.isNowhere($0) }
            lock.withLock {
                if all.count > 500 { all.removeAll() }
                all[key] = (Date(), usable)
            }
            return usable
        }
    }

    // MARK: Asking

    /// The addresses a resolver gives for a name, IPv4 first, over DNS-over-HTTPS (RFC 8484). Nil when it couldn't
    /// be reached; empty when the name has none.
    static func addresses(of host: String, from resolver: ControlDResolver) async -> [String]? {
        async let v4 = ask(host, 1, resolver)
        async let v6 = ask(host, 28, resolver)
        let (a, b) = await (v4, v6)
        let found = (a ?? []) + (b ?? [])
        return found.isEmpty && (a == nil || b == nil) ? nil : found
    }

    private static func ask(_ host: String, _ type: UInt8, _ resolver: ControlDResolver) async -> [String]? {
        var request = URLRequest(url: resolver.url, timeoutInterval: 6)
        request.httpMethod = "POST"
        request.setValue("application/dns-message", forHTTPHeaderField: "Content-Type")
        request.setValue("application/dns-message", forHTTPHeaderField: "Accept")
        request.httpBody = query(host, type: type)
        // Again when the open connection turns out to be dead.
        for _ in 0..<2 {
            if let (data, response) = try? await Line.session.data(for: request) {
                return (response as? HTTPURLResponse)?.statusCode == 200 ? ControlDCheck.addresses(in: data) : nil
            }
        }
        return nil
    }

    /// One open connection for all questions. It goes through `LiveProxy` too, which knows Control D's own
    /// addresses, so finding it doesn't need the device's DNS.
    private enum Line {
        private static let lock = NSLock()
        private static var open: (proxy: String, session: URLSession)?

        static var session: URLSession {
            let proxy = LiveProxy.shared.url
            return lock.withLock {
                if let open, open.proxy == proxy { return open.session }
                let configuration = URLSessionConfiguration.ephemeral
                configuration.proxyConfigurations = [LiveProxy.shared.configuration]
                open?.session.finishTasksAndInvalidate()
                let session = URLSession(configuration: configuration)
                open = (proxy, session)
                return session
            }
        }
    }

    /// A DNS question, with recursion desired: type 1 for IPv4 addresses, 28 for IPv6.
    static func query(_ name: String, type: UInt8 = 1) -> Data {
        var d = Data([0, 0, 1, 0, 0, 1, 0, 0, 0, 0, 0, 0])
        for label in name.split(separator: ".") {
            d.append(UInt8(truncatingIfNeeded: label.utf8.count))
            d.append(contentsOf: label.utf8)
        }
        d.append(contentsOf: [0, 0, type, 0, 1])
        return d
    }
}
