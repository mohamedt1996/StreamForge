import XCTest
@testable import StreamForge

final class LiveQualityTests: XCTestCase {
    private let base = URL(string: "https://cdn.example/live/master.m3u8?k=1")!
    private let list = """
        #EXTM3U
        #EXT-X-VERSION:4
        #EXT-X-MEDIA:TYPE=AUDIO,GROUP-ID="a",NAME="English",LANGUAGE="en",DEFAULT=YES,URI="audio/en.m3u8?x=1,2"
        #EXT-X-MEDIA:TYPE=AUDIO,GROUP-ID="a",NAME="Français",LANGUAGE="fr",URI="audio/fr.m3u8"
        #EXT-X-MEDIA:TYPE=AUDIO,GROUP-ID="a",NAME="عربي",LANGUAGE="ar",URI="/audio/ar.m3u8"
        #EXT-X-MEDIA:TYPE=AUDIO,GROUP-ID="b",NAME="Other",LANGUAGE="en",URI="audio/b.m3u8"
        #EXT-X-MEDIA:TYPE=CLOSED-CAPTIONS,GROUP-ID="cc",NAME="CC",INSTREAM-ID="CC1"
        #EXT-X-I-FRAME-STREAM-INF:BANDWIDTH=100000,URI="iframes.m3u8"
        #EXT-X-STREAM-INF:BANDWIDTH=1500000,AVERAGE-BANDWIDTH=1200000,RESOLUTION=854x480,CODECS="avc1.4d401f,mp4a.40.2",AUDIO="a"
        480/index.m3u8
        #EXT-X-STREAM-INF:BANDWIDTH=8000000,AVERAGE-BANDWIDTH=5000000,RESOLUTION=1920x1080,CODECS="avc1.640028,mp4a.40.2",AUDIO="a"
        https://other.example/1080/index.m3u8?t=9
        #EXT-X-STREAM-INF:BANDWIDTH=3000000,RESOLUTION=1280x720,CODECS="avc1.640020,mp4a.40.2",AUDIO="a"
        720/index.m3u8
        #EXT-X-STREAM-INF:BANDWIDTH=64000,CODECS="mp4a.40.2"
        sound/index.m3u8
        """

    private func master() throws -> HLSMaster {
        guard case .master(let m)? = HLSMaster.parse(list.replacingOccurrences(of: "\n", with: "\r\n"), base: base) else { XCTFail("not read"); throw CancellationError() }
        return m
    }

    func testPicksWhatTheConnectionCarries() throws {
        XCTAssertNotNil(HLSMaster.parse(list, base: base))
        let m = try master()
        XCTAssertEqual(m.variants.count, 4)
        XCTAssertEqual(m.variants[m.choose(nil)].height, 1080)
        XCTAssertEqual(m.variants[m.choose(8_000_000)].height, 1080)
        XCTAssertEqual(m.variants[m.choose(4_000_000)].height, 720)
        XCTAssertEqual(m.variants[m.choose(2_000_000)].height, 480)
        // Never the one without a picture, however slow it is.
        XCTAssertEqual(m.variants[m.choose(50_000)].height, 480)
        XCTAssertEqual(m.below(1), 2)
        XCTAssertEqual(m.below(2), 0)
        XCTAssertNil(m.below(0))
    }

    func testGivesThePlayerOneQualityWithItsSound() throws {
        let all = try master().only(2, language: "ar", slow: false).split(separator: "\n").map(String.init)
        XCTAssertEqual(all.first, "#EXTM3U")
        XCTAssertEqual(all.filter { $0.hasPrefix("#EXT-X-MEDIA:TYPE=AUDIO") }.count, 3)
        XCTAssertTrue(all.contains { $0.contains("URI=\"https://cdn.example/live/audio/en.m3u8?x=1,2\"") })
        XCTAssertTrue(all.contains { $0.contains("URI=\"https://cdn.example/audio/ar.m3u8\"") })
        XCTAssertEqual(all.filter { $0.hasPrefix("#EXT-X-STREAM-INF") }.count, 1)
        XCTAssertEqual(all.last, "https://cdn.example/live/720/index.m3u8")
        XCTAssertFalse(all.contains { $0.contains("GROUP-ID=\"b\"") || $0.contains("I-FRAME") })
        let slow = try master().only(1, language: "ar", slow: true).split(separator: "\n").map(String.init)
        XCTAssertEqual(slow.filter { $0.hasPrefix("#EXT-X-MEDIA") }.map { $0.contains("LANGUAGE=\"en\"") }, [true, false])
        XCTAssertTrue(slow.contains { $0.contains("LANGUAGE=\"ar\"") })
        XCTAssertEqual(slow.last, "https://other.example/1080/index.m3u8?t=9")
    }

    func testLeavesTheRestToThePlayer() {
        guard case .single? = HLSMaster.parse("#EXTM3U\n#EXT-X-TARGETDURATION:6\n#EXTINF:6,\n1.ts\n", base: base) else { return XCTFail("one stream") }
        XCTAssertNil(HLSMaster.parse("<html>", base: base))
        // A plain playlist, and a variable nobody knows.
        XCTAssertNil(HLSMaster.parse("#EXTM3U\n#EXTINF:-1,Radio\nhttp://a.example/radio\n", base: base))
        XCTAssertNil(HLSMaster.parse("#EXTM3U\n#EXT-X-DEFINE:IMPORT=\"q\"\n#EXT-X-STREAM-INF:BANDWIDTH=1\n{$q}.m3u8\n", base: base))
        XCTAssertNil(HLSMaster.parse("#EXTM3U\n", base: base))
        for yes in ["https://a.example/live/x.m3u8?t=1", "http://a.example/play?id=4&type=m3u8", "https://a.example/stvp-USBD1", "https://a.example/hls/channel"] {
            XCTAssertTrue(HLSMaster.mayBeList(yes), yes)
        }
        for no in ["http://a.example:8080/user/pass/1234", "https://a.example/two.ts", "http://a.example/live/u/p/9.ts?x=1", "rtmp://a.example/x",
                   "http://192.168.1.2:9191/proxy/ts/stream/0b1c-9f", "http://192.168.1.3:5004/auto/v5.1",
                   "https://a.example/", "https://a.example"] {
            XCTAssertFalse(HLSMaster.mayBeList(no), no)
        }
    }

    func testFillsInTheListsOwnVariables() {
        let text = "#EXTM3U\n#EXT-X-DEFINE:NAME=\"q\",VALUE=\"hd/1\"\n#EXT-X-DEFINE:QUERYPARAM=\"k\"\n#EXT-X-STREAM-INF:BANDWIDTH=1\n{$q}.m3u8?k={$k}\n"
        guard case .master(let m)? = HLSMaster.parse(text, base: base) else { return XCTFail("not read") }
        XCTAssertEqual(m.variants.first?.url, "https://cdn.example/live/hd/1.m3u8?k=1")
        XCTAssertFalse(m.only(0, language: "en", slow: false).contains("DEFINE"))
    }

    func testLeavesOutWhatDidNotOpen() throws {
        var m = try master()
        // 720p: the next one down, then up. Never the one without a picture.
        XCTAssertEqual(m.instead(of: 2), [0, 1])
        m.broken = [2]
        XCTAssertEqual(m.variants[m.choose(4_000_000)].height, 480)
        XCTAssertEqual(m.below(1), 0)
        XCTAssertEqual(m.instead(of: 1), [0])
        // Something is better than nothing.
        m.broken = [0, 1, 2]
        XCTAssertEqual(m.variants[m.choose(4_000_000)].height, 720)
    }

    func testMovesDownWhenItRunsDry() throws {
        var j = LiveJudge(master: try master(), index: 1)
        // Still opening, then reading 2.4 Mbit/s for a 6 Mbit/s channel without a picture.
        XCTAssertNil(j.tick(speed: 0, waiting: true, started: false))
        XCTAssertNil(j.tick(speed: 2_400_000, waiting: true, started: false))
        XCTAssertNil(j.tick(speed: 2_300_000, waiting: true, started: false))
        XCTAssertEqual(j.tick(speed: 2_400_000, waiting: true, started: false), 0)
        XCTAssertEqual(j.learned ?? 0, 2_400_000, accuracy: 1)
        XCTAssertTrue(j.isLimit)
        j.opened(0)
        for _ in 0..<3 { XCTAssertNil(j.tick(speed: 2_400_000, waiting: true, started: false)) }
        // The lowest one: nothing left but to wait.
        for _ in 0..<30 { XCTAssertNil(j.tick(speed: 300_000, waiting: true, started: true)) }
    }

    func testShortPausesAreNoReason() throws {
        var j = LiveJudge(master: try master(), index: 1)
        for i in 0..<40 { XCTAssertNil(j.tick(speed: 9_000_000, waiting: i % 10 == 9, started: true)) }
    }

    func testMovesUpOnceSoonAfterTheStart() throws {
        var j = LiveJudge(master: try master(), index: 2)
        let moves = (0..<8).compactMap { _ in j.tick(speed: 30_000_000, waiting: false, started: true) }
        XCTAssertEqual(moves, [1])
        j.opened(1)
        for _ in 0..<30 { XCTAssertNil(j.tick(speed: 30_000_000, waiting: false, started: true)) }
        // Not for a speed that only just carries more.
        var k = LiveJudge(master: try master(), index: 2)
        for _ in 0..<30 { XCTAssertNil(k.tick(speed: 7_000_000, waiting: false, started: true)) }
        XCTAssertEqual(k.learned ?? 0, 7_000_000, accuracy: 1)
        // A channel that plays well says nothing worse of the connection than that it carries it.
        var l = LiveJudge(master: try master(), index: 2)
        for _ in 0..<10 { XCTAssertNil(l.tick(speed: 1_000_000, waiting: false, started: true)) }
        XCTAssertEqual(l.learned ?? 0, 3_900_000, accuracy: 1)
        XCTAssertFalse(l.isLimit)
    }
}
