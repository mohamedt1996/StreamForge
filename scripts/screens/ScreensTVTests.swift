import XCTest
@testable import StreamForge

/// The Apple TV app's pages, after the iPhone's: the server has an account and the playlist by then.
@MainActor
final class ScreensTVTests: ScreensCase {
    func testChannelFilter() async throws {
        let server = "http://127.0.0.1:8484", sync = ServerSync.shared
        if try await sync.setup(serverURL: server).setup.needsSetup {
            try await sync.createAccount(serverURL: server, username: "mohamed", password: "sample-password")
        } else {
            try await sync.signIn(serverURL: server, username: "mohamed", password: "sample-password")
        }
        try await channelFilter(server)
    }
}
