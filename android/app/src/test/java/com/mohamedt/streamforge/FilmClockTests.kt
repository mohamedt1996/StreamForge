package com.mohamedt.streamforge

import com.mohamedt.streamforge.remote.FilmClock
import com.mohamedt.streamforge.remote.FilmTime
import java.util.Random
import kotlin.math.abs
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** The same cases are in Tests/FilmClockTests.swift. */
class FilmClockTests {
    private val random = Random(7)

    /** A TV whose clock started at another moment and runs [fast] parts in a million too fast. */
    private class Tv(val fast: Double = 0.0) {
        var zero = 0.0
        var rate = 1.0
        var film = 1
        fun clock(t: Double) = (t * (1 + fast / 1e6) + 12_345.678) * 1000
        fun at(t: Double, error: Double = 0.0) = FilmTime(clock(t), if (rate == 0.0) zero else (t - zero) * rate + error, rate, film)
    }

    /** One question over a network that takes at least 2 ms each way, and now and then much longer. */
    private fun ask(c: FilmClock, tv: Tv, t: Double) {
        fun way() = 0.002 + -Math.log(1 - random.nextDouble()) * 0.006 + if (random.nextInt(20) == 0) 0.15 else 0.0
        val there = way()
        c.feed(tv.at(t + there, (random.nextDouble() - 0.5) * 0.01), t, t + there + way())
    }

    @Test fun followsToWithinAFewMilliseconds() {
        val c = FilmClock(); val tv = Tv(fast = 40.0).apply { zero = -600.0 }
        assertNull(c.position(0.0))
        var t = 100.0
        var worst = 0.0
        for (i in 0 until 120) {
            ask(c, tv, t)
            t += if (i < 8) 0.15 else 1.0
            if (i >= 8) worst = maxOf(worst, abs(c.position(t)!! - (t + 600)))
        }
        assertTrue("$worst", worst < 0.006)
        assertTrue(c.isReady)
        assertEquals(1, c.turns)
        // When it reaches a moment is the same question the other way round.
        assertEquals(t, c.moment(c.position(t)!!)!!, 1e-6)
    }

    @Test fun noticesJumpsPausesAndOtherFilms() {
        val c = FilmClock(); val tv = Tv()
        for (i in 0 until 8) ask(c, tv, i * 0.2)
        assertEquals(10.0, c.position(10.0)!!, 0.01)
        // Ahead by a minute: the first answer after it counts at once.
        tv.zero = -60.0
        ask(c, tv, 11.0)
        assertEquals(72.0, c.position(12.0)!!, 0.02)
        assertEquals(2, c.turns)
        // Stands still.
        tv.rate = 0.0; tv.zero = 75.5
        c.feed(tv.at(15.0), null, 15.001)
        assertEquals(75.5, c.position(99.0)!!, 0.0)
        assertNull(c.moment(80.0))
        assertEquals(3, c.turns)
        ask(c, tv, 16.0)
        assertEquals(3, c.turns)
        // Moved while it stood still.
        tv.zero = 200.0
        ask(c, tv, 17.0)
        assertEquals(4, c.turns)
        // Goes on, faster.
        tv.rate = 1.25; tv.zero = 20.0 - 200.0 / 1.25
        ask(c, tv, 20.0)
        assertEquals(200.0 + 12.5, c.position(30.0)!!, 0.02)
        assertEquals(5, c.turns)
        tv.film = 2
        ask(c, tv, 31.0)
        assertEquals(6, c.turns)
    }

    @Test fun needsAnAnswerToKnowTheTime() {
        val c = FilmClock()
        // What the TV says by itself doesn't tell how far apart the clocks are.
        c.feed(Tv().at(5.0), null, 5.0)
        assertNull(c.position(5.0))
        assertFalse(c.isReady)
        ask(c, Tv(), 6.0)
        assertEquals(7.0, c.position(7.0)!!, 0.2)
    }

    @Test fun readsWhatItWrites() {
        val t = FilmTime(12_345_678.25, 61.5, 1.0, 3)
        assertEquals(t, FilmTime.parse(t.json(1.5)))
        assertEquals(t, FilmTime.parse(t.json(null)))
        assertFalse("at" in t.json(null))
    }
}
