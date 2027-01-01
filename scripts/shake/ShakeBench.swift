import CoreHaptics
import SwiftUI
import XCTest
@testable import StreamForge

/// The iPhone app in a simulator, told about a film by this test instead of a TV. iphone.sh makes the private things
/// writable and lets FilmShaker note what it would play: a simulator has no motor.
@MainActor
final class ShakeBench: XCTestCase {
    private let remote = RemotePhone.shared, shaker = FilmShaker.shared
    private func wait(_ s: Double) async { try? await Task.sleep(nanoseconds: UInt64(s * 1e9)) }
    private func say(_ ok: Bool, _ s: String) { print("SHAKE \(ok ? "OK   " : "WRONG") " + s); fflush(stdout); XCTAssertTrue(ok, s) }
    /// Drawn by the app itself, all its windows over each other.
    private func picture(_ name: String) {
        let all = windows.sorted { $0.windowLevel < $1.windowLevel }; guard let first = all.first else { return }
        let image = UIGraphicsImageRenderer(bounds: first.bounds).image { _ in for w in all { w.drawHierarchy(in: w.frame, afterScreenUpdates: true) } }
        try? image.jpegData(compressionQuality: 0.5)?.write(to: URL(fileURLWithPath: "/tmp/shots/\(name).jpg"))
    }
    private var windows: [UIWindow] { UIApplication.shared.connectedScenes.compactMap { $0 as? UIWindowScene }.flatMap(\.windows).filter { !$0.isHidden } }

    func testPatterns() throws {
        for n in [2, 4, 15, 16, 40] { for hit in [false, true] {
            XCTAssertNoThrow(try FilmShaker.pattern(FilmShake(film: 1, at: 1, step: 0.04, power: (0..<n).map { Double($0 % 5) / 4 }, hit: hit), gain: 0.75, rate: 1.25))
        } }
        let p = try FilmShaker.pattern(FilmShake(film: 1, at: 1, step: 0.04, power: [1, 1, 1, 1], hit: true), gain: 1, rate: 1)
        XCTAssertEqual(p.duration, 0.16, accuracy: 0.001)
    }

    func testFollowsTheFilm() async throws {
        shaker.strength = .off
        remote.connected = "Living room"
        remote.state = RemoteState(tab: .movies, arrows: true, clock: true, shake: true, player: RemotePlaying(title: "Tears of Steel", position: 600, duration: 734))
        remote.stateAt = Date()
        shaker.update(); say(!shaker.isOn, "off until somebody turns it on")
        await wait(2); remote.isOpen = true; await wait(3); picture("remote")
        shaker.strength = .medium; say(shaker.isOn, "on with a strength"); await wait(0.5); picture("remote-medium")
        // The film's clock: this moment is 600 s.
        let t = FilmClock.now
        for i in 0..<8 { remote.clock.feed(FilmTime(now: Double(i) * 100 + 5000, position: 600 + Double(i) * 0.1, rate: 1, film: 3), asked: t + Double(i) * 0.1 - 0.002, got: t + Double(i) * 0.1 + 0.002) }
        say(remote.clock.isReady, "the clock is ready")
        FilmShaker.noted = []
        let now = FilmClock.now, at = 600 + (now - t) + 1
        shaker.take(FilmShake(film: 3, at: at, step: 0.04, power: [1, 0.8, 0.6, 0.4], hit: true))
        say(FilmShaker.noted.count == 1 && abs(FilmShaker.noted[0].1 - (now + 1)) < 0.01, "planned for the right moment: \(FilmShaker.noted.map { $0.1 - now })")
        shaker.take(FilmShake(film: 2, at: at, step: 0.04, power: [1, 1], hit: true)); say(FilmShaker.noted.count == 1, "another film is ignored")
        shaker.take(FilmShake(film: 3, at: at - 5, step: 0.04, power: [1, 1], hit: true)); say(FilmShaker.noted.count == 1, "what is over is ignored")
        say(UIApplication.shared.isIdleTimerDisabled, "the screen stays awake"); let before = windows.count
        await wait(24); say(windows.count == before + 1 && windows.contains { $0.windowLevel > .alert }, "dark after a while without a touch: \(before) windows, now \(windows.count)"); picture("dark")
        remote.state.player?.paused = true; shaker.update(); say(UIApplication.shared.isIdleTimerDisabled, "a short break keeps it awake")
        remote.state.player = nil; shaker.update(); await wait(1); say(!shaker.isOn && !UIApplication.shared.isIdleTimerDisabled, "the film is over: the phone may sleep"); say(windows.count == before, "and is bright again")
        picture("after")
        remote.isOpen = false; remote.connected = nil; await wait(1)
    }
}
