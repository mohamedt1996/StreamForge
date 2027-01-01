import XCTest
@testable import StreamForge

/// The same cases are in Android's FilmClockTests.kt.
final class FilmClockTests: XCTestCase {
    /// A TV whose clock started at another moment and runs `fast` parts in a million too fast.
    private struct TV {
        var fast = 0.0
        var zero = 0.0
        var rate = 1.0
        var film = 1
        func at(_ t: Double, error: Double = 0) -> FilmTime {
            FilmTime(now: (t * (1 + fast / 1e6) + 12_345.678) * 1000, position: rate == 0 ? zero : (t - zero) * rate + error, rate: rate, film: film)
        }
    }

    private struct Dice: RandomNumberGenerator {
        var state: UInt64 = 7
        mutating func next() -> UInt64 {
            state = state &* 6_364_136_223_846_793_005 &+ 1_442_695_040_888_963_407
            return state ^ (state >> 31)
        }
    }

    private var dice = Dice()

    /// One question over a network that takes at least 2 ms each way, and now and then much longer.
    private func ask(_ c: inout FilmClock, _ tv: TV, _ t: Double) {
        func way() -> Double {
            0.002 - log(1 - Double.random(in: 0..<1, using: &dice)) * 0.006 + (Int.random(in: 0..<20, using: &dice) == 0 ? 0.15 : 0)
        }
        let there = way()
        c.feed(tv.at(t + there, error: Double.random(in: -0.005...0.005, using: &dice)), asked: t, got: t + there + way())
    }

    func testFollowsToWithinAFewMilliseconds() throws {
        var c = FilmClock()
        let tv = TV(fast: 40, zero: -600)
        XCTAssertNil(c.position(at: 0))
        var t = 100.0, worst = 0.0
        for i in 0..<120 {
            ask(&c, tv, t)
            t += i < 8 ? 0.15 : 1
            if i >= 8 { worst = max(worst, abs(try XCTUnwrap(c.position(at: t)) - (t + 600))) }
        }
        XCTAssertLessThan(worst, 0.006)
        XCTAssertTrue(c.isReady)
        XCTAssertEqual(c.turns, 1)
        // When it reaches a moment is the same question the other way round.
        XCTAssertEqual(try XCTUnwrap(c.moment(of: XCTUnwrap(c.position(at: t)))), t, accuracy: 1e-6)
    }

    func testNoticesJumpsPausesAndOtherFilms() throws {
        var c = FilmClock(), tv = TV()
        for i in 0..<8 { ask(&c, tv, Double(i) * 0.2) }
        XCTAssertEqual(try XCTUnwrap(c.position(at: 10)), 10, accuracy: 0.01)
        // Ahead by a minute: the first answer after it counts at once.
        tv.zero = -60
        ask(&c, tv, 11)
        XCTAssertEqual(try XCTUnwrap(c.position(at: 12)), 72, accuracy: 0.02)
        XCTAssertEqual(c.turns, 2)
        // Stands still.
        tv.rate = 0
        tv.zero = 75.5
        c.feed(tv.at(15), asked: nil, got: 15.001)
        XCTAssertEqual(c.position(at: 99), 75.5)
        XCTAssertNil(c.moment(of: 80))
        XCTAssertEqual(c.turns, 3)
        ask(&c, tv, 16)
        XCTAssertEqual(c.turns, 3)
        // Moved while it stood still.
        tv.zero = 200
        ask(&c, tv, 17)
        XCTAssertEqual(c.turns, 4)
        // Goes on, faster.
        tv.rate = 1.25
        tv.zero = 20 - 200 / 1.25
        ask(&c, tv, 20)
        XCTAssertEqual(try XCTUnwrap(c.position(at: 30)), 212.5, accuracy: 0.02)
        XCTAssertEqual(c.turns, 5)
        tv.film = 2
        ask(&c, tv, 31)
        XCTAssertEqual(c.turns, 6)
    }

    func testNeedsAnAnswerToKnowTheTime() throws {
        var c = FilmClock()
        // What the TV says by itself doesn't tell how far apart the clocks are.
        c.feed(TV().at(5), asked: nil, got: 5)
        XCTAssertNil(c.position(at: 5))
        XCTAssertFalse(c.isReady)
        ask(&c, TV(), 6)
        XCTAssertEqual(try XCTUnwrap(c.position(at: 7)), 7, accuracy: 0.2)
    }

    func testReadsWhatItWrites() {
        let t = FilmTime(now: 12_345_678.25, position: 61.5, rate: 1, film: 3)
        XCTAssertEqual(FilmTime(.object(t.json(at: 1.5))), t)
        XCTAssertEqual(FilmTime(.object(t.json(at: nil))), t)
        XCTAssertNil(t.json(at: nil)["at"])
    }
}
