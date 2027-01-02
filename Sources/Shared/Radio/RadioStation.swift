import Foundation

/// One radio station: from the public directory (RadioDirectory) or from one of the person's own playlists.
struct RadioStation: Codable, Hashable, Identifiable {
    /// The directory's id of it, or "channel:<id>" for a playlist's.
    var id: String
    var name: String
    var address: String
    var picture: String?
    /// Two letters, as in "EG".
    var country: String?
    var tags: [String]?
    var codec: String?
    var bitrate: Int?
    /// When it became a favorite (ms since 1970).
    var addedAt: Double?

    /// Two saved copies of a station are the same one, whatever else changed meanwhile.
    static func == (a: RadioStation, b: RadioStation) -> Bool { a.id == b.id && a.name == b.name && a.address == b.address && a.picture == b.picture }
    func hash(into hasher: inout Hasher) { hasher.combine(id) }

    static let schemes: Set<String> = ["http", "https", "rtsp", "rtmp", "mms", "mmsh"]
    private static let channelPrefix = "channel:"
    /// The playlist's channel this is, if it is one.
    var channelID: Int? { id.hasPrefix(Self.channelPrefix) ? Int(id.dropFirst(Self.channelPrefix.count)) : nil }

    init(id: String, name: String, address: String, picture: String? = nil, country: String? = nil, tags: [String]? = nil,
         codec: String? = nil, bitrate: Int? = nil, addedAt: Double? = nil) {
        self.id = id
        self.name = name
        self.address = address
        self.picture = picture
        self.country = country
        self.tags = tags
        self.codec = codec
        self.bitrate = bitrate
        self.addedAt = addedAt
    }

    init(_ channel: XCChannel) {
        self.init(id: Self.channelPrefix + String(channel.id), name: channel.name, address: "", picture: channel.icon?.absoluteString, country: channel.country)
    }

    var pictureURL: URL? { picture.flatMap(URL.init(string:)) }

    /// For a station without a picture. Apart, or Arabic letters would join.
    var initials: String {
        let letters = name.split(separator: " ").prefix(2).compactMap(\.first).map { String($0).uppercased() }
        return letters.joined(separator: letters.contains { $0 > "\u{24F}" } ? " " : "")
    }

    /// "Egypt · quran, religious · 128 kbps"
    var detail: String {
        [country.flatMap { Locale.current.localizedString(forRegionCode: $0) },
         tags.flatMap { $0.isEmpty ? nil : $0.prefix(3).joined(separator: ", ") },
         bitrate.flatMap { $0 > 0 ? "\($0) kbps" : nil }].compactMap { $0 }.joined(separator: " · ")
    }

    /// What a station says is on, cleaned: nil when it says nothing, or only its own name.
    static func song(_ raw: String?, on station: String) -> String? {
        guard let raw else { return nil }
        // Some add fields of their own after the title: Artist - Title";StreamUrl="…
        var text = raw.components(separatedBy: "\";").first ?? raw
        text = text.trimmingCharacters(in: .whitespacesAndNewlines.union(CharacterSet(charactersIn: "-–|")))
        guard text.count > 1, text.caseInsensitiveCompare(station) != .orderedSame, !text.lowercased().hasPrefix("http") else { return nil }
        return String(text.prefix(200))
    }

    /// Older stations send their titles in the alphabet of their country instead of UTF-8.
    static func text(_ bytes: Data, country: String?) -> String {
        let isArabic = ["EG", "SA", "AE", "KW", "QA", "BH", "OM", "YE", "JO", "LB", "SY", "IQ", "PS", "LY", "TN", "DZ", "MA", "SD"].contains(country ?? "")
        let arabic = String.Encoding(rawValue: CFStringConvertEncodingToNSStringEncoding(CFStringEncoding(CFStringEncodings.windowsArabic.rawValue)))
        if let s = String(data: bytes, encoding: .utf8) {
            // The player may have taken the Arabic alphabet of Windows for the western one: "ÚãÑæ" for "عمرو". Only for
            // words without a single plain letter, so that "Beyoncé" stays.
            guard isArabic, !s.unicodeScalars.contains(where: { (0x600...0x6FF).contains($0.value) }),
                  s.split(whereSeparator: { !$0.isLetter }).contains(where: { $0.count > 2 && $0.allSatisfy { !$0.isASCII } }) else { return s }
            var western: [UInt8] = []
            for c in s.unicodeScalars {
                if c.value < 256 { western.append(UInt8(c.value)) } else {
                    guard let byte = String(c).data(using: .windowsCP1252)?.first else { return s }
                    western.append(byte)
                }
            }
            return String(data: Data(western), encoding: arabic) ?? s
        }
        let encoding: String.Encoding = isArabic ? arabic : .windowsCP1252
        return String(data: bytes, encoding: encoding) ?? String(decoding: bytes, as: UTF8.self)
    }
}

extension RadioStation {
    /// As the directory writes it. Nil for one without an address that can be opened.
    init?(directory c: [String: Any]) {
        func string(_ key: String) -> String? { (c[key] as? String)?.trimmed.nilIfEmpty }
        guard let id = string("stationuuid"), let name = string("name"), let address = string("url_resolved") ?? string("url"),
              let scheme = URL(string: address)?.scheme?.lowercased(), Self.schemes.contains(scheme) else { return nil }
        // "AAC,H.264": a television channel that somebody entered as radio.
        if string("codec")?.contains(",") == true { return nil }
        self.init(id: id, name: name.split(whereSeparator: \.isWhitespace).joined(separator: " "), address: address, picture: string("favicon").flatMap { $0.lowercased().hasPrefix("http") ? $0 : nil }, country: string("countrycode")?.uppercased(),
                  tags: string("tags")?.split(separator: ",").map { String($0).trimmed }.filter { !$0.isEmpty }.prefix(6).map { $0 },
                  codec: string("codec").flatMap { $0 == "UNKNOWN" ? nil : $0 }, bitrate: (c["bitrate"] as? Int).flatMap { $0 > 0 ? $0 : nil })
    }
}
