package com.mohamedt.streamforge.player

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.mohamedt.streamforge.core.Episode
import com.mohamedt.streamforge.core.MediaItem
import com.mohamedt.streamforge.core.MediaType
import com.mohamedt.streamforge.core.Store
import com.mohamedt.streamforge.torrent.StartEstimator
import kotlinx.serialization.Serializable

/** What the viewer likes. Kept per device: a phone and a TV usually want different sizes. */
@Serializable
data class SourcePreferences(
    /** Vertical resolution to put first; 0 is the best there is. */
    val quality: Int = 0,
    /** Larger files go last; 0 is no limit. */
    val maxSizeGb: Int = 0,
    /** Language code to put first; empty is any. */
    val language: String = "",
)

/** The source that last played for a title. */
@Serializable
data class LastSource(val signature: String, val addon: String, val resolution: Int, val bingeGroup: String? = null)

@Serializable
internal data class SourceMemory(
    val preferences: SourcePreferences = SourcePreferences(),
    val last: Map<String, LastSource> = emptyMap(),
    val hidden: Map<String, Set<String>> = emptyMap(),
)

/** One row of the menu: a file, and every addon that offers it. */
data class SourceGroup(val source: PlaybackSource, val addons: List<String>)

/** The menu's rows, and those that would likely stall. */
data class SourceShelf(val good: List<SourceGroup>, val weak: List<SourceGroup>)

/** Stays the same when an addon is asked again, unlike [PlaybackSource.id] and expiring links. */
val PlaybackSource.signature: String
    get() = when (val k = kind) {
        is SourceKind.Torrent -> "t:" + k.source.infoHash.lowercase()
        else -> if (id.startsWith("server:") || id.startsWith("xc-ep-")) id else "f:" + (filename ?: title).lowercase() + "|" + (size ?: 0)
    }

/** Pure rules, so they can be tested without a device. */
object SourceRules {
    fun rank(list: List<PlaybackSource>, preferences: SourcePreferences, last: LastSource?, lastOfSeries: LastSource?): List<PlaybackSource> =
        list.sortedByDescending { it.score + bonus(it, preferences, last, lastOfSeries) }

    fun bonus(src: PlaybackSource, p: SourcePreferences, last: LastSource?, lastOfSeries: LastSource?): Double {
        var s = 0.0
        if (last != null && src.signature == last.signature) s += 20_000
        else if (lastOfSeries != null && (lastOfSeries.bingeGroup?.let { it == src.bingeGroup } == true ||
                (src.addonLabel == lastOfSeries.addon && src.resolution == lastOfSeries.resolution))) s += 8_000
        // Files on the viewer's own server often don't say their resolution; they aren't held back for that.
        if (p.quality > 0 && (sameQuality(src.resolution, p.quality) || (src.resolution == 0 && src.cached))) s += 5_000
        if (p.language.isNotEmpty() && src.speaks(p.language)) s += 4_000
        if (p.maxSizeGb > 0 && (src.size ?: 0) > p.maxSizeGb * 1_073_741_824L) s -= 12_000
        return s
    }

    private fun sameQuality(resolution: Int, wanted: Int) = when (wanted) {
        2160 -> resolution >= 2160
        1080 -> resolution in 1080..2159
        else -> resolution in 700..1079
    }

    /** The same file from several addons becomes one row, at the place of its best offer. */
    fun group(list: List<PlaybackSource>): List<SourceGroup> {
        val rows = LinkedHashMap<String, SourceGroup>()
        for (s in list) {
            val key = if (s.isTorrent || (s.size ?: 0) > 0) s.signature else s.id
            val row = rows[key]
            rows[key] = if (row == null) SourceGroup(s, listOf(s.addonLabel)) else row.copy(addons = (row.addons + s.addonLabel).distinct())
        }
        return rows.values.toList()
    }

    fun isWeak(src: PlaybackSource, estimate: StartEstimator.Estimate?): Boolean =
        estimate?.mayBuffer == true || (src.isTorrent && (src.seeders ?: Int.MAX_VALUE) < 3)

    /** Splits off what would likely stall, unless that is all there is. [keep] stays in the main list. */
    fun shelve(groups: List<SourceGroup>, keep: Set<String> = emptySet(), estimate: (PlaybackSource) -> StartEstimator.Estimate?): SourceShelf {
        val (weak, good) = groups.partition { it.source.signature !in keep && isWeak(it.source, estimate(it.source)) }
        return if (good.isEmpty()) SourceShelf(weak, emptyList()) else SourceShelf(good, weak)
    }
}

/** Preferences for the source menu, and what was played or hidden before. */
object SourceChoices {
    private const val FILE = "source-choices.json"
    private const val KEEP = 400
    private var memory by mutableStateOf(Store.load(SourceMemory.serializer(), FILE) ?: SourceMemory())

    val preferences: SourcePreferences get() = memory.preferences

    private fun save(next: SourceMemory) {
        memory = next
        Store.save(SourceMemory.serializer(), next, FILE)
    }

    private fun key(item: MediaItem, ep: Episode?) = if (ep == null) item.id else "${item.id}|${ep.season}:${ep.episode}"

    fun update(change: (SourcePreferences) -> SourcePreferences) = save(memory.copy(preferences = change(memory.preferences)))

    fun last(item: MediaItem, ep: Episode?): LastSource? = memory.last[key(item, ep)]

    fun rank(list: List<PlaybackSource>, item: MediaItem, ep: Episode?): List<PlaybackSource> =
        SourceRules.rank(list, memory.preferences, last(item, ep), if (ep == null) null else memory.last[item.id])

    /** Called once a source really plays. */
    fun played(item: MediaItem, ep: Episode?, src: PlaybackSource) {
        if (item.type != MediaType.MOVIE && item.type != MediaType.SERIES) return
        if (src.kind !is SourceKind.Torrent && (src.kind as? SourceKind.Direct)?.url?.startsWith("http") != true) return
        val entry = LastSource(src.signature, src.addonLabel, src.resolution, src.bingeGroup)
        val keys = setOf(item.id, key(item, ep))
        if (keys.all { memory.last[it] == entry }) return
        // Newest last, so the oldest titles are the ones forgotten.
        val next = LinkedHashMap(memory.last - keys).apply { keys.forEach { put(it, entry) } }
        save(memory.copy(last = next.entries.drop(maxOf(0, next.size - KEEP)).associate { it.toPair() }))
    }

    fun hidden(item: MediaItem, ep: Episode?): Set<String> = memory.hidden[key(item, ep)].orEmpty()

    fun hide(item: MediaItem, ep: Episode?, src: PlaybackSource) {
        val k = key(item, ep)
        val next = memory.hidden + (k to (hidden(item, ep) + src.signature))
        save(memory.copy(hidden = next.entries.drop(maxOf(0, next.size - KEEP)).associate { it.toPair() }))
    }

    fun showHidden(item: MediaItem, ep: Episode?) = save(memory.copy(hidden = memory.hidden - key(item, ep)))
}
