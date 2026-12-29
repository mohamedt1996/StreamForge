import XCTest
@testable import StreamForge

@MainActor
final class ListImportTests: XCTestCase {
    /// An export as Letterboxd makes it: ratings.csv, watched.csv, watchlist.csv and lists/rainy-days.csv.
    private let zip = "UEsDBBQAAAAIAEqVnV0QQ0YHPgAAAD4AAAALAAAAcmF0aW5ncy5jc3ZzSSxJ1fFLzE3ViUxNLNLxSS0pSS1Kyq9IUQgN8tQJSizJzEvnMjIwMtE1MAQiHY/UxBIdQ0tLU51SHVMuAFBLAwQUAAAACABKlZ1dcDy4aTUAAAA1AAAACwAAAHdhdGNoZWQuY3N2c0ksSdXxS8xN1YlMTSzS8UktKUktSsqvSFEIDfLkMjIwMtE1MAQiHY/UxBIdQ0tLU51SLgBQSwMEFAAAAAgASpWdXbZ8mzlfAAAAawAAAA0AAAB3YXRjaGxpc3QuY3N2c0ksSdXxS8xN1YlMTSzS8UktKUktSsqvSFEIDfLkMjIwMtE1MNQ1MNJRCslIVXDPz0/RUSgBspwSUxQS81LA7ND0nEolHUNLMzOdUoQWYx3H3MMrczJTdYwMDAyBMgBQSwMEFAAAAAgASpWdXe+/sWB8AAAAmQAAABQAAABsaXN0cy9yYWlueS1kYXlzLmNzdmXMwQrCMAyA4XufouwcoS3CXmDHIWPowWO0YQRmM5qo29s78Sj8x5+vJzOqN1mzn1nN07pINf9qXYdGcMIHwRknhcvYQ0d6r7wYS3EppOMhxD0YkcvmM24K8ITG3uJmLqSNc4Mof/cfdCWsf1CEAXPmMpkUnyCF2O6K+wBQSwECFAMUAAAACABKlZ1dEENGBz4AAAA+AAAACwAAAAAAAAAAAAAAgAEAAAAAcmF0aW5ncy5jc3ZQSwECFAMUAAAACABKlZ1dcDy4aTUAAAA1AAAACwAAAAAAAAAAAAAAgAFnAAAAd2F0Y2hlZC5jc3ZQSwECFAMUAAAACABKlZ1dtnybOV8AAABrAAAADQAAAAAAAAAAAAAAgAHFAAAAd2F0Y2hsaXN0LmNzdlBLAQIUAxQAAAAIAEqVnV3vv7FgfAAAAJkAAAAUAAAAAAAAAAAAAACAAU8BAABsaXN0cy9yYWlueS1kYXlzLmNzdlBLBQYAAAAABAAEAO8AAAD9AQAAAAA="

    func testLetterboxdZip() async throws {
        let lists = ListFiles.read("letterboxd-me.zip", try XCTUnwrap(Data(base64Encoded: zip)))
        XCTAssertEqual(lists.map(\.name), ["Watchlist", "Watched", "Rainy days"])
        XCTAssertEqual(lists.map(\.target), [.watchlist, .watched, .skip])
        let watchlist = try await lists[0].load()
        XCTAssertEqual(watchlist.first, ListEntry(title: "The Good, the Bad and the Ugly", year: 1966, added: "2024-01-02"))
        XCTAssertEqual(watchlist.last?.title, "Amélie")
        let own = try await lists[2].load()
        XCTAssertEqual(own.map(\.title), ["Paddington 2"])
    }

    func testIMDbFiles() async throws {
        let list = try XCTUnwrap(ListFiles.list("WATCHLIST.csv", "Position,Const,Created,Title,Title Type,Year\r\n1,tt0113277,2024-01-02,Heat,Movie,1995\r\n2,tt0903747,2024-01-01,Breaking Bad,TV Series,2008\r\n3,tt2301451,2024-01-01,Ozymandias,TV Episode,2013\r\n"))
        XCTAssertEqual(list.source, "IMDb")
        let entries = try await list.load()
        XCTAssertEqual(entries.map(\.imdb), ["tt0113277", "tt0903747"])
        XCTAssertEqual(entries.map(\.series), [false, true])
        XCTAssertEqual(ListFiles.list("a1b2.csv", "Const,Your Rating,Date Rated,Title,Title Type,Year\ntt0113277,9,2024-01-01,Heat,movie,1995\n")?.target, .watched)
        XCTAssertNil(ListFiles.list("notes.csv", "a,b\n1,2\n"))
    }

    func testMatchesOnlyTheSameFilm() {
        func best(_ title: String, _ year: Int, _ candidates: [(String?, Int?)]) -> Int? {
            ListImport.best(ListEntry(title: title, year: year), Array(candidates.enumerated())) { $0.element }?.offset
        }
        XCTAssertEqual(best("Heat", 1995, [("Heat", 2013), ("Heat", 1995)]), 1)
        XCTAssertEqual(best("Amelie", 2002, [("Amélie", 2001)]), 0)
        XCTAssertNil(best("Heat", 1995, [("Heat", 2013), ("The Heat", 1995)]))
        XCTAssertEqual(best("Birdman", 2014, [("Birdman or (The Unexpected Virtue of Ignorance)", 2014)]), 0)
    }

    func testNewestLast() {
        let a = ListEntry(title: "a", added: "2024-02-01"), b = ListEntry(title: "b", added: "2024-01-01")
        XCTAssertEqual(ListImport.order([a, b]), [b, a])
        XCTAssertEqual(ListImport.order([ListEntry(title: "first"), ListEntry(title: "second")]).map(\.title), ["second", "first"])
    }
}
