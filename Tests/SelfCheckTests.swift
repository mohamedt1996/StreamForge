import XCTest
@testable import StreamForge

@MainActor
final class SelfCheckTests: XCTestCase {
    private func torrent(files: Bool = true, peers: Int = 12, speed: Double = 4e6, needed: Double? = 2e6) -> CheckLine {
        SelfCheck.torrentLine(TorrentLook(hasFiles: files, peers: peers, bytesPerSecond: speed, neededPerSecond: needed))
    }

    func testTorrentProblemsAreToldApart() {
        XCTAssertEqual(torrent().state, .good)
        XCTAssertEqual(torrent(needed: nil).state, .good)
        XCTAssertEqual(torrent(files: false, peers: 0, speed: 0).fix, "Choose another source, one with more seeders.")
        XCTAssertEqual(torrent(speed: 0).state, .bad)
        XCTAssertEqual(torrent(speed: 1e6).state, .weak)
    }

    func testServerProblemsAreToldApart() {
        XCTAssertEqual(SelfCheck.serverProblem(HTTPError.unauthorized, host: "tv.example.com").fix, "Sign in again in Settings > Dispatcharr.")
        XCTAssertTrue(SelfCheck.serverProblem(HTTPError.status(502, nil), host: "tv.example.com").found?.contains("502") == true)
        XCTAssertTrue(SelfCheck.serverProblem(HTTPError.transport("timeout"), host: "192.168.1.5").fix?.contains("home network") == true)
        XCTAssertTrue(SelfCheck.isLocal("172.20.0.2") && SelfCheck.isLocal("nas.local") && SelfCheck.isLocal("nas"))
        XCTAssertFalse(SelfCheck.isLocal("172.40.0.2") || SelfCheck.isLocal("tv.example.com"))
    }

    func testSpeeds() {
        XCTAssertEqual(SelfCheck.speedLine(4e6).state, .good)
        XCTAssertEqual(SelfCheck.speedLine(5e5).state, .weak)
        XCTAssertEqual(SelfCheck.speedLine(nil).state, .weak)
    }
}
