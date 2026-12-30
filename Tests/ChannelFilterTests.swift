import XCTest
@testable import StreamForge

final class ChannelFilterTests: XCTestCase {
    /// As the sync server sends them; the last one is from any other source.
    private let channels = try! JSONDecoder().decode([XCChannel].self, from: Data("""
    [{"stream_id": 1, "num": 1, "name": "Nile News", "category_id": "1", "sf_state": "ok", "sf_country": "EG", "sf_languages": ["Arabic"], "sf_quality": "fhd"},
     {"stream_id": 2, "num": 2, "name": "Delta Sports", "category_id": "1", "sf_state": "blocked", "sf_country": "EG", "sf_languages": ["Arabic", "en"], "sf_quality": "4k"},
     {"stream_id": 3, "num": 30, "name": "Thames One", "category_id": "2", "sf_state": "failing", "sf_country": "GB", "sf_languages": ["en"]},
     {"stream_id": 4, "num": "4", "name": "Other ᴴᴰ", "category_id": "2"}]
    """.utf8))

    private func ids(_ filter: ChannelFilter) -> [Int] { filter.apply(channels).map(\.id) }

    func testNarrowing() {
        XCTAssertEqual(ids(ChannelFilter()), [1, 2, 3, 4])
        XCTAssertEqual(ids(ChannelFilter(picks: [.country: "EG"])), [1, 2])
        XCTAssertEqual(ids(ChannelFilter(picks: [.country: "EG", .state: "blocked"])), [2])
        XCTAssertEqual(ids(ChannelFilter(picks: [.language: "en"])), [2, 3])
        XCTAssertEqual(ids(ChannelFilter(picks: [.quality: "hd"])), [4])
        XCTAssertEqual(ids(ChannelFilter(picks: [.state: "dead"])), [3]) // failed once counts too
        XCTAssertEqual(ids(ChannelFilter(query: " nile ")), [1])
        XCTAssertEqual(ids(ChannelFilter(query: "30")), [3])
        XCTAssertEqual(ids(ChannelFilter(query: "nile", picks: [.country: "GB"])), [])
    }

    func testOptionsLeaveOutWhatComesUpEmpty() {
        func values(_ f: ChannelFilter, _ facet: ChannelFacet) -> [String] { f.options(facet, in: channels).map { "\($0.value) \($0.count)" } }
        XCTAssertEqual(values(ChannelFilter(), .state), ["ok 1", "blocked 1", "dead 1"])
        XCTAssertEqual(values(ChannelFilter(), .quality), ["4k 1", "fhd 1", "hd 1"])
        let egypt = ChannelFilter(picks: [.country: "EG"])
        XCTAssertEqual(values(egypt, .state), ["ok 1", "blocked 1"])
        XCTAssertEqual(Set(values(egypt, .country)), ["EG 2", "GB 1"]) // its own choice can still be changed
        XCTAssertEqual(values(ChannelFilter(query: "nile", picks: [.country: "GB"]), .country), ["EG 1", "GB 0"].sorted {
            ChannelFacet.country.name(String($0.prefix(2))) < ChannelFacet.country.name(String($1.prefix(2)))
        })
        XCTAssertEqual(ChannelFilter().facets(in: channels), ChannelFacet.allCases)
        XCTAssertEqual(ChannelFilter().facets(in: Array(channels.suffix(1))), [.quality])
    }

    func testKeptInTheCache() throws {
        let again = try JSONDecoder().decode([XCChannel].self, from: JSONEncoder().encode(channels))
        XCTAssertEqual(again, channels)
        XCTAssertEqual(ChannelFilter(picks: [.country: "EG", .quality: "4k"]).summary?.hasSuffix("4K"), true)
        XCTAssertNil(ChannelFilter(query: "x").summary)
    }

    func testQualityFromName() {
        let names = ["BBC One (1080p)": "fhd", "TF1 UHD": "4k", "ESPN ᴴᴰ": "hd", "CNN 720p": "hd", "MBC FHD": "fhd", "Rotana Full HD": "fhd", "Sky 576i": "sd", "Radio 1080": "", "Shd HDTVX": ""]
        for (name, quality) in names { XCTAssertEqual(ChannelQuality.of(name) ?? "", quality, name) }
    }
}
