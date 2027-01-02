import Foundation

/// When a subtitle file has words on the screen: from and to in seconds, in order, without overlaps.
struct SubtitleTimes {
    var from: [Double]
    var to: [Double]
    var count: Int { from.count }

    private static let clock = #"(?:(\d+):)?(\d+):(\d+)[.,](\d+)"#
    private static let arrow = try! NSRegularExpression(pattern: clock + #"\s*-->\s*"# + clock + #"[^\n]*"#)
    private static let dialogue = try! NSRegularExpression(pattern: #"^Dialogue:[^,]*,\s*"# + clock + #"\s*,\s*"# + clock + #"\s*,(.*)$"#, options: .anchorsMatchLines)
    private static let tags = #"<[^>]*>|\{[^}]*\}"#
    /// Sounds, music and who is speaking: nobody says these.
    private static let unsaid = #"\[[^\]]*\]|\([^)]*\)|[♪♫#][^\n]*"#
    private static let advert = #"opensubtitles|www\.|https?:|\.com\b|\.org\b"#

    init(from: [Double], to: [Double]) { self.from = from; self.to = to }

    /// SubRip, WebVTT or SubStation. Nil when it's none of these or there is too little in it.
    init?(file: Data) {
        let text = Self.decode(file).replacingOccurrences(of: "\r\n", with: "\n").replacingOccurrences(of: "\r", with: "\n") as NSString
        let all = NSRange(location: 0, length: text.length)
        var found: [(Double, Double)] = []
        func add(_ m: NSTextCheckingResult, _ words: String) {
            func number(_ i: Int) -> Double { m.range(at: i).location == NSNotFound ? 0 : Double(text.substring(with: m.range(at: i))) ?? 0 }
            func seconds(_ i: Int) -> Double { number(i) * 3600 + number(i + 1) * 60 + number(i + 2) + (Double("0." + text.substring(with: m.range(at: i + 3))) ?? 0) }
            let a = seconds(1), b = seconds(5)
            let said = words.replacingOccurrences(of: Self.tags, with: "", options: .regularExpression)
                .replacingOccurrences(of: Self.unsaid, with: "", options: .regularExpression)
            guard b - a > 0.1, b - a < 15, said.unicodeScalars.contains(where: { CharacterSet.alphanumerics.contains($0) || $0.value > 0x7f }),
                  said.range(of: Self.advert, options: [.regularExpression, .caseInsensitive]) == nil else { return }
            found.append((a, b))
        }
        let arrows = Self.arrow.matches(in: text as String, range: all)
        if !arrows.isEmpty {
            for (i, m) in arrows.enumerated() {
                let start = min(text.length, NSMaxRange(m.range) + 1)
                let end = max(start, i + 1 < arrows.count ? arrows[i + 1].range.location : text.length)
                // The words end at an empty line, whatever follows.
                add(m, text.substring(with: NSRange(location: start, length: end - start)).components(separatedBy: "\n\n")[0])
            }
        } else {
            for m in Self.dialogue.matches(in: text as String, range: all) {
                // Style, name, three margins and effect come before the words.
                let rest = text.substring(with: m.range(at: 9)).split(separator: ",", maxSplits: 6, omittingEmptySubsequences: false)
                add(m, rest.last.map { $0.replacingOccurrences(of: "\\N", with: " ") } ?? "")
            }
        }
        guard found.count >= 20 else { return nil }
        found.sort { $0.0 < $1.0 }
        from = []; to = []
        for (a, b) in found {
            if let last = to.last, a <= last { to[to.count - 1] = max(last, b) } else { from.append(a); to.append(b) }
        }
    }

    /// Only times and brackets are read, so any alphabet that keeps those in their places will do.
    private static func decode(_ d: Data) -> String {
        let start = Array(d.prefix(2))
        if start == [0xFF, 0xFE] || start == [0xFE, 0xFF] { return String(data: d, encoding: .utf16) ?? "" }
        return String(decoding: d, as: UTF8.self)
    }
}

/// A subtitle's time t belongs at `rate` * t + `shift` in the film.
/// `score`: how well that goes with the voices. `lead`: how much better than anywhere else; `margin`: than at any other speed.
/// `lines`: how much talking says so.
struct SubtitleFit {
    var shift: Double
    var rate: Double
    var score = 1.0
    var lead = 1.0
    var margin = 1.0
    var lines = 0
    /// What to add to the subtitle's times at this moment of the film, in seconds.
    func delay(at film: Double) -> Double { film - (film - shift) / rate }
}

/// Where voices were heard, `perSecond` values a second from `start` on; NaN where nobody listened yet.
/// Sums from the start make trying one shift a matter of one look-up per subtitle.
struct HeardVoices {
    static let perSecond = 50
    private static let none = -1.0
    private static let step = 0.1
    private static let reach = 60.0
    /// Made for the same film, or for 24, 23.976 or 25 pictures a second when the film has another number.
    static let rates = [1.0, 25.0 / 24, 25025.0 / 24000, 24.0 / 25, 24000.0 / 25025]

    private let start: Double
    private let n: Int
    private let count: Int
    private var sums: [Double]
    private var heard: [Double]
    private let spread: Double
    /// How often somebody starts speaking.
    private let turns: Int

    init(start: Double, voice: [Float]) {
        self.start = start
        n = voice.count
        sums = [0]; heard = [0]
        sums.reserveCapacity(n + 1); heard.reserveCapacity(n + 1)
        var total = 0.0, c = 0
        for v in voice where !v.isNaN { total += Double(v); c += 1 }
        count = c
        let mean = total / Double(max(1, c))
        var square = 0.0, starts = 0, speaks = false
        for x in voice {
            if !x.isNaN { if x > 0.5, !speaks { starts += 1 }; speaks = x > 0.5 }
            let v = x.isNaN ? 0 : Double(x) - mean
            square += v * v
            sums.append(sums[sums.count - 1] + v)
            heard.append(heard[heard.count - 1] + (x.isNaN ? 0 : 1))
        }
        spread = (square / Double(max(1, c))).squareRoot() + 1e-9
        turns = starts
    }

    private func at(_ sum: [Double], _ time: Double) -> Double {
        let x = min(max((time - start) * Double(Self.perSecond), 0), Double(n))
        let i = min(Int(x), n - 1)
        return sum[i] + (sum[i + 1] - sum[i]) * (x - Double(i))
    }

    /// How well voices and subtitles go together at this shift: 1 is perfect, 0 is chance.
    func score(_ times: SubtitleTimes, rate: Double, shift: Double) -> Double {
        guard count > 0 else { return Self.none }
        let end = start + Double(n) / Double(Self.perSecond)
        // The first subtitle that ends after the start.
        var low = 0, high = times.count
        while low < high { let m = (low + high) / 2; if times.to[m] * rate + shift < start { low = m + 1 } else { high = m } }
        var voices = 0.0, shown = 0.0
        for k in low..<max(low, times.count) {
            let a = times.from[k] * rate + shift
            if a >= end { break }
            let b = times.to[k] * rate + shift
            voices += at(sums, b) - at(sums, a)
            shown += at(heard, b) - at(heard, a)
        }
        let share = shown / Double(count)
        let s = max(0, share - share * share).squareRoot()
        // Hardly ever a subtitle, or always one: that says nothing.
        return s < 0.2 ? Self.none : voices / Double(count) / s / spread
    }

    /// How many subtitles fall into what was heard.
    private func lines(_ times: SubtitleTimes, rate: Double, shift: Double) -> Int {
        var n = 0
        for k in 0..<times.count where at(heard, times.to[k] * rate + shift) > at(heard, times.from[k] * rate + shift) { n += 1 }
        return n
    }

    /// The shift, up to a minute either way (half a minute at another speed), and the speed that go best with what was heard.
    func match(_ times: SubtitleTimes) -> SubtitleFit? {
        guard count > 0 else { return nil }
        let steps = Int((Self.reach / Self.step).rounded())
        func shift(_ i: Int) -> Double { Double(i - steps) * Self.step }
        var scores: [[Double]] = []
        for (r, rate) in Self.rates.enumerated() {
            scores.append((0...2 * steps).map { i in r > 0 && abs(i - steps) > steps / 2 ? Self.none : score(times, rate: rate, shift: shift(i)) })
        }
        var best = (rate: 0, at: 0, score: Self.none)
        for (r, row) in scores.enumerated() {
            for (i, s) in row.enumerated() {
                // Another speed has to be clearly better than none.
                let s = s - (r == 0 ? 0 : 0.02)
                if s > best.score { best = (r, i, s) }
            }
        }
        guard best.score > Self.none else { return nil }
        let rate = Self.rates[best.rate], middle = start + Double(n) / 2 / Double(Self.perSecond)
        let here = (middle - shift(best.at)) / rate
        // The best of those that mean another place in the subtitle, not the same one a little off.
        var next = Self.none
        for (r, row) in scores.enumerated() {
            for (i, s) in row.enumerated() where s > next && abs((middle - shift(i)) / Self.rates[r] - here) > 1 { next = s }
        }
        var found = shift(best.at), top = scores[best.rate][best.at]
        for i in -10...10 {
            let d = shift(best.at) + Double(i) * 0.02
            let s = score(times, rate: rate, shift: d)
            if s > top { top = s; found = d }
        }
        // 24 and 23.976 pictures a second are too close to tell apart: one speed here.
        var other = Self.none
        for (r, row) in scores.enumerated() where (r + 1) / 2 != (best.rate + 1) / 2 { other = max(other, row.max() ?? other) }
        return SubtitleFit(shift: found, rate: rate, score: top, lead: top - next, margin: top - other,
                           lines: min(turns, lines(times, rate: rate, shift: found)))
    }
}
