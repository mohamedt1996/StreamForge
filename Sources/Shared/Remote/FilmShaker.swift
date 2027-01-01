import Foundation
#if os(iOS)
import CoreHaptics
import Observation
import UIKit
#endif

/// A piece of a big moment, as the TV sends it (docs/REMOTE.md, "Feeling the film").
struct FilmShake: Equatable {
    /// Which film, as in the film's clock.
    var film: Int
    /// Film seconds.
    var at: Double
    /// How long each of `power` lasts, in film seconds.
    var step: Double
    /// 0 to 1.
    var power: [Double]
    /// It begins with a blow.
    var hit: Bool

    init(film: Int, at: Double, step: Double, power: [Double], hit: Bool) {
        self.film = film
        self.at = at
        self.step = step
        self.power = power
        self.hit = hit
    }

    init?(_ o: SyncJSON) {
        guard let film = o["film"]?.intValue, let at = o["at"]?.doubleValue, let step = o["step"]?.doubleValue, step > 0,
              case .array(let list)? = o["power"], !list.isEmpty, list.count <= 64 else { return nil }
        self.init(film: film, at: at, step: step, power: list.map { min(1, max(0, ($0.doubleValue ?? 0) / 100)) }, hit: o["hit"]?.boolValue ?? false)
    }

    /// What is left of it when `late` seconds of it have passed; nil when that is nothing.
    func after(_ late: Double) -> FilmShake? {
        guard late > 0 else { return self }
        let gone = Int((late / step).rounded(.up))
        guard gone < power.count else { return nil }
        // A blow that comes much later than its sound feels like a mistake.
        return FilmShake(film: film, at: at + Double(gone) * step, step: step, power: Array(power[gone...]), hit: hit && late < 0.06)
    }
}

#if os(iOS)
/// Shakes this iPhone with the big moments of the film on the TV. iOS only lets the app in front do that, with the
/// screen on, so the screen stays awake meanwhile and goes dark when nobody touches it (`FilmCurtain`).
@MainActor
@Observable
final class FilmShaker {
    static let shared = FilmShaker()

    enum Strength: Int, CaseIterable, Identifiable {
        case off, light, medium, strong
        var id: Int { rawValue }
        var title: String { ["Off", "Light", "Medium", "Strong"][rawValue] }
        var gain: Double { [0, 0.5, 0.75, 1][rawValue] }
    }

    /// iPads and the iPod touch have no motor for it.
    static let isPossible = CHHapticEngine.capabilitiesForHardware().supportsHaptics

    var strength = Strength(rawValue: UserDefaults.standard.integer(forKey: "remote.shake")) ?? .off {
        didSet {
            guard strength != oldValue else { return }
            UserDefaults.standard.set(strength.rawValue, forKey: "remote.shake")
            stopAll()
            update()
            sample()
        }
    }

    /// The TV tells this phone about the big moments of what it plays.
    private(set) var isOn = false

    @ObservationIgnored private var engine: CHHapticEngine?
    @ObservationIgnored private var isRunning = false
    @ObservationIgnored private var playing: [(player: CHHapticPatternPlayer, until: Double)] = []
    @ObservationIgnored private var pausedSince: Date?

    private init() {}

    // MARK: Following the TV

    /// Called whenever the TV, its film or the setting may have changed.
    func update() {
        let remote = RemotePhone.shared
        let film = remote.isActive ? remote.state.player : nil
        let want = Self.isPossible && strength != .off && remote.state.shake && film?.live == false
        if want != isOn {
            isOn = want
            remote.followFilm(want)
            remote.askForShakes(want)
            if want { start() } else { stop() }
        }
        if film?.paused == true { pausedSince = pausedSince ?? Date() } else { pausedSince = nil }
        // A long break: the phone may sleep like any other.
        FilmCurtain.shared.keepAwake(isOn && Date().timeIntervalSince(pausedSince ?? Date()) < 10 * 60)
    }

    func take(_ shake: FilmShake) {
        let clock = RemotePhone.shared.clock
        guard isOn, UIApplication.shared.applicationState == .active, shake.film == clock.film, clock.isReady, let moment = clock.moment(of: shake.at) else { return }
        let wait = moment - FilmClock.now
        // Nothing is planned that far ahead: the clock must be wrong.
        guard wait < 5, let rest = shake.after(-wait * clock.rate), let begin = clock.moment(of: rest.at) else { return }
        play(rest, in: max(0, begin - FilmClock.now), rate: clock.rate)
    }

    /// The film stopped or jumped: what was planned no longer fits.
    func turned() { stopAll() }

    /// How it feels, when the strength was picked.
    private func sample() {
        guard strength != .off, Self.isPossible, start() else { return }
        play(FilmShake(film: 0, at: 0, step: 0.08, power: [1, 0.9, 0.75, 0.6, 0.45, 0.3, 0.2], hit: true), in: 0.05, rate: 1)
        guard !isOn else { return }
        Task {
            try? await Task.sleep(nanoseconds: 1_500_000_000)
            if !isOn { stop() }
        }
    }

    // MARK: The motor

    @discardableResult
    private func start() -> Bool {
        if isRunning { return true }
        if engine == nil {
            engine = try? CHHapticEngine()
            engine?.playsHapticsOnly = true
            engine?.stoppedHandler = { [weak self] _ in Task { @MainActor in self?.isRunning = false } }
            engine?.resetHandler = { [weak self] in
                Task { @MainActor in
                    self?.isRunning = false
                    if self?.isOn == true { self?.start() }
                }
            }
        }
        isRunning = (try? engine?.start()) != nil
        return isRunning
    }

    private func stop() {
        stopAll()
        engine?.stop()
        isRunning = false
    }

    private func stopAll() {
        for p in playing { try? p.player.stop(atTime: CHHapticTimeImmediate) }
        playing = []
    }

    private func play(_ shake: FilmShake, in wait: Double, rate: Double) {
        guard start(), let engine, let pattern = try? Self.pattern(shake, gain: strength.gain, rate: rate), let player = try? engine.makePlayer(with: pattern) else { return }
        let now = FilmClock.now
        playing.removeAll { $0.until < now }
        guard (try? player.start(atTime: engine.currentTime + wait)) != nil else { return }
        playing.append((player, now + wait + Double(shake.power.count) * shake.step / rate + 0.1))
    }

    /// One long buzz that follows `power`, and a knock where it begins with a blow.
    static func pattern(_ shake: FilmShake, gain: Double, rate: Double) throws -> CHHapticPattern {
        let step = shake.step / rate, length = Double(shake.power.count) * step
        // Little can be felt below a third of the motor's strength.
        func strong(_ p: Double) -> Float { p <= 0.01 ? 0 : Float((0.3 + 0.7 * p) * gain) }
        var events = [CHHapticEvent(eventType: .hapticContinuous, parameters: [
            CHHapticEventParameter(parameterID: .hapticIntensity, value: 1),
            CHHapticEventParameter(parameterID: .hapticSharpness, value: 0.12),
        ], relativeTime: 0, duration: length)]
        if shake.hit {
            events.append(CHHapticEvent(eventType: .hapticTransient, parameters: [
                CHHapticEventParameter(parameterID: .hapticIntensity, value: strong(max(shake.power[0], 0.5))),
                CHHapticEventParameter(parameterID: .hapticSharpness, value: 0.4),
            ], relativeTime: 0))
        }
        // A curve holds 16 points at most.
        var curves: [CHHapticParameterCurve] = []
        var i = 0
        while i < shake.power.count {
            let part = shake.power[i..<min(i + 15, shake.power.count)]
            let points = part.enumerated().map { CHHapticParameterCurve.ControlPoint(relativeTime: Double($0.offset) * step, value: strong($0.element)) }
            curves.append(CHHapticParameterCurve(parameterID: .hapticIntensityControl, controlPoints: points, relativeTime: Double(i) * step))
            i += 15
        }
        return try CHHapticPattern(events: events, parameterCurves: curves)
    }
}
#endif
