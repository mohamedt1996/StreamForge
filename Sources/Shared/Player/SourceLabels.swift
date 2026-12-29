import Foundation

/// What the source menu shows, taken from the free-form text addons send.
extension PlaybackSource {
    private static let noise = #"(?i)\[[^\]]*\]|⚡\x{FE0F}?|\b(?:2160p?|1440p?|1080p?|720p?|576p?|480p?|360p?|4k|uhd|hdr10\+|hdr10|hdr|dv|dolby vision|bdremux|remux|cam|sd)\b|[|+]"#
    private static let site = #"(?:⚙\x{FE0F}?|🔗|🌐)\s*([^\n·👤💾\x{1F1E6}-\x{1F1FF}]+)"#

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
        guard let detail, let match = detail.range(of: Self.site, options: .regularExpression) else { return nil }
        let marks = CharacterSet(charactersIn: "⚙\u{FE0F}🔗🌐").union(.whitespaces)
        let name = String(detail[match]).trimmingCharacters(in: marks)
        return name.isEmpty || name.caseInsensitiveCompare(addonLabel) == .orderedSame ? nil : name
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
