import XCTest
import Network
import UIKit
@testable import StreamForge

/// The way live TV goes online when Control D is on.
final class LiveProxyTests: XCTestCase {
    func testAddressesOfPlayers() {
        func parts(_ address: String) -> [String]? { LiveTunnel.split(address).map { [$0.authority, $0.path] } }
        XCTAssertEqual(parts("http://tv.example:8080/live/a b|c.ts?x=http://y/z"), ["tv.example:8080", "/live/a b|c.ts?x=http://y/z"])
        XCTAssertEqual(parts("HTTP://user:p@ss@tv.example/1"), ["tv.example", "/1"])
        XCTAssertEqual(parts("http://tv.example"), ["tv.example", "/"])
        XCTAssertEqual(parts("http://tv.example?token=1"), ["tv.example", "/?token=1"])
        for bad in ["https://tv.example/", "/live/1.ts", "http:///x", ""] { XCTAssertNil(parts(bad), bad) }

        func end(_ authority: String) -> [String]? { LiveTunnel.endpoint(authority, 443).map { [$0.host, String($0.port)] } }
        XCTAssertEqual(end("tv.example:8443"), ["tv.example", "8443"])
        XCTAssertEqual(end("tv.example"), ["tv.example", "443"])
        XCTAssertEqual(end("[2001:db8::1]:8080"), ["2001:db8::1", "8080"])
        XCTAssertEqual(end("[2001:db8::1]"), ["2001:db8::1", "443"])
        for bad in ["tv.example:", "tv.example:99999", "tv.example:0", ":80", ""] { XCTAssertNil(end(bad), bad) }
    }

    /// The player's requests arrive as if it had asked the server itself, several on one connection.
    func testPlayerRequests() async throws {
        let server = try await Site()
        let proxy = try XCTUnwrap(URL(string: LiveProxy.shared.url))
        let line = try Line(UInt16(XCTUnwrap(proxy.port)))
        let pass = "Proxy-Authorization: Basic " + Data("\(proxy.user!):\(proxy.password!)".utf8).base64EncodedString()

        let refused = try await line.ask("GET http://127.0.0.1:\(server.port)/a HTTP/1.1\r\nHost: x\r\n\r\n")
        XCTAssertTrue(refused.hasPrefix("HTTP/1.1 407"), refused)
        XCTAssertEqual(server.requests, [], "Nothing goes out without the password")

        for path in ["/a?b=1", "/c"] {
            let answer = try await line.ask("GET http://127.0.0.1:\(server.port)\(path) HTTP/1.1\r\nHost: x\r\n\(pass)\r\nX-A: 1\r\n\r\n")
            XCTAssertTrue(answer.hasSuffix("seen \(path)"), answer)
        }
        XCTAssertEqual(server.requests, ["GET /a?b=1 HTTP/1.1\r\nHost: x\r\nX-A: 1", "GET /c HTTP/1.1\r\nHost: x\r\nX-A: 1"])
        XCTAssertEqual(server.visits, 1)

        let tunnel = try Line(UInt16(XCTUnwrap(proxy.port)))
        let open = try await tunnel.ask("CONNECT 127.0.0.1:\(server.port) HTTP/1.1\r\n\(pass)\r\n\r\n")
        XCTAssertTrue(open.hasPrefix("HTTP/1.1 200"), open)
        let through = try await tunnel.ask("GET /d HTTP/1.1\r\n\r\n")
        XCTAssertTrue(through.hasSuffix("seen /d"), through)

        // A server that isn't there looks like a connection that failed, not like an answer.
        let nobody = try Line(UInt16(XCTUnwrap(proxy.port)))
        let nothing = try await nobody.ask("GET http://127.0.0.1:9/ HTTP/1.1\r\n\(pass)\r\n\r\n")
        XCTAssertEqual(nothing, "")
    }

    /// The app comes back while a channel plays on: the player's connection stays, and it finds the proxy where it was.
    func testComingBackKeepsTheChannel() async throws {
        let server = try await Site()
        let before = LiveProxy.shared.url
        XCTAssertTrue(before.hasPrefix("http://sf:") && !before.hasSuffix(":9"), before)
        let proxy = try XCTUnwrap(URL(string: before))
        let pass = "Proxy-Authorization: Basic " + Data("\(proxy.user!):\(proxy.password!)".utf8).base64EncodedString()
        let playing = try Line(UInt16(XCTUnwrap(proxy.port)))
        _ = try await playing.ask("CONNECT 127.0.0.1:\(server.port) HTTP/1.1\r\n\(pass)\r\n\r\n")
        for round in 1...3 {
            NotificationCenter.default.post(name: UIApplication.willEnterForegroundNotification, object: nil)
            XCTAssertEqual(LiveProxy.shared.url, before)
            let old = try await playing.ask("GET /\(round) HTTP/1.1\r\n\r\n")
            XCTAssertTrue(old.hasSuffix("seen /\(round)"), old)
            let new = try await Line(UInt16(XCTUnwrap(proxy.port))).ask("GET http://127.0.0.1:\(server.port)/new HTTP/1.1\r\n\(pass)\r\n\r\n")
            XCTAssertTrue(new.hasSuffix("seen /new"), new)
        }
    }

    /// Without Control D, or for anything that isn't a channel, nothing goes this way.
    func testOffMeansOut() {
        XCTAssertNil(ControlD.active)
        XCTAssertEqual(ControlD.playerProxy, "")
        let config = URLSessionConfiguration.ephemeral
        ControlD.cover(config)
        XCTAssertTrue(config.proxyConfigurations.isEmpty)
    }

    // MARK: Helpers

    /// Answers every request with its path.
    private final class Site: @unchecked Sendable {
        private let listener: NWListener
        private let lock = NSLock()
        private var seen: [String] = []
        private var count = 0
        var requests: [String] { lock.withLock { seen } }
        var visits: Int { lock.withLock { count } }
        var port: UInt16 { listener.port?.rawValue ?? 0 }

        init() async throws {
            let parameters = NWParameters.tcp
            parameters.requiredLocalEndpoint = .hostPort(host: .ipv4(.loopback), port: .any)
            listener = try NWListener(using: parameters)
            listener.newConnectionHandler = { [weak self] connection in
                self?.lock.withLock { self?.count += 1 }
                connection.start(queue: .global())
                self?.serve(connection)
            }
            listener.start(queue: .global())
            for _ in 0..<100 where port == 0 { try await Task.sleep(nanoseconds: 20_000_000) }
        }

        private func serve(_ connection: NWConnection) {
            connection.receive(minimumIncompleteLength: 1, maximumLength: 65536) { [weak self] data, _, _, _ in
                guard let self, let data else { return connection.cancel() }
                let head = String(decoding: data, as: UTF8.self).components(separatedBy: "\r\n\r\n")[0]
                self.lock.withLock { self.seen.append(head) }
                let body = "seen " + head.components(separatedBy: " ")[1]
                connection.send(content: Data("HTTP/1.1 200 OK\r\nContent-Length: \(body.utf8.count)\r\n\r\n\(body)".utf8), completion: .contentProcessed { _ in self.serve(connection) })
            }
        }

        deinit { listener.cancel() }
    }

    private final class Line {
        private let connection: NWConnection

        init(_ port: UInt16) throws {
            connection = NWConnection(host: .ipv4(.loopback), port: try XCTUnwrap(NWEndpoint.Port(rawValue: port)), using: .tcp)
            connection.start(queue: .global())
        }

        /// What comes back at once; "" when the connection was closed.
        func ask(_ text: String) async throws -> String {
            connection.send(content: Data(text.utf8), completion: .idempotent)
            return await withCheckedContinuation { done in
                connection.receive(minimumIncompleteLength: 1, maximumLength: 65536) { data, _, _, _ in
                    done.resume(returning: String(decoding: data ?? Data(), as: UTF8.self))
                }
            }
        }

        deinit { connection.cancel() }
    }
}
