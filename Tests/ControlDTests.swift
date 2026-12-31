import XCTest
@testable import StreamForge

final class ControlDTests: XCTestCase {
    func testAcceptsEveryFormControlDShows() {
        let cases = [
            "abcd1234": "https://dns.controld.com/abcd1234",
            " https://dns.controld.com/abcd1234/living-room/ ": "https://dns.controld.com/abcd1234/living-room",
            "abcd1234.dns.controld.com": "https://dns.controld.com/abcd1234",
            "tls://abcd1234-living-room.dns.controld.com": "https://dns.controld.com/abcd1234/living-room",
            "p2": "https://freedns.controld.com/p2",
            "x-oisd-basic.freedns.controld.com": "https://freedns.controld.com/x-oisd-basic",
        ]
        for (input, expected) in cases {
            XCTAssertEqual(ControlDResolver(input)?.url.absoluteString, expected, input)
        }
    }

    func testRejectsOtherHostsAndJunk() {
        for input in ["", "https://example.com/abc", "dns.controld.com", "abc def", "https://dns.controld.com/a/b/c",
                      "https://dns.controld.com.example.com/a"] {
            XCTAssertNil(ControlDResolver(input), input)
        }
    }

    func testDNSMessages() {
        XCTAssertEqual(ControlD.query("a.bc").suffix(10), Data([1, 97, 2, 98, 99, 0, 0, 1, 0, 1]))
        // No such name, and a resolver in trouble.
        XCTAssertEqual(ControlDCheck.addresses(in: Data([0, 0, 0x81, 0x83, 0, 0, 0, 0, 0, 0, 0, 0])), [])
        XCTAssertNil(ControlDCheck.addresses(in: Data([0, 0, 0x81, 0x82, 0, 0, 0, 0, 0, 0, 0, 0])))
        XCTAssertNil(ControlDCheck.addresses(in: Data()))
    }

    func testReadsAddressesFromAnAnswer() {
        // blocked.example A, answered with a CNAME-free 0.0.0.0 through a compressed name.
        var d = Data([0, 0, 0x81, 0x80, 0, 1, 0, 1, 0, 0, 0, 0])
        d.append(ControlD.query("blocked.example").dropFirst(12))
        d.append(contentsOf: [0xC0, 12, 0, 1, 0, 1, 0, 0, 0, 60, 0, 4, 0, 0, 0, 0])
        XCTAssertEqual(ControlDCheck.addresses(in: d), ["0.0.0.0"])
        XCTAssertTrue(ControlDCheck.isNowhere("0.0.0.0"))
        XCTAssertNil(ControlDCheck.addresses(in: Data([1, 2, 3])))
        XCTAssertNil(ControlDCheck.addresses(in: d.dropLast(2)))
    }

    func testFollowsAPlaylist() {
        let url = URL(string: "https://a.example/live/index.m3u8")!
        XCTAssertEqual(ControlDCheck.firstEntry("#EXTM3U\n#EXT-X-STREAM-INF:BANDWIDTH=1\n\nlow/x.m3u8?t=1\n", relativeTo: url)?.absoluteString,
                       "https://a.example/live/low/x.m3u8?t=1")
        XCTAssertNil(ControlDCheck.firstEntry("#EXTM3U\n", relativeTo: url))
    }

    func testKnowsHomeNames() {
        for name in ["nas", "tv.local", "sync.home.arpa"] { XCTAssertTrue(ControlDCheck.isHomeName(name), name) }
        for name in ["localhost", "example.com", "local.example"] { XCTAssertFalse(ControlDCheck.isHomeName(name), name) }
    }
}
