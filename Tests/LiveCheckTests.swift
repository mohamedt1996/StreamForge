import XCTest
@testable import StreamForge

final class LiveCheckTests: XCTestCase {
    private func stream(_ head: [UInt8] = []) -> [UInt8] {
        head + (0..<5).flatMap { _ in [0x47] + [UInt8](repeating: 0xAA, count: 187) }
    }

    func testKnowsVideoFromAMessage() {
        XCTAssertEqual(LiveCheck.sniff([]), .nothing)
        XCTAssertEqual(LiveCheck.sniff(stream()), .fine)
        // Some channels hide their video behind a picture.
        XCTAssertEqual(LiveCheck.sniff(stream([0x89, 0x50, 0x4E, 0x47, 13, 10, 26, 10, 0, 0, 0, 1])), .fine)
        XCTAssertEqual(LiveCheck.sniff([0, 0, 0, 24] + Array("stypmsdh".utf8)), .fine)
        XCTAssertEqual(LiveCheck.sniff([0, 0, 0, 24] + Array("ftypiso6....moov....encv".utf8)), .locked)
        XCTAssertEqual(LiveCheck.sniff(Array("ID3".utf8) + [4, 0]), .fine)
        XCTAssertEqual(LiveCheck.sniff([0xFF, 0xF1, 0x50]), .fine)
        XCTAssertEqual(LiveCheck.sniff(Array("<!DOCTYPE html><p>Not in your area</p>".utf8)), .notice)
        XCTAssertEqual(LiveCheck.sniff(Array("{\"error\":\"geo\"}".utf8)), .notice)
        XCTAssertEqual(LiveCheck.sniff(Array("<?xml version=\"1.0\"?><MPD></MPD>".utf8)), .fine)
        XCTAssertEqual(LiveCheck.sniff(Array("<MPD><ContentProtection/></MPD>".utf8)), .locked)
        XCTAssertEqual(LiveCheck.sniff([0x89, 0x50, 0x4E, 0x47, 13, 10, 26, 10, 0, 0, 0, 13]), .unknown)
    }

    func testReadsAQualitysList() {
        let plain = LiveCheck.Media("#EXTM3U\r\n#EXTINF:4,\r\na.ts\r\n#EXTINF:4,\r\nb.ts\r\n#EXTINF:4,\r\nc.ts\r\n#EXTINF:4,\r\nd.ts\r\n")
        XCTAssertEqual(plain.entry, "b.ts")
        XCTAssertNil(plain.key)
        XCTAssertFalse(plain.isLocked)
        XCTAssertNil(LiveCheck.Media("#EXTM3U\n#EXT-X-TARGETDURATION:6\n").entry)
        XCTAssertTrue(LiveCheck.opens("#EXTM3U \r\n#EXTINF:4,\r\n"))
        for odd in ["\n#EXTM3U\n", "\u{FEFF}#EXTM3U\n", " #EXTM3U\n"] {
            XCTAssertTrue(LiveCheck.isList(odd))
            XCTAssertFalse(LiveCheck.opens(odd))
        }
        let parts = LiveCheck.Media("#EXTM3U\n#EXT-X-MAP:URI=\"i.mp4\",BYTERANGE=\"700@0\"\n#EXTINF:4,\n#EXT-X-BYTERANGE:100@700\nv.mp4\n#EXTINF:4,\n#EXT-X-BYTERANGE:50\nv.mp4\n")
        XCTAssertEqual(parts.map, "i.mp4")
        XCTAssertEqual(parts.mapFrom, 0)
        XCTAssertEqual(parts.entryFrom, 700)
    }

    func testTellsAKeyFromCopyProtection() {
        func media(_ key: String) -> LiveCheck.Media { LiveCheck.Media("#EXTM3U\n#EXT-X-KEY:\(key)\n#EXTINF:4,\na.ts\n") }
        let open = media("METHOD=AES-128,URI=\"https://k.example/1.key\",IV=0x1")
        XCTAssertEqual(open.key, "https://k.example/1.key")
        XCTAssertFalse(open.isLocked)
        XCTAssertFalse(media("METHOD=NONE").isLocked)
        XCTAssertTrue(media("METHOD=SAMPLE-AES,URI=\"skd://a\",KEYFORMAT=\"com.apple.streamingkeydelivery\"").isLocked)
        XCTAssertTrue(media("METHOD=SAMPLE-AES-CTR,URI=\"data:a\",KEYFORMAT=\"urn:uuid:edef8ba9-79d6-4ace-a3c8-27dcd51d21ed\"").isLocked)
    }

    /// The report must not name addresses, and only a refusal or a message is final.
    func testSaysWhatFailedWithoutAnAddress() {
        let refused = LiveCheck.Finding(step: .quality, answer: .refused(403), host: "cdn.example", elsewhere: true)
        XCTAssertEqual(refused.label, "quality gives error 403, another host than the channel's")
        XCTAssertTrue(refused.isFinal)
        XCTAssertTrue(refused.text?.contains("cdn.example") == true && refused.text?.contains("403") == true)
        // The Control D check may find the same: once is enough.
        XCTAssertTrue(refused.tells("CDN.example", 403))
        XCTAssertFalse(refused.tells("cdn.example", 451))
        XCTAssertFalse(refused.tells("other.example", 403))
        XCTAssertFalse(LiveCheck.Finding(step: .video, answer: .silent, host: "cdn.example").isFinal)
        XCTAssertNil(LiveCheck.Finding(step: .video, answer: .fine, host: "cdn.example").text)
        for answer: LiveCheck.Answer in [.nothing, .notice, .locked, .unknown, .refused(451), .refused(404), .refused(500)] {
            let finding = LiveCheck.Finding(step: .video, answer: answer, host: "cdn.example")
            XCTAssertTrue(finding.isFinal)
            XCTAssertFalse(finding.label.contains("cdn"))
            XCTAssertNotNil(finding.text)
        }
    }
}
