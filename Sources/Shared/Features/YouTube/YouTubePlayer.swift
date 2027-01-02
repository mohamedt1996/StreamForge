#if os(iOS)
import SwiftUI
import AVFoundation
import WebKit

/// YouTube's own embedded player in a web view, used only through its IFrame API: it lists what a channel or
/// playlist has and plays it, with YouTube's controls, ads and branding as they are. Nothing may cover it, and
/// it never plays while it can't be seen.
@MainActor
@Observable
final class YouTubePlayer: NSObject {
    /// The videos of `list`; nil while YouTube is being asked.
    private(set) var videos: [String]?
    private(set) var list: String?
    /// The video in the player, by its place in `videos`; nil before the first one is chosen.
    private(set) var current: Int?
    private(set) var playing = false
    /// YouTube didn't load at all.
    private(set) var unreachable = false
    @ObservationIgnored let view: WKWebView
    @ObservationIgnored private let proxy = TrailerScriptProxy()

    init(_ follow: YouTubeFollow) {
        let config = WKWebViewConfiguration()
        config.allowsInlineMediaPlayback = true
        config.mediaTypesRequiringUserActionForPlayback = [] // playing starts from this app's own list
        config.allowsPictureInPictureMediaPlayback = false
        config.preferences.isElementFullscreenEnabled = true
        config.userContentController.add(proxy, name: "youtube")
        view = WKWebView(frame: .zero, configuration: config)
        list = follow.list
        super.init()
        view.isOpaque = false
        view.backgroundColor = .black
        view.scrollView.backgroundColor = .black
        view.scrollView.isScrollEnabled = false
        view.scrollView.contentInsetAdjustmentBehavior = .never
        view.navigationDelegate = self
        view.uiDelegate = self
        proxy.onMessage = { [weak self] in self?.told($0) }
        // The page carries the app's identity, which YouTube asks for: https://<bundle id>.
        let origin = TrailerWebPlayer.appOrigin
        view.loadHTMLString(YouTubePage.html(follow, origin: origin, post: "window.webkit.messageHandlers.youtube.postMessage"),
                            baseURL: URL(string: origin + "/"))
    }

    /// Another list in the same player: a channel's uploads or its live streams.
    func show(_ id: String) {
        guard id != list, YouTubeLink.isPlaylist(id) else { return }
        list = id
        videos = nil
        current = nil
        run("sfList('\(id)')")
    }

    func play(_ index: Int) {
        try? AVAudioSession.sharedInstance().setCategory(.playback, mode: .moviePlayback)
        current = index
        run("sfPlayAt(\(index))")
    }

    func pause() { run("sfPause()") }

    func stop() {
        proxy.onMessage = nil
        view.configuration.userContentController.removeScriptMessageHandler(forName: "youtube")
        view.stopLoading()
        view.loadHTMLString("", baseURL: nil)
        view.removeFromSuperview()
    }

    private func run(_ js: String) { view.evaluateJavaScript("try{\(js)}catch(e){}", completionHandler: nil) }

    private struct Message: Decodable { var t: String; var list: String?; var ids: [String]?; var s: Int?; var i: Int? }

    private func told(_ text: String) {
        guard let m = try? JSONDecoder().decode(Message.self, from: Data(text.utf8)) else { return }
        switch m.t {
        case "list":
            if m.list == list { videos = (m.ids ?? []).filter(YouTubeLink.isVideo) }
        case "state":
            playing = m.s == 1 || m.s == 3
            // A list goes on by itself. Before something plays, the player's place in the list says nothing.
            if playing, let i = m.i, i >= 0 { current = i }
        case "failed":
            unreachable = true
        default:
            break
        }
    }
}

extension YouTubePlayer: WKNavigationDelegate, WKUIDelegate {
    /// Only YouTube's links to itself ("Watch on YouTube") lead away from the page: in its app, or in Safari.
    func webView(_ webView: WKWebView, decidePolicyFor action: WKNavigationAction) async -> WKNavigationActionPolicy {
        guard action.targetFrame?.isMainFrame != false, let url = action.request.url, url.scheme == "https",
              url.host != URL(string: TrailerWebPlayer.appOrigin)?.host else { return .allow }
        Self.openOutside(url)
        return .cancel
    }

    func webView(_ webView: WKWebView, createWebViewWith configuration: WKWebViewConfiguration, for action: WKNavigationAction,
                 windowFeatures: WKWindowFeatures) -> WKWebView? {
        if let url = action.request.url { Self.openOutside(url) }
        return nil
    }

    func webViewWebContentProcessDidTerminate(_ webView: WKWebView) { unreachable = true }

    static func openOutside(_ url: URL) {
        let own = ["youtube.com", "www.youtube.com", "m.youtube.com", "youtu.be", "support.google.com", "policies.google.com", "accounts.google.com"]
        guard url.scheme == "https", own.contains(url.host ?? "") else { return }
        UIApplication.shared.open(url)
    }
}

/// Holds the player's web view, which stays the same when the page is turned.
private struct YouTubeSurface: UIViewRepresentable {
    let web: WKWebView

    func makeUIView(context: Context) -> UIView {
        let box = UIView()
        box.backgroundColor = .black
        return box
    }

    func updateUIView(_ box: UIView, context: Context) {
        guard web.superview !== box else { return }
        web.removeFromSuperview()
        web.frame = box.bounds
        web.autoresizingMask = [.flexibleWidth, .flexibleHeight]
        box.addSubview(web)
    }
}

/// One followed YouTube channel: YouTube's player, and the channel's videos and live streams below it, or next
/// to it where the screen is wider than high.
struct YouTubeView: View {
    let follow: YouTubeFollow
    @Environment(LibraryStore.self) private var library
    @Environment(\.scenePhase) private var scenePhase
    @State private var player: YouTubePlayer?
    private let info = YouTubeInfo.shared

    var body: some View {
        GeometryReader { geo in
            let wide = geo.size.width > geo.size.height
            let width = wide ? min(geo.size.width * 0.62, geo.size.height * 0.78 * 16 / 9) : geo.size.width
            // One layout whose direction changes, so the player isn't rebuilt when the phone is turned.
            let layout = wide ? AnyLayout(HStackLayout(alignment: .top, spacing: 12)) : AnyLayout(VStackLayout(spacing: 0))
            layout {
                screen.frame(width: width, height: width * 9 / 16)
                videos
            }
        }
        .screenBackground()
        .navigationTitle(info.name(follow))
        .navigationBarTitleDisplayMode(.inline)
        .toolbar {
            ToolbarItemGroup(placement: .primaryAction) {
                Button { if let page { YouTubePlayer.openOutside(page) } } label: { Label("Open in YouTube", systemImage: "arrow.up.forward.app") }
                let followed = library.youtube.contains { $0.id == follow.id }
                Button { library.followYouTube(YouTubeFollow(id: follow.id, name: info.name(follow)), !followed) } label: {
                    Label(followed ? "Unfollow" : "Follow", systemImage: followed ? "person.crop.circle.badge.minus" : "person.crop.circle.badge.plus")
                }
            }
        }
        .task { await info.load(follow.id) }
        .onAppear { if player == nil { player = YouTubePlayer(follow) } }
        .onDisappear { player?.stop(); player = nil }
        // YouTube's rules: nothing plays that can't be seen.
        .onChange(of: scenePhase) { if scenePhase == .background { player?.pause() } }
    }

    /// What is in the player, or the channel's page before something is.
    private var page: URL? {
        if let i = player?.current, let ids = player?.videos, ids.indices.contains(i) { return YouTubeFollow(id: ids[i]).page }
        return follow.page
    }

    private var screen: some View {
        ZStack {
            Color.black
            if player?.unreachable == true {
                Text("YouTube didn't load. Check the internet connection, then open this page again.")
                    .font(.subheadline).foregroundStyle(Theme.secondaryText).multilineTextAlignment(.center).padding()
            } else if let player {
                YouTubeSurface(web: player.view)
            }
        }
    }

    @ViewBuilder
    private var videos: some View {
        let ids = player?.videos
        let live = follow.liveList != nil && player?.list == follow.liveList
        ScrollView {
            LazyVStack(spacing: 8) {
                if let list = follow.list, let liveList = follow.liveList {
                    Picker("Videos", selection: Binding(get: { live }, set: { player?.show($0 ? liveList : list) })) {
                        Text("Videos").tag(false)
                        Text("Live streams").tag(true)
                    }
                    .pickerStyle(.segmented)
                    .padding(.vertical, 4)
                }
                if player?.unreachable == true {
                    EmptyView()
                } else if let ids {
                    if ids.isEmpty {
                        Text(live ? "This channel has no live streams." : "YouTube shows no videos here.")
                            .font(.subheadline).foregroundStyle(Theme.secondaryText).padding(24)
                    }
                    ForEach(Array(ids.enumerated()), id: \.offset) { i, id in
                        YouTubeVideoRow(id: id, current: i == player?.current) { player?.play(i) }
                    }
                } else {
                    ProgressView().padding(32)
                }
            }
            .padding(.horizontal, Theme.gutter)
            .padding(.vertical, 10)
        }
    }
}

private struct YouTubeVideoRow: View {
    let id: String
    let current: Bool
    let action: () -> Void
    private let info = YouTubeInfo.shared

    private func title(_ now: YouTubeInfo.Info?) -> String {
        guard let now else { return "" }
        if now.elsewhere { return "Its owner lets it play on YouTube only.".localizedUI }
        return now.title.isEmpty ? "YouTube video".localizedUI : now.title
    }

    var body: some View {
        let now = info.of(id)
        Button(action: action) {
            HStack(spacing: 12) {
                YouTubePicture(url: YouTubeInfo.thumbnail(id)).frame(width: 128, height: 72)
                VStack(alignment: .leading, spacing: 4) {
                    Text(title(now))
                        .font(.subheadline.weight(.semibold)).lineLimit(3).multilineTextAlignment(.leading)
                        .foregroundStyle(now?.elsewhere == true ? Theme.secondaryText : .white)
                    if current { Text("In the player").font(.caption).foregroundStyle(Theme.accent) }
                }
                Spacer(minLength: 0)
            }
            .padding(8)
            .background(current ? Theme.surfaceHigh : Theme.surface)
            .clipShape(RoundedRectangle(cornerRadius: 14, style: .continuous))
            .contentShape(Rectangle())
        }
        .buttonStyle(.plain)
        .task(id: id) { await info.load(id) }
    }
}

/// A 16:9 picture from YouTube.
struct YouTubePicture: View {
    let url: URL?

    var body: some View {
        AsyncImage(url: url) { $0.resizable().scaledToFill() } placeholder: { Theme.surfaceHigh }
            .frame(maxWidth: .infinity, maxHeight: .infinity)
            .clipShape(RoundedRectangle(cornerRadius: 8, style: .continuous))
    }
}
#endif
