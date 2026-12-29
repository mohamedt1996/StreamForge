package com.mohamedt.streamforge.sync

import android.os.SystemClock
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.mohamedt.streamforge.core.AppJson
import com.mohamedt.streamforge.core.Episode
import com.mohamedt.streamforge.core.MediaItem
import com.mohamedt.streamforge.core.MediaType
import com.mohamedt.streamforge.core.Origin
import com.mohamedt.streamforge.core.clockText
import com.mohamedt.streamforge.metadata.Metadata
import java.io.IOException
import kotlin.math.abs
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject

/** What a room is watching: public ids only, everyone plays their own source. */
@Serializable
data class PartyItem(
    val type: String,
    val title: String,
    val year: Int? = null,
    val imdbId: String? = null,
    val tmdbId: Int? = null,
    val season: Int? = null,
    val episode: Int? = null,
    val episodeTitle: String? = null,
) {
    val label: String get() = if (season != null && episode != null) "$title S${season}E$episode" else title

    fun matches(o: PartyItem): Boolean = type == o.type && season == o.season && episode == o.episode &&
        ((imdbId != null && imdbId == o.imdbId) || (tmdbId != null && tmdbId == o.tmdbId))

    fun toItem(): MediaItem {
        val kind = if (type == "series") MediaType.SERIES else MediaType.MOVIE
        return MediaItem(
            id = imdbId ?: "tmdb:$type:$tmdbId", type = kind, title = title, year = year,
            poster = imdbId?.let { "https://images.metahub.space/poster/medium/$it/img" }, imdbId = imdbId, tmdbId = tmdbId,
            origin = if (imdbId != null) Origin("stremio", addonId = "com.linvo.cinemeta", metaId = imdbId) else Origin("tmdb", (tmdbId ?: 0).toLong()),
        )
    }
}

@Serializable
data class PartyMember(val name: String = "", val you: Boolean = false)

@Serializable
data class PartyRoom(
    val code: String,
    val rev: Long = 0,
    val stateRev: Long = 0,
    val item: PartyItem,
    val positionMs: Long = 0,
    val paused: Boolean = false,
    val by: String = "",
    val byYou: Boolean = false,
    val members: List<PartyMember> = emptyList(),
) {
    val people: String get() = members.joinToString(", ") { if (it.you) "you" else it.name }
}

/** The player, as far as a room needs it. */
interface PartyPlayer {
    val partyItem: MediaItem
    val partyEpisode: Episode?
    val partyNextEpisode: Episode?
    val partyPositionMs: Long
    val partyDurationMs: Long
    val partyPaused: Boolean
    /** Showing the title: not loading, buffering or in the background. */
    val partyReady: Boolean
    fun partyFollow(positionMs: Long?, paused: Boolean?)
    fun partyPlayNext()
    fun partyMessage(text: String)
}

/**
 * Watch together through the sync server (server/PROTOCOL.md §6): play, pause and seeking are shared, and
 * a player that drifts away is brought back. Main thread only.
 */
object WatchParty {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    var room by mutableStateOf<PartyRoom?>(null); private set
    /** Why the room ended, or that the server can't be reached. */
    var notice by mutableStateOf<String?>(null); private set

    private var receivedAt = 0L
    private var pollJob: Job? = null
    private var sendJob: Job? = null
    private var correctedAt = 0L

    private var player: PartyPlayer? = null
    /** What the player shows, with its ids looked up; null until known. */
    private var playing: PartyItem? = null
    private var identifyJob: Job? = null
    /** This device moved the room to a new title and starts it once its player is ready. */
    private var startsRoom = false

    // MARK: Room

    /** Opens a room for what the player shows. */
    suspend fun create(p: PartyPlayer) {
        val item = identify(p) ?: throw IOException("This title has no IMDb or TMDB match, so others couldn't find it")
        enter(request("POST", "/api/watch", state(p, item)))
        playing = item
    }

    suspend fun join(code: String): PartyRoom {
        val path = "/api/watch/" + code.filter { it.isLetterOrDigit() }.uppercase()
        return enter(request("GET", path))
    }

    private fun enter(r: PartyRoom): PartyRoom {
        reset()
        notice = null
        accept(r)
        pollJob = scope.launch { poll(r.code) }
        player?.let { changed(it) }
        return r
    }

    fun leave() {
        val code = room?.code ?: return
        reset()
        notice = null
        scope.launch { runCatching { ServerSync.watchRequest("DELETE", "/api/watch/$code", null, false) } }
    }

    /** Signed out of the sync server. */
    internal fun end() = reset()

    private fun reset() {
        pollJob?.cancel(); pollJob = null
        sendJob?.cancel(); sendJob = null
        room = null
        startsRoom = false
    }

    private suspend fun request(method: String, path: String, body: JsonObject? = null, longPoll: Boolean = false): PartyRoom {
        if (!ServerSync.signedIn) throw IOException("Sign in to your sync server first")
        val o = try {
            ServerSync.watchRequest(method, path, body, longPoll).body
        } catch (e: SyncApiException) {
            if (e.status == 404 && e.message == "no such endpoint") throw IOException("Update your sync server to watch together")
            throw e
        }
        return AppJson.decodeFromJsonElement(PartyRoom.serializer(), o ?: throw IOException("Unexpected response from the server"))
    }

    private suspend fun poll(code: String) {
        while (true) {
            try {
                val r = request("GET", "/api/watch/$code?rev=${room?.rev ?: 0}&wait=25", longPoll = true)
                notice = null
                receive(r)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                if (e is SyncApiException && e.status in listOf(401, 404, 409)) {
                    player?.partyMessage("Watching together has ended")
                    notice = e.message
                    room = null
                    return
                }
                notice = "Can't reach the sync server. Trying again…"
                delay(3000)
            }
        }
    }

    private fun accept(r: PartyRoom) {
        room = r
        receivedAt = SystemClock.elapsedRealtime()
    }

    private fun receive(r: PartyRoom) {
        val old = room ?: return
        // An answer that was overtaken by our own update.
        if (r.rev < old.rev) return
        // A change of ours is on its way: it wins, and its answer brings the new state.
        if (sendJob?.isActive == true && r.stateRev != old.stateRev) return
        accept(r)
        val p = player ?: return
        old.members.size.let { if (r.members.size > it) p.partyMessage("${r.members.last().name} joined") }
        if (r.stateRev == old.stateRev || r.byYou) return
        if (r.item.matches(old.item)) {
            if (!isFollowing) return
            p.partyMessage(when {
                r.paused && !old.paused -> "${r.by} paused"
                !r.paused && old.paused -> "${r.by} pressed play"
                else -> "${r.by} moved to ${r.positionMs.clockText()}"
            })
            sync(p)
            return
        }
        val next = p.partyNextEpisode
        when {
            isFollowing -> sync(p)
            playing?.matches(old.item) == true && r.item.season != null && next?.season == r.item.season && next?.episode == r.item.episode -> p.partyPlayNext()
            else -> p.partyMessage("${r.by} moved on to ${r.item.label}")
        }
    }

    /** Where the room is now. */
    private val target: Long
        get() = room?.let { it.positionMs + if (it.paused) 0 else SystemClock.elapsedRealtime() - receivedAt } ?: 0

    private val isFollowing: Boolean
        get() = player != null && playing != null && room?.item?.matches(playing!!) == true

    /** Brings the player to the room's position and pause state. */
    private fun sync(p: PartyPlayer) {
        val r = room ?: return
        if (!p.partyReady) return
        val to = target
        val inFile = p.partyDurationMs <= 0 || to < p.partyDurationMs - 1000
        correctedAt = SystemClock.elapsedRealtime()
        p.partyFollow(to.takeIf { inFile && abs(it - p.partyPositionMs) > if (r.paused) 500 else 1500 }, r.paused)
    }

    // MARK: From the player

    fun attach(p: PartyPlayer) { player = p; playing = null; if (room != null) changed(p) }

    fun detach(p: PartyPlayer) {
        if (player !== p) return
        identifyJob?.cancel()
        player = null
        playing = null
        startsRoom = false
    }

    /** The player is about to load another title or episode. */
    fun moving(p: PartyPlayer) {
        if (player !== p || room == null) return
        startsRoom = isFollowing
        playing = null
    }

    /** The player has a new title. The room moves with it if it was following along. */
    fun changed(p: PartyPlayer) {
        if (player !== p || room == null) return
        identifyJob?.cancel()
        identifyJob = scope.launch {
            val item = identify(p) ?: return@launch
            playing = item
            val r = room ?: return@launch
            if (r.item.matches(item)) {
                startsRoom = startsRoom && r.paused
                if (p.partyReady) started(p)
            } else if (startsRoom) {
                // Waits at the start until this device shows the first picture.
                send(p, JsonObject(mapOf("item" to AppJson.encodeToJsonElement(PartyItem.serializer(), item), "positionMs" to JsonPrimitive(0), "paused" to JsonPrimitive(true))))
                if (p.partyReady) started(p)
            }
        }
    }

    /** The first picture of a title. */
    fun started(p: PartyPlayer) {
        if (player !== p || !isFollowing) return
        if (startsRoom && room?.paused == true) {
            startsRoom = false
            userChanged(p)
        } else {
            startsRoom = false
            sync(p)
        }
    }

    /** The user pressed play or pause. */
    fun userPaused(p: PartyPlayer, paused: Boolean) {
        if (player !== p || !isFollowing) return
        // Back after pausing alone (another app, picture in picture): catch up instead of pulling everyone back.
        if (!paused && room?.paused == false) sync(p) else userChanged(p)
    }

    /** The user moved to another position, or pressed play or pause: everyone follows. */
    fun userChanged(p: PartyPlayer) {
        if (player !== p || !isFollowing) return
        sendJob?.cancel()
        sendJob = scope.launch {
            // Repeated presses become one change.
            delay(300)
            send(p, buildJsonObject {
                put("positionMs", JsonPrimitive(maxOf(0, p.partyPositionMs)))
                put("paused", JsonPrimitive(p.partyPaused))
            })
        }
    }

    private suspend fun send(p: PartyPlayer, body: JsonObject) {
        val code = room?.code ?: return
        try {
            val r = request("POST", "/api/watch/$code", body)
            if (room?.code == code && r.rev >= (room?.rev ?: 0)) accept(r)
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            p.partyMessage("The others didn't get that: no connection to the sync server")
        }
    }

    /** Called every second while playing: brings a player that stalled or drifted back in step. */
    fun tick(p: PartyPlayer) {
        val r = room ?: return
        if (player !== p || !isFollowing || !p.partyReady || p.partyPaused || r.paused || startsRoom || sendJob?.isActive == true) return
        if (SystemClock.elapsedRealtime() - correctedAt < 10_000) return
        val to = target
        if (p.partyDurationMs > 0 && to > p.partyDurationMs - 3000) return
        if (abs(to - p.partyPositionMs) > 3000) sync(p)
    }

    private fun state(p: PartyPlayer, item: PartyItem) = JsonObject(mapOf(
        "item" to AppJson.encodeToJsonElement(PartyItem.serializer(), item),
        "positionMs" to JsonPrimitive(maxOf(0, p.partyPositionMs)), "paused" to JsonPrimitive(p.partyPaused)))

    private suspend fun identify(p: PartyPlayer): PartyItem? {
        val episode = p.partyEpisode
        var item = p.partyItem
        if (item.type != MediaType.MOVIE && !(item.type == MediaType.SERIES && episode != null)) return null
        // Both ids where possible, so a device that only knows one of them still recognises the title.
        if (item.imdbId?.startsWith("tt") != true || item.tmdbId == null) {
            item = try {
                val d = Metadata.details(item).item
                item.copy(imdbId = item.imdbId?.takeIf { it.startsWith("tt") } ?: d.imdbId, tmdbId = item.tmdbId ?: d.tmdbId)
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                item
            }
        }
        val imdb = item.imdbId?.takeIf { it.startsWith("tt") }
        val tmdb = item.tmdbId?.takeIf { it > 0 }
        if (imdb == null && tmdb == null) return null
        return PartyItem(if (item.type == MediaType.SERIES) "series" else "movie", item.title.ifBlank { "Untitled" }, item.year, imdb, tmdb,
            episode?.season, episode?.episode, episode?.title)
    }
}
