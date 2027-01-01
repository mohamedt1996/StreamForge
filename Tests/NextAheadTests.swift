import XCTest
@testable import StreamForge

final class NextAheadTests: XCTestCase {
    private func web(_ id: String, _ provider: String, _ resolution: Int, group: String? = nil, url: String = "http://x/a.mkv") -> PlaybackSource {
        PlaybackSource(id: id, kind: .direct(URL(string: url)!, headers: [:]), title: id, provider: provider, resolution: resolution, bingeGroup: group)
    }
    private func torrent(_ id: String) -> PlaybackSource {
        PlaybackSource(id: id, kind: .torrent(TorrentSource(infoHash: id)), title: id, provider: "Torrentio", resolution: 1080)
    }

    func testLooksWhenTheEndIsNear() {
        XCTAssertFalse(AheadRules.isDue(position: 0, duration: 0, creditsStart: nil))
        XCTAssertFalse(AheadRules.isDue(position: 1200, duration: 2400, creditsStart: nil))
        XCTAssertTrue(AheadRules.isDue(position: 2230, duration: 2400, creditsStart: nil))
        XCTAssertFalse(AheadRules.isDue(position: 1900, duration: 2400, creditsStart: 2000))
        XCTAssertTrue(AheadRules.isDue(position: 1941, duration: 2400, creditsStart: 2000))
    }

    func testLoadsLittleOnMobileDataAndNothingInLowDataMode() {
        XCTAssertEqual(AheadRules.megabytes(cache: 150, costly: false, saving: false), 64)
        XCTAssertEqual(AheadRules.megabytes(cache: 50, costly: false, saving: false), 50)
        XCTAssertEqual(AheadRules.megabytes(cache: 150, costly: true, saving: false), 10)
        XCTAssertEqual(AheadRules.megabytes(cache: 150, costly: false, saving: true), 0)
    }

    func testPicksWhatIsLikeTheOnePlaying() {
        let best = web("best", "A", 2160), same = web("same", "B", 1080), group = web("group", "C", 720, group: "g")
        XCTAssertEqual(AheadRules.pick([best, same, group], after: web("now", "B", 1080, group: "g"))?.id, "group")
        XCTAssertEqual(AheadRules.pick([best, same, group], after: web("now", "B", 1080))?.id, "same")
        XCTAssertEqual(AheadRules.pick([best, same, group], after: web("now", "D", 480))?.id, "best")
        XCTAssertNil(AheadRules.alike([best, same, group], web("now", "D", 480)))
        XCTAssertNil(AheadRules.pick([], after: same))
    }

    func testNeverLoadsATorrentAfterSomethingElse() {
        XCTAssertTrue(AheadRules.mayLoad(web("a", "A", 1080), after: torrent("t")))
        XCTAssertTrue(AheadRules.mayLoad(torrent("t2"), after: torrent("t")))
        XCTAssertFalse(AheadRules.mayLoad(torrent("t"), after: web("a", "A", 1080)))
        XCTAssertFalse(AheadRules.mayLoad(web("a", "A", 1080, url: "file:///a.mkv"), after: web("b", "A", 1080)))
        let other = PlaybackSource(id: "e", kind: .external(URL(string: "https://x")!), title: "e", provider: "A")
        XCTAssertFalse(AheadRules.mayLoad(other, after: web("b", "A", 1080)))
    }
}
