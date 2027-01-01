package com.mohamedt.streamforge

import com.mohamedt.streamforge.player.HeardVoices
import com.mohamedt.streamforge.player.Hearing
import com.mohamedt.streamforge.player.Loaded
import com.mohamedt.streamforge.player.SubtitleFit
import com.mohamedt.streamforge.player.SubtitleTimes
import com.mohamedt.streamforge.player.SyncPlan
import com.mohamedt.streamforge.player.VoiceDetector
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.Random
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.sin
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SubtitleSyncTests {
    private fun clock(t: Double, comma: String = ",") = "%02d:%02d:%02d%s%03d".format((t / 3600).toInt(), (t / 60).toInt() % 60, t.toInt() % 60, comma, Math.round(t * 1000) % 1000)

    // MARK: Reading subtitles

    @Test fun readsTimesAndLeavesOutWhatNobodySays() {
        val lines = (0 until 30).map { Triple(10.0 + it * 5, 12.5 + it * 5, "مرحبا بك") }.toMutableList()
        lines[3] = lines[3].copy(third = "[door slams]")
        lines[4] = lines[4].copy(third = "<i>♪ la la la ♪</i>")
        lines[5] = lines[5].copy(third = "(SIGHS) <i>Well…</i>")
        lines[6] = lines[6].copy(third = "Downloaded from www.OpenSubtitles.org")
        lines[7] = Triple(44.0, 47.0, "overlaps the one before")
        val srt = lines.mapIndexed { i, (a, b, t) -> "${i + 1}\r\n${clock(a)} --> ${clock(b)}\r\n$t\r\n\r\n" }.joinToString("")
        val times = SubtitleTimes.parse(srt.toByteArray())!!
        // Two sounds and an advertisement are out; the line moved back touches the one that only starts with a sound.
        assertEquals(27, times.size)
        assertEquals(10.0, times.from[0], 1e-6); assertEquals(12.5, times.to[0], 1e-6)
        assertTrue((0 until times.size).none { times.from[it] == 25.0 || times.from[it] == 30.0 || times.from[it] == 40.0 })
        assertTrue((0 until times.size).any { times.from[it] == 35.0 })
        for (i in 1 until times.size) assertTrue(times.from[i] > times.to[i - 1])
        assertEquals(27, SubtitleTimes.parse(byteArrayOf(0xFF.toByte(), 0xFE.toByte()) + srt.toByteArray(Charsets.UTF_16LE))!!.size)
    }

    @Test fun readsTheOtherKindsToo() {
        val vtt = "WEBVTT\n\nSTYLE\n::cue { color: red }\n\n" + (0 until 25).joinToString("") { "${clock(it * 4.0, ".").drop(3)} --> ${clock(it * 4.0 + 2, ".").drop(3)} line:90%\nHello\n\n" }
        assertEquals(25, SubtitleTimes.parse(vtt.toByteArray())!!.size)
        val ass = "[Events]\nFormat: Layer, Start, End, Style, Name, MarginL, MarginR, MarginV, Effect, Text\n" +
            (0 until 25).joinToString("") { "Dialogue: 0,0:00:%02d.50,0:00:%02d.25,Default,,0,0,0,,{\\i1}Hello, you\\Nthere\n".format(it * 2, it * 2 + 1) }
        val times = SubtitleTimes.parse(ass.toByteArray())!!
        assertEquals(25, times.size); assertEquals(2.5, times.from[1], 1e-6); assertEquals(3.25, times.to[1], 1e-6)
        assertNull(SubtitleTimes.parse("<html>Not found</html>".toByteArray()))
        assertNull(SubtitleTimes.parse("1\n00:00:01,000 --> 00:00:02,000\nToo little\n".toByteArray()))
    }

    // MARK: Matching

    private val random = Random(7)
    private val film: SubtitleTimes = run {
        val from = ArrayList<Double>(); val to = ArrayList<Double>(); var t = 0.0
        while (t < 5400) { t += 0.3 + random.nextDouble() * random.nextDouble() * 12; from += t; t += 0.9 + random.nextDouble() * 3; to += t }
        SubtitleTimes(from.toDoubleArray(), to.toDoubleArray())
    }
    /** What a detector that is often wrong hears in the film. */
    private fun heard(from: Double, seconds: Double, gap: ClosedFloatingPointRange<Double>? = null) = FloatArray((seconds * 50).toInt()) { i ->
        val t = from + i / 50.0
        if (gap != null && t in gap) return@FloatArray Float.NaN
        val k = film.to.indexOfFirst { it > t }
        val speaks = k >= 0 && t > film.from[k] + 0.05 && t < film.to[k] - 0.2
        ((if (speaks) 0.75 else 0.25) + 0.35 * random.nextGaussian()).toFloat()
    }
    /** The film's subtitle as it comes when it's early or late, or made for another number of pictures a second. */
    private fun off(shift: Double, rate: Double = 1.0) = SubtitleTimes(DoubleArray(film.size) { (film.from[it] - shift) / rate }, DoubleArray(film.size) { (film.to[it] - shift) / rate })

    @Test fun bringsAShiftedSubtitleBack() {
        for (shift in listOf(0.0, 2.3, -7.75, 41.0, -58.0)) {
            val fit = HeardVoices(1200.0, heard(1200.0, 120.0)).match(off(shift))!!
            assertEquals(shift, fit.delayAt(1260.0), 0.3)
            assertTrue("$shift: $fit", SyncPlan.sure(fit, 120))
        }
    }

    @Test fun bringsAnotherSpeedBack() {
        for (rate in listOf(25025.0 / 24000, 24000.0 / 25025, 25.0 / 24)) {
            val fit = HeardVoices(3000.0, heard(3000.0, 180.0)).match(off(1.5, rate))!!
            assertTrue("$rate: $fit", SyncPlan.sure(fit, 180))
            val right = SubtitleFit(1.5, rate)
            assertEquals(right.delayAt(3090.0), fit.delayAt(3090.0), 0.35)
            // Ten minutes on it is still close: the speed was found too.
            assertEquals(right.delayAt(3690.0), fit.delayAt(3690.0), 1.0)
        }
    }

    @Test fun leavesAnotherFilmsSubtitleAlone() {
        val other = SubtitleTimes(DoubleArray(900) { it * 6.1 + sin(it * 1.7) }, DoubleArray(900) { it * 6.1 + sin(it * 1.7) + 1.5 + abs(sin(it * 0.9)) })
        val fit = HeardVoices(1200.0, heard(1200.0, 240.0)).match(other)!!
        assertFalse("$fit", SyncPlan.sure(fit, 240))
        assertNull(HeardVoices(0.0, FloatArray(100) { Float.NaN }).match(film))
    }

    @Test fun waitsWhileHardlyAnybodySpeaks() {
        val fit = HeardVoices(1200.0, heard(1200.0, 300.0, gap = 1225.0..1500.0)).match(off(2.0))!!
        assertTrue("$fit", fit.lines < 12); assertFalse(SyncPlan.sure(fit.copy(lead = 1.0, margin = 1.0, score = 1.0), 300))
    }

    @Test fun aHoleInWhatWasHeardDoesNoHarm() {
        val fit = HeardVoices(1200.0, heard(1200.0, 200.0, gap = 1250.0..1300.0)).match(off(5.0))!!
        assertEquals(5.0, fit.delayAt(1300.0), 0.3)
    }

    // MARK: What to listen to

    @Test fun listensToWhatIsLoadedAroundTheViewer() {
        val plan = SyncPlan()
        fun loaded(a: Double, b: Double, rate: Double = 250_000.0, end: Boolean = false) = Loaded(listOf(a..b), ((b - a) * rate).toLong(), end)
        // Nothing while the film itself waits for data.
        assertNull(plan.next(1000.0, 6000.0, loaded(990.0, 1005.0)))
        assertNull(plan.next(1000.0, 6000.0, null))
        var piece = plan.next(1000.0, 6000.0, loaded(980.0, 1100.0))!!
        assertEquals(980.5, piece.from, 1e-6); assertEquals(1000.5, piece.to, 1e-6)
        plan.add(979.0, FloatArray(21 * 50), piece.to)
        piece = plan.next(1001.0, 6000.0, loaded(980.0, 1100.0))!!
        // On from there, without hearing the last seconds again.
        assertEquals(1001.0, piece.from, 1e-6)
        // A film of 70 Mbit/s comes in smaller pieces.
        assertEquals(4.0, SyncPlan().next(1000.0, 6000.0, loaded(980.0, 1020.0, 9e6))!!.let { it.to - it.from }, 1e-6)
        // A weak TV writes less at a time.
        assertEquals(12.0, SyncPlan(3e6).next(1000.0, 6000.0, loaded(980.0, 1100.0))!!.let { it.to - it.from }, 1e-6)
        // The rest of a film, however short.
        assertEquals(5990.0, SyncPlan().next(5980.0, 5991.0, loaded(5970.0, 5990.0))!!.to, 1e-6)
    }

    @Test fun looksAgainLaterAndGivesUpInTime() {
        val plan = SyncPlan()
        assertTrue(plan.wants(100.0))
        plan.settled(100.0)
        assertFalse(plan.wants(400.0)); assertTrue(plan.wants(700.0))
        // A second look without an answer ends, and what was found stays.
        repeat(13) { plan.add(700.0 + it * 20, FloatArray(1000), 720.0 + it * 20) }
        assertFalse(plan.wants(720.0)); assertFalse(plan.wants(1300.0)); assertTrue(plan.wants(1700.0))
        // The same answer again and again: looks grow rarer. Another one: back to the start.
        plan.settled(1300.0, asBefore = true); assertFalse(plan.wants(2000.0)); assertTrue(plan.wants(3300.0))
        plan.settled(3300.0); assertTrue(plan.wants(3800.0))
        // What is heard twice counts once.
        val twice = SyncPlan()
        twice.add(0.0, FloatArray(1000), 20.0); twice.add(10.0, FloatArray(1000), 30.0); twice.add(5.0, FloatArray(1000), 25.0)
        assertEquals(30.0, twice.progress, 1e-6)
        // A film whose voices never fit.
        val hopeless = SyncPlan()
        repeat(31) { hopeless.add(it * 20.0, FloatArray(1000), (it + 1) * 20.0) }
        assertFalse(hopeless.wants(300.0))
    }

    // MARK: Hearing

    /** Something like a voice from 4 to 8 s: a buzz with its overtones that comes and goes four times a second. */
    private fun sound(): FloatArray {
        var seed = 1
        return FloatArray(8000 * 12) { i ->
            seed = (seed * 1103515245 + 12345) and 0x7fffffff
            val noise = (seed / 0x7fffffff.toDouble() - 0.5) * 0.01
            val t = i / 8000.0
            val buzz = if (t in 4.0..8.0) (1..20).sumOf { sin(2 * PI * it * (130 * t + 4 * sin(2 * PI * 0.7 * t))) / it } * (0.5 - 0.5 * kotlin.math.cos(2 * PI * 4 * t)) * 0.15 else 0.0
            (noise + buzz).toFloat()
        }
    }

    @Test fun hearsWhatTheReferenceHears() {
        val voice = VoiceDetector.listen(sound())
        assertEquals(1 + (8000 * 12 - 256) / 160, voice.size)
        // From scripts/subsync/export.py, which holds the detector as it was taught.
        for ((i, value) in EXPECTED) assertEquals("at $i", value, voice[i], 0.03f)
    }

    @Test fun hearsTheSameInSmallPieces() {
        val sound = sound(); val whole = VoiceDetector.listen(sound); val hearing = Hearing()
        for (at in 0 until 12 step 4) {
            // Each begins a little late, as between two keyframes.
            val from = at * 8000 + if (at > 0) 1600 else 0
            val (start, voice) = hearing.hear(100.0 + from / 8000.0, sound.copyOfRange(from, (at + 4) * 8000))
            assertEquals(100.0, start, 1e-3)
            if (at == 8) { assertEquals(whole.size, voice.size); assertTrue(voice.indices.count { abs(voice[it] - whole[it]) < 0.2 } > 0.93 * whole.size) }
        }
        // Elsewhere in the film it starts anew, and never holds more than half a minute.
        assertEquals(500.0, hearing.hear(500.0, sound).first, 1e-6)
        hearing.hear(512.0, sound); assertEquals(506.0, hearing.hear(524.0, sound).first, 1e-3)
    }

    @Test fun takesTheMiddleChannelOfSurroundSound() {
        fun wav(channels: Int, mask: Int, n: Int, value: (Int, Int) -> Int): ByteArray {
            val b = ByteBuffer.allocate(68 + n * channels * 2).order(ByteOrder.LITTLE_ENDIAN)
            b.put("RIFF".toByteArray()).putInt(60 + n * channels * 2).put("WAVE".toByteArray()).put("fmt ".toByteArray()).putInt(40)
            b.putShort(0xfffe.toShort()).putShort(channels.toShort()).putInt(8000).putInt(8000 * channels * 2).putShort((channels * 2).toShort()).putShort(16)
            b.putShort(22).putShort(16).putInt(mask).put(ByteArray(16)).put("data".toByteArray()).putInt(n * channels * 2)
            for (i in 0 until n) for (c in 0 until channels) b.putShort(value(i, c).toShort())
            return b.array()
        }
        assertEquals(0.5f, VoiceDetector.voiceChannel(wav(6, 0x60f, 100) { _, c -> if (c == 2) 16384 else 3277 })!![50], 1e-3f)
        // An empty middle: everything together.
        assertEquals(0.5f * 2 / 6, VoiceDetector.voiceChannel(wav(6, 0x60f, 100) { _, c -> if (c < 2) 16384 else 0 })!![50], 1e-3f)
        assertEquals(0.25f, VoiceDetector.voiceChannel(wav(2, 3, 100) { _, c -> if (c == 0) 16384 else 0 })!![50], 1e-3f)
        assertEquals(100, VoiceDetector.voiceChannel(wav(1, 4, 100) { _, _ -> 1 })!!.size)
        assertNull(VoiceDetector.voiceChannel(ByteArray(10)))
    }

    private companion object {
        val EXPECTED = mapOf(20 to 0.026f, 100 to 0.015f, 150 to 0.016f, 190 to 0.022f, 210 to 0.819f, 250 to 0.957f, 300 to 0.928f, 330 to 0.943f, 370 to 0.976f, 395 to 0.986f, 420 to 0.029f, 500 to 0.016f, 580 to 0.016f)
    }
}
