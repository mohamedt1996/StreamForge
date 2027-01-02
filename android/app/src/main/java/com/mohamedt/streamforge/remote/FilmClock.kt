package com.mohamedt.streamforge.remote

import com.mohamedt.streamforge.core.dbl
import com.mohamedt.streamforge.core.int
import kotlin.math.abs
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/**
 * What the TV says about its film: at [now] (ms of the TV's own clock) it was at [position] (s) and went on at
 * [rate] film seconds a second, 0 while it stands still. [film] changes with every title and source.
 */
data class FilmTime(val now: Double, val position: Double, val rate: Double, val film: Int) {
    /** [at]: the phone's question, sent back as it came; null when the TV speaks up by itself. */
    fun json(at: Double?): JsonObject = buildJsonObject {
        put("t", "clock")
        at?.let { put("at", it) }
        put("now", now)
        put("position", position)
        put("rate", rate)
        put("film", film)
    }

    companion object {
        fun parse(o: JsonObject): FilmTime? =
            FilmTime(o.dbl("now") ?: return null, o.dbl("position") ?: return null, o.dbl("rate") ?: return null, o.int("film") ?: return null)
    }
}

/**
 * Where the film on the TV is at any moment of this device's own clock (docs/REMOTE.md, "The film's clock").
 * Times in seconds. Sources/Shared/Remote/FilmClock.swift is the same for Apple devices. Not thread safe.
 */
class FilmClock {
    /** One question and its answer: how long it took, and by how much the TV's clock is ahead of this one. */
    private class Trip(val took: Double, val ahead: Double, val at: Double)

    private val trips = ArrayDeque<Trip>()
    /** When the film would have been at 0, by the TV's clock. One for each answer since it last started or jumped. */
    private val starts = ArrayDeque<Double>()
    private var still = 0.0

    var film: Int? = null; private set
    /** 0 while the film stands still. */
    var rate = 0.0; private set
    /** Goes up when the film starts, stops, jumps or is another one: what was planned ahead no longer holds. */
    var turns = 0; private set

    /** [asked] and [got]: when the question left and the answer arrived, by this device's clock. */
    fun feed(t: FilmTime, asked: Double?, got: Double) {
        if (asked != null && got >= asked) {
            trips.addLast(Trip(got - asked, t.now / 1000 - (asked + got) / 2, got))
            while (trips.size > 32 || got - trips.first().at > 30) trips.removeFirst()
        }
        if (t.film != film || t.rate != rate) {
            film = t.film
            rate = t.rate
            starts.clear()
            turns++
        } else if (rate == 0.0 && abs(t.position - still) > JUMP) turns++
        still = t.position
        if (rate == 0.0) return
        val start = t.now / 1000 - t.position / rate
        if (starts.isNotEmpty() && abs(start - starts.middle()) > JUMP) {
            starts.clear()
            turns++
        }
        starts.addLast(start)
        if (starts.size > 9) starts.removeFirst()
    }

    /** The quickest answer says best how far apart the two clocks are. */
    private val ahead: Double? get() = trips.minByOrNull { it.took }?.ahead

    /** At most this far off because of the network. */
    val uncertainty: Double? get() = trips.minOfOrNull { it.took }?.let { it / 2 }

    /** Enough answers to go by. */
    val isReady: Boolean get() = trips.size >= 4 && film != null

    /** Film seconds at [time], or null before the first answer. */
    fun position(time: Double): Double? {
        if (film == null) return null
        if (rate == 0.0) return still
        return (time + (ahead ?: return null) - starts.middle()) * rate
    }

    /** When the film reaches [position]; null while it stands still. */
    fun moment(position: Double): Double? {
        if (film == null || rate == 0.0) return null
        return position / rate + starts.middle() - (ahead ?: return null)
    }

    private fun Collection<Double>.middle(): Double = sorted().let { (it[(size - 1) / 2] + it[size / 2]) / 2 }

    private companion object {
        /** Further off than this is a jump, not the player's own uncertainty. */
        const val JUMP = 0.12
    }
}
