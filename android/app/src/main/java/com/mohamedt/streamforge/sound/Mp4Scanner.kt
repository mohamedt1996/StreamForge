package com.mohamedt.streamforge.sound

import java.io.ByteArrayOutputStream

/** MP4 and MOV. Where every piece of sound is stands in one place of the file, which the player reads first. */
internal class Mp4Scanner(private val found: Found) : FilmScanner {
    private class Box(val type: String, val from: Int, val to: Int)

    /** The pieces of one track in the order of the file. */
    private inner class Samples(val track: FilmTrack, val offsets: LongArray, val sizes: IntArray, val times: DoubleArray, val ends: DoubleArray) {
        private var at = -1
        private var part = ByteArray(0)
        private var filled = 0

        fun feed(offset: Long, buf: ByteArray, from: Int, len: Int) {
            val end = offset + len
            if (at >= 0) {
                if (offset == offsets[at] + filled) {
                    val n = minOf(part.size - filled, len)
                    System.arraycopy(buf, from, part, filled, n)
                    filled += n
                    if (filled < part.size) return
                    emit(at, part)
                }
                at = -1
            }
            var i = offsets.binarySearch(offset).let { if (it < 0) -it - 1 else it }
            while (i < offsets.size && offsets[i] < end) {
                val begins = (offsets[i] - offset).toInt()
                val n = minOf(sizes[i], len - begins)
                val data = ByteArray(sizes[i])
                System.arraycopy(buf, from + begins, data, 0, n)
                if (n < sizes[i]) { at = i; part = data; filled = n; return }
                emit(i, data)
                i++
            }
        }

        private fun emit(i: Int, data: ByteArray) {
            if (track.isText) {
                if (data.size < 2) return
                val said = String(data, 2, minOf(data.u16(0), data.size - 2), Charsets.UTF_8)
                if (said.isNotBlank()) found.line(TextLine(track.number, times[i], ends[i], said))
                return
            }
            val tick = Math.round(times[i] * 1e9 / SCALE)
            // One cluster for each: then no piece has to say how far it is from the cluster's own time.
            if (tick >= 0) found.block(SoundBlock(track.number, times[i], tick, Ebml.element(0xA3, Ebml.size(track.number), byteArrayOf(0, 0, 0x80.toByte()), data)))
        }
    }

    private var next = 0L
    /** Where the next box at the top of the file begins. */
    private var boxAt = 0L
    private val head = ByteArray(16)
    private var headLength = 0
    private var index: ByteArray? = null
    private var indexLength = 0
    private var samples: List<Samples> = emptyList()
    private var done = false

    override fun feed(offset: Long, buf: ByteArray, from: Int, len: Int) {
        // The player leaves out small parts it doesn't need, such as sound in another language.
        if (offset != next && (offset < next || offset - next > 2 shl 20)) found.jumped()
        next = offset + len
        if (!done) lookForIndex(offset, buf, from, len)
        for (s in samples) s.feed(offset, buf, from, len)
    }

    private fun lookForIndex(offset: Long, buf: ByteArray, from: Int, len: Int) {
        var at = offset
        val end = offset + len
        while (!done) {
            val needed = boxAt + headLength + indexLength
            if (needed < at || needed >= end) return
            at = needed
            val i = from + (at - offset).toInt()
            val wanted = index
            if (wanted != null) {
                val n = minOf(wanted.size - indexLength, (end - at).toInt())
                System.arraycopy(buf, i, wanted, indexLength, n)
                indexLength += n
                if (indexLength == wanted.size) { done = true; index = null; runCatching { read(wanted) }.onFailure { found.refused() } }
                continue
            }
            head[headLength++] = buf[i]
            if (headLength < 8) continue
            val long = head.u32(0) == 1L
            if (long && headLength < 16) continue
            val size = if (long) head.u64(8) else head.u32(0)
            when (String(head, 4, 4, Charsets.ISO_8859_1)) {
                "moov" -> {
                    if (size < headLength || size > 64 shl 20) { done = true; return found.refused() }
                    index = ByteArray((size - headLength).toInt())
                    indexLength = 0
                    continue
                }
                // In pieces that each have an index of their own.
                "moof" -> { done = true; return found.refused() }
            }
            // To the end of the file, or nonsense.
            if (size < 8) { done = true; return found.refused() }
            boxAt += size
            headLength = 0
        }
    }

    private fun boxes(b: ByteArray, from: Int, to: Int): List<Box> {
        val out = ArrayList<Box>()
        var at = from
        while (at + 8 <= to) {
            var size = b.u32(at)
            var head = 8
            if (size == 1L && at + 16 <= to) { size = b.u64(at + 8); head = 16 }
            if (size == 0L) size = (to - at).toLong()
            if (size < head || size > to - at) break
            out += Box(String(b, at + 4, 4, Charsets.ISO_8859_1), at + head, at + size.toInt())
            at += size.toInt()
        }
        return out
    }

    private fun read(b: ByteArray) {
        val top = boxes(b, 0, b.size)
        if (top.any { it.type == "mvex" }) return found.refused()
        val movie = top.first { it.type == "mvhd" }
        val movieScale = b.u32(movie.from + if (b.u8(movie.from) == 1) 20 else 12).coerceAtLeast(1)
        val all = top.filter { it.type == "trak" }.mapNotNull { runCatching { track(b, it, movieScale) }.getOrNull() }
        found.tracks(SCALE, all.map { it.track })
        samples = all
    }

    private fun track(b: ByteArray, trak: Box, movieScale: Long): Samples? {
        fun List<Box>.one(type: String) = firstOrNull { it.type == type }
        val parts = boxes(b, trak.from, trak.to)
        val header = parts.one("tkhd") ?: return null
        val number = b.u32(header.from + if (b.u8(header.from) == 1) 20 else 12)
        val media = parts.one("mdia")?.let { boxes(b, it.from, it.to) } ?: return null
        val kind = media.one("hdlr")?.let { String(b, it.from + 8, 4, Charsets.ISO_8859_1) }
        if (kind != "soun" && kind != "sbtl" && kind != "text") return null
        val mediaHeader = media.one("mdhd") ?: return null
        val long = b.u8(mediaHeader.from) == 1
        val scale = b.u32(mediaHeader.from + if (long) 20 else 12).coerceAtLeast(1)
        val code = b.u16(mediaHeader.from + if (long) 32 else 20)
        val language = String(CharArray(3) { (((code shr (10 - 5 * it)) and 31) + 0x60).toChar() }).takeIf { l -> l.all { it in 'a'..'z' } && l != "und" }
        val table = media.one("minf")?.let { boxes(b, it.from, it.to) }?.one("stbl")?.let { boxes(b, it.from, it.to) } ?: return null
        val what = table.one("stsd")?.let { boxes(b, it.from + 8, it.to) }?.firstOrNull() ?: return null
        val track = (if (kind == "soun") sound(b, what, number, language) else
            if (what.type == "tx3g") FilmTrack(number, true, "tx3g", language, ByteArray(0)) else null) ?: return null

        val sizeBox = table.one("stsz") ?: return null
        val same = b.u32(sizeBox.from + 4).toInt()
        val count = b.u32(sizeBox.from + 8).toInt()
        val sizes = IntArray(count) { if (same > 0) same else b.u32(sizeBox.from + 12 + 4 * it).toInt() }

        // Where each chunk begins, and how many pieces are in it.
        val wide = table.one("co64")
        val chunkBox = wide ?: table.one("stco") ?: return null
        val chunks = b.u32(chunkBox.from + 4).toInt()
        val offsets = LongArray(count)
        table.one("stsc")?.let { box ->
            val rows = b.u32(box.from + 4).toInt()
            var row = 0
            var sample = 0
            for (chunk in 0 until chunks) {
                while (row + 1 < rows && b.u32(box.from + 8 + 12 * (row + 1)) <= chunk + 1) row++
                var at = if (wide != null) b.u64(chunkBox.from + 8 + 8 * chunk) else b.u32(chunkBox.from + 8 + 4 * chunk)
                repeat(b.u32(box.from + 12 + 12 * row).toInt()) { if (sample < count) { offsets[sample] = at; at += sizes[sample]; sample++ } }
            }
            if (sample < count) return null
        } ?: return null

        // Sound may begin later than the picture, or leave out its first moments.
        var shift = 0.0
        parts.one("edts")?.let { boxes(b, it.from, it.to) }?.one("elst")?.let { box ->
            val longEdits = b.u8(box.from) == 1
            val row = if (longEdits) 20 else 12
            for (i in 0 until b.u32(box.from + 4).toInt()) {
                val at = box.from + 8 + row * i
                val length = if (longEdits) b.u64(at) else b.u32(at)
                val start = if (longEdits) b.u64(at + 8) else b.u32(at + 4).toInt().toLong()
                if (start < 0) { shift += length.toDouble() / movieScale; continue }
                shift -= start.toDouble() / scale
                break
            }
        }
        val times = DoubleArray(count)
        val ends = DoubleArray(count)
        table.one("stts")?.let { box ->
            var sample = 0
            var at = 0L
            for (i in 0 until b.u32(box.from + 4).toInt()) {
                val step = b.u32(box.from + 12 + 8 * i)
                repeat(b.u32(box.from + 8 + 8 * i).toInt()) { if (sample < count) { times[sample] = at.toDouble() / scale + shift; at += step; ends[sample] = at.toDouble() / scale + shift; sample++ } }
            }
        } ?: return null

        if ((1 until count).any { offsets[it] < offsets[it - 1] }) {
            val order = (0 until count).sortedBy { offsets[it] }
            return Samples(track, LongArray(count) { offsets[order[it]] }, IntArray(count) { sizes[order[it]] }, DoubleArray(count) { times[order[it]] }, DoubleArray(count) { ends[order[it]] })
        }
        return Samples(track, offsets, sizes, times, ends)
    }

    /** A soundtrack in Matroska's words; null for a format that isn't known here. */
    private fun sound(b: ByteArray, e: Box, number: Long, language: String?): FilmTrack? {
        val version = b.u16(e.from + 8)
        val channels = b.u16(e.from + 16).coerceIn(1, 32)
        val rate = b.u32(e.from + 24) shr 16
        var inside = boxes(b, e.from + 28 + if (version == 1) 16 else if (version == 2) 36 else 0, e.to)
        // QuickTime puts it one step deeper.
        inside.firstOrNull { it.type == "wave" }?.let { inside = boxes(b, it.from, it.to) }
        fun box(type: String) = inside.firstOrNull { it.type == type }?.let { b.copyOfRange(it.from, it.to) }
        var setup: ByteArray? = null
        var delay = 0L
        val codec = when (e.type) {
            "mp4a" -> {
                val (type, config) = descriptor(box("esds") ?: return null) ?: return null
                when (type) {
                    0x40, 0x66, 0x67, 0x68 -> { setup = config ?: return null; "A_AAC" }
                    0x69, 0x6B -> "A_MPEG/L3"
                    0xA5 -> "A_AC3"
                    0xA6 -> "A_EAC3"
                    0xA9, 0xAA, 0xAB, 0xAC -> "A_DTS"
                    else -> return null
                }
            }
            ".mp3" -> "A_MPEG/L3"
            "ac-3" -> "A_AC3"
            "ec-3" -> "A_EAC3"
            "dtsc", "dtse", "dtsh", "dtsl" -> "A_DTS"
            "mlpa" -> "A_TRUEHD"
            "alac" -> { setup = box("alac")?.drop(4)?.toByteArray() ?: return null; "A_ALAC" }
            "fLaC" -> { setup = "fLaC".toByteArray() + (box("dfLa")?.drop(4)?.toByteArray() ?: return null); "A_FLAC" }
            "Opus" -> {
                val d = box("dOps")?.takeIf { it.size >= 11 } ?: return null
                // The same facts, but the other way round and with a name in front.
                setup = ByteArrayOutputStream().run {
                    write("OpusHead".toByteArray())
                    write(1)
                    write(d.u8(1))
                    write(byteArrayOf(d[3], d[2], d[7], d[6], d[5], d[4], d[9], d[8]))
                    write(d, 10, d.size - 10)
                    toByteArray()
                }
                delay = d.u16(2) * 1_000_000_000L / 48_000
                "A_OPUS"
            }
            else -> return null
        }
        val entry = ByteArrayOutputStream().apply {
            write(Ebml.element(0xD7, number))
            write(Ebml.element(0x73C5, number))
            write(Ebml.element(0x83, 2))
            write(Ebml.element(0x9C, 0))
            write(Ebml.element(0x22B59C, language ?: "und"))
            write(Ebml.element(0x86, codec))
            setup?.let { write(Ebml.element(0x63A2, it)) }
            if (delay > 0) { write(Ebml.element(0x56AA, delay)); write(Ebml.element(0x56BB, 80_000_000)) }
            write(Ebml.element(0xE1, Ebml.element(0xB5, if (rate > 0) rate.toDouble() else 48_000.0), Ebml.element(0x9F, channels.toLong())))
        }.toByteArray()
        return FilmTrack(number, false, codec, language, entry)
    }

    /** What an esds box says: the kind of sound, and how to set up its decoder. */
    private fun descriptor(b: ByteArray): Pair<Int, ByteArray?>? {
        var at = 4
        var type = -1
        while (at < b.size) {
            val tag = b.u8(at++)
            var size = 0
            do { if (at >= b.size) return null; val n = b.u8(at++); size = (size shl 7) or (n and 127) } while (n >= 128)
            when (tag) {
                3 -> { val flags = b.u8(at + 2); at += 3; if (flags and 0x80 != 0) at += 2; if (flags and 0x40 != 0) at += 1 + b.u8(at); if (flags and 0x20 != 0) at += 2 }
                4 -> { type = b.u8(at); at += 13 }
                5 -> return type to b.copyOfRange(at, minOf(b.size, at + size))
                else -> at += size
            }
        }
        return if (type < 0) null else type to null
    }

    private companion object {
        /** ns in a tick: fine enough for every sampling rate to sound right. */
        const val SCALE = 100_000L
    }
}
