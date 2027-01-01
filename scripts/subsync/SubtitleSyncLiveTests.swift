import XCTest
@testable import StreamForge

/// The real player with a film and a subtitle shifted on purpose, in the simulated Apple TV.
final class SubtitleSyncLiveTests: XCTestCase {
    @MainActor func testInThePlayer() async throws {
        let base = "http://127.0.0.1:8486/"
        for (film, sub) in [("a.mkv", "late.srt"), ("b.mp4", "late.srt"), ("c.ts", "late.srt"), ("a.mkv", "right.srt"), ("a.mkv", "pal.srt"), ("a.mkv", "wrong.srt")] {
            let player = MPVPlayer(options: .init(hwdec: "no")), sync = SubtitleSync(player: player)
            var said: [Double] = []
            sync.onMoved = { said.append($0) }
            player.load(URL(string: base + film)!, start: 60, tv: false, live: false)
            for _ in 0..<40 where (player.double("time-pos") ?? 0) < 60 { try await Task.sleep(for: .milliseconds(500)) }
            player.command("sub-add", base + sub, "select")
            let began = Date()
            var longest = 0.0, at = 0.0
            while Date().timeIntervalSince(began) < 80 {
                at = player.double("time-pos") ?? 0
                let t = Date()
                sync.tick(position: at, duration: player.double("duration") ?? 0, calm: true)
                longest = max(longest, Date().timeIntervalSince(t))
                if sync.state != .listening, sync.state != .off { break }
                try await Task.sleep(for: .seconds(1))
            }
            let want = switch sub { case "late.srt": "-3.7"; case "pal.srt": String(format: "%+.2f", at - (at * 24000 / 25025 - 2)); default: "0 or nothing" }
            print("SUBSYNC \(film) \(sub): \(sync.state) after \(String(format: "%.0f", Date().timeIntervalSince(began))) s at \(String(format: "%.0f", at)), shift \(String(format: "%+.2f", sync.shift)) (right: \(want)), sub-delay \(player.string("sub-delay") ?? "?"), said \(said), longest look \(String(format: "%.0f", longest * 1000)) ms, audio \(player.string("audio-params/channel-count") ?? "-")")
            if film == "a.mkv", sub == "late.srt" {
                // By hand, then lined up again: the hand's delay goes.
                sync.own = 2; sync.leave(); sync.again()
                for _ in 0..<15 where sync.state != .moved { sync.tick(position: player.double("time-pos") ?? 0, duration: player.double("duration") ?? 0, calm: true); try await Task.sleep(for: .milliseconds(500)) }
                print("SUBSYNC again after +2 by hand: \(sync.state), sub-delay \(player.string("sub-delay") ?? "?")")
                XCTAssertEqual(player.double("sub-delay") ?? 9, -3.7, accuracy: 0.3)
            }
            sync.undo()
            XCTAssertEqual(player.double("sub-delay") ?? 9, 0, accuracy: 0.001)
            player.shutdown()
        }
    }
}
