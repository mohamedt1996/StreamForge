import Foundation
import Observation

/// Saves a live channel to this device by copying its transport stream to a file. It's a request of
/// its own, so changing the channel doesn't stop it. Works while the app is running (iPhone and iPad:
/// Apple TV has no storage that lasts). Finished recordings are listed with the downloads.
@MainActor
@Observable
final class LiveRecorder {
    static let shared = LiveRecorder()

    struct Recording: Codable {
        var id: String
        var title: String
        var channel: String
        var icon: URL?
        var origin: MediaOrigin
        var startedAt: Date
        var fileName: String { "recording-\(id).ts" }
        var file: URL { DownloadManager.directory.appendingPathComponent(fileName) }
    }

    static var isSupported: Bool { DownloadManager.isSupported }

    private(set) var active: Recording?
    /// Why the last recording ended by itself.
    private(set) var notice: String?
    @ObservationIgnored private var copy: StreamCopy?
    @ObservationIgnored private var failures = 0
    @ObservationIgnored private var url: URL?
    @ObservationIgnored private var headers: [String: String] = [:]

    private static let stateFile = "recording.json"
    private static let minimumFree: Int64 = 500_000_000
    private static let maximumLength: TimeInterval = 6 * 3600
    private static let lowSpace = "Less than 500 MB is free on this device."

    private init() {}

    /// A recording the system cut off with the app: what was saved until then still plays.
    func recover() {
        guard active == nil, let r = FileStore.load(Recording.self, Self.stateFile) else { return }
        finish(r)
    }

    /// `headers`: what the channel is asked with.
    func start(title: String, channel: XCChannel, url: URL, headers: [String: String] = [:]) {
        guard Self.isSupported, active == nil, let server = LiveMix.server(channel.id) else { return }
        notice = nil
        guard hasSpace else { notice = Self.lowSpace; return }
        let r = Recording(id: UUID().uuidString, title: title, channel: channel.name, icon: channel.icon,
                          origin: .dispatcharrChannel(serverID: server.id, channelID: LiveMix.real(channel.id)), startedAt: Date())
        _ = FileManager.default.createFile(atPath: r.file.path, contents: nil)
        FileStore.save(r, Self.stateFile)
        active = r
        self.url = url
        self.headers = headers
        failures = 0
        connect(r)
    }

    func stop(_ reason: String? = nil) {
        guard let r = active else { return }
        active = nil
        notice = reason
        copy?.cancel()
        copy = nil
        finish(r)
    }

    private var hasSpace: Bool { (DownloadManager.shared.freeSpace ?? .max) > Self.minimumFree }

    private func finish(_ r: Recording) {
        FileStore.remove(Self.stateFile)
        let size = Int64((try? FileManager.default.attributesOfItem(atPath: r.file.path)[.size] as? Int) ?? 0)
        guard size > 0 else {
            try? FileManager.default.removeItem(at: r.file)
            return
        }
        DownloadManager.shared.addRecording(r, size: size)
    }

    private func connect(_ r: Recording) {
        guard let url else { return }
        let copy = StreamCopy(url: url, headers: headers, file: r.file)
        self.copy = copy
        copy.onCheck = { [weak self, weak copy] in
            Task { @MainActor in
                guard let self, let copy, self.copy === copy else { return }
                if !self.hasSpace { self.stop(Self.lowSpace) }
                if Date().timeIntervalSince(r.startedAt) > Self.maximumLength { self.stop("Recording stopped after 6 hours.") }
            }
        }
        copy.onEnd = { [weak self, weak copy] end in
            Task { @MainActor in
                guard let self, let copy, self.copy === copy else { return }
                self.ended(r, end)
            }
        }
        copy.start()
    }

    /// A dropped connection is picked up again, at the end of the same file.
    private func ended(_ r: Recording, _ end: StreamCopy.End) {
        if end == .playlist { return stop("This channel's format can't be recorded on the device.") }
        if end == .writeFailed { return stop("The recording couldn't be saved.") }
        failures = end == .copied ? 0 : failures + 1
        guard failures < 5 else { return stop("Recording stopped: the channel isn't sending anything.") }
        Task {
            try? await Task.sleep(nanoseconds: 2_000_000_000)
            guard active?.id == r.id else { return }
            connect(r)
        }
    }
}

/// One connection of a recording. The delegate runs on its own serial queue.
private final class StreamCopy: NSObject, URLSessionDataDelegate, @unchecked Sendable {
    enum End { case copied, nothing, playlist, writeFailed }

    var onCheck: (() -> Void)?
    var onEnd: ((End) -> Void)?
    private let url: URL
    private let headers: [String: String]
    private let file: URL
    private var handle: FileHandle?
    private var session: URLSession?
    private var written: Int64 = 0
    private var lastCheck: Int64 = 0
    private var end: End?

    init(url: URL, headers: [String: String], file: URL) {
        self.url = url
        self.headers = headers
        self.file = file
    }

    func start() {
        let config = URLSessionConfiguration.ephemeral
        config.timeoutIntervalForRequest = 20
        config.timeoutIntervalForResource = 24 * 3600
        config.requestCachePolicy = .reloadIgnoringLocalCacheData
        ControlD.cover(config)
        let session = URLSession(configuration: config, delegate: self, delegateQueue: nil)
        self.session = session
        var request = URLRequest(url: url)
        request.setValue("StreamForge/1.0", forHTTPHeaderField: "User-Agent")
        for (name, value) in headers { request.setValue(value, forHTTPHeaderField: name) }
        session.dataTask(with: request).resume()
        session.finishTasksAndInvalidate()
    }

    func cancel() { session?.invalidateAndCancel() }

    func urlSession(_ session: URLSession, dataTask: URLSessionDataTask, didReceive response: URLResponse,
                    completionHandler: @escaping (URLSession.ResponseDisposition) -> Void) {
        if let http = response as? HTTPURLResponse, !(200..<300).contains(http.statusCode) { return completionHandler(.cancel) }
        if response.mimeType?.lowercased().contains("mpegurl") == true {
            end = .playlist
            return completionHandler(.cancel)
        }
        handle = try? FileHandle(forWritingTo: file)
        guard let handle, (try? handle.seekToEnd()) != nil else {
            end = .writeFailed
            return completionHandler(.cancel)
        }
        completionHandler(.allow)
    }

    func urlSession(_ session: URLSession, dataTask: URLSessionDataTask, didReceive data: Data) {
        guard end == nil else { return }
        if written == 0, data.first == UInt8(ascii: "#") {
            end = .playlist
            dataTask.cancel()
            return
        }
        do {
            try handle?.write(contentsOf: data)
        } catch {
            end = .writeFailed
            dataTask.cancel()
            return
        }
        written += Int64(data.count)
        if written - lastCheck > 4_000_000 {
            lastCheck = written
            onCheck?()
        }
    }

    func urlSession(_ session: URLSession, task: URLSessionTask, didCompleteWithError error: Error?) {
        try? handle?.close()
        handle = nil
        onEnd?(end ?? (written > 0 ? .copied : .nothing))
    }
}
