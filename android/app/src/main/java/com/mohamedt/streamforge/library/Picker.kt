package com.mohamedt.streamforge.library

import com.mohamedt.streamforge.core.MediaItem
import com.mohamedt.streamforge.core.MediaType
import com.mohamedt.streamforge.core.tr
import kotlin.random.Random

/** What to look for on the "Pick something for me" page. */
enum class PickKind(val title: String, val types: Set<MediaType>) {
    ANY("Anything", setOf(MediaType.MOVIE, MediaType.SERIES)),
    MOVIE("Movies", setOf(MediaType.MOVIE)),
    SERIES("Series", setOf(MediaType.SERIES)),
}

/** A mood is a few genres, in words the catalogs use, and TMDB's genre numbers for films and series. */
enum class PickMood(val title: String, val words: List<String>, val movieIds: String, val seriesIds: String) {
    ANY("Any mood", emptyList(), "", ""),
    FUNNY("Funny", listOf("comedy"), "35", "35"),
    EXCITING("Exciting", listOf("action", "adventure", "thriller", "crime"), "28|12|53", "10759|80"),
    SCARY("Scary", listOf("horror", "mystery"), "27", "9648"),
    MOVING("Moving", listOf("drama", "romance"), "18|10749", "18"),
    WONDER("Out of this world", listOf("science fiction", "sci-fi", "fantasy"), "878|14", "10765"),
    TRUE("True stories", listOf("documentary", "history", "biography", "war"), "99|36", "99"),
    FAMILY("For the family", listOf("family", "animation", "kids"), "10751|16", "10751|10762");

    fun fits(item: MediaItem) = this == ANY || item.genres.any { g -> words.any { g.contains(it, ignoreCase = true) } }
}

/** For a film its length, for a series the length of an episode. */
enum class PickTime(val title: String, val max: Int?) { ANY("Any length", null), HALF("Half an hour", 35), HOUR("An hour", 65), EVENING("Under 2 hours", 120) }

data class PickWish(val kind: PickKind = PickKind.ANY, val mood: PickMood = PickMood.ANY, val time: PickTime = PickTime.ANY)

data class Pick(val item: MediaItem, val reason: String)

/** Where a suggestion comes from. The best known source of a title gives the reason shown with it. */
enum class PickFrom(val weight: Double) { LIST(2.6), SERVER(1.4), POPULAR(1.0) }

object Picker {
    /** Everything the same title may be known by: the server, an addon and TMDB each have their own id. */
    fun keys(i: MediaItem): Set<String> = setOfNotNull(
        i.id, i.imdbId?.takeIf { it.isNotBlank() }, i.tmdbId?.let { "${i.type}:$it" },
        i.year?.let { "${i.type}:${i.title.lowercase().filter(Char::isLetterOrDigit)}:$it" },
    )

    /** How much of what was watched lately has each genre, 0 to 1. */
    fun taste(watched: List<MediaItem>): Map<String, Double> {
        val recent = watched.distinctBy { it.id }.take(40).filter { it.genres.isNotEmpty() }
        if (recent.size < 3) return emptyMap()
        return recent.flatMap { it.genres.map(String::lowercase).distinct() }.groupingBy { it }.eachCount().mapValues { it.value.toDouble() / recent.size }
    }

    fun fits(item: MediaItem, wish: PickWish): Boolean =
        item.type in wish.kind.types && wish.mood.fits(item) && fitsTime(item.runtimeMinutes, wish.time)

    /** An unknown length passes here: it is looked up for the one title that gets picked. */
    fun fitsTime(minutes: Int?, time: PickTime): Boolean = time.max == null || minutes == null || minutes <= 0 || minutes <= time.max

    /** One title by weighted chance: rating, taste and where it comes from count, but every fitting one can come up. */
    fun choose(pool: Map<PickFrom, List<MediaItem>>, wish: PickWish, taste: Map<String, Double>, skip: Set<String>, random: Random = Random): Pick? {
        val seen = HashSet(skip)
        val options = ArrayList<Triple<MediaItem, PickFrom, Double>>()
        for (from in PickFrom.entries) for (item in pool[from].orEmpty()) {
            val keys = keys(item)
            if (!fits(item, wish) || keys.any { it in seen }) continue
            seen += keys
            val rating = ((item.rating ?: 6.0) - 4.0).coerceIn(0.4, 5.0)
            options += Triple(item, from, rating * from.weight * (1 + 2 * liking(item, taste)))
        }
        if (options.isEmpty()) return null
        var at = random.nextDouble() * options.sumOf { it.third }
        val (item, from) = options.firstOrNull { at -= it.third; at <= 0 } ?: options.last()
        return Pick(item, reason(item, from, taste))
    }

    private fun liking(item: MediaItem, taste: Map<String, Double>) = item.genres.maxOfOrNull { taste[it.lowercase()] ?: 0.0 } ?: 0.0

    private fun reason(item: MediaItem, from: PickFrom, taste: Map<String, Double>): String {
        if (from == PickFrom.LIST) return tr("It's on your list")
        val favorite = item.genres.maxByOrNull { taste[it.lowercase()] ?: 0.0 }
        if (favorite != null && (taste[favorite.lowercase()] ?: 0.0) >= 0.4) return tr("You often watch this: %s", tr(favorite))
        return tr(if (from == PickFrom.SERVER) "It's on your server" else "Popular and well rated")
    }
}
