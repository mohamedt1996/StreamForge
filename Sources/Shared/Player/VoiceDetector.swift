import Foundation

/// Says how likely somebody is speaking, `HeardVoices.perSecond` times a second, also through music.
/// A very small network looks at the loudness of 20 bands over about a second; `VoiceNet` holds what it learned.
enum VoiceDetector {
    /// Samples a second it listens to.
    static let rate = 8000
    private static let frame = 256
    private static let hop = rate / HeardVoices.perSecond
    private static let bandCount = 20

    private static let window = (0..<frame).map { Float(0.5 - 0.5 * cos(2 * Double.pi * Double($0) / Double(frame))) }
    private static let cosine = (0..<frame / 2).map { Float(cos(2 * Double.pi * Double($0) / Double(frame))) }
    private static let sine = (0..<frame / 2).map { Float(-sin(2 * Double.pi * Double($0) / Double(frame))) }
    private static let reversed = (0..<frame).map { i in (0..<8).reduce(0) { $0 | ((i >> $1) & 1) << (7 - $1) } }

    /// What each frequency adds to each band, 100 to 3900 Hz, evenly spread to the ear.
    private static let bank: [[Float]] = {
        func mel(_ f: Double) -> Double { 2595 * log10(1 + f / 700) }
        let edges = (0..<bandCount + 2).map { 700 * (pow(10, (mel(100) + (mel(3900) - mel(100)) * Double($0) / Double(bandCount + 1)) / 2595) - 1) }
        return (0..<bandCount).map { b in
            var w = (0...frame / 2).map { k -> Double in
                let f = Double(k) * Double(rate) / Double(frame)
                return max(0, min((f - edges[b]) / (edges[b + 1] - edges[b]), (edges[b + 2] - f) / (edges[b + 2] - edges[b + 1])))
            }
            if w.allSatisfy({ $0 == 0 }) { w[Int((edges[b + 1] * Double(frame) / Double(rate)).rounded())] = 1 }
            let sum = w.reduce(0, +)
            return w.map { Float($0 / sum) }
        }
    }()

    /// `sound`: one channel, -1 to 1. The first value is for the first `frame` samples, each next one `hop` later.
    static func listen(_ sound: [Float]) -> [Float] {
        let frames = 1 + (sound.count - frame) / hop
        guard sound.count >= frame, frames >= 50 else { return [] }
        return VoiceNet.run(bands(sound, frames: frames))
    }

    static func bands(_ sound: [Float], frames: Int) -> [[Float]] {
        var out = [[Float]](repeating: [Float](repeating: 0, count: frames), count: bandCount)
        var re = [Float](repeating: 0, count: frame), im = re
        // Two frames at a time, one as the real and one as the imaginary part.
        for f in stride(from: 0, to: frames, by: 2) {
            let a = f * hop, b = f + 1 < frames ? a + hop : a
            for i in 0..<frame { let r = reversed[i]; re[r] = sound[a + i] * window[i]; im[r] = sound[b + i] * window[i] }
            transform(&re, &im)
            for band in 0..<bandCount {
                var first: Float = 0, second: Float = 0
                for (k, w) in bank[band].enumerated() where w != 0 {
                    let m = (frame - k) & (frame - 1)
                    let ar = (re[k] + re[m]) / 2, ai = (im[k] - im[m]) / 2
                    let br = (im[k] + im[m]) / 2, bi = (re[m] - re[k]) / 2
                    first += w * (ar * ar + ai * ai); second += w * (br * br + bi * bi)
                }
                out[band][f] = log(first + 1e-7)
                if f + 1 < frames { out[band][f + 1] = log(second + 1e-7) }
            }
        }
        return out
    }

    /// Fast Fourier transform in place; the input is in bit-reversed order.
    private static func transform(_ re: inout [Float], _ im: inout [Float]) {
        var half = 1
        while half < frame {
            let step = frame / 2 / half
            for at in stride(from: 0, to: frame, by: 2 * half) {
                for j in 0..<half {
                    let c = cosine[j * step], s = sine[j * step], p = at + j, q = p + half
                    let x = re[q] * c - im[q] * s, y = re[q] * s + im[q] * c
                    re[q] = re[p] - x; im[q] = im[p] - y
                    re[p] += x; im[p] += y
                }
            }
            half *= 2
        }
    }

    /// One channel of a sound file, -1 to 1: in surround sound the middle one, where films put the voices.
    static func voiceChannel(wav: Data) -> [Float]? {
        let b = [UInt8](wav)
        func short(_ i: Int) -> Int { Int(b[i]) | Int(b[i + 1]) << 8 }
        func int(_ i: Int) -> Int { short(i) | short(i + 2) << 16 }
        guard b.count >= 68, int(0) == 0x46464952 else { return nil }
        var at = 12, channels = 0, mask = 0
        while at + 8 <= b.count {
            let name = int(at), size = int(at + 4)
            if name == 0x20746d66 { channels = short(at + 10); if size >= 24 { mask = int(at + 28) } }
            if name == 0x61746164 { at += 8; break }
            at += 8 + size
        }
        guard (1...16).contains(channels), at <= b.count else { return nil }
        let n = (b.count - at) / 2 / channels, start = at
        func sample(_ i: Int, _ c: Int) -> Float { Float(Int16(truncatingIfNeeded: short(start + 2 * (i * channels + c)))) / 32768 }
        if channels >= 3, mask & 4 != 0 {
            let middle = (mask & 3).nonzeroBitCount
            var inMiddle = 0.0, inFront = 0.0
            for i in stride(from: 0, to: n, by: 7) { let m = Double(sample(i, middle)), l = Double(sample(i, 0)); inMiddle += m * m; inFront += l * l }
            // Some films leave it empty.
            if inMiddle > inFront / 100 { return (0..<n).map { sample($0, middle) } }
        }
        return (0..<n).map { i in (0..<channels).reduce(Float(0)) { $0 + sample(i, $1) } / Float(channels) }
    }
}

/// Puts pieces that follow each other together: the detector needs to hear about half a minute to know what is usual.
struct Hearing {
    private static let longest = 30
    private(set) var start = 0.0
    private(set) var sound: [Float] = []

    /// `piece` starts at `at` seconds. Returns how likely somebody speaks, and the second from which.
    mutating func hear(at: Double, _ piece: [Float]) -> (start: Double, voice: [Float]) {
        join(at: at, piece)
        return (start, VoiceDetector.listen(sound))
    }

    mutating func join(at: Double, _ piece: [Float]) {
        let rate = VoiceDetector.rate
        var before = sound.isEmpty ? 0 : Int(((at - start) * Double(rate)).rounded())
        if before < 0 || before > sound.count + rate { before = 0 }
        // A moment between two pieces sounds like the one before it.
        if before > sound.count { let old = sound; for i in old.count..<before { sound.append(old[max(0, 2 * old.count - 1 - i)]) } }
        let from = min(before, max(0, before + piece.count - Self.longest * rate))
        sound = Array(sound[from..<before]) + piece
        start = at - Double(before - from) / Double(rate)
    }
}

/// Layers of weighted sums over neighbouring moments, wider with each layer. Learned by scripts/subsync, see there.
enum VoiceNet {
    private struct Layer { let inputs: Int, outputs: Int, width: Int, gap: Int, weights: [Float], offsets: [Float] }

    private static let layers: [Layer] = {
        let bytes = [UInt8](Data(base64Encoded: VoiceWeights.data) ?? Data())
        var at = 0, part = 0
        func take(_ n: Int) -> [Float] {
            defer { at += n; part += 1 }
            return bytes[at..<at + n].map { Float(Int8(bitPattern: $0)) * VoiceWeights.scales[part] }
        }
        let c = VoiceWeights.channels
        var all: [Layer] = []
        for (i, gap) in VoiceWeights.gaps.enumerated() {
            let from = i == 0 ? 20 : c
            let w = take(c * from * 5), o = take(c)
            all.append(Layer(inputs: from, outputs: c, width: 5, gap: gap, weights: w, offsets: o))
        }
        let w = take(c), o = take(1)
        all.append(Layer(inputs: c, outputs: 1, width: 1, gap: 1, weights: w, offsets: o))
        return all
    }()

    /// `bands`: loudness of each band over time. Returns 0 to 1 for each moment.
    static func run(_ bands: [[Float]]) -> [Float] {
        let n = bands[0].count
        // Only changes count, not how loud the film is or how it sounds as a whole.
        var x = bands.map { band -> [Float] in
            let mean = Float(band.reduce(0.0) { $0 + Double($1) } / Double(n))
            return band.map { ($0 - mean) / 3 }
        }
        for (l, layer) in layers.enumerated() {
            x = (0..<layer.outputs).map { o in
                var y = [Float](repeating: layer.offsets[o], count: n)
                var w = o * layer.inputs * layer.width
                y.withUnsafeMutableBufferPointer { y in
                    for i in 0..<layer.inputs {
                        x[i].withUnsafeBufferPointer { from in
                            for k in 0..<layer.width {
                                let g = layer.weights[w], move = (k - layer.width / 2) * layer.gap
                                w += 1
                                let a = max(0, -move), b = min(n, n - move)
                                if a < b { for t in a..<b { y[t] += g * from[t + move] } }
                            }
                        }
                    }
                    if l < layers.count - 1 { for t in 0..<n where y[t] < 0 { y[t] = 0 } }
                }
                return y
            }
        }
        return x[0].map { 1 / (1 + exp(-$0)) }
    }
}
