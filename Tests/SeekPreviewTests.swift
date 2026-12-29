import XCTest
@testable import StreamForge

final class SeekPreviewTests: XCTestCase {
    func testNeverSlowsAFilmDown() {
        XCTAssertTrue(SeekPreviewMode.auto.allows(.file, ahead: 0))
        XCTAssertTrue(SeekPreviewMode.auto.allows(.link, ahead: 0))
        XCTAssertFalse(SeekPreviewMode.auto.allows(.torrent, ahead: 5))
        XCTAssertTrue(SeekPreviewMode.auto.allows(.torrent, ahead: 60))
        XCTAssertFalse(SeekPreviewMode.auto.allows(.server, ahead: 600))
        XCTAssertTrue(SeekPreviewMode.all.allows(.server, ahead: 0))
        XCTAssertFalse(SeekPreviewMode.off.allows(.file, ahead: 600))
    }

    func testKnowsTheOwnServer() throws {
        func from(_ id: String, _ url: String) throws -> SeekPreviewMode.From {
            SeekPreviewMode.from(PlaybackSource(id: id, kind: .direct(try XCTUnwrap(URL(string: url)), headers: [:]), title: "", provider: ""))
        }
        XCTAssertEqual(try from("dispatcharr:http://a/b.mkv", "http://a/b.mkv"), .server)
        XCTAssertEqual(try from("xc-ep-5", "http://a/5.mkv"), .server)
        XCTAssertEqual(try from("addon:0", "https://cdn/b.mkv"), .link)
        XCTAssertEqual(try from("offline:x", "file:///data/b.mkv"), .file)
    }
}
