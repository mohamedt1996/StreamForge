import Foundation
import Libmpv

/// Plays one sound stream with libmpv: no picture, no window, little memory. Like the video player it knows every
/// format stations use (MP3, AAC, HLS, Ogg, Opus, FLAC), which AVPlayer doesn't.
final class RadioEngine {
    enum Event {
        /// Seconds heard since the address was opened.
        case position(Double)
        case waiting(Bool)
        case song(Data)
        /// The stream ended, or never began.
        case ended(String?)
    }

    private var handle: OpaquePointer?
    private let queue = DispatchQueue(label: "streamforge.radio", qos: .userInitiated)
    private let report: @MainActor (Event) -> Void
    private static let songKey = "metadata/by-key/icy-title"

    init?(userAgent: String?, report: @escaping @MainActor (Event) -> Void) {
        self.report = report
        guard let mpv = mpv_create() else { return nil }
        mpv_request_log_messages(mpv, "no")
        let options: [(String, String)] = [
            ("vid", "no"), ("vo", "null"), ("sid", "no"), ("audio-display", "no"), ("force-window", "no"),
            ("idle", "yes"), ("keep-open", "no"), ("ytdl", "no"), ("input-default-bindings", "no"),
            ("cache", "yes"), ("demuxer-max-bytes", "8MiB"), ("demuxer-max-back-bytes", "0"), ("demuxer-readahead-secs", "20"),
            // Two seconds in hand before it starts and after a gap, so a weak signal doesn't stutter.
            ("cache-pause-initial", "yes"), ("cache-pause-wait", "2"), ("network-timeout", "20"),
            ("stream-lavf-o", "reconnect=1,reconnect_streamed=1,reconnect_on_network_error=1,reconnect_delay_max=6"),
            ("audio-fallback-to-null", "yes"),
            ("user-agent", userAgent?.nilIfEmpty ?? "StreamForge/1.0 (mpv)"),
        ]
        for (name, value) in options { mpv_set_option_string(mpv, name, value) }
        guard mpv_initialize(mpv) >= 0 else {
            mpv_terminate_destroy(mpv)
            return nil
        }
        handle = mpv
        mpv_observe_property(mpv, 0, "time-pos", MPV_FORMAT_DOUBLE)
        mpv_observe_property(mpv, 0, "paused-for-cache", MPV_FORMAT_FLAG)
        mpv_observe_property(mpv, 0, Self.songKey, MPV_FORMAT_STRING)
        mpv_set_wakeup_callback(mpv, { context in
            guard let context else { return }
            Unmanaged<RadioEngine>.fromOpaque(context).takeUnretainedValue().readEvents()
        }, Unmanaged.passUnretained(self).toOpaque())
    }

    fileprivate var benchHandle: OpaquePointer? { handle }

    deinit { shutdown() }

    /// `channel`: of a playlist, which connects like any other of its channels. The directory's stations use the device's own DNS.
    @MainActor
    func open(_ url: URL, channel: Bool, plan: LivePlan?) {
        guard let mpv = handle else { return }
        command("loadfile", MPVPlayer.prepare(mpv, url, headers: [:], tv: channel, plan: plan), "replace")
    }

    func stop() { command("stop") }

    func shutdown() {
        guard let mpv = handle else { return }
        handle = nil
        mpv_set_wakeup_callback(mpv, nil, nil)
        // On the event queue, so it never races a read there.
        queue.async { mpv_terminate_destroy(mpv) }
    }

    private func command(_ words: String...) {
        guard let mpv = handle else { return }
        var list: [UnsafePointer<CChar>?] = words.map { UnsafePointer(strdup($0)) }
        list.append(nil)
        mpv_command_async(mpv, 0, &list)
        for word in list where word != nil { free(UnsafeMutablePointer(mutating: word)) }
    }

    private func readEvents() {
        queue.async { [weak self] in
            while let self, let mpv = self.handle, let event = mpv_wait_event(mpv, 0), event.pointee.event_id != MPV_EVENT_NONE {
                if let news = Self.read(event.pointee) {
                    let report = self.report
                    DispatchQueue.main.async { MainActor.assumeIsolated { report(news) } }
                }
                if event.pointee.event_id == MPV_EVENT_SHUTDOWN { return }
            }
        }
    }

    private static func read(_ event: mpv_event) -> Event? {
        switch event.event_id {
        case MPV_EVENT_PROPERTY_CHANGE:
            guard let property = event.data?.assumingMemoryBound(to: mpv_event_property.self).pointee, let data = property.data else { return nil }
            switch property.format {
            case MPV_FORMAT_DOUBLE:
                return .position(data.assumingMemoryBound(to: Double.self).pointee)
            case MPV_FORMAT_FLAG: return .waiting(data.assumingMemoryBound(to: Int32.self).pointee != 0)
            case MPV_FORMAT_STRING:
                guard let text = data.assumingMemoryBound(to: UnsafePointer<CChar>?.self).pointee else { return nil }
                return .song(Data(bytes: text, count: strlen(text)))
            default: return nil
            }
        case MPV_EVENT_END_FILE:
            guard let end = event.data?.assumingMemoryBound(to: mpv_event_end_file.self).pointee else { return nil }
            if end.reason == MPV_END_FILE_REASON_ERROR { return .ended(String(cString: mpv_error_string(end.error))) }
            return end.reason == MPV_END_FILE_REASON_EOF ? .ended(nil) : nil
        default: return nil
        }
    }
}

extension RadioEngine {
    /// Bench only.
    func bench(_ name: String) -> String? {
        guard let text = benchHandle.flatMap({ mpv_get_property_string($0, name) }) else { return nil }
        defer { mpv_free(text) }
        return String(cString: text)
    }
}
