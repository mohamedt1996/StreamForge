import XCTest
import Libmpv
@testable import StreamForge

/// Opens every test channel with the app's real player library, the way the app does. Needs scripts/formats/site.py.
@MainActor
final class LivePlayerTests: XCTestCase {
    private static let site = "http://127.0.0.1:8099/"

    /// Nil when it plays, or what the player said.
    private func play(_ plan: LivePlan, seconds: Double = 14) -> String? {
        guard let mpv = mpv_create() else { return "no player" }
        defer { mpv_terminate_destroy(mpv) }
        for (k, v) in [("vo", "null"), ("ao", "null"), ("idle", "yes"), ("hwdec", "no"), ("cache", "yes"), ("network-timeout", "30"), ("keep-open", "yes"),
                       ("ytdl", "no"), ("cache-pause-initial", "yes"), ("demuxer-readahead-secs", "4"), ("user-agent", "StreamForge/1.0 (mpv)"),
                       ("stream-lavf-o", "reconnect=1,reconnect_streamed=1,reconnect_on_network_error=1,reconnect_delay_max=6")] { mpv_set_option_string(mpv, k, v) }
        guard mpv_initialize(mpv) >= 0 else { return "player didn't start" }
        let target = MPVPlayer.prepare(mpv, URL(string: plan.address)!, headers: [:], tv: true, plan: plan)
        var args: [UnsafePointer<CChar>?] = [UnsafePointer(strdup("loadfile")), UnsafePointer(strdup(target)), nil]
        mpv_command(mpv, &args)
        let end = Date().addingTimeInterval(seconds)
        while Date() < end {
            let event = mpv_wait_event(mpv, 0.1).pointee
            if event.event_id == MPV_EVENT_END_FILE, let info = event.data?.assumingMemoryBound(to: mpv_event_end_file.self).pointee,
               info.reason == MPV_END_FILE_REASON_ERROR { return String(cString: mpv_error_string(info.error)) }
            var at = 0.0
            if mpv_get_property(mpv, "time-pos", MPV_FORMAT_DOUBLE, &at) >= 0, at > 0.3 { return nil }
        }
        return "nothing shown"
    }

    private func open(_ address: String, channel: Int) async throws -> LivePlan {
        var plan = LivePlan(address: address)
        plan.channel = channel
        guard address.contains("/master/") else { return plan }
        let (data, response) = try await URLSession.shared.data(from: URL(string: address)!)
        guard case .master(let master)? = HLSMaster.parse(String(decoding: data, as: UTF8.self), base: response.url!) else { return plan }
        plan.master = master
        plan.slow = true
        plan.index = master.choose(4_000_000)
        plan.list = master.only(plan.index, language: "en", slow: true)
        if address.contains("cookie") { plan.headers = ["Cookie": "pass=1"] }
        return plan
    }

    private func label(_ plan: LivePlan) -> String {
        plan.whole ? "all" : plan.list == nil ? "as it is" : "\(plan.master?.variants[plan.index].height ?? 0)p"
    }

    func testEveryChannel() async throws {
        guard let text = try? String(contentsOf: URL(string: Self.site + "channels.txt")!, encoding: .utf8) else { throw XCTSkip("no test site") }
        try await ControlD.enable("p2")
        defer { ControlD.disable() }
        XCTAssertNotEqual(ControlD.playerProxy, "")
        var out: [String] = []
        for (number, line) in text.split(separator: "\n").enumerated() {
            let part = line.split(separator: " ").map(String.init)
            var plan = try await open(Self.site + part[2], channel: number)
            var tried = [label(plan)], finding: LiveCheck.Finding?
            var said = play(plan)
            while said != nil, plan.list != nil {
                let (next, why) = await LiveTuner.another(plan)
                if finding == nil, why.answer != .fine { finding = why }
                plan = next
                tried.append(label(plan))
                said = play(plan)
            }
            if said != nil, finding == nil { finding = await LiveTuner.why(plan) }
            let result = "\(part[0]) \(part[1]): \(said == nil ? "PLAYS" : "no (\(said!))") by \(tried.joined(separator: " > "))\(finding.map { ", " + $0.label } ?? "")"
            print("LIVE \(result)")
            out.append(result)
        }
        try? out.joined(separator: "\n").write(toFile: "/tmp/live-player.txt", atomically: true, encoding: .utf8)
        XCTAssertFalse(out.isEmpty)
    }
}
