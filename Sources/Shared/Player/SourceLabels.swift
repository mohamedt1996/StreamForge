import Foundation

/// What the source menu shows, taken from the free-form text addons send.
extension PlaybackSource {
    private static let noise = #"(?i)\[[^\]]*\]|⚡\x{FE0F}?|\b(?:2160p?|1440p?|1080p?|720p?|576p?|480p?|360p?|4k|uhd|hdr10\+|hdr10|hdr|dv|dolby vision|bdremux|remux|cam|sd)\b|[|+]"#

    /// The addon or server a source comes from, without the quality some addons put in their name ("Torrentio 4k HDR").
    var addonLabel: String {
        var name = provider
        if case .torrent(let torrent) = kind, let addon = torrent.addonName { name = addon }
        let clean = name.replacingOccurrences(of: Self.noise, with: " ", options: .regularExpression)
            .split(whereSeparator: \.isWhitespace).joined(separator: " ")
            .trimmingCharacters(in: CharacterSet(charactersIn: " -·:"))
        return clean.isEmpty ? name : clean
    }

    /// The torrent site behind the addon, when it says so.
    var siteLabel: String? {
        guard let detail, let name = Self.site(in: detail) else { return nil }
        return name.caseInsensitiveCompare(addonLabel) == .orderedSame ? nil : name
    }

    /// The text after a site mark. Read one code point at a time: the earlier version with a pattern came back empty in the Apple TV tests.
    static func site(in text: String) -> String? {
        let marks: Set<Unicode.Scalar> = ["⚙", "🔗", "🌐"], ends: Set<Unicode.Scalar> = ["\n", "·", "👤", "💾"]
        var rest = text.unicodeScalars[...]
        while let mark = rest.firstIndex(where: { marks.contains($0) }) {
            rest = rest[rest.index(after: mark)...].drop { $0 == "\u{FE0F}" || $0.properties.isWhitespace }
            let name = rest.prefix { !ends.contains($0) && !marks.contains($0) && !(0x1F1E6...0x1F1FF).contains($0.value) }
            let trimmed = String(String.UnicodeScalarView(name)).trimmingCharacters(in: .whitespaces)
            if !trimmed.isEmpty { return trimmed }
        }
        return nil
    }

    /// Flags of the languages the addon lists.
    var flags: [String] {
        var found: [String] = []
        for character in title + " " + (detail ?? "") {
            let scalars = character.unicodeScalars
            guard scalars.count == 2, scalars.allSatisfy({ (0x1F1E6...0x1F1FF).contains($0.value) }) else { continue }
            if !found.contains(String(character)) { found.append(String(character)) }
        }
        return Array(found.prefix(4))
    }

    /// The picture format, shown under the resolution.
    var pictureLabel: String? { ["DV", "HDR10+", "HDR"].first { tags.contains($0) } }

    /// Every tag that isn't already shown with the resolution.
    var extraTags: [String] { tags.filter { !["DV", "HDR10+", "HDR", "CAM"].contains($0) } }
}

// MARK: Details in words

extension PlaybackSource {
    /// Languages that can be chosen as a preference.
    static let languageChoices = ["en", "ar", "fr", "es", "de", "it", "pt", "hi", "tr", "ru", "ja", "ko"]

    private static let languageOfFlag = ["GB": "en", "US": "en", "FR": "fr", "ES": "es", "MX": "es", "SA": "ar", "EG": "ar", "AE": "ar", "DE": "de", "IT": "it",
                                         "PT": "pt", "BR": "pt", "IN": "hi", "RU": "ru", "JP": "ja", "KR": "ko", "TR": "tr", "PL": "pl", "NL": "nl", "CN": "zh", "TW": "zh"]
    private static let languageOfWord = ["english": "en", "eng": "en", "french": "fr", "truefrench": "fr", "vff": "fr", "vf": "fr", "spanish": "es", "castellano": "es",
                                         "latino": "es", "arabic": "ar", "german": "de", "italian": "it", "ita": "it", "portuguese": "pt", "dublado": "pt", "hindi": "hi",
                                         "russian": "ru", "rus": "ru", "japanese": "ja", "korean": "ko", "turkish": "tr", "polish": "pl", "dutch": "nl", "chinese": "zh"]

    private func contains(_ pattern: String, in text: String) -> Range<String.Index>? {
        text.range(of: pattern, options: [.regularExpression, .caseInsensitive])
    }

    private var releaseText: String { (filename.map { $0 + " " } ?? "") + title }

    private func firstMatch(_ table: [(String, String)]) -> String? {
        let text = releaseText
        return table.first { contains($0.0, in: text) != nil }?.1
    }

    /// Language codes the source says it has; empty when it says nothing.
    var languages: [String] {
        var found: [String] = []
        for flag in flags {
            let country = String(String.UnicodeScalarView(flag.unicodeScalars.compactMap { Unicode.Scalar($0.value - 0x1F1E6 + 65) }))
            if let code = Self.languageOfFlag[country] { found.append(code) }
        }
        // Words count after the year or quality only, so "The French Dispatch" isn't French.
        let release = filename ?? title
        if let start = contains(#"\b(?:19|20)\d\d\b|\b\d{3,4}p\b"#, in: release) {
            for word in release[start.upperBound...].split(whereSeparator: { !$0.isLetter }) {
                if let code = Self.languageOfWord[word.lowercased()] { found.append(code) }
            }
        }
        var seen = Set<String>()
        return found.filter { seen.insert($0).inserted }
    }

    /// Releases that name no language are nearly always in English.
    func speaks(_ code: String) -> Bool {
        let known = languages
        return known.isEmpty ? code == "en" : known.contains(code)
    }

    /// Sound format and channels, as far as the release name tells.
    var soundLabel: String? {
        let format = firstMatch([("truehd", "TrueHD"), (#"dts[-. ]?hd|dts[-. ]?x"#, "DTS-HD"), (#"\bdts\b"#, "DTS"), (#"ddp|dd\+|e-?ac-?3"#, "Dolby Digital+"),
                                 (#"\bdd\d|\bac-?3\b"#, "Dolby Digital"), (#"\baac"#, "AAC"), (#"\bflac"#, "FLAC"), (#"\bopus\b"#, "Opus")])
        let text = releaseText
        let channels = contains(#"(?<!\d)(?:[257]\.1|2\.0)(?!\d)"#, in: text).map { String(text[$0]) }
        let parts = [format, tags.contains("Atmos") ? "Atmos" : nil, channels].compactMap { $0 }
        return parts.isEmpty ? nil : parts.joined(separator: " ")
    }

    /// Where the release was made from.
    var originLabel: String? {
        firstMatch([("remux", "Blu-ray REMUX"), ("blu-?ray|bdrip|brrip", "Blu-ray"), ("web-?dl", "WEB-DL"), ("web-?rip", "WEBRip"), (#"\bweb\b"#, "WEB"),
                    ("hdtv", "HDTV"), ("dvd", "DVD"), (#"camrip|hdcam|telesync|\bcam\b"#, "CAM")])
    }

    /// Video compression.
    var codecLabel: String? {
        if tags.contains("HEVC") { return "HEVC" }
        if tags.contains("AV1") { return "AV1" }
        return firstMatch([(#"[xh]\.?264|avc"#, "H.264")])
    }
}
