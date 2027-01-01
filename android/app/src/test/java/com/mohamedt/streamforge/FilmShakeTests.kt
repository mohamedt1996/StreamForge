package com.mohamedt.streamforge

import com.mohamedt.streamforge.player.FilmPulse
import com.mohamedt.streamforge.player.PulseFrame
import com.mohamedt.streamforge.player.PulseReader
import com.mohamedt.streamforge.remote.FilmShake
import java.util.Random
import kotlin.math.log10
import kotlin.math.sin
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class FilmShakeTests {
    /** The levels of a film: voices, and [low] on top of a quiet deep bass. */
    private fun shakes(seconds: Int, low: (Double, Random) -> Double?): List<FilmShake> {
        val dice = Random(3)
        val pulse = FilmPulse()
        return (0 until seconds * 50).flatMap { i ->
            val t = i * 0.02
            pulse.feed(PulseFrame(t, low(t, dice) ?: (-48 + dice.nextGaussian() * 4), -38 + dice.nextGaussian() * 4, -30 + 5 * sin(t * 3) + dice.nextGaussian() * 3))
        }
    }

    /** A blast at [at], loudest at once and gone after about [length] seconds. */
    private fun blast(t: Double, at: Double, length: Double, dice: Random) =
        if (t < at || t > at + length) null else -8 - 16 * (t - at) / length + dice.nextGaussian() * 3

    @Test fun findsABlast() {
        val found = shakes(60) { t, dice -> blast(t, 40.0, 1.5, dice) }
        assertEquals(40.0, found.first().at, 0.13)
        assertTrue(found.first().hit)
        assertTrue(found.drop(1).none { it.hit })
        // One moment, without gaps between its pieces.
        for ((a, b) in found.zipWithNext()) assertEquals(a.at + a.step * a.power.size, b.at, 0.011)
        val end = found.last().let { it.at + it.step * it.power.size }
        assertTrue("$end", end in 40.8..41.8)
        assertTrue(found.flatMap { it.power }.max() > 0.6)
        assertTrue(found.first().power.average() > found.last().power.average())
    }

    @Test fun leavesDrumsNotesAndVoicesAlone() {
        // Half a second apart, each a tenth of a second long.
        assertEquals(emptyList<FilmShake>(), shakes(60) { t, dice -> if (t > 10 && t % 0.5 < 0.1) -12 + dice.nextGaussian() else null })
        // A deep organ: loud, but steady.
        assertEquals(emptyList<FilmShake>(), shakes(60) { t, _ -> if (t > 10 && t % 8 < 5) -19.0 else null })
        assertEquals(emptyList<FilmShake>(), shakes(60) { _, _ -> null })
    }

    @Test fun leavesSongsAlone() {
        // The same deep thuds in loud music: twice a second they are a song, now and then they are blows.
        fun thuds(every: Double): List<FilmShake> {
            val dice = Random(3)
            val pulse = FilmPulse()
            return (0 until 60 * 50).flatMap { i ->
                val t = i * 0.02
                val now = t > 20 && t % every < 0.32
                pulse.feed(PulseFrame(t, (if (now) -13.0 else -40.0) + dice.nextGaussian() * 3, (if (now) -20.0 else -30.0) + dice.nextGaussian() * 3, (if (t > 20) -16.0 else -28.0) + dice.nextGaussian() * 2))
            }.filter { it.at > 26 }
        }
        assertEquals(emptyList<FilmShake>(), thuds(0.5))
        assertTrue(thuds(7.3).count { it.hit } >= 4)
    }

    @Test fun noMomentLastsForever() {
        val found = shakes(120) { t, dice -> if (t > 20) -10 + dice.nextGaussian() * 3 else null }
        val end = found.last().let { it.at + it.step * it.power.size }
        assertTrue("$end", end in 34.0..36.0)
        // It wears off.
        assertTrue(found.last().power.average() < 0.5 * found[3].power.average())
    }

    @Test fun startsAfreshAfterAJump() {
        val dice = Random(5)
        val pulse = FilmPulse()
        fun play(from: Double, seconds: Int, blastAt: Double) = (0 until seconds * 50).flatMap { i ->
            val t = from + i * 0.02
            pulse.feed(PulseFrame(t, blast(t, blastAt, 1.5, dice) ?: -48.0, -38.0, -28.0))
        }
        assertTrue(play(0.0, 30, 29.0).isNotEmpty())
        val after = play(1000.0, 20, 1010.0)
        assertTrue(after.all { it.at >= 1000 })
        assertTrue(after.any { it.at in 1009.9..1010.2 })
    }

    @Test fun aLoneBlastIsNoSong() {
        // Nothing else to hear for a long time: it must not be taken for its own beat.
        for (seed in 0L until 8L) {
            val dice = Random(seed)
            val pulse = FilmPulse()
            val found = (0 until 45 * 50).flatMap { i ->
                val t = i * 0.02
                val b = blast(t, 29.0, 1.5, dice)
                pulse.feed(PulseFrame(t, b ?: -60.0, b?.let { it - 6 + dice.nextGaussian() * 3 } ?: -60.0, b?.let { it - 12 + dice.nextGaussian() * 3 } ?: -60.0))
            }
            assertTrue("$seed: ${found.size}", found.size >= 5)
        }
    }

    @Test fun readsWhatThePlayerMeasures() {
        val frames = ArrayList<PulseFrame>()
        val reader = PulseReader { frames += it }
        // 44.1 kHz in pieces of 1024 samples, as in AAC: 23 ms each. The fourth channel is the subwoofer's.
        for (i in 0 until 5) {
            reader.line("frame:$i    pts:${8_000_000 + i * 186}    pts_time:1000.02")
            for ((c, v) in listOf("-20.0", "-35.5", "-inf", "-20.0").withIndex()) reader.line("lavfi.astats.${c + 1}.RMS_level=$v")
        }
        assertEquals(4, frames.size)
        assertEquals(1000.0, frames[0].time, 1e-9)
        assertEquals(1000.02325, frames[1].time, 1e-9)
        assertEquals(-20 + 10 * log10(2.0), frames[0].low, 1e-6)
        assertEquals(-35.5, frames[0].bass, 1e-6)
        assertTrue(frames[0].mid < -100)
    }

    @Test fun putsShortPiecesTogetherAndSeesJumps() {
        val frames = ArrayList<PulseFrame>()
        val reader = PulseReader { frames += it }
        var pts = 0L
        fun piece(n: Int, level: Double) {
            reader.line("frame:1 pts:$pts pts_time:0")
            for (c in 1..4) reader.line("lavfi.astats.$c.RMS_level=$level")
            pts += n
        }
        // 5 ms each.
        repeat(9) { piece(40, if (it % 2 == 0) -20.0 else -200.0) }
        assertEquals(listOf(0.0, 0.02), frames.map { it.time })
        assertEquals(-23.0, frames[0].mid, 0.02)
        pts = 80_000
        repeat(3) { piece(160, -10.0) }
        assertEquals(listOf(0.0, 0.02, 10.0, 10.02), frames.map { it.time })
    }

    @Test fun travelsAsText() {
        val shake = FilmShake(4, 3121.4004, 0.04, listOf(0.62, 0.884, 1.0, 0.0), true)
        assertEquals("""{"t":"shake","film":4,"at":3121.4,"step":0.04,"power":[62,88,100,0],"hit":true}""", shake.json().toString())
        assertEquals(FilmShake(4, 3121.4, 0.04, listOf(0.62, 0.88, 1.0, 0.0), true), FilmShake.parse(shake.json()))
        fun parse(s: String) = FilmShake.parse(Json.parseToJsonElement(s).jsonObject)
        assertEquals(FilmShake(1, 2.0, 0.1, listOf(1.0, 0.0), false), parse("""{"film":1,"at":2,"step":0.1,"power":[900,-4]}"""))
        assertNull(parse("""{"film":1,"at":2,"step":0,"power":[9]}"""))
        assertNull(parse("""{"film":1,"at":2,"step":0.1,"power":[]}"""))
        assertNull(parse("""{"film":1,"at":2,"step":0.1}"""))
    }

    @Test fun skipsWhatIsOver() {
        val shake = FilmShake(1, 10.0, 0.04, listOf(1.0, 0.8, 0.6, 0.4), true)
        assertEquals(shake, shake.after(-0.5))
        assertEquals(FilmShake(1, 10.04, 0.04, listOf(0.8, 0.6, 0.4), true), shake.after(0.03))
        val late = shake.after(0.09)!!
        assertEquals(10.12, late.at, 1e-9)
        assertEquals(listOf(0.4), late.power)
        assertFalse(late.hit)
        assertNull(shake.after(0.13))
    }

    @Test fun givesTheMotorItsStrength() {
        assertArrayEquals(intArrayOf(255, 166, 0), FilmShake(1, 0.0, 0.04, listOf(1.0, 0.5, 0.0), false).amplitudes(1.0))
        // A blow is felt even where the sound has only begun to rise.
        assertArrayEquals(intArrayOf(119, 56), FilmShake(1, 0.0, 0.04, listOf(0.2, 0.2), true).amplitudes(0.5))
    }
}
