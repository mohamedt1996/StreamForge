import Foundation

/// Why a channel doesn't start. The player has one message for everything it can't open ("unrecognized file
/// format"), also when no video arrived at all, so this takes the same steps and looks at what each one gives:
/// the channel's list, the list of one quality, its key, the first piece of video. Same rules as LiveCheck.kt.
enum LiveCheck {
    enum Step: String, Sendable { case channel, quality, key, video }

    enum Answer: Equatable, Sendable {
        /// Video in a form the player knows.
        case fine
        /// An error instead of an answer.
        case refused(Int)
        /// An answer without anything in it.
        case nothing
        /// A page or a message instead of video.
        case notice
        /// Copy protected.
        case locked
        /// Copy protected where the player starts. Other parts aren't: an ad break, or all but the ad break.
        case lockedNow
        /// Something, but no video the app has heard of.
        case unknown
        case silent
    }

    struct Finding: Equatable, Sendable {
        var step: Step
        var answer: Answer
        /// Who gave this answer.
        var host: String
        /// It isn't the host of the channel's address.
        var elsewhere = false

        /// Waiting or trying the same again won't make a picture of it.
        var isFinal: Bool { answer != .fine && answer != .silent }

        /// Already tells that this host refused with this code.
        func tells(_ host: String, _ code: Int) -> Bool { answer == .refused(code) && self.host.lowercased() == host.lowercased() }

        /// Nil when there is nothing wrong with what the channel sends.
        var text: String? {
            switch answer {
            case .fine: return nil
            case .refused(451): return "This channel isn't available in your region.".localizedUI
            case .refused(let code) where [401, 403].contains(code):
                return String(format: "%@ refused this device (error %@). The channel may not be available in your region.".localizedUI, host, String(code))
            case .refused(let code) where [404, 410].contains(code):
                return String(format: "The channel's address doesn't work any more (error %@). Refresh the playlist, or try again later.".localizedUI, String(code))
            case .refused(let code): return String(format: "The channel's server has a problem (error %@). Try again later.".localizedUI, String(code))
            case .nothing: return "The channel answered, but sent no video. It may be off air, or not available in your region.".localizedUI
            case .notice: return "The channel sent a message instead of video. It may be off air, or not available in your region.".localizedUI
            case .locked: return "This channel is copy protected (DRM), so it can't play here.".localizedUI
            case .lockedNow: return "What this channel shows right now is copy protected (DRM), so it can't play here. Other parts may play.".localizedUI
            case .unknown: return "The player doesn't know this channel's video format.".localizedUI
            case .silent: return String(format: "%@ isn't answering.".localizedUI, host)
            }
        }

        /// For the playback report, which names no addresses.
        var label: String {
            let what: String
            switch answer {
            case .fine: what = "video"
            case .refused(let code): what = "error \(code)"
            case .nothing: what = "empty"
            case .notice: what = "a message instead of video"
            case .locked: what = "copy protected"
            case .lockedNow: what = "copy protected for now"
            case .unknown: what = "unknown format"
            case .silent: what = "no answer"
            }
            return "\(step.rawValue) gives \(what), \(elsewhere ? "another host than the channel's" : "the channel's own host")"
        }
    }

    /// Takes the steps of the player for the quality in `plan`.
    static func look(_ plan: LivePlan, agent: String) async -> Finding {
        let own = URL(string: plan.address)?.host()
        func finding(_ step: Step, _ answer: Answer, _ url: URL?) -> Finding {
            let host = url?.host() ?? own ?? ""
            return Finding(step: step, answer: answer, host: host, elsewhere: own != nil && host != own)
        }
        var step = Step.channel
        var next = plan.address
        if let master = plan.master, master.variants.indices.contains(plan.index) {
            step = .quality
            next = master.variants[plan.index].url
        }
        // A list can lead to a list.
        for _ in 0..<4 {
            guard let url = URL(string: next) else { return finding(step, .unknown, nil) }
            guard let piece = await get(url, plan.headers, agent) else { return finding(step, .silent, url) }
            guard (200..<300).contains(piece.status) else { return finding(step, .refused(piece.status), piece.url) }
            let text = String(decoding: piece.bytes, as: UTF8.self)
            guard isList(text) else { return finding(step, sniff(piece.bytes), piece.url) }
            if case .master(let master) = HLSMaster.parse(text, base: piece.url) {
                step = .quality
                next = master.variants[master.choose(4_000_000)].url
                continue
            }
            let media = Media(text)
            if media.isLocked { return finding(step, media.hasOpen ? .lockedNow : .locked, piece.url) }
            if !opens(text) { return finding(step, .unknown, piece.url) }
            guard let entry = media.entry, let at = URL(string: entry.address, relativeTo: piece.url)?.absoluteURL else { return finding(step, .nothing, piece.url) }
            if let key = entry.key.flatMap({ URL(string: $0, relativeTo: piece.url)?.absoluteURL }), key.scheme?.hasPrefix("http") == true {
                guard let k = await get(key, plan.headers, agent, limit: 64) else { return finding(.key, .silent, key) }
                guard (200..<300).contains(k.status) else { return finding(.key, .refused(k.status), k.url) }
                if k.bytes.count != 16 { return finding(.key, k.bytes.isEmpty ? .nothing : .notice, k.url) }
            }
            if let map = entry.map.flatMap({ URL(string: $0, relativeTo: piece.url)?.absoluteURL }) {
                guard let head = await get(map, plan.headers, agent, limit: 16 * 1024, from: entry.mapFrom) else { return finding(.video, .silent, map) }
                guard (200..<300).contains(head.status) else { return finding(.video, .refused(head.status), head.url) }
                // A list that tells which parts are protected is right about the others: they can share this head.
                if entry.key == nil, !media.tellsLocks, isLocked(head.bytes) {
                    return finding(.video, media.parts.contains { $0.map != entry.map } ? .lockedNow : .locked, head.url)
                }
            }
            guard let video = await get(at, plan.headers, agent, limit: 4 * 1024, from: entry.from) else { return finding(.video, .silent, at) }
            guard (200..<300).contains(video.status) else { return finding(.video, .refused(video.status), video.url) }
            // Behind a key it can't be told from noise.
            let answer = entry.key != nil && !video.bytes.isEmpty ? .fine : sniff(video.bytes)
            return finding(.video, answer, video.url)
        }
        return finding(step, .unknown, URL(string: next))
    }

    /// The first of these qualities that sends video, and whether every one is copy protected.
    static func firstFine(_ plan: LivePlan, _ indices: [Int], agent: String) async -> (index: Int?, locked: Bool) {
        await withTaskGroup(of: (Int, Answer).self) { group in
            for index in indices {
                var other = plan
                other.index = index
                let candidate = other
                group.addTask { (index, await look(candidate, agent: agent).answer) }
            }
            var known: [Int: Answer] = [:]
            for await (index, answer) in group {
                known[index] = answer
                // The best one that is known, once all before it are.
                for index in indices {
                    guard let answer = known[index] else { break }
                    if answer == .fine {
                        group.cancelAll()
                        return (index, false)
                    }
                }
            }
            return (nil, known.values.allSatisfy { $0 == .locked })
        }
    }

    // MARK: Reading

    /// What matters here of the list of one quality.
    struct Media {
        /// A piece of video, with the key and the head that the list gives for it.
        struct Part: Equatable {
            var address: String
            var from: Int?
            /// Where the key is that opens it.
            var key: String?
            var map: String?
            var mapFrom: Int?
            var isLocked = false
            /// The head is behind such a lock too.
            var isMapLocked = false
        }

        private(set) var parts: [Part] = []
        /// The list says itself what is copy protected.
        private(set) var tellsLocks = false

        /// A live channel starts at the third piece from the end. The player goes on from there and leaves out what it has no key for.
        private var ahead: ArraySlice<Part> { parts.suffix(3) }
        var entry: Part? { ahead.first { !$0.isLocked } ?? ahead.first }
        /// Nothing from there on can play. A head that it has no key for is no piece to leave out: the player gives up on it.
        var isLocked: Bool { !parts.isEmpty && (ahead.allSatisfy(\.isLocked) || ahead.first?.isMapLocked == true) }
        var hasOpen: Bool { parts.contains { !$0.isLocked } }

        init(_ text: String) {
            var part = Part(address: "")
            var end = 0
            for raw in text.split(whereSeparator: \.isNewline) {
                let line = raw.trimmingCharacters(in: .whitespaces)
                if line.hasPrefix("#EXT-X-KEY:") {
                    // Several keys can be offered for the same pieces. The player takes the last one.
                    let a = HLSMaster.attributes(line)
                    let method = a["METHOD"] ?? "NONE", format = a["KEYFORMAT"]?.lowercased() ?? "identity", uri = a["URI"] ?? ""
                    part.isLocked = method != "NONE" && (format != "identity" || uri.lowercased().hasPrefix("skd:") || method.hasPrefix("SAMPLE-AES-"))
                    part.key = method == "AES-128" && !part.isLocked ? uri : nil
                    if part.isLocked { tellsLocks = true }
                } else if line.hasPrefix("#EXT-X-MAP:") {
                    let a = HLSMaster.attributes(line)
                    part.map = a["URI"]
                    part.isMapLocked = part.isLocked
                    part.mapFrom = a["BYTERANGE"].map { $0.contains("@") ? Int($0.split(separator: "@").last ?? "0") ?? 0 : 0 }
                } else if line.hasPrefix("#EXT-X-BYTERANGE:") {
                    let range = line.dropFirst("#EXT-X-BYTERANGE:".count).split(separator: "@")
                    part.from = range.count > 1 ? Int(range[1]) : end
                    end = (part.from ?? 0) + (range.first.flatMap { Int($0) } ?? 0)
                } else if !line.isEmpty, !line.hasPrefix("#") {
                    part.address = line
                    parts.append(part)
                    part.from = nil
                }
            }
        }
    }

    static func isList(_ text: String) -> Bool {
        text.drop(while: { $0.isWhitespace || $0 == "\u{FEFF}" }).hasPrefix("#EXTM3U")
    }

    /// The player is strict about the first line of a quality's list.
    static func opens(_ text: String) -> Bool {
        text.prefix(while: { !$0.isNewline }).trimmingCharacters(in: .whitespaces) == "#EXTM3U" && text.hasPrefix("#")
    }

    /// What the first bytes are.
    static func sniff(_ b: [UInt8]) -> Answer {
        if b.isEmpty { return .nothing }
        func at(_ i: Int, _ text: String) -> Bool { b.dropFirst(i).starts(with: text.utf8) }
        // A transport stream, also behind something else: a mark every 188 bytes.
        for i in 0..<min(1024, max(0, b.count - 376)) where b[i] == 0x47 && b[i + 188] == 0x47 && b[i + 376] == 0x47 { return .fine }
        if ["ftyp", "styp", "moof", "sidx", "moov", "emsg", "mdat", "prft"].contains(where: { at(4, $0) }) { return isLocked(b) ? .locked : .fine }
        if ["ID3", "FLV", "OggS", "RIFF", "fLaC", ".RMF"].contains(where: { at(0, $0) }) { return .fine }
        let marks: [[UInt8]] = [[0x1A, 0x45, 0xDF, 0xA3], [0x30, 0x26, 0xB2, 0x75], [0, 0, 1], [0, 0, 0, 1], [0x0B, 0x77]]
        if marks.contains(where: { b.starts(with: $0) }) || b.count > 1 && b[0] == 0xFF && b[1] & 0xE0 == 0xE0 { return .fine }
        guard b.prefix(200).allSatisfy(isText) else { return .unknown }
        // MPEG-DASH.
        let text = String(decoding: b, as: UTF8.self)
        if text.contains("<MPD") { return text.contains("ContentProtection") ? .locked : .fine }
        return .notice
    }

    private static func isText(_ byte: UInt8) -> Bool {
        byte == 9 || byte == 10 || byte == 13 || (byte >= 0x20 && byte != 0x7F)
    }

    /// Marks of a protected track in the head of an MP4.
    static func isLocked(_ b: [UInt8]) -> Bool {
        let data = Data(b)
        return ["encv", "enca"].contains { data.range(of: Data($0.utf8)) != nil }
    }

    private struct Piece { var status: Int; var url: URL; var bytes: [UInt8] }

    /// Nil when nothing answered in time. Of anything but a text, the first bytes do.
    private static func get(_ url: URL, _ headers: [String: String], _ agent: String, limit: Int = 512 * 1024, from: Int? = nil) async -> Piece? {
        let config = URLSessionConfiguration.ephemeral
        config.timeoutIntervalForRequest = 8
        config.timeoutIntervalForResource = 12
        ControlD.cover(config)
        let session = URLSession(configuration: config)
        defer { session.invalidateAndCancel() }
        var request = URLRequest(url: url)
        request.setValue(agent, forHTTPHeaderField: "User-Agent")
        for (name, value) in headers { request.setValue(value, forHTTPHeaderField: name) }
        if let from { request.setValue("bytes=\(from)-\(from + limit - 1)", forHTTPHeaderField: "Range") }
        guard let (bytes, response) = try? await session.bytes(for: request), let http = response as? HTTPURLResponse else { return nil }
        var piece = Piece(status: http.statusCode, url: http.url ?? url, bytes: [])
        do {
            for try await byte in bytes {
                piece.bytes.append(byte)
                let count = piece.bytes.count
                if count >= limit || (count == 4096 && !piece.bytes.prefix(200).allSatisfy(isText)) { break }
            }
        } catch {
            if piece.bytes.isEmpty { return nil }
        }
        return piece
    }
}
