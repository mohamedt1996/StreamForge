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
    var bootstrap: [NWEndpoint] {
        let n = host == Self.freeHost ? "11" : "22"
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

/// Optional Control D DNS for the app's own traffic. The default privacy context covers URLSession and
/// getaddrinfo, which libmpv uses, so the video player follows it too. A DNS profile or VPN set up for
/// the whole device takes precedence (Apple's rule).
enum ControlD {
    private static let key = "controld.resolver"

    /// Stays on this device (not synced).
    static var current: ControlDResolver? { Keychain.get(key).flatMap { ControlDResolver($0) } }

    /// "Play without Control D": off until the app starts again or it is turned back on in Settings.
    private(set) static var paused = false
    /// The resolver the app uses right now.
    static var active: ControlDResolver? { paused ? nil : current }

    static func pause() async {
        paused = true
        apply(nil)
        await HTTPClient.shared.flushConnections()
    }

    static func resume() async {
        paused = false
        apply(current)
        await HTTPClient.shared.flushConnections()
    }

    /// Call before anything goes online.
    static func applySaved() {
        if let resolver = current { apply(resolver) }
    }

    /// Checks the resolver answers before switching to it, so a typo can't cut the app off.
    static func enable(_ raw: String) async throws {
        guard let resolver = ControlDResolver(raw) else { throw ControlDError.invalid }
        guard await answers(resolver) else { throw ControlDError.noAnswer }
        Keychain.set(resolver.url.absoluteString, for: key)
        paused = false
        apply(resolver)
        await HTTPClient.shared.flushConnections()
    }

    static func disable() async {
        Keychain.set(nil, for: key)
        paused = false
        apply(nil)
        await HTTPClient.shared.flushConnections()
    }

    private static func apply(_ resolver: ControlDResolver?) {
        let context = NWParameters.PrivacyContext.default
        if let resolver {
            context.requireEncryptedNameResolution(true, fallbackResolver: .https(resolver.url, serverAddresses: resolver.bootstrap))
        } else {
            context.requireEncryptedNameResolution(false, fallbackResolver: nil)
        }
        context.flushCache()
    }

    /// Asks the resolver for a name directly over DNS-over-HTTPS (RFC 8484). Unknown IDs still resolve
    /// controld.com itself, so it asks for another one.
    private static func answers(_ resolver: ControlDResolver) async -> Bool {
        var request = URLRequest(url: resolver.url, timeoutInterval: 10)
        request.httpMethod = "POST"
        request.setValue("application/dns-message", forHTTPHeaderField: "Content-Type")
        request.setValue("application/dns-message", forHTTPHeaderField: "Accept")
        request.httpBody = query("example.com")
        guard let (data, response) = try? await URLSession.shared.data(for: request),
              (response as? HTTPURLResponse)?.statusCode == 200 else { return false }
        return isAnswer(data)
    }

    /// A DNS question, with recursion desired: type 1 for IPv4 addresses, 28 for IPv6.
    static func query(_ name: String, type: UInt8 = 1) -> Data {
        var d = Data([0, 0, 1, 0, 0, 1, 0, 0, 0, 0, 0, 0])
        for label in name.split(separator: ".") {
            d.append(UInt8(label.utf8.count))
            d.append(contentsOf: label.utf8)
        }
        d.append(contentsOf: [0, 0, type, 0, 1])
        return d
    }

    /// True for a DNS response without an error code that carries at least one answer.
    static func isAnswer(_ data: Data) -> Bool {
        let b = [UInt8](data.prefix(12))
        return b.count == 12 && b[2] & 0x80 != 0 && b[3] & 0x0F == 0 && (b[6] != 0 || b[7] != 0)
    }
}
