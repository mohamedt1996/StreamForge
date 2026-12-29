package com.mohamedt.streamforge.library

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.mohamedt.streamforge.core.Episode
import com.mohamedt.streamforge.core.MediaItem
import com.mohamedt.streamforge.core.MediaType
import com.mohamedt.streamforge.core.Store
import com.mohamedt.streamforge.core.child
import com.mohamedt.streamforge.core.int
import com.mohamedt.streamforge.core.objects
import com.mohamedt.streamforge.core.str
import com.mohamedt.streamforge.metadata.Metadata
import com.mohamedt.streamforge.metadata.Tmdb
import com.mohamedt.streamforge.metadata.Trakt
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonObject
import java.time.LocalDate
import java.util.Locale

@Serializable
enum class ReleaseKind { EPISODE, CINEMA, HOME }

@Serializable
data class Release(val item: MediaItem, val date: String, val kind: ReleaseKind, val episode: Episode? = null) {
    val key get() = "${item.id}/${episode?.code ?: kind}"
    val day: LocalDate get() = LocalDate.parse(date)
    /** The first episode of a new season (or of the show itself). */
    val opensSeason get() = episode?.episode == 1
}

/** What comes out next of the series being watched and of the titles on the lists. */
object ReleaseCalendar {
    @Serializable
    private data class Saved(val profile: String, val at: Long, val entries: List<Release>)

    private const val FILE = "calendar.json"
    private const val PAST = 7L
    private const val AHEAD = 120L
    private const val MAX_AGE = 6 * 3_600_000L
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private var saved by mutableStateOf<Saved?>(null)
    private var read = false
    private var job: Job? = null

    var loading by mutableStateOf(false)
        private set
    /** Some titles couldn't be checked: shown under the list. */
    var incomplete by mutableStateOf(false)
        private set

    val entries: List<Release> get() = saved?.takeIf { it.profile == Profiles.activeId }?.entries.orEmpty().filter { it.item.let { i -> listOf(i).forProfile().isNotEmpty() } }

    fun refresh(force: Boolean = false) {
        if (!read) { read = true; saved = Store.load(Saved.serializer(), FILE) }
        val profile = Profiles.activeId
        val fresh = saved?.let { it.profile == profile && System.currentTimeMillis() - it.at < MAX_AGE } == true
        if (!force && fresh || job?.isActive == true && !force) return
        job?.cancel()
        loading = true
        job = scope.launch {
            try {
                val today = LocalDate.now()
                var failed = false
                val found = coroutineScope {
                    val gate = Semaphore(5)
                    followed().map { item ->
                        async {
                            gate.withPermit {
                                try {
                                    if (item.type == MediaType.SERIES) series(item, today) else movie(item, today)
                                } catch (e: CancellationException) {
                                    throw e
                                } catch (_: Exception) {
                                    failed = true
                                    // A title that didn't answer keeps what was known about it.
                                    entries.filter { it.item.id == item.id }
                                }
                            }
                        }
                    }.awaitAll().flatten()
                }
                val s = Saved(profile, if (failed) 0 else System.currentTimeMillis(), sorted(found, today))
                incomplete = failed
                saved = s
                withContext(Dispatchers.IO) { Store.save(Saved.serializer(), s, FILE) }
            } finally {
                loading = false
            }
        }
    }

    /** The lists, and series with something watched, newest first; the same title only once. */
    private fun followed(): List<MediaItem> {
        val seen = HashSet<String>()
        val watched = (Library.continueWatching.map { it.item } + Library.watchedItems + Trakt.upNext.map { it.item }).filter { it.type == MediaType.SERIES }
        return (Library.favorites + watched + Trakt.watchlist).filter { it.type == MediaType.SERIES || it.type == MediaType.MOVIE }
            .filter { i -> Picker.keys(i).let { k -> k.none { it in seen }.also { seen += k } } }.take(80)
    }

    fun sorted(list: List<Release>, today: LocalDate): List<Release> = list.filter { r ->
        val d = runCatching { r.day }.getOrNull() ?: return@filter false
        !d.isBefore(today.minusDays(PAST)) && !d.isAfter(today.plusDays(AHEAD))
    }.distinctBy { it.key }.sortedWith(compareBy({ it.date }, { it.item.title }, { it.episode?.season ?: 0 }, { it.episode?.episode ?: 0 }))

    private suspend fun series(item: MediaItem, today: LocalDate): List<Release> {
        val id = if (Tmdb.configured) tmdbId(item) else null
        if (id == null) {
            // Without TMDB: the dates addons give with their episode lists.
            return Metadata.details(item).episodes.values.flatten().mapNotNull { e -> e.airDate?.take(10)?.let { Release(item, it, ReleaseKind.EPISODE, e) } }
        }
        val show = Tmdb.raw("tv/$id")
        val shown = withArt(item, show)
        val next = show.child("next_episode_to_air")
        val last = show.child("last_episode_to_air")
        fun recent(e: JsonObject?) = e?.str("air_date")?.let { d -> runCatching { LocalDate.parse(d) }.getOrNull() }?.let { it >= today.minusDays(PAST) && it <= today.plusDays(AHEAD) } == true
        val seasons = listOfNotNull(next, last).filter { recent(it) }.mapNotNull { it.int("season_number") }.distinct()
        return seasons.flatMap { n -> Tmdb.season(id, n, item.imdbId) }.mapNotNull { e -> e.airDate?.let { Release(shown, it, ReleaseKind.EPISODE, e) } }
    }

    private suspend fun movie(item: MediaItem, today: LocalDate): List<Release> {
        // An older film has been out for long: no need to ask.
        if (!Tmdb.configured || (item.year != null && item.year < today.year - 1)) return emptyList()
        val id = tmdbId(item) ?: return emptyList()
        val o = Tmdb.raw("movie/$id", mapOf("append_to_response" to "release_dates"))
        return movieReleases(withArt(item, o), o, Locale.getDefault().country)
    }

    /** In cinemas (type 3), and at home (4 digital, 5 disc) in this country, else in the US. */
    fun movieReleases(item: MediaItem, o: JsonObject, country: String): List<Release> {
        val countries = o.child("release_dates")?.objects("results").orEmpty()
        fun first(code: String, types: Set<Int>) = countries.firstOrNull { it.str("iso_3166_1") == code }?.objects("release_dates").orEmpty()
            .filter { it.int("type") in types }.mapNotNull { it.str("release_date")?.take(10) }.minOrNull()
        fun date(types: Set<Int>) = first(country, types) ?: first("US", types)
        val cinema = date(setOf(2, 3)) ?: o.str("release_date")?.takeIf { it.length == 10 }
        val home = date(setOf(4)) ?: date(setOf(5))
        return listOfNotNull(cinema?.let { Release(item, it, ReleaseKind.CINEMA) }, home?.takeIf { it != cinema }?.let { Release(item, it, ReleaseKind.HOME) })
    }

    private fun withArt(item: MediaItem, o: JsonObject) = item.copy(
        poster = item.poster ?: Tmdb.image(o.str("poster_path"), "w342"), backdrop = item.backdrop ?: Tmdb.image(o.str("backdrop_path"), "w1280"))

    private suspend fun tmdbId(item: MediaItem): Int? = item.tmdbId
        ?: item.imdbId?.takeIf { it.startsWith("tt") }?.let { Tmdb.findByImdb(it)?.tmdbId }
        ?: Tmdb.searchBest(item.title, item.year, item.type)
}
