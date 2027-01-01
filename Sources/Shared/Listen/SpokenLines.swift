import Foundation

/// A line of subtitles to be read aloud, in film seconds.
struct SpokenLine: Equatable, Identifiable {
    var start: Double
    var end: Double
    var text: String
    var id: Double { start }
}

/// Subtitles as something to say rather than to read.
enum SpokenLines {
    /// SRT, WebVTT or ASS. In the order of the film, without what nobody says.
    static func parse(_ file: String) -> [SpokenLine] {
        let text = file.replacingOccurrences(of: "\r\n", with: "\n").replacingOccurrences(of: "\r", with: "\n")
        let raw = text.contains("[Events]") ? ass(text) : timed(text)
        return tidy(raw)
    }

    /// Cleans the texts, and joins what belongs together.
    static func tidy(_ raw: [SpokenLine]) -> [SpokenLine] {
        var out: [SpokenLine] = []
        for line in raw.sorted(by: { ($0.start, $0.end) < ($1.start, $1.end) }) {
            let said = spoken(line.text)
            guard !said.isEmpty, line.end > line.start else { continue }
            // The same words again: karaoke, or a shadow under the text.
            if let last = out.last, last.text == said, line.start - last.end < 0.1 {
                out[out.count - 1].end = max(last.end, line.end)
                continue
            }
            // Two at once, at the top and the bottom of the picture: one after the other.
            if let last = out.last, last.start == line.start {
                out[out.count - 1].text = last.text + " " + said
                out[out.count - 1].end = max(last.end, line.end)
                continue
            }
            out.append(SpokenLine(start: line.start, end: line.end, text: said))
        }
        return out
    }

    private static func timed(_ text: String) -> [SpokenLine] {
        var out: [SpokenLine] = []
        var start = 0.0, end = 0.0, words: [Substring] = [], inside = false
        func close() {
            // The number of the next one stands on a line of its own, when there was no empty line before it.
            if inside, !words.isEmpty { out.append(SpokenLine(start: start, end: end, text: words.joined(separator: "\n"))) }
            words = []
            inside = false
        }
        for line in text.split(separator: "\n", omittingEmptySubsequences: false) {
            if let arrow = line.range(of: "-->") {
                if let last = words.last, last.allSatisfy(\.isNumber) { words.removeLast() }
                close()
                let after = line[arrow.upperBound...].drop { $0 == " " }.prefix { $0 != " " && $0 != "\t" }
                guard let a = seconds(line[..<arrow.lowerBound]), let b = seconds(after) else { continue }
                start = a
                end = b
                inside = true
            } else if line.allSatisfy(\.isWhitespace) {
                close()
            } else if inside {
                words.append(line)
            }
        }
        close()
        return out
    }

    private static func ass(_ text: String) -> [SpokenLine] {
        var order: [String] = []
        return text.split(separator: "\n").compactMap { line in
            if line.hasPrefix("Format:") {
                order = line.dropFirst(7).split(separator: ",").map { $0.trimmingCharacters(in: .whitespaces) }
                return nil
            }
            guard line.hasPrefix("Dialogue:"), let a = order.firstIndex(of: "Start"), let b = order.firstIndex(of: "End"), let t = order.firstIndex(of: "Text") else { return nil }
            let parts = line.dropFirst(9).split(separator: ",", maxSplits: order.count - 1, omittingEmptySubsequences: false)
            guard parts.count == order.count, let start = seconds(parts[a]), let end = seconds(parts[b]) else { return nil }
            // Signs and song texts drawn into the picture.
            if parts[t].contains("\\pos(") || parts[t].contains("\\p1") { return nil }
            return SpokenLine(start: start, end: end, text: String(parts[t]))
        }
    }

    /// "1:02:03,450", "02:03.45"
    private static func seconds(_ text: some StringProtocol) -> Double? {
        let parts = text.trimmingCharacters(in: .whitespaces).replacingOccurrences(of: ",", with: ".").split(separator: ":")
        guard (2...3).contains(parts.count) else { return nil }
        var total = 0.0
        for part in parts {
            guard let n = Double(part) else { return nil }
            total = total * 60 + n
        }
        return total
    }

    /// What a voice should say of a subtitle: no markup, no sounds in brackets, no names of who speaks, no songs.
    static func spoken(_ text: String) -> String {
        var t = text
        for (pattern, with) in rules { t = t.replacingOccurrences(of: pattern, with: with, options: .regularExpression) }
        for (sign, letter) in ["&amp;": "&", "&lt;": "<", "&gt;": ">", "&nbsp;": " ", "&quot;": "\"", "&#39;": "'"] { t = t.replacingOccurrences(of: sign, with: letter) }
        let lines = t.split(separator: "\n").map { $0.trimmingCharacters(in: .whitespaces) }.filter { line in
            line.contains(where: { $0.isLetter || $0.isNumber }) && !line.contains("♪") && !line.contains("♫") && !line.hasPrefix("#")
        }
        var said = ""
        for line in lines {
            // Two people in one subtitle: a pause between them instead of the dash in front.
            let next = line.replacingOccurrences(of: "^[-–—‐]+\\s*", with: "", options: .regularExpression)
            if next.isEmpty { continue }
            if said.isEmpty { said = next } else {
                let another = next != line && !(said.last.map { ".!?…؟。".contains($0) } ?? true)
                said += (another ? ". " : " ") + next
            }
        }
        // "WHAT?!" is spelled out letter by letter by some voices.
        if said.count > 3, said == said.uppercased(), said != said.lowercased() { said = said.capitalizedSentence }
        return said.replacingOccurrences(of: "\\s{2,}", with: " ", options: .regularExpression).trimmingCharacters(in: .whitespaces)
    }

    private static let rules: [(String, String)] = [
        ("\\{[^}]*\\}", ""),
        ("\\\\[Nn]", "\n"),
        ("\\\\h", " "),
        ("<[^>]{1,80}>", ""),
        ("[\\u200e\\u200f\\u202a-\\u202e\\u2066-\\u2069\\ufeff]", ""),
        ("\\[[^\\]]*\\]", " "),
        ("[(（][^)）]*[)）]", " "),
        // "JOHN:" or "MAN 2:" at the beginning of a line, but not "Listen: …" or "10:30".
        ("(?m)^(\\s*[-–—]?\\s*)[\\p{Lu}][\\p{Lu}0-9 .'’#-]{1,24}:\\s*(?=\\S|$)", "$1"),
    ]

    /// Downloaded subtitles don't say which letters they use.
    static func decode(_ data: Data, language: String) -> String {
        if data.starts(with: [0xff, 0xfe]) || data.starts(with: [0xfe, 0xff]) { return String(data: data, encoding: .utf16) ?? "" }
        if let text = String(data: data, encoding: .utf8) { return text }
        let page: CFStringEncodings
        switch language {
        case "ar", "fa", "ur": page = .windowsArabic
        case "ru", "uk", "bg", "sr", "mk", "be": page = .windowsCyrillic
        case "el": page = .windowsGreek
        case "tr": page = .windowsLatin5
        case "he": page = .windowsHebrew
        case "pl", "cs", "sk", "hu", "ro", "hr", "sl": page = .windowsLatin2
        default: return String(data: data, encoding: .windowsCP1252) ?? String(decoding: data, as: UTF8.self)
        }
        let encoding = String.Encoding(rawValue: CFStringConvertEncodingToNSStringEncoding(CFStringEncoding(page.rawValue)))
        return String(data: data, encoding: encoding) ?? String(decoding: data, as: UTF8.self)
    }
}

private extension String {
    var capitalizedSentence: String {
        var up = true
        return String(lowercased().map { c -> Character in
            defer { if c.isLetter { up = false } else if ".!?".contains(c) { up = true } }
            return up && c.isLetter ? (c.uppercased().first ?? c) : c
        })
    }
}

/// When a voice says a line, and how fast, so that it stays with the picture.
struct SpokenTurn: Equatable {
    var begin: Double
    /// 1 is the voice's own pace.
    var pace: Double

    /// Faster than this is hard to follow.
    static let quickest = 1.6
    /// A voice that is further behind than this leaves a line out.
    static let latest = 2.0

    /// `length`: how long the voice needs at its own pace. `free`: when it is done with the line before. `next`: when the
    /// following line begins. Nil when the line is over already.
    static func plan(_ line: SpokenLine, length: Double, free: Double, next: Double?) -> SpokenTurn? {
        let begin = max(line.start, free)
        guard begin < max(line.end, line.start + latest), begin - line.start < latest else { return nil }
        // Until the next line, and in a pause also beyond: a slow voice may finish then.
        let room = (next ?? .infinity) - begin
        guard length > room else { return SpokenTurn(begin: begin, pace: 1) }
        return SpokenTurn(begin: begin, pace: min(quickest, max(1, length / max(0.1, room))))
    }
}

/// Languages as films and subtitles name them.
enum SpokenLanguage {
    /// The two letters of a language ("fre", "fr-CA" and "fra" are all "fr"), or three where it has no two; nil when it isn't said.
    static func code(_ name: String?) -> String? {
        guard let name = name?.trimmingCharacters(in: .whitespaces).lowercased(), !name.isEmpty, !["und", "mul", "zxx", "mis", "qaa"].contains(name) else { return nil }
        // Subtitle sites have a few of their own.
        if let own = ["pob": "pt", "pb": "pt", "spl": "es", "spn": "es", "ea": "es", "zht": "zh", "zhe": "zh", "ze": "zh", "scc": "sr", "scr": "hr", "per": "fa", "fre": "fr", "ger": "de", "dut": "nl", "gre": "el", "chi": "zh", "cze": "cs", "rum": "ro", "slo": "sk", "alb": "sq", "arm": "hy", "baq": "eu", "bur": "my", "geo": "ka", "ice": "is", "mac": "mk", "mao": "mi", "may": "ms", "tib": "bo", "wel": "cy"][name] { return own }
        let code = Locale(identifier: name.replacingOccurrences(of: "_", with: "-")).language.languageCode
        return code?.identifier(.alpha2) ?? code?.identifier
    }

    /// In the language of this device.
    static func name(_ code: String) -> String {
        let name = Locale.current.localizedString(forLanguageCode: code) ?? code.uppercased()
        return name.prefix(1).uppercased() + name.dropFirst()
    }
}
