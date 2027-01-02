#if os(iOS)
import AVKit
import AVFoundation
import CoreMedia
import CoreVideo
import Observation
import SwiftUI
import UIKit

/// Holds the layers Picture in Picture can use. It sits behind the mpv surface in the player,
/// because AVKit needs its source layer to be in the window.
final class PiPLayerHostView: UIView {
    let playerLayer = AVPlayerLayer()
    private(set) var sampleLayer = AVSampleBufferDisplayLayer()

    override init(frame: CGRect) {
        super.init(frame: frame)
        backgroundColor = .black
        isUserInteractionEnabled = false
        playerLayer.videoGravity = .resizeAspect
        sampleLayer.videoGravity = .resizeAspect
        layer.addSublayer(playerLayer)
        layer.addSublayer(sampleLayer)
    }

    required init?(coder: NSCoder) { fatalError() }

    /// A used layer may be refused the next time.
    func renewSampleLayer() {
        sampleLayer.removeFromSuperlayer()
        sampleLayer = AVSampleBufferDisplayLayer()
        sampleLayer.videoGravity = .resizeAspect
        sampleLayer.frame = bounds
        layer.addSublayer(sampleLayer)
    }

    override func layoutSubviews() {
        super.layoutSubviews()
        CATransaction.begin()
        CATransaction.setDisableActions(true)
        playerLayer.frame = bounds
        sampleLayer.frame = bounds
        CATransaction.commit()
    }
}

struct PiPHostSurface: UIViewRepresentable {
    let controller: PiPController
    func makeUIView(context: Context) -> PiPLayerHostView { controller.hostView }
    func updateUIView(_ uiView: PiPLayerHostView, context: Context) {}
}

/// Picture in Picture for the mpv player.
///
/// mpv draws into a CAMetalLayer, which AVKit can't use. Two strategies:
/// - **Hand-off** (MP4/MOV/HLS): an AVPlayer takes over at the current position and PiP uses its
///   AVPlayerLayer. mpv pauses; when PiP ends, mpv resumes where AVPlayer stopped.
/// - **Software** (MKV/TS/live): a second mpv instance using mpv's software render API takes over
///   at the current position and renders PiP-sized frames into an AVSampleBufferDisplayLayer. It
///   never touches the GPU, so it keeps playing while the app is in the background.
@MainActor
@Observable
final class PiPController {
    enum Mode { case handoff, frames }

    private(set) var isActive = false
    private(set) var isStarting = false
    private(set) var mode: Mode?

    let hostView: PiPLayerHostView
    @ObservationIgnored private weak var model: PlayerModel?
    @ObservationIgnored private var pip: AVPictureInPictureController?
    @ObservationIgnored private var proxy: PiPDelegateProxy?
    @ObservationIgnored private var avPlayer: AVPlayer?
    @ObservationIgnored private var renderer: MPVSoftwareRenderer?
    @ObservationIgnored private var startTask: Task<Void, Never>?
    /// The player let go of the stream, and has to open it again afterwards.
    @ObservationIgnored private var tookConnection = false
    /// Opens it again once the other player is gone.
    @ObservationIgnored private var reopenTask: Task<Void, Never>?
    /// iOS said that the window is on its way.
    @ObservationIgnored private var opening = false
    /// What iOS answered when it didn't start.
    @ObservationIgnored private var refused: String?

    static var isSupported: Bool { AVPictureInPictureController.isPictureInPictureSupported() }

    init() {
        hostView = PiPLayerHostView(frame: .zero)
    }

    // MARK: Start / stop

    func toggle(model: PlayerModel) {
        if isActive || isStarting { stop(resume: true) } else { start(model: model) }
    }

    func start(model: PlayerModel) {
        guard pip == nil, !isStarting, Self.isSupported, model.hasStarted, let url = model.resolvedURL else { return }
        guard hostView.window != nil, !hostView.bounds.isEmpty else {
            return model.showToast("Picture in Picture can't start: the player isn't on screen")
        }
        self.model = model
        isStarting = true
        if let reopenTask { reopenTask.cancel(); self.reopenTask = nil; tookConnection = true }
        let playing = !model.isPaused
        let position = model.position
        takeSound()
        model.pauseForHandoff()
        model.showToast("Starting Picture in Picture…")
        startTask = Task { [weak self] in await self?.begin(url, model, at: position, playing: playing) }
    }

    /// Opens the stream a second time and waits for its picture: AVKit only takes a layer that shows something.
    private func begin(_ url: URL, _ model: PlayerModel, at position: Double, playing: Bool) async {
        let proxy = PiPDelegateProxy()
        proxy.owner = self
        proxy.paused = !playing
        proxy.live = model.isLive
        proxy.duration = model.duration
        proxy.position = position
        self.proxy = proxy
        var source: AVPictureInPictureController.ContentSource?
        if !model.isLive, model.isAVPlayerCompatible, await openHandoff(url, model, at: position, playing: playing) {
            source = .init(playerLayer: hostView.playerLayer)
        }
        guard !Task.isCancelled else { return }
        if source == nil {
            let problem = await openFrames(url, model, at: position, playing: playing)
            guard !Task.isCancelled else { return }
            if let problem { return giveUp(problem) }
            source = .init(sampleBufferDisplayLayer: hostView.sampleLayer, playbackDelegate: proxy)
        }
        guard let source else { return }
        // iOS may refuse the first time and take a new controller right after.
        for attempt in 1...3 {
            let controller = AVPictureInPictureController(contentSource: source)
            controller.requiresLinearPlayback = model.isLive
            controller.delegate = proxy
            controller.canStartPictureInPictureAutomaticallyFromInline = false
            pip = controller
            refused = nil
            opening = false
            // Asked in the moment it is made, a controller never answers, though it says that it's possible.
            try? await Task.sleep(nanoseconds: 1_000_000_000)
            // `isPictureInPicturePossible` turns true a moment later, and only an app on screen may start it.
            guard await wait(15, { controller.isPictureInPicturePossible && UIApplication.shared.applicationState == .active ? true : nil }) else {
                return giveUp("iOS doesn't allow it right now")
            }
            refreshProxyFromRenderer()
            // The player that let go of the stream may have ended the session.
            takeSound()
            print("PIP   asks, session \(AVAudioSession.sharedInstance().category.rawValue)")
            controller.startPictureInPicture()
            // No sign within a few seconds: ask again. Once it opens, it may take its time.
            _ = await wait(6, { self.opening || self.isActive || self.refused != nil ? true : nil })
            if await wait(opening ? 20 : 0, { self.isActive ? true : self.refused != nil ? false : nil }) { return }
            guard !Task.isCancelled else { return }
            if attempt == 3 { return giveUp("iOS refused it (\(refused ?? "no answer"))") }
            if opening { controller.stopPictureInPicture() }
            controller.delegate = nil
            pip = nil
            try? await Task.sleep(nanoseconds: 700_000_000)
            guard !Task.isCancelled else { return }
        }
    }

    /// AVPlayer plays on. False when it can't open the file, whatever its name says.
    private func openHandoff(_ url: URL, _ model: PlayerModel, at position: Double, playing: Bool) async -> Bool {
        mode = .handoff
        let options: [String: Any]? = model.resolvedHeaders.isEmpty ? nil : ["AVURLAssetHTTPHeaderFieldsKey": model.resolvedHeaders]
        let item = AVPlayerItem(asset: AVURLAsset(url: url, options: options))
        let player = AVPlayer(playerItem: item)
        player.allowsExternalPlayback = true
        hostView.playerLayer.player = player
        hostView.playerLayer.isHidden = false
        hostView.sampleLayer.isHidden = true
        player.seek(to: CMTime(seconds: max(0, position), preferredTimescale: 600), toleranceBefore: .zero, toleranceAfter: .zero, completionHandler: { _ in })
        if playing { player.play() }
        avPlayer = player
        let layer = hostView.playerLayer
        if await wait(12, { item.status == .failed ? false : item.status == .readyToPlay && layer.isReadyForDisplay ? true : nil }) { return true }
        guard !Task.isCancelled else { return false }
        player.pause()
        layer.player = nil
        avPlayer = nil
        return false
    }

    /// The second mpv plays on. Returns what went wrong.
    private func openFrames(_ url: URL, _ model: PlayerModel, at position: Double, playing: Bool) async -> String? {
        mode = .frames
        hostView.playerLayer.isHidden = true
        hostView.renewSampleLayer()
        guard let renderer = MPVSoftwareRenderer(layer: hostView.sampleLayer, userAgent: AppSettings.shared.values.customUserAgent) else {
            return "the second player didn't start"
        }
        self.renderer = renderer
        // A channel's provider may allow one connection only: let go of it first. For a file, when it turns out to be so.
        if model.isLive { await letGo(model) }
        for attempt in 1...3 {
            guard !Task.isCancelled else { return nil }
            renderer.load(url, start: model.isLive ? nil : position, headers: model.resolvedHeaders, tv: model.request.isTV, live: model.isLive, plan: model.livePlan)
            renderer.setPaused(!playing)
            if await wait(model.isLive ? 20 : 30, { renderer.hasPicture ? true : renderer.failure != nil ? false : nil }) { return nil }
            guard !Task.isCancelled else { return nil }
            guard let failure = renderer.failure else { return "no picture came in time" }
            if attempt == 3 { return "the stream didn't open again (\(failure))" }
            if !tookConnection { await letGo(model) }
            // The provider may need a moment to notice that the first one is gone.
            try? await Task.sleep(nanoseconds: 1_500_000_000)
        }
        return nil
    }

    private func letGo(_ model: PlayerModel) async {
        tookConnection = true
        model.player.command("stop")
        _ = await wait(2) { model.player.flag("idle-active") ? true : nil }
    }

    /// Asks ten times a second. `answer`: nil to go on waiting. False also when the time is up.
    private func wait(_ seconds: Double, _ answer: () -> Bool?) async -> Bool {
        let end = Date().addingTimeInterval(seconds)
        while !Task.isCancelled {
            if let done = answer() { return done }
            if Date() > end { return false }
            try? await Task.sleep(nanoseconds: 100_000_000)
        }
        return false
    }

    /// A trailer on the page behind the player leaves the sound in a mode that Picture in Picture waits long for.
    private func takeSound() {
        let session = AVAudioSession.sharedInstance()
        if session.category != .playback { try? session.setCategory(.playback, mode: .moviePlayback) }
        try? session.setActive(true)
    }

    private func giveUp(_ reason: String) {
        guard !Task.isCancelled else { return }
        let model = self.model
        stop(resume: true)
        model?.showToast("Picture in Picture can't start: \(reason)")
    }

    /// Ends PiP and hands playback back to mpv.
    func stop(resume: Bool) {
        startTask?.cancel()
        startTask = nil
        if let pip, pip.isPictureInPictureActive { pip.stopPictureInPicture() }
        finish(restored: resume)
    }

    /// `restored`: the player goes on, here or in the background. False when it is closing.
    private func finish(restored: Bool) {
        startTask?.cancel()
        startTask = nil
        if !restored { reopenTask?.cancel(); reopenTask = nil }
        var at: Double?
        var gone: MPVSoftwareRenderer?
        var playing = !(proxy?.paused ?? false)
        if let player = avPlayer {
            let t = player.currentTime().seconds
            at = t.isFinite ? t : nil
            playing = player.rate > 0
            player.pause()
            hostView.playerLayer.player = nil
        }
        if let renderer {
            // Without a picture it never got to where the player was.
            at = renderer.hasPicture ? renderer.position : proxy?.position
            playing = !renderer.isPaused
            renderer.destroy()
            gone = renderer
            hostView.sampleLayer.flush()
        }
        let reopens = tookConnection && restored
        let handedOver = isStarting || isActive
        renderer = nil
        avPlayer = nil
        pip?.delegate = nil
        pip = nil
        proxy = nil
        mode = nil
        tookConnection = false
        isActive = false
        isStarting = false
        guard handedOver, let model else { return }
        if reopens {
            let position = model.isLive ? nil : at
            reopenTask = Task { [weak self] in
                // Its connection has to be closed first, and the provider to have noticed.
                await gone?.closed()
                for wait in [0.5, 1.5, 3] {
                    try? await Task.sleep(nanoseconds: UInt64(wait * 1_000_000_000))
                    guard !Task.isCancelled else { return }
                    model.reopenAfterHandoff(at: position, play: playing)
                    // Refused, when the provider still counts the other player.
                    _ = await self?.wait(20) { model.hasStarted || model.isPaused || model.errorText != nil ? true : nil }
                    if Task.isCancelled || model.errorText == nil { break }
                }
                if !Task.isCancelled { self?.reopenTask = nil }
            }
        } else {
            model.resumeAfterHandoff(at: model.isLive ? nil : at, play: playing)
            if model.isLive { model.goLive() }
        }
    }

    // MARK: Delegate callbacks (via proxy, on the main actor)

    fileprivate func willStart() { opening = true; print("PIP   will start") }

    fileprivate func didStart() {
        isStarting = false
        isActive = true
    }

    fileprivate func failed(_ message: String) {
        refused = message
    }

    fileprivate func didStop() {
        guard pip != nil else { return }
        finish(restored: true)
    }

    fileprivate func setPlaying(_ playing: Bool) {
        if let renderer {
            renderer.setPaused(!playing)
        } else {
            model?.setPausedByUser(!playing)
        }
        proxy?.paused = !playing
        pip?.invalidatePlaybackState()
    }

    fileprivate func skip(by seconds: Double) {
        if let renderer {
            renderer.seek(by: seconds)
            refreshProxyFromRenderer()
            return
        }
        guard let model, model.canSeek else { return }
        model.seek(by: seconds)
    }

    private func refreshProxyFromRenderer() {
        guard let renderer, let proxy else { return }
        if let p = renderer.position { proxy.position = p }
        if let d = renderer.duration, d > 0 { proxy.duration = d }
        proxy.paused = renderer.isPaused
        pip?.invalidatePlaybackState()
    }

}

/// Non-isolated delegate object for AVKit. Queries answer from a state snapshot; actions hop to the main actor.
final class PiPDelegateProxy: NSObject, AVPictureInPictureControllerDelegate, AVPictureInPictureSampleBufferPlaybackDelegate {
    weak var owner: PiPController?
    var paused = false
    var live = false
    var duration: Double = 0
    var position: Double = 0

    // MARK: AVPictureInPictureControllerDelegate

    func pictureInPictureControllerWillStartPictureInPicture(_ pictureInPictureController: AVPictureInPictureController) {
        let o = owner
        Task { @MainActor in o?.willStart() }
    }

    func pictureInPictureControllerDidStartPictureInPicture(_ pictureInPictureController: AVPictureInPictureController) {
        let o = owner
        Task { @MainActor in o?.didStart() }
    }

    func pictureInPictureController(_ pictureInPictureController: AVPictureInPictureController,
                                    failedToStartPictureInPictureWithError error: Error) {
        let message = error.localizedDescription
        let o = owner
        Task { @MainActor in o?.failed(message) }
    }

    func pictureInPictureController(_ pictureInPictureController: AVPictureInPictureController,
                                    restoreUserInterfaceForPictureInPictureStopWithCompletionHandler completionHandler: @escaping (Bool) -> Void) {
        completionHandler(true)
    }

    func pictureInPictureControllerDidStopPictureInPicture(_ pictureInPictureController: AVPictureInPictureController) {
        let o = owner
        Task { @MainActor in o?.didStop() }
    }

    // MARK: AVPictureInPictureSampleBufferPlaybackDelegate

    func pictureInPictureController(_ pictureInPictureController: AVPictureInPictureController, setPlaying playing: Bool) {
        paused = !playing
        let o = owner
        Task { @MainActor in o?.setPlaying(playing) }
    }

    func pictureInPictureControllerTimeRangeForPlayback(_ pictureInPictureController: AVPictureInPictureController) -> CMTimeRange {
        if live || duration <= 0 {
            return CMTimeRange(start: .negativeInfinity, duration: .positiveInfinity)
        }
        return CMTimeRange(start: .zero, duration: CMTime(seconds: duration, preferredTimescale: 600))
    }

    func pictureInPictureControllerIsPlaybackPaused(_ pictureInPictureController: AVPictureInPictureController) -> Bool {
        paused
    }

    func pictureInPictureController(_ pictureInPictureController: AVPictureInPictureController,
                                    didTransitionToRenderSize newRenderSize: CMVideoDimensions) {}

    func pictureInPictureController(_ pictureInPictureController: AVPictureInPictureController,
                                    skipByInterval skipInterval: CMTime, completion completionHandler: @escaping () -> Void) {
        let seconds = CMTimeGetSeconds(skipInterval)
        let o = owner
        Task { @MainActor in
            o?.skip(by: seconds)
            completionHandler()
        }
    }

    func pictureInPictureControllerShouldProhibitBackgroundAudioPlayback(_ pictureInPictureController: AVPictureInPictureController) -> Bool {
        // mpv keeps producing the audio while PiP shows the frames.
        false
    }
}

// MARK: - PlayerModel glue

extension PlayerModel {
    /// Lazily created PiP controller (iOS only).
    var pip: PiPController {
        if let existing = pipStorage as? PiPController { return existing }
        let created = PiPController()
        pipStorage = created
        return created
    }

    func togglePictureInPicture() {
        pip.toggle(model: self)
    }

    func stopPictureInPicture() {
        (pipStorage as? PiPController)?.stop(resume: false)
    }
}
#endif
