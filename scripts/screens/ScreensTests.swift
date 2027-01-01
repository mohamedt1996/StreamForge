import XCTest
import SwiftUI
import WebKit
@testable import StreamForge

/// Bench only: real YouTube channels on the iPhone.
@MainActor
final class ScreensTests: ScreensCase {
    private let nasa = YouTubeFollow(id: "UCLA_DiR1FfKNvjuUpBHmylQ", name: "NASA")
    private let aj = "UCfiwzLy-8yKzIbsmZTzxDgw"

    private struct Box: UIViewRepresentable {
        let web: WKWebView
        func makeUIView(context: Context) -> WKWebView { web }
        func updateUIView(_ web: WKWebView, context: Context) {}
    }

    func testPlayer() async throws {
        let p = YouTubePlayer(nasa)
        let pictures = Task { await page("player-cued", seconds: 14, Box(web: p.view).frame(width: 390, height: 219)) }
        for _ in 0..<60 where p.videos == nil && !p.unreachable { await wait(0.5) }
        print("LIVE list", p.videos?.count ?? -1, p.videos?.prefix(4) ?? [], "unreachable", p.unreachable)
        XCTAssertGreaterThan(p.videos?.count ?? 0, 10)
        await pictures.value
        let playing = Task { await page("player-playing", seconds: 14, Box(web: p.view).frame(width: 390, height: 219)) }
        await wait(1); p.play(1); await wait(10)
        print("LIVE playing", p.playing, p.current ?? -1)
        await playing.value
        p.show(nasa.liveList!)
        for _ in 0..<40 where p.videos == nil { await wait(0.5) }
        print("LIVE streams", p.videos?.count ?? -1)
        XCTAssertNotNil(p.videos)
        p.stop()
    }

    func testPages() async throws {
        let server = "http://127.0.0.1:8484", sync = ServerSync.shared, library = LibraryStore.shared
        try await sync.createAccount(serverURL: server, username: "mohamed", password: "sample-password")
        await page("live-empty", seconds: 3, LiveTVView())
        do { _ = try await YouTubeInfo.shared.find("@nasa"); XCTFail("found a name without a key") }
        catch let e as YouTubeInfo.Problem { print("LIVE name:", e.errorDescription ?? "") }
        let found = try await YouTubeInfo.shared.find("https://www.youtube.com/channel/" + nasa.id)
        XCTAssertEqual(found.name, "NASA")
        library.followYouTube(found, true)
        await wait(8)
        func call(_ method: String, _ path: String, _ body: [String: Any]? = nil, _ token: String = "") async throws -> [String: Any] {
            var r = URLRequest(url: URL(string: server + path)!); r.httpMethod = method
            r.setValue("application/json", forHTTPHeaderField: "Content-Type"); if !token.isEmpty { r.setValue("Bearer " + token, forHTTPHeaderField: "Authorization") }
            if let body { r.httpBody = try JSONSerialization.data(withJSONObject: body) }
            return try JSONSerialization.jsonObject(with: try await URLSession.shared.data(for: r).0) as? [String: Any] ?? [:]
        }
        let token = try await call("POST", "/api/auth/login", ["username": "mohamed", "password": "sample-password",
            "device": ["id": UUID().uuidString.lowercased(), "name": "Other", "platform": "web", "model": "", "appVersion": ""]])["token"] as? String ?? ""
        func follows() async throws -> [[String: Any]] {
            (try await call("GET", "/api/sync?since=0", nil, token)["records"] as? [[String: Any]] ?? []).filter { $0["collection"] as? String == "youtube" }
        }
        let sent = try await follows()
        print("LIVE sent", sent)
        XCTAssertEqual(sent.map { $0["id"] as? String }, ["default|" + nasa.id])
        _ = try await call("POST", "/api/sync", ["records": [["collection": "youtube", "id": "default|" + aj, "data": ["profile": "default", "id": aj, "name": "Al Jazeera"],
            "deleted": false, "updatedAt": Int(Date().timeIntervalSince1970 * 1000)]]], token)
        for _ in 0..<40 where library.youtube.count < 2 { await wait(0.5) }
        XCTAssertEqual(library.youtube.map(\.id), [nasa.id, aj])
        await page("live-list", seconds: 6, LiveTVView())
        await page("follow", seconds: 3, YouTubeFollowSheet())
        await page("channel", seconds: 20, YouTubeView(follow: nasa))
        library.followYouTube(nasa, false)
        await wait(8)
        let after = try await follows()
        XCTAssertEqual(after.first { $0["id"] as? String == "default|" + nasa.id }?["deleted"] as? Bool, true)
    }
}
