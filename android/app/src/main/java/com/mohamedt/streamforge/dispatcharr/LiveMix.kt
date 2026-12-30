package com.mohamedt.streamforge.dispatcharr

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.mohamedt.streamforge.core.Settings
import com.mohamedt.streamforge.core.Store
import com.mohamedt.streamforge.core.TitleCleaner
import com.mohamedt.streamforge.library.KidsFilter
import com.mohamedt.streamforge.library.Profiles
import java.util.zip.CRC32
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable

/**
 * "All sources": the channels and guides of the other servers and playlists, shown after the active
 * one's in Live TV and the guide. Films and series stay those of the active source.
 *
 * Channel ids only mean something on their own server, so the others' carry a tag of theirs above
 * bit 40. The tag comes from the server's id: favourites and recents stay valid across launches.
 * Main thread only.
 */
object LiveMix {
    private const val SHIFT = 40
    private const val MASK = (1L shl SHIFT) - 1
    private const val PREF = "live.allSources"
    private const val STALE_MS = 15 * 60_000L

    @Serializable
    class Lineup(val categories: List<Category>, val channels: List<Channel>)

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private val loaded = LinkedHashMap<String, Lineup>()
    private val loadedAt = HashMap<String, Long>()
    private var job: Job? = null

    private var chosen by mutableStateOf(Store.prefs.getBoolean(PREF, false))
    /** Needs something to put together. */
    val on: Boolean get() = chosen && DispatcharrRepo.servers.size > 1

    fun choose(all: Boolean) {
        if (chosen == all) return
        chosen = all
        Store.prefs.edit().putBoolean(PREF, all).apply()
        if (all) refresh() else {
            job?.cancel()
            loaded.clear(); loadedAt.clear()
            GuideRepo.dropOthers()
            DispatcharrRepo.lineupsChanged()
        }
    }

    // MARK: Ids

    private fun tag(server: String): Long =
        ((CRC32().apply { update(server.lowercase().toByteArray()) }.value and 0x3FFFFF).coerceAtLeast(1)) shl SHIFT

    fun id(server: String, channel: Long): Long = tag(server) or (channel and MASK)
    fun real(id: Long): Long = id and MASK
    fun isOther(id: Long): Boolean = id ushr SHIFT != 0L
    /** The server a channel is on; null when it is gone. */
    fun server(id: Long): Server? =
        if (!isOther(id)) DispatcharrRepo.active else DispatcharrRepo.servers.firstOrNull { tag(it.id) == id - real(id) }

    private fun prefix(server: String) = "s${tag(server) ushr SHIFT}:"
    fun guideKey(server: String, key: String) = prefix(server) + key

    private fun tagged(server: Server, l: Lineup): Lineup {
        val p = prefix(server.id)
        val hideAdult = Settings.values.hideAdult
        val channels = l.channels.asSequence().filter { !(hideAdult && it.isAdult) && it.id in 0..MASK }.distinctBy { it.id }
            .sortedWith(compareBy<Channel> { it.number ?: Int.MAX_VALUE }.thenBy { it.name })
            .map { it.copy(id = id(server.id, it.id), categoryId = p + it.categoryId, epgId = p + GuideRepo.key(it)) }.toList()
        val used = channels.mapTo(HashSet()) { it.categoryId }
        val categories = l.categories.filter { p + it.id in used }.map { Category(p + it.id, "${server.name} · ${TitleCleaner.splitCategory(it.name).second}") }
        val known = categories.mapTo(HashSet()) { it.id }
        val rest = used.any { it !in known }
        return Lineup(
            if (rest) categories + Category(p + "__other", server.name) else categories,
            if (rest) channels.map { if (it.categoryId in known) it else it.copy(categoryId = p + "__other") } else channels,
        )
    }

    /** The others' lineups in the order of the sources, without the active one. */
    fun lineups(): List<Lineup> {
        if (!on) return emptyList()
        val active = DispatcharrRepo.active?.id
        return DispatcharrRepo.servers.filter { it.id != active }.mapNotNull { loaded[it.id] }.map { if (Profiles.kidsMode) forKids(it) else it }
    }

    private fun forKids(l: Lineup): Lineup {
        val kids = l.categories.filter { KidsFilter.category(it.name.substringAfter(" · ", "")) }
        val ids = kids.mapTo(HashSet()) { it.id }
        return Lineup(kids, l.channels.filter { !it.isAdult && it.categoryId in ids })
    }

    // MARK: Loading

    private fun cacheName(server: String) = "live-lineup-$server.json"

    /** Loads the others one after the other, so a weak box isn't flooded. */
    fun refresh(force: Boolean = false, only: String? = null) {
        if (!on) return
        val running = job?.takeIf { it.isActive }
        if (running != null && !force && only == null) return
        job = scope.launch {
            running?.join()
            val active = DispatcharrRepo.active?.id
            val servers = DispatcharrRepo.servers.filter { it.id != active && (only == null || it.id == only) }
            DispatcharrRepo.lineupsChanged()
            for (s in servers) if (s.id !in loaded) {
                withContext(Dispatchers.IO) { Store.load(Lineup.serializer(), cacheName(s.id)) }?.let { publish(s, it) }
                GuideRepo.loadOther(s, cacheOnly = true)
            }
            for (s in servers) {
                val fresh = loadedAt[s.id]?.let { System.currentTimeMillis() - it < STALE_MS } == true
                if (!fresh || force || only != null) try {
                    val c = client(s)
                    val lineup = withContext(Dispatchers.IO) { Lineup(c.liveCategories(), c.channels()) }
                    loadedAt[s.id] = System.currentTimeMillis()
                    publish(s, lineup)
                    withContext(Dispatchers.IO) { Store.save(Lineup.serializer(), lineup, cacheName(s.id)) }
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Exception) {
                    // Away: what was loaded before stays.
                }
                GuideRepo.loadOther(s)
            }
        }
    }

    private suspend fun publish(server: Server, l: Lineup) {
        val t = withContext(Dispatchers.Default) { tagged(server, l) }
        if (!on || DispatcharrRepo.servers.none { it.id == server.id }) return
        loaded[server.id] = t
        DispatcharrRepo.lineupsChanged()
    }

    internal fun forget(server: String) {
        loaded.remove(server); loadedAt.remove(server)
        Store.file(cacheName(server)).delete()
    }

    fun client(s: Server) = XtreamClient(s, if (s.usesRestStreaming) DispatcharrRest(s) else null)
}

/** A channel's server, how to reach it, and the channel's id there. */
class LiveSource(val server: Server, val client: XtreamClient, val id: Long)
