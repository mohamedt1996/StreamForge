package com.mohamedt.streamforge.library

import android.app.job.JobInfo
import android.app.job.JobParameters
import android.app.job.JobScheduler
import android.app.job.JobService
import android.content.ComponentName
import android.content.Context
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.mohamedt.streamforge.core.Details
import com.mohamedt.streamforge.core.Episode
import com.mohamedt.streamforge.core.MediaItem
import com.mohamedt.streamforge.core.Settings
import com.mohamedt.streamforge.core.Store
import com.mohamedt.streamforge.dispatcharr.DispatcharrRepo
import com.mohamedt.streamforge.metadata.Metadata
import com.mohamedt.streamforge.player.PlaybackSource
import com.mohamedt.streamforge.player.SourceKind
import com.mohamedt.streamforge.player.SourcesModel
import java.io.File
import java.time.LocalDate
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.Serializable

/** A series whose next episodes are kept on this phone or tablet. [note]: why the last one wasn't, if so. */
@Serializable
data class AutoSeries(val item: MediaItem, val profile: String, val note: String? = null)

@Serializable
internal data class AutoState(
    val series: List<AutoSeries> = emptyList(),
    /** Every episode fetched by itself, and how often it was tried. One that was deleted by hand isn't fetched again. */
    val tries: Map<String, Int> = emptyMap(),
)

/**
 * Keeps the next unwatched episodes of chosen series downloaded, also new ones as they come out, and
 * deletes them once watched. Looks when the app opens, after watching, and every few hours in between.
 */
object AutoDownloads {
    private const val FILE = "auto-downloads.json"
    private const val JOB = 5501
    private const val TRIES = 3
    /** Always left free. */
    private const val RESERVE = 1_500_000_000L

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private val lock = Mutex()
    private var state by mutableStateOf(if (Downloads.supported) Store.load(AutoState.serializer(), FILE) ?: AutoState() else AutoState())

    val series: List<AutoSeries> get() = state.series.filter { it.profile == Profiles.activeId }
    fun isOn(item: MediaItem) = series.any { it.item.id == item.id }
    fun isAuto(d: Download) = d.key in state.tries

    private fun save(next: AutoState) {
        if (next == state) return
        state = next
        Store.save(AutoState.serializer(), next, FILE)
    }

    fun set(context: Context, item: MediaItem, on: Boolean) {
        val rest = state.series.filter { !(it.item.id == item.id && it.profile == Profiles.activeId) }
        // Turning it on again also brings back episodes that were deleted.
        val mine = state.tries.filterKeys { !it.startsWith(item.id + "#") || Downloads.all.any { d -> d.key == it } }
        save(state.copy(series = if (on) rest + AutoSeries(item, Profiles.activeId) else rest, tries = mine))
        schedule(context)
        if (on) check(context)
    }

    fun check(context: Context): Job? {
        if (!Downloads.supported || state.series.isEmpty()) return null
        return scope.launch { run(context.applicationContext) }
    }

    private suspend fun run(context: Context) = lock.withLock {
        Downloads.refresh(context)
        if (Settings.values.autoDeleteWatched) {
            // Only episodes that came by themselves: a download the viewer asked for is theirs to delete.
            Downloads.all.filter { it.key in state.tries && it.path != null && Library.isWatched(it.item, it.episode) }.forEach { Downloads.remove(context, it) }
        }
        for (s in series) {
            val note = try { withTimeoutOrNull(120_000) { follow(context, s.item) } } catch (e: CancellationException) { throw e } catch (e: Exception) { e.message }
            save(state.copy(series = state.series.map { if (it.item.id == s.item.id && it.profile == s.profile) it.copy(note = note) else it }))
        }
    }

    /** Null when everything wanted is here or on its way, otherwise what is in the way. */
    private suspend fun follow(context: Context, wanted: MediaItem): String? {
        Metadata.forget(wanted)
        val details = Metadata.details(wanted)
        val item = details.item.copy(id = wanted.id)
        var note: String? = null
        for (ep in next(item, details)) {
            val key = Library.key(item, ep)
            val known = Downloads.find(item, ep)
            val tries = state.tries[key] ?: 0
            val failed = known != null && known.path == null && Downloads.states[key]?.error != null
            if (known != null && !failed) continue
            if (known == null && tries > 0) continue
            if (known != null && tries == 0) continue
            if (tries >= TRIES) { note = "The download failed"; continue }
            val source = source(item, ep)
            if (source == null) { note = "No source to download yet"; continue }
            val free = context.getExternalFilesDir(null)?.let { File(it.path).usableSpace } ?: 0
            if (free < RESERVE + (source.size ?: 0)) return "Not enough free storage"
            Downloads.start(context, item, ep, source)?.let { return it }
            save(state.copy(tries = state.tries + (key to tries + 1)))
        }
        return note
    }

    private suspend fun next(item: MediaItem, details: Details): List<Episode> {
        val count = Settings.values.autoDownloadCount
        // An episode that was started comes along; it is where the viewer goes on.
        val last = Library.latestEpisode(item)?.takeIf { !it.finished }?.episode?.let { it.copy(episode = it.episode - 1) } ?: Library.lastWatchedEpisode(item)?.episode
        val seasons = details.seasons.filter { it > 0 && (last == null || it >= last.season) }.sorted()
        val out = ArrayList<Episode>()
        for (season in seasons.take(4)) {
            out += wanted(Metadata.episodes(details, season), last, LocalDate.now().toString()) { Library.isWatched(item, it) }
            if (out.size >= count) break
        }
        return out.take(count)
    }

    /** What comes after the last watched episode and is out already. */
    internal fun wanted(episodes: List<Episode>, last: Episode?, today: String, watched: (Episode) -> Boolean): List<Episode> {
        val sorted = episodes.distinctBy { it.season to it.episode }.sortedWith(compareBy({ it.season }, { it.episode }))
        val dated = sorted.any { it.airDate != null }
        return sorted.filter { e ->
            val out = when {
                e.xcEpisodeId != null -> true
                e.airDate != null -> e.airDate.take(10) <= today
                // No date among dated ones: not announced yet.
                else -> !dated
            }
            out && !watched(e) && (last == null || e.season > last.season || (e.season == last.season && e.episode > last.episode))
        }
    }

    private suspend fun source(item: MediaItem, ep: Episode): PlaybackSource? {
        val client = DispatcharrRepo.playbackClient(item)
        if (ep.xcEpisodeId != null && client != null) {
            runCatching { client.preparePlayback(null, ep.xcEpisodeId) }
            client.episodeUrl(ep.xcEpisodeId, ep.ext ?: "mp4")?.let { return PlaybackSource("xc-ep-${ep.xcEpisodeId}", SourceKind.Direct(it), item.title, provider = "Server") }
        }
        val model = SourcesModel(item, ep)
        withTimeoutOrNull(45_000) { model.load() }
        val limit = Settings.values.autoDownloadMaxGb * 1_073_741_824L
        return model.sorted.firstOrNull { Downloads.canDownload(it) && (limit == 0L || (it.size ?: 0) <= limit) }
    }

    /** Looks every few hours while the app is closed. */
    fun schedule(context: Context) {
        if (!Downloads.supported) return
        val jobs = context.getSystemService(JobScheduler::class.java)
        if (state.series.isEmpty()) { jobs.cancel(JOB); return }
        val network = if (Settings.values.downloadWifiOnly) JobInfo.NETWORK_TYPE_UNMETERED else JobInfo.NETWORK_TYPE_ANY
        if (jobs.getPendingJob(JOB)?.networkType == network) return
        runCatching {
            jobs.schedule(JobInfo.Builder(JOB, ComponentName(context, AutoDownloadJob::class.java))
                .setPeriodic(4 * 3_600_000L).setRequiredNetworkType(network).setRequiresBatteryNotLow(true).setPersisted(true).build())
        }
    }
}

class AutoDownloadJob : JobService() {
    private var job: Job? = null

    override fun onStartJob(params: JobParameters): Boolean {
        job = AutoDownloads.check(this) ?: return false
        job?.invokeOnCompletion { if (it == null) jobFinished(params, false) }
        return true
    }

    override fun onStopJob(params: JobParameters): Boolean { job?.cancel(); return true }
}
