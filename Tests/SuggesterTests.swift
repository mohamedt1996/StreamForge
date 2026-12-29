import XCTest
@testable import StreamForge

final class SuggesterTests: XCTestCase {
    private func item(_ id: String, _ type: MediaType = .movie, genre: String = "Drama", minutes: Int? = nil, tmdb: Int? = nil) -> MediaItem {
        MediaItem(id: id, type: type, title: "Title \(id)", year: 2020, rating: 7, genres: [genre], tmdbID: tmdb, origin: .tmdb(id: tmdb ?? 0), runtimeMinutes: minutes)
    }

    func testWishesAreKept() {
        let pool: [PickFrom: [MediaItem]] = [.popular: [item("a"), item("b", genre: "Dark Comedy", minutes: 95), item("c", .series, genre: "Comedy"), item("d", genre: "Comedy", minutes: 150)]]
        var wish = PickWish(kind: .movie, mood: .funny, time: .evening)
        for roll in stride(from: 0.0, to: 1, by: 0.1) {
            XCTAssertEqual(Suggester.choose(pool, wish: wish, taste: [:], skip: [], roll: roll)?.item.id, "b")
        }
        wish.mood = .scary
        XCTAssertNil(Suggester.choose(pool, wish: wish, taste: [:], skip: []))
    }

    func testSeenTitlesStayAwayWhateverTheirSource() {
        let seen = Suggester.keys(item("server-1", tmdb: 5))
        let pool: [PickFrom: [MediaItem]] = [.popular: [item("tmdb:movie:5", tmdb: 5), item("other", tmdb: 6)]]
        for roll in stride(from: 0.0, to: 1, by: 0.1) {
            XCTAssertEqual(Suggester.choose(pool, wish: PickWish(), taste: [:], skip: seen, roll: roll)?.item.id, "other")
        }
    }

    func testTasteRaisesTheChance() {
        let taste = Suggester.taste((0..<5).map { item("w\($0)", genre: "Horror") })
        XCTAssertEqual(taste["horror"], 1)
        let pool: [PickFrom: [MediaItem]] = [.popular: [item("a"), item("b", genre: "Horror")]]
        // Three times the weight: a quarter of the range is the first title's.
        XCTAssertEqual(Suggester.choose(pool, wish: PickWish(), taste: taste, skip: [], roll: 0.2)?.item.id, "a")
        XCTAssertEqual(Suggester.choose(pool, wish: PickWish(), taste: taste, skip: [], roll: 0.3)?.item.id, "b")
        XCTAssertTrue(Suggester.taste([item("one")]).isEmpty)
    }
}
