import Foundation
import Observation

/// One live channel in the multiview grid, with its own mpv instance.
@MainActor
@Observable
final class MultiviewTile: Identifiable, MPVPlayerDelegate {
    let id = UUID()
    private(set) var channel: XCChannel
    let player: MPVPlayer
    private(set) var isBuffering = true
    private(set) var hasStarted = false
    private(set) var errorText: String?
    private(set) var isMuted = true

    init(channel: XCChannel, compact: Bool) {
        self.channel = channel
        let s = AppSettings.shared.values
        // Always hardware-decode in multiview: several software decoders would overwhelm the device.
        let hwdec = s.hwdec == .software ? HardwareDecoding.videotoolbox.rawValue : s.hwdec.rawValue
        player = MPVPlayer(options: .init(
            hwdec: hwdec, hdr: s.hdrPassthrough, cacheMB: compact ? 16 : 32, userAgent: s.customUserAgent,
            audioLanguage: s.preferredAudioLanguage, subtitleLanguage: s.preferredSubtitleLanguage,
            autoSubtitles: false, subtitleScale: s.subtitleScale))
        player.delegate = self
        player.set("mute", "yes")
        applyCompact(compact)
    }

    func load() {
        guard let live = DispatcharrStore.shared.liveSource(channel.id), let url = live.client.playURL(live.id) else {
            errorText = "No Dispatcharr server"
            isBuffering = false
            return
        }
        errorText = nil
        isBuffering = true
        hasStarted = false
        plan = nil
        finding = nil
        askedHome = false
        open(url)
    }

    private var plan: LivePlan?
    private var opening: Task<Void, Never>?
    /// What the channel sent instead of video.
    private var finding: LiveCheck.Finding?
    private var askedHome = false

    /// Another quality, or the channel's address as it is. False when that was tried.
    private func openAnotherWay() -> Bool {
        guard !hasStarted, let plan, plan.list != nil else { return false }
        let title = channel.name
        opening?.cancel()
        opening = Task { [weak self] in
            let (next, finding) = await LiveTuner.another(plan)
            guard let self, !Task.isCancelled, let url = URL(string: next.address) else { return }
            if self.finding == nil, finding.answer != .fine { self.finding = finding }
            self.plan = next
            self.player.load(url, title: title, tv: true, live: true, plan: next)
        }
        return true
    }

    private func open(_ url: URL) {
        opening?.cancel()
        let channel = self.channel
        opening = Task { [weak self] in
            do {
                let plan = try await LiveTuner.plan(channel: channel.id, url: url, tile: true)
                guard let self, !Task.isCancelled else { return }
                self.plan = plan
                self.player.load(url, title: channel.name, tv: true, live: true, plan: plan)
            } catch {
                guard let self, !Task.isCancelled else { return }
                self.mpvEndFile(error: error.localizedDescription)
            }
        }
    }

    func replace(with channel: XCChannel) {
        self.channel = channel
        load()
    }

    func setMuted(_ muted: Bool) {
        isMuted = muted
        player.set("mute", muted ? "yes" : "no")
    }

    /// With 3–4 tiles, decode with fewer threads and keep less in memory.
    func applyCompact(_ compact: Bool) {
        player.set("vd-lavc-threads", compact ? "2" : "0")
        player.set("demuxer-max-bytes", compact ? "16MiB" : "32MiB")
    }

    func shutdown() {
        opening?.cancel()
        player.delegate = nil
        player.command("stop")
        player.shutdown()
    }

    // MARK: MPVPlayerDelegate

    func mpvPropertyChanged(_ name: String, value: Any?) {
        switch name {
        case "time-pos":
            if let v = value as? Double, v > 0.3, !hasStarted {
                hasStarted = true
                isBuffering = false
                if let plan { LiveTuner.worked(plan) }
            }
        case "paused-for-cache":
            isBuffering = (value as? Bool) ?? false
        case "core-idle":
            if (value as? Bool) == false, hasStarted { isBuffering = false }
        default:
            break
        }
    }

    func mpvFileLoaded() { errorText = nil }

    func mpvEndFile(error: String?) {
        if let error {
            if openAnotherWay() { return }
            if !askedHome, plan?.fromMemory == true, !hasStarted, !ServerSync.shared.homeUnreachable, let live = DispatcharrStore.shared.liveSource(channel.id), let url = live.client.liveURL(live.id) {
                // The saved address may be what failed.
                plan = nil
                askedHome = true
                return open(url)
            }
            errorText = hasStarted ? error : finding?.text ?? error
            isBuffering = false
        }
    }

    func mpvTracksChanged() {}
}

/// State of the multiview grid: up to `MultiviewLimits.maxTiles` tiles, exactly one with sound.
@MainActor
@Observable
final class MultiviewModel {
    private(set) var tiles: [MultiviewTile] = []
    private(set) var audioTileID: UUID?

    var maxTiles: Int { MultiviewLimits.maxTiles }
    var canAdd: Bool { tiles.count < maxTiles }
    var isCompact: Bool { tiles.count > 2 }
    var channelIDs: Set<Int> { Set(tiles.map(\.channel.id)) }

    init(channels: [XCChannel]) {
        RadioPlayer.shared.makeWay()
        for ch in channels { add(ch) }
    }

    func add(_ channel: XCChannel) {
        guard canAdd, !channelIDs.contains(channel.id) else { return }
        let tile = MultiviewTile(channel: channel, compact: tiles.count + 1 > 2)
        tiles.append(tile)
        tile.load()
        if audioTileID == nil { setAudio(tile.id) } else { tile.setMuted(true) }
        updateCompact()
    }

    func replace(_ id: UUID, with channel: XCChannel) {
        guard !tiles.contains(where: { $0.id != id && $0.channel.id == channel.id }) else { return }
        guard let tile = tiles.first(where: { $0.id == id }) else { return }
        tile.replace(with: channel)
    }

    func remove(_ id: UUID) {
        guard let i = tiles.firstIndex(where: { $0.id == id }) else { return }
        let tile = tiles.remove(at: i)
        tile.shutdown()
        if audioTileID == id {
            audioTileID = nil
            if let first = tiles.first { setAudio(first.id) }
        }
        updateCompact()
    }

    func setAudio(_ id: UUID) {
        guard audioTileID != id || tiles.contains(where: { $0.id == id && $0.isMuted }) else { return }
        audioTileID = id
        for t in tiles { t.setMuted(t.id != id) }
    }

    func shutdown() {
        for t in tiles { t.shutdown() }
        tiles = []
        audioTileID = nil
    }

    private func updateCompact() {
        let compact = isCompact
        for t in tiles { t.applyCompact(compact) }
    }
}
