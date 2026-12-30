package com.mohamedt.streamforge.sync

import android.os.SystemClock
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.mohamedt.streamforge.core.AppJson
import com.mohamedt.streamforge.core.MediaItem
import com.mohamedt.streamforge.core.MediaType
import com.mohamedt.streamforge.core.Store
import com.mohamedt.streamforge.dispatcharr.Channel
import com.mohamedt.streamforge.dispatcharr.LiveMix
import com.mohamedt.streamforge.dispatcharr.Programme
import com.mohamedt.streamforge.library.Profiles
import com.mohamedt.streamforge.metadata.Metadata
import java.io.IOException
import java.time.LocalDate
import java.util.TimeZone
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.serialization.DeserializationStrategy
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/** Live TV recorded by the sync server (server/PROTOCOL.md §11). */
@Serializable
data class ServerRecording(
    val id: String,
    val channel: String = "",
    val title: String = "",
    val startAt: Long = 0,
    val stopAt: Long = 0,
    /** scheduled, recording, done, partial, failed */
    val status: String = "",
    val error: String = "",
    val bytes: Long = 0,
    val path: String = "",
)

/** A series the sync server records (§11). */
@Serializable
data class RecordRule(val id: String, val channel: String = "", val title: String = "", val error: String = "", val planned: Int = 0)

@Serializable
data class SharedListItem(val key: String, val item: PartyItem, val addedBy: String = "")

/** A watchlist several users add to (§13). */
@Serializable
data class SharedList(
    val id: String,
    val name: String = "",
    val members: List<String> = emptyList(),
    val items: List<SharedListItem> = emptyList(),
)

@Serializable
data class TitleRequest(val id: String, val item: PartyItem, val status: String = "", val answer: String = "") {
    val statusText: String
        get() = when (status) {
            "approved" -> "Approved"
            "added" -> "Ready to watch"
            "declined" -> "Declined"
            else -> "Waiting for the admin"
        } + if (answer.isEmpty()) "" else ": $answer"
}

/** Recordings, shared lists and requests on the sync server. Main thread only. */
object ServerExtras {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    var lists by mutableStateOf<List<SharedList>>(emptyList()); private set
    var requests by mutableStateOf<List<TitleRequest>>(emptyList()); private set
    /** Goes up when a recording on the server starts, ends, is planned or deleted. */
    var recordingsRevision by mutableStateOf(0); private set
    private var loadedAt = 0L

    @Serializable private data class Recordings(val recordings: List<ServerRecording> = emptyList())
    @Serializable private data class Rules(val rules: List<RecordRule> = emptyList())
    @Serializable private data class Lists(val lists: List<SharedList> = emptyList())
    @Serializable private data class Requests(val requests: List<TitleRequest> = emptyList())

    internal suspend fun <T> call(method: String, path: String, answer: DeserializationStrategy<T>?, body: JsonElement? = null): T? {
        if (!ServerSync.signedIn) throw IOException("Sign in to your sync server first")
        val o = try {
            ServerSync.watchRequest(method, path, body, false).body
        } catch (e: SyncApiException) {
            if (e.message == "no such endpoint") throw IOException("Update your sync server to use this")
            throw e
        }
        if (answer == null) return null
        return AppJson.decodeFromJsonElement(answer, o ?: throw IOException("Unexpected response from the server"))
    }

    // MARK: Recordings

    suspend fun recordings(): List<ServerRecording> = call("GET", "/api/recordings", Recordings.serializer())!!.recordings

    suspend fun record(serverId: String, channel: Channel, p: Programme) {
        call<Unit>("POST", "/api/recordings", null, buildJsonObject {
            put("serverId", serverId)
            put("channelId", LiveMix.real(channel.id))
            put("channel", channel.name)
            put("title", p.title)
            put("startAt", p.start)
            put("stopAt", p.end)
            put("pad", true)
        })
    }

    /** Every airing of this programme on the channel from now on. */
    suspend fun recordSeries(serverId: String, channel: Channel, p: Programme): RecordRule =
        call("POST", "/api/record/rules", RecordRule.serializer(), buildJsonObject {
            put("serverId", serverId)
            put("channelId", LiveMix.real(channel.id))
            put("channel", channel.name)
            put("title", p.title)
        })!!

    suspend fun rules(): List<RecordRule> = call("GET", "/api/record/rules", Rules.serializer())!!.rules
    suspend fun delete(r: RecordRule) { call<Unit>("DELETE", "/api/record/rules/${r.id}", null) }

    suspend fun stop(r: ServerRecording) { call<Unit>("POST", "/api/recordings/${r.id}/stop", null, buildJsonObject {}) }
    suspend fun delete(r: ServerRecording) { call<Unit>("DELETE", "/api/recordings/${r.id}", null) }

    fun url(r: ServerRecording): String = ServerSync.serverUrl.trimEnd('/') + r.path

    internal fun recordingsChanged() { recordingsRevision++ }

    // MARK: Shared lists, requests

    /** Loads both, at most once a minute unless [force]. Quiet when the server is old or away. */
    fun refresh(force: Boolean = false) {
        if (!ServerSync.signedIn) { clear(); return }
        val now = SystemClock.elapsedRealtime()
        if (!force && loadedAt != 0L && now - loadedAt < 60_000) return
        loadedAt = now
        reloadLists()
        reloadRequests()
    }

    internal fun reloadLists() = quietly { lists = call("GET", "/api/lists", Lists.serializer())!!.lists }

    internal fun reloadRequests() = quietly { requests = call("GET", "/api/requests?mine=1", Requests.serializer())!!.requests }

    private fun quietly(load: suspend () -> Unit) {
        scope.launch {
            try {
                load()
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
            }
        }
    }

    fun clear() {
        lists = emptyList(); requests = emptyList(); loadedAt = 0
    }

    /** The title by its public ids, so others find it in their own sources. */
    suspend fun reference(item: MediaItem): PartyItem {
        var i = item
        if (i.imdbId?.startsWith("tt") != true) {
            i = try {
                val d = Metadata.details(i).item
                i.copy(imdbId = d.imdbId, tmdbId = i.tmdbId ?: d.tmdbId)
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                i
            }
        }
        val imdb = i.imdbId?.takeIf { it.startsWith("tt") }
        val tmdb = i.tmdbId?.takeIf { it > 0 }
        if (imdb == null && tmdb == null) throw IOException("This title has no IMDb or TMDB match, so others couldn't find it")
        return PartyItem(if (i.type == MediaType.SERIES) "series" else "movie", i.title.ifBlank { "Untitled" }, i.year, imdb, tmdb)
    }

    fun contains(list: SharedList, ref: PartyItem) = list.items.any { it.item.matches(ref) }

    suspend fun setListed(list: SharedList, ref: PartyItem, listed: Boolean) {
        val updated = call("POST", "/api/lists/${list.id}/items", SharedList.serializer(), buildJsonObject {
            put("item", AppJson.encodeToJsonElement(PartyItem.serializer(), ref))
            put("remove", !listed)
        })!!
        lists = lists.map { if (it.id == updated.id) updated else it }
    }

    suspend fun request(ref: PartyItem) {
        val r = call("POST", "/api/requests", TitleRequest.serializer(), buildJsonObject {
            put("item", AppJson.encodeToJsonElement(PartyItem.serializer(), ref))
        })!!
        requests = listOf(r) + requests.filter { it.id != r.id }
    }
}

/**
 * Reports what plays to the sync server about once a minute and answers whether this profile may go on
 * (§12). Without a connection the last answer of today keeps counting down. Main thread only.
 */
object WatchTime {
    @Serializable
    data class Answer(
        val allowed: Boolean = true,
        val message: String = "",
        /** Seconds left today when it was given. */
        val remaining: Long? = null,
        /** End of the allowed hours. */
        val until: Long = 0,
        val day: String = "",
    )

    data class Playing(val kind: String, val key: String, val title: String, val detail: String)

    private const val USED_UP = "Today's watch time is used up."
    // Limits belong to a profile, so each has its own answer.
    private fun pref() = "watchtime.answer.${Profiles.activeId}"
    private var profile = Profiles.activeId
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var answer: Answer? = null
    private var loaded = false
    /** Watched since the last report that arrived. */
    private var unsentMs = 0L
    private var unsentFor: Playing? = null
    private var lastTick = 0L
    private var askedAt = 0L
    private var asking = false

    /** Once a second while the player is open. Returns why playing must stop, or null. */
    fun tick(playing: Playing, running: Boolean): String? {
        if (!ServerSync.signedIn) return null
        if (profile != Profiles.activeId) { profile = Profiles.activeId; answer = null; loaded = false; askedAt = 0; unsentMs = 0; unsentFor = null }
        if (!loaded) {
            loaded = true
            answer = Store.prefs.getString(pref(), null)?.let { runCatching { AppJson.decodeFromString(Answer.serializer(), it) }.getOrNull() }
        }
        val now = SystemClock.elapsedRealtime()
        if (unsentFor?.key != playing.key) { flush(); unsentFor = playing }
        if (running && lastTick != 0L) unsentMs += (now - lastTick).coerceIn(0, 3000)
        lastTick = now
        unsentFor = playing
        if (!asking && (askedAt == 0L || now - askedAt >= 60_000 && (unsentMs >= 55_000 || blocked() != null))) send(playing)
        return blocked()
    }

    /** The player closed: what is left goes out now, and the next player asks first. */
    fun close() {
        flush()
        lastTick = 0; askedAt = 0
    }

    /** The limits changed: ask at the next tick, if something plays. */
    internal fun askAgain() { askedAt = 0 }

    fun reset() {
        answer = null; unsentMs = 0; unsentFor = null; askedAt = 0
        Store.prefs.edit().remove(pref()).apply()
    }

    private fun flush() {
        val p = unsentFor ?: return
        if (unsentMs >= 5_000 && !asking) send(p)
    }

    private fun blocked(): String? {
        val a = answer ?: return null
        if (a.day != LocalDate.now().toString()) return null
        if (!a.allowed) return a.message.ifEmpty { USED_UP }
        if (a.remaining != null && unsentMs / 1000 >= a.remaining) return USED_UP
        if (a.until > 0 && System.currentTimeMillis() >= a.until) return "Watching isn't allowed any more at this time."
        return null
    }

    private fun send(p: Playing) {
        val ms = unsentMs
        asking = true
        askedAt = SystemClock.elapsedRealtime()
        scope.launch {
            try {
                val a = ServerExtras.call("POST", "/api/playing", Answer.serializer(), buildJsonObject {
                    put("profile", Profiles.activeId)
                    put("seconds", ms / 1000)
                    put("zone", TimeZone.getDefault().id)
                    put("kind", p.kind)
                    put("key", p.key)
                    put("title", p.title)
                    put("detail", p.detail)
                })!!
                unsentMs = (unsentMs - ms / 1000 * 1000).coerceAtLeast(0)
                answer = a
                Store.prefs.edit().putString(pref(), AppJson.encodeToString(Answer.serializer(), a)).apply()
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                // Kept and sent with the next report.
            } finally {
                asking = false
            }
        }
    }
}
