package com.mohamedt.streamforge.player

import com.mohamedt.streamforge.remote.FilmShake
import kotlin.math.abs
import kotlin.math.log10
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow

/**
 * Finds the big moments of a film in how loud its sound is: explosions, heavy blows, engines, thunder. Films keep the
 * loudest sound below 70 Hz for them, far above what is normal in the same film, longer than the beat of a drum, and as
 * noise rather than a note: its loudness flickers from one 20 ms to the next. Loud music misses one of these, or has a
 * steady beat, and shouting isn't that deep.
 * The weights were fitted to films with known moments. It looks [AHEAD] frames ahead, which is why [PulseTap] measures
 * before the sound is heard. Not thread safe.
 */
class FilmPulse {
    /** [even]: the deep bass over three frames. */
    private class Frame(val time: Double, val low: Double) { var even = -120.0 }

    private val frames = ArrayList<Frame>()
    /** How loud voices usually are, learnt slowly; films differ by more than 10 dB. */
    private var normal = -22.0
    private var heard = 0
    private var on = false
    private var length = 0
    private val beat = Beat()
    /** What a steady beat takes off the score, decided before a moment begins. */
    private var song = 0.0
    private var hold = -120.0
    private var tired = false

    private val piece = ArrayList<Double>()
    private var pieceAt = 0.0
    private var step = 0.0
    private var hit = false
    private var struck = false
    private var sinceHit = 1000

    /** Hands out a moment piece by piece. [FilmShake.film] is for the caller to fill in. */
    fun feed(f: PulseFrame): List<FilmShake> {
        val out = ArrayList<FilmShake>(1)
        // The film jumped: what came before is over.
        frames.lastOrNull()?.let { if (f.time - it.time !in 0.005..0.1) { frames.clear(); piece.clear(); hit = false; struck = false; on = false; tired = false } }
        frames += Frame(f.time, f.low)
        beat.feed(f)
        if (f.mid > -50) {
            // Near the level that only a tenth of the sound goes beyond.
            val step = if (heard++ < 3000) 0.03 else 0.012
            normal += if (f.mid > normal) step * 0.9 else -step * 0.1
        }
        val n = frames.size
        if (n >= 3) frames[n - 2].even = 10 * log10((energy(frames[n - 3].low) + energy(frames[n - 2].low) + energy(frames[n - 1].low)) / 3 + 1e-12)
        val i = n - 2 - AHEAD
        if (i < 1) return out
        val power = judge(i)
        sinceHit++
        if (power > 0) {
            // Blows in the middle of a moment are felt one by one.
            if (sinceHit > APART && (i until i + 3).maxOf { frames[it].even } - (max(0, i - 4) until i).minOf { frames[it].even } > BLOW) struck = true
            if (struck && piece.size % 2 == 0) {
                finish(out)
                hit = true
                struck = false
                sinceHit = 0
            }
            if (piece.isEmpty()) { pieceAt = frames[i].time; step = 2 * (frames[i + 1].time - frames[i].time) }
            piece += power
            if (piece.size >= PIECE) finish(out)
        } else {
            finish(out)
            struck = false
        }
        if (n > AHEAD + 60) frames.subList(0, 40).clear()
        return out
    }

    private fun energy(db: Double) = 10.0.pow(db / 10)

    private fun finish(out: MutableList<FilmShake>) {
        if (piece.size >= 2) out += FilmShake(0, pieceAt, step, piece.chunked(2) { it.average() }, hit)
        piece.clear()
        hit = false
    }

    /** 0 to 1: how strongly to shake in frame [i]. */
    private fun judge(i: Int): Double {
        val raw = score(i)
        // Songs are as loud every time; a blast in the middle of one is much louder than what it has had so far.
        if (!on) song = 10 * max(0.0, beat.regular - 0.3) * ((beat.usual + 9 - hold) / 9).coerceIn(0.0, 1.0)
        val score = raw - song
        if (!on) {
            if (tired) { if (score < STAY) tired = false; return 0.0 }
            if (score <= 0) return 0.0
            on = true
            length = 0
        } else {
            length++
            if (score < STAY) { on = false; return 0.0 }
            // No big moment is that long.
            if (length > LONGEST) { on = false; tired = true; return 0.0 }
        }
        val fade = if (length < 200) 1.0 else max(0.35, 1 - (length - 200) / 400.0 * 0.65)
        return ((frames[i].even - 0.33 * (normal + 25) + 26) / 22).coerceIn(0.0, 1.0) * fade
    }

    /** Above 0: a big moment. */
    private fun score(i: Int): Double {
        val next = DoubleArray(AHEAD) { frames[i + it].even }.apply { sort() }
        // Nearly all of the next 0.4 s is at least this loud: a beat of a drum is over by then.
        hold = next[AHEAD * 3 / 10]
        val top = min(20.0, next.last() - normal)
        var flicker = 0.0
        for (j in i until i + AHEAD) flicker += min(10.0, abs(frames[j].low - (frames[j - 1].low + frames[j + 1].low) / 2))
        // Loud against the voices of this film counts most, and how loud it is in itself a little.
        return 0.257 * min(12.0, hold - normal) + 0.098 * hold + 1.162 * min(3.5, flicker / AHEAD) + 0.165 * top - 2.95
    }

    companion object {
        /** 0.4 s. */
        private const val AHEAD = 20
        /** 0.16 s. */
        private const val PIECE = 8
        private const val LONGEST = 750
        /** How much louder within 0.1 s makes a blow, and how many frames lie between two. */
        private const val BLOW = 9.0
        private const val APART = 12
        private const val STAY = -1.2
    }
}

/** The last 10 s. */
internal class Beat {
    /** How regular the beats are: around 0.2 for a battle, 0.5 and more for a song with drums. */
    var regular = 0.0; private set
    /** The deep bass is louder than this only a tenth of the time. */
    var usual = -60.0; private set

    private val last = Array(3) { DoubleArray(SIZE) }
    private var fed = 0

    fun feed(f: PulseFrame) {
        val at = fed++ % SIZE
        last[0][at] = max(-60.0, f.low)
        last[1][at] = max(-60.0, f.bass)
        last[2][at] = max(-60.0, f.mid)
        // Twice a second is enough.
        if (fed % 25 == 0 && fed >= SIZE / 2) {
            usual = last[0].copyOf(min(fed, SIZE)).apply { sort() }.let { it[it.size * 9 / 10] }
            val (low, bass, mid) = last.map(::beats)
            regular = max(repeats(bass), repeats(DoubleArray(bass.size) { low[it] + bass[it] + mid[it] }))
        }
    }

    /** How much louder each frame is than two before. */
    private fun beats(ring: DoubleArray): DoubleArray {
        val n = min(fed, SIZE)
        // Only the louder 25 dB count.
        val floor = (0 until n).maxOf { ring[it] } - 25
        val x = DoubleArray(n) { max(floor, ring[(fed - n + it) % SIZE]) }
        return DoubleArray(n) { if (it == 0 || it == n - 1) 0.0 else (x[it + 1] - x[it - 1]).coerceIn(0.0, 12.0) }
    }

    /** How well the beats fit onto themselves, moved by 0.3 to 2.6 s. */
    private fun repeats(beats: DoubleArray): Double {
        val n = beats.size
        // A song goes on in nearly every second; a lone blast would only be compared with itself.
        val seconds = DoubleArray(n / 50) { k -> (0 until 50).sumOf { beats[k * 50 + it] } }
        if (seconds.count { it >= 0.3 * seconds.average() } < 0.75 * seconds.size) return 0.0
        val s = DoubleArray(n) { i -> ((if (i > 0) beats[i - 1] else 0.0) + beats[i] + (if (i < n - 1) beats[i + 1] else 0.0)) / 3 }
        val mean = s.average()
        for (i in s.indices) s[i] -= mean
        val all = s.sumOf { it * it }
        if (all < 1) return 0.0
        return (15 until 130).maxOf { by ->
            var sum = 0.0
            for (i in by until n) sum += s[i] * s[i - by]
            sum / all * n / (n - by)
        }.coerceAtLeast(0.0)
    }

    private companion object { const val SIZE = 500 }
}
