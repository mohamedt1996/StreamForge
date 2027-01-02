import XCTest
import CryptoKit
@testable import StreamForge

final class RemoteTests: XCTestCase {
    private func bytes(_ n: Int, _ from: Int) -> Data { Data((0..<n).map { UInt8(($0 + from) & 0xff) }) }
    private func hex(_ d: Data) -> String { d.map { String(format: "%02x", $0) }.joined() }

    /// The same values are in Android's RemoteTests.kt, so both apps derive the same keys.
    func testDerivesTheSameKeysAsAndroid() throws {
        let phoneKey = bytes(65, 1), tvKey = bytes(65, 2), phoneNonce = bytes(32, 3), tvNonce = bytes(32, 4), secret = bytes(32, 5)
        let pair = RemoteCrypto.pairKey(secret: secret, phoneNonce: phoneNonce, tvNonce: tvNonce, phoneID: "phone", tvID: "tv")
        let session = RemoteCrypto.sessionKeys(pairKey: pair, secret: secret, phoneNonce: phoneNonce, tvNonce: tvNonce)
        var seal = RemoteSeal(session.phone)
        _ = try seal.seal(Data("first".utf8))
        XCTAssertEqual(hex(RemoteCrypto.commitment(phoneKey: phoneKey, phoneNonce: phoneNonce)), "8f0564936d67bf6590fb9c3d18ad15fa04188124e2311d2af58bee957420f7c7")
        XCTAssertEqual(RemoteCrypto.code(phoneKey: phoneKey, tvKey: tvKey, phoneNonce: phoneNonce, tvNonce: tvNonce), "127166")
        XCTAssertEqual(hex(pair), "255f06be895307c33e0323a96fc7ce548a4596c2200b5d78323b5415408887b9")
        XCTAssertEqual(hex(session.phone), "8cee3842967d34d7e1b6d392bbd4e843a42014eeb5c25c3f714d9592dce96411")
        XCTAssertEqual(hex(session.tv), "696bd1b042388098c7d5d7a73557e58e376fdf61c4eeef519262cad34bb1e24e")
        XCTAssertEqual(hex(try seal.seal(Data("second".utf8))), "4c5d6138ee084556fe992bdbcc8dcfedb5c0d6462818")
    }

    func testBothSidesAgreeOnTheSecret() throws {
        let a = P256.KeyAgreement.PrivateKey(), b = P256.KeyAgreement.PrivateKey()
        XCTAssertEqual(try RemoteCrypto.shared(a, b.publicKey.x963Representation), try RemoteCrypto.shared(b, a.publicKey.x963Representation))
        XCTAssertThrowsError(try RemoteCrypto.shared(a, Data([4]) + bytes(64, 1)))
    }

    func testReadsATypedAddress() {
        XCTAssertEqual(RemoteAddress.parse(" 192.168.1.20 ")?.host, "192.168.1.20")
        XCTAssertEqual(RemoteAddress.parse("192.168.1.20")?.port, 47180)
        XCTAssertEqual(RemoteAddress.parse("10.0.0.5:5000")?.port, 5000)
        XCTAssertEqual(RemoteAddress.parse("١٩٢٫١٦٨٫١٫٢٠")?.host, "192.168.1.20")
        for bad in ["", "192.168.1", "192.168.1.256", "192.168.1.2:0", "192.168.1.2:x", "tv.local", "1.2.3.4.5"] { XCTAssertNil(RemoteAddress.parse(bad), bad) }
        XCTAssertEqual(RemoteAddress.neighbours("192.168.1.20").count, 253)
    }

    func testRefusesRepeatedAndForgedFrames() throws {
        let key = bytes(32, 9)
        var out = RemoteSeal(key)
        let one = try out.seal(Data("a".utf8)), two = try out.seal(Data("b".utf8))
        var early = RemoteSeal(key)
        XCTAssertThrowsError(try early.open(two))
        var into = RemoteSeal(key)
        XCTAssertEqual(try into.open(one), Data("a".utf8))
        XCTAssertThrowsError(try into.open(one))
        XCTAssertEqual(try into.open(two), Data("b".utf8))
    }

    @MainActor
    func testKeepsItemsAndSources() {
        let film = MediaItem(id: "tt0111161", type: .movie, title: "Film", year: 1994, genres: ["Drama"], imdbID: "tt0111161",
                             origin: .stremio(addonID: "a", metaID: "tt0111161"))
        let back = RemoteWire.item(RemoteWire.item(film))
        XCTAssertEqual(back?.id, film.id)
        XCTAssertEqual(back?.title, "Film")
        XCTAssertEqual(back?.genres, ["Drama"])

        let torrent = PlaybackSource(id: "1", kind: .torrent(TorrentSource(infoHash: "abc", fileIdx: 2, trackers: ["udp://x"])), title: "T", provider: "P", resolution: 1080)
        XCTAssertEqual(RemoteWire.source(RemoteWire.source(torrent))?.kind, torrent.kind)
        let direct = PlaybackSource(id: "1", kind: .direct(URL(string: "http://h/x")!, headers: ["User-Agent": "a"]), title: "T", provider: "P")
        XCTAssertEqual(RemoteWire.source(RemoteWire.source(direct))?.kind, direct.kind)
        // Files on the phone and its own torrent engine mean nothing to the TV.
        for local in ["file:///x", "http://127.0.0.1:8090/stream", "http://localhost/x"] {
            let source = PlaybackSource(id: "1", kind: .direct(URL(string: local)!, headers: [:]), title: "T", provider: "P")
            XCTAssertNil(RemoteWire.source(source))
        }
        let place = RemoteWire.place(RemoteWire.place(tab: .movies, route: .detail(film), query: nil)!)
        XCTAssertEqual(place?.tab, .movies)
        XCTAssertEqual(place?.route, .detail(film))
        XCTAssertNil(RemoteWire.place(tab: .home, route: .settings, query: nil))
    }

    /// What a phone that listens goes by.
    @MainActor
    func testKeepsWhatPlays() {
        let series = MediaItem(id: "tt0944947", type: .series, title: "Series", imdbID: "tt0944947", origin: .stremio(addonID: "a", metaID: "tt0944947"))
        let player = RemotePlaying(title: "Series", item: series, position: 12, duration: 3000, audio: [RemoteTrack(id: 1, name: "French", on: true, lang: "fre")],
                                   subtitles: [RemoteTrack(id: 2, name: "Arabic", on: false, lang: "ara", text: true)],
                                   episode: EpisodeRef(id: "x", season: 1, episode: 2, title: "Two"), file: "a.mkv", size: 5_000_000_000, shares: true)
        let back = RemoteWire.state(.object(RemoteWire.state(RemoteState(clock: true, player: player))))
        XCTAssertTrue(back.clock)
        XCTAssertEqual(back.player?.audio, player.audio)
        XCTAssertEqual(back.player?.subtitles, player.subtitles)
        XCTAssertEqual(back.player?.episode?.episode, 2)
        XCTAssertEqual(back.player?.file, "a.mkv")
        XCTAssertEqual(back.player?.size, 5_000_000_000)
        XCTAssertEqual(back.player?.shares, true)
    }
}
