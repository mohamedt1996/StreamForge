import XCTest
@testable import StreamForge

/// The same cases as in the Android app's YouTubeTests.
@MainActor
final class YouTubeTests: XCTestCase {
    private let nasa = "UCLA_DiR1FfKNvjuUpBHmylQ"

    func testLinksToOneThing() {
        let same = [
            nasa: nasa,
            "  https://www.youtube.com/channel/\(nasa)  ": nasa,
            "youtube.com/channel/\(nasa)/streams": nasa,
            "https://m.youtube.com/channel/\(nasa)?si=abc": nasa,
            "https://www.youtube.com/playlist?list=UULA_DiR1FfKNvjuUpBHmylQ": nasa,
            "https://www.youtube.com/playlist?si=x&list=PL2aBZuCeDwlSfUjD-FZbsZJVVKvGVAzR9": "PL2aBZuCeDwlSfUjD-FZbsZJVVKvGVAzR9",
            "https://youtu.be/rDQq1ERybPI?si=abc": "rDQq1ERybPI",
            "https://www.youtube.com/watch?v=rDQq1ERybPI&t=10": "rDQq1ERybPI",
            "https://www.youtube.com/live/rDQq1ERybPI?feature=shared": "rDQq1ERybPI",
            "https://www.youtube.com/shorts/rDQq1ERybPI": "rDQq1ERybPI",
        ]
        for (text, id) in same { XCTAssertEqual(YouTubeLink.parse(text), .direct(id), text) }
    }

    func testNamesNeedLookingUp() {
        XCTAssertEqual(YouTubeLink.parse("@nasa"), .named(field: "forHandle", name: "@nasa"))
        XCTAssertEqual(YouTubeLink.parse("https://www.youtube.com/@aljazeera/streams?si=x"), .named(field: "forHandle", name: "@aljazeera"))
        XCTAssertEqual(YouTubeLink.parse("https://youtube.com/@%D9%82%D9%86%D8%A7%D8%A9"), .named(field: "forHandle", name: "@قناة"))
        XCTAssertEqual(YouTubeLink.parse("youtube.com/user/NASAtelevision"), .named(field: "forUsername", name: "NASAtelevision"))
    }

    func testEverythingElseIsRefused() {
        for text in ["", "nasa", "https://example.com/channel/\(nasa)", "https://youtube.com.example.com/watch?v=rDQq1ERybPI",
                     "https://someone@www.youtube.com/channel/\(nasa)", "javascript:alert(1)", "https://www.youtube.com/playlist?list=WL",
                     "https://www.youtube.com/playlist?list=RDrDQq1ERybPI", "https://www.youtube.com/watch?v=short", "https://www.youtube.com/",
                     "https://www.youtube.com/channel/UC'+alert(1)+'"] {
            XCTAssertNil(YouTubeLink.parse(text), text)
        }
        XCTAssertFalse(YouTubeLink.isID(nasa + "\n"))
    }

    func testWhatThePlayerOpens() {
        let channel = YouTubeFollow(id: nasa)
        XCTAssertEqual(channel.kind, .channel)
        XCTAssertEqual(channel.list, "UULA_DiR1FfKNvjuUpBHmylQ")
        XCTAssertEqual(channel.liveList, "UULVLA_DiR1FfKNvjuUpBHmylQ")
        XCTAssertTrue(YouTubeLink.isPlaylist(channel.liveList!))
        let video = YouTubeFollow(id: "rDQq1ERybPI")
        XCTAssertEqual(video.kind, .video)
        XCTAssertNil(video.list)
        XCTAssertEqual(URLComponents(url: YouTubeInfo.address(nasa)!, resolvingAgainstBaseURL: false)?.queryItems?.last?.value,
                       "https://www.youtube.com/playlist?list=UULA_DiR1FfKNvjuUpBHmylQ")
    }

    func testThePageNamesTheAppAndTakesNoForeignCode() {
        let page = YouTubePage.html(YouTubeFollow(id: nasa), origin: "https://com.mohamedt.streamforge", post: "told")
        XCTAssertTrue(page.contains("origin:'https://com.mohamedt.streamforge'"))
        XCTAssertTrue(page.contains("list='UULA_DiR1FfKNvjuUpBHmylQ',video=''"))
        XCTAssertFalse(page.contains("noreferrer") || page.contains("autoplay") || page.contains("controls:0"))
        XCTAssertEqual(YouTubePage.html(YouTubeFollow(id: "');alert(1);('"), origin: "", post: "told"), "")
    }

    /// Each profile follows its own, once, and a library from before YouTube still opens.
    func testFollowing() {
        let store = LibraryStore.shared, before = store.youtube
        defer { for f in store.youtube where !before.contains(f) { store.followYouTube(f, false) } }
        store.followYouTube(YouTubeFollow(id: nasa, name: "NASA"), true)
        store.syncFollowYouTube(YouTubeFollow(id: nasa, name: "Another name"), true, profile: store.profileID)
        XCTAssertEqual(store.youtube.filter { $0.id == nasa }.map(\.name), ["NASA"])
        let other = UUID()
        store.syncFollowYouTube(YouTubeFollow(id: "rDQq1ERybPI", name: "Launch"), true, profile: other)
        XCTAssertEqual(store.syncYouTube(for: other), [YouTubeFollow(id: "rDQq1ERybPI", name: "Launch")])
        XCTAssertFalse(store.youtube.contains { $0.id == "rDQq1ERybPI" })
        store.deleteLibrary(profileID: other)
        store.followYouTube(YouTubeFollow(id: nasa), false)
        XCTAssertFalse(store.youtube.contains { $0.id == nasa })
    }
}
