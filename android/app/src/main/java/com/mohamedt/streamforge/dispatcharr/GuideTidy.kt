package com.mohamedt.streamforge.dispatcharr

/**
 * Puts a channel's programmes in order so that no two are on at the same time: guides list some
 * twice, or let one run into the next. An end of 0 means the guide doesn't say. (The sync server does
 * the same for playlists: tidyGuide.)
 */
object GuideTidy {
    private const val MINUTE = 60_000L
    private const val UNKNOWN = 30 * MINUTE
    /** The longest guess for a programme without an end, up to the next one. */
    private const val LONGEST = 240 * MINUTE

    fun tidy(list: List<Programme>): List<Programme> {
        val out = ArrayList<Programme>(list.size)
        for (e in list.sortedBy { it.start }) {
            var keep = true
            while (out.isNotEmpty()) {
                val i = out.lastIndex
                val last = out[i]
                if (e.start == last.start) {
                    // Listed twice: the shorter one says more than, say, a block of the whole day.
                    if (e.end != 0L && (last.end == 0L || e.end < last.end)) out[i] = e
                    keep = false
                    break
                }
                if (last.end == 0L) {
                    out[i] = last.copy(end = minOf(e.start, last.start + LONGEST))
                    break
                }
                if (last.end <= e.start) break
                if (e.title.equals(last.title, ignoreCase = true) && e.start - last.start < (last.end - last.start) / 2) {
                    if (e.end > last.end) out[i] = last.copy(end = e.end) // the same one, a little off
                    keep = false
                    break
                }
                if (e.start - last.start >= MINUTE) {
                    out[i] = last.copy(end = e.start)
                    break
                }
                out.removeAt(i)
            }
            if (keep) out.add(e)
        }
        out.lastOrNull()?.let { if (it.end == 0L) out[out.lastIndex] = it.copy(end = it.start + UNKNOWN) }
        return out
    }
}
