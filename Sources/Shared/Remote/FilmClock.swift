import Foundation
import QuartzCore

/// What the TV says about its film: at `now` (ms of the TV's own clock) it was at `position` (s) and went on at
/// `rate` film seconds a second, 0 while it stands still. `film` changes with every title and source.
struct FilmTime: Equatable {
    var now: Double
    var position: Double
    var rate: Double
    var film: Int

    init(now: Double, position: Double, rate: Double, film: Int) {
        self.now = now
        self.position = position
        self.rate = rate
        self.film = film
    }

    init?(_ o: SyncJSON) {
        guard let now = o["now"]?.doubleValue, let position = o["position"]?.doubleValue, let rate = o["rate"]?.doubleValue, let film = o["film"]?.intValue else { return nil }
        self.init(now: now, position: position, rate: rate, film: film)
    }

    /// `at`: the phone's question, sent back as it came; nil when the TV speaks up by itself.
    func json(at: Double?) -> [String: SyncJSON] {
        var o: [String: SyncJSON] = ["t": .string("clock"), "now": .number(now), "position": .number(position), "rate": .number(rate), "film": .integer(film)]
        if let at { o["at"] = .number(at) }
        return o
    }
}

/// Where the film on the TV is at any moment of this device's own clock (docs/REMOTE.md, "The film's clock").
/// Times in seconds. android/.../remote/FilmClock.kt is the same for Android.
struct FilmClock {
    /// One question and its answer: how long it took, and by how much the TV's clock is ahead of this one.
    private struct Trip {
        var took: Double
        var ahead: Double
        var at: Double
    }

    /// Further off than this is a jump, not the player's own uncertainty.
    private static let jump = 0.12

    private var trips: [Trip] = []
    /// When the film would have been at 0, by the TV's clock. One for each answer since it last started or jumped.
    private var starts: [Double] = []
    private var still = 0.0

    private(set) var film: Int?
    /// 0 while the film stands still.
    private(set) var rate = 0.0
    /// Goes up when the film starts, stops, jumps or is another one: what was planned ahead no longer holds.
    private(set) var turns = 0

    /// This device's clock, the one `AVAudioTime.hostTime` counts by too.
    static var now: Double { CACurrentMediaTime() }

    /// `asked` and `got`: when the question left and the answer arrived, by this device's clock.
    mutating func feed(_ t: FilmTime, asked: Double?, got: Double) {
        if let asked, got >= asked {
            trips.append(Trip(took: got - asked, ahead: t.now / 1000 - (asked + got) / 2, at: got))
            while trips.count > 32 || got - trips[0].at > 30 { trips.removeFirst() }
        }
        if t.film != film || t.rate != rate {
            film = t.film
            rate = t.rate
            starts = []
            turns += 1
        } else if rate == 0, abs(t.position - still) > Self.jump { turns += 1 }
        still = t.position
        guard rate != 0 else { return }
        let start = t.now / 1000 - t.position / rate
        if !starts.isEmpty, abs(start - middle) > Self.jump {
            starts = []
            turns += 1
        }
        starts.append(start)
        if starts.count > 9 { starts.removeFirst() }
    }

    /// The quickest answer says best how far apart the two clocks are.
    private var quickest: Trip? { trips.min { $0.took < $1.took } }

    private var middle: Double {
        let s = starts.sorted()
        return (s[(s.count - 1) / 2] + s[s.count / 2]) / 2
    }

    /// At most this far off because of the network.
    var uncertainty: Double? { quickest.map { $0.took / 2 } }

    /// Enough answers to go by.
    var isReady: Bool { trips.count >= 4 && film != nil }

    /// Film seconds at `time`, or nil before the first answer.
    func position(at time: Double) -> Double? {
        guard film != nil else { return nil }
        guard rate != 0 else { return still }
        return quickest.map { (time + $0.ahead - middle) * rate }
    }

    /// When the film reaches `position`; nil while it stands still.
    func moment(of position: Double) -> Double? {
        guard film != nil, rate != 0, let quickest else { return nil }
        return position / rate + middle - quickest.ahead
    }
}
