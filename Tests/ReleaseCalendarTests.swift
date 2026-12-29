import XCTest
@testable import StreamForge

final class ReleaseCalendarTests: XCTestCase {
    private let film = MediaItem(id: "f", type: .movie, title: "Low Tide", year: 2027, origin: .tmdb(id: 1))

    func testFilmsUseTheCountrysDateThenTheUS() throws {
        let json = """
        {"release_date":"2027-01-08","release_dates":{"results":[
        {"iso_3166_1":"US","release_dates":[{"type":4,"release_date":"2027-02-20T00:00:00.000Z"},{"type":3,"release_date":"2027-01-08T00:00:00.000Z"}]},
        {"iso_3166_1":"EG","release_dates":[{"type":3,"release_date":"2027-01-13T00:00:00.000Z"}]}]}}
        """
        let info = try JSONDecoder().decode(TMDBClient.MovieReleases.self, from: Data(json.utf8))
        let eg = ReleaseCalendar.movieReleases(film, info, country: "EG")
        XCTAssertEqual(eg.map(\.date), ["2027-01-13", "2027-02-20"])
        XCTAssertEqual(eg.map(\.kind), [.cinema, .home])
        XCTAssertEqual(ReleaseCalendar.movieReleases(film, info, country: "FR").first?.date, "2027-01-08")
    }

    func testOnlyDatesAroundTodayInOrder() throws {
        let today = try XCTUnwrap(ReleaseCalendar.parse("2026-12-29"))
        func episode(_ n: Int, _ date: String) -> Release {
            Release(item: film, date: date, kind: .episode, episode: EpisodeRef(id: "e\(n)", season: 2, episode: n, title: "Part \(n)"))
        }
        let out = ReleaseCalendar.sorted([episode(4, "2027-01-05"), episode(3, "2026-12-29"), episode(1, "2026-12-15"), episode(2, "2026-12-22"),
                                          episode(3, "2026-12-29"), episode(9, "soon"), episode(8, "2028-01-01")], today: today)
        XCTAssertEqual(out.map { $0.episode?.episode }, [2, 3, 4])
    }
}
