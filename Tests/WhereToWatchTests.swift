import XCTest
@testable import StreamForge

final class WhereToWatchTests: XCTestCase {
    private func results() throws -> WatchProviders {
        try JSONDecoder().decode(WatchProviders.self, from: Data("""
        {"id":1,"results":{
        "EG":{"link":"https://www.themoviedb.org/movie/1/watch?locale=EG",
            "buy":[{"provider_id":2,"provider_name":"Apple TV Store","logo_path":"/a.jpg","display_priority":4}],
            "rent":[{"provider_id":2,"provider_name":"Apple TV Store","logo_path":"/a.jpg","display_priority":4}],
            "ads":[{"provider_id":1715,"provider_name":"Shahid VIP","logo_path":"/s.jpg","display_priority":50}],
            "flatrate":[{"provider_id":1715,"provider_name":"Shahid VIP","logo_path":"/s.jpg","display_priority":50},
                {"provider_id":1796,"provider_name":"Netflix Standard with Ads","logo_path":"/m.jpg","display_priority":9},
                {"provider_id":8,"provider_name":"Netflix","logo_path":"/n.jpg","display_priority":0},
                {"provider_id":201,"provider_name":"MUBI Amazon Channel","logo_path":null,"display_priority":60}, {"provider_id":null}]},
        "FR":{"link":"https://example.com/","flatrate":[{"provider_id":9999,"provider_name":"Une chaîne"}]}}}
        """.utf8))
    }

    func testEachServiceOnceWithEverythingItOffers() throws {
        let eg = try results().listing(in: "EG")
        XCTAssertEqual(eg.offers.map(\.name), ["Netflix", "Shahid VIP", "MUBI Amazon Channel", "Apple TV Store"])
        XCTAssertEqual(eg.offers[1].kinds, [.subscription, .ads])
        XCTAssertEqual(eg.offers[3].kinds, [.rent, .buy])
        XCTAssertEqual(eg.offers[0].logo?.absoluteString, "https://image.tmdb.org/t/p/w92/n.jpg")
        XCTAssertEqual(eg.page?.absoluteString, "https://www.themoviedb.org/movie/1/watch?locale=EG")
    }

    func testAnotherCountryAnotherList() throws {
        XCTAssertTrue(try results().listing(in: "US").offers.isEmpty)
        let fr = try results().listing(in: "FR")
        XCTAssertEqual(fr.offers.map(\.name), ["Une chaîne"])
        XCTAssertNil(fr.offers[0].app)
        // Only TMDB's own page is opened.
        XCTAssertNil(fr.page)
    }

    func testCountries() {
        XCTAssertEqual(WatchCountry.all.count, 139)
        XCTAssertTrue(WatchCountry.all.allSatisfy { $0.count == 2 })
        XCTAssertTrue(WatchCountry.all.contains(WatchCountry.automatic))
    }

    func testEveryServiceCanBeOpened() throws {
        for app in StreamingApp.all {
            XCTAssertFalse(app.steps(title: "Dune", series: false, country: "EG", language: "en").isEmpty, app.key)
        }
        XCTAssertEqual(StreamingApp.all.reduce(0) { $0 + $1.ids.count }, Set(StreamingApp.all.flatMap(\.ids)).count)
        let shop = try XCTUnwrap(StreamingApp.of(2, name: "Apple TV Store")).steps(title: "Kira & El Gin", series: false, country: "EG", language: "en")
        XCTAssertEqual(shop.first, StreamingApp.Step(url: URL(string: "https://tv.apple.com/eg/search?term=Kira%20%26%20El%20Gin")!, appOnly: true))
        let arabic = try XCTUnwrap(StreamingApp.of(2, name: "")).steps(title: "كيرة", series: false, country: "EG", language: "ar")
        XCTAssertEqual(arabic.first?.url.absoluteString, "https://tv.apple.com/eg/search?term=%D9%83%D9%8A%D8%B1%D8%A9")
        let shahid = try XCTUnwrap(StreamingApp.of(1715, name: "Shahid VIP")).steps(title: "x", series: true, country: "EG", language: "ar")
        XCTAssertEqual(shahid.first?.url.absoluteString, "https://shahid.mbc.net/ar/series/")
        XCTAssertEqual(StreamingApp.of(201, name: "MUBI Amazon Channel")?.key, "prime")
        XCTAssertEqual(StreamingApp.of(202, name: "MUBI Apple TV Channel")?.key, "appletv")
    }
}
