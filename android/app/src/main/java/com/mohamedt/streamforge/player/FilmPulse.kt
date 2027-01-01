package com.mohamedt.streamforge.player

import com.mohamedt.streamforge.remote.FilmShake
import kotlin.math.abs
import kotlin.math.log10
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow

/**
 * Finds the big moments of a film in how loud its sound is: explosions, heavy blows, engines, thunder. They are loud
 * below 70 Hz against what is normal in this film, come suddenly, last longer than a drum beat, and are noise rather
 * than a note: their loudness flickers from one 20 ms to the next. Loud music and shouting miss one of these.
 * It looks [AHEAD] frames ahead, which is why [PulseTap] measures before the sound is heard. Not thread safe.
 */
class FilmPulse {
    private class Frame(val time: Double, val low: Double, val bass: Double, val mid: Double) { var even = -120.0 }

    private val frames = ArrayList<Frame>()
    /** How loud voices and the rest usually are, learnt slowly; films differ by more than 10 dB. */
    private var normal = -22.0
    private var heard = 0
    private var on = false
    private var length = 0
    private var tired = false

    private val piece = ArrayList<Double>()
    private var pieceAt = 0.0
    private var hit = false

    /** Hands out a moment piece by piece. [FilmShake.film] is for the caller to fill in. */
    fun feed(f: PulseFrame): List<FilmShake> {
        val out = ArrayList<FilmShake>(1)
        frames.lastOrNull()?.let { if (f.time - it.time !in 0.005..0.1) { finish(out); frames.clear(); on = false; tired = false } }
        frames += Frame(f.time, f.low, f.bass, f.mid)
        if (f.mid > -50) {
            val step = if (heard++ < 3000) 0.06 else 0.012
            normal += if (f.mid > normal) step * 0.9 else -step * 0.1
        }
        val n = frames.size
        if (n >= 3) frames[n - 2].even = 10 * log10((energy(frames[n - 3].low) + energy(frames[n - 2].low) + energy(frames[n - 1].low)) / 3 + 1e-12)
        val i = n - 2 - AHEAD
        if (i < 1) return out
        val power = judge(i)
        if (power > 0) {
            if (piece.isEmpty()) pieceAt = frames[i].time
            piece += power
            if (piece.size >= PIECE) finish(out)
        } else finish(out)
        if (n > PAST + AHEAD + 60) frames.subList(0, 40).clear()
        return out
    }

    private fun energy(db: Double) = 10.0.pow(db / 10)

    private fun finish(out: MutableList<FilmShake>) {
        if (piece.size >= 2) out += FilmShake(0, pieceAt, 2 * FRAME, piece.chunked(2) { it.average() }, hit)
        piece.clear()
        hit = false
    }

    private fun sorted(from: Int, to: Int) = DoubleArray(to - from) { frames[from + it].even }.apply { sort() }

    /** 0 to 1: how strongly to shake in frame [i]. */
    private fun judge(i: Int): Double {
        val next = sorted(i, i + AHEAD)
        // Nearly all of the next 0.4 s is at least this loud: a beat of a drum is over by then.
        val loud = next[AHEAD * 3 / 10] - normal
        if (!on) {
            if (tired) { if (loud < STAY) tired = false; return 0.0 }
            if (loud <= LOUD || score(i, next, loud) <= 0) return 0.0
            on = true
            length = 0
            hit = next.last() - frames[max(0, i - 4)].even > 9
        } else {
            length++
            if (loud < STAY) { on = false; return 0.0 }
            // Nothing is a big moment that long.
            if (length > LONGEST) { on = false; tired = true; return 0.0 }
        }
        val fade = if (length < 200) 1.0 else max(0.35, 1 - (length - 200) / 400.0 * 0.65)
        return ((frames[i].even - normal - 1) / 17).coerceIn(0.0, 1.0) * fade
    }

    private fun score(i: Int, next: DoubleArray, loud: Double): Double {
        val before = sorted(max(0, i - PAST), max(1, i - 5))
        val quiet = if (before.size >= 10) before[before.size / 2] else -60.0
        var overBass = 0.0
        var overVoices = 0.0
        var rough = 0.0
        for (j in i until i + AHEAD) {
            val f = frames[j]
            overBass += f.low - f.bass
            overVoices += f.low - f.mid
            rough += min(10.0, abs(f.low - (frames[j - 1].low + frames[j + 1].low) / 2))
        }
        return 1.0 * min(12.0, loud) + 0.15 * min(25.0, next[AHEAD * 3 / 10] - quiet) +
            0.25 * (overBass / AHEAD).coerceIn(-10.0, 10.0) + 0.1 * (overVoices / AHEAD).coerceIn(-10.0, 15.0) +
            3.0 * min(3.5, rough / AHEAD) - 12.0
    }

    companion object {
        const val FRAME = 0.02
        /** 0.4 s, and 4 s of what was before. */
        private const val AHEAD = 20
        private const val PAST = 200
        /** 0.16 s. */
        private const val PIECE = 8
        private const val LONGEST = 750
        private const val LOUD = 1.0
        private const val STAY = -1.0
    }
}
