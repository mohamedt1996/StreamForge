package com.mohamedt.streamforge.metadata

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.mohamedt.streamforge.core.AppJson
import com.mohamedt.streamforge.core.Episode
import com.mohamedt.streamforge.core.Http
import com.mohamedt.streamforge.core.HttpException
import com.mohamedt.streamforge.core.MediaItem
import com.mohamedt.streamforge.core.MediaType
import com.mohamedt.streamforge.core.Origin
import com.mohamedt.streamforge.core.Store
import com.mohamedt.streamforge.core.arr
import com.mohamedt.streamforge.core.child
import com.mohamedt.streamforge.core.dbl
import com.mohamedt.streamforge.core.int
import com.mohamedt.streamforge.core.long
import com.mohamedt.streamforge.core.obj
import com.mohamedt.streamforge.core.str
import com.mohamedt.streamforge.dispatcharr.DispatcharrRepo
import com.mohamedt.streamforge.dispatcharr.toItem
import com.mohamedt.streamforge.library.FoundList
import com.mohamedt.streamforge.library.Library
import com.mohamedt.streamforge.library.ListEntry
import com.mohamedt.streamforge.library.ListTarget
import com.mohamedt.streamforge.library.Progress
import com.mohamedt.streamforge.sync.RemoteSync
import java.time.Instant
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.sync.withPermit
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonObjectBuilder
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonObject

/** Trakt: sign-in with a code, scrobbling, watchlist, resume positions and Up Next (same as the Apple app). */
object Trakt {
    /** Trakt's own field names: the token is stored and synced in that form. */
    @Serializable
    private data class Token(
        val access_token: String,
        val refresh_token: String,
        val created_at: Long,
        val expires_in: Long,
    )

    /** The code to type on trakt.tv/activate. */
    data class Code(val userCode: String, val url: String)

    private const val BASE = "https://api.trakt.tv"
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private val refreshLock = Mutex()

    private var token by mutableStateOf(parseToken(Store.secret("trakt.token")))
    var username by mutableStateOf(Store.prefs.getString("trakt.username", null)); private set
    var code by mutableStateOf<Code?>(null); private set
    var message by mutableStateOf<String?>(null); private set
    var watchlist by mutableStateOf<List<MediaItem>>(emptyList()); private set
    /** The next unwatched episode of each show followed on Trakt, most recently watched show first. */
    var upNext by mutableStateOf<List<Progress>>(emptyList()); private set
    private var refreshedAt = 0L
    private var authJob: Job? = null

    val signedIn: Boolean get() = token != null

    // The API app keys, from trakt.tv/oauth/applications.
    var clientId: String
        get() = Store.secret("trakt.client.id")
        set(v) = Store.setSecret("trakt.client.id", v.trim())
    var clientSecret: String
        get() = Store.secret("trakt.client.secret")
        set(v) = Store.setSecret("trakt.client.secret", v.trim())

    private fun parseToken(raw: String): Token? =
        if (raw.isEmpty()) null else runCatching { AppJson.decodeFromString(Token.serializer(), raw) }.getOrNull()

    private fun save(t: Token?) {
        token = t
        Store.setSecret("trakt.token", t?.let { AppJson.encodeToString(Token.serializer(), it) } ?: "")
        RemoteSync.changed()
    }

    private fun headers(): Map<String, String> = buildMap {
        put("trakt-api-version", "2")
        put("trakt-api-key", clientId)
        token?.let { put("Authorization", "Bearer ${it.access_token}") }
    }

    private suspend fun get(path: String) = Http.json("$BASE/$path", headers())
    private suspend fun post(path: String, body: JsonObjectBuilder.() -> Unit) =
        Http.json("$BASE/$path", headers(), method = "POST", body = buildJsonObject(body).toString())

    // MARK: Sign-in

    fun signIn() {
        authJob?.cancel()
        message = null
        if (clientId.isEmpty() || clientSecret.isEmpty()) {
            message = "Add your Trakt client ID and secret first."
            return
        }
        authJob = scope.launch {
            try {
                val o = post("oauth/device/code") { put("client_id", clientId) }.obj() ?: error("Trakt didn't answer")
                val device = o.str("device_code") ?: error("Trakt didn't send a code")
                code = Code(o.str("user_code") ?: "", o.str("verification_url") ?: "https://trakt.tv/activate")
                val until = System.currentTimeMillis() + (o.long("expires_in") ?: 600) * 1000
                var wait = maxOf(5L, o.long("interval") ?: 5)
                while (System.currentTimeMillis() < until) {
                    delay(wait * 1000)
                    val answer = try {
                        post("oauth/device/token") { put("code", device); put("client_id", clientId); put("client_secret", clientSecret) }
                    } catch (e: HttpException) {
                        when (e.code) {
                            400 -> continue // Not approved yet.
                            429 -> { wait += 5; continue }
                            418 -> error("The sign-in was declined on Trakt.")
                            401, 403 -> error("Trakt doesn't accept this client ID and secret.")
                            else -> error("The code expired. Try again.")
                        }
                    }
                    save(parseToken(answer.toString()) ?: error("Trakt sent an unexpected answer"))
                    loadProfile()
                    refresh(force = true)
                    return@launch
                }
                error("The code expired. Try again.")
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                message = if (e is HttpException && (e.code == 401 || e.code == 403)) "Trakt doesn't accept this client ID." else e.message ?: "Couldn't reach Trakt"
            } finally {
                code = null
            }
        }
    }

    fun cancelSignIn() { authJob?.cancel() }

    fun signOut() {
        save(null)
        username = null
        watchlist = emptyList()
        upNext = emptyList()
        refreshedAt = 0
        Store.prefs.edit().remove("trakt.username").apply()
    }

    private suspend fun loadProfile() {
        username = runCatching { get("users/settings").obj()?.child("user")?.str("username") }.getOrNull()
        Store.prefs.edit().putString("trakt.username", username).apply()
    }

    /** Tokens last weeks or months: renewed a day before they run out. */
    private suspend fun freshToken() = refreshLock.withLock {
        val t = token ?: return@withLock
        if (System.currentTimeMillis() / 1000 < t.created_at + t.expires_in - 86_400 || clientSecret.isEmpty()) return@withLock
        runCatching {
            post("oauth/token") {
                put("refresh_token", t.refresh_token)
                put("client_id", clientId)
                put("client_secret", clientSecret)
                put("redirect_uri", "urn:ietf:wg:oauth:2.0:oob")
                put("grant_type", "refresh_token")
            }
        }.getOrNull()?.let { parseToken(it.toString()) }?.let { save(it) }
    }

    // MARK: Sync server (the raw token moves the sign-in between devices)

    internal val exportedToken: JsonObject?
        get() = token?.let { AppJson.encodeToJsonElement(Token.serializer(), it).obj() }

    internal fun importToken(o: JsonObject?) {
        if (o == null) {
            if (signedIn) signOut()
            return
        }
        val t = parseToken(o.toString()) ?: return
        if (t == token) return
        save(t)
        scope.launch { loadProfile(); refresh(force = true) }
    }

    // MARK: Lists

    /** Watchlist, positions and Up Next, at most every 30 minutes. */
    fun refresh(force: Boolean = false) {
        if (!signedIn || clientId.isEmpty()) return
        if (!force && System.currentTimeMillis() - refreshedAt < 30 * 60_000) return
        refreshedAt = System.currentTimeMillis()
        scope.launch {
            freshToken()
            runCatching { loadPositions() }
            runCatching { loadWatchlist() }
            runCatching { loadUpNext() }
        }
    }

    private fun item(type: MediaType, o: JsonObject): MediaItem? {
        val title = o.str("title") ?: return null
        val ids = o.child("ids")
        val imdb = ids?.str("imdb")
        val tmdb = ids?.int("tmdb")
        return mediaItem(type, title, o.int("year"), imdb, tmdb)
    }

    /** The title on the user's server when it is there, else for addons or TMDB; null without any id. */
    internal fun mediaItem(type: MediaType, title: String, year: Int?, imdb: String?, tmdb: Int?): MediaItem? {
        // The copy on the user's own server, when there is one, plays straight from there.
        DispatcharrRepo.active?.id?.let { sid ->
            if (type == MediaType.MOVIE) DispatcharrRepo.matchMovie(tmdb, imdb, title, year)?.let { return it.toItem(sid) }
            else DispatcharrRepo.matchSeries(tmdb, imdb, title)?.let { return it.toItem(sid) }
        }
        if (imdb == null && tmdb == null) return null
        fun art(kind: String) = imdb?.let { "https://images.metahub.space/$kind/medium/$it/img" }
        return MediaItem(
            id = imdb ?: "tmdb:${type.stremio}:$tmdb", type = type, title = title, year = year, poster = art("poster"), backdrop = art("background"),
            imdbId = imdb, tmdbId = tmdb,
            origin = if (imdb != null) Origin("stremio", addonId = "com.linvo.cinemeta", metaId = imdb) else Origin("tmdb", id = tmdb!!.toLong()),
        )
    }

    /** Everything here that can be brought into the library: the watchlist, watched films and own lists. */
    internal suspend fun lists(): List<FoundList> {
        freshToken()
        fun entries(all: List<JsonObject>) = all.mapNotNull { e ->
            val o = e.child("movie") ?: e.child("show") ?: return@mapNotNull null
            val ids = o.child("ids")
            ListEntry(o.str("title") ?: return@mapNotNull null, o.int("year"), ids?.str("imdb"), ids?.int("tmdb"), e.child("movie") == null,
                e.str("listed_at") ?: e.str("last_watched_at"))
        }
        val own = get("users/me/lists").arr().orEmpty().mapNotNull { it.obj() }
        val main = listOf(
            FoundList("trakt/watchlist", "Watchlist", "Trakt", null, ListTarget.WATCHLIST) { entries(pages("sync/watchlist")) },
            FoundList("trakt/watched", "Watched", "Trakt", null, ListTarget.WATCHED) { entries(pages("sync/watched/movies")) },
        )
        return main + own.mapNotNull { l ->
            val id = l.child("ids")?.str("trakt") ?: return@mapNotNull null
            FoundList("trakt/$id", l.str("name") ?: return@mapNotNull null, "Trakt", l.int("item_count"), ListTarget.SKIP) { entries(pages("users/me/lists/$id/items/movie,show")) }
        }
    }

    /** All pages, also of addresses that ignore the page and send everything each time. */
    private suspend fun pages(path: String): List<JsonObject> {
        val out = ArrayList<JsonObject>()
        for (page in 1..50) {
            val part = get("$path?page=$page&limit=250").arr().orEmpty().mapNotNull { it.obj() }
            if (part.isEmpty() || (out.isNotEmpty() && part.first() == out.first())) break
            out += part
        }
        return out
    }

    private suspend fun loadWatchlist() {
        watchlist = get("sync/watchlist?sort=added").arr().orEmpty().mapNotNull { e ->
            val o = e.obj() ?: return@mapNotNull null
            o.child("movie")?.let { item(MediaType.MOVIE, it) } ?: o.child("show")?.let { item(MediaType.SERIES, it) }
        }.distinctBy { it.id }
    }

    private fun time(s: String?): Long? = s?.let { runCatching { Instant.parse(it).toEpochMilli() }.getOrNull() }

    private suspend fun loadPositions() {
        for (e in get("sync/playback?extended=full").arr().orEmpty()) {
            val o = e.obj() ?: continue
            val fraction = (o.dbl("progress") ?: continue) / 100
            val at = time(o.str("paused_at")) ?: continue
            val movie = o.child("movie")
            val show = o.child("show")
            val ep = o.child("episode")
            if (movie != null) {
                val minutes = movie.int("runtime")?.takeIf { it > 0 } ?: 100
                Library.mergeRemoteProgress(item(MediaType.MOVIE, movie) ?: continue, null, fraction, minutes * 60_000L, at)
            } else if (show != null && ep != null) {
                val minutes = (ep.int("runtime") ?: show.int("runtime"))?.takeIf { it > 0 } ?: 45
                Library.mergeRemoteProgress(item(MediaType.SERIES, show) ?: continue, episode(show, ep) ?: continue, fraction, minutes * 60_000L, at)
            }
        }
    }

    private fun episode(show: JsonObject, o: JsonObject): Episode? {
        val season = o.int("season") ?: return null
        val number = o.int("number") ?: return null
        return Episode(
            id = "trakt-${show.child("ids")?.int("trakt") ?: 0}-$season-$number", season = season, episode = number,
            title = o.str("title") ?: "Episode $number", overview = o.str("overview"), airDate = o.str("first_aired")?.take(10),
            stremioVideoId = show.child("ids")?.str("imdb")?.let { "$it:$season:$number" },
        )
    }

    private suspend fun loadUpNext() = coroutineScope {
        val shows = get("sync/watched/shows?extended=noseasons").arr().orEmpty().mapNotNull { it.obj() }
            .sortedByDescending { time(it.str("last_watched_at")) ?: 0L }.take(25)
        val gate = Semaphore(4)
        upNext = shows.map { w ->
            async {
                val show = w.child("show") ?: return@async null
                val id = show.child("ids")?.let { it.str("trakt") ?: it.str("slug") } ?: return@async null
                val next = gate.withPermit {
                    runCatching { get("shows/$id/progress/watched?hidden=false&specials=false&extended=full").obj()?.child("next_episode") }.getOrNull()
                } ?: return@async null
                val media = item(MediaType.SERIES, show) ?: return@async null
                val ep = episode(show, next) ?: return@async null
                Progress(Library.key(media, ep), media, ep, 0, 0, time(w.str("last_watched_at")) ?: 0L)
            }
        }.awaitAll().filterNotNull().distinctBy { it.item.id }
    }

    // MARK: Scrobbling

    /** [action]: start, pause or stop. Trakt marks a title watched when it stops past 80 %. */
    fun scrobble(action: String, item: MediaItem, episode: Episode?, percent: Double) {
        if (!signedIn || clientId.isEmpty() || (item.imdbId == null && item.tmdbId == null)) return
        if (item.type != MediaType.MOVIE && item.type != MediaType.SERIES) return
        if (item.type == MediaType.SERIES && episode == null) return
        scope.launch {
            freshToken()
            runCatching {
                post("scrobble/$action") {
                    put("progress", Math.round(percent.coerceIn(0.0, 100.0) * 10) / 10.0)
                    putJsonObject(if (episode == null) "movie" else "show") {
                        putJsonObject("ids") {
                            item.imdbId?.let { put("imdb", it) }
                            item.tmdbId?.let { put("tmdb", it) }
                        }
                    }
                    if (episode != null) putJsonObject("episode") {
                        put("season", episode.season)
                        put("number", episode.episode)
                    }
                }
            }
            // The next episode moved on.
            if (action == "stop" && percent >= 80) runCatching { loadUpNext() }
        }
    }
}
