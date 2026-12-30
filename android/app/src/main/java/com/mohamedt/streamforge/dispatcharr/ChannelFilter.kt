package com.mohamedt.streamforge.dispatcharr

import com.mohamedt.streamforge.core.tr
import java.text.Collator
import java.text.Normalizer
import java.util.Locale

/**
 * What Live TV can be narrowed by, besides the group and the name. A sync server says these of the
 * channels of a playlist (PROTOCOL.md §7); for any other source only the quality is known, from the name.
 */
enum class ChannelFacet(val title: String) {
    STATE("Check result"), COUNTRY("Country"), LANGUAGE("Language"), QUALITY("Quality");

    fun values(ch: Channel): List<String> = when (this) {
        STATE -> listOfNotNull(if (ch.state == "failing") "dead" else ch.state)
        COUNTRY -> listOfNotNull(ch.country)
        LANGUAGE -> ch.languages
        QUALITY -> listOfNotNull(ch.quality)
    }

    fun name(value: String): String = when (this) {
        STATE -> when (value) { "ok" -> tr("Works"); "blocked" -> tr("Refused your server"); "dead" -> tr("Not working"); else -> value }
        COUNTRY -> Locale.Builder().runCatching { setRegion(value).build().displayCountry }.getOrDefault(value)
        LANGUAGE -> if (value.length < 4) Locale.forLanguageTag(value).displayLanguage.ifEmpty { value } else value
        QUALITY -> when (value) { "4k" -> "4K"; "fhd" -> "Full HD"; "hd" -> "HD"; "sd" -> "SD"; else -> value }
    }

    /** The order to offer them in: results and qualities as listed here, the rest by name. */
    internal fun sorted(values: Set<String>): List<String> {
        if (this == STATE || this == QUALITY) return values.sortedBy { ORDER.indexOf(it) }
        val collator = Collator.getInstance()
        return values.map { it to name(it) }.sortedWith { a, b -> collator.compare(a.second, b.second) }.map { it.first }
    }

    private companion object {
        val ORDER = listOf("ok", "blocked", "dead", "4k", "fhd", "hd", "sd")
    }
}

data class ChannelFilter(val query: String = "", val picks: Map<ChannelFacet, String> = emptyMap()) {
    class Option(val value: String, val count: Int)

    val active: Boolean get() = picks.isNotEmpty() || query.isNotBlank()

    /** "Egypt · Full HD"; null when nothing is chosen. */
    val summary: String? get() = ChannelFacet.entries.mapNotNull { f -> picks[f]?.let { f.name(it) } }.joinToString(" · ").ifEmpty { null }

    fun pick(facet: ChannelFacet, value: String?) = copy(picks = if (value == null) picks - facet else picks + (facet to value))

    /** The channels left, or those left by everything but one facet. */
    fun apply(list: List<Channel>, except: ChannelFacet? = null): List<Channel> {
        val q = query.trim().lowercase()
        val wanted = picks - setOfNotNull(except)
        if (q.isEmpty() && wanted.isEmpty()) return list
        return list.filter { ch ->
            (q.isEmpty() || ch.name.lowercase().contains(q) || ch.number?.toString() == q) && wanted.all { (f, v) -> v in f.values(ch) }
        }
    }

    /** What a facet offers: only what the rest of the filter leaves, so that no choice comes up empty. */
    fun options(facet: ChannelFacet, list: List<Channel>): List<Option> {
        val counts = HashMap<String, Int>()
        for (ch in apply(list, facet)) for (v in facet.values(ch)) counts[v] = (counts[v] ?: 0) + 1
        picks[facet]?.let { counts.putIfAbsent(it, 0) }
        return facet.sorted(counts.keys).map { Option(it, counts.getValue(it)) }
    }

    /** The facets these channels say something about. */
    fun facets(list: List<Channel>): List<ChannelFacet> = ChannelFacet.entries.filter { f -> f in picks || list.any { f.values(it).isNotEmpty() } }
}

object ChannelQuality {
    private val WORDS = Regex("[^\\p{L}\\p{N}]+")
    private val LEVELS = listOf(
        "4k" to setOf("4k", "8k", "uhd", "2160p", "4320p"),
        "fhd" to setOf("fhd", "fullhd", "1080p", "1080i"),
        "hd" to setOf("hd", "720p", "720i"),
        "sd" to setOf("sd", "576p", "576i", "540p", "480p", "480i", "360p", "240p"),
    )

    /** "4k", "fhd", "hd" or "sd" when a channel's name says so. The sync server reads names the same way (playlist_facts.go). */
    fun of(name: String): String? {
        // Compatibility mapping turns "ᴴᴰ" into "HD".
        val words = Normalizer.normalize(name, Normalizer.Form.NFKC).lowercase(Locale.ROOT).replace("full hd", "fullhd").split(WORDS).toHashSet()
        return LEVELS.firstOrNull { (_, marks) -> marks.any { it in words } }?.first
    }
}
