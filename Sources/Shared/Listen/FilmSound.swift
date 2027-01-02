#if os(iOS)
import Foundation
import Libmpv

/// A soundtrack on its way from the TV: the connection puts pieces in, the player takes them out on a thread of its own.
final class SoundPipe {
    private let gate = NSCondition()
    private var pieces: [Data] = []
    private var at = 0
    private var ended = false

    func append(_ data: Data) {
        gate.lock()
        // Whole again: a part of other data counts from where it was cut out.
        pieces.append(Data(data))
        gate.broadcast()
        gate.unlock()
    }

    /// Nothing follows, or nobody wants it any more.
    func end() {
        gate.lock()
        ended = true
        gate.broadcast()
        gate.unlock()
    }

    /// Waits for the next bytes; 0 at the end.
    func read(into buffer: UnsafeMutablePointer<CChar>, _ most: Int) -> Int {
        gate.lock()
        defer { gate.unlock() }
        while pieces.isEmpty, !ended { gate.wait() }
        guard let first = pieces.first else { return 0 }
        let n = min(most, first.count - at)
        first.withUnsafeBytes { bytes in
            _ = memcpy(buffer, bytes.baseAddress!.advanced(by: at), n)
        }
        at += n
        if at == first.count {
            pieces.removeFirst()
            at = 0
        }
        return n
    }
}

/// Plays one soundtrack of the film on this device, in step with the TV.
@MainActor
final class FilmSound {
    enum Source {
        /// The TV sends it.
        case pipe(SoundPipe)
        /// From the film's own address, where sound is apart from the picture already.
        case address(URL, headers: [String: String], index: Int)
    }

    /// What the callbacks of the player need, away from the main thread.
    private final class Shelf {
        private let lock = NSLock()
        private var pipes: [String: SoundPipe] = [:]

        func put(_ pipe: SoundPipe, _ name: String) {
            lock.lock()
            pipes = [name: pipe]
            lock.unlock()
        }

        func take(_ name: String) -> SoundPipe? {
            lock.lock()
            defer { lock.unlock() }
            return pipes.removeValue(forKey: name)
        }
    }

    private let handle: OpaquePointer
    private let shelf = Shelf()
    private var count = 0
    private var step = SoundStep()
    /// The turn of the film that is being followed; nil while this stands still.
    private var turn: Int?
    private var isPaused = true
    private var speed = 1.0
    /// What the file calls the film's first moment.
    private var zero = 0.0
    private var pipe: SoundPipe?
    private var loadedAt = -Double.infinity
    private var lastHeardAt = -Double.infinity

    /// Heard, and in step.
    private(set) var isPlaying = false
    /// How far off it was lately, in seconds; positive when it came too late.
    var off: Double? { step.off }

    init?() {
        guard let handle = mpv_create() else { return nil }
        self.handle = handle
        mpv_request_log_messages(handle, "no")
        for (name, value) in [
            "vid": "no", "sid": "no", "pause": "yes", "idle": "yes", "keep-open": "yes", "keep-open-pause": "no", "ytdl": "no", "input-default-bindings": "no",
            "hr-seek": "yes",
            // The film's own times, not counted from where this begins.
            "rebase-start-time": "no",
            "audio-channels": "stereo",
            // Up to 1 % faster or slower to stay in step: without this, turning it on and off would be heard.
            "audio-pitch-correction": "no",
            // Silence instead of nothing while the film stands still, or iOS would put the app to sleep.
            "audio-stream-silence": "yes",
            "cache": "yes", "force-seekable": "yes", "demuxer-max-bytes": "48MiB", "demuxer-max-back-bytes": "16MiB", "demuxer-readahead-secs": "600",
            "cache-pause-wait": "0.3", "network-timeout": "30",
            "stream-lavf-o": "reconnect=1,reconnect_streamed=1,reconnect_on_network_error=1,reconnect_delay_max=6",
            "user-agent": AppSettings.shared.values.customUserAgent.nilIfEmpty ?? "StreamForge/1.0 (mpv)",
            // Only the sound is wanted: the smallest picture costs the least.
            "hls-bitrate": "min",
        ] { mpv_set_option_string(handle, name, value) }
        guard mpv_initialize(handle) >= 0 else {
            mpv_terminate_destroy(handle)
            return nil
        }
        Self.serve(shelf, to: handle)
    }

    /// The player asks on threads of its own.
    private nonisolated static func serve(_ shelf: Shelf, to handle: OpaquePointer) {
        mpv_stream_cb_add_ro(handle, "sftv", Unmanaged.passUnretained(shelf).toOpaque()) { shelf, address, info in
            guard let shelf, let address, let info else { return -1 }
            guard let pipe = Unmanaged<Shelf>.fromOpaque(shelf).takeUnretainedValue().take(String(cString: address)) else { return -1 }
            info.pointee.cookie = Unmanaged.passRetained(pipe).toOpaque()
            info.pointee.read_fn = { pipe, buffer, most in
                guard let pipe, let buffer else { return -1 }
                return Int64(Unmanaged<SoundPipe>.fromOpaque(pipe).takeUnretainedValue().read(into: buffer, Int(most)))
            }
            info.pointee.cancel_fn = { pipe in
                if let pipe { Unmanaged<SoundPipe>.fromOpaque(pipe).takeUnretainedValue().end() }
            }
            info.pointee.close_fn = { pipe in
                if let pipe { Unmanaged<SoundPipe>.fromOpaque(pipe).release() }
            }
            return 0
        }
    }

    /// Once; nothing may be called after it.
    func close() {
        pipe?.end()
        let handle = handle, shelf = shelf
        DispatchQueue.global(qos: .userInitiated).async {
            mpv_terminate_destroy(handle)
            // The player may ask for it until then.
            withExtendedLifetime(shelf) {}
        }
    }

    // MARK: The player

    private func set(_ name: String, _ value: String) { mpv_set_property_string(handle, name, value) }

    private func double(_ name: String) -> Double? {
        var v = Double()
        return mpv_get_property(handle, name, MPV_FORMAT_DOUBLE, &v) >= 0 ? v : nil
    }

    private func flag(_ name: String) -> Bool {
        var v = Int32()
        return mpv_get_property(handle, name, MPV_FORMAT_FLAG, &v) >= 0 && v != 0
    }

    private func command(_ args: String...) {
        var words: [UnsafePointer<CChar>?] = args.map { UnsafePointer(strdup($0)) }
        words.append(nil)
        defer { for w in words where w != nil { free(UnsafeMutablePointer(mutating: w)) } }
        mpv_command_async(handle, 0, &words)
    }

    private func pause(_ on: Bool) {
        guard on != isPaused else { return }
        isPaused = on
        set("pause", on ? "yes" : "no")
    }

    /// What is heard now, and when that was; nil while nothing is.
    private func heard() -> (position: Double, at: Double)? {
        guard !flag("core-idle") else { return nil }
        let before = FilmClock.now
        guard let position = double("audio-pts") else { return nil }
        let after = FilmClock.now
        // A slow answer says little about the moment it was true.
        guard after - before < 0.02 else { return nil }
        return (position - zero, (before + after) / 2)
    }

    // MARK: Following

    /// Another track, or the same from another moment on.
    func play(_ source: Source, zero: Double) {
        pipe?.end()
        pipe = nil
        pause(true)
        turn = nil
        isPlaying = false
        self.zero = zero
        loadedAt = FilmClock.now
        switch source {
        case .pipe(let new):
            pipe = new
            count += 1
            let name = "sftv://\(count)"
            shelf.put(new, name)
            set("aid", "auto")
            set("http-header-fields", "")
            command("loadfile", name, "replace")
        case .address(let url, let headers, let index):
            set("aid", String(index))
            set("http-header-fields", headers.map { "\($0.key): \($0.value.replacingOccurrences(of: ",", with: "\\,"))" }.joined(separator: ","))
            command("loadfile", url.absoluteString, "replace")
        }
    }

    /// The TV stopped, or plays something else.
    func stop() {
        pipe?.end()
        pipe = nil
        pause(true)
        turn = nil
        isPlaying = false
        command("stop")
    }

    /// The sound output changed: its delay is only asked for when it opens.
    func outputChanged() {
        command("ao-reload")
        turn = nil
    }

    enum Need { case nothing, data }

    /// A few times a second. `later`: how much later than the picture the listener wants it. Says when the TV has to send
    /// the part of the film that it shows now.
    func follow(_ clock: FilmClock, later: Double) -> Need {
        let now = FilmClock.now
        guard clock.isReady, let film = clock.position(at: now) else { return .nothing }
        guard clock.rate > 0 else {
            pause(true)
            turn = nil
            isPlaying = false
            return .nothing
        }
        let want = film - later
        if turn != clock.turns {
            // An address can be read from anywhere once it is open. From the TV it has to be here already, or on its way.
            let ready = pipe == nil ? double("duration") != nil : has(max(0, want) + zero + 0.2)
            guard ready else { return now - loadedAt > 5 ? .data : .nothing }
            turn = clock.turns
            act(step.begin(at: now), clock: clock, later: later)
            pause(false)
            return .nothing
        }
        guard let heard = heard(), let there = clock.position(at: heard.at) else {
            // Waiting for data that doesn't come.
            if now - lastHeardAt > 4, now - loadedAt > 6 { return .data }
            isPlaying = now - lastHeardAt < 0.5
            return .nothing
        }
        lastHeardAt = now
        isPlaying = true
        act(step.next(error: there - later - heard.position, at: now), clock: clock, later: later)
        return .nothing
    }

    /// Whether the player can go there without new data.
    private func has(_ moment: Double) -> Bool {
        var n = mpv_node()
        guard mpv_get_property(handle, "demuxer-cache-state", MPV_FORMAT_NODE, &n) >= 0 else { return false }
        defer { mpv_free_node_contents(&n) }
        let ranges = (MPVPlayer.convert(n) as? [String: Any])?["seekable-ranges"] as? [Any] ?? []
        return ranges.contains { range in
            guard let range = range as? [String: Any], let start = range["start"] as? Double, let end = range["end"] as? Double else { return false }
            return start - 0.3 <= moment && moment <= end
        }
    }

    private func act(_ act: SoundStep.Act, clock: FilmClock, later: Double) {
        switch act {
        case .nothing:
            break
        case .speed(let v):
            speed = v
            set("speed", String(format: "%.5f", clock.rate * v))
        case .jump(let beyond):
            speed = 1
            // At another speed than normal voices would be too high or too low.
            set("audio-pitch-correction", clock.rate == 1 ? "no" : "yes")
            set("speed", String(format: "%.5f", clock.rate))
            guard let film = clock.position(at: FilmClock.now) else { return }
            command("seek", String(format: "%.4f", max(0, film - later + zero + beyond * clock.rate)), "absolute+exact")
            lastHeardAt = FilmClock.now
        }
    }
}
#endif
