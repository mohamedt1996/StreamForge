import XCTest
@testable import StreamForge

final class HomeServerTests: XCTestCase {
    override func tearDown() { HomeServer.current = HomeServer.addresses[0] }

    func testBothAddressesAreHome() {
        XCTAssertTrue(HomeServer.isHome("192.168.8.208:8484/") && HomeServer.isHome("http://192.168.8.209:8484"))
        XCTAssertFalse(HomeServer.isHome("http://192.168.8.209:9191") || HomeServer.isHome("https://sync.example.com") || HomeServer.isHome(""))
    }

    func testWhatRunsNextToTheServerIsNear() {
        func near(_ url: String) -> Bool { HomeServer.isNear(URL(string: url)!) }
        XCTAssertTrue(near("http://192.168.8.208:8484/live/u/p/1.ts") && near("http://192.168.8.50:9191/x"))
        XCTAssertFalse(near("http://192.168.80.5/x") || near("https://tv.example.com/192.168.8.208"))
    }

    func testPlaylistsFollowTheAddressThatWorks() {
        HomeServer.current = "http://192.168.8.209:8484"
        XCTAssertEqual(HomeServer.live(URL(string: "http://192.168.8.208:8484/playlists/a"))?.absoluteString, "http://192.168.8.209:8484/playlists/a")
        // Dispatcharr on the same machine, and lookalikes, stay as entered.
        XCTAssertEqual(HomeServer.live(URL(string: "http://192.168.8.208:9191"))?.absoluteString, "http://192.168.8.208:9191")
        XCTAssertEqual(HomeServer.live(URL(string: "http://192.168.8.208:84840/x"))?.absoluteString, "http://192.168.8.208:84840/x")
    }
}
