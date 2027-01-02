package com.mohamedt.streamforge

import com.mohamedt.streamforge.sound.FilmScanner
import com.mohamedt.streamforge.sound.FilmTrack
import com.mohamedt.streamforge.sound.Found
import com.mohamedt.streamforge.sound.SoundBlock
import com.mohamedt.streamforge.sound.SoundFile
import com.mohamedt.streamforge.sound.SoundStore
import com.mohamedt.streamforge.sound.SoundTap
import com.mohamedt.streamforge.sound.TextLine
import java.io.File
import java.net.HttpURLConnection
import java.net.Proxy
import java.net.URI
import kotlin.concurrent.thread
import kotlin.math.abs
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** The two films are 4 seconds of a test picture with an English and a French soundtrack and Arabic subtitles. */
class SoundTests {
    private fun film(name: String): ByteArray = javaClass.getResourceAsStream("/sound/$name")!!.readBytes()

    private class Heap : Found {
        var tracks = emptyList<FilmTrack>()
        var scale = 0L
        val blocks = ArrayList<SoundBlock>()
        val lines = ArrayList<TextLine>()
        var jumps = 0
        var refused = false
        override fun tracks(scale: Long, list: List<FilmTrack>) { this.scale = scale; tracks = list }
        override fun block(b: SoundBlock) { blocks += b }
        override fun line(l: TextLine) { lines += l }
        override fun jumped() { jumps++ }
        override fun refused() { refused = true }
        fun of(track: Int) = blocks.filter { it.track == track.toLong() }
    }

    private fun FilmScanner.pass(b: ByteArray, from: Int = 0, to: Int = b.size, step: Int = 977) {
        var at = from
        while (at < to) { val n = minOf(step, to - at); feed(at.toLong(), b, at, n); at += n }
    }

    private fun scan(b: ByteArray, parts: List<IntRange> = listOf(b.indices), step: Int = 977): Heap {
        val heap = Heap()
        val scanner = FilmScanner.of(b, b.size, heap)!!
        for (p in parts) scanner.pass(b, p.first, p.last + 1, step)
        return heap
    }

    private fun told(h: Heap) = h.lines.map { "%.1f %.1f %s".format(java.util.Locale.US, it.time, it.end, it.text) }

    @Test fun picksSoundtracksOutOfMatroska() {
        val h = scan(film("film.mkv"))
        assertEquals(listOf("2 A_AC3 en", "3 A_AAC fr", "4 S_TEXT/UTF8 ar"), h.tracks.map { "${it.number} ${it.codec} ${it.language?.take(2)}" })
        assertEquals(125, h.of(2).size)
        assertEquals(189, h.of(3).size)
        assertEquals(0, h.jumps)
        assertTrue(h.of(2).zipWithNext().all { (a, b) -> abs(b.time - a.time - 0.032) < 0.0011 })
        assertEquals(listOf("0.5 1.2 One <i>line</i>", "2.0 2.8 سطر آخر"), told(h))
        // However the file is cut up on its way, the same comes out.
        for (step in listOf(1, 7, 65536)) assertEquals(h.blocks.map { it.time to it.element.toList() }, scan(film("film.mkv"), step = step).blocks.map { it.time to it.element.toList() })
    }

    @Test fun findsItsWayInTheMiddleOfMatroska() {
        val b = film("film.mkv")
        val all = scan(b)
        val h = scan(b, listOf(0 until 9000, b.size / 3 until b.size))
        assertEquals(1, h.jumps)
        val late = h.of(3).filter { it.time > 2 }
        assertTrue("${late.size}", late.size > 40)
        assertEquals(all.of(3).takeLast(late.size).map { it.element.toList() }, late.map { it.element.toList() })
        assertEquals(all.of(3).takeLast(late.size).map { it.time }, late.map { it.time })
    }

    @Test fun picksSoundtracksOutOfMp4() {
        val b = film("film.mp4")
        // The index is at the end: the player reads the beginning, then that, then the rest.
        val index = String(b, Charsets.ISO_8859_1).lastIndexOf("moov") - 4
        val h = scan(b, listOf(0 until 1000, index until b.size, 40 until index))
        assertEquals(listOf("2 A_AC3 eng", "3 A_AAC fre", "4 tx3g ara"), h.tracks.map { "${it.number} ${it.codec} ${it.language}" })
        assertEquals(125, h.of(2).size)
        val french = h.of(3)
        assertTrue("${french.size}", french.size in 188..189)
        // The first moments a decoder needs to get going aren't part of the film.
        assertEquals(0.0213, french[1].time - french[0].time, 0.002)
        assertEquals(4.0105, french.last().time, 0.002)
        assertEquals(listOf("0.5 1.2 One line", "2.0 2.8 سطر آخر"), told(h))
        // The same sound as in the other file.
        val same = scan(film("film.mkv")).of(3)
        assertArrayEquals(same[100].element.takeLast(40).toByteArray(), french.first { abs(it.time - same[100].time) < 0.005 }.element.takeLast(40).toByteArray())
    }

    @Test fun knowsWhatItCantRead() {
        assertNull(FilmScanner.of("#EXTM3U\n#EXT-X-VERSION:3\n".toByteArray(), 20, Heap()))
        assertNull(FilmScanner.of(ByteArray(188) { if (it == 0) 0x47 else 0 }, 188, Heap()))
        // In pieces that each have an index of their own.
        val pieces = ByteArray(8) + ByteArray(0)
        val h = Heap()
        val b = byteArrayOf(0, 0, 0, 8) + "ftyp".toByteArray() + byteArrayOf(0, 0, 0, 8) + "moof".toByteArray() + pieces
        FilmScanner.of(b, b.size, h)!!.feed(0, b, 0, b.size)
        assertTrue(h.refused)
    }

    @Test fun writesAFileOfItsOwn() {
        val h = scan(film("film.mkv"))
        val track = h.tracks[1]
        val own = SoundFile.start(h.scale, track) + SoundFile.more(h.of(3))
        val again = scan(own)
        assertEquals(listOf(3L), again.tracks.map { it.number })
        assertEquals(h.of(3).map { it.time to it.element.toList() }, again.blocks.map { it.time to it.element.toList() })
    }

    @Test fun phonesReadOnWhileTheFilmPasses() {
        val b = film("film.mkv")
        val store = SoundStore(1 shl 20)
        val scanner = FilmScanner.of(b, b.size, store)!!
        scanner.pass(b, 0, b.size / 2)
        assertEquals(3, store.tracks(0)!!.size)
        assertTrue(store.covers(3, 1.0))
        assertFalse(store.covers(3, 3.9))
        val reader = store.Reader(3, 1.0)
        val got = ArrayList<SoundBlock>()
        val phone = thread { while (true) got += reader.next(3000) ?: break }
        Thread.sleep(50)
        scanner.pass(b, b.size / 2, b.size)
        Thread.sleep(200)
        store.close()
        phone.join()
        assertEquals(scan(b).of(3).filter { it.time >= 0.999 }.map { it.time }, got.map { it.time })
    }

    @Test fun phonesFollowTheFilmElsewhere() {
        val b = film("film.mkv")
        val all = scan(b).of(3)
        val store = SoundStore(1 shl 20)
        val scanner = FilmScanner.of(b, b.size, store)!!
        scanner.pass(b, 0, 9000)
        val from = all.first { it.time > 3 }.time
        // Asked before the player gets there.
        val reader = store.Reader(3, from)
        assertEquals(emptyList<SoundBlock>(), reader.next(0))
        scanner.pass(b, b.size / 2, b.size)
        assertEquals(from, reader.next(0)!!.first().time, 1e-9)
        // Back to the beginning: somebody new starts there, and what was read before doesn't come twice.
        scanner.pass(b, 0, b.size)
        assertEquals(all.first().time, store.Reader(3, 0.0).next(0)!!.first().time, 1e-9)
        assertEquals(emptyList<Double>(), generateSequence { reader.next(0)!!.ifEmpty { null } }.flatten().map { it.time }.zipWithNext().filter { (x, y) -> y <= x }.toList())
        assertEquals("سطر آخر", store.Reader(4, 1.5).lines(0)!!.single().text)
    }

    @Test fun keepsOnlySoMuch() {
        val b = film("film.mkv")
        val store = SoundStore(10_000)
        FilmScanner.of(b, b.size, store)!!.pass(b)
        assertTrue(store.size <= 10_000)
        assertFalse(store.covers(3, 0.5))
        assertTrue(store.covers(3, 3.9))
    }

    @Test fun passesTheFilmOnUnchanged() {
        val b = film("film.mp4")
        val file = File.createTempFile("film", ".mp4").apply { writeBytes(b); deleteOnExit() }
        val tap = SoundTap(file.path, emptyMap(), 1 shl 20)
        try {
            fun get(address: String, range: String?): Pair<Int, ByteArray?> {
                val c = URI(address).toURL().openConnection(Proxy.NO_PROXY) as HttpURLConnection
                range?.let { c.setRequestProperty("Range", it) }
                return c.responseCode to runCatching { c.inputStream.readBytes() }.getOrNull()
            }
            assertArrayEquals(b, get(tap.address, "bytes=0-").second)
            assertArrayEquals(b.copyOfRange(5000, b.size), get(tap.address, "bytes=5000-").second)
            assertEquals(404, get(tap.address.dropLast(1), null).first)
            assertNotNull(tap.store.tracks(1000))
            assertTrue(tap.store.covers(3, 3.0))
        } finally { tap.close() }
        assertFalse(SoundTap.suits("https://h/film/master.m3u8?x=1"))
        assertTrue(SoundTap.suits("https://h/film.mkv"))
    }
}
