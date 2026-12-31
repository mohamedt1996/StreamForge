package com.mohamedt.streamforge.player

import java.net.URI
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

/**
 * What an HLS channel offers. libmpv (ffmpeg) opens every quality of a channel, one after the other,
 * before it shows the first picture, and then plays the best one whatever the connection can carry. On a
 * link with a long way to go (a VPN, Tailscale, mobile data) that takes half a minute. So the app reads the
 * list itself, picks one quality, and gives the player a list with only that one. Same rules as LiveQuality.swift.
 */
class HlsMaster(val variants: List<Variant>, private val renditions: List<Rendition>, val broken: Set<Int> = emptySet()) {
    /** The same list, knowing that these qualities didn't open. */
    fun without(broken: Set<Int>) = HlsMaster(variants, renditions, broken)

    /** [bandwidth] is what it needs in bits per second. */
    data class Variant(val bandwidth: Long, val height: Int?, val hasVideo: Boolean, val groups: Map<String, String>, val line: String, val url: String)
    data class Rendition(val type: String, val group: String, val language: String?, val isDefault: Boolean, val line: String)

    /** The best quality that fits [speed] (bits per second) with some room to spare; the best of all when it isn't known. */
    fun choose(speed: Double?): Int {
        val playable = variants.indices.filter { variants[it].hasVideo && it !in broken }.ifEmpty { variants.indices.filter { variants[it].hasVideo } }.ifEmpty { variants.indices.toList() }
        val fits = if (speed == null) playable else playable.filter { variants[it].bandwidth * ROOM <= speed }
        return fits.maxByOrNull { variants[it].bandwidth } ?: playable.minBy { variants[it].bandwidth }
    }

    /** The next quality down, or null at the lowest. */
    fun below(index: Int): Int? = variants.indices.filter { variants[it].hasVideo == variants[index].hasVideo && variants[it].bandwidth < variants[index].bandwidth && it !in broken }
        .maxByOrNull { variants[it].bandwidth }

    /** What to try when this quality doesn't open: the next ones down, then up. */
    fun insteadOf(index: Int): List<Int> {
        val now = variants[index].bandwidth
        val (down, up) = variants.indices.filter { it != index && variants[it].hasVideo && it !in broken }.partition { variants[it].bandwidth <= now }
        return (down.sortedByDescending { variants[it].bandwidth }.take(3) + up.sortedBy { variants[it].bandwidth }).take(4)
    }

    /**
     * A list with only this quality. Its sound and subtitle tracks stay; each separate sound track is one
     * more thing to open, so on a [slow] link only the one in [language] and the default one do.
     */
    fun only(index: Int, language: String, slow: Boolean): String {
        val v = variants[index]
        val sound = renditions.filter { it.type == "AUDIO" && it.group == v.groups["AUDIO"] }
            .let { all -> if (!slow || all.size <= 2) all else all.filter { it === all.firstOrNull { r -> r.language.matches(language) } || it === (all.firstOrNull { r -> r.isDefault } ?: all[0]) } }
        val others = renditions.filter { (it.type == "SUBTITLES" || it.type == "VIDEO") && it.group == v.groups[it.type] }
        return (listOf("#EXTM3U", "#EXT-X-VERSION:6") + (sound + others).map { it.line } + v.line + v.url).joinToString("\n", postfix = "\n")
    }

    private fun String?.matches(language: String) = this != null && language.isNotEmpty() && substringBefore('-').take(2).equals(language.take(2), true)

    sealed interface Found {
        class Master(val master: HlsMaster) : Found
        /** One quality only: the address read is that of the stream itself. */
        data object Single : Found
    }

    companion object {
        const val ROOM = 1.3

        /** Null for anything that isn't an HLS list, or one that is safer left to the player. */
        fun parse(text: String, base: String): Found? {
            var lines = text.lineSequence().map { it.trim() }.filter { it.isNotEmpty() }.toList()
            if (lines.firstOrNull()?.removePrefix("\uFEFF")?.startsWith("#EXTM3U") != true) return null
            // Without a mark of HLS it is a plain playlist, with addresses of whole streams.
            if (lines.any { it.startsWith("#EXTINF") || it.startsWith("#EXT-X-TARGETDURATION") }) return if (lines.any { it.startsWith("#EXT-X-") }) Found.Single else null
            lines = fillIn(lines, base) ?: return null
            val variants = mutableListOf<Variant>()
            val renditions = mutableListOf<Rendition>()
            var pending: String? = null
            for (line in lines) when {
                line.startsWith("#EXT-X-STREAM-INF:") -> pending = line
                line.startsWith("#EXT-X-MEDIA:") -> {
                    val a = attributes(line.substringAfter(':'))
                    val uri = a["URI"]
                    val absolute = if (uri == null) null else resolve(base, uri) ?: return null
                    renditions += Rendition(a["TYPE"].orEmpty(), a["GROUP-ID"].orEmpty(), a["LANGUAGE"], a["DEFAULT"] == "YES",
                        if (absolute == null) line else line.replace("URI=\"$uri\"", "URI=\"$absolute\""))
                }
                line.startsWith("#") -> Unit
                else -> {
                    val info = pending ?: continue
                    pending = null
                    val a = attributes(info.substringAfter(':'))
                    val peak = a["BANDWIDTH"]?.toLongOrNull() ?: return null
                    // The peak is often far above what the stream really takes.
                    val average = a["AVERAGE-BANDWIDTH"]?.toLongOrNull()?.takeIf { it > 0 }
                    val height = a["RESOLUTION"]?.substringAfter('x', "")?.toIntOrNull()
                    val codecs = a["CODECS"]?.lowercase()
                    variants += Variant(if (average != null) minOf(peak, average * 6 / 5) else peak, height,
                        height != null || codecs == null || VIDEO.any { it in codecs },
                        listOf("AUDIO", "VIDEO", "SUBTITLES").mapNotNull { k -> a[k]?.let { k to it } }.toMap(), info, resolve(base, line) ?: return null)
                }
            }
            return if (variants.isEmpty()) null else Found.Master(HlsMaster(variants, renditions))
        }

        /** Puts the values of the list's own variables in place, which the player can't. Null when one isn't known here. */
        private fun fillIn(lines: List<String>, base: String): List<String>? {
            if (lines.none { it.startsWith("#EXT-X-DEFINE") }) return lines
            var all = lines
            for (line in lines) if (line.startsWith("#EXT-X-DEFINE:")) {
                val a = attributes(line.substringAfter(':'))
                val asked = a["QUERYPARAM"]
                val name = a["NAME"] ?: asked ?: return null
                val value = a["VALUE"] ?: asked?.let { base.toHttpUrlOrNull()?.queryParameter(it) } ?: return null
                all = all.map { it.replace("{\$$name}", value) }
            }
            return all.filterNot { it.startsWith("#EXT-X-DEFINE") }.takeIf { left -> left.none { "{\$" in it } }
        }

        /** A list that holds one stream, so the player doesn't ask for its address twice. */
        fun wrap(url: String) = "#EXTM3U\n#EXT-X-STREAM-INF:BANDWIDTH=1\n$url\n"

        private val VIDEO = listOf("avc", "hvc", "hev", "dvh", "vp0", "vp8", "vp9", "av01", "mp4v")
        private val ATTRIBUTE = Regex("([A-Z0-9-]+)=(\"[^\"]*\"|[^,]*)")

        internal fun attributes(s: String): Map<String, String> = ATTRIBUTE.findAll(s).associate { it.groupValues[1] to it.groupValues[2].trim().trim('"') }

        private fun resolve(base: String, link: String): String? {
            if (link.any { it.isWhitespace() || it == '"' }) return null
            if (link.startsWith("http://", true) || link.startsWith("https://", true)) return link
            return runCatching { URI(base).resolve(link).toString() }.getOrNull()?.takeIf { it.startsWith("http") }
        }

        /**
         * Whether an address may lead to an HLS list. Looking means opening it once more, and some providers
         * allow one connection at a time: addresses that are plainly one endless stream go straight to the player.
         */
        fun mayBeList(url: String): Boolean {
            if (!url.startsWith("http://", true) && !url.startsWith("https://", true)) return false
            if (url.contains("m3u8", true)) return true
            // Dispatcharr's and HDHomeRun's streams have no ending.
            if (url.contains("/proxy/ts/", true) || url.contains("/auto/v", true)) return false
            val last = url.substringBefore('?').substringBefore('#').substringAfter("://").substringAfter('/', "").trimEnd('/').substringAfterLast('/')
            return last.isNotEmpty() && !last.all { it.isDigit() } && last.substringAfterLast('.', "").lowercase() !in STREAMS
        }

        private val STREAMS = setOf("ts", "mp4", "mkv", "flv", "mpd", "mp3", "aac", "ogg", "opus", "m2ts", "webm")
    }
}

/**
 * Decides, once a second, whether a live channel should move to another quality. Down when the picture stops and
 * the connection can't carry this one; up at most once, soon after the start, when a cautious guess was too low.
 */
class LiveJudge(private val master: HlsMaster, var index: Int) {
    private val early = mutableListOf<Double>()
    private val recent = ArrayDeque<Double>()
    private var starved = 0
    private var ticks = 0
    private var moved = false

    /** The connection's speed as last seen, worth remembering; null until it is known. */
    var learned: Double? = null
        private set
    /** [learned] is all the connection has to give, and not just what this quality asked of it. */
    var isLimit = false
        private set

    /** Call when another quality was opened. */
    fun opened(at: Int) {
        index = at
        moved = true
        early.clear(); recent.clear()
        starved = 0; ticks = 0
    }

    /**
     * [speed]: bits per second the player just read, 0 for nothing. [waiting]: it has no picture to show.
     * Returns the quality to change to.
     */
    fun tick(speed: Double, waiting: Boolean, started: Boolean): Int? {
        if (speed > 0) {
            if (early.size < 5) early += speed
            recent.addLast(speed)
            if (recent.size > 5) recent.removeFirst()
        }
        if (started) ticks++
        starved = if (waiting) starved + 1 else 0
        val needs = master.variants[index].bandwidth
        if (starved >= 3 && recent.size >= 3) {
            val now = median(recent)
            if (now < needs * 1.1) {
                learned = now
                isLimit = true
                val lower = master.below(index) ?: return null
                return master.choose(now).takeIf { master.variants[it].bandwidth < needs } ?: lower
            }
        }
        // It reads fast enough by the numbers and still has nothing to show.
        if (starved >= 12 && recent.isNotEmpty()) { starved = 0; return master.below(index) }
        if (started && !waiting && early.size >= 5 && ticks in 3..20) {
            // It plays well, so there is at least room for this quality.
            val seen = maxOf(median(early), needs * HlsMaster.ROOM)
            if (!isLimit) learned = maxOf(learned ?: 0.0, seen)
            if (moved) return null
            moved = true
            return master.choose(seen * 0.8).takeIf { (master.variants[it].height ?: 0) > (master.variants[index].height ?: Int.MAX_VALUE) }
        }
        return null
    }

    private fun median(values: Collection<Double>) = values.sorted()[values.size / 2]
}
