import Foundation

/// A programme with a start and an end in seconds; an end of 0 means the guide doesn't say.
protocol GuideSlot {
    var slotStart: Double { get }
    var slotEnd: Double { get set }
    var slotTitle: String { get }
}

extension GuideProgramme: GuideSlot {
    var slotStart: Double { start }
    var slotEnd: Double {
        get { stop }
        set { stop = newValue }
    }
    var slotTitle: String { title }
}

extension XCEPGListing: GuideSlot {
    var slotStart: Double { start.timeIntervalSince1970 }
    var slotEnd: Double {
        get { end.timeIntervalSince1970 }
        set { end = Date(timeIntervalSince1970: newValue) }
    }
    var slotTitle: String { title }
}

/// Puts a channel's programmes in order so that no two are on at the same time: guides list some
/// twice, or let one run into the next. (The sync server does the same for playlists: tidyGuide.)
enum GuideTidy {
    private static let unknown: Double = 30 * 60
    /// The longest guess for a programme without an end, up to the next one.
    private static let longest: Double = 4 * 60 * 60

    static func tidy<T: GuideSlot>(_ list: [T]) -> [T] {
        var out: [T] = []
        out.reserveCapacity(list.count)
        for e in list.sorted(by: { $0.slotStart < $1.slotStart }) {
            var keep = true
            while let last = out.last {
                let i = out.count - 1
                if e.slotStart == last.slotStart {
                    // Listed twice: the shorter one says more than, say, a block of the whole day.
                    if e.slotEnd != 0, last.slotEnd == 0 || e.slotEnd < last.slotEnd { out[i] = e }
                    keep = false
                    break
                }
                if last.slotEnd == 0 {
                    out[i].slotEnd = min(e.slotStart, last.slotStart + longest)
                    break
                }
                if last.slotEnd <= e.slotStart { break }
                let into = e.slotStart - last.slotStart
                if into < (last.slotEnd - last.slotStart) / 2, e.slotTitle.caseInsensitiveCompare(last.slotTitle) == .orderedSame {
                    if e.slotEnd > last.slotEnd { out[i].slotEnd = e.slotEnd } // the same one, a little off
                    keep = false
                    break
                }
                if into >= 60 {
                    out[i].slotEnd = e.slotStart
                    break
                }
                out.removeLast()
            }
            if keep { out.append(e) }
        }
        if let last = out.last, last.slotEnd == 0 { out[out.count - 1].slotEnd = last.slotStart + unknown }
        return out
    }
}
