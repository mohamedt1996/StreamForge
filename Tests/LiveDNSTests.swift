import XCTest
import Libmpv
@testable import StreamForge

/// Channels with Control D's real "p2" filter, films without. Needs scripts/dnsbench/net.py as the Mac's DNS.
@MainActor
final class LiveDNSTests: XCTestCase {
    final class Player {
        let mpv: OpaquePointer
        init() {
            mpv = mpv_create()!
            for (k, v) in [("vo", "null"), ("ao", "null"), ("idle", "yes"), ("hwdec", "no"), ("cache", "yes"), ("network-timeout", "30"), ("keep-open", "yes"), ("ytdl", "no"),
                           ("stream-lavf-o", "reconnect=1,reconnect_streamed=1,reconnect_on_network_error=1,reconnect_delay_max=6")] { mpv_set_option_string(mpv, k, v) }
            mpv_initialize(mpv)
        }
        deinit { mpv_terminate_destroy(mpv) }
        func load(_ url: String, tv: Bool, plan: LivePlan? = nil) {
            let target = MPVPlayer.prepare(mpv, URL(string: url)!, headers: [:], tv: tv, plan: plan)
            var args: [UnsafePointer<CChar>?] = [UnsafePointer(strdup("loadfile")), UnsafePointer(strdup(target)), nil]
            mpv_command(mpv, &args)
        }
        var at: Double { var v = 0.0; return mpv_get_property(mpv, "time-pos", MPV_FORMAT_DOUBLE, &v) >= 0 ? v : 0 }
        func plays(_ seconds: Double = 20) async -> Bool {
            let end = Date().addingTimeInterval(seconds)
            while Date() < end { if at > 0.5 { return true }; try? await Task.sleep(nanoseconds: 100_000_000) }
            return false
        }
    }

    func testChannelsOnly() async throws {
        try await ControlD.enable("p2")
        defer { ControlD.disable() }
        var out: [String] = []
        func say(_ s: String) { print("LIVE \(s)"); out.append(s) }

        // A public channel with several qualities, through the app's own list like the app opens it.
        let address = "https://test-streams.mux.dev/x36xhzz/x36xhzz.m3u8"
        let config = URLSessionConfiguration.ephemeral
        ControlD.cover(config)
        XCTAssertEqual(config.proxyConfigurations.count, 1)
        let (data, response) = try await URLSession(configuration: config).data(from: URL(string: address)!)
        guard case .master(let master)? = HLSMaster.parse(String(decoding: data, as: UTF8.self), base: response.url!) else { return XCTFail("no list") }
        var plan = LivePlan(address: address)
        plan.master = master
        plan.index = master.choose(4_000_000)
        plan.list = master.only(plan.index, language: "en", slow: true)
        let channel = Player()
        channel.load(address, tv: true, plan: plan)
        let on = await channel.plays()
        say("channel in the app's own list: \(on ? "plays" : "DOESN'T PLAY")")
        XCTAssertTrue(on)
        let whole = Player()
        whole.load(address, tv: true)
        let wholeOn = await whole.plays()
        say("channel at its address: \(wholeOn ? "plays" : "DOESN'T PLAY")")
        XCTAssertTrue(wholeOn)

        let before = channel.at
        for name in ["doubleclick.net", "film.sfbench.example.com"] {
            let film = Player(), other = Player()
            film.load("http://\(name):8099/plain.mp4", tv: false)
            other.load("http://\(name):8099/h264-ts/i.m3u8", tv: true)
            let filmOn = await film.plays(), otherOn = await other.plays(8)
            say("\(name): as a film \(filmOn ? "plays" : "DOESN'T PLAY"), as a channel \(otherOn ? "PLAYS" : "is stopped")")
            XCTAssertTrue(filmOn); XCTAssertFalse(otherOn)
        }
        say("the channel went on for \(Int(channel.at - before)) s meanwhile")
        XCTAssertGreaterThan(channel.at - before, 5)
        let found = await ControlDCheck.diagnose(URL(string: "http://doubleclick.net:8099/h264-ts/i.m3u8")!, with: ControlD.active!)
        say("the check says: \(found?.text ?? "nothing")")
        XCTAssertEqual(found, .blocked("doubleclick.net"))

        ControlD.pause()
        let free = Player()
        free.load("http://doubleclick.net:8099/h264-ts/i.m3u8", tv: true)
        let freeOn = await free.plays()
        say("Play without Control D: \(freeOn ? "plays" : "DOESN'T PLAY")")
        XCTAssertTrue(freeOn)
        try? out.joined(separator: "\n").write(toFile: "/tmp/live-dns.txt", atomically: true, encoding: .utf8)
    }
}
