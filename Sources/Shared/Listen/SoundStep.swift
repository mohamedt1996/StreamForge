import Foundation

/// Decides how a sound on this device stays in step with the film on the TV: a small difference is made up by playing
/// a little faster or slower, which nobody hears; a large one by a jump.
struct SoundStep {
    enum Act: Equatable {
        case nothing
        /// Go to where the film is, and this far beyond: that's how long it takes until the jump is heard.
        case jump(beyond: Double)
        /// Times the film's own speed.
        case speed(Double)
    }

    private var errors: [Double] = []
    private var beyond = 0.05
    private var jumpedAt = -Double.infinity
    private var tries = 0
    private var trim = 0.0
    /// How far off the sound was lately, in seconds; positive when it came too late. Nil right after a jump.
    private(set) var off: Double?

    /// The film started, jumped or is another one.
    mutating func begin(at now: Double) -> Act {
        tries = 0
        return jump(now)
    }

    private mutating func jump(_ now: Double) -> Act {
        errors = []
        off = nil
        trim = 0
        jumpedAt = now
        return .jump(beyond: beyond)
    }

    /// `error`: film seconds from what is heard to where the film is. A few times a second.
    mutating func next(error: Double, at now: Double) -> Act {
        // Right after a jump neither the player nor its sound output knows the time well.
        guard now - jumpedAt >= 0.4 else { return .nothing }
        errors.append(error)
        if errors.count > 5 { errors.removeFirst() }
        // Not begun yet: the film goes on, this doesn't. Judged only once both do.
        if now - jumpedAt < 2.5, errors.count > 1, abs(error - errors[errors.count - 2]) > 0.05 { errors = [error] }
        guard errors.count >= 3 else { return .nothing }
        let middle = errors.sorted()[errors.count / 2]
        off = middle
        // What the first jumps miss by, the next ones allow for. Later, a jump would be heard: only when it is really off.
        let fresh = now - jumpedAt < 2.5 && tries < 3
        if abs(middle) > (fresh ? 0.04 : 0.25) {
            if fresh {
                beyond = min(1.5, max(0, beyond + middle))
                tries += 1
            } else {
                tries = 0
            }
            return jump(now)
        }
        let new = abs(middle) < 0.006 ? 0 : min(0.01, max(-0.01, middle / 2.5))
        guard abs(new - trim) > 0.0004 else { return .nothing }
        trim = new
        return .speed(1 + new)
    }
}
