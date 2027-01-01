package com.mohamedt.streamforge.library

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.mohamedt.streamforge.core.Episode
import com.mohamedt.streamforge.core.MediaItem
import com.mohamedt.streamforge.core.Store
import com.mohamedt.streamforge.dispatcharr.DispatcharrRepo
import com.mohamedt.streamforge.dispatcharr.LiveMix
import com.mohamedt.streamforge.radio.RadioStation
import com.mohamedt.streamforge.sync.RemoteSync
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.serialization.Serializable

@Serializable
data class Progress(
    val key: String,
    val item: MediaItem,
    val episode: Episode? = null,
    val position: Long,
    val duration: Long,
    val updatedAt: Long,
) {
    val fraction: Float get() = if (duration > 0) (position.toFloat() / duration).coerceIn(0f, 1f) else 0f
    val finished: Boolean get() = duration > 0 && (position.toFloat() / duration > 0.92f || duration - position < 120_000)
    val remainingText: String
        get() {
            val mins = ((duration - position) / 60_000).toInt()
            return if (mins >= 60) "${mins / 60}h ${mins % 60}m left" else "${maxOf(1, mins)}m left"
        }
}

@Serializable
private data class LibrarySnapshot(
    val favorites: List<MediaItem> = emptyList(),
    val favoriteChannels: List<Long> = emptyList(),
    val recentChannels: List<Long> = emptyList(),
    val progress: Map<String, Progress> = emptyMap(),
    val watched: Set<String> = emptySet(),
    val hiddenCategories: Set<String> = emptySet(),
    val introMarkers: Map<String, List<Long>> = emptyMap(),
    /** Item + time for each watched key, so watched marks can sync (position = duration). */
    val watchedInfo: Map<String, Progress> = emptyMap(),
    /** Radio, newest first. */
    val favoriteStations: List<RadioStation> = emptyList(),
    val recentStations: List<RadioStation> = emptyList(),
)

/** Favorites, positions, watched marks and channel history. */
object Library {
    /** A profile's library together with whose it is, so a save can never land in another profile's file. */
    private class Loaded(val profile: String, val data: LibrarySnapshot)

    private var loaded by mutableStateOf(Profiles.activeId.let { Loaded(it, read(it)) })
    private val snap: LibrarySnapshot get() = loaded.data

    private fun file(profile: String) = if (profile == Profiles.DEFAULT) "library.json" else "library-$profile.json"
    private fun read(profile: String) = Store.load(LibrarySnapshot.serializer(), file(profile)) ?: LibrarySnapshot()

    val favorites get() = snap.favorites
    /** The active source's, and with "All sources" the others' too. */
    val favoriteChannels: List<Long> get() = shown(snap.favoriteChannels)
    val recentChannels: List<Long> get() = shown(snap.recentChannels)
    val lastChannel: Long? get() = recentChannels.getOrNull(1)

    private fun shown(ids: List<Long>) = if (LiveMix.on) ids else ids.filter { !LiveMix.isOther(it) }

    /** Another source becomes the active one: its channels lose their tag, those of the one before get theirs. */
    internal fun moveChannels(from: String?, to: String?) {
        if (from == to) return
        fun moved(id: Long): Long = when {
            !LiveMix.isOther(id) -> if (from == null) id else LiveMix.id(from, id)
            to != null && LiveMix.id(to, id) == id -> LiveMix.real(id)
            else -> id
        }
        // Every profile: the ids mean the same source for all of them.
        for (p in Profiles.all) updateIn(p.id) { s -> s.copy(favoriteChannels = s.favoriteChannels.map(::moved), recentChannels = s.recentChannels.map(::moved)) }
    }
    val watched get() = snap.watched

    // library.json grows with every watched mark and position; it's written on one background thread
    // (in order), coalescing bursts such as playback progress ticks into a single write.
    private val saveScope = CoroutineScope(SupervisorJob() + Dispatchers.IO.limitedParallelism(1))
    private val saveQueued = AtomicBoolean(false)

    private fun update(transform: (LibrarySnapshot) -> LibrarySnapshot) {
        loaded = Loaded(loaded.profile, transform(snap))
        persist()
        RemoteSync.changed()
    }

    private fun persist() {
        if (!saveQueued.compareAndSet(false, true)) return
        saveScope.launch {
            saveQueued.set(false)
            // Reads the latest snapshot: anything changed after this read queues another write.
            write(loaded)
        }
    }

    private fun write(l: Loaded) = Store.save(LibrarySnapshot.serializer(), l.data, file(l.profile))

    // MARK: Profiles

    /** Libraries of the profiles that aren't active, read when sync needs them. */
    private val others = HashMap<String, LibrarySnapshot>()

    internal fun switchProfile(id: String) {
        val old = loaded
        if (old.profile == id) return
        saveScope.launch { write(old) }
        others[old.profile] = old.data
        loaded = Loaded(id, others.remove(id) ?: read(id))
    }

    internal fun deleteProfile(id: String) {
        others.remove(id)
        saveScope.launch { Store.file(file(id)).delete() }
    }

    private fun of(profile: String): LibrarySnapshot =
        if (profile == loaded.profile) snap else others.getOrPut(profile) { read(profile) }

    private fun updateIn(profile: String, transform: (LibrarySnapshot) -> LibrarySnapshot) {
        if (profile == loaded.profile) return update(transform)
        val changed = Loaded(profile, transform(of(profile)))
        others[profile] = changed.data
        saveScope.launch { write(changed) }
        RemoteSync.changed()
    }

    fun key(item: MediaItem, episode: Episode?) = episode?.let { "${item.id}#${it.season}x${it.episode}" } ?: item.id

    fun isFavorite(item: MediaItem) = snap.favorites.any { it.id == item.id }
    fun setFavorite(item: MediaItem, saved: Boolean) = update { s ->
        val remaining = s.favorites.filter { it.id != item.id }
        s.copy(favorites = if (saved) listOf(item) + remaining else remaining)
    }
    /** Many titles at once, the first one on top: for imported lists. */
    fun addTitles(items: List<MediaItem>, watched: Boolean) = update { s ->
        if (watched) {
            val now = System.currentTimeMillis()
            val info = items.mapIndexed { i, item -> item.id to Progress(item.id, item, null, 0, 0, now - i) }
            s.copy(watched = s.watched + info.map { it.first }, watchedInfo = s.watchedInfo + info, progress = s.progress - info.map { it.first }.toSet())
        } else {
            val ids = items.mapTo(HashSet()) { it.id }
            s.copy(favorites = items + s.favorites.filter { it.id !in ids })
        }
    }
    fun toggleFavorite(item: MediaItem) = update { s ->
        s.copy(favorites = if (isFavorite(item)) s.favorites.filter { it.id != item.id } else listOf(item) + s.favorites)
    }

    fun isFavoriteChannel(id: Long) = id in snap.favoriteChannels
    fun toggleFavoriteChannel(id: Long) = update { s ->
        s.copy(favoriteChannels = if (id in s.favoriteChannels) s.favoriteChannels - id else s.favoriteChannels + id)
    }

    fun recordChannel(id: Long) = update { s -> s.copy(recentChannels = (listOf(id) + s.recentChannels.filter { it != id }).take(20)) }

    // MARK: Radio

    val recentStations: List<RadioStation> get() = snap.recentStations
    /** The favorite stations, those of playlists among them. */
    val favoriteRadio: List<RadioStation>
        get() = snap.favoriteStations + favoriteChannels.mapNotNull { DispatcharrRepo.channel(it) }.filter { it.isRadio }.map { RadioStation.of(it) }

    /** A playlist's station is a channel, and its star is the channel's. */
    fun isFavorite(station: RadioStation): Boolean = station.channelId?.let { isFavoriteChannel(it) } ?: snap.favoriteStations.any { it.id == station.id }

    fun toggleFavorite(station: RadioStation) {
        station.channelId?.let { return toggleFavoriteChannel(it) }
        update { s ->
            s.copy(favoriteStations = if (isFavorite(station)) s.favoriteStations.filter { it.id != station.id }
                else listOf(station.copy(addedAt = System.currentTimeMillis())) + s.favoriteStations)
        }
    }

    fun recordStation(station: RadioStation) = update { s -> s.copy(recentStations = (listOf(station) + s.recentStations.filter { it.id != station.id }).take(30)) }

    fun isHidden(category: String) = category in snap.hiddenCategories
    fun toggleHidden(category: String) = update { s ->
        s.copy(hiddenCategories = if (category in s.hiddenCategories) s.hiddenCategories - category else s.hiddenCategories + category)
    }

    fun progress(item: MediaItem, episode: Episode? = null): Progress? = snap.progress[key(item, episode)]
    fun isWatched(item: MediaItem, episode: Episode? = null) = key(item, episode) in snap.watched

    fun setWatched(item: MediaItem, episode: Episode?, value: Boolean) = update { s ->
        val k = key(item, episode)
        if (value) {
            val info = Progress(k, item, episode, 0, 0, System.currentTimeMillis())
            s.copy(watched = s.watched + k, progress = s.progress - k, watchedInfo = s.watchedInfo + (k to info))
        } else {
            s.copy(watched = s.watched - k, watchedInfo = s.watchedInfo - k)
        }
    }

    fun updateProgress(item: MediaItem, episode: Episode?, position: Long, duration: Long) {
        if (duration < 60_000 || position < 5_000) return
        val k = key(item, episode)
        val p = Progress(k, item, episode, position, duration, System.currentTimeMillis())
        update { s ->
            if (p.finished) s.copy(progress = s.progress - k, watched = s.watched + k, watchedInfo = s.watchedInfo + (k to p))
            else s.copy(progress = s.progress + (k to p))
        }
    }

    fun clearProgress(key: String) = update { s -> s.copy(progress = s.progress - key) }

    val continueWatching: List<Progress>
        get() {
            val seen = HashSet<String>()
            return snap.progress.values.sortedByDescending { it.updatedAt }.filter { seen.add(it.item.id) }
        }

    /** Series whose latest activity is a finished episode (newest first), for an "Up next" row. */
    val upNext: List<Progress>
        get() {
            val inProgress = snap.progress.values.mapTo(HashSet()) { it.item.id }
            val seen = HashSet<String>()
            return snap.watchedInfo.values.filter { it.episode != null && it.item.id !in inProgress }
                .sortedByDescending { it.updatedAt }.filter { seen.add(it.item.id) }.take(20)
        }

    /** Every title with something finished, newest first. */
    val watchedItems: List<MediaItem>
        get() = snap.watchedInfo.values.sortedByDescending { it.updatedAt }.distinctBy { it.item.id }.map { it.item }

    /** The most recently finished episode of a series (null when none is recorded). */
    fun lastWatchedEpisode(item: MediaItem): Progress? =
        snap.watchedInfo.values.filter { it.item.id == item.id && it.episode != null }.maxByOrNull { it.updatedAt }

    fun latestEpisode(item: MediaItem): Progress? =
        snap.progress.values.filter { it.item.id == item.id && it.episode != null }.maxByOrNull { it.updatedAt }

    /** Per-series manual intro markers [start, end] in ms. */
    fun introMarker(seriesKey: String): Pair<Long, Long>? = snap.introMarkers[seriesKey]?.takeIf { it.size == 2 }?.let { it[0] to it[1] }
    fun setIntroMarker(seriesKey: String, start: Long, end: Long) = update { s -> s.copy(introMarkers = s.introMarkers + (seriesKey to listOf(start, end))) }

    /** A position from Trakt: kept when it is newer than what this device knows. */
    fun mergeRemoteProgress(item: MediaItem, episode: Episode?, fraction: Double, durationMs: Long, at: Long) {
        val k = key(item, episode)
        val known = maxOf(snap.progress[k]?.updatedAt ?: 0L, snap.watchedInfo[k]?.updatedAt ?: 0L)
        if (at <= known || fraction <= 0) return
        val length = snap.progress[k]?.duration?.takeIf { it > 0 } ?: durationMs
        val p = Progress(k, item, episode, (length * fraction).toLong(), length, at)
        if (!p.finished) update { s -> s.copy(progress = s.progress + (k to p)) }
    }

    // MARK: Sync. SyncMapping reads and applies through these, for any profile [p].

    internal fun syncProgress(p: String): Map<String, Progress> = of(p).progress
    internal fun syncWatchedInfo(p: String): Map<String, Progress> = of(p).watchedInfo
    internal fun syncWatched(p: String): Set<String> = of(p).watched
    internal fun syncFavorites(p: String): List<MediaItem> = of(p).favorites
    internal fun syncFavoriteChannels(p: String): List<Long> = of(p).favoriteChannels

    internal fun syncFavorite(p: String, item: MediaItem, on: Boolean) = updateIn(p) { s ->
        val without = s.favorites.filter { it.id != item.id }
        s.copy(favorites = if (on) listOf(item) + without else without)
    }

    internal fun syncFavoriteChannel(p: String, id: Long, on: Boolean) = updateIn(p) { s ->
        val without = s.favoriteChannels - id
        s.copy(favoriteChannels = if (on) without + id else without)
    }

    internal fun syncFavoriteStations(p: String): List<RadioStation> = of(p).favoriteStations

    /** A favorite station that came from the sync server; null: no longer one. */
    internal fun syncStation(p: String, id: String, station: RadioStation?) = updateIn(p) { s ->
        s.copy(favoriteStations = (s.favoriteStations.filter { it.id != id } + listOfNotNull(station)).sortedByDescending { it.addedAt ?: 0 })
    }

    /** Sets a pulled position without touching the watched mark (collections sync independently). */
    internal fun syncSetProgress(p: String, k: String, value: Progress) = updateIn(p) { s -> s.copy(progress = s.progress + (k to value)) }

    internal fun syncRemoveProgress(p: String, k: String) = updateIn(p) { s -> s.copy(progress = s.progress - k) }

    internal fun syncPutWatched(p: String, k: String, info: Progress, dropProgress: Boolean) = updateIn(p) { s ->
        s.copy(watched = s.watched + k, watchedInfo = s.watchedInfo + (k to info), progress = if (dropProgress) s.progress - k else s.progress)
    }

    internal fun syncRemoveWatched(p: String, k: String) = updateIn(p) { s -> s.copy(watched = s.watched - k, watchedInfo = s.watchedInfo - k) }

    /** Swaps in the favourite channels of another Dispatcharr server (sync keeps them per server). */
    internal fun syncReplaceFavoriteChannels(p: String, ids: List<Long>) {
        if (ids != of(p).favoriteChannels) updateIn(p) { s -> s.copy(favoriteChannels = ids) }
    }
}
