import SwiftUI
import AVFoundation
import UIKit
#if os(iOS)
import WebKit
#endif

// Netflix-style hero trailers.
//
// The hero shows its backdrop first; after `TrailerPolicy.startDelay` (if autoplay is allowed
// and the hero is on screen) a muted trailer fades in over it, edge to edge with no player
// chrome. It pauses whenever the host says it isn't active (scrolled away, app in background,
// a player or sheet on top, page left) and resumes when it is again. When it ends it fades
// back to the artwork and offers a replay button (iOS). Unmuting lasts for the session.
//
// Trailers are YouTube only (every failure is silent and moves on to the next):
//   1. The user's optional Invidious instance, which plays the YouTube trailer natively.
//   2. iOS: the YouTube embed, trying each trailer id in turn.
// tvOS has no WebKit, so it uses Invidious only.

// MARK: - Policy

@MainActor
enum TrailerPolicy {
    /// Setting on, not on cellular / Low Data Mode, not a kids profile.
    static var allowsAutoplay: Bool {
        AppSettings.shared.values.trailerAutoplay && NetworkStatus.shared.allowsAutoplayMedia && !ProfileStore.shared.isKidsMode
    }
    /// Backdrop-only time before the trailer starts.
    nonisolated static let startDelay: TimeInterval = 2.5
    /// Crossfade between artwork and video.
    nonisolated static let fade: Double = 0.5
    /// Title / meta changes that accompany the crossfade: quick, so the header never feels laggy.
    nonisolated static var titleAnimation: Animation { .spring(response: 0.32, dampingFraction: 0.9) }
    /// Give up on a source that hasn't produced frames after this much (on-screen) time.
    nonisolated static let loadTimeout: TimeInterval = 15
    /// Unmuting sticks for the rest of the session (never persisted: a relaunch starts silent).
    static var sessionPrefersSound = false
}

/// Muted trailers must not stop the user's music or podcast; sound only when they unmute.
@MainActor
enum TrailerAudio {
    static func prepare(muted: Bool) {
        // The main player owns the session while it is up (trailers are paused then anyway).
        guard PlayerCoordinator.shared.current == nil, PlayerCoordinator.shared.multiview == nil else { return }
        #if os(iOS)
        // Nor while the TV's film is heard here.
        guard !FilmListener.shared.isOn else { return }
        #endif
        // The radio goes on under a silent trailer, also with the screen off, and pauses for one with sound.
        if RadioPlayer.shared.isPlaying {
            if muted { return }
            RadioPlayer.shared.pause()
        }
        let session = AVAudioSession.sharedInstance()
        if muted {
            try? session.setCategory(.ambient, mode: .default, options: [])
        } else {
            try? session.setCategory(.playback, mode: .moviePlayback)
            try? session.setActive(true)
        }
    }
}

// MARK: - Invidious

/// Looks up a direct MP4 stream for a YouTube trailer on a user-chosen Invidious instance
/// (`GET /api/v1/videos/{id}`), proxied through the instance (`local=true`) so it plays anywhere.
enum InvidiousTrailer {
    private struct Video: Decodable {
        struct Format: Decodable {
            var url: String?
            var container: String?
            var resolution: String?
            var type: String?
        }
        var formatStreams: [Format]?
    }

    static func streamURL(instance: String, youtubeKey: String) async -> URL? {
        guard let base = URL.normalizedBase(instance) else { return nil }
        let key = youtubeKey.addingPercentEncoding(withAllowedCharacters: .alphanumerics.union(CharacterSet(charactersIn: "-_"))) ?? youtubeKey
        let url = base.appendingRawPath("api/v1/videos/\(key)").appendingQuery(["local": "true"])
        var req = URLRequest(url: url, timeoutInterval: 8)
        req.setValue("application/json", forHTTPHeaderField: "Accept")
        guard let result = try? await URLSession.shared.data(for: req),
              let http = result.1 as? HTTPURLResponse, (200..<300).contains(http.statusCode),
              let video = try? JSONDecoder().decode(Video.self, from: result.0) else { return nil }
        func height(_ f: Video.Format) -> Int { Int((f.resolution ?? "").filter(\.isNumber)) ?? 0 }
        let mp4 = (video.formatStreams ?? []).filter {
            $0.url != nil && (($0.container ?? "").lowercased() == "mp4" || ($0.type ?? "").lowercased().contains("mp4"))
        }
        // Muxed (audio + video) streams only, so unmuting works; best resolution up to 1080p.
        guard let best = mp4.filter({ height($0) <= 1080 }).max(by: { height($0) < height($1) }) ?? mp4.first,
              let raw = best.url else { return nil }
        return URL(string: raw, relativeTo: base)?.absoluteURL
    }
}

// MARK: - Controller

@MainActor
@Observable
final class TrailerController {
    enum Phase: Equatable {
        /// Showing the artwork (waiting for the delay, or nothing to play yet).
        case idle
        /// A source is warming up behind the artwork.
        case loading
        /// The video covers the artwork (possibly paused while the hero is inactive).
        case playing
        /// Finished and faded back to the artwork; can be replayed.
        case ended
        /// Every source failed: stay on the artwork quietly.
        case unavailable
    }

    private(set) var phase: Phase = .idle
    private(set) var isMuted = true
    private(set) var player: AVPlayer?
    /// The iOS web player's view (kept platform-neutral so observation always tracks it).
    private(set) var webView: UIView?

    /// True while the video should be visible over the artwork.
    var isRevealed: Bool { phase == .playing }

    private enum Candidate {
        case invidious(key: String, instance: String)
        #if os(iOS)
        case web(keys: [String])
        /// Backup after YouTube: a known IMDb video, or a lookup on the title's IMDb page.
        case imdb(String)
        case imdbLookup(String)
        #endif
    }

    #if os(iOS)
    @ObservationIgnored private var web: TrailerWebPlayer?
    #endif
    @ObservationIgnored private var sources: [TrailerSource] = []
    @ObservationIgnored private var sourceGeneration = 0
    @ObservationIgnored private var active = false
    @ObservationIgnored private var candidates: [Candidate] = []
    @ObservationIgnored private var startTask: Task<Void, Never>?
    @ObservationIgnored private var resolveTask: Task<Void, Never>?
    @ObservationIgnored private var monitorTask: Task<Void, Never>?
    /// Give up on the current source after this much on-screen loading time. YouTube gets less,
    /// so the IMDb backup starts quickly when YouTube won't play.
    @ObservationIgnored private var candidateTimeout: TimeInterval = TrailerPolicy.loadTimeout
    /// On-screen time spent loading the current source.
    @ObservationIgnored private var loadingTime: TimeInterval = 0
    /// iOS web source: when YouTube reported "playing" (revealed a moment later, after its overlay fades).
    @ObservationIgnored private var webPlayingSince: Date?
    /// Bumped on every reset so late callbacks from an old source are ignored.
    @ObservationIgnored private var generation = 0

    init() {}

    // MARK: Host API

    /// Trailer ids for the current title, best first. New ids reset everything; the trailer
    /// starts `delay` seconds later if the hero is active by then.
    func setKeys(_ newKeys: [String], delay: TimeInterval = TrailerPolicy.startDelay) {
        setSources(newKeys.compactMap(TrailerSource.parse), delay: delay)
    }

    func setSources(_ newSources: [TrailerSource], delay: TimeInterval = TrailerPolicy.startDelay) {
        let cleaned = TrailerSource.ordered(newSources)
        guard cleaned != sources else { return }
        reset()
        sources = cleaned
        scheduleStart(after: delay)
    }

    func playManually() {
        active = true
        guard !sources.isEmpty else { phase = .unavailable; return }
        if phase == .ended { replay(); return }
        startTask?.cancel(); startTask = nil
        if phase == .idle || phase == .unavailable { begin() } else { resumePlayback() }
    }

    /// Whether the hero is on screen and uncovered (and autoplay is allowed). Pauses/resumes.
    func setActive(_ value: Bool) {
        guard value != active else { return }
        active = value
        if value {
            switch phase {
            case .idle: scheduleStart(after: TrailerPolicy.startDelay)
            case .loading, .playing: resumePlayback()
            case .ended, .unavailable: break
            }
        } else {
            startTask?.cancel()
            startTask = nil
            pausePlayback()
        }
    }

    func toggleMute() {
        isMuted.toggle()
        TrailerPolicy.sessionPrefersSound = !isMuted
        TrailerAudio.prepare(muted: isMuted)
        player?.isMuted = isMuted
        #if os(iOS)
        web?.setMuted(isMuted)
        #endif
    }

    func replay() {
        guard phase == .ended else { return }
        isMuted = !TrailerPolicy.sessionPrefersSound
        loadingTime = 0
        webPlayingSince = nil
        if let player {
            player.isMuted = isMuted
            player.seek(to: .zero)
            phase = .loading
            if active { TrailerAudio.prepare(muted: isMuted); player.play() }
            startMonitor()
            return
        }
        #if os(iOS)
        if let web {
            web.setMuted(isMuted)
            phase = .loading
            web.replay()
            if !active { web.pause() } else { TrailerAudio.prepare(muted: isMuted) }
            startMonitor()
            return
        }
        #endif
        phase = .idle
        scheduleStart(after: 0)
    }

    /// Drops any player and returns to the artwork.
    func reset() {
        generation += 1
        startTask?.cancel(); startTask = nil
        resolveTask?.cancel(); resolveTask = nil
        monitorTask?.cancel(); monitorTask = nil
        candidates = []
        dropSources()
        loadingTime = 0
        webPlayingSince = nil
        sources = []
        phase = .idle
    }

    // MARK: Start

    private func scheduleStart(after delay: TimeInterval) {
        guard active, phase == .idle, !sources.isEmpty, startTask == nil else { return }
        let gen = generation
        startTask = Task { [weak self] in
            if delay > 0 { try? await Task.sleep(nanoseconds: UInt64(delay * 1_000_000_000)) }
            guard let self, !Task.isCancelled, self.generation == gen else { return }
            self.startTask = nil
            guard self.active, self.phase == .idle, TrailerPolicy.allowsAutoplay else { return }
            self.begin()
        }
    }

    private func begin() {
        phase = .loading
        isMuted = !TrailerPolicy.sessionPrefersSound
        var list: [Candidate] = []
        let keys = sources.compactMap(\.youTubeKey)
        let instance = AppSettings.shared.values.invidiousInstance
        if !instance.isEmpty {
            list += keys.prefix(3).map { Candidate.invidious(key: $0, instance: instance) }
        }
        #if os(iOS)
        // YouTube first, IMDb as the backup.
        if !keys.isEmpty { list.append(.web(keys: Array(keys.prefix(4)))) }
        for source in sources {
            switch source {
            case .imdb(let id): list.append(.imdb(id))
            case .imdbTitle(let id): list.append(.imdbLookup(id))
            case .youtube: break
            }
        }
        #endif
        candidates = list
        startMonitor()
        advance()
    }

    /// Tries the next source, or gives up quietly.
    private func advance() {
        dropSources()
        loadingTime = 0
        webPlayingSince = nil
        guard phase == .loading else { return }
        guard !candidates.isEmpty else {
            phase = .unavailable
            monitorTask?.cancel(); monitorTask = nil
            return
        }
        let next = candidates.removeFirst()
        candidateTimeout = TrailerPolicy.loadTimeout
        switch next {
        case .invidious(let key, let instance):
            let gen = sourceGeneration
            resolveTask = Task { [weak self] in
                let url = await InvidiousTrailer.streamURL(instance: instance, youtubeKey: key)
                guard let self, !Task.isCancelled, self.sourceGeneration == gen, self.phase == .loading else { return }
                self.resolveTask = nil
                if let url { self.startNative(url) } else { self.advance() }
            }
        #if os(iOS)
        case .web(let keys):
            candidateTimeout = 9
            startWeb(keys)
        case .imdb(let id):
            startWeb([], imdbVideoID: id)
        case .imdbLookup(let titleID):
            let gen = sourceGeneration
            resolveTask = Task { [weak self] in
                let videoID = await IMDbTrailerResolver.videoID(imdbID: titleID)
                guard let self, !Task.isCancelled, self.sourceGeneration == gen, self.phase == .loading else { return }
                self.resolveTask = nil
                if let videoID { self.startWeb([], imdbVideoID: videoID) } else { self.advance() }
            }
        #endif
        }
    }

    private func startNative(_ url: URL) {
        let item = AVPlayerItem(url: url)
        item.preferredForwardBufferDuration = 5
        let p = AVPlayer(playerItem: item)
        p.isMuted = isMuted
        p.preventsDisplaySleepDuringVideoPlayback = false
        p.allowsExternalPlayback = false
        player = p
        if active {
            TrailerAudio.prepare(muted: isMuted)
            p.play()
        }
    }

    #if os(iOS)
    private func startWeb(_ keys: [String], imdbVideoID: String? = nil) {
        let gen = sourceGeneration
        let w = TrailerWebPlayer(keys: keys, imdbVideoID: imdbVideoID, muted: isMuted, active: active) { [weak self] event in
            guard let self, self.sourceGeneration == gen else { return }
            self.handle(event)
        }
        web = w
        webView = w.view
        if !active { w.pause() } else { TrailerAudio.prepare(muted: isMuted) }
    }

    private func handle(_ event: TrailerWebPlayer.Event) {
        switch event {
        case .playing:
            if phase == .loading, webPlayingSince == nil { webPlayingSince = Date() }
            if !active { web?.pause() }
        case .ended:
            if phase == .playing || phase == .loading { finish() }
        case .failed:
            if phase == .loading || phase == .playing { phase = .loading; advance() }
        }
    }
    #endif

    // MARK: Playback state

    private func pausePlayback() {
        player?.pause()
        #if os(iOS)
        web?.pause()
        #endif
    }

    private func resumePlayback() {
        guard phase == .loading || phase == .playing else { return }
        if player != nil || hasWeb { TrailerAudio.prepare(muted: isMuted) }
        player?.play()
        #if os(iOS)
        web?.play()
        #endif
    }

    private var hasWeb: Bool { webView != nil }

    private func finish() {
        phase = .ended
        pausePlayback()
        monitorTask?.cancel(); monitorTask = nil
    }

    private func dropSources() {
        sourceGeneration += 1
        resolveTask?.cancel(); resolveTask = nil
        player?.pause()
        player = nil
        #if os(iOS)
        web?.stop()
        web = nil
        #endif
        webView = nil
    }

    // MARK: Monitor

    /// Polls the current source four times a second: reveal once frames flow, fade out at the
    /// end, move on when a source fails or never starts. Holds the controller weakly, so it
    /// stops by itself when the page goes away.
    private func startMonitor() {
        monitorTask?.cancel()
        let gen = generation
        monitorTask = Task { [weak self] in
            while !Task.isCancelled {
                try? await Task.sleep(nanoseconds: 250_000_000)
                guard let self, self.generation == gen else { return }
                if !self.tick(interval: 0.25) { return }
            }
        }
    }

    /// Returns false when monitoring can stop.
    private func tick(interval: TimeInterval) -> Bool {
        switch phase {
        case .idle, .ended, .unavailable:
            return false
        case .loading:
            if active { loadingTime += interval }
            if let p = player, let item = p.currentItem {
                if item.status == .failed { advance(); return phase == .loading }
                let t = p.currentTime().seconds
                // `t < 5` ignores the stale end position right after a replay's seek.
                if t.isFinite, t > 0.25, t < 5 {
                    phase = .playing
                    return true
                }
            }
            if webView != nil, let since = webPlayingSince, Date().timeIntervalSince(since) > 1.0 {
                // Brief startup crossfade; provider branding may still appear.
                phase = .playing
                return true
            }
            if loadingTime > candidateTimeout { advance(); return phase == .loading }
            return true
        case .playing:
            if let p = player, let item = p.currentItem {
                if item.status == .failed { phase = .loading; advance(); return phase == .loading }
                let t = p.currentTime().seconds
                let d = item.duration.seconds
                // Fade out just before the end, like Netflix (never show a frozen last frame).
                if d.isFinite, d > 1, t.isFinite, t >= d - 0.4 { finish(); return false }
            }
            return true
        }
    }
}

// MARK: - Native surface (AVPlayer)

final class TrailerPlayerView: UIView {
    override class var layerClass: AnyClass { AVPlayerLayer.self }
    var playerLayer: AVPlayerLayer { layer as! AVPlayerLayer }

    override init(frame: CGRect) {
        super.init(frame: frame)
        backgroundColor = .clear
        isUserInteractionEnabled = false
        #if os(iOS)
        // Keep the whole trailer inside the live iPhone / iPad container.
        backgroundColor = .black
        playerLayer.videoGravity = .resizeAspect
        #else
        playerLayer.videoGravity = .resizeAspectFill
        #endif
    }

    required init?(coder: NSCoder) { fatalError() }
}

struct TrailerPlayerSurface: UIViewRepresentable {
    let player: AVPlayer
    func makeUIView(context: Context) -> TrailerPlayerView {
        let view = TrailerPlayerView(frame: .zero)
        view.playerLayer.player = player
        return view
    }
    func updateUIView(_ uiView: TrailerPlayerView, context: Context) {
        if uiView.playerLayer.player !== player { uiView.playerLayer.player = player }
    }
    static func dismantleUIView(_ uiView: TrailerPlayerView, coordinator: ()) {
        uiView.playerLayer.player = nil
    }
}

// MARK: - Web surface (iOS)

#if os(iOS)
/// YouTube trailer without chrome: no controls, no taps, sized to fit, and faded out before
/// YouTube's end screen. Tries each id in turn when one is unavailable.
///
/// The WebView opens YouTube's own embed page (youtube-nocookie.com/embed/<id>) directly, with the
/// app's identity (https://<bundle id>) as the HTTP Referer, which is YouTube's documented way for
/// app WebViews ("Required Minimum Functionality": loadRequest + Referer header). A small script
/// injected into that page drives its <video> element (play / pause / mute / replay / end /
/// failure). Earlier builds wrapped the player in a local HTML page using the iframe API; YouTube
/// rejected that page's identity and its player messages never arrived, so nothing played.
@MainActor
final class TrailerWebPlayer {
    enum Event { case playing, ended, failed }

    let view: WKWebView
    private let proxy: TrailerScriptProxy
    private let keys: [String]
    private var index = 0
    private var muted: Bool
    private var active: Bool
    private let onEvent: (Event) -> Void

    /// Set for the IMDb backup: plays that IMDb video's embed page instead of YouTube.
    private let imdbVideoID: String?

    init(keys: [String], imdbVideoID: String? = nil, muted: Bool, active: Bool = true, onEvent: @escaping (Event) -> Void) {
        let proxy = TrailerScriptProxy()
        let config = WKWebViewConfiguration()
        config.allowsInlineMediaPlayback = true
        config.mediaTypesRequiringUserActionForPlayback = []
        config.allowsPictureInPictureMediaPlayback = false
        config.allowsAirPlayForMediaPlayback = false
        // Present as Mobile Safari (the embed page serves its regular mobile player to it).
        config.applicationNameForUserAgent = "Version/18.0 Mobile/15E148 Safari/604.1"
        config.userContentController.add(proxy, name: "trailer")
        let web = WKWebView(frame: .zero, configuration: config)
        web.isOpaque = false
        web.backgroundColor = .black
        web.scrollView.backgroundColor = .black
        web.scrollView.isScrollEnabled = false
        web.scrollView.contentInsetAdjustmentBehavior = .never
        web.isUserInteractionEnabled = false
        web.accessibilityElementsHidden = true
        self.view = web
        self.proxy = proxy
        self.keys = Self.safeKeys(keys)
        self.imdbVideoID = imdbVideoID.flatMap { id in id.hasPrefix("vi") && id.dropFirst(2).allSatisfy(\.isNumber) ? id : nil }
        self.muted = muted
        self.active = active
        self.onEvent = onEvent
        proxy.onMessage = { [weak self] message in
            guard let self else { return }
            switch message {
            case "playing": self.onEvent(.playing)
            case "ended": self.onEvent(.ended)
            case "failed": self.next()
            default: break
            }
        }
        loadCurrent()
    }

    func play() { active = true; run("sfPlay()") }
    func pause() { active = false; run("sfPause()") }
    func replay() { active = true; run("sfReplay()") }
    func setMuted(_ muted: Bool) { self.muted = muted; run("sfMute(\(muted ? "true" : "false"))") }

    func stop() {
        proxy.onMessage = nil
        view.evaluateJavaScript("try{sfPause()}catch(e){}", completionHandler: nil)
        view.configuration.userContentController.removeScriptMessageHandler(forName: "trailer")
        view.configuration.userContentController.removeAllUserScripts()
        view.stopLoading()
        view.loadHTMLString("", baseURL: nil)
        view.removeFromSuperview()
    }

    private func run(_ js: String) {
        view.evaluateJavaScript("try{\(js)}catch(e){}", completionHandler: nil)
    }

    /// The current id failed (unavailable, embedding disabled, error screen): try the next one.
    private func next() {
        if imdbVideoID != nil { onEvent(.failed); return }
        index += 1
        if index < keys.count { loadCurrent() } else { onEvent(.failed) }
    }

    private func loadCurrent() {
        if let id = imdbVideoID, let url = URL(string: "https://www.imdb.com/video/embed/\(id)/") {
            // IMDb backup (as in earlier builds): its embed page, driven by imdbScript.
            let scripts = view.configuration.userContentController
            scripts.removeAllUserScripts()
            scripts.addUserScript(WKUserScript(source: Self.imdbScript(muted: muted, active: active),
                                               injectionTime: .atDocumentStart, forMainFrameOnly: false))
            view.load(URLRequest(url: url, timeoutInterval: 10))
            return
        }
        guard index < keys.count, let url = Self.embedURL(key: keys[index]) else {
            onEvent(.failed)
            return
        }
        let scripts = view.configuration.userContentController
        scripts.removeAllUserScripts()
        scripts.addUserScript(WKUserScript(source: Self.bridgeScript(muted: muted, active: active),
                                           injectionTime: .atDocumentEnd, forMainFrameOnly: true))
        var request = URLRequest(url: url, timeoutInterval: 12)
        request.setValue(Self.appOrigin + "/", forHTTPHeaderField: "Referer")
        view.load(request)
    }

    /// `https://com.mohamedt.streamforge`: the app's identity for YouTube's embedded player.
    static var appOrigin: String {
        "https://" + (Bundle.main.bundleIdentifier ?? "com.mohamedt.streamforge").lowercased()
    }

    static func safeKeys(_ keys: [String]) -> [String] {
        keys.map { $0.filter { $0.isASCII && ($0.isLetter || $0.isNumber || $0 == "-" || $0 == "_") } }.filter { !$0.isEmpty }
    }

    /// Chrome-less, muted, inline autoplay of one video on YouTube's privacy-enhanced embed page.
    static func embedURL(key: String) -> URL? {
        guard let id = safeKeys([key]).first else { return nil }
        var c = URLComponents(string: "https://www.youtube-nocookie.com/embed/\(id)")
        c?.queryItems = [
            "autoplay=1", "mute=1", "controls=0", "playsinline=1", "rel=0", "iv_load_policy=3",
            "disablekb=1", "fs=0", "cc_load_policy=0", "modestbranding=1", "enablejsapi=1",
        ].map { pair in
            let parts = pair.split(separator: "=", maxSplits: 1).map(String.init)
            return URLQueryItem(name: parts[0], value: parts[1])
        } + [URLQueryItem(name: "origin", value: appOrigin), URLQueryItem(name: "widget_referrer", value: appOrigin)]
        return c?.url
    }

    /// Controls standard media elements without deleting or masking IMDb's UI. Consent or
    /// blocked playback never reports ready, so the controller times out to the next source.
    static func imdbScript(muted: Bool, active: Bool) -> String {
        let token = UUID().uuidString
        return """
        (function(){
          var token='\(token)',want=\(active ? "true" : "false"),muted=\(muted ? "true" : "false"),done=false;
          var attached=new WeakSet();
          function post(m){try{window.webkit.messageHandlers.trailer.postMessage(m);}catch(e){}}
          function videos(){return Array.from(document.querySelectorAll('video'));}
          function play(v){var p=v.play();if(p&&p.catch)p.catch(function(){});}
          function apply(action,value){
            if(action==='play')want=true;
            if(action==='pause')want=false;
            if(action==='mute')muted=value;
            if(action==='replay'){done=false;want=true;}
            videos().forEach(function(v){
              v.muted=muted;v.playsInline=true;
              if(action==='replay')try{v.currentTime=0;}catch(e){}
              if(want&&!done)play(v);else v.pause();
            });
            for(var i=0;i<window.frames.length;i++){
              try{window.frames[i].postMessage({sfTrailer:token,action:action,value:value},'*');}catch(e){}
            }
          }
          window.addEventListener('message',function(e){
            if(e.source!==window.parent||!e.data||e.data.sfTrailer!==token)return;
            apply(e.data.action,e.data.value);
          });
          window.sfPlay=function(){apply('play');};
          window.sfPause=function(){apply('pause');};
          window.sfMute=function(m){apply('mute',m);};
          window.sfReplay=function(){apply('replay');};
          function attach(){videos().forEach(function(v){
            if(attached.has(v))return;attached.add(v);
            v.muted=muted;v.playsInline=true;
            v.addEventListener('playing',function(){if(!want||done){v.pause();return;}post('playing');});
            v.addEventListener('ended',function(){done=true;post('ended');});
            v.addEventListener('error',function(){post('failed');});
            if(want&&!done)play(v);else v.pause();
          });}
          new MutationObserver(attach).observe(document,{childList:true,subtree:true});
          document.addEventListener('DOMContentLoaded',attach);attach();
        })();
        """
    }

    /// Runs inside YouTube's embed page and drives its <video> element. Reports `playing` once
    /// frames flow, `ended` just before the end (so YouTube's end screen never shows) and `failed`
    /// for YouTube's error screen or a media error before playback started.
    static func bridgeScript(muted: Bool, active: Bool) -> String {
        return """
        (function(){
          if(window.__sfTrailer)return;window.__sfTrailer=true;
          var want=\(active ? "true" : "false"),muted=\(muted ? "true" : "false"),done=false,started=false,failed=false;
          var attached=new WeakSet();
          function post(m){try{window.webkit.messageHandlers.trailer.postMessage(m);}catch(e){}}
          function videos(){return Array.prototype.slice.call(document.querySelectorAll('video'));}
          function play(v){try{var p=v.play();if(p&&p.catch)p.catch(function(){});}catch(e){}}
          function apply(){videos().forEach(function(v){v.muted=muted;v.playsInline=true;if(want&&!done)play(v);else v.pause();});}
          function fail(){if(failed||started)return;failed=true;post('failed');}
          window.sfPlay=function(){want=true;apply();};
          window.sfPause=function(){want=false;apply();};
          window.sfMute=function(m){muted=m;videos().forEach(function(v){v.muted=m;});};
          window.sfReplay=function(){done=false;started=false;want=true;videos().forEach(function(v){try{v.currentTime=0;}catch(e){}});apply();};
          function attach(){
            videos().forEach(function(v){
              if(attached.has(v))return;attached.add(v);
              v.muted=muted;v.playsInline=true;v.setAttribute('playsinline','');
              v.addEventListener('playing',function(){if(!want||done){v.pause();return;}if(!started){started=true;post('playing');}});
              v.addEventListener('timeupdate',function(){var d=v.duration,t=v.currentTime;if(started&&!done&&d>1&&t>0&&d-t<0.9){done=true;v.pause();post('ended');}});
              v.addEventListener('ended',function(){if(!done){done=true;post('ended');}});
              v.addEventListener('error',fail);
              if(want&&!done)play(v);else v.pause();
            });
            var err=document.querySelector('.ytp-error');
            if(err&&err.offsetWidth>0&&err.offsetHeight>0)fail();
          }
          new MutationObserver(attach).observe(document.documentElement,{childList:true,subtree:true});
          attach();
        })();
        """
    }
}

/// Weak bridge for script messages (WKUserContentController retains its handlers strongly).
final class TrailerScriptProxy: NSObject, WKScriptMessageHandler {
    var onMessage: ((String) -> Void)?

    func userContentController(_ userContentController: WKUserContentController, didReceive message: WKScriptMessage) {
        let body = message.body as? String ?? ""
        MainActor.assumeIsolated {
            self.onMessage?(body)
        }
    }
}

#endif

// MARK: - SwiftUI pieces

/// Hosts the controller's web view; re-parents it if SwiftUI rebuilds the container.
struct TrailerWebHost: UIViewRepresentable {
    let webView: UIView

    func makeUIView(context: Context) -> UIView {
        let container = UIView(frame: .zero)
        container.backgroundColor = .clear
        container.isUserInteractionEnabled = false
        container.clipsToBounds = true
        attach(to: container)
        return container
    }

    func updateUIView(_ uiView: UIView, context: Context) {
        if webView.superview !== uiView { attach(to: uiView) }
    }

    private func attach(to container: UIView) {
        container.subviews.forEach { $0.removeFromSuperview() }
        webView.removeFromSuperview()
        webView.frame = container.bounds
        webView.autoresizingMask = [.flexibleWidth, .flexibleHeight]
        container.addSubview(webView)
    }
}

/// The video layer: goes over the artwork, fades in when frames flow and out at the end.
///
/// `insets` keeps the picture (and YouTube's own top bar) clear of the status bar / Dynamic
/// Island when the hero runs edge to edge under it. With `pinsToTop` (iOS detail hero) the
/// video is sized to exactly 16:9 and placed right under that inset instead of being centred in
/// the whole hero, so there is no black gap between the Dynamic Island and the picture; the
/// rest of the hero stays dark behind the title. When the hero is shorter than 16:9 (landscape)
/// the video simply fills the available height.
struct TrailerSurface: View {
    let controller: TrailerController
    var insets = EdgeInsets()
    var pinsToTop = false

    var body: some View {
        GeometryReader { geo in
            let width = max(1, geo.size.width - insets.leading - insets.trailing)
            let available = max(1, geo.size.height - insets.top - insets.bottom)
            let height = pinsToTop ? min(available, width * 9 / 16) : available
            ZStack(alignment: .top) {
                #if os(iOS)
                // The iOS video is fitted, so everything around it matches its black bars.
                Color.black
                #else
                Color.clear
                #endif
                ZStack {
                    if let player = controller.player {
                        TrailerPlayerSurface(player: player)
                    }
                    if let webView = controller.webView {
                        TrailerWebHost(webView: webView)
                    }
                }
                .frame(width: width, height: height)
                .padding(.top, insets.top)
                .padding(.leading, insets.leading)
                .frame(maxWidth: .infinity, maxHeight: .infinity, alignment: pinsToTop ? .topLeading : .center)
            }
        }
        .opacity(controller.isRevealed ? 1 : 0)
        .animation(.easeInOut(duration: TrailerPolicy.fade), value: controller.isRevealed)
        .allowsHitTesting(false)
        .accessibilityHidden(true)
    }
}

/// Small round mute/unmute button while the trailer plays, replay once it has ended (iOS;
/// tvOS keeps trailers muted and adds nothing focusable, so focus behaves as before).
struct TrailerControlButton: View {
    let controller: TrailerController

    var body: some View {
        #if os(iOS)
        ZStack {
            switch controller.phase {
            case .playing:
                button(controller.isMuted ? "speaker.slash.fill" : "speaker.wave.2.fill",
                       label: controller.isMuted ? "Unmute trailer" : "Mute trailer") { controller.toggleMute() }
            case .ended:
                button("arrow.counterclockwise", label: "Replay trailer") { controller.replay() }
            case .idle, .loading, .unavailable:
                EmptyView()
            }
        }
        .animation(.easeInOut(duration: 0.3), value: controller.phase)
        #else
        EmptyView()
        #endif
    }

    #if os(iOS)
    private func button(_ symbol: String, label: String, action: @escaping () -> Void) -> some View {
        Button(action: action) {
            Image(systemName: symbol)
                .font(.system(size: 14, weight: .semibold))
                .foregroundStyle(.white)
                .frame(width: 36, height: 36)
                .background(.black.opacity(0.35), in: Circle())
                .overlay(Circle().strokeBorder(.white.opacity(0.7), lineWidth: 1))
                .contentShape(Circle())
        }
        .buttonStyle(.plain)
        .accessibilityLabel(label)
        .transition(.opacity)
    }
    #endif
}

/// Reports whether a hero is still mostly on screen (it pauses its trailer when scrolled away).
struct HeroVisibilityReader: View {
    var height: CGFloat
    @Binding var isVisible: Bool

    var body: some View {
        GeometryReader { geo in
            let frame = geo.frame(in: .global)
            Color.clear
                .onChange(of: frame.maxY > height * 0.45, initial: true) { _, visible in
                    if isVisible != visible { isVisible = visible }
                }
        }
    }
}


/// Explicit Trailer action stays in StreamForge and uses the same YouTube player.
struct TrailerPreviewSheet: View {
    let title: String
    let sources: [TrailerSource]
    @Environment(\.dismiss) private var dismiss
    @Environment(\.scenePhase) private var scenePhase
    @State private var controller = TrailerController()

    var body: some View {
        NavigationStack {
            GeometryReader { geo in
                VStack(spacing: 20) {
                    Spacer(minLength: 0)
                    ZStack {
                        Color.black
                        TrailerSurface(controller: controller)
                        if controller.phase == .loading || controller.phase == .idle {
                            ProgressView("Loading trailer…")
                        } else if controller.phase == .unavailable {
                            VStack(spacing: 14) {
                                Text("This trailer can't play inside StreamForge right now.")
                                    .multilineTextAlignment(.center)
                                // YouTube can still refuse a particular video in embedded players.
                                if let key = sources.lazy.compactMap(\.youTubeKey).first,
                                   let url = URL(string: "https://www.youtube.com/watch?v=\(key)") {
                                    Link(destination: url) { Label("Watch on YouTube", systemImage: "play.rectangle.fill") }
                                        .buttonStyle(.borderedProminent)
                                }
                            }
                            .padding()
                        }
                    }
                    .frame(width: geo.size.width, height: min(geo.size.width * 9 / 16, max(1, geo.size.height - 80)))
                    HStack(spacing: 24) {
                        if controller.phase == .playing {
                            Button(controller.isMuted ? "Unmute" : "Mute") { controller.toggleMute() }
                        }
                        if controller.phase == .ended {
                            Button("Replay") { controller.replay() }
                        }
                    }.buttonStyle(.bordered)
                    Spacer(minLength: 0)
                }
            }
            .background(Color.black)
            .navigationTitle(title)
            .toolbar { ToolbarItem(placement: .confirmationAction) { Button("Done") { dismiss() } } }
            .task {
                controller.setSources(sources)
                if scenePhase == .active { controller.playManually() }
            }
            .onChange(of: scenePhase) { _, phase in
                if phase == .active {
                    if controller.phase == .idle { controller.playManually() } else { controller.setActive(true) }
                } else { controller.setActive(false) }
            }
            .onDisappear { controller.reset() }
        }
    }
}
