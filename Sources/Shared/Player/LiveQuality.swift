import Foundation

/// What an HLS channel offers. libmpv (ffmpeg) opens every quality of a channel, one after the other,
/// before it shows the first picture, and then plays the best one whatever the connection can carry. On a
/// link with a long way to go (a VPN, Tailscale, mobile data) that takes half a minute. So the app reads the
/// list itself, picks one quality, and gives the player a list with only that one. Same rules as LiveQuality.kt.
struct HLSMaster: Sendable {
    struct Variant: Sendable {
        /// What it needs, in bits per second.
        var bandwidth: Int
        var height: Int?
        var hasVideo: Bool
        var groups: [String: String]
        var line: String
        var url: String
    }

    struct Rendition: Sendable {
        var type: String
        var group: String
        var language: String?
        var isDefault: Bool
        var line: String
    }

    enum Found: Sendable {
        case master(HLSMaster)
        /// One quality only: the address read is that of the stream itself.
        case single
    }

    static let room = 1.3

    var variants: [Variant]
    var renditions: [Rendition]
    /// Qualities that didn't open.
    var broken: Set<Int> = []

    /// The best quality that fits `speed` (bits per second) with some room to spare; the best of all when it isn't known.
    func choose(_ speed: Double?) -> Int {
        var playable = variants.indices.filter { variants[$0].hasVideo && !broken.contains($0) }
        if playable.isEmpty { playable = variants.indices.filter { variants[$0].hasVideo } }
        if playable.isEmpty { playable = Array(variants.indices) }
        let fits = speed.map { limit in playable.filter { Double(variants[$0].bandwidth) * Self.room <= limit } } ?? playable
        func less(_ a: Int, _ b: Int) -> Bool { variants[a].bandwidth < variants[b].bandwidth }
        return fits.max(by: less) ?? playable.min(by: less) ?? 0
    }

    /// The next quality down, or nil at the lowest.
    func below(_ index: Int) -> Int? {
        variants.indices
            .filter { variants[$0].hasVideo == variants[index].hasVideo && variants[$0].bandwidth < variants[index].bandwidth && !broken.contains($0) }
            .max { variants[$0].bandwidth < variants[$1].bandwidth }
    }

    /// What to try when this quality doesn't open: the next ones down, then up.
    func instead(of index: Int) -> [Int] {
        let now = variants[index].bandwidth
        let others = variants.indices.filter { $0 != index && variants[$0].hasVideo && !broken.contains($0) }
        let down = others.filter { variants[$0].bandwidth <= now }.sorted { variants[$0].bandwidth > variants[$1].bandwidth }
        let up = others.filter { variants[$0].bandwidth > now }.sorted { variants[$0].bandwidth < variants[$1].bandwidth }
        return Array((down.prefix(3) + up).prefix(4))
    }

    /// A list with only this quality. Its sound and subtitle tracks stay; each separate sound track is one
    /// more thing to open, so on a `slow` link only the one in `language` and the default one do.
    func only(_ index: Int, language: String, slow: Bool) -> String {
        let v = variants[index]
        var sound = renditions.filter { $0.type == "AUDIO" && $0.group == v.groups["AUDIO"] }
        if slow, sound.count > 2 {
            let wanted = sound.firstIndex { Self.matches($0.language, language) }
            let normal = sound.firstIndex(where: \.isDefault) ?? 0
            sound = sound.indices.filter { $0 == wanted || $0 == normal }.map { sound[$0] }
        }
        let others = renditions.filter { ($0.type == "SUBTITLES" || $0.type == "VIDEO") && $0.group == v.groups[$0.type] }
        var lines = ["#EXTM3U", "#EXT-X-VERSION:6"]
        lines += (sound + others).map(\.line)
        lines += [v.line, v.url]
        return lines.joined(separator: "\n") + "\n"
    }

    private static func matches(_ a: String?, _ b: String) -> Bool {
        guard let a, !b.isEmpty else { return false }
        return a.prefix(2).lowercased() == b.prefix(2).lowercased()
    }

    // MARK: Reading

    /// Nil for anything that isn't an HLS list, or one that is safer left to the player.
    static func parse(_ text: String, base: URL) -> Found? {
        var lines = text.split(whereSeparator: \.isNewline).map { $0.trimmingCharacters(in: .whitespaces) }.filter { !$0.isEmpty }
        guard var first = lines.first else { return nil }
        if first.hasPrefix("\u{FEFF}") { first.removeFirst() }
        guard first.hasPrefix("#EXTM3U") else { return nil }
        if lines.contains(where: { $0.hasPrefix("#EXTINF") || $0.hasPrefix("#EXT-X-TARGETDURATION") }) {
            // Without a mark of HLS it is a plain playlist, with addresses of whole streams.
            return lines.contains { $0.hasPrefix("#EXT-X-") } ? .single : nil
        }
        guard fillIn(&lines, base) else { return nil }
        var variants: [Variant] = []
        var renditions: [Rendition] = []
        var pending: String?
        for line in lines.dropFirst() {
            if line.hasPrefix("#EXT-X-STREAM-INF:") {
                pending = line
            } else if line.hasPrefix("#EXT-X-MEDIA:") {
                let a = attributes(line)
                var own = line
                if let uri = a["URI"] {
                    guard let absolute = resolve(base, uri) else { return nil }
                    own = line.replacingOccurrences(of: "URI=\"\(uri)\"", with: "URI=\"\(absolute)\"")
                }
                renditions.append(Rendition(type: a["TYPE"] ?? "", group: a["GROUP-ID"] ?? "", language: a["LANGUAGE"],
                                            isDefault: a["DEFAULT"] == "YES", line: own))
            } else if !line.hasPrefix("#"), let info = pending {
                pending = nil
                let a = attributes(info)
                guard let peak = a["BANDWIDTH"].flatMap({ Int($0) }), let url = resolve(base, line) else { return nil }
                // The peak is often far above what the stream really takes.
                let average = a["AVERAGE-BANDWIDTH"].flatMap { Int($0) }.flatMap { $0 > 0 ? $0 : nil }
                let height = a["RESOLUTION"].flatMap { size in size.split(separator: "x").last.flatMap { Int($0) } }
                let codecs = a["CODECS"]?.lowercased()
                let hasVideo = height != nil || codecs.map { c in video.contains { c.contains($0) } } ?? true
                var groups: [String: String] = [:]
                for key in ["AUDIO", "VIDEO", "SUBTITLES"] { if let g = a[key] { groups[key] = g } }
                variants.append(Variant(bandwidth: average.map { min(peak, $0 * 6 / 5) } ?? peak, height: height,
                                        hasVideo: hasVideo, groups: groups, line: info, url: url))
            }
        }
        return variants.isEmpty ? nil : .master(HLSMaster(variants: variants, renditions: renditions))
    }

    /// Puts the values of the list's own variables in place, which the player can't. False when one isn't known here.
    private static func fillIn(_ lines: inout [String], _ base: URL) -> Bool {
        guard lines.contains(where: { $0.hasPrefix("#EXT-X-DEFINE") }) else { return true }
        let query = URLComponents(url: base, resolvingAgainstBaseURL: true)?.queryItems ?? []
        for line in lines where line.hasPrefix("#EXT-X-DEFINE:") {
            let a = attributes(line)
            let asked = a["QUERYPARAM"]
            guard let name = a["NAME"] ?? asked, let value = a["VALUE"] ?? query.first(where: { $0.name == asked })?.value else { return false }
            lines = lines.map { $0.replacingOccurrences(of: "{$\(name)}", with: value) }
        }
        lines.removeAll { $0.hasPrefix("#EXT-X-DEFINE") }
        return !lines.contains { $0.contains("{$") }
    }

    /// A list that holds one stream, so the player doesn't ask for its address twice.
    static func wrap(_ url: String) -> String { "#EXTM3U\n#EXT-X-STREAM-INF:BANDWIDTH=1\n\(url)\n" }

    private static let video = ["avc", "hvc", "hev", "dvh", "vp0", "vp8", "vp9", "av01", "mp4v"]

    /// KEY=value,KEY="value, with commas"
    static func attributes(_ line: String) -> [String: String] {
        var out: [String: String] = [:]
        var key = "", value = ""
        var inKey = true, quoted = false
        func close() {
            if !key.isEmpty { out[key.trimmingCharacters(in: .whitespaces)] = value.trimmingCharacters(in: .whitespaces) }
            key = ""; value = ""; inKey = true
        }
        for c in line.drop(while: { $0 != ":" }).dropFirst() {
            switch c {
            case "\"" where !inKey: quoted.toggle()
            case "," where !quoted: close()
            case "=" where inKey: inKey = false
            default: if inKey { key.append(c) } else { value.append(c) }
            }
        }
        close()
        return out
    }

    private static func resolve(_ base: URL, _ link: String) -> String? {
        guard !link.contains(where: { $0.isWhitespace || $0 == "\"" }) else { return nil }
        let lower = link.lowercased()
        if lower.hasPrefix("http://") || lower.hasPrefix("https://") { return link }
        guard let url = URL(string: link, relativeTo: base)?.absoluteURL, url.scheme?.hasPrefix("http") == true else { return nil }
        return url.absoluteString
    }

    /// Whether an address may lead to an HLS list. Looking means opening it once more, and some providers
    /// allow one connection at a time: addresses that are plainly one endless stream go straight to the player.
    static func mayBeList(_ address: String) -> Bool {
        let lower = address.lowercased()
        guard lower.hasPrefix("http://") || lower.hasPrefix("https://") else { return false }
        if lower.contains("m3u8") { return true }
        // Dispatcharr's and HDHomeRun's streams have no ending.
        if lower.contains("/proxy/ts/") || lower.contains("/auto/v") { return false }
        let path = lower.prefix { $0 != "?" && $0 != "#" }.components(separatedBy: "://").dropFirst().joined(separator: "://")
        let parts = path.split(separator: "/", omittingEmptySubsequences: true)
        guard parts.count > 1, let last = parts.last else { return false }
        if last.allSatisfy({ $0.isASCII && $0.isNumber }) { return false }
        guard let dot = last.lastIndex(of: ".") else { return true }
        return !streams.contains(String(last[last.index(after: dot)...]))
    }

    private static let streams: Set<String> = ["ts", "mp4", "mkv", "flv", "mpd", "mp3", "aac", "ogg", "opus", "m2ts", "webm"]
}

/// Decides, once a second, whether a live channel should move to another quality. Down when the picture stops and
/// the connection can't carry this one; up at most once, soon after the start, when a cautious guess was too low.
struct LiveJudge {
    private let master: HLSMaster
    private(set) var index: Int
    private var early: [Double] = []
    private var recent: [Double] = []
    private var starved = 0
    private var ticks = 0
    private var moved = false

    /// The connection's speed as last seen, worth remembering; nil until it is known.
    private(set) var learned: Double?
    /// `learned` is all the connection has to give, and not just what this quality asked of it.
    private(set) var isLimit = false

    init(master: HLSMaster, index: Int) {
        self.master = master
        self.index = index
    }

    /// Call when another quality was opened.
    mutating func opened(_ at: Int) {
        index = at
        moved = true
        early = []; recent = []
        starved = 0; ticks = 0
    }

    /// - Parameters:
    ///   - speed: bits per second the player just read, 0 for nothing.
    ///   - waiting: it has no picture to show.
    /// - Returns: the quality to change to.
    mutating func tick(speed: Double, waiting: Bool, started: Bool) -> Int? {
        if speed > 0 {
            if early.count < 5 { early.append(speed) }
            recent.append(speed)
            if recent.count > 5 { recent.removeFirst() }
        }
        if started { ticks += 1 }
        starved = waiting ? starved + 1 : 0
        let needs = Double(master.variants[index].bandwidth)
        if starved >= 3, recent.count >= 3 {
            let now = Self.median(recent)
            if now < needs * 1.1 {
                learned = now
                isLimit = true
                guard let lower = master.below(index) else { return nil }
                let fits = master.choose(now)
                return Double(master.variants[fits].bandwidth) < needs ? fits : lower
            }
        }
        // It reads fast enough by the numbers and still has nothing to show.
        if starved >= 12, !recent.isEmpty {
            starved = 0
            return master.below(index)
        }
        if started, !waiting, early.count >= 5, (3...20).contains(ticks) {
            // It plays well, so there is at least room for this quality.
            let seen = max(Self.median(early), needs * HLSMaster.room)
            if !isLimit { learned = max(learned ?? 0, seen) }
            if moved { return nil }
            moved = true
            let better = master.choose(seen * 0.8)
            return (master.variants[better].height ?? 0) > (master.variants[index].height ?? .max) ? better : nil
        }
        return nil
    }

    private static func median(_ values: [Double]) -> Double { values.sorted()[values.count / 2] }
}
