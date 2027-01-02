package com.mohamedt.streamforge.sound

import java.util.concurrent.TimeUnit
import java.util.concurrent.locks.ReentrantLock
import kotlin.concurrent.withLock

/**
 * The sound of a film that passed by lately, at most [most] bytes of it: about what the player has read ahead.
 * One thread writes, any number of phones read.
 */
internal class SoundStore(private val most: Long) : Found {
    /** [run]: pieces with the same one follow each other in the film without a gap. */
    private class Kept(val run: Int, val block: SoundBlock?, val line: TextLine?) {
        val track get() = block?.track ?: line!!.track
        val time get() = block?.time ?: line!!.time
        val size get() = (block?.element?.size ?: (2 * line!!.text.length)) + 64
    }

    private val lock = ReentrantLock()
    private val changed = lock.newCondition()
    private val kept = ArrayDeque<Kept>()
    /** How many were kept before the first that still is. */
    private var gone = 0L
    private var bytes = 0L
    private var run = 0
    private var closed = false
    private var scale = 1_000_000L
    private var list: List<FilmTrack>? = null
    private var refused = false

    // What the scanner finds

    override fun tracks(scale: Long, list: List<FilmTrack>) = lock.withLock { this.scale = scale; this.list = list; changed.signalAll() }
    override fun block(b: SoundBlock) = keep(Kept(run, b, null))
    override fun line(l: TextLine) = keep(Kept(run, null, l))
    override fun jumped() = lock.withLock { run++; changed.signalAll() }
    override fun refused() = lock.withLock { refused = true; changed.signalAll() }

    private fun keep(k: Kept) = lock.withLock {
        kept.addLast(k)
        bytes += k.size
        while (bytes > most && kept.size > 1) { bytes -= kept.removeFirst().size; gone++ }
        changed.signalAll()
    }

    /** Nothing follows: everybody who waits gives up. */
    fun close() = lock.withLock { closed = true; changed.signalAll() }

    // What phones ask for

    /** The film's tracks; null when this file's sound can't be told apart from the picture, or nothing came in time. */
    fun tracks(withinMs: Long): List<FilmTrack>? = lock.withLock {
        var left = TimeUnit.MILLISECONDS.toNanos(withinMs)
        while (list == null && !refused && !closed && left > 0) left = changed.awaitNanos(left)
        list
    }

    /** What a phone's copy of this track begins with. */
    fun start(track: FilmTrack): ByteArray = SoundFile.start(lock.withLock { scale }, track)

    /** Reads a track on from a moment of the film. */
    inner class Reader(private val track: Long, from: Double) {
        /** Everything before this was read or belongs to another part of the film. */
        private var at = 0L
        private var run = -1
        /** The moment up to which everything was read. */
        private var reached = from - 0.001

        /** The next pieces, waiting for them if need be. Empty when nothing came in time; null when nothing will. */
        fun next(withinMs: Long): List<SoundBlock>? = read(withinMs) { it.block }
        fun lines(withinMs: Long): List<TextLine>? = read(withinMs) { it.line }

        private fun <T : Any> read(withinMs: Long, what: (Kept) -> T?): List<T>? = lock.withLock {
            var left = TimeUnit.MILLISECONDS.toNanos(withinMs)
            while (true) {
                val out = ArrayList<T>()
                var size = 0
                if (run < 0) find()
                if (run >= 0) {
                    if (at < gone) at = gone
                    while (at < gone + kept.size && size < 48_000) {
                        val k = kept[(at - gone).toInt()]
                        if (k.run != run) { if (!carryOn()) break else continue }
                        at++
                        if (k.track != track || k.time <= reached) continue
                        what(k)?.let { out += it; size += k.size }
                        reached = k.time
                    }
                }
                if (out.isNotEmpty()) return out
                if (closed) return null
                if (left <= 0) return out
                left = changed.awaitNanos(left)
            }
            @Suppress("UNREACHABLE_CODE") null
        }

        /** The newest part of the film that holds the moment: [at] is its piece just before it. */
        private fun find() {
            var end = kept.size
            while (end > 0) {
                val r = kept[end - 1].run
                var begin = end
                while (begin > 0 && kept[begin - 1].run == r) begin--
                var first: Double? = null
                var last = 0.0
                for (i in begin until end) if (kept[i].track == track) { last = kept[i].time; if (first == null) first = last }
                // Text comes now and then only: any piece of the film's sound tells where a part of it is.
                if (first == null || isText) for (i in begin until end) { val t = kept[i].time; if (first == null || t < first) first = t; if (t > last) last = t }
                if (first != null && first <= reached + 1 && (last >= reached || r == this@SoundStore.run)) {
                    run = r
                    at = gone + begin
                    return
                }
                end = begin
            }
        }

        private val isText = list?.firstOrNull { it.number == track }?.isText == true

        /** The player went elsewhere in the file and came back to where it left off, or went on from there. */
        private fun carryOn(): Boolean {
            val before = run
            run = -1
            find()
            if (run >= 0 && run != before) return true
            run = before
            return false
        }
    }

    /** Whether a phone could start here at once, or will be able to as the player reads on. */
    fun covers(track: Long, from: Double): Boolean = lock.withLock {
        var end = kept.size
        while (end > 0) {
            val r = kept[end - 1].run
            var first: Double? = null
            var last = 0.0
            while (end > 0 && kept[end - 1].run == r) {
                end--
                if (kept[end].track == track) { if (first == null) last = kept[end].time; first = kept[end].time }
            }
            if (first != null && first <= from + 1 && last >= from) return true
        }
        false
    }

    /** For tests: how much is kept. */
    internal val size: Long get() = lock.withLock { bytes }
}
