import Foundation

/// What Live TV can be narrowed by, besides the group and the name. A sync server says these of the
/// channels of a playlist (PROTOCOL.md §7); for any other source only the quality is known, from the name.
enum ChannelFacet: String, CaseIterable, Identifiable {
    case state, country, language, quality
    var id: Self { self }

    var title: String {
        switch self {
        case .state: "Check result"
        case .country: "Country"
        case .language: "Language"
        case .quality: "Quality"
        }
    }

    func values(_ ch: XCChannel) -> [String] {
        switch self {
        case .state: [ch.state].compactMap { $0 == "failing" ? "dead" : $0 }
        case .country: [ch.country].compactMap { $0 }
        case .language: ch.languages
        case .quality: [ch.quality].compactMap { $0 }
        }
    }

    /// The order to offer them in; the others go by name.
    private static let known = ["ok": 0, "blocked": 1, "dead": 2, "4k": 3, "fhd": 4, "hd": 5, "sd": 6]

    func name(_ value: String) -> String {
        switch self {
        case .state: (["ok": "Works", "blocked": "Refused your server", "dead": "Not working"][value] ?? value).localizedUI
        case .country: Locale.current.localizedString(forRegionCode: value) ?? value
        case .language: value.count < 4 ? Locale.current.localizedString(forLanguageCode: value) ?? value : value
        case .quality: ["4k": "4K", "fhd": "Full HD", "hd": "HD", "sd": "SD"][value] ?? value
        }
    }

    fileprivate func before(_ a: String, _ b: String) -> Bool {
        if let x = Self.known[a], let y = Self.known[b] { return x < y }
        return name(a).localizedStandardCompare(name(b)) == .orderedAscending
    }
}

struct ChannelFilter: Equatable {
    struct Option: Identifiable, Equatable {
        var value: String
        var name: String
        var count: Int
        var id: String { value }
    }

    var query = ""
    var picks: [ChannelFacet: String] = [:]

    static func counted(_ n: Int) -> String { n == 1 ? "1 channel".localizedUI : String(format: "%lld channels".localizedUI, n) }

    var isActive: Bool { !picks.isEmpty || !query.trimmed.isEmpty }

    /// "Egypt · Full HD"; nil when nothing is chosen.
    var summary: String? {
        ChannelFacet.allCases.compactMap { f in picks[f].map(f.name) }.joined(separator: " · ").nilIfEmpty
    }

    /// The channels left, or those left by everything but one facet.
    func apply(_ list: [XCChannel], except skipped: ChannelFacet? = nil) -> [XCChannel] {
        let q = query.trimmed.lowercased()
        let wanted = picks.filter { $0.key != skipped }
        if q.isEmpty && wanted.isEmpty { return list }
        return list.filter { ch in
            (q.isEmpty || ch.name.lowercased().contains(q) || String(ch.number ?? -1) == q)
                && wanted.allSatisfy { $0.key.values(ch).contains($0.value) }
        }
    }

    /// What a facet offers: only what the rest of the filter leaves, so that no choice comes up empty.
    func options(_ facet: ChannelFacet, in list: [XCChannel]) -> [Option] {
        var counts: [String: Int] = [:]
        for ch in apply(list, except: facet) { for v in facet.values(ch) { counts[v, default: 0] += 1 } }
        if let picked = picks[facet], counts[picked] == nil { counts[picked] = 0 }
        return counts.keys.sorted(by: facet.before).map { Option(value: $0, name: facet.name($0), count: counts[$0] ?? 0) }
    }

    /// The facets these channels say something about.
    func facets(in list: [XCChannel]) -> [ChannelFacet] {
        ChannelFacet.allCases.filter { f in picks[f] != nil || list.contains { !f.values($0).isEmpty } }
    }
}

enum ChannelQuality {
    /// "4k", "fhd", "hd" or "sd" when a channel's name says so. The sync server reads names the same way (playlist_facts.go).
    static func of(_ name: String) -> String? {
        // Compatibility mapping turns "ᴴᴰ" into "HD".
        let plain = name.precomposedStringWithCompatibilityMapping.lowercased().replacingOccurrences(of: "full hd", with: "fullhd")
        let words = Set(plain.split { !$0.isLetter && !$0.isNumber }.map(String.init))
        if !words.isDisjoint(with: ["4k", "8k", "uhd", "2160p", "4320p"]) { return "4k" }
        if !words.isDisjoint(with: ["fhd", "fullhd", "1080p", "1080i"]) { return "fhd" }
        if !words.isDisjoint(with: ["hd", "720p", "720i"]) { return "hd" }
        if !words.isDisjoint(with: ["sd", "576p", "576i", "540p", "480p", "480i", "360p", "240p"]) { return "sd" }
        return nil
    }
}
