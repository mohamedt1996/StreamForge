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
        XCTAssertTrue(ControlD.isAnswer(Data([0, 0, 0x81, 0x80, 0, 1, 0, 1, 0, 0, 0, 0])))
        XCTAssertFalse(ControlD.isAnswer(Data([0, 0, 0x81, 0x83, 0, 1, 0, 0, 0, 0, 0, 0])))
        XCTAssertFalse(ControlD.isAnswer(Data()))
    }
}
