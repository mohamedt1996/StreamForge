import XCTest
@testable import StreamForge

final class RadioTests: XCTestCase {
    private func directory(_ more: [String: Any] = [:]) -> [String: Any] {
        ["stationuuid": "8e63e8b6-4e70-4bc0-9f5d-07e8477a4480", "name": " 87.8\tMix  FM ", "url": "http://a.example/listen.pls", "url_resolved": "https://a.example/live",
         "favicon": "", "tags": "pop, hits,,arabic", "countrycode": "eg", "codec": "MP3", "bitrate": 128].merging(more) { $1 }
    }

    func testReadsTheDirectory() throws {
        let s = try XCTUnwrap(RadioStation(directory: directory()))
        XCTAssertEqual(s.name, "87.8 Mix FM")
        XCTAssertEqual(s.address, "https://a.example/live")
        XCTAssertEqual(s.country, "EG")
        XCTAssertEqual(s.tags, ["pop", "hits", "arabic"])
        XCTAssertNil(s.picture)
        XCTAssertEqual(RadioStation(directory: directory(["url_resolved": ""]))?.address, "http://a.example/listen.pls")
        XCTAssertNil(RadioStation(directory: directory(["url_resolved": "file:///etc/hosts", "url": ""])))
        XCTAssertNil(RadioStation(directory: directory(["codec": "AAC,H.264"])), "a television channel")
        XCTAssertNil(RadioStation(directory: directory(["name": " "])))
        // The same address entered twice is one station.
        XCTAssertEqual(RadioDirectory.stations([directory(), directory(["stationuuid": "other"]), directory(["stationuuid": "third", "url_resolved": "https://b.example/"])]).count, 2)
    }

    func testAsksTheDirectory() {
        let q = RadioQuery(country: "EG", genre: "quran").parameters(offset: 100, limit: 50).compactMapValues { $0 }
        XCTAssertEqual(q, ["countrycode": "EG", "tag": "quran", "tagExact": "true", "hidebroken": "true", "order": "clickcount", "reverse": "true", "offset": "100", "limit": "50"])
    }

    func testOnlyTheDirectorysOwnServers() {
        let answer = Data(#"[{"ip":"1.1.1.1","name":"de1.api.radio-browser.info"},{"ip":"::1","name":"de1.api.radio-browser.info"},{"ip":"2.2.2.2","name":"fi1.api.radio-browser.info"},{"ip":"3.3.3.3","name":"evil.example"}]"#.utf8)
        XCTAssertEqual(RadioDirectory.names(answer), ["de1.api.radio-browser.info", "fi1.api.radio-browser.info"])
        XCTAssertEqual(RadioDirectory.names(Data("<html>".utf8)), [])
    }

    func testGroups() {
        let en = Locale(identifier: "en_US")
        let countries = RadioDirectory.groups([["name": "", "iso_3166_1": "ZZ", "stationcount": 9], ["name": "The United States Of America", "iso_3166_1": "US", "stationcount": 5], ["name": "Egypt", "iso_3166_1": "EG", "stationcount": 3]], .countries, locale: en)
        XCTAssertEqual(countries.map(\.name), ["United States", "Egypt"])
        let languages = RadioDirectory.groups([["name": "arabic", "iso_639": "ar", "stationcount": 5], ["name": "american english", "iso_639": NSNull(), "stationcount": 2]], .languages, locale: en)
        XCTAssertEqual(languages.map(\.id), ["arabic", "american english"])
        XCTAssertEqual(languages.map(\.name), ["Arabic", "American English"])
    }

    func testWhatIsOn() {
        XCTAssertEqual(RadioStation.song("Amr Diab - Tamally Maak", on: "Nogoum FM"), "Amr Diab - Tamally Maak")
        XCTAssertEqual(RadioStation.song("Fairuz - Nassam\";StreamUrl=\"http://x", on: "X"), "Fairuz - Nassam")
        for nothing in [nil, "", " - ", "nogoum fm", "http://a.example"] { XCTAssertNil(RadioStation.song(nothing, on: "Nogoum FM")) }
        let old = Data([0xE3, 0xD5, 0xD1]) // مصر in the Arabic alphabet of Windows
        XCTAssertEqual(RadioStation.text(old, country: "EG"), "مصر")
        XCTAssertEqual(RadioStation.text(Data("مصر".utf8), country: "FR"), "مصر")
        // The same after the player took it for western letters.
        XCTAssertEqual(RadioStation.text(Data("ÚãÑæ ÏíÇÈ - Êãáí ãÚÇß".utf8), country: "EG"), "عمرو دياب - تملي معاك")
        XCTAssertEqual(RadioStation.text(Data("Beyoncé - Déjà vu".utf8), country: "EG"), "Beyoncé - Déjà vu")
        XCTAssertEqual(RadioStation(id: "x", name: "إذاعة القرآن الكريم", address: "").initials, "إ ا")
        XCTAssertEqual(RadioStation(id: "x", name: "101 smooth jazz", address: "").initials, "1S")
        XCTAssertEqual(RadioStation.text(Data([0x43, 0x61, 0x66, 0xE9]), country: "FR"), "Café")
    }

    @MainActor
    func testNextAndPreviousGoAround() {
        let list = ["a", "b", "c"].map { RadioStation(id: $0, name: $0, address: "http://a.example/\($0)") }
        XCTAssertEqual(RadioPlayer.neighbour(of: list[2], in: list, 1)?.id, "a")
        XCTAssertEqual(RadioPlayer.neighbour(of: list[0], in: list, -1)?.id, "c")
        XCTAssertNil(RadioPlayer.neighbour(of: list[0], in: [list[0]], 1))
    }

    @MainActor
    func testSyncsAStation() throws {
        let s = RadioStation(id: "8e63e8b6-4e70-4bc0-9f5d-07e8477a4480", name: "إذاعة", address: "http://a.example/", picture: "https://a.example/p.png", country: "EG", tags: ["quran"], codec: "MP3", bitrate: 64, addedAt: 5)
        let record = ServerSync.stationJSON(s, "default")
        let back = try XCTUnwrap(ServerSync.station(s.id, record))
        XCTAssertEqual(back, s)
        XCTAssertEqual(back.addedAt, 5)
        XCTAssertEqual(back.tags, ["quran"])
        XCTAssertNil(ServerSync.station("x", .object(["name": .string("X"), "url": .string("file:///etc/hosts")])))
    }
}
