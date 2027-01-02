import XCTest
@testable import StreamForge

/// The same cases are in Android's FilmShakeTests.kt, next to those for finding the moments, which only Android does yet.
final class FilmShakeTests: XCTestCase {
    private func parse(_ text: String) throws -> FilmShake? {
        FilmShake(try JSONDecoder().decode(SyncJSON.self, from: Data(text.utf8)))
    }

    func testReadsWhatTheTVSends() throws {
        XCTAssertEqual(try parse(#"{"t":"shake","film":4,"at":3121.4,"step":0.04,"power":[62,88,100,0],"hit":true}"#),
                       FilmShake(film: 4, at: 3121.4, step: 0.04, power: [0.62, 0.88, 1, 0], hit: true))
        XCTAssertEqual(try parse(#"{"film":1,"at":2,"step":0.1,"power":[900,-4]}"#), FilmShake(film: 1, at: 2, step: 0.1, power: [1, 0], hit: false))
        XCTAssertNil(try parse(#"{"film":1,"at":2,"step":0,"power":[9]}"#))
        XCTAssertNil(try parse(#"{"film":1,"at":2,"step":0.1,"power":[]}"#))
        XCTAssertNil(try parse(#"{"film":1,"at":2,"step":0.1}"#))
    }

    func testSkipsWhatIsOver() throws {
        let shake = FilmShake(film: 1, at: 10, step: 0.04, power: [1, 0.8, 0.6, 0.4], hit: true)
        XCTAssertEqual(shake.after(-0.5), shake)
        XCTAssertEqual(shake.after(0.03), FilmShake(film: 1, at: 10.04, step: 0.04, power: [0.8, 0.6, 0.4], hit: true))
        let late = try XCTUnwrap(shake.after(0.09))
        XCTAssertEqual(late.at, 10.12, accuracy: 1e-9)
        XCTAssertEqual(late.power, [0.4])
        XCTAssertFalse(late.hit)
        XCTAssertNil(shake.after(0.13))
    }
}
