import Foundation
import Observation
import SwiftUI

/// Looks for a newer GitHub release: the app is sideloaded, so no store would tell the user.
@MainActor
@Observable
final class UpdateChecker {
    static let shared = UpdateChecker()
    static let page = URL(string: "https://github.com/mohamedt1996/StreamForge/releases/latest")!
    private static let api = URL(string: "https://api.github.com/repos/mohamedt1996/StreamForge/releases/latest")!

    /// Build number of a newer release.
    private(set) var available: Int?
    /// Same, until the user closed the message about it.
    private(set) var announced: Int?

    var enabled: Bool = UserDefaults.standard.object(forKey: "updates.enabled") as? Bool ?? true {
        didSet { UserDefaults.standard.set(enabled, forKey: "updates.enabled") }
    }

    private struct Release: Decodable { var tag_name: String }

    /// Releases are tagged v0.1.<build>; CI stamps the same number into the app.
    nonisolated static func build(ofTag tag: String) -> Int? {
        let parts = tag.split(separator: ".")
        guard tag.hasPrefix("v"), parts.count == 3 else { return nil }
        return Int(parts[2])
    }

    /// What the last manual check found, for Settings.
    private(set) var status: String?
    private(set) var isChecking = false

    /// Once at launch: tells about each new release a single time.
    func checkAtLaunch() async {
        // Local builds have no release number to compare.
        guard enabled, ownBuild > 1 else { return }
        available = (try? await latest()) ?? nil
        if let build = available, build > UserDefaults.standard.integer(forKey: "updates.seen") { announced = build }
    }

    /// Settings → About → Check for Updates.
    func check() async {
        guard !isChecking else { return }
        isChecking = true
        defer { isChecking = false }
        do {
            available = try await latest()
            status = available == nil ? "You have the latest version." : nil
        } catch {
            status = "Couldn't check: \(error.localizedDescription)"
        }
    }

    private var ownBuild: Int { Int(Bundle.main.object(forInfoDictionaryKey: "CFBundleVersion") as? String ?? "") ?? 0 }

    private func latest() async throws -> Int? {
        let data = try await HTTPClient.shared.data(Self.api)
        let release = try JSONDecoder().decode(Release.self, from: data)
        guard let build = Self.build(ofTag: release.tag_name), build > ownBuild else { return nil }
        return build
    }

    #if os(iOS)
    /// Apple only lets the app that sideloaded StreamForge replace it, so hand the release to it when it's
    /// installed (openURL reports false otherwise), else open the download page.
    func install(_ openURL: OpenURLAction) {
        let ipa = "https://github.com/mohamedt1996/StreamForge/releases/latest/download/StreamForge-unsigned.ipa"
        openURL(URL(string: "sidestore://install?url=\(ipa)")!) { opened in
            if opened { return }
            openURL(URL(string: "altstore://install?url=\(ipa)")!) { opened in
                if !opened { openURL(Self.page) }
            }
        }
    }
    #endif

    func dismiss() {
        if let announced { UserDefaults.standard.set(announced, forKey: "updates.seen") }
        announced = nil
    }
}

/// Tells once about each newer release.
struct UpdateAlert: ViewModifier {
    @Environment(\.openURL) private var openURL
    private var checker: UpdateChecker { .shared }

    func body(content: Content) -> some View {
        content
            .task {
                try? await Task.sleep(nanoseconds: 4_000_000_000) // Not while the app is still loading.
                await checker.checkAtLaunch()
            }
            .alert("Update available", isPresented: Binding(get: { checker.announced != nil }, set: { if !$0 { checker.dismiss() } })) {
                #if os(iOS)
                Button("Update") { checker.dismiss(); checker.install(openURL) }
                Button("Later", role: .cancel) { checker.dismiss() }
                #else
                Button("OK", role: .cancel) { checker.dismiss() }
                #endif
            } message: {
                Text("StreamForge build \(checker.announced ?? 0) is out. Get it from github.com/mohamedt1996/StreamForge/releases and install it the way you installed this one.")
            }
    }
}

/// Settings → About: check for a newer version, and get it.
struct UpdateRow: View {
    @Environment(\.openURL) private var openURL
    private var checker: UpdateChecker { .shared }

    var body: some View {
        if let build = checker.available {
            #if os(iOS)
            Button { checker.install(openURL) } label: { LabeledContent("Update now", value: "Build \(build)") }
            #else
            LabeledContent("Update available", value: "Build \(build) on github.com/mohamedt1996/StreamForge")
            #endif
        } else {
            Button { Task { await checker.check() } } label: {
                LabeledContent("Check for Updates", value: checker.isChecking ? "Checking…" : checker.status ?? "")
            }
        }
    }
}
