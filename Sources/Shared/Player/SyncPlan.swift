import Foundation

/// For `SubtitleSync`: which piece of the film to listen to next, and when there is enough to go by.
struct SyncPlan {
    struct Piece: Equatable { var from: Double; var to: Double }
    /// What the player holds: stretches of the film in seconds, and their size together.
    struct Loaded { var ranges: [ClosedRange<Double>]; var bytes: Double; var toTheEnd: Bool }
    private struct Heard { var start: Double; var end: Double; var voice: [Float] }

    /// Seconds of film listened to at a time, and the most such a piece may weigh: the player waits while it is written.
    private static let piece = 20.0
    private static let mostBytes = 6e6
    private static let window = 300.0
    /// Seconds of film after which a subtitle that is set is checked again.
    private static let again = 480.0
    private static let longestPause = 1920.0
    private static let enough = 240.0
    private static let giveUp = 600.0
    /// Closer than this nobody sees a difference.
    static let same = 0.2
    static let worthSaying = 0.4

    private var heard: [Heard] = []
    /// Pieces before this one were heard for an earlier decision.
    private var fresh = 0
    /// Where the last decision was made, or the last attempt given up.
    private var decidedAt: Double?
    /// Seconds of film until the next look: more each time nothing has changed.
    private var pause = again
    /// Seconds of film heard since the last decision.
    private(set) var progress = 0.0

    mutating func clear() { heard = []; again() }

    /// Another subtitle, or another try: what was heard so far counts for it too.
    mutating func again() { fresh = 0; decidedAt = nil; progress = 0; pause = Self.again }

    /// Decided here: look again further on, for a subtitle that drifts or was made for another cut. `asBefore`: with the same answer.
    mutating func settled(at position: Double, asBefore: Bool = false) {
        pause = asBefore ? min(pause * 2, Self.longestPause) : Self.again
        decidedAt = position; fresh = heard.count; progress = 0
    }

    mutating func wants(_ position: Double) -> Bool {
        if let at = decidedAt {
            if abs(position - at) < pause { return false }
            if progress >= Self.enough { settled(at: position, asBefore: true); return false }
        }
        return progress < Self.giveUp || !heard.contains { abs($0.start - position) < Self.again }
    }

    /// Nil: wait until more is loaded.
    func next(position: Double, duration: Double, loaded: Loaded?) -> Piece? {
        guard let loaded, let range = loaded.ranges.first(where: { $0.lowerBound - 1 <= position && position <= $0.upperBound + 1 }) else { return nil }
        let atEnd = loaded.toTheEnd || duration > 0 && range.upperBound > duration - 2
        // The film itself needs what the connection brings.
        if range.upperBound - position < 10, !atEnd { return nil }
        // Nothing is gained by what comes much later.
        let end = min(range.upperBound, position + 600)
        // In some files the first picture shows a little after where the range says it starts.
        var from = max(range.lowerBound + 0.5, position - 60)
        // A piece starts at the keyframe before: half a second more, or the one just heard would come again.
        for h in heard.sorted(by: { $0.start < $1.start }) where h.start <= from + 1 && h.end + 0.5 > from { from = h.end + 0.5 }
        let seconds = loaded.ranges.reduce(0) { $0 + $1.upperBound - $1.lowerBound }
        let length = min(Self.piece, max(4, Self.mostBytes / max(1, loaded.bytes / max(1, seconds))))
        let left = end - from
        return left >= length + 1 ? Piece(from: from, to: from + length) : atEnd && left > 5 ? Piece(from: from, to: end) : nil
    }

    /// `voice` from `start` on, heard for a piece up to `end`. It may say again, and better, what came before.
    mutating func add(start: Double, voice: [Float], end: Double) {
        let to = max(end, start + Double(voice.count) / Double(HeardVoices.perSecond))
        let known = heard.filter { $0.start <= to && $0.end >= start }.map(\.end).max() ?? start
        progress += to - max(start, min(to, known))
        heard.append(Heard(start: start, end: to, voice: voice))
        // Far more than one decision needs.
        while heard.count > 120 { heard.removeFirst(); fresh = max(0, fresh - 1) }
    }

    /// What the sound says about this subtitle, when it is clear enough.
    func fit(_ times: SubtitleTimes) -> SubtitleFit? {
        guard let last = heard.last else { return nil }
        let near = heard.dropFirst(fresh).filter { abs($0.start - last.start) < Self.window }
        guard let start = near.map(\.start).min(), let end = near.map(\.end).max() else { return nil }
        let perSecond = Double(HeardVoices.perSecond)
        var voice = [Float](repeating: .nan, count: Int((end - start) * perSecond) + 1)
        for h in near {
            let at = Int((h.start - start) * perSecond)
            for (i, v) in h.voice.enumerated() where at + i < voice.count { voice[at + i] = v }
        }
        let seconds = voice.reduce(0) { $0 + ($1.isNaN ? 0 : 1) } / HeardVoices.perSecond
        return HeardVoices(start: start, voice: voice).match(times).flatMap { Self.sure($0, seconds: seconds) ? $0 : nil }
    }

    /// Is it clear enough, after so many seconds? The longer, the less chance can do. Measured with real films,
    /// their subtitles and those of other films, see scripts/subsync: a wrong guess is worse than none.
    static func sure(_ fit: SubtitleFit, seconds: Int) -> Bool {
        fit.score >= 0.36 && fit.lead * Double(seconds).squareRoot() >= 1.5 && fit.margin >= 0.05 && fit.lines >= 12
    }
}
