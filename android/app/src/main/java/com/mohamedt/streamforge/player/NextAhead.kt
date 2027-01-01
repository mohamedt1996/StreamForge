package com.mohamedt.streamforge.player

import android.content.Context
import android.net.ConnectivityManager
import android.os.SystemClock
import com.mohamedt.streamforge.core.Episode
import com.mohamedt.streamforge.core.MediaItem
import com.mohamedt.streamforge.core.Settings
import com.mohamedt.streamforge.library.Downloads
import com.mohamedt.streamforge.sync.HomeServer
import com.mohamedt.streamforge.torrent.TorrServer
import com.mohamedt.streamforge.ui.Perf
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

/** When to look for the next episode, how much of it to load, and which of its sources to play. */
object AheadRules {
    /** Early enough for a slow addon, late enough that its links still work when they are needed. */
    fun isDue(positionMs: Long, durationMs: Long, creditsMs: Long?): Boolean =
        durationMs > 0 && (durationMs - positionMs < 180_000 || creditsMs != null && positionMs > creditsMs - 60_000)

    /** How long what was found may be used. Addons' links can expire. */
    const val KEEPS_MS = 600_000L

    /** The most to load of an episode that may not be watched. [costly]: mobile data or a hotspot. [saving]: Data Saver. */
    fun megabytes(cache: Int, lowEnd: Boolean, costly: Boolean, saving: Boolean): Int =
        if (saving) 0 else minOf(cache, if (costly) 6 else if (lowEnd) 24 else 64)

    /** Like the one playing: the same addon and quality group (Stremio "bingeGroup"), or the same provider and resolution. */
    fun alike(sorted: List<PlaybackSource>, current: PlaybackSource): PlaybackSource? =
        sorted.firstOrNull { it.bingeGroup != null && it.bingeGroup == current.bingeGroup }
            ?: sorted.firstOrNull { it.provider == current.provider && it.resolution == current.resolution }

    fun pick(sorted: List<PlaybackSource>, current: PlaybackSource): PlaybackSource? = alike(sorted, current) ?: sorted.firstOrNull()

    /** Torrents share the viewer's IP address with peers: never one ahead of time, unless a torrent is playing already. */
    fun mayLoad(next: PlaybackSource, current: PlaybackSource): Boolean = when (val k = next.kind) {
        is SourceKind.Direct -> "://" in k.url
        is SourceKind.Torrent -> current.isTorrent
        else -> false
    }
}

/**
 * Gets the next episode ready while this one finishes. First its sources are found. Once the player has read this
 * episode to its end, and the connection is free, the start of the next one is loaded. Which source plays is still
 * decided when the episode is due, so whatever the viewer changed until then counts.
 */
class NextAhead(private val context: Context, private val scope: CoroutineScope) {
    private var found: SourcesModel? = null
    private var foundAt = 0L
    private var looks = 0
    private var search: Job? = null
    /** The torrent the engine was given. */
    private var torrent: String? = null
    private var torrentJob: Job? = null
    private var torrentFailed = false
    private var ticks = 0

    private fun isFor(item: MediaItem, episode: Episode) = found?.let { it.item.id == item.id && it.episode == episode } == true

    /**
     * Once a second while an episode plays that another one follows. [direct]: the next one will be opened at its own
     * address, and not at the one where phones pick up its sound (SoundTap): only then can its start be loaded here.
     */
    fun tick(item: MediaItem, next: Episode, source: PlaybackSource, positionMs: Long, durationMs: Long, creditsMs: Long?, direct: Boolean, mpv: Mpv) {
        ticks++
        keepTorrent()
        if (!AheadRules.isDue(positionMs, durationMs, creditsMs) || Downloads.source(item, next) != null) return
        val age = SystemClock.elapsedRealtime() - foundAt
        if (!isFor(item, next) || (search == null && age > AheadRules.KEEPS_MS)) {
            clear(source)
            look(SourcesModel(item, next))
        }
        val model = found
        if (search != null || model == null) return
        if (looks == 1 && age > 20_000) {
            looks = 2
            // An addon may not have answered the first time.
            if (AheadRules.alike(model.sorted, source) == null) return look(SourcesModel(item, next))
        }
        if (!mpv.canLoadAhead || torrent != null || torrentFailed) return
        val pick = AheadRules.pick(model.sorted, source)?.takeIf { AheadRules.mayLoad(it, source) } ?: return
        if (!direct && !pick.isTorrent) return
        load(pick, mpv)
    }

    private fun look(model: SourcesModel) {
        if (looks == 0) found = model
        looks++
        search = scope.launch {
            try {
                model.load()
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                // Whatever arrived before the failure can still be used.
            }
            if (model.sources.isNotEmpty()) found = model
            foundAt = SystemClock.elapsedRealtime()
            search = null
        }
    }

    private fun load(pick: PlaybackSource, mpv: Mpv) {
        val network = context.getSystemService(ConnectivityManager::class.java)
        val costly = network?.isActiveNetworkMetered == true
        val saving = network?.restrictBackgroundStatus == ConnectivityManager.RESTRICT_BACKGROUND_STATUS_ENABLED
        when (val k = pick.kind) {
            is SourceKind.Direct -> {
                val limit = AheadRules.megabytes(Settings.values.cacheMb, Perf.lowEnd(context), costly, costly && saving)
                if (limit > 0) mpv.loadAhead(HomeServer.live(k.url) ?: k.url, k.headers, limit)
            }
            is SourceKind.Torrent -> {
                if (torrentJob != null) return
                torrent = k.source.infoHash
                // The engine loads tens of megabytes at once: on mobile data it only finds the peers ahead of time.
                val loads = !TorrServer.embedded || !costly
                torrentJob = scope.launch {
                    try {
                        TorrServer.prepare(k.source, loads)
                    } catch (e: CancellationException) {
                        throw e
                    } catch (_: Exception) {
                        torrent = null
                        torrentFailed = true
                    }
                    torrentJob = null
                }
            }
            else -> {}
        }
    }

    /** The engine forgets a torrent that nothing reads after half a minute, unless it is asked about. */
    private fun keepTorrent() {
        val hash = torrent ?: return
        if (ticks % 10 != 0 || torrentJob != null) return
        torrentJob = scope.launch {
            try {
                TorrServer.status(hash)
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                torrent = null
            }
            torrentJob = null
        }
    }

    /** The sources found for an episode, or null when they still have to be looked for. */
    suspend fun sources(item: MediaItem, episode: Episode): SourcesModel? {
        if (!isFor(item, episode)) return null
        if (looks == 1) search?.join()
        return found?.takeIf { isFor(item, episode) && it.sources.isNotEmpty() && SystemClock.elapsedRealtime() - foundAt < AheadRules.KEEPS_MS }
    }

    /** Something else plays now, or nothing. [source]: what goes on playing. */
    fun clear(source: PlaybackSource) {
        search?.cancel(); search = null
        torrentJob?.cancel(); torrentJob = null
        found = null
        foundAt = 0
        looks = 0
        torrentFailed = false
        torrent?.let { hash ->
            val used = (source.kind as? SourceKind.Torrent)?.source?.infoHash
            if (!hash.equals(used, ignoreCase = true)) CoroutineScope(Dispatchers.IO).launch { TorrServer.drop(hash) }
        }
        torrent = null
    }
}
