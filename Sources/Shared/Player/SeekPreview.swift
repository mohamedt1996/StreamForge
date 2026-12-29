import CoreGraphics
import CoreVideo
import Foundation
import Libmpv
import Observation
import SwiftUI

/// When a picture of the place you are seeking to may be fetched. It takes a second connection to the same file.
enum SeekPreviewMode: String, Codable, CaseIterable, Identifiable {
    case off, auto, all
    var id: String { rawValue }
    var label: String {
        switch self {
        case .off: return "Off"
        case .auto: return "Automatic"
        case .all: return "Always"
        }
    }

    enum From { case file, link, torrent, server }

    static func from(_ source: PlaybackSource) -> From {
        switch source.kind {
        case .torrent: return .torrent
        case .direct(let url, _):
            if url.isFileURL { return .file }
            return source.id.hasPrefix("dispatcharr:") || source.id.hasPrefix("xc-") ? .server : .link
        default: return .server
        }
    }

    /// Own servers often allow one connection only, so they are left out unless asked for. A torrent needs
    /// 30 seconds loaded ahead, so a picture can't make the film wait.
    func allows(_ from: From, ahead: Double) -> Bool {
        if self == .off { return false }
        if from == .file || self == .all { return true }
        return from == .torrent ? ahead >= 30 : from == .link
    }
}

/// A second, silent mpv that never plays, only turns places in the film into small pictures.
final class SeekPreviewEngine: @unchecked Sendable {
    private let queue = DispatchQueue(label: "streamforge.seek-preview", qos: .userInitiated)
    private var handle: OpaquePointer?
    private var seeking = true
    private var wanted: Double?
    private var target: Double
    /// On the main queue: a picture, and the time it was asked for.
    private let onPicture: (CGImage, Double) -> Void

    init?(url: URL, headers: [String: String], start: Double, userAgent: String, onPicture: @escaping (CGImage, Double) -> Void) {
        self.onPicture = onPicture
        target = start
        guard let mpv = mpv_create() else { return nil }
        mpv_request_log_messages(mpv, "no")
        // Software decoding: one picture is quick, and the film keeps the hardware decoder to itself.
        let opts: [(String, String)] = [
            ("vo", "null"), ("ao", "null"), ("aid", "no"), ("sid", "no"), ("pause", "yes"), ("hwdec", "no"), ("hr-seek", "no"),
            ("vf", "scale=w=400:h=-2"), ("vd-lavc-fast", "yes"), ("vd-lavc-skiploopfilter", "all"),
            ("cache", "no"), ("demuxer-max-bytes", "1MiB"), ("demuxer-max-back-bytes", "0"), ("demuxer-readahead-secs", "0"),
            ("network-timeout", "10"), ("idle", "yes"), ("keep-open", "yes"), ("ytdl", "no"), ("input-default-bindings", "no"),
            ("user-agent", userAgent),
        ]
        for (k, v) in opts { mpv_set_option_string(mpv, k, v) }
        guard mpv_initialize(mpv) >= 0 else {
            mpv_terminate_destroy(mpv)
            return nil
        }
        handle = mpv
        mpv_set_wakeup_callback(mpv, { ctx in
            guard let ctx else { return }
            let engine = Unmanaged<SeekPreviewEngine>.fromOpaque(ctx).takeUnretainedValue()
            engine.queue.async { [weak engine] in engine?.readEvents() }
        }, Unmanaged.passUnretained(self).toOpaque())
        mpv_set_property_string(mpv, "http-header-fields", headers.map { "\($0.key): \($0.value)" }.joined(separator: ","))
        mpv_set_property_string(mpv, "start", String(format: "%.2f", start))
        command(["loadfile", url.absoluteString, "replace"])
    }

    deinit { close() }

    func show(_ seconds: Double) {
        queue.async { [weak self] in self?.go(to: seconds) }
    }

    /// Once; frees the connection.
    func close() {
        guard let mpv = handle else { return }
        mpv_set_wakeup_callback(mpv, nil, nil)
        // After whatever runs there now; it never touches `self`, which may be going away.
        let queue = queue
        handle = nil
        queue.async { mpv_terminate_destroy(mpv) }
    }

    private func go(to seconds: Double) {
        // One at a time: the newest wish waits for the picture that is on its way.
        if seeking { wanted = seconds; return }
        if abs(seconds - target) < 0.5 { return }
        seeking = true
        target = seconds
        command(["seek", String(format: "%.3f", seconds), "absolute+keyframes"])
    }

    private func readEvents() {
        while let mpv = handle, let event = mpv_wait_event(mpv, 0) {
            let id = event.pointee.event_id
            if id == MPV_EVENT_NONE || id == MPV_EVENT_SHUTDOWN { return }
            guard id == MPV_EVENT_PLAYBACK_RESTART else { continue }
            if let buffer = MPVPlayer.screenshot(mpv, format: "bgra") ?? MPVPlayer.screenshot(mpv, format: nil), let image = Self.image(buffer) {
                let time = target
                DispatchQueue.main.async { [onPicture] in onPicture(image, time) }
            }
            seeking = false
            if let next = wanted { wanted = nil; go(to: next) }
        }
    }

    private static func image(_ buffer: CVPixelBuffer) -> CGImage? {
        CVPixelBufferLockBaseAddress(buffer, .readOnly)
        defer { CVPixelBufferUnlockBaseAddress(buffer, .readOnly) }
        let info = CGBitmapInfo.byteOrder32Little.rawValue | CGImageAlphaInfo.noneSkipFirst.rawValue
        return CGContext(data: CVPixelBufferGetBaseAddress(buffer), width: CVPixelBufferGetWidth(buffer), height: CVPixelBufferGetHeight(buffer),
                         bitsPerComponent: 8, bytesPerRow: CVPixelBufferGetBytesPerRow(buffer), space: CGColorSpaceCreateDeviceRGB(), bitmapInfo: info)?.makeImage()
    }

    private func command(_ args: [String]) {
        guard let mpv = handle else { return }
        var cargs: [UnsafePointer<CChar>?] = args.map { UnsafePointer(strdup($0)) }
        cargs.append(nil)
        defer { for p in cargs where p != nil { free(UnsafeMutablePointer(mutating: p)) } }
        mpv_command_async(mpv, 0, &cargs)
    }
}

/// The picture above the seek bar. Keeps its engine for a while after a seek, so the next one is quick.
@MainActor
@Observable
final class SeekPreview {
    private(set) var image: CGImage?
    @ObservationIgnored private var engine: SeekPreviewEngine?
    @ObservationIgnored private var url: URL?
    @ObservationIgnored private var closing: Task<Void, Never>?

    func show(_ seconds: Double, in model: PlayerModel) {
        closing?.cancel()
        guard let playing = model.resolvedURL, !model.isLive, model.duration > 60 else { return }
        if url != playing { close() }
        if let engine { engine.show(seconds); return }
        // To the end counts as enough.
        let ahead = model.cachedUntil >= model.duration - 5 ? Double.infinity : model.cachedUntil - model.position
        guard PlayerPreferences.shared.values.seekPreviews.allows(SeekPreviewMode.from(model.request.source), ahead: ahead) else { return }
        url = playing
        let agent = AppSettings.shared.values.customUserAgent
        engine = SeekPreviewEngine(url: playing, headers: model.resolvedHeaders, start: seconds, userAgent: agent.isEmpty ? "StreamForge/1.0 (mpv)" : agent) { [weak self] image, _ in
            guard let self, self.url == playing else { return }
            self.image = image
        }
    }

    /// The finger is up.
    func done() {
        image = nil
        closing?.cancel()
        closing = Task { [weak self] in
            try? await Task.sleep(nanoseconds: 15_000_000_000)
            if !Task.isCancelled { self?.close() }
        }
    }

    func close() {
        closing?.cancel()
        engine?.close()
        engine = nil
        url = nil
        image = nil
    }
}

struct SeekPicture: View {
    var preview: SeekPreview
    static let width: CGFloat = 208

    var body: some View {
        if let image = preview.image {
            Image(decorative: image, scale: 1)
                .resizable()
                .aspectRatio(contentMode: .fit)
                .frame(width: Self.width, height: Self.width * 9 / 16)
                .background(.black)
                .clipShape(RoundedCornerShape.preview)
                .overlay(RoundedCornerShape.preview.strokeBorder(.white.opacity(0.25), lineWidth: 1))
                .shadow(color: .black.opacity(0.5), radius: 10, y: 4)
        }
    }

    private enum RoundedCornerShape { static let preview = RoundedRectangle(cornerRadius: 12, style: .continuous) }
}
