import Foundation
import Network
import UIKit

/// A small HTTP proxy on 127.0.0.1 that opens the connections of live TV with Control D's DNS. What doesn't
/// go through it (torrents, films, add-ons, downloads) keeps the device's own DNS, also while a channel plays.
/// HTTPS stays encrypted end to end (CONNECT). A random password keeps other apps on the device from using it.
final class LiveProxy: @unchecked Sendable {
    static let shared = LiveProxy()

    private static let user = "sf"
    private let password = UUID().uuidString.replacingOccurrences(of: "-", with: "").lowercased()
    private let queue = DispatchQueue(label: "streamforge.live-proxy", qos: .userInitiated)
    private let state = NSCondition()
    private var listener: NWListener?
    /// The one before it, until its port is free again.
    private var closing: NWListener?
    /// Where it answers now.
    private var ready: NWEndpoint.Port?
    /// Kept when it has to open again: a player that is running knows this one.
    private var usual: NWEndpoint.Port?

    private init() {
        NotificationCenter.default.addObserver(forName: UIApplication.willEnterForegroundNotification, object: nil, queue: nil) { [weak self] _ in
            self?.reopen()
        }
    }

    /// For mpv's `http-proxy`.
    var url: String { "http://\(Self.user):\(password)@127.0.0.1:\(port().rawValue)" }

    /// For the app's own requests.
    var configuration: ProxyConfiguration {
        var proxy = ProxyConfiguration(httpCONNECTProxy: .hostPort(host: .ipv4(.loopback), port: port()))
        proxy.applyCredential(username: Self.user, password: password)
        return proxy
    }

    /// Opens the proxy when it isn't open yet, which takes a moment. If it can't be, this is a port where nothing
    /// answers: the channel fails then, rather than going around the person's own rules.
    private func port() -> NWEndpoint.Port {
        state.lock()
        defer { state.unlock() }
        for _ in 0..<2 {
            if listener == nil, closing == nil { listen() }
            let limit = Date().addingTimeInterval(2)
            while ready == nil, listener != nil || closing != nil, state.wait(until: limit) {}
            if let ready { return ready }
        }
        return 9
    }

    private func listen() {
        let tcp = NWProtocolTCP.Options()
        tcp.noDelay = true
        let parameters = NWParameters(tls: nil, tcp: tcp)
        parameters.requiredLocalEndpoint = .hostPort(host: .ipv4(.loopback), port: usual ?? .any)
        // Connections that came in on this port before may still be open.
        parameters.allowLocalEndpointReuse = true
        guard let next = try? NWListener(using: parameters) else { return usual = nil }
        next.stateUpdateHandler = { [weak self, weak next] in
            if let self, let next { self.changed(next, $0) }
        }
        let authorization = "Basic " + Data("\(Self.user):\(password)".utf8).base64EncodedString()
        next.newConnectionHandler = { [queue] in LiveTunnel($0, authorization, queue).start() }
        next.start(queue: queue)
        listener = next
    }

    private func changed(_ which: NWListener, _ new: NWListener.State) {
        state.lock()
        defer { state.unlock() }
        if which === closing {
            guard case .cancelled = new else { return }
            closing = nil
            listen()
            return state.broadcast()
        }
        guard which === listener else { return }
        switch new {
        case .ready:
            ready = which.port
            usual = which.port
        case .waiting, .failed, .cancelled:
            // Taken by something else: any other will do.
            if ready == nil { usual = nil }
            ready = nil
            listener = nil
            which.cancel()
        default: return
        }
        state.broadcast()
    }

    /// iOS takes the listening socket away from an app that sleeps, and doesn't always say so. Connections that
    /// are open stay, and so does the port: a channel that plays on in the background asks for it again.
    private func reopen() {
        state.lock()
        defer { state.unlock() }
        guard let old = listener, closing == nil else { return }
        closing = old
        listener = nil
        ready = nil
        old.cancel()
    }
}

/// One connection to the proxy and where it leads. Everything happens on the proxy's queue.
final class LiveTunnel: @unchecked Sendable {
    private let client: NWConnection
    private let authorization: String
    private let queue: DispatchQueue
    private var remote: NWConnection?
    /// Where `remote` leads.
    private var target = ""
    /// Read from the client and not used yet.
    private var pending = Data()
    private var closed = false

    init(_ client: NWConnection, _ authorization: String, _ queue: DispatchQueue) {
        self.client = client
        self.authorization = authorization
        self.queue = queue
    }

    func start() {
        client.start(queue: queue)
        readRequest()
    }

    private func close() {
        guard !closed else { return }
        closed = true
        remote?.stateUpdateHandler = nil
        remote?.cancel()
        client.cancel()
    }

    // MARK: Requests

    private func readRequest() {
        if let end = pending.range(of: Data("\r\n\r\n".utf8)) {
            let head = String(data: pending[..<end.lowerBound], encoding: .isoLatin1) ?? ""
            pending = Data(pending[end.upperBound...])
            return answer(head)
        }
        guard pending.count < 64 * 1024 else { return close() }
        client.receive(minimumIncompleteLength: 1, maximumLength: 64 * 1024) { [self] data, _, _, _ in
            guard !closed else { return }
            // The player closed it, or it broke.
            guard let data, !data.isEmpty else { return close() }
            pending.append(data)
            readRequest()
        }
    }

    private func answer(_ head: String) {
        let lines = head.components(separatedBy: "\r\n")
        let request = lines[0].components(separatedBy: " ")
        guard request.count == 3 else { return close() }
        let headers = lines.dropFirst().filter { !$0.isEmpty }
        func value(_ name: String) -> String? {
            headers.first { $0.lowercased().hasPrefix(name + ":") }?.dropFirst(name.count + 1).trimmingCharacters(in: .whitespaces)
        }
        guard value("proxy-authorization") == authorization else {
            // Players name the password only when they are asked for it.
            return send("HTTP/1.1 407 Proxy Authentication Required\r\nProxy-Authenticate: Basic realm=\"StreamForge\"\r\nContent-Length: 0\r\n\r\n") {
                self.readRequest()
            }
        }
        if request[0].uppercased() == "CONNECT" {
            guard remote == nil else { return close() }
            return connect(request[1], 443) { [self] in
                send("HTTP/1.1 200 Connection established\r\n\r\n") {
                    self.pump(self.remote, self.client)
                    self.forward()
                }
            }
        }
        guard let (authority, path) = Self.split(request[1]) else { return close() }
        let kept = headers.filter { !$0.lowercased().hasPrefix("proxy-") }
        let message = Data((["\(request[0]) \(path) \(request[2])"] + kept).joined(separator: "\r\n").appending("\r\n\r\n").data(using: .isoLatin1) ?? Data())
        let hasBody = value("transfer-encoding") != nil || (value("content-length").flatMap { Int($0) } ?? 0) > 0
        let pass = { [self] in
            remote?.send(content: message, completion: .contentProcessed { [self] failed in
                guard !closed else { return }
                if failed != nil { return close() }
                if hasBody { forward() } else { readRequest() }
            })
        }
        if remote == nil {
            connect(authority, 80) { [self] in
                pump(remote, client)
                pass()
            }
        } else if authority == target {
            pass()
        } else {
            close()
        }
    }

    /// "http://user@host:1/a b|c" gives "host:1" and "/a b|c". Not with URL, which refuses addresses that players take.
    static func split(_ address: String) -> (authority: String, path: String)? {
        guard let scheme = address.range(of: "://"), address[..<scheme.lowerBound].lowercased() == "http" else { return nil }
        let rest = address[scheme.upperBound...]
        let end = rest.firstIndex { "/?#".contains($0) } ?? rest.endIndex
        let authority = rest[..<end].components(separatedBy: "@").last ?? ""
        let path = String(rest[end...])
        return authority.isEmpty ? nil : (authority, path.hasPrefix("/") ? path : "/" + path)
    }

    /// "host:1", "[::1]:1", or without a port.
    static func endpoint(_ authority: String, _ usual: UInt16) -> (host: String, port: UInt16)? {
        var host = authority, port = usual
        if let colon = authority.lastIndex(of: ":"), !authority[colon...].contains("]") {
            guard let number = UInt16(authority[authority.index(after: colon)...]) else { return nil }
            host = String(authority[..<colon])
            port = number
        }
        host = host.trimmingCharacters(in: CharacterSet(charactersIn: "[]"))
        return host.isEmpty || port == 0 ? nil : (host, port)
    }

    // MARK: Connections

    private func connect(_ authority: String, _ usual: UInt16, then: @escaping () -> Void) {
        guard let (host, number) = Self.endpoint(authority, usual), let port = NWEndpoint.Port(rawValue: number) else { return close() }
        target = authority
        Task {
            let places = await ControlD.places(host, port)
            queue.async { self.open(places[...], then) }
        }
    }

    /// Tries one after the other. When none answers, to the player this looks like a connection of its own that
    /// failed, and it does what it does then.
    private func open(_ places: ArraySlice<NWEndpoint>, _ then: @escaping () -> Void) {
        guard !closed else { return }
        guard let place = places.first else { return close() }
        let tcp = NWProtocolTCP.Options()
        tcp.noDelay = true
        tcp.connectionTimeout = 10
        let next = NWConnection(to: place, using: NWParameters(tls: nil, tcp: tcp))
        remote = next
        next.stateUpdateHandler = { [self] state in
            switch state {
            case .ready:
                next.stateUpdateHandler = nil
                then()
            case .waiting, .failed:
                next.stateUpdateHandler = nil
                next.cancel()
                open(places.dropFirst(), then)
            default: break
            }
        }
        next.start(queue: queue)
    }

    private func send(_ text: String, then: @escaping () -> Void) {
        client.send(content: Data(text.utf8), completion: .contentProcessed { [self] failed in
            guard !closed else { return }
            if failed == nil { then() } else { close() }
        })
    }

    /// Everything else the client sends, unread.
    private func forward() {
        guard !pending.isEmpty else { return pump(client, remote) }
        let first = pending
        pending = Data()
        remote?.send(content: first, completion: .contentProcessed { [self] failed in
            guard !closed else { return }
            if failed == nil { pump(client, remote) } else { close() }
        })
    }

    private func pump(_ from: NWConnection?, _ to: NWConnection?) {
        guard let from, let to else { return close() }
        from.receive(minimumIncompleteLength: 1, maximumLength: 256 * 1024) { [self] data, _, _, _ in
            guard !closed else { return }
            guard let data, !data.isEmpty else { return close() }
            to.send(content: data, completion: .contentProcessed { [self] failed in
                guard !closed else { return }
                if failed == nil { pump(from, to) } else { close() }
            })
        }
    }
}
