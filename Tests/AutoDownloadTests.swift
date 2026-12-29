import XCTest
@testable import StreamForge

final class AutoDownloadTests: XCTestCase {
    private func ep(_ n: Int, _ date: String? = nil, server: Bool = false) -> EpisodeRef {
        EpisodeRef(id: "e\(n)", season: 1, episode: n, title: "Episode \(n)", airDate: date, dispatcharrEpisodeID: server ? n : nil)
    }
    private func wanted(_ list: [EpisodeRef], last: Int? = nil, watched: Set<Int> = []) -> [Int] {
        AutoDownloads.wanted(list, after: last.map { (1, $0) }, today: "2026-12-29") { watched.contains($0.episode) }.map(\.episode)
    }

    func testStartsAfterTheLastWatchedOne() {
        let all = (1...5).map { ep($0) }
        XCTAssertEqual(wanted(all), [1, 2, 3, 4, 5])
        XCTAssertEqual(wanted(all, last: 3), [4, 5])
        XCTAssertEqual(wanted(all, last: 3, watched: [4]), [5])
    }

    func testWaitsUntilAnEpisodeIsOut() {
        let all = [ep(1, "2026-12-20"), ep(2, "2026-12-29"), ep(3, "2027-01-05"), ep(4)]
        XCTAssertEqual(wanted(all), [1, 2])
        XCTAssertEqual(wanted([all[0], all[1], ep(3, "2027-01-05", server: true), ep(4)]), [1, 2, 3])
    }

    func testReadsWatchedKeys() {
        XCTAssertEqual(AutoDownloads.number("tt1#2x5", of: "tt1")?.1, 5)
        XCTAssertNil(AutoDownloads.number("tt12#2x5", of: "tt1"))
        XCTAssertNil(AutoDownloads.number("tt1", of: "tt1"))
    }
}
