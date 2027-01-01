import CryptoKit
import XCTest
@testable import StreamForge

final class ChannelAddressTests: XCTestCase {
    func testAddressesAreSealed() throws {
        let key = SymmetricKey(size: .bits256)
        let sealed = try ChannelAddresses.seal(Data("http://tv.example.com/me/secret/1.ts".utf8), key)
        XCTAssertNil(sealed.range(of: Data("secret".utf8)))
        XCTAssertEqual(try ChannelAddresses.open(sealed, key), Data("http://tv.example.com/me/secret/1.ts".utf8))
    }

    func testAddressesOnTheHomeNetworkAreNotSaved() {
        for a in ["http://192.168.8.208:9191/proxy/ts/stream/x", "http://10.0.0.5/a", "http://172.20.1.1/a", "http://100.100.1.1/a", "http://nas.local/a", "rtsp://tv.example.com/a"] {
            XCTAssertFalse(ChannelAddresses.isUseful(a), a)
        }
        for a in ["https://tv.example.com/a.m3u8", "http://203.0.113.5:8080/1.ts", "http://172.40.1.1/a"] { XCTAssertTrue(ChannelAddresses.isUseful(a), a) }
    }

    /// The address must not end up in the plain lineup cache.
    func testTheListIsSavedWithoutAddresses() throws {
        var channel = try JSONDecoder().decode(XCChannel.self, from: Data(#"{"stream_id": 1, "name": "One", "direct_source": "http://tv.example.com/me/secret/1.ts"}"#.utf8))
        XCTAssertEqual(channel.directSource, "http://tv.example.com/me/secret/1.ts")
        channel.directSource = nil
        XCTAssertFalse(String(decoding: try JSONEncoder().encode(channel), as: UTF8.self).contains("secret"))
    }

    func testSettingsAreReadAndNotSavedWithTheList() throws {
        var channel = try JSONDecoder().decode(XCChannel.self, from: Data(#"""
            {"stream_id": 1, "name": "One", "sf_headers": {"User-Agent": "Box/1, TV", "Cookie": "pass=secret", "X-Bad": "a\r\nHost: b", "A b": "c", "X-Empty": ""}}
            """#.utf8))
        XCTAssertEqual(channel.headers, ["User-Agent": "Box/1, TV", "Cookie": "pass=secret"])
        channel.headers = [:]
        XCTAssertFalse(String(decoding: try JSONEncoder().encode(channel), as: UTF8.self).contains("secret"))
        // Other servers don't send them, or something else.
        for other in ["", #", "sf_headers": null"#, #", "sf_headers": ["a"]"#, #", "sf_headers": {"a": 1}"#] {
            XCTAssertEqual(try JSONDecoder().decode(XCChannel.self, from: Data(#"{"stream_id": 1, "name": "One"\#(other)}"#.utf8)).headers, [:], other)
        }
    }

    func testReadsWhatEarlierVersionsSaved() throws {
        XCTAssertEqual(ChannelAddresses.Saved.read(Data(#"{"7":"http://tv.example.com/7"}"#.utf8)), ChannelAddresses.Saved(addresses: [7: "http://tv.example.com/7"]))
        let now = ChannelAddresses.Saved(addresses: [7: "http://tv.example.com/7"], headers: [7: ["Referer": "https://a.example/"], 8: ["User-Agent": "Box/1"]])
        XCTAssertEqual(ChannelAddresses.Saved.read(try JSONEncoder().encode(now)), now)
    }

    func testAChannelIsAskedWithItsSettingsAndItsPass() {
        var plan = LivePlan(address: "http://tv.example.com/7")
        XCTAssertEqual(plan.sent, [:])
        plan.own = ["User-Agent": "Box/1", "Cookie": "a=1"]
        XCTAssertEqual(plan.sent, plan.own)
        plan.headers = ["Cookie": "b=2"]
        XCTAssertEqual(plan.sent, ["User-Agent": "Box/1", "Cookie": "b=2; a=1"])
    }
}
