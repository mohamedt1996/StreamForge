package com.mohamedt.streamforge.player

import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt

/** What the player holds: stretches of the film in seconds, and their size together. */
class Loaded(val ranges: List<ClosedFloatingPointRange<Double>>, val bytes: Long, val toTheEnd: Boolean)

/**
 * For [SubtitleSync]: which piece of the film to listen to next, and when there is enough to go by.
 * [mostBytes]: the most a piece may weigh, as the player waits while it is written.
 */
class SyncPlan(private val mostBytes: Double = 6e6) {
    class Piece(val from: Double, val to: Double)
    private class Heard(val start: Double, val end: Double, val voice: FloatArray)

    private val heard = ArrayList<Heard>()
    /** Pieces before this one were heard for an earlier decision. */
    private var fresh = 0
    /** Where the last decision was made, or the last attempt given up. */
    private var decidedAt: Double? = null
    /** Seconds of film until the next look: more each time nothing has changed. */
    private var pause = AGAIN
    private var listened = 0.0

    /** Seconds of film heard since the last decision. */
    val progress get() = listened

    fun clear() { heard.clear(); again() }

    /** Another subtitle, or another try: what was heard so far counts for it too. */
    fun again() { fresh = 0; decidedAt = null; listened = 0.0; pause = AGAIN }

    /** Decided here: look again further on, for a subtitle that drifts or was made for another cut. [asBefore]: with the same answer. */
    fun settled(position: Double, asBefore: Boolean = false) {
        pause = if (asBefore) min(pause * 2, LONGEST_PAUSE) else AGAIN
        decidedAt = position; fresh = heard.size; listened = 0.0
    }

    fun wants(position: Double): Boolean {
        decidedAt?.let { if (abs(position - it) < pause) return false else if (listened >= ENOUGH) { settled(position, true); return false } }
        return listened < GIVE_UP || heard.none { abs(it.start - position) < AGAIN }
    }

    /** Null: wait until more is loaded. */
    fun next(position: Double, duration: Double, loaded: Loaded?): Piece? {
        val range = loaded?.ranges?.firstOrNull { position in it.start - 1..it.endInclusive + 1 } ?: return null
        val atEnd = loaded.toTheEnd || duration > 0 && range.endInclusive > duration - 2
        // The film itself needs what the connection brings.
        if (range.endInclusive - position < 10 && !atEnd) return null
        // Nothing is gained by what comes much later.
        val end = min(range.endInclusive, position + 600)
        // In some files the first picture shows a little after where the range says it starts.
        var from = max(range.start + 0.5, position - 60)
        // A piece starts at the keyframe before: half a second more, or the one just heard would come again.
        for (h in heard.sortedBy { it.start }) if (h.start <= from + 1 && h.end + 0.5 > from) from = h.end + 0.5
        val length = min(PIECE, max(4.0, mostBytes / max(1.0, loaded.bytes / max(1.0, loaded.ranges.sumOf { it.endInclusive - it.start }))))
        val left = end - from
        return if (left >= length + 1) Piece(from, from + length) else if (atEnd && left > 5) Piece(from, end) else null
    }

    /** [voice] from [start] on, heard for a piece up to [end]. It may say again, and better, what came before. */
    fun add(start: Double, voice: FloatArray, end: Double) {
        val to = max(end, start + voice.size.toDouble() / HeardVoices.PER_SECOND)
        listened += to - max(start, min(to, heard.filter { it.start <= to && it.end >= start }.maxOfOrNull { it.end } ?: start))
        heard += Heard(start, to, voice)
        // Far more than one decision needs.
        while (heard.size > 120) { heard.removeAt(0); fresh = max(0, fresh - 1) }
    }

    /** What the sound says about this subtitle, when it is clear enough. */
    fun fit(times: SubtitleTimes): SubtitleFit? {
        val last = heard.lastOrNull() ?: return null
        val near = heard.drop(fresh).filter { abs(it.start - last.start) < WINDOW }
        val start = near.minOfOrNull { it.start } ?: return null
        val voice = FloatArray(((near.maxOf { it.end } - start) * HeardVoices.PER_SECOND).toInt() + 1) { Float.NaN }
        for (h in near) {
            val at = ((h.start - start) * HeardVoices.PER_SECOND).toInt()
            for (i in h.voice.indices) if (at + i < voice.size) voice[at + i] = h.voice[i]
        }
        val seconds = voice.count { !it.isNaN() } / HeardVoices.PER_SECOND
        return HeardVoices(start, voice).match(times)?.takeIf { sure(it, seconds) }
    }

    companion object {
        /** Seconds of film listened to at a time. */
        private const val PIECE = 20.0
        private const val WINDOW = 300.0
        /** Seconds of film after which a subtitle that is set is checked again. */
        private const val AGAIN = 480.0
        private const val LONGEST_PAUSE = 1920.0
        private const val ENOUGH = 240.0
        private const val GIVE_UP = 600.0
        /** Closer than this nobody sees a difference. */
        const val SAME = 0.2
        const val WORTH_SAYING = 0.4

        /**
         * Is it clear enough, after so many seconds? The longer, the less chance can do. Measured with real films,
         * their subtitles and those of other films, see scripts/subsync: a wrong guess is worse than none.
         */
        fun sure(fit: SubtitleFit, seconds: Int): Boolean =
            fit.score >= 0.36 && fit.lead * sqrt(seconds.toDouble()) >= 1.5 && fit.margin >= 0.05 && fit.lines >= 12
    }
}
