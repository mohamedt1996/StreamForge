package com.mohamedt.streamforge.sound

import java.io.ByteArrayOutputStream
import java.util.zip.Inflater

/** A soundtrack, or subtitles as text, inside a film's file. [number] is the file's own. */
internal class FilmTrack(
    val number: Long,
    val isText: Boolean,
    val codec: String,
    val language: String?,
    /** How Matroska describes it: the body of a TrackEntry. */
    val entry: ByteArray,
    /** What was done to the data of text: nothing, zlib, or a beginning that was left out. */
    val packing: Packing = Packing.None,
) {
    sealed interface Packing {
        data object None : Packing
        data object Zlib : Packing
        class Prefix(val bytes: ByteArray) : Packing
    }
}

/** A piece of a track: [element] is a whole Matroska block that belongs into a cluster at [tick]. */
internal class SoundBlock(val track: Long, val time: Double, val tick: Long, val element: ByteArray)

/** A line of subtitles; [end] is null when the file doesn't say. */
internal class TextLine(val track: Long, val time: Double, val end: Double?, val text: String)

/** Where a scanner puts what it finds. */
internal interface Found {
    /** ns in a Matroska tick, and every track a phone can use. */
    fun tracks(scale: Long, list: List<FilmTrack>)
    fun block(b: SoundBlock)
    fun line(l: TextLine)
    /** What follows comes from another place of the file. */
    fun jumped()
    /** Not a file whose sound can be told apart from the picture. */
    fun refused()
}

/** Reads along while a film's file passes by, in whatever order the player asks for its parts. */
internal interface FilmScanner {
    /** [offset]: where in the file these bytes are. */
    fun feed(offset: Long, buf: ByteArray, from: Int, len: Int)

    companion object {
        /** By the first bytes of a file; null when its sound can't be told apart from the picture. */
        fun of(start: ByteArray, len: Int, found: Found): FilmScanner? = when {
            len < 12 -> null
            start.u32(0) == 0x1A45DFA3L -> MkvScanner(found)
            String(start, 4, 4, Charsets.ISO_8859_1) in setOf("ftyp", "moov", "mdat", "free", "skip", "wide") -> Mp4Scanner(found)
            else -> null
        }
    }
}

internal fun ByteArray.u8(at: Int): Int = this[at].toInt() and 0xff
internal fun ByteArray.u16(at: Int): Int = (u8(at) shl 8) or u8(at + 1)
internal fun ByteArray.u32(at: Int): Long = (u16(at).toLong() shl 16) or u16(at + 2).toLong()
internal fun ByteArray.u64(at: Int): Long = (u32(at) shl 32) or u32(at + 4)

/** The little of EBML, Matroska's way of writing things down, that is needed here. */
internal object Ebml {
    /** Length of a number that starts with this byte; 0 when none does. */
    fun length(first: Int): Int = if (first == 0) 0 else Integer.numberOfLeadingZeros(first) - 23

    const val UNKNOWN = -1L

    /** A size, without the bit that tells its length; [UNKNOWN] when it says so. */
    fun size(b: ByteArray, at: Int, length: Int): Long {
        var v = (b.u8(at) and ((1 shl (8 - length)) - 1)).toLong()
        var ones = v == ((1 shl (8 - length)) - 1).toLong()
        for (i in 1 until length) { v = (v shl 8) or b.u8(at + i).toLong(); ones = ones && b.u8(at + i) == 0xff }
        return if (ones) UNKNOWN else v
    }

    class Element(val id: Long, val from: Int, val to: Int)

    /** The elements in a part of [b]; stops at the first that doesn't fit. */
    fun children(b: ByteArray, from: Int = 0, to: Int = b.size): List<Element> {
        val out = ArrayList<Element>()
        var at = from
        while (at < to) {
            val idLength = length(b.u8(at))
            if (idLength !in 1..4 || at + idLength >= to) break
            var id = 0L
            for (i in 0 until idLength) id = (id shl 8) or b.u8(at + i).toLong()
            at += idLength
            val sizeLength = length(b.u8(at))
            if (sizeLength == 0 || at + sizeLength > to) break
            val size = size(b, at, sizeLength)
            at += sizeLength
            if (size < 0 || size > to - at) break
            out += Element(id, at, at + size.toInt())
            at += size.toInt()
        }
        return out
    }

    fun number(b: ByteArray, e: Element): Long { var v = 0L; for (i in e.from until e.to) v = (v shl 8) or b.u8(i).toLong(); return v }
    fun text(b: ByteArray, e: Element): String = String(b, e.from, e.to - e.from, Charsets.UTF_8).trimEnd('\u0000')

    // Writing

    fun id(id: Long): ByteArray {
        val n = if (id > 0xFFFFFF) 4 else if (id > 0xFFFF) 3 else if (id > 0xFF) 2 else 1
        return ByteArray(n) { (id shr (8 * (n - 1 - it))).toByte() }
    }

    fun size(size: Long): ByteArray {
        var n = 1
        while (n < 8 && size >= (1L shl (7 * n)) - 1) n++
        return ByteArray(n) { (size shr (8 * (n - 1 - it))).toByte() }.also { it[0] = (it[0].toInt() or (0x80 shr (n - 1))).toByte() }
    }

    fun element(id: Long, vararg body: ByteArray): ByteArray = ByteArrayOutputStream().run {
        write(id(id))
        write(size(body.sumOf { it.size.toLong() }))
        body.forEach(::write)
        toByteArray()
    }

    fun element(id: Long, number: Long): ByteArray {
        var n = 1
        while (n < 8 && number ushr (8 * n) != 0L) n++
        return element(id, ByteArray(n) { (number shr (8 * (n - 1 - it))).toByte() })
    }

    fun element(id: Long, text: String): ByteArray = element(id, text.toByteArray())
    fun element(id: Long, number: Double): ByteArray = element(id, java.nio.ByteBuffer.allocate(8).putDouble(number).array())
}

/** One soundtrack as a Matroska file without an end, which every player can open and read on. */
internal object SoundFile {
    /** What a file begins with. */
    fun start(scale: Long, track: FilmTrack): ByteArray = ByteArrayOutputStream().run {
        write(Ebml.element(0x1A45DFA3, Ebml.element(0x4286, 1), Ebml.element(0x42F7, 1), Ebml.element(0x42F2, 4), Ebml.element(0x42F3, 8),
            Ebml.element(0x4282, "matroska"), Ebml.element(0x4287, 4), Ebml.element(0x4285, 2)))
        // The segment: its size isn't known.
        write(Ebml.id(0x18538067))
        write(byteArrayOf(1, -1, -1, -1, -1, -1, -1, -1))
        write(Ebml.element(0x1549A966, Ebml.element(0x2AD7B1, scale), Ebml.element(0x4D80, "StreamForge"), Ebml.element(0x5741, "StreamForge")))
        write(Ebml.element(0x1654AE6B, Ebml.element(0xAE, track.entry)))
        toByteArray()
    }

    /** The next pieces of it. */
    fun more(blocks: List<SoundBlock>): ByteArray = ByteArrayOutputStream().run {
        var i = 0
        while (i < blocks.size) {
            var end = i + 1
            while (end < blocks.size && blocks[end].tick == blocks[i].tick) end++
            write(Ebml.element(0x1F43B675, Ebml.element(0xE7, blocks[i].tick), *Array(end - i) { n -> blocks[i + n].element }))
            i = end
        }
        toByteArray()
    }
}

/** Matroska and WebM. */
internal class MkvScanner(private val found: Found) : FilmScanner {
    private enum class Doing { ELEMENT, SKIP, PEEK, COLLECT, SEARCH }

    private var doing = Doing.ELEMENT
    private var next = 0L
    private val head = ByteArray(16)
    private var headLength = 0
    private var left = 0L
    private var id = 0L
    private var body = ByteArray(0)
    private var bodyLength = 0
    private var window = 0
    /** Somewhere in the middle of the file: what comes first may not be an element. */
    private var unsure = false

    private var scale = 1_000_000L
    private var tick = 0L
    private val tracks = HashMap<Long, FilmTrack>()

    override fun feed(offset: Long, buf: ByteArray, from: Int, len: Int) {
        if (offset != next) {
            doing = Doing.ELEMENT
            headLength = 0
            unsure = offset != 0L
            found.jumped()
        }
        next = offset + len
        var i = from
        val end = from + len
        while (i < end) when (doing) {
            Doing.SKIP -> {
                val n = minOf(left, (end - i).toLong())
                i += n.toInt()
                left -= n
                if (left == 0L) doing = Doing.ELEMENT
            }
            Doing.COLLECT, Doing.PEEK -> {
                val n = minOf(body.size - bodyLength, end - i)
                System.arraycopy(buf, i, body, bodyLength, n)
                i += n
                bodyLength += n
                if (bodyLength == body.size) if (doing == Doing.PEEK) peeked() else { doing = Doing.ELEMENT; collected() }
            }
            Doing.SEARCH -> {
                window = (window shl 8) or buf.u8(i++)
                if (window == CLUSTER.toInt()) { doing = Doing.ELEMENT; id = CLUSTER; headLength = 4; for (n in 0..3) head[n] = (window ushr (24 - 8 * n)).toByte() }
            }
            Doing.ELEMENT -> { head[headLength++] = buf[i++]; element() }
        }
    }

    private fun search() {
        doing = Doing.SEARCH
        window = 0
        for (n in 0 until headLength) window = (window shl 8) or head.u8(n)
        headLength = 0
    }

    /** Another byte of an element's id and size. */
    private fun element() {
        val idLength = Ebml.length(head.u8(0))
        if (idLength !in 1..4) return search()
        if (headLength < idLength) return
        if (headLength == idLength) {
            id = 0
            for (i in 0 until idLength) id = (id shl 8) or head.u8(i).toLong()
            if (id !in KNOWN || unsure && id !in TOP) search()
            return
        }
        val sizeLength = Ebml.length(head.u8(idLength))
        if (sizeLength == 0) return search()
        if (headLength < idLength + sizeLength) return
        val size = Ebml.size(head, idLength, sizeLength)
        headLength = 0
        unsure = false
        when (id) {
            SEGMENT, CLUSTER -> return
            0xA3L, 0xA0L -> if (size in 4..MOST) {
                left = size
                body = ByteArray(minOf(size, 24).toInt())
                bodyLength = 0
                doing = Doing.PEEK
                return
            }
            INFO, TRACKS, 0xE7L -> if (size in 1..MOST) {
                body = ByteArray(size.toInt())
                bodyLength = 0
                doing = Doing.COLLECT
                return
            }
        }
        if (size < 0) return search()
        if (size > 0) { left = size; doing = Doing.SKIP }
    }

    /** The beginning of a block says which track it is of: the picture goes by without being kept. */
    private fun peeked() {
        val wanted = if (id == 0xA3L) trackOf(body, 0) in tracks else {
            val firstSize = Ebml.length(body.u8(1))
            // Almost always the block itself comes first in its group.
            if (body.u8(0) != 0xA1 || firstSize == 0 || 2 + firstSize > body.size) left < 1_000_000 else trackOf(body, 1 + firstSize) in tracks
        }
        val rest = left - body.size
        if (!wanted) {
            left = rest
            doing = if (rest > 0) Doing.SKIP else Doing.ELEMENT
            return
        }
        body = body.copyOf(left.toInt())
        doing = Doing.COLLECT
        if (rest == 0L) { doing = Doing.ELEMENT; collected() }
    }

    private fun trackOf(b: ByteArray, at: Int): Long {
        val n = Ebml.length(b.u8(at))
        return if (n == 0 || at + n > b.size) -1 else Ebml.size(b, at, n)
    }

    private fun collected() {
        when (id) {
            0xE7L -> tick = Ebml.number(body, Ebml.Element(0, 0, body.size))
            INFO -> Ebml.children(body).firstOrNull { it.id == 0x2AD7B1L }?.let { scale = Ebml.number(body, it).coerceAtLeast(1) }
            TRACKS -> readTracks()
            0xA3L -> block(0, body.size, null)
            0xA0L -> {
                val parts = Ebml.children(body)
                val block = parts.firstOrNull { it.id == 0xA1L } ?: return
                block(block.from, block.to, parts.firstOrNull { it.id == 0x9BL }?.let { Ebml.number(body, it) })
            }
        }
    }

    private fun block(from: Int, to: Int, duration: Long?) {
        val n = Ebml.length(body.u8(from))
        if (n == 0 || from + n + 3 > to) return
        val track = tracks[Ebml.size(body, from, n)] ?: return
        val at = tick + body.u16(from + n).toShort()
        val time = at * scale / 1e9
        if (!track.isText) return found.block(SoundBlock(track.number, time, tick, Ebml.element(id, body)))
        val data = unpack(track, body.copyOfRange(from + n + 3, to)) ?: return
        val text = String(data, Charsets.UTF_8)
        // ReadOrder, Layer, Style, Name, three margins and Effect come before what is said.
        val said = if (track.codec == "S_TEXT/ASS" || track.codec == "S_TEXT/SSA") text.split(",", limit = 9).getOrNull(8) ?: return else text
        found.line(TextLine(track.number, time, duration?.let { time + it * scale / 1e9 }, said))
    }

    private fun unpack(track: FilmTrack, data: ByteArray): ByteArray? = when (val p = track.packing) {
        FilmTrack.Packing.None -> data
        is FilmTrack.Packing.Prefix -> p.bytes + data
        FilmTrack.Packing.Zlib -> runCatching {
            val inflater = Inflater()
            try {
                inflater.setInput(data)
                val out = ByteArrayOutputStream()
                val part = ByteArray(4096)
                while (!inflater.finished() && out.size() < 1_000_000) {
                    val n = inflater.inflate(part)
                    if (n == 0) break
                    out.write(part, 0, n)
                }
                out.toByteArray()
            } finally { inflater.end() }
        }.getOrNull()
    }

    private fun readTracks() {
        val list = ArrayList<FilmTrack>()
        for (e in Ebml.children(body).filter { it.id == 0xAEL }) {
            val parts = Ebml.children(body, e.from, e.to)
            fun part(id: Long) = parts.firstOrNull { it.id == id }
            val number = part(0xD7)?.let { Ebml.number(body, it) } ?: continue
            val type = part(0x83)?.let { Ebml.number(body, it) } ?: continue
            val codec = part(0x86)?.let { Ebml.text(body, it) } ?: continue
            val isText = type == 0x11L && codec.startsWith("S_TEXT/")
            if (type != 2L && !isText) continue
            var packing: FilmTrack.Packing = FilmTrack.Packing.None
            part(0x6D80)?.let { all ->
                val encodings = Ebml.children(body, all.from, all.to)
                val squeezed = encodings.singleOrNull()?.let { one -> Ebml.children(body, one.from, one.to).firstOrNull { it.id == 0x5034L } }
                // Encrypted, or packed twice.
                if (squeezed == null) return@let
                val how = Ebml.children(body, squeezed.from, squeezed.to)
                val algorithm = how.firstOrNull { it.id == 0x4254L }?.let { Ebml.number(body, it) } ?: 0
                packing = if (algorithm == 0L) FilmTrack.Packing.Zlib else
                    FilmTrack.Packing.Prefix(how.firstOrNull { it.id == 0x4255L }?.let { body.copyOfRange(it.from, it.to) } ?: ByteArray(0))
            }
            val language = (part(0x22B59D) ?: part(0x22B59C))?.let { Ebml.text(body, it) } ?: "eng"
            list += FilmTrack(number, isText, codec, language, body.copyOfRange(e.from, e.to), packing)
        }
        tracks.clear()
        list.associateByTo(tracks) { it.number }
        found.tracks(scale, list)
    }

    private companion object {
        const val SEGMENT = 0x18538067L
        const val CLUSTER = 0x1F43B675L
        const val INFO = 0x1549A966L
        const val TRACKS = 0x1654AE6BL
        /** Larger than any block or list of tracks. */
        const val MOST = 64L shl 20
        val TOP = setOf(0x1A45DFA3L, SEGMENT, 0x114D9B74L, INFO, TRACKS, CLUSTER, 0x1C53BB6BL, 0x1941A469L, 0x1043A770L, 0x1254C367L)
        /** Those, what is in a cluster, and filling. */
        val KNOWN = TOP + setOf(0xE7L, 0xA7L, 0xABL, 0xA3L, 0xA0L, 0xAFL, 0x5854L, 0xECL, 0xBFL)
    }
}
