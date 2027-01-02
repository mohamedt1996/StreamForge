import Foundation
import Observation
import MediaPlayer
import AVFoundation
import UIKit

/// Everything the player needs to start: what to play and the surrounding context.
struct PlaybackRequest: Identifiable {
    let id = UUID()
    var item: MediaItem
    var episode: EpisodeRef?
    var source: PlaybackSource
    var startPosition: Double?
    /// Remaining episodes after this one, for autoplay.
    var upcoming: [EpisodeRef] = []
    /// Live TV context.
    var channelID: Int?
    var channelList: [XCChannel] = []
    var catchup: XCEPGListing?

    var isLive: Bool { channelID != nil && catchup == nil }
    /// A channel, live or catch-up. Control D is for these only.
    var isTV: Bool { channelID != nil }

    var displayTitle: String {
        if let catchup { return catchup.title }
        return item.title
    }

    var displaySubtitle: String? {
        if let episode { return "\(episode.code) · \(episode.title)" }
        if catchup != nil { return "\(item.title) · Catch-up" }
        return item.yearText
    }
}

/// App-wide entry point for starting playback; the root view presents the player for `current`.
@MainActor
@Observable
final class PlayerCoordinator {
    static let shared = PlayerCoordinator()
    var current: PlaybackRequest?
    var sourcePickerRequest: (item: MediaItem, episode: EpisodeRef?, upcoming: [EpisodeRef])?
    /// Channels shown in the multiview grid; non-nil while multiview is presented (see `playerPresentation()`).
    var multiview: [XCChannel]?
    private init() {}

    func play(_ request: PlaybackRequest) {
        #if os(iOS)
        if RemotePhone.shared.takes(request) { return }
        #endif
        current = request
    }

    func playChannel(_ channel: XCChannel, in list: [XCChannel]) {
        #if os(iOS)
        if RemotePhone.shared.takes(channel) { return }
        #endif
        if channel.isRadio {
            LibraryStore.shared.recordChannel(channel.id)
            return RadioPlayer.shared.play(RadioStation(channel), in: list.filter(\.isRadio).map(RadioStation.init))
        }
        let store = DispatcharrStore.shared
        guard let live = store.liveSource(channel.id), let url = live.client.playURL(live.id) else { return }
        let server = live.server
        let source = PlaybackSource(id: "live:\(channel.id)", kind: .direct(url, headers: [:]), title: channel.name, provider: server.name)
        current = PlaybackRequest(item: channel.mediaItem(serverID: server.id), source: source, channelID: channel.id,
                                  channelList: list.isEmpty ? store.channels : list)
        LibraryStore.shared.recordChannel(channel.id)
    }

    func playCatchup(_ channel: XCChannel, programme: XCEPGListing) {
        #if os(iOS)
        if RemotePhone.shared.takes(channel, programme: programme) { return }
        #endif
        let store = DispatcharrStore.shared
        guard let live = store.liveSource(channel.id),
              let url = live.client.catchupURL(channelID: live.id, start: programme.start, end: programme.end) else { return }
        let server = live.server
        let source = PlaybackSource(id: "catchup:\(channel.id):\(programme.id)", kind: .direct(url, headers: [:]),
                                    title: programme.title, provider: server.name)
        current = PlaybackRequest(item: channel.mediaItem(serverID: server.id), source: source, channelID: channel.id, catchup: programme)
    }

    func playRecording(_ recording: DispatcharrRecording) {
        let store = DispatcharrStore.shared
        guard let server = store.activeServer else { return }
        let item = MediaItem(id: "recording:\(recording.id)", type: .other, title: recording.title, poster: recording.poster,
                             overview: recording.description, origin: .dispatcharrChannel(serverID: server.id, channelID: recording.channelID ?? 0))
        let source = PlaybackSource(id: "rec:\(recording.id)", kind: .dispatcharrRecording(id: recording.id), title: recording.title, provider: server.name)
        let resume = LibraryStore.shared.progress(for: item)?.position
        play(PlaybackRequest(item: item, source: source, startPosition: resume))
    }

    func playRecording(_ recording: ServerRecording) {
        guard let url = ServerExtras.shared.url(recording) else { return }
        let item = MediaItem(id: "syncrec:\(recording.id)", type: .other, title: recording.title, origin: .tmdb(id: 0))
        let source = PlaybackSource(id: "syncrec:\(recording.id)", kind: .direct(url, headers: [:]), title: recording.title, provider: "Sync server")
        // One that is still being made plays from its start.
        let resume = recording.isPending ? nil : LibraryStore.shared.progress(for: item)?.position
        current = PlaybackRequest(item: item, source: source, startPosition: resume)
    }

    func playMagnet(_ magnet: String) {
        guard let t = TorrentSource.parse(magnet: magnet) else { return }
        let item = MediaItem(id: "torrent:\(t.infoHash)", type: .other, title: t.title ?? "Torrent", origin: .tmdb(id: 0))
        play(PlaybackRequest(item: item, source: PlaybackSource(id: "magnet:\(t.infoHash)", kind: .torrent(t), title: t.title ?? "Torrent", provider: "Magnet")))
    }

    /// Opens the multiview grid (2–4 live channels; 2 on iPhone). Extra channels are dropped.
    func openMultiview(_ channels: [XCChannel]) {
        var seen = Set<Int>()
        let unique = channels.filter { seen.insert($0.id).inserted }
        let list = Array(unique.prefix(MultiviewLimits.maxTiles))
        if current != nil {
            // Never stack the grid on top of the full player: close it first, then present.
            current = nil
            Task { @MainActor in
                try? await Task.sleep(nanoseconds: 650_000_000)
                PlayerCoordinator.shared.multiview = list
            }
        } else {
            multiview = list
        }
    }

    /// Leaves multiview and opens one of its channels in the full player.
    func expandFromMultiview(_ channel: XCChannel, list: [XCChannel]) {
        multiview = nil
        Task { @MainActor in
            // Let the multiview cover finish dismissing before presenting the player cover.
            try? await Task.sleep(nanoseconds: 650_000_000)
            PlayerCoordinator.shared.playChannel(channel, in: list)
        }
    }
}

/// How many tiles multiview supports on this device.
enum MultiviewLimits {
    @MainActor static var maxTiles: Int {
        #if os(tvOS)
        return 4
        #else
        return Platform.isPad ? 4 : 2
        #endif
    }
}

enum VideoFit: String, CaseIterable {
    case fit, fill, stretch
    var label: String { rawValue.capitalized }
    var icon: String {
        switch self {
        case .fit: return "rectangle.arrowtriangle.2.inward"
        case .fill: return "rectangle.arrowtriangle.2.outward"
        case .stretch: return "arrow.left.and.right.square"
        }
    }
}

@MainActor
@Observable
final class PlayerModel: MPVPlayerDelegate, PartyPlayer {
    private(set) var request: PlaybackRequest
    let player: MPVPlayer

    // Playback state
    private(set) var position: Double = 0
    private(set) var duration: Double = 0
    private(set) var cachedUntil: Double = 0
    private(set) var isPaused = false
    private(set) var isBuffering = true
    private(set) var bufferPercent: Int?
    private(set) var hasStarted = false
    private(set) var statusText: String?
    private(set) var errorText: String?
    /// What Control D has to do with the error, once that is known.
    private(set) var controlDFinding: ControlDCheck.Finding?
    @ObservationIgnored private var controlDTask: Task<Void, Never>?
    /// The error shown is that the home server can't be reached: Tailscale is needed.
    var homeLost: Bool { errorText == HomeServer.help.localizedUI }
    @ObservationIgnored private var homeTask: Task<Void, Never>?
    /// Why this profile may not watch now (limits set on the sync server), or nil.
    private(set) var limitText: String?
    private(set) var ended = false
    private(set) var isFindingAlternative = false
    @ObservationIgnored private var alternativeTask: Task<Void, Never>?
    @ObservationIgnored private var attemptedSources: Set<String> = []
    /// Automatic switches since playback was last healthy.
    @ObservationIgnored private var autoSwitches = 0
    private static let maxAutoSwitches = 3
    private(set) var isHDR = false
    private(set) var speed: Double = 1

    // Tracks
    private(set) var audioTracks: [MPVTrack] = []
    private(set) var subtitleTracks: [MPVTrack] = []
    /// The track shown at the top of the screen next to the main one (mpv marks both as selected).
    private(set) var secondSubtitleID: Int?
    private(set) var videoTracks: [MPVTrack] = []
    private(set) var chapters: [MPVPlayer.Chapter] = []
    private(set) var addonSubtitles: [StremioSubtitle] = []
    private(set) var loadedAddonSubtitleIDs: Set<String> = []
    /// Puts addon subtitles on the voices by itself.
    let subtitleSync: SubtitleSync
    /// What the viewer set by hand and what was found, together.
    var subtitleDelay: Double {
        get { subtitleSync.own + subtitleSync.shift }
        set { subtitleSync.own = newValue - subtitleSync.shift; subtitleSync.leave() }
    }
    var audioDelay: Double = 0 { didSet { player.setDouble("audio-delay", audioDelay) } }
    var subtitleScale: Double = AppSettings.shared.values.subtitleScale { didSet { player.setDouble("sub-scale", subtitleScale) } }
    private(set) var fit: VideoFit = .fit

    // Live / torrent
    private(set) var torrentStatus: TorrentStatus?
    private(set) var currentProgramme: XCEPGListing?
    private(set) var nextProgramme: XCEPGListing?

    // Resolved source (for AirPlay / PiP hand-off)
    private(set) var resolvedURL: URL?
    private(set) var resolvedHeaders: [String: String] = [:]
    /// With those of the channel, for a player that isn't given the plan.
    var playingHeaders: [String: String] { resolvedHeaders.merging(livePlan?.sent ?? [:]) { $1 } }

    // Skip intro / credits
    private(set) var skipSegments: [SkipSegment] = []
    @ObservationIgnored private var aniSkipSegments: [SkipSegment] = []
    @ObservationIgnored private var autoSkipped: Set<String> = []
    @ObservationIgnored private var seekChainOrigin: Double?
    @ObservationIgnored private var seekChainTarget: Double = 0
    @ObservationIgnored private var seekChainAt = Date.distantPast
    @ObservationIgnored private var aniSkipTask: Task<Void, Never>?
    @ObservationIgnored private var introDBSegments: [SkipSegment] = []
    @ObservationIgnored private var introDBTask: Task<Void, Never>?
    /// "Mark intro start" was pressed at this position; "Mark intro end" completes the range.
    private(set) var pendingIntroStart: Double?

    // Audio (session values start from PlayerPreferences)
    var volume: Int = 100 { didSet { player.setDouble("volume", Double(max(0, min(200, volume)))) } }
    var nightMode = false { didSet { applyAudioFilters() } }
    var dialogueBoost = false { didSet { applyAudioFilters() } }

    // Live timeshift
    private(set) var timeshiftActive = false
    private(set) var liveRangeStart: Double = 0
    private(set) var liveRangeEnd: Double = 0
    @ObservationIgnored private var usedTimeshift = false

    // Channel number entry / last channel
    private(set) var channelDigits = ""
    private(set) var previousChannelID: Int?
    @ObservationIgnored private var digitTask: Task<Void, Never>?

    // Transient message
    private(set) var toast: String?
    @ObservationIgnored private var toastTask: Task<Void, Never>?

    // Platform helpers (typed in platform-specific extensions)
    @ObservationIgnored var pipStorage: AnyObject?
    @ObservationIgnored var displayCriteriaStorage: AnyObject?
    @ObservationIgnored var displayCriteriaTask: Task<Void, Never>?
    /// Called after pause changes and seeks so Picture in Picture can refresh its state.
    @ObservationIgnored var pipSync: (() -> Void)?

    // UI
    var showStats = false
    private(set) var stats: [(String, String)] = []

    // Recovery after the app was in the background / the stream dropped.
    // iOS suspends the app when nothing plays in the background: mpv's HTTP connections time out,
    // live streams hit EOF, and the embedded TorrServer can die or drop the torrent. Instead of
    // showing "Can't play this", the player reloads the same source (re-resolved: torrent re-added,
    // fresh headers) at the last position, or re-tunes a live channel, behind the buffering UI.
    @ObservationIgnored private var lifecycleObservers: [NSObjectProtocol] = []
    @ObservationIgnored private var isInBackground = false
    @ObservationIgnored private var backgroundedAt: Date?
    /// Set when the app goes to the background; cleared after a stretch of healthy playback.
    /// While set, load failures, errors and stalls are retried instead of shown.
    @ObservationIgnored private var unhealthySinceBackground = false
    @ObservationIgnored private var lastProgressAt = Date()
    @ObservationIgnored private var lastProgressPosition: Double = -1
    @ObservationIgnored private var healthyTicks = 0
    @ObservationIgnored private var recoveryAttempts = 0
    /// Where playback last failed. The retry budget only resets once playback is well past it: reloading
    /// starts a little earlier, so a spot that always fails would otherwise replay forever.
    @ObservationIgnored private var failurePosition: Double?
    /// When the engine last answered for this torrent, and when it last received data for it.
    @ObservationIgnored private var torrentAnsweredAt = Date.distantPast
    @ObservationIgnored private var torrentDataAt = Date.distantPast
    @ObservationIgnored private var recoveryTask: Task<Void, Never>?
    @ObservationIgnored private var foregroundTask: Task<Void, Never>?
    @ObservationIgnored private var lastFailure: String?
    // Live: how the channel was opened, whether its quality fits, how often it ran dry and when it last got data.
    @ObservationIgnored private(set) var livePlan: LivePlan?
    /// Looking for another way to open a channel that didn't start.
    @ObservationIgnored private var liveWay: Task<Void, Never>?
    /// Asks what a channel that doesn't start sends instead.
    @ObservationIgnored private var liveWhy: Task<Void, Never>?
    private var liveFinding: LiveCheck.Finding?
    /// For the report: what was opened since the channel was chosen, and what the player said last.
    @ObservationIgnored private var liveTries: [String] = []
    @ObservationIgnored private var playerError: String?
    @ObservationIgnored private var openedAt = Date.distantPast
    @ObservationIgnored private var liveJudge: LiveJudge?
    @ObservationIgnored private var liveSpeed = 0.0
    @ObservationIgnored private var liveStalls = 0
    @ObservationIgnored private var liveDataAt = Date.distantPast
    @ObservationIgnored private var liveDataUntil = 0.0
    @ObservationIgnored private var isFileLoaded = false
    @ObservationIgnored private var hasPlayedFile = false
    /// Bumped by every `load`, so a recovery started for an older load never touches a newer one.
    @ObservationIgnored private var loadGeneration = 0
    @ObservationIgnored private var isResolving = false
    /// What the user asked for (mpv's own `pause` also flips at keep-open EOF and during hand-offs).
    @ObservationIgnored private var userPaused = false
    @ObservationIgnored private var nextEpisodeTask: Task<Void, Never>?
    @ObservationIgnored private let ahead = NextAhead()
    /// This episode's source was found while the one before was playing.
    @ObservationIgnored private var foundAhead = false
    /// AirPlay / PiP own playback: the main mpv is paused on purpose and must not be "recovered".
    @ObservationIgnored private var handoffActive = false
    @ObservationIgnored private var trailerHandoffActive = false
    /// mpv was paused because another app took the audio session.
    @ObservationIgnored private var pausedByInterruption = false
    private static let maxRecoveryAttempts = 3

    private var resolveTask: Task<Void, Never>?
    private var tickTask: Task<Void, Never>?
    private var lastSavedPosition: Double = 0
    private var resolvedTorrentHash: String?
    private var didScrobbleStart = false
    /// Real throughput of this session, fed back into StartEstimator so source estimates learn this network.
    @ObservationIgnored private var throughput = ThroughputTracker()
    @ObservationIgnored private var throughputContext: (torrent: Bool, seeders: Int?)?
    var onFinished: (() -> Void)?

    var isLive: Bool { request.isLive }
    var title: String { request.displayTitle }
    var subtitle: String? {
        if isLive, let p = currentProgramme { return p.title }
        return request.displaySubtitle
    }
    var remaining: Double { max(0, duration - position) }
    var nextEpisode: EpisodeRef? { request.upcoming.first }
    /// Start of the end credits when known (chapters / AniSkip), used to show the next-episode card early.
    var creditsStart: Double? {
        guard PlayerPreferences.shared.values.nextEpisodeAtCredits, duration > 0 else { return nil }
        return skipSegments.filter { ($0.kind == .credits || $0.kind == .preview) && $0.start > duration * 0.5 }.map(\.start).min()
    }
    var showNextEpisodeCard: Bool {
        guard sleepTimer != .atEnd, AppSettings.shared.values.autoplayNext, nextEpisode != nil, duration > 300, remaining > 0 else { return false }
        if let c = creditsStart, position >= c { return true }
        return remaining < 35
    }

    /// The skip button to show right now, if any.
    var activeSkip: SkipSegment? {
        guard PlayerPreferences.shared.values.showSkipButtons, hasStarted, !isLive, !ended else { return nil }
        return skipSegments.first { seg in
            guard seg.contains(position) else { return false }
            switch seg.kind {
            case .intro, .recap:
                return true
            case .credits, .preview:
                // With an episode up next, the next-episode card handles credits.
                if nextEpisode != nil && AppSettings.shared.values.autoplayNext { return false }
                return seg.end < duration - 10
            }
        }
    }

    /// Seeking is allowed for VOD, catch-up, and live channels with a timeshift buffer.
    var canSeek: Bool { !isLive || timeshiftActive }

    /// Where "live" is inside the timeshift buffer (the newest data minus the normal live delay).
    var liveEdge: Double { max(liveRangeStart, liveRangeEnd - Double(AppSettings.shared.values.liveBufferSeconds)) }
    var behindLive: Double { timeshiftActive && liveRangeEnd > 0 ? max(0, liveEdge - position) : 0 }
    var liveWindow: Double { max(0, liveRangeEnd - liveRangeStart) }

    init(request: PlaybackRequest) {
        self.request = request
        RadioPlayer.shared.makeWay()
        let s = AppSettings.shared.values
        player = MPVPlayer(options: .init(
            hwdec: s.hwdec.rawValue, hdr: s.hdrPassthrough, cacheMB: s.demuxerCacheMB, userAgent: s.customUserAgent,
            audioLanguage: s.preferredAudioLanguage, subtitleLanguage: s.preferredSubtitleLanguage,
            autoSubtitles: s.autoSubtitles, subtitleScale: s.subtitleScale))
        subtitleSync = SubtitleSync(player: player)
        player.delegate = self
        subtitleSync.onMoved = { [weak self] by in
            self?.showToast(String(format: "Subtitles lined up with the voices: %@ s".localizedUI, String(format: "%+.1f", by)))
        }
        let prefs = PlayerPreferences.shared.values
        volume = prefs.volume
        nightMode = prefs.nightMode
        dialogueBoost = prefs.dialogueBoost
        // Apply explicitly too: property observers don't run for assignments made during init.
        player.setDouble("volume", Double(max(0, min(200, prefs.volume))))
        applyAudioFilters()
        applyPreferences()
        configureAudioSession()
        configureRemoteCommands()
    }

    /// Pushes subtitle styling from PlayerPreferences to mpv (on start and whenever it changes).
    func applyPreferences() {
        for (name, value) in PlayerPreferences.shared.values.subtitleProperties { player.set(name, value) }
    }

    private func applyAudioFilters() {
        player.set("af", PlayerPreferences.audioFilter(nightMode: nightMode, dialogueBoost: dialogueBoost))
    }

    static var timeshiftDirectory: URL {
        URL(fileURLWithPath: NSTemporaryDirectory()).appendingPathComponent("mpv-timeshift", isDirectory: true)
    }

    private func timeshiftConfig(for req: PlaybackRequest) -> MPVPlayer.Timeshift? {
        let p = PlayerPreferences.shared.values
        guard req.isLive, p.timeshiftEnabled else { return nil }
        return MPVPlayer.Timeshift(megabytes: p.timeshiftMegabytes, seconds: max(60, p.timeshiftMinutes * 60),
                                   directory: Self.timeshiftDirectory.path)
    }

    // MARK: Lifecycle

    func start() {
        load(request)
        WatchParty.shared.attach(self)
        tickTask = Task { [weak self] in
            while !Task.isCancelled {
                try? await Task.sleep(nanoseconds: 1_000_000_000)
                await self?.tick()
            }
        }
        observeLifecycle()
    }

    func stop() {
        WatchParty.shared.detach(self)
        WatchTime.shared.close()
        alternativeTask?.cancel()
        isFindingAlternative = false
        loadGeneration += 1
        #if os(iOS)
        stopPictureInPicture()
        #endif
        #if os(tvOS)
        resetDisplayCriteria()
        #endif
        saveProgress(force: true)
        if hasStarted { scrobble(.stop) }
        ahead.clear(keeping: request.source)
        flushThroughput()
        resolveTask?.cancel()
        tickTask?.cancel()
        digitTask?.cancel()
        aniSkipTask?.cancel()
        introDBTask?.cancel()
        subtitleSync.clear()
        toastTask?.cancel()
        recoveryTask?.cancel()
        recoveryTask = nil
        liveWay?.cancel()
        liveWhy?.cancel()
        foregroundTask?.cancel()
        for o in lifecycleObservers { NotificationCenter.default.removeObserver(o) }
        lifecycleObservers = []
        pipSync = nil
        player.command("stop")
        player.shutdown()
        if let hash = resolvedTorrentHash { Task { await TorrentEngine.shared.drop(hash) } }
        if usedTimeshift {
            // mpv unlinks its cache file itself; this removes anything left behind after a crash or kill.
            try? FileManager.default.removeItem(at: Self.timeshiftDirectory)
        }
        MPNowPlayingInfoCenter.default().nowPlayingInfo = nil
        try? AVAudioSession.sharedInstance().setActive(false, options: .notifyOthersOnDeactivation)
    }

    private func load(_ req: PlaybackRequest) {
        alternativeTask?.cancel()
        alternativeTask = nil
        isFindingAlternative = false
        if req.item.id != request.item.id || req.episode != request.episode { attemptedSources = []; autoSwitches = 0 }
        attemptedSources.insert(req.source.id)
        let newTitle = req.item.id != request.item.id || req.episode != request.episode
        if newTitle { WatchParty.shared.moving(self); ahead.clear(keeping: req.source) }
        foundAhead = false
        request = req
        resetState()
        if newTitle { WatchParty.shared.changed(self) }
        loadGeneration += 1
        let generation = loadGeneration
        recoveryTask?.cancel()
        recoveryTask = nil
        recoveryAttempts = 0
        failurePosition = nil
        lastFailure = nil
        lastProgressAt = Date()
        lastProgressPosition = -1
        // New content always plays: mpv keeps `pause` across loadfile (and keep-open pauses at EOF),
        // which would otherwise start the next channel/episode paused behind a "playing" UI.
        userPaused = false
        pausedByInterruption = false
        player.setFlag("pause", false)
        // Finding out what a channel offers takes a moment: the one before must not play on under its name.
        if req.isLive { player.command("stop") }
        opening()
        // Track numbers belong to one file: the next one could show a random language.
        player.set("secondary-sid", "no")
        resolveTask?.cancel()
        isResolving = true
        resolveTask = Task { [weak self] in
            guard let self else { return }
            do {
                let (url, headers) = try await self.resolve(req.source)
                // Before the plan: that asks the home server when no address is saved.
                self.lookForHome(url)
                let plan = req.isLive ? try await LiveTuner.plan(channel: req.channelID, url: url) : nil
                guard !Task.isCancelled, generation == self.loadGeneration else { return }
                let start = req.startPosition ?? self.resumePosition(for: req)
                self.resolvedURL = url
                self.resolvedHeaders = headers
                let timeshift = self.timeshiftConfig(for: req)
                self.timeshiftActive = timeshift != nil
                if timeshift != nil { self.usedTimeshift = true }
                self.lastProgressAt = Date()
                self.player.setStartPrecision(exact: !req.source.isTorrent)
                self.follow(plan)
                self.player.load(url, start: start, headers: headers, title: req.displayTitle, tv: req.isTV, live: req.isLive, timeshift: timeshift, plan: plan)
                self.isResolving = false
                self.updateNowPlaying()
                await self.loadAddonSubtitles(for: req)
            } catch is CancellationError {
                if generation == self.loadGeneration { self.isResolving = false }
            } catch {
                guard !Task.isCancelled, generation == self.loadGeneration else { return }
                self.isResolving = false
                self.lastFailure = error.localizedDescription
                if self.unhealthySinceBackground && !Task.isCancelled {
                    // E.g. the app was suspended while the torrent was still being fetched.
                    self.scheduleRecovery(reason: error.localizedDescription)
                } else {
                    self.fail(error.localizedDescription)
                }
            }
        }
        if req.isLive, let id = req.channelID { Task { await refreshProgramme(id) } }
    }

    private func flushThroughput() {
        if let ctx = throughputContext, throughput.samples >= 8 {
            StartEstimator.shared.record(peakSpeed: throughput.peak, seeders: ctx.seeders, torrent: ctx.torrent)
        }
        throughput = ThroughputTracker()
        throughputContext = nil
    }

    private func sampleThroughput() {
        guard !isLive else { return }
        if let t = torrentStatus, resolvedTorrentHash != nil {
            throughputContext = (true, request.source.seeders ?? t.seeders)
            throughput.add(t.downloadSpeed)
        } else if case .direct = request.source.kind, !isPaused, let speed = player.double("cache-speed"),
                  throughput.samples < 40 {
            // Only the first seconds count: once mpv's cache is full it stops reading at full speed.
            throughputContext = (false, nil)
            throughput.add(speed)
        }
    }

    private func resetState() {
        flushThroughput()
        position = 0; duration = 0; cachedUntil = 0; isPaused = false; isBuffering = true
        hasStarted = false; statusText = nil; errorText = nil; ended = false; torrentStatus = nil
        audioTracks = []; subtitleTracks = []; videoTracks = []; chapters = []
        addonSubtitles = []; loadedAddonSubtitleIDs = []; lastSavedPosition = 0; didScrobbleStart = false
        currentProgramme = nil; nextProgramme = nil
        resolvedURL = nil; resolvedHeaders = [:]
        livePlan = nil; liveJudge = nil
        liveWay?.cancel(); liveWay = nil; liveWhy?.cancel(); liveWhy = nil
        liveFinding = nil; liveTries = []; playerError = nil
        controlDTask?.cancel(); controlDFinding = nil
        homeTask?.cancel(); homeTask = nil
        skipSegments = []; aniSkipSegments = []; autoSkipped = []; seekChainOrigin = nil; subtitleSync.clear()
        aniSkipTask?.cancel()
        introDBSegments = []; introDBTask?.cancel(); pendingIntroStart = nil
        timeshiftActive = false; liveRangeStart = 0; liveRangeEnd = 0
    }

    private func resumePosition(for req: PlaybackRequest) -> Double? {
        guard AppSettings.shared.values.resumePlayback, !req.isLive, req.catchup == nil,
              let p = LibraryStore.shared.progress(for: req.item, episode: req.episode), !p.isFinished, p.position > 30 else { return nil }
        return p.position - 5
    }

    private func resolve(_ source: PlaybackSource) async throws -> (URL, [String: String]) {
        switch source.kind {
        case .direct(let url, let headers):
            return (HomeServer.live(url) ?? url, headers)
        case .external(let url):
            throw HTTPError.transport("This source opens outside the app: \(url.host ?? url.absoluteString)")
        case .dispatcharrRecording(let id):
            guard let rest = DispatcharrStore.shared.restClient() else {
                throw HTTPError.transport("Add your Dispatcharr web password in Settings to play recordings.")
            }
            let url = try await rest.recordingURL(id)
            // The recording endpoint needs a valid JWT and mpv can't renew it, so make sure the
            // cached access token still works first (`me()` renews/re-logs in on a 401) — it may
            // have expired while the app was in the background.
            _ = try? await rest.me()
            return (url, await rest.playbackHeaders)
        case .torrent(let t):
            let engine = TorrentEngine.shared
            guard engine.isConfigured else {
                throw HTTPError.transport("Torrent streaming needs a TorrServer. Set one in Settings → Torrents.")
            }
            let result = try await engine.resolve(t) { [weak self] text in self?.statusText = text }
            resolvedTorrentHash = result.hash
            return (result.url, engine.playbackHeaders)
        }
    }

    private func loadAddonSubtitles(for req: PlaybackRequest) async {
        let generation = loadGeneration
        var subs = req.source.subtitles
        let type = req.item.type == .movie ? "movie" : "series"
        let id: String?
        if let ep = req.episode {
            id = ep.stremioVideoID ?? req.item.imdbID.map { "\($0):\(ep.season):\(ep.episode)" }
        } else {
            id = req.item.stremioID
        }
        if let id, req.channelID == nil {
            let fetched = await AddonManager.shared.subtitles(type: type, id: id, videoSize: req.source.sizeBytes, filename: req.source.filename)
            subs.append(contentsOf: fetched)
        }
        guard !Task.isCancelled, generation == loadGeneration else { return }
        let preferred = AppSettings.shared.values.preferredSubtitleLanguage
        // Preferred language first, then alphabetical by language name.
        addonSubtitles = subs.sorted { a, b in
            let ap = a.lang.hasPrefix(preferred) || Locale(identifier: a.lang).language.languageCode?.identifier == preferred
            let bp = b.lang.hasPrefix(preferred) || Locale(identifier: b.lang).language.languageCode?.identifier == preferred
            if ap != bp { return ap }
            return a.languageName < b.languageName
        }
    }

    // MARK: Controls

    func togglePause() {
        if ended { seek(to: 0); ended = false }
        setPausedByUser(!isPaused)
    }

    /// Pause/play on the user's behalf (controls, remote commands, PiP buttons).
    func setPausedByUser(_ paused: Bool) {
        guard !trailerHandoffActive else { return }
        applyPause(paused)
        WatchParty.shared.userPaused(self, paused)
    }

    private func applyPause(_ paused: Bool) {
        userPaused = paused
        pausedByInterruption = false
        // Paused time is not a stall.
        lastProgressAt = Date()
        // The session may have been taken by another app while we were paused.
        if !paused {
            try? AVAudioSession.sharedInstance().setActive(true)
            UIApplication.shared.isIdleTimerDisabled = true
        }
        player.setFlag("pause", paused)
    }

    func seek(to seconds: Double) {
        guard canSeek else { return }
        noteUserSeek(from: position, to: seconds)
        performSeek(to: seconds, exact: false)
        WatchParty.shared.userChanged(self)
    }

    func seek(by delta: Double) {
        guard canSeek else { return }
        if isLive { refreshLiveWindow() }
        seek(to: position + delta)
    }

    /// Seeks without treating it as a user gesture (no intro learning). With `exact` false, long jumps in
    /// a torrent land on the keyframe just before the target, usually a few seconds early.
    func performSeek(to seconds: Double, exact: Bool = true) {
        let target: Double
        if isLive {
            guard timeshiftActive, liveRangeEnd > liveRangeStart else { return }
            target = max(liveRangeStart, min(seconds, liveEdge))
        } else {
            target = max(0, duration > 0 ? min(seconds, duration - 1) : seconds)
        }
        // An exact seek first downloads everything from the keyframe to the target, which on a torrent
        // about doubles the wait.
        let toKeyframe = !exact && request.source.isTorrent && abs(target - position) > 60
        position = target
        failurePosition = nil
        player.command("seek", String(format: "%.3f", target),
                       isLive ? "absolute" : toKeyframe ? "absolute+keyframes" : "absolute+exact")
        updateNowPlaying()
        pipSync?()
    }

    /// Jumps back to the live edge of the timeshift buffer.
    func goLive() {
        guard timeshiftActive else { return }
        refreshLiveWindow()
        performSeek(to: liveEdge)
        if isPaused { setPausedByUser(false) }
    }

    func refreshLiveWindow() {
        guard timeshiftActive, let state = player.node("demuxer-cache-state") as? [String: Any] else { return }
        // mpv only ever appends to its cache file, so without this a channel left on for hours would
        // grow far past the "Maximum disk use" setting.
        if let used = (state["file-cache-bytes"] as? NSNumber)?.int64Value,
           used > Int64(PlayerPreferences.shared.values.timeshiftMegabytes) * 1_048_576 {
            player.stopDiskCache()
        }
        let ranges = (state["seekable-ranges"] as? [Any] ?? []).compactMap { $0 as? [String: Any] }
        let starts = ranges.compactMap { $0["start"] as? Double }
        let ends = ranges.compactMap { $0["end"] as? Double }
        if let s = starts.min(), let e = ends.max(), e > s {
            liveRangeStart = s
            liveRangeEnd = e
        } else if let e = state["cache-end"] as? Double {
            liveRangeEnd = e
            if liveRangeStart <= 0 || liveRangeStart > position { liveRangeStart = min(position, e) }
        }
    }

    // MARK: Skip intro / credits

    func skip(_ segment: SkipSegment) {
        autoSkipped.insert(segment.id)
        seekChainOrigin = nil
        performSeek(to: segment.end)
        WatchParty.shared.userChanged(self)
    }

    private var introKey: String? {
        guard let ep = request.episode, !isLive else { return nil }
        return IntroMemory.key(item: request.item, season: ep.season)
    }

    func rebuildSkipSegments() {
        // Priority: manual (per series) > TheIntroDB > chapter names > AniSkip > learned.
        var segs = introDBSegments
        let others = ChapterSkipDetector.segments(from: chapters, duration: duration) + aniSkipSegments
        for a in others where !segs.contains(where: { $0.kind == a.kind && ($0.overlaps(a) || abs($0.start - a.start) < 15) }) {
            segs.append(a)
        }
        if let manual = manualMarkers {
            if let start = manual.introStart, let end = manual.introEnd, end > start, duration <= 0 || end < duration {
                segs.removeAll { $0.kind == .intro }
                segs.append(SkipSegment(kind: .intro, start: start, end: end, source: .manual))
            }
            if let fromEnd = manual.creditsFromEnd, duration > fromEnd + 60 {
                segs.removeAll { $0.kind == .credits }
                segs.append(SkipSegment(kind: .credits, start: duration - fromEnd, end: duration, source: .manual))
            }
        }
        if !segs.contains(where: { $0.kind == .intro }), let key = introKey, let e = IntroMemory.shared.entry(key),
           duration <= 0 || e.end < duration * 0.5 {
            // Learned intros drift a little between episodes: offer the button from 10 s early.
            segs.append(SkipSegment(kind: .intro, start: max(0, e.start - 10), end: e.end, source: .learned))
        }
        skipSegments = segs.sorted { $0.start < $1.start }
    }

    // MARK: TheIntroDB

    private func loadIntroDB() {
        guard PlayerPreferences.shared.values.useIntroDB, !isLive, request.catchup == nil, duration > 0,
              request.item.type == .movie || request.item.type == .series else { return }
        let item = request.item
        let ep = request.episode
        let length = duration
        let tmdb = MetadataService.shared.tmdb
        introDBTask?.cancel()
        introDBTask = Task { [weak self] in
            var tmdbID = item.tmdbID
            if tmdbID == nil, let imdb = item.imdbID, tmdb.isConfigured {
                let found = try? await tmdb.find(imdbID: imdb)
                tmdbID = found?.tmdbID
            }
            guard let id = tmdbID, id > 0 else { return }
            let segs = await TheIntroDBClient.shared.segments(tmdbID: id, season: ep?.season, episode: ep?.episode, duration: length)
            guard let self, !Task.isCancelled, self.request.episode == ep, self.request.item.id == item.id, !segs.isEmpty else { return }
            self.introDBSegments = segs
            self.rebuildSkipSegments()
        }
    }

    // MARK: Manual markers (per series)

    /// Series whose markers the user can set (episodes only).
    var markerSeriesID: String? {
        guard request.episode != nil, !isLive, request.catchup == nil else { return nil }
        return request.item.id
    }

    var manualMarkers: IntroMemory.Manual? { markerSeriesID.flatMap { IntroMemory.shared.manual($0) } }

    func markIntroStart() {
        guard markerSeriesID != nil, hasStarted else { return }
        pendingIntroStart = position
        showToast("Intro start set at \(position.clockText). Now mark its end.")
    }

    func markIntroEnd() {
        guard let id = markerSeriesID, hasStarted else { return }
        let start = pendingIntroStart ?? 0
        guard position > start + 5 else {
            showToast("Play to the end of the intro first")
            return
        }
        IntroMemory.shared.setManualIntro(id, start: start, end: position)
        pendingIntroStart = nil
        rebuildSkipSegments()
        showToast("Intro marked \(start.clockText)–\(position.clockText) for this series")
    }

    func markCreditsStart() {
        guard let id = markerSeriesID, hasStarted, duration > 0, position < duration - 5 else { return }
        IntroMemory.shared.setManualCredits(id, fromEnd: duration - position)
        rebuildSkipSegments()
        showToast("Credits marked at \(position.clockText) for this series")
    }

    func clearManualMarkers() {
        guard let id = markerSeriesID else { return }
        IntroMemory.shared.forgetManual(id)
        pendingIntroStart = nil
        rebuildSkipSegments()
        showToast("Markers cleared for this series")
    }

    private func loadAniSkip() {
        guard PlayerPreferences.shared.values.useAniSkip, let ep = request.episode, duration > 0 else { return }
        let item = request.item
        let length = duration
        aniSkipTask?.cancel()
        aniSkipTask = Task { [weak self] in
            let segs = await AniSkipClient.shared.segments(item: item, episode: ep, duration: length)
            guard let self, !Task.isCancelled, self.request.episode == ep, !segs.isEmpty else { return }
            self.aniSkipSegments = segs
            self.rebuildSkipSegments()
        }
    }

    private func autoSkipIfNeeded(at t: Double) {
        guard PlayerPreferences.shared.values.autoSkipIntro, hasStarted, !isLive else { return }
        guard let seg = skipSegments.first(where: { ($0.kind == .intro || $0.kind == .recap) && $0.contains(t) && !autoSkipped.contains($0.id) })
        else { return }
        // Learned ranges start 10 s early for the button; only auto-skip once we're really in the intro.
        if seg.source == .learned && t < seg.start + 8 { return }
        autoSkipped.insert(seg.id)
        performSeek(to: seg.end)
        WatchParty.shared.userChanged(self)
        showToast(seg.kind == .recap ? "Skipped recap" : "Skipped intro")
    }

    /// Groups quick successive forward seeks into one gesture; committed from `tick` once idle.
    private func noteUserSeek(from: Double, to: Double) {
        guard introKey != nil, duration > 0 else { return }
        let now = Date()
        if seekChainOrigin != nil, now.timeIntervalSince(seekChainAt) < 3 {
            seekChainTarget = to
        } else {
            seekChainOrigin = from
            seekChainTarget = to
        }
        seekChainAt = now
    }

    private func commitSeekChain() {
        guard let origin = seekChainOrigin, Date().timeIntervalSince(seekChainAt) >= 3 else { return }
        seekChainOrigin = nil
        guard PlayerPreferences.shared.values.learnIntros, let key = introKey, duration > 0 else { return }
        let delta = seekChainTarget - origin
        guard origin < duration * 0.15, delta >= 30, delta <= 180 else { return }
        if skipSegments.contains(where: { $0.kind == .intro && $0.source != .learned }) { return }
        IntroMemory.shared.record(key, start: origin, end: seekChainTarget)
    }

    // MARK: Watch together

    var partyItem: MediaItem { request.item }
    var partyEpisode: EpisodeRef? { request.episode }
    var partyNextEpisode: EpisodeRef? { nextEpisode }
    var partyPosition: Double { position }
    var partyDuration: Double { duration }
    var partyPaused: Bool { isPaused }
    var partyReady: Bool { hasStarted && !isBuffering && errorText == nil && !handoffActive && !trailerHandoffActive }

    func partyFollow(position: Double?, paused: Bool) {
        if abs(speed - 1) > 0.01 { player.setDouble("speed", 1) }
        if let position { performSeek(to: position) }
        if paused != isPaused { applyPause(paused) }
    }

    func partyPlayNext() { playNextEpisode() }
    func partyMessage(_ text: String) { showToast(text) }

    /// Opens a room for this title.
    func startWatchParty() {
        Task {
            do {
                try await WatchParty.shared.create(self)
            } catch {
                showToast(error.localizedDescription)
            }
        }
    }

    // MARK: Recording to this device

    var canRecord: Bool { isLive && LiveRecorder.isSupported && !ProfileStore.shared.isKidsMode }

    func toggleRecording() {
        let recorder = LiveRecorder.shared
        if let active = recorder.active {
            recorder.stop()
            showToast("Saved the recording of \(active.channel)")
        } else if let channel = currentChannel, let live = DispatcharrStore.shared.liveSource(channel.id),
                  let url = live.client.playURL(live.id) {
            recorder.start(title: currentProgramme?.title ?? channel.name, channel: channel, url: url, headers: live.client.liveHeaders(live.id))
            showToast(recorder.active != nil ? "Recording to this device" : recorder.notice ?? "Couldn't start recording")
        }
    }

    // MARK: Toast

    func showToast(_ text: String) {
        toast = text
        toastTask?.cancel()
        toastTask = Task { [weak self] in
            try? await Task.sleep(nanoseconds: 1_800_000_000)
            guard !Task.isCancelled else { return }
            self?.toast = nil
        }
    }

    // MARK: AirPlay / PiP hand-off

    /// AVPlayer can play the current source (used for PiP hand-off).
    var isAVPlayerCompatible: Bool { resolvedURL.map { AVPlaybackCompatibility.isAVPlayerCompatible($0) } ?? false }
    /// An AirPlay receiver can fetch the current source itself.
    var isAirPlayCompatible: Bool { resolvedURL.map { AVPlaybackCompatibility.isAirPlayCompatible($0) } ?? false }

    func pauseForHandoff(forTrailer: Bool = false) {
        trailerHandoffActive = forTrailer
        handoffActive = true
        recoveryTask?.cancel()
        recoveryTask = nil
        player.setFlag("pause", true)
    }

    func resumeAfterHandoff(at seconds: Double?, play: Bool) {
        trailerHandoffActive = false
        handoffActive = false
        if let s = seconds, s.isFinite, s > 1, !isLive { performSeek(to: s) }
        setPausedByUser(!play)
    }

    /// The same after `player` was stopped, so that the other one could have the connection.
    func reopenAfterHandoff(at seconds: Double?, play: Bool) {
        trailerHandoffActive = false
        handoffActive = false
        var again = request
        if let seconds, seconds.isFinite, seconds > 1 { again.startPosition = seconds }
        load(again)
        if !play { setPausedByUser(true) }
    }

    // MARK: Volume

    func changeVolume(by delta: Int) {
        volume = max(0, min(200, volume + delta))
    }

    func selectAudio(_ track: MPVTrack) { player.set("aid", String(track.id)); refreshTracks(); subtitleSync.newSound() }
    func selectVideo(_ track: MPVTrack) { player.set("vid", String(track.id)); refreshTracks() }
    func selectSubtitle(_ track: MPVTrack?) {
        // mpv refuses a track that is already the second subtitle.
        if let track, track.id == secondSubtitleID { player.set("secondary-sid", "no") }
        player.set("sid", track.map { String($0.id) } ?? "no")
        refreshTracks()
    }

    var mainSubtitleID: Int? { subtitleTracks.first { $0.isSelected && $0.id != secondSubtitleID }?.id }

    /// Nil turns the second subtitle off.
    func selectSecondSubtitle(_ track: MPVTrack?) {
        player.set("secondary-sid", track.map { String($0.id) } ?? "no")
        refreshTracks()
    }

    func loadAddonSubtitle(_ sub: StremioSubtitle) {
        if loadedAddonSubtitleIDs.contains(sub.id) {
            if let t = subtitleTracks.first(where: { $0.isExternal && $0.title == "\(sub.languageName) · Addon" }) { selectSubtitle(t) }
            return
        }
        loadedAddonSubtitleIDs.insert(sub.id)
        player.command("sub-add", sub.url.absoluteString, "select", "\(sub.languageName) · Addon", sub.lang)
    }

    func setSpeed(_ value: Double) {
        if value != 1, WatchParty.shared.locksSpeed(self) { return showToast("The speed stays normal while watching together") }
        player.setDouble("speed", value)
    }

    func setFit(_ f: VideoFit) {
        fit = f
        switch f {
        case .fit:
            player.set("panscan", "0"); player.set("keepaspect", "yes")
        case .fill:
            player.set("keepaspect", "yes"); player.set("panscan", "1")
        case .stretch:
            player.set("panscan", "0"); player.set("keepaspect", "no")
        }
    }

    func cycleFit() {
        let all = VideoFit.allCases
        setFit(all[(all.firstIndex(of: fit)! + 1) % all.count])
    }

    func jumpToChapter(_ chapter: MPVPlayer.Chapter) { seek(to: chapter.time) }

    func retry() {
        errorText = nil
        controlDFinding = nil
        if hasStarted {
            // Pick up where playback stopped (re-resolving the source), not from the original start.
            recoveryTask?.cancel()
            recoveryTask = nil
            recoveryAttempts = 0
            scheduleRecovery(reason: "retry", delay: 0)
        } else {
            load(request)
        }
    }

    /// The torrent being played, for "What's wrong?" when it stops.
    var torrentSource: TorrentSource? {
        if case .torrent(let source) = request.source.kind { return source }
        return nil
    }

    var canTryAnotherSource: Bool {
        !isLive && request.catchup == nil && (request.item.type == .movie || request.item.type == .series)
    }

    /// Something else, in the player that is already open.
    func play(_ next: PlaybackRequest) {
        saveProgress(force: true)
        load(next)
    }

    /// Plays the same title from the source the viewer picked, from the same moment.
    func changeSource(to source: PlaybackSource) {
        guard canTryAnotherSource else { return }
        let resumeAt = hasStarted ? max(0, position - 2) : request.startPosition
        saveProgress(force: true)
        var next = request
        next.source = source
        next.startPosition = resumeAt
        load(next)
    }

    /// The current source is given up on: move to the next one when that's allowed, otherwise show the error.
    private func fail(_ message: String) {
        guard !isFindingAlternative, !homeLost else { return }
        if foundAhead, !hasStarted, !request.source.isTorrent, let episode = request.episode {
            // The link may have expired since it was found: look again.
            foundAhead = false
            return startNext(episode, remaining: request.upcoming)
        }
        if recoveryAttempts == 0, usesSavedAddress, !ServerSync.shared.homeUnreachable {
            // The saved address may be out of date: straight to the try that asks the server.
            recoveryAttempts = 1
            scheduleRecovery(reason: message, delay: 0)
            return
        }
        // Never start something new while the user isn't watching (paused, in the background, AirPlay / PiP).
        if AppSettings.shared.values.autoSwitchSource, canTryAnotherSource, autoSwitches < Self.maxAutoSwitches,
           !isInBackground, !userPaused, !pausedByInterruption, !handoffActive, !pipBusy {
            autoSwitches += 1
            errorText = nil
            isBuffering = true
            statusText = "That source failed. Trying another…"
            findAlternative(automaticAfter: message)
        } else {
            statusText = nil
            errorText = liveFinding?.text ?? message
            isBuffering = false
            askWhy()
            askControlD()
        }
    }

    /// A playlist channel that never started: what it sends says more than what the player makes of it.
    private func askWhy() {
        guard isLive, !hasStarted, liveFinding == nil, let plan = livePlan, plan.channel != nil else { return }
        let generation = loadGeneration
        liveWhy?.cancel()
        liveWhy = Task { [weak self] in
            let finding = await LiveTuner.why(plan)
            guard let self, !Task.isCancelled, generation == self.loadGeneration else { return }
            self.liveWhy = nil
            guard self.errorText != nil, !self.homeLost else { return }
            self.liveFinding = finding
            if let text = finding.text { self.errorText = text }
        }
    }

    /// Only channels use Control D, which may block their address or send it elsewhere.
    var canPlayWithoutControlD: Bool { request.isTV && ControlD.active != nil && !homeLost }

    /// For something on the home network that doesn't start: with the home server out of reach, say so
    /// (Tailscale is off) instead of retrying for nothing.
    private func lookForHome(_ url: URL) {
        guard homeTask == nil else { return } // Still looking since the last try.
        // A playlist channel plays without the server: its trouble is its own.
        if usesSavedAddress { return }
        let server = HomeServer.addresses.first { url.absoluteString.hasPrefix($0 + "/") }
        guard HomeServer.isNear(url), server != nil || HomeServer.isHome(ServerSync.shared.serverURL) else { return }
        let generation = loadGeneration
        homeTask = Task { [weak self] in
            var up = await HomeServer.answering()
            if up.isEmpty {
                try? await Task.sleep(nanoseconds: 2_000_000_000)
                if Task.isCancelled { return }
                up = await HomeServer.answering()
            }
            if !Task.isCancelled { self?.homeTask = nil }
            guard let self, !Task.isCancelled, generation == self.loadGeneration, !self.isPlayingOn, !self.isFindingAlternative,
                  !self.isInBackground, !self.handoffActive, !self.pipBusy else { return }
            if let other = up.first {
                guard let server, !up.contains(server) else { return }
                // It moved to its other address.
                HomeServer.current = other
                if self.isResolving {
                    // Still asking the address that is gone.
                    self.resolveTask?.cancel()
                    self.isResolving = false
                }
                self.recoveryTask?.cancel()
                self.recoveryTask = nil
                self.scheduleRecovery(reason: "the server's address changed", delay: 0)
            } else if NetworkStatus.shared.isOnline {
                self.recoveryTask?.cancel()
                self.recoveryTask = nil
                self.fail(HomeServer.help.localizedUI)
            }
        }
    }

    /// A playlist channel whose own address is saved on this device.
    private var usesSavedAddress: Bool {
        guard isLive, let id = request.channelID, let live = DispatcharrStore.shared.liveSource(id) else { return false }
        return live.client.savedURL(live.id) != nil
    }

    /// Moving since it was last loaded.
    private var isPlayingOn: Bool { hasStarted && errorText == nil && lastProgressPosition >= 0 && Date().timeIntervalSince(lastProgressAt) < 2.5 }

    /// What to show of it: a refusal that the error tells already isn't said twice.
    var controlDNote: String? {
        if case .refused(let host, let code)? = controlDFinding, liveFinding?.tells(host, code) == true { return nil }
        return controlDFinding?.text
    }

    private func askControlD() {
        controlDTask?.cancel()
        controlDFinding = nil
        guard canPlayWithoutControlD, let resolver = ControlD.active, let url = resolvedURL else { return }
        let generation = loadGeneration
        // Each quality can have a host of its own, and Control D goes by host.
        let quality = livePlan.flatMap { plan in plan.master.flatMap { URL(string: $0.variants[plan.index].url) } }
        let headers = livePlan?.sent ?? [:]
        controlDTask = Task { [weak self] in
            var finding = await ControlDCheck.diagnose(url, with: resolver, headers: headers)
            if finding == .clean, let quality, let other = await ControlDCheck.diagnose(quality, with: resolver, headers: headers) { finding = other }
            guard let self, !Task.isCancelled, generation == self.loadGeneration, self.errorText != nil else { return }
            self.controlDFinding = finding
        }
    }

    func playWithoutControlD() {
        controlDFinding = nil
        ControlD.pause()
        retry()
    }

    /// Explicit fallback after retries fail; never repeatedly cycles through failed sources.
    func tryAnotherSource() { findAlternative(automaticAfter: nil) }

    /// `automaticAfter`: the failure that triggered an automatic switch, shown if nothing else is playable.
    private func findAlternative(automaticAfter failure: String?) {
        guard canTryAnotherSource, !isFindingAlternative else { return }
        isFindingAlternative = true
        recoveryTask?.cancel()
        recoveryTask = nil
        let generation = loadGeneration
        let original = request
        let resumeAt = hasStarted ? max(0, position - 2) : (request.startPosition ?? resumePosition(for: request))
        attemptedSources.insert(original.source.id)
        alternativeTask = Task { [weak self] in
            guard let self else { return }
            let sources = SourcesModel(item: original.item, episode: original.episode)
            await sources.load()
            guard !Task.isCancelled, generation == self.loadGeneration else { return }
            self.isFindingAlternative = false
            guard let replacement = sources.sorted.first(where: {
                if case .external = $0.kind { return false }
                // Torrents share the user's IP address with peers: only switch to one by itself from another torrent.
                if failure != nil, $0.isTorrent, !original.source.isTorrent { return false }
                return !self.attemptedSources.contains($0.id) && $0.kind != original.source.kind
            }) else {
                self.statusText = nil
                self.isBuffering = false
                self.askControlD()
                self.errorText = failure ?? "No other playable source is available. Try again later or check your providers."
                return
            }
            self.saveProgress(force: true)
            if let hash = self.resolvedTorrentHash {
                self.resolvedTorrentHash = nil
                Task { await TorrentEngine.shared.drop(hash) }
            }
            var next = original
            next.source = replacement
            next.startPosition = resumeAt
            self.load(next)
        }
    }

    /// Only fixed labels, booleans and numeric measurements leave the player in a report.
    var playbackReport: String {
        let version = Bundle.main.infoDictionary?["CFBundleShortVersionString"] as? String ?? "unknown"
        let build = Bundle.main.infoDictionary?["CFBundleVersion"] as? String ?? "unknown"
        let kind: String
        switch request.source.kind {
        case .direct: kind = "Direct"
        case .torrent: kind = "Torrent"
        case .dispatcharrRecording: kind = "Recording"
        case .external: kind = "External"
        }
        return """
        StreamForge playback report
        App: \(version) (\(build))
        OS: \(UIDevice.current.systemName) \(UIDevice.current.systemVersion)
        Device class: \(UIDevice.current.userInterfaceIdiom == .pad ? "iPad" : (UIDevice.current.userInterfaceIdiom == .tv ? "TV" : "Phone"))
        Source type: \(kind)
        Live: \(isLive), started: \(hasStarted), paused: \(isPaused)
        Buffering: \(isBuffering), error present: \(errorText != nil)
        Position: \(position.isFinite ? String(format: "%.1f", position) : "unknown")
        Duration: \(duration.isFinite ? String(format: "%.1f", duration) : "unknown")
        Recovery attempts: \(recoveryAttempts)
        Connection: \(NetworkStatus.shared.liveLink)\(liveReport)
        Control D: \(!request.isTV ? "live TV only" : ControlD.current == nil ? "off" : ControlD.paused ? "paused" : "on")\(controlDFinding.map { ", " + $0.label } ?? "")
        Video size: \(player.int("video-params/w") ?? 0) × \(player.int("video-params/h") ?? 0)
        Audio tracks: \(audioTracks.count), subtitle tracks: \(subtitleTracks.count)
        """
    }

    /// How a playlist channel was opened, without its address.
    private var liveReport: String {
        guard isLive, let plan = livePlan else { return "" }
        var lines = ["", "Channel address: \(plan.fromMemory ? "saved on this device" : "from the server"), \(HomeServer.isPrivate(plan.address) ? "home network" : "internet")"]
        if let m = plan.master, plan.list != nil {
            lines.append("Quality: \(m.variants[plan.index].height ?? 0)p, \(m.variants[plan.index].bandwidth / 1000) kbps, one of \(m.variants.count)")
        }
        if !plan.own.isEmpty { lines.append("Connection settings: \(plan.own.keys.sorted().joined(separator: ", "))") }
        lines.append("Speed seen: \(Int(liveSpeed / 1000)) kbps, ran dry: \(liveStalls)")
        if !liveTries.isEmpty { lines.append("Opened: \(liveTries.joined(separator: ", then "))") }
        if let playerError { lines.append("Player said: \(playerError)") }
        if let liveFinding { lines.append("Start check: \(liveFinding.label)") }
        return lines.joined(separator: "\n")
    }


    // MARK: Episodes / channels

    func playNextEpisode() {
        guard nextEpisodeTask == nil, let next = request.upcoming.first else { return }
        saveProgress(force: true)
        scrobble(.stop)
        startNext(next, remaining: Array(request.upcoming.dropFirst()))
    }

    private func startNext(_ episode: EpisodeRef, remaining: [EpisodeRef]) {
        nextEpisodeTask = Task {
            await startEpisode(episode, remaining: remaining)
            nextEpisodeTask = nil
        }
    }

    /// Gets the next episode ready while this one finishes, if it's going to follow.
    private func getNextReady() {
        if let url = resolvedURL { player.settleAhead(url, headers: resolvedHeaders) }
        guard AppSettings.shared.values.autoplayNext, let next = nextEpisode, nextEpisodeTask == nil, hasStarted, !isLive, !isPaused, !stopsBeforeNext,
              limitText == nil, errorText == nil, recoveryTask == nil, !isFindingAlternative, !handoffActive else { return }
        ahead.tick(.init(item: request.item, next: next, source: request.source, position: position, duration: duration, creditsStart: creditsStart), player)
    }

    private var stopsBeforeNext: Bool {
        switch sleepTimer {
        case .off: return false
        case .atEnd: return true
        case .at(let date): return date < Date().addingTimeInterval(remaining)
        }
    }

    private func startEpisode(_ episode: EpisodeRef, remaining: [EpisodeRef]) async {
        statusText = "Finding \(episode.code)…"
        isBuffering = true
        let offline = DownloadManager.shared.offlineSource(request.item, episode: episode)
        let found = offline == nil ? await ahead.sources(request.item, episode) : nil
        let sources = found ?? SourcesModel(item: request.item, episode: episode)
        if offline == nil, found == nil { await sources.load() }
        guard let pick = offline ?? AheadRules.pick(sources.sorted, after: request.source) else {
            errorText = "No source found for \(episode.code)."
            isBuffering = false
            return
        }
        var next = request
        next.episode = episode
        next.source = pick
        next.startPosition = nil
        next.upcoming = remaining
        load(next)
        foundAhead = found != nil
    }

    var channelIndex: Int? {
        guard let id = request.channelID else { return nil }
        return request.channelList.firstIndex { $0.id == id }
    }

    func zap(_ offset: Int) {
        guard let i = channelIndex, !request.channelList.isEmpty else { return }
        let list = request.channelList
        let next = list[(i + offset + list.count) % list.count]
        switchChannel(next)
    }

    func switchChannel(_ channel: XCChannel) {
        let store = DispatcharrStore.shared
        guard let live = store.liveSource(channel.id), let url = live.client.playURL(live.id) else { return }
        let server = live.server
        if let current = request.channelID, current != channel.id { previousChannelID = current }
        var req = request
        req.item = channel.mediaItem(serverID: server.id)
        req.channelID = channel.id
        req.catchup = nil
        if !req.channelList.contains(where: { $0.id == channel.id }) {
            req.channelList = store.channels.contains(where: { $0.id == channel.id }) ? store.channels : req.channelList + [channel]
        }
        req.source = PlaybackSource(id: "live:\(channel.id)", kind: .direct(url, headers: [:]), title: channel.name, provider: server.name)
        LibraryStore.shared.recordChannel(channel.id)
        load(req)
    }

    var currentChannel: XCChannel? { request.channelID.flatMap { id in request.channelList.first { $0.id == id } ?? DispatcharrStore.shared.channel(id) } }

    // MARK: Live quality

    private func follow(_ plan: LivePlan?) {
        livePlan = plan
        liveJudge = LiveTuner.adapts && plan?.list != nil ? plan?.master.map { LiveJudge(master: $0, index: plan?.index ?? 0) } : nil
        liveStalls = 0
        opening()
        if isLive { liveTries = liveTries.suffix(7) + [tryLabel] }
    }

    private var tryLabel: String {
        guard let plan = livePlan else { return "as it is" }
        if plan.whole { return "all qualities" }
        guard plan.list != nil else { return "as it is" }
        guard let master = plan.master else { return "one stream" }
        return master.variants[plan.index].height.map { "\($0)p" } ?? "quality \(plan.index + 1)"
    }

    /// What the player reports from here on is about another file.
    private func opening() {
        isFileLoaded = false
        hasPlayedFile = false
        liveDataAt = .distantPast
        liveDataUntil = 0
        openedAt = Date()
    }

    /// For a channel that didn't start from the app's own list. False when there is nothing else to try.
    private func openAnotherWay() -> Bool {
        guard isLive, !hasStarted, !handoffActive, liveTries.count < 6, let plan = livePlan, plan.list != nil else { return false }
        guard liveWay == nil else { return true }
        isBuffering = true
        statusText = "Trying another way…".localizedUI
        let generation = loadGeneration
        liveWay = Task { [weak self] in
            let (next, finding) = await LiveTuner.another(plan)
            guard let self, !Task.isCancelled, generation == self.loadGeneration else { return }
            self.liveWay = nil
            // What was wrong with the first one is what there is to tell when none works.
            if self.liveFinding == nil, finding.answer != .fine { self.liveFinding = finding }
            guard !self.hasStarted, self.recoveryTask == nil, self.errorText == nil, let url = self.resolvedURL else { return }
            if next.isLocked {
                self.player.command("stop")
                return self.fail(finding.text ?? "")
            }
            self.follow(next)
            self.reopen(url, next)
        }
        return true
    }

    /// Nothing opened after a while: look what the channel sends in the meantime. What can't become a picture isn't worth the wait.
    private func lookEarly() {
        guard isLive, !hasStarted, !isFileLoaded, liveWay == nil, liveWhy == nil, recoveryTask == nil, !isResolving, errorText == nil,
              !handoffActive, !pipBusy, !isInBackground, let plan = livePlan, plan.channel != nil else { return }
        let waited = Date().timeIntervalSince(openedAt)
        if plan.list == nil {
            if waited > 30, liveFinding?.isFinal == true {
                player.command("stop")
                fail(liveFinding?.text ?? "The channel stopped responding.")
            }
            return
        }
        guard waited > 10 else { return }
        let generation = loadGeneration, since = openedAt
        liveWhy = Task { [weak self] in
            let finding = await LiveTuner.why(plan)
            guard let self, !Task.isCancelled, generation == self.loadGeneration else { return }
            self.liveWhy = nil
            guard finding.answer != .fine, !self.hasStarted, !self.isFileLoaded, self.openedAt == since, self.recoveryTask == nil, self.errorText == nil else {
                // Enough video comes: the player just needs its time.
                if self.openedAt == since { self.openedAt = Date().addingTimeInterval(10) }
                return
            }
            if self.liveFinding == nil { self.liveFinding = finding }
            _ = self.openAnotherWay()
        }
    }

    /// Once a second: another quality when this one doesn't fit the connection.
    private func checkQuality() {
        if isFileLoaded, cachedUntil > liveDataUntil + 0.05 {
            liveDataUntil = cachedUntil
            liveDataAt = Date()
        }
        guard isFileLoaded, liveJudge != nil, recoveryTask == nil, liveWay == nil, !isResolving, !handoffActive, !pipBusy, !isInBackground,
              !userPaused, !pausedByInterruption, errorText == nil, let url = resolvedURL else { return }
        let speed = (player.double("cache-speed") ?? 0) * 8
        let next = liveJudge?.tick(speed: speed, waiting: !hasStarted || isBuffering, started: hasStarted)
        if let learned = liveJudge?.learned, learned != liveSpeed {
            liveSpeed = learned
            LiveTuner.learn(learned, isLimit: liveJudge?.isLimit == true)
        }
        guard let next, let plan = livePlan.flatMap({ LiveTuner.change($0, to: next) }) else { return }
        liveJudge?.opened(next)
        livePlan = plan
        opening()
        reopen(url, plan)
    }

    /// The same channel from another list or address, without the start of a new one.
    private func reopen(_ url: URL, _ plan: LivePlan) {
        lastProgressAt = Date()
        lastProgressPosition = -1
        healthyTicks = 0
        isBuffering = true
        liveRangeStart = 0
        liveRangeEnd = 0
        player.load(url, headers: resolvedHeaders, title: request.displayTitle, tv: true, live: true, timeshift: timeshiftConfig(for: request), plan: plan)
    }

    /// A live channel ran dry: each time, gather a little more before going on, so it stops less often.
    private func ranDry() {
        liveStalls += 1
        let base = AppSettings.shared.values.liveBufferSeconds
        player.set("cache-pause-wait", "\(max(base, min(10, base + 2 * liveStalls)))")
    }

    // MARK: Number entry / last channel

    func channel(number: Int) -> XCChannel? {
        request.channelList.first { $0.number == number } ?? DispatcharrStore.shared.channels.first { $0.number == number }
    }

    /// The channel the digits typed so far would tune to.
    var digitPreview: XCChannel? { Int(channelDigits).flatMap { channel(number: $0) } }

    var previousChannel: XCChannel? {
        previousChannelID.flatMap { id in request.channelList.first { $0.id == id } ?? DispatcharrStore.shared.channel(id) }
    }

    /// Adds a digit; tunes 1.5 s after the last one.
    func enterDigit(_ digit: Int) {
        guard request.channelID != nil, (0...9).contains(digit) else { return }
        if channelDigits.count >= 5 { channelDigits = "" }
        channelDigits += String(digit)
        digitTask?.cancel()
        digitTask = Task { [weak self] in
            try? await Task.sleep(nanoseconds: 1_500_000_000)
            guard !Task.isCancelled else { return }
            self?.commitDigits()
        }
    }

    func deleteDigit() {
        guard !channelDigits.isEmpty else { return }
        channelDigits.removeLast()
        if channelDigits.isEmpty { digitTask?.cancel() }
    }

    func commitDigits() {
        digitTask?.cancel()
        let digits = channelDigits
        channelDigits = ""
        guard let n = Int(digits) else { return }
        if let ch = channel(number: n) {
            if ch.id != request.channelID { switchChannel(ch) }
        } else {
            showToast("No channel \(n)")
        }
    }

    func cancelDigits() {
        digitTask?.cancel()
        channelDigits = ""
    }

    func toggleLastChannel() {
        guard let prev = previousChannel else { showToast("No previous channel"); return }
        switchChannel(prev)
    }

    private func refreshProgramme(_ channelID: Int) async {
        let store = DispatcharrStore.shared
        await store.loadEPG(channelID)
        guard request.channelID == channelID else { return }
        currentProgramme = store.nowPlaying(channelID)
        nextProgramme = store.nextUp(channelID)
        updateNowPlaying()
    }

    // MARK: Delegate

    /// Where the film is, for phones that go along with it; nil for live TV.
    var filmTime: FilmTime? {
        guard !isLive else { return nil }
        let clock = isFileLoaded ? player.clock() : nil
        let now = FilmClock.now
        guard let clock else { return FilmTime(now: now * 1000, position: position.isFinite ? position : 0, rate: 0, film: loadGeneration) }
        return FilmTime(now: now * 1000, position: clock.position + (now - clock.at) * clock.speed, rate: clock.speed, film: loadGeneration)
    }

    func mpvPropertyChanged(_ name: String, value: Any?) {
        switch name {
        case "time-pos":
            // Until the new file is open, this is still about the one before.
            if let v = value as? Double, isFileLoaded || isLive {
                position = v
                if abs(v - lastProgressPosition) > 0.05 {
                    lastProgressPosition = v
                    lastProgressAt = Date()
                }
                if v > 0.3 && !hasStarted && isFileLoaded { didStart() }
                if !skipSegments.isEmpty { autoSkipIfNeeded(at: v) }
            }
        case "duration":
            let old = duration
            duration = (value as? Double) ?? 0
            if old <= 0 && duration > 0 && !isLive {
                rebuildSkipSegments()
                if aniSkipSegments.isEmpty { loadAniSkip() }
                if introDBSegments.isEmpty { loadIntroDB() }
            }
        case "pause":
            isPaused = (value as? Bool) ?? false
            updateNowPlaying()
            pipSync?()
            if hasStarted { scrobble(isPaused ? .pause : .start) }
        case "paused-for-cache":
            // Between two channels nothing is loaded, and the spinner stays.
            guard isFileLoaded || !isLive else { return }
            let waiting = (value as? Bool) ?? false
            if waiting, !isBuffering, hasPlayedFile, isLive { ranDry() }
            isBuffering = waiting
        case "core-idle":
            if (value as? Bool) == false, isFileLoaded { hasPlayedFile = true }
            if (value as? Bool) == false, hasStarted { isBuffering = false }
            #if os(tvOS)
            RemoteTV.shared.filmTurned()
            #endif
        case "cache-buffering-state":
            bufferPercent = value as? Int
        case "demuxer-cache-time":
            cachedUntil = (value as? Double) ?? 0
        case "eof-reached":
            if (value as? Bool) == true, isFileLoaded || isLive { handleEndOfStream() }
        case "video-params/sig-peak":
            isHDR = ((value as? Double) ?? 1) > 1
        case "speed":
            speed = (value as? Double) ?? 1
            #if os(tvOS)
            RemoteTV.shared.filmTurned()
            #endif
        case "chapter-list/count":
            chapters = player.chapters()
            rebuildSkipSegments()
        default:
            break
        }
    }

    func mpvFileLoaded() {
        isFileLoaded = true
        statusText = nil
        errorText = nil
        // Asked to play on at the end of a file, mpv pauses again at once, and the next file would start that way.
        if !userPaused, !pausedByInterruption, !handoffActive { player.setFlag("pause", false) }
        // A recovery reload that keeps the user's pause never reports "playing": drop the spinner here.
        if hasStarted && (userPaused || pausedByInterruption) { isBuffering = false }
        duration = player.double("duration") ?? 0
        chapters = player.chapters()
        if fit != .fit { setFit(fit) }
        rebuildSkipSegments()
        loadAniSkip()
        loadIntroDB()
        if timeshiftActive { refreshLiveWindow() }
        #if os(tvOS)
        scheduleDisplayCriteriaMatch()
        #endif
    }

    func mpvEndFile(error: String?) {
        // The file being replaced by a recovery reload: its failure is why we're reloading.
        guard recoveryTask == nil, liveWay == nil else { return }
        if let error {
            playerError = error
            lastFailure = isLive ? hasStarted ? "The channel stopped responding (\(error))." : String(format: "The player can't open this channel (%@).".localizedUI, error)
                : "Playback failed: \(error)"
            // The next try leaves out a quality that never showed a picture.
            if isLive, hasStarted, !hasPlayedFile, let livePlan { LiveTuner.failed(livePlan) }
            // Network errors during/right after a background period, or after playback had started,
            // are retried (with backoff) before anything is shown.
            if (unhealthySinceBackground || hasStarted) && !handoffActive {
                scheduleRecovery(reason: error)
                return
            }
            if openAnotherWay() { return }
            fail(lastFailure ?? error)
        } else if isLive && !handoffActive {
            // A live stream doesn't end: it was cut. Re-tune.
            scheduleRecovery(reason: "stream ended")
        }
    }

    func mpvTracksChanged() { refreshTracks() }

    private func refreshTracks() {
        let all = player.tracks()
        audioTracks = all.filter { $0.kind == .audio }
        subtitleTracks = all.filter { $0.kind == .sub }
        secondSubtitleID = player.int("secondary-sid")
        videoTracks = all.filter { $0.kind == .video }
    }

    private func didStart() {
        hasStarted = true
        isBuffering = false
        statusText = nil
        if let livePlan { LiveTuner.worked(livePlan) }
        if canTryAnotherSource { SourceChoices.shared.played(request.source, item: request.item, episode: request.episode) }
        scrobble(.start)
        updateNowPlaying()
        WatchParty.shared.started(self)
    }

    /// mpv (keep-open) reports EOF both at the real end and when the connection died mid-file
    /// (the demuxer just runs out of data). Only the former is "ended".
    private func handleEndOfStream() {
        guard recoveryTask == nil, !handoffActive else { return }
        if isLive {
            // Live streams don't end: the connection was cut (typically after a suspension). Re-tune.
            scheduleRecovery(reason: "stream ended")
            return
        }
        let reachedEnd = duration <= 0 ? hasStarted : position >= duration - 20
        if reachedEnd {
            didReachEnd()
        } else {
            // EOF far from the end (or before anything played): the stream dropped.
            scheduleRecovery(reason: "the stream was interrupted")
        }
    }

    // MARK: Sleep timer

    enum SleepTimer: Equatable { case off, at(Date), atEnd }
    /// Lasts across episodes and channel changes.
    private(set) var sleepTimer: SleepTimer = .off

    func sleep(minutes: Int) { sleepTimer = .at(Date().addingTimeInterval(Double(minutes) * 60)) }
    func cancelSleep() { sleepTimer = .off }
    /// At the end of the film or episode; on live TV, of the current programme.
    func sleepAtEnd() {
        if !isLive { sleepTimer = .atEnd } else if let end = currentProgramme?.end { sleepTimer = .at(end) }
    }

    private func fallAsleep() {
        sleepTimer = .off
        if !isPaused { setPausedByUser(true) }
        // Let the screen turn off; playing again keeps it on (see setPausedByUser).
        UIApplication.shared.isIdleTimerDisabled = false
    }

    private func didReachEnd() {
        guard !isLive else { return }
        ended = true
        saveProgress(force: true)
        if sleepTimer == .atEnd {
            fallAsleep()
        } else if AppSettings.shared.values.autoplayNext, nextEpisode != nil {
            playNextEpisode()
        }
    }

    private func tick() async {
        saveProgress(force: false)
        trackHealth()
        if isLive {
            checkQuality()
            lookEarly()
        }
        if case .at(let date) = sleepTimer, Date() >= date { fallAsleep() }
        commitSeekChain()
        if !isLive, !handoffActive {
            subtitleSync.tick(position: position, duration: duration, calm: hasStarted && !isBuffering && !isInBackground && errorText == nil)
        }
        WatchParty.shared.tick(self)
        // Playing on through AirPlay counts too.
        let limit = WatchTime.shared.tick(watching, running: handoffActive || (partyReady && !isPaused))
        if limit != limitText { limitText = limit }
        if limit != nil, !isPaused { applyPause(true) }
        getNextReady()
        if timeshiftActive { refreshLiveWindow() }
        if showStats { refreshStats() }
        if let hash = resolvedTorrentHash {
            // Polled every second while a torrent plays: drives the top-bar chip and the stats overlay.
            if let status = try? await TorrentEngine.shared.status(hash) {
                torrentStatus = status
                torrentAnsweredAt = Date()
                if status.downloadSpeed > 10_000 { torrentDataAt = Date() }
            }
            if let t = torrentStatus, isBuffering, !hasStarted {
                statusText = "Buffering · \(t.activePeers) peers · \(t.speedText)"
            }
        }
        sampleThroughput()
        if isLive, let p = currentProgramme, p.end < Date(), let id = request.channelID {
            await refreshProgramme(id)
        }
    }

    private var watching: WatchTime.Playing {
        let item = request.item
        let id = item.imdbID ?? item.tmdbID.map { "tmdb:\($0)" } ?? item.id
        if isLive {
            return .init(kind: "live", key: "live:\(request.channelID ?? 0)", title: item.title, detail: currentProgramme?.title ?? "")
        }
        if let catchup = request.catchup {
            return .init(kind: "live", key: "catchup:\(request.channelID ?? 0):\(Int(catchup.start.timeIntervalSince1970))", title: catchup.title, detail: item.title)
        }
        switch item.type {
        case .series:
            return .init(kind: "series", key: "series:\(id):\(request.episode?.code ?? "")", title: item.title, detail: request.displaySubtitle ?? "")
        case .movie: return .init(kind: "movie", key: "movie:\(id)", title: item.title)
        default: return .init(kind: "other", key: item.id, title: item.title)
        }
    }

    private func saveProgress(force: Bool) {
        guard hasStarted, !isLive, duration > 0 else { return }
        guard force || abs(position - lastSavedPosition) >= 10 else { return }
        lastSavedPosition = position
        LibraryStore.shared.updateProgress(item: request.item, episode: request.episode, position: position, duration: duration)
        LibraryStore.shared.queueNextEpisode(item: request.item, after: request.episode, next: request.upcoming.first)
    }

    private func scrobble(_ action: TraktService.ScrobbleAction) {
        guard !isLive, request.item.type == .movie || request.item.type == .series else { return }
        let item = request.item, ep = request.episode
        let progress = duration > 0 ? position / duration : 0
        Task { await TraktService.shared.scrobble(action, item: item, episode: ep, progress: progress) }
    }

    private func refreshStats() {
        func s(_ k: String) -> String? { player.string(k) }
        var rows: [(String, String)] = []
        if let w = player.int("video-params/w"), let h = player.int("video-params/h") { rows.append(("Resolution", "\(w)×\(h)")) }
        if let c = s("video-codec") { rows.append(("Video", c)) }
        if let hw = s("hwdec-current") { rows.append(("Decoder", hw == "no" ? "software" : hw)) }
        if let fps = player.double("estimated-vf-fps") { rows.append(("FPS", String(format: "%.2f", fps))) }
        if let br = player.double("video-bitrate") { rows.append(("Video bitrate", "\(Int(br / 1000)) kbps")) }
        if let gamma = s("video-params/gamma"), let prim = s("video-params/primaries") { rows.append(("Color", "\(prim) / \(gamma)")) }
        if let a = s("audio-codec-name") { rows.append(("Audio", a + (s("audio-params/channels").map { " · \($0)" } ?? ""))) }
        if let d = player.int("frame-drop-count") { rows.append(("Dropped frames", "\(d)")) }
        if let c = player.double("demuxer-cache-duration") { rows.append(("Buffer", String(format: "%.1fs", c))) }
        if isLive, let plan = livePlan, let m = plan.master {
            rows.append(("Quality", "\(m.variants[plan.index].height ?? 0)p of \(m.variants.count)" + (liveSpeed > 0 ? " · \(Int(liveSpeed / 1000)) kbps seen" : "")))
        }
        if let t = torrentStatus {
            rows.append(("Torrent", t.statText.isEmpty ? "Active" : t.statText))
            rows.append(("Peers", "\(t.activePeers) active / \(t.totalPeers) total · \(t.seeders) seeders"))
            rows.append(("Download", t.speedText))
            rows.append(("Upload", "\(Int64(t.uploadSpeed).byteText)/s"))
            if t.preloadSize > 0 { rows.append(("Preload", "\(t.preloaded.byteText) / \(t.preloadSize.byteText)")) }
            if t.size > 0 { rows.append(("Downloaded", "\(t.loaded.byteText) / \(t.size.byteText)")) }
        }
        if timeshiftActive {
            rows.append(("Timeshift", "\(Int(liveWindow / 60)) min buffered · \(Int(behindLive))s behind"))
        }
        if volume != 100 || nightMode || dialogueBoost {
            rows.append(("Audio FX", "vol \(volume)%" + (nightMode ? " · night" : "") + (dialogueBoost ? " · dialogue" : "")))
        }
        stats = rows
    }

    /// Torrent fill shown in the top-bar chip: preload buffer while it fills, else overall progress.
    var torrentBufferPercent: Int? {
        guard let t = torrentStatus else { return nil }
        if t.preloadSize > 0 { return min(100, Int(Double(t.preloaded) * 100 / Double(t.preloadSize))) }
        if t.size > 0 { return min(100, Int(Double(t.loaded) * 100 / Double(t.size))) }
        return nil
    }

    // MARK: Background / foreground recovery

    private func observeLifecycle() {
        guard lifecycleObservers.isEmpty else { return }
        let center = NotificationCenter.default
        // All three are delivered on the main queue (`queue: .main`).
        lifecycleObservers = [
            center.addObserver(forName: UIApplication.didEnterBackgroundNotification, object: nil, queue: .main) { [weak self] _ in
                MainActor.assumeIsolated { () -> Void in self?.appDidEnterBackground() }
            },
            center.addObserver(forName: UIApplication.didBecomeActiveNotification, object: nil, queue: .main) { [weak self] _ in
                MainActor.assumeIsolated { () -> Void in self?.appDidBecomeActive() }
            },
            center.addObserver(forName: AVAudioSession.interruptionNotification, object: AVAudioSession.sharedInstance(),
                               queue: .main) { [weak self] note in
                let rawType = note.userInfo?[AVAudioSessionInterruptionTypeKey] as? UInt
                let began = rawType.flatMap(AVAudioSession.InterruptionType.init(rawValue:)) == .began
                let rawOptions = note.userInfo?[AVAudioSessionInterruptionOptionKey] as? UInt ?? 0
                let shouldResume = AVAudioSession.InterruptionOptions(rawValue: rawOptions).contains(.shouldResume)
                MainActor.assumeIsolated { () -> Void in self?.audioInterruption(began: began, shouldResume: shouldResume) }
            },
        ]
    }

    private var pipBusy: Bool {
        #if os(iOS)
        if let pip = pipStorage as? PiPController { return pip.isActive || pip.isStarting }
        #endif
        return false
    }

    private func appDidEnterBackground() {
        isInBackground = true
        backgroundedAt = Date()
        unhealthySinceBackground = true
        healthyTicks = 0
        foregroundTask?.cancel()
        saveProgress(force: true)
    }

    /// Also fires after Control Center / notification banners; only acts after a real background trip.
    private func appDidBecomeActive() {
        guard isInBackground else { return }
        isInBackground = false
        let away = backgroundedAt.map { Date().timeIntervalSince($0) } ?? 0
        backgroundedAt = nil
        // Time spent suspended is not a stall; measure from now.
        lastProgressAt = Date()
        reactivateAudio()
        foregroundTask?.cancel()
        foregroundTask = Task { [weak self] in
            // Give mpv a moment to bring video back and report what state it is in.
            try? await Task.sleep(nanoseconds: 1_500_000_000)
            guard let self, !Task.isCancelled else { return }
            await self.foregroundCheck(away: away)
        }
    }

    private func foregroundCheck(away: TimeInterval) async {
        guard recoveryTask == nil, !handoffActive, !pipBusy, !isResolving, !ended else { return }
        let eof = player.flag("eof-reached")
        let nearEnd = duration > 0 && position >= duration - 20
        if errorText != nil || player.flag("idle-active") || (eof && (isLive || !nearEnd)) {
            // Failed while away (error shown, file unloaded, or the stream ran dry): reload now.
            recoveryAttempts = 0
            errorText = nil
            scheduleRecovery(reason: lastFailure ?? "returned from the background", delay: 0)
            return
        }
        guard case .torrent(let source) = request.source.kind, away > 3 else { return }
        // The engine may have died (or dropped the torrent) while the app was suspended: revive it and
        // re-add the torrent with its trackers before mpv reconnects to /stream by hash alone.
        let generation = loadGeneration
        let health = await TorrentEngine.shared.ensureRunning()
        guard generation == loadGeneration, recoveryTask == nil, !handoffActive else { return }
        if health.restarted || !health.reachable {
            scheduleRecovery(reason: TorrentEngine.shared.lastError ?? "the torrent engine restarted", delay: 0)
        } else {
            _ = try? await TorrentEngine.shared.add(source)
        }
    }

    private func reactivateAudio() {
        // Only when we mean to play: activating would stop another app's music under a paused player.
        guard !userPaused, !handoffActive else { return }
        try? AVAudioSession.sharedInstance().setActive(true)
        if pausedByInterruption {
            // iOS often never sends "interruption ended" (the other app didn't deactivate its session).
            pausedByInterruption = false
            player.command("ao-reload")
            if !userPaused && !handoffActive { player.setFlag("pause", false) }
        }
    }

    private func audioInterruption(began: Bool, shouldResume: Bool) {
        if began {
            // Another app took the audio: pause like any media app (and remember it wasn't the user).
            if !userPaused && !isPaused && !handoffActive {
                pausedByInterruption = true
                player.setFlag("pause", true)
            }
        } else {
            try? AVAudioSession.sharedInstance().setActive(true)
            // The audio unit may not come back by itself after an interruption.
            player.command("ao-reload")
            if pausedByInterruption && !userPaused && !handoffActive && (shouldResume || !isInBackground) {
                player.setFlag("pause", false)
            }
            pausedByInterruption = false
            lastProgressAt = Date()
        }
    }

    /// Called every second: watches for a stall after a background trip and resets the retry budget
    /// once playback has been healthy for a while.
    private func trackHealth() {
        let progressing = Date().timeIntervalSince(lastProgressAt) < 2.5
        if progressing && !isPaused {
            healthyTicks += 1
            if healthyTicks >= 20, isPastFailure {
                recoveryAttempts = 0
                autoSwitches = 0
                failurePosition = nil
                lastFailure = nil
                if !isInBackground { unhealthySinceBackground = false }
            }
        } else if !isPaused {
            healthyTicks = 0
        }

        // Stall watchdog: only while foreground playback is expected to advance.
        guard !isInBackground, recoveryTask == nil, liveWay == nil, !isFindingAlternative, !isResolving, !handoffActive, !pipBusy,
              !userPaused, !pausedByInterruption, !ended, errorText == nil, resolvedURL != nil,
              hasStarted || isLive else { return }
        let limit: TimeInterval = isLive ? liveStallLimit : (resolvedTorrentHash != nil ? torrentStallLimit : 20)
        if Date().timeIntervalSince(lastProgressAt) > limit {
            if openAnotherWay() { return }
            scheduleRecovery(reason: "playback stalled")
        }
    }

    private var isPastFailure: Bool {
        guard let failed = failurePosition else { return true }
        return position > failed + 20
    }

    /// How long a live channel may show nothing new before it is tuned again. On a slow link opening one takes a
    /// while, and as long as data arrives a reload would only start over (the player itself gives up on an
    /// address that doesn't answer for 30 s).
    private var liveStallLimit: TimeInterval {
        if !isFileLoaded { return 35 }
        return Date().timeIntervalSince(liveDataAt) < 10 ? 45 : 15
    }

    /// How long a torrent may stall before it is reloaded. mpv carries on by itself when peers come back,
    /// while a reload throws the buffer away and repeats the last seconds, so be patient as long as the
    /// engine answers, and more so while data still arrives.
    private var torrentStallLimit: TimeInterval {
        let now = Date()
        if now.timeIntervalSince(torrentAnsweredAt) > 15 { return 30 }
        return now.timeIntervalSince(torrentDataAt) < 15 ? 180 : 90
    }

    /// Reloads the current source behind the buffering UI: VOD/torrent/catch-up at the last position
    /// (re-resolving it: torrent re-added, fresh headers), live channels re-tuned at the live edge
    /// (a timeshift buffer starts over). Keeps the user's pause state. After
    /// `maxRecoveryAttempts` failures in a row the error is shown.
    private func scheduleRecovery(reason: String, delay: Double? = nil) {
        guard recoveryTask == nil, !handoffActive, !isFindingAlternative, !homeLost else { return }
        liveWay?.cancel(); liveWay = nil
        liveWhy?.cancel(); liveWhy = nil
        recoveryAttempts += 1
        guard recoveryAttempts <= Self.maxRecoveryAttempts else {
            fail(lastFailure ?? (isLive ? "The channel stopped responding." : "Playback stopped: \(reason)"))
            return
        }
        let attempt = recoveryAttempts
        let wait = delay ?? [0.5, 2.0, 5.0][min(attempt - 1, 2)]
        let req = request
        let generation = loadGeneration
        // A reload that failed before reaching its start position can report 0: keep the real one.
        let from = position < 5 ? max(position, failurePosition ?? 0) : position
        if hasStarted, !req.isLive { failurePosition = max(from, failurePosition ?? 0) }
        let resumeAt: Double? = req.isLive ? nil : (hasStarted ? max(0, from - 2) : (req.startPosition ?? resumePosition(for: req)))
        let stayPaused = userPaused
        // The saved address may have changed: the second try asks the server, or already the first when nothing was
        // seen yet from that address.
        let asksServer = attempt == 2 || (attempt == 1 && !hasStarted && livePlan?.fromMemory == true)
        errorText = nil
        ended = false
        isBuffering = true
        statusText = attempt == 1 ? "Reconnecting…" : "Reconnecting… (try \(attempt) of \(Self.maxRecoveryAttempts))"
        recoveryTask = Task { [weak self] in
            if wait > 0 { try? await Task.sleep(nanoseconds: UInt64(wait * 1_000_000_000)) }
            guard let self, !Task.isCancelled, generation == self.loadGeneration else { return }
            // Pooled connections may be dead after a suspension.
            await HTTPClient.shared.flushConnections()
            var source = req.source
            if req.isLive, let id = req.channelID, let live = DispatcharrStore.shared.liveSource(id), let url = asksServer && !ServerSync.shared.homeUnreachable ? live.client.liveURL(live.id) : live.client.playURL(live.id) {
                source.kind = .direct(url, headers: [:])
            }
            do {
                let (url, headers) = try await self.resolve(source)
                self.lastProgressPosition = -1
                self.lookForHome(url)
                let plan = req.isLive ? try await LiveTuner.plan(channel: req.channelID, url: url) : nil
                guard !Task.isCancelled, generation == self.loadGeneration else { return }
                self.resolvedURL = url
                self.resolvedHeaders = headers
                let timeshift = self.timeshiftConfig(for: req)
                self.timeshiftActive = timeshift != nil
                self.liveRangeStart = 0
                self.liveRangeEnd = 0
                if timeshift != nil { self.usedTimeshift = true }
                self.lastProgressAt = Date()
                self.lastProgressPosition = -1
                self.healthyTicks = 0
                self.recoveryTask = nil
                // mpv keeps `pause` across loadfile; keep-open set it at EOF. Restore the user's choice.
                self.player.setFlag("pause", stayPaused)
                // Exact, also for torrents: starting at the keyframe would repeat more of what was just seen.
                self.player.setStartPrecision(exact: true)
                self.follow(plan)
                self.player.load(url, start: resumeAt, headers: headers, title: req.displayTitle, tv: req.isTV, live: req.isLive, timeshift: timeshift, plan: plan)
                self.updateNowPlaying()
            } catch {
                guard !Task.isCancelled, generation == self.loadGeneration else { return }
                self.lastFailure = error.localizedDescription
                self.recoveryTask = nil
                self.scheduleRecovery(reason: error.localizedDescription)
            }
        }
    }

    // MARK: System integration

    private func configureAudioSession() {
        let session = AVAudioSession.sharedInstance()
        try? session.setCategory(.playback, mode: .moviePlayback)
        try? session.setActive(true)
    }

    private func configureRemoteCommands() {
        let center = MPRemoteCommandCenter.shared()
        center.togglePlayPauseCommand.removeTarget(nil)
        center.playCommand.removeTarget(nil)
        center.pauseCommand.removeTarget(nil)
        center.changePlaybackPositionCommand.removeTarget(nil)
        center.togglePlayPauseCommand.addTarget { [weak self] _ in self?.togglePause(); return .success }
        center.playCommand.addTarget { [weak self] _ in self?.setPausedByUser(false); return .success }
        center.pauseCommand.addTarget { [weak self] _ in self?.setPausedByUser(true); return .success }
        center.changePlaybackPositionCommand.addTarget { [weak self] e in
            guard let e = e as? MPChangePlaybackPositionCommandEvent else { return .commandFailed }
            self?.seek(to: e.positionTime)
            return .success
        }
    }

    private func updateNowPlaying() {
        var info: [String: Any] = [
            MPMediaItemPropertyTitle: title,
            MPNowPlayingInfoPropertyPlaybackRate: isPaused ? 0.0 : 1.0,
            MPNowPlayingInfoPropertyIsLiveStream: isLive,
        ]
        if let subtitle { info[MPMediaItemPropertyArtist] = subtitle }
        if !isLive, duration > 0 {
            info[MPMediaItemPropertyPlaybackDuration] = duration
            info[MPNowPlayingInfoPropertyElapsedPlaybackTime] = position
        }
        MPNowPlayingInfoCenter.default().nowPlayingInfo = info
    }
}
