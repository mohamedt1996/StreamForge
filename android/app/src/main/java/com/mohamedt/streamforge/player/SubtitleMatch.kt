package com.mohamedt.streamforge.player

import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt

/** When a subtitle file has words on the screen: pairs of from and to in seconds, in order, without overlaps. */
class SubtitleTimes(val from: DoubleArray, val to: DoubleArray) {
    val size get() = from.size

    companion object {
        private const val CLOCK = """(?:(\d+):)?(\d+):(\d+)[.,](\d+)"""
        private val ARROW = Regex("""$CLOCK\s*-->\s*$CLOCK[^\n]*""")
        private val DIALOGUE = Regex("""^Dialogue:[^,]*,\s*$CLOCK\s*,\s*$CLOCK\s*,(.*)$""")
        private val TAGS = Regex("""<[^>]*>|\{[^}]*\}""")
        /** Sounds, music and who is speaking: nobody says these. */
        private val UNSAID = Regex("""\[[^\]]*\]|\([^)]*\)|[♪♫#][^\n]*""")
        private val ADVERT = Regex("""opensubtitles|www\.|https?:|\.com\b|\.org\b""", RegexOption.IGNORE_CASE)

        /** SubRip, WebVTT or SubStation. Null when it's none of these or there is too little in it. */
        fun parse(file: ByteArray): SubtitleTimes? {
            val text = decode(file).replace("\r\n", "\n").replace('\r', '\n')
            val found = ArrayList<DoubleArray>()
            fun add(g: List<String>, words: String) {
                val a = seconds(g, 1); val b = seconds(g, 5)
                val said = UNSAID.replace(TAGS.replace(words, ""), "")
                if (b - a > 0.1 && b - a < 15 && said.any { it.isLetterOrDigit() || it > '\u007f' } && !ADVERT.containsMatchIn(said)) found += doubleArrayOf(a, b)
            }
            val arrows = ARROW.findAll(text).toList()
            if (arrows.isNotEmpty()) {
                arrows.forEachIndexed { i, m ->
                    // The words end at an empty line, whatever follows.
                    val rest = text.substring(m.range.last + 1, arrows.getOrNull(i + 1)?.range?.first ?: text.length).removePrefix("\n")
                    add(m.groupValues, rest.substringBefore("\n\n"))
                }
            } else {
                // Style, name, three margins and effect come before the words.
                for (line in text.lineSequence()) DIALOGUE.find(line)?.let { m -> add(m.groupValues, m.groupValues[9].split(",", limit = 7).last().replace("\\N", " ")) }
            }
            if (found.size < 20) return null
            found.sortBy { it[0] }
            val joined = ArrayList<DoubleArray>()
            for (c in found) joined.lastOrNull()?.takeIf { c[0] <= it[1] }?.let { it[1] = max(it[1], c[1]) } ?: joined.add(c)
            return SubtitleTimes(DoubleArray(joined.size) { joined[it][0] }, DoubleArray(joined.size) { joined[it][1] })
        }

        private fun seconds(g: List<String>, at: Int): Double =
            (g[at].toDoubleOrNull() ?: 0.0) * 3600 + g[at + 1].toDouble() * 60 + g[at + 2].toDouble() + "0.${g[at + 3]}".toDouble()

        /** Only times and brackets are read, so any alphabet that keeps those in their places will do. */
        private fun decode(b: ByteArray): String = when {
            b.size > 1 && b[0] == 0xFF.toByte() && b[1] == 0xFE.toByte() -> String(b, Charsets.UTF_16LE)
            b.size > 1 && b[0] == 0xFE.toByte() && b[1] == 0xFF.toByte() -> String(b, Charsets.UTF_16BE)
            else -> String(b, Charsets.UTF_8)
        }
    }
}

/**
 * A subtitle's time t belongs at [rate] * t + [shift] in the film. [score]: how well that goes with the voices.
 * [lead]: how much better than anywhere else; [margin]: than at any other speed. [lines]: how much talking says so.
 */
data class SubtitleFit(val shift: Double, val rate: Double, val score: Double = 1.0, val lead: Double = 1.0, val margin: Double = 1.0, val lines: Int = 0) {
    /** What to add to the subtitle's times at this moment of the film, in seconds. */
    fun delayAt(film: Double): Double = film - (film - shift) / rate
}

/**
 * Where voices were heard, [PER_SECOND] values a second from [start] on; NaN where nobody listened yet.
 * Sums from the start make trying one shift a matter of one look-up per subtitle.
 */
class HeardVoices(private val start: Double, voice: FloatArray) {
    private val n = voice.size
    private val count = voice.count { !it.isNaN() }
    private val sums = DoubleArray(n + 1)
    private val heard = DoubleArray(n + 1)
    private val spread: Double
    /** How often somebody starts speaking. */
    private val turns: Int
    private val middle = start + n / 2.0 / PER_SECOND

    init {
        val mean = voice.sumOf { if (it.isNaN()) 0.0 else it.toDouble() } / max(1, count)
        var square = 0.0; var starts = 0; var speaks = false
        for (i in 0 until n) {
            if (!voice[i].isNaN()) { if (voice[i] > 0.5f && !speaks) starts++; speaks = voice[i] > 0.5f }
            val v = if (voice[i].isNaN()) 0.0 else voice[i] - mean
            square += v * v
            sums[i + 1] = sums[i] + v
            heard[i + 1] = heard[i] + if (voice[i].isNaN()) 0.0 else 1.0
        }
        spread = sqrt(square / max(1, count)) + 1e-9
        turns = starts
    }

    private fun at(sum: DoubleArray, time: Double): Double {
        val x = ((time - start) * PER_SECOND).coerceIn(0.0, n.toDouble())
        val i = min(x.toInt(), n - 1)
        return sum[i] + (sum[i + 1] - sum[i]) * (x - i)
    }

    /** How well voices and subtitles go together at this shift: 1 is perfect, 0 is chance. */
    fun score(times: SubtitleTimes, rate: Double, shift: Double): Double {
        if (count == 0) return NONE
        val end = start + n.toDouble() / PER_SECOND
        var k = times.to.binarySearch((start - shift) / rate).let { if (it < 0) -it - 1 else it }
        var voices = 0.0; var shown = 0.0
        while (k < times.size) {
            val a = times.from[k] * rate + shift
            if (a >= end) break
            val b = times.to[k] * rate + shift
            voices += at(sums, b) - at(sums, a)
            shown += at(heard, b) - at(heard, a)
            k++
        }
        val share = shown / count
        val s = sqrt(max(0.0, share - share * share))
        // Hardly ever a subtitle, or always one: that says nothing.
        return if (s < 0.2) NONE else voices / count / s / spread
    }

    /** How many subtitles fall into what was heard. */
    private fun lines(times: SubtitleTimes, rate: Double, shift: Double) = (0 until times.size).count {
        at(heard, times.to[it] * rate + shift) > at(heard, times.from[it] * rate + shift)
    }

    /** The shift, up to a minute either way (half a minute at another speed), and the speed that go best with what was heard. */
    fun match(times: SubtitleTimes): SubtitleFit? {
        if (count == 0) return null
        val steps = (REACH / STEP).toInt()
        val scores = Array(RATES.size) { r ->
            DoubleArray(2 * steps + 1) { if (r > 0 && abs(it - steps) > steps / 2) NONE else score(times, RATES[r], (it - steps) * STEP) }
        }
        var bestRate = 0; var bestAt = 0; var best = NONE
        for (r in RATES.indices) for (i in scores[r].indices) {
            // Another speed has to be clearly better than none.
            val s = scores[r][i] - if (r == 0) 0.0 else 0.02
            if (s > best) { best = s; bestRate = r; bestAt = i }
        }
        if (best <= NONE) return null
        val rate = RATES[bestRate]
        val here = (middle - (bestAt - steps) * STEP) / rate
        // The best of those that mean another place in the subtitle, not the same one a little off.
        var next = NONE
        for (r in RATES.indices) for (i in scores[r].indices)
            if (scores[r][i] > next && abs((middle - (i - steps) * STEP) / RATES[r] - here) > 1) next = scores[r][i]
        var shift = (bestAt - steps) * STEP; var top = scores[bestRate][bestAt]
        for (i in -10..10) {
            val d = (bestAt - steps) * STEP + i * 0.02
            val s = score(times, rate, d)
            if (s > top) { top = s; shift = d }
        }
        // 24 and 23.976 pictures a second are too close to tell apart: one speed here.
        val other = RATES.indices.filter { (it + 1) / 2 != (bestRate + 1) / 2 }.maxOf { r -> scores[r].max() }
        return SubtitleFit(shift, rate, top, top - next, top - other, min(turns, lines(times, rate, shift)))
    }

    companion object {
        const val PER_SECOND = 50
        private const val NONE = -1.0
        private const val STEP = 0.1
        private const val REACH = 60.0
        /** Made for the same film, or for 24, 23.976 or 25 pictures a second when the film has another number. */
        val RATES = doubleArrayOf(1.0, 25.0 / 24, 25025.0 / 24000, 24.0 / 25, 24000.0 / 25025)
    }
}
