package com.mohamedt.streamforge.player

import android.content.Context
import android.content.Intent
import android.os.SystemClock
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.mohamedt.streamforge.PlayerActivity
import com.mohamedt.streamforge.core.ControlD
import com.mohamedt.streamforge.radio.RadioPlayer
import com.mohamedt.streamforge.radio.RadioStation
import com.mohamedt.streamforge.core.tr
import com.mohamedt.streamforge.sync.HomeServer
import com.mohamedt.streamforge.sync.ServerSync
import com.mohamedt.streamforge.core.Episode
import com.mohamedt.streamforge.core.Http
import com.mohamedt.streamforge.core.MediaItem
import com.mohamedt.streamforge.core.MediaType
import com.mohamedt.streamforge.core.Settings
import com.mohamedt.streamforge.dispatcharr.Channel
import com.mohamedt.streamforge.dispatcharr.DispatcharrRepo
import com.mohamedt.streamforge.dispatcharr.GuideRepo
import com.mohamedt.streamforge.dispatcharr.Programme
import com.mohamedt.streamforge.dispatcharr.toItem
import com.mohamedt.streamforge.library.Library
import com.mohamedt.streamforge.library.LiveRecorder
import com.mohamedt.streamforge.metadata.IntroDb
import com.mohamedt.streamforge.remote.FilmTime
import com.mohamedt.streamforge.remote.RemoteTv
import com.mohamedt.streamforge.remote.RemoteWire
import com.mohamedt.streamforge.sound.FilmTrack
import com.mohamedt.streamforge.sound.SoundStore
import com.mohamedt.streamforge.sound.SoundTap
import com.mohamedt.streamforge.stremio.Addons
import com.mohamedt.streamforge.stremio.Subtitle
import com.mohamedt.streamforge.sync.PartyPlayer
import com.mohamedt.streamforge.sync.WatchParty
import com.mohamedt.streamforge.sync.WatchTime
import com.mohamedt.streamforge.torrent.TorrServer
import com.mohamedt.streamforge.torrent.TorrentContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

data class PlaybackRequest(
    val item: MediaItem,
    val episode: Episode? = null,
    val source: PlaybackSource,
    val startMs: Long? = null,
    val upcoming: List<Episode> = emptyList(),
    val channelId: Long? = null,
    val channelList: List<Channel> = emptyList(),
    val catchup: Programme? = null,
) {
    val isLive get() = channelId != null && catchup == null
    /** A channel, live or catch-up. Control D is for these only. */
    val isTv get() = channelId != null
}

/** Hands a request to PlayerActivity. */
object Player {
    var pending: PlaybackRequest? = null

    fun play(context: Context, request: PlaybackRequest) {
        // Addon "externalUrl" streams open in another app instead of failing inside the player.
        (request.source.kind as? SourceKind.External)?.let { ext ->
            runCatching {
                context.startActivity(Intent(Intent.ACTION_VIEW, android.net.Uri.parse(ext.url)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            }
            return
        }
        if (com.mohamedt.streamforge.remote.RemotePhone.takes(request)) return
        pending = request
        context.startActivity(Intent(context, PlayerActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
    }

    fun playChannel(context: Context, channel: Channel, list: List<Channel>) {
        // A playlist's radio plays like the directory's: with the screen off, without the video player.
        if (channel.isRadio) return RadioPlayer.play(context, RadioStation.of(channel), list.filter { it.isRadio }.map { RadioStation.of(it) })
        if (com.mohamedt.streamforge.remote.RemotePhone.takes(channel)) return
        val from = DispatcharrRepo.liveSource(channel.id) ?: return
        val url = from.client.playUrl(from.id) ?: return
        Library.recordChannel(channel.id)
        play(context, PlaybackRequest(channel.toItem(from.server.id),
            source = PlaybackSource("live:${channel.id}", SourceKind.Direct(url), channel.name, provider = from.server.name),
            channelId = channel.id, channelList = list.ifEmpty { DispatcharrRepo.channels }))
    }

    fun playCatchup(context: Context, channel: Channel, p: Programme) {
        if (com.mohamedt.streamforge.remote.RemotePhone.takes(channel, p)) return
        val from = DispatcharrRepo.liveSource(channel.id) ?: return
        val url = from.client.catchupUrl(from.id, p.start, p.end) ?: return
        play(context, PlaybackRequest(channel.toItem(from.server.id),
            source = PlaybackSource("catchup:${channel.id}:${p.start}", SourceKind.Direct(url), p.title, provider = from.server.name),
            channelId = channel.id, catchup = p))
    }
}

data class SkipSegment(val kind: String, val start: Long, val end: Long) {
    val label get() = when (kind) { "intro" -> "Skip Intro"; "recap" -> "Skip Recap"; else -> "Skip Credits" }
}

/** Where a phone gets a track of the film from. */
internal sealed interface Shared {
    /** From the TV, which picks it up while it plays. [zero]: what the file calls the film's first moment, in s. */
    class Here(val store: SoundStore, val track: FilmTrack, val zero: Double) : Shared
    /** From the film's own address, where sound is apart from the picture already; the [index]th soundtrack there. */
    class There(val url: String, val headers: Map<String, String>, val index: Int, val zero: Double) : Shared
    data object No : Shared
}

/** Playback state + logic; the UI observes the Compose state fields. */
class PlayerController(private val context: Context, initial: PlaybackRequest) : MpvListener, PartyPlayer {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    val mpv = Mpv(context, this)
    private var pulse = FilmPulse()
    private var pulseFilm = 0
    /** The player has begun to play the file. */
    private var soundRuns = false

    var request by mutableStateOf(initial); private set
    var positionMs by mutableStateOf(0L); private set
    var durationMs by mutableStateOf(0L); private set
    var cachedMs by mutableStateOf(0L); private set
    var paused by mutableStateOf(false); private set
    var buffering by mutableStateOf(true); private set
    var started by mutableStateOf(false); private set
    var status by mutableStateOf<String?>(null); private set
    var error by mutableStateOf<String?>(null); private set
    /** What Control D has to do with the error, once that is known. */
    private var controlDFound by mutableStateOf<ControlD.Finding?>(null)
    /** What to show of it: a refusal that the error tells already isn't said twice. */
    val controlDFinding: String? get() = controlDFound?.takeUnless { it.host != null && it.code != null && liveFinding?.tells(it.host, it.code) == true }?.text
    /** Only channels use Control D, which may block their address or send it elsewhere. */
    val canPlayWithoutControlD: Boolean get() = request.isTv && ControlD.isOn && !homeLost
    /** The error shown is that the home server can't be reached: Tailscale is needed. */
    val homeLost: Boolean get() = error == tr(ServerSync.HOME_HELP)
    private var homeJob: Job? = null
    var audioTracks by mutableStateOf<List<Track>>(emptyList()); private set
    var subtitleTracks by mutableStateOf<List<Track>>(emptyList()); private set
    /** The track shown at the top of the screen next to the main one (mpv marks both as selected). */
    var secondSubtitleId by mutableStateOf<Int?>(null); private set
    val mainSubtitleId: Int? get() = subtitleTracks.firstOrNull { it.selected && it.id != secondSubtitleId }?.id
    var addonSubtitles by mutableStateOf<List<Subtitle>>(emptyList()); private set
    var chapters by mutableStateOf<List<Mpv.Chapter>>(emptyList()); private set
    var segments by mutableStateOf<List<SkipSegment>>(emptyList()); private set
    var nowProgramme by mutableStateOf<Programme?>(null); private set
    var nextProgramme by mutableStateOf<Programme?>(null); private set
    /** Puts addon subtitles on the voices by itself. */
    val subtitleSync = SubtitleSync(context, scope, mpv).also { it.onMoved = { by -> showToast(tr("Subtitles lined up with the voices: %s s", "%+.1f".format(by))) } }
    /** What the viewer set by hand and what was found, together. */
    val subtitleDelay: Double get() = subtitleSync.own + subtitleSync.shift
    var volume by mutableStateOf(100); private set
    var nightMode by mutableStateOf(Settings.values.nightMode); private set
    var toast by mutableStateOf<String?>(null); private set
    /** Why this profile may not watch now (limits set on the sync server), or null. */
    var limit by mutableStateOf<String?>(null); private set
    var numberEntry by mutableStateOf(""); private set

    private var torrentHash: String? = null
    /** Real throughput of this session, fed back into StartEstimator so estimates learn this network. */
    private var throughput = com.mohamedt.streamforge.torrent.ThroughputTracker()
    private var throughputContext: Pair<Boolean, Int?>? = null

    private fun flushThroughput() {
        val ctx = throughputContext
        if (ctx != null && throughput.samples >= 8) {
            com.mohamedt.streamforge.torrent.StartEstimator.record(throughput.peak, ctx.second, ctx.first)
        }
        throughput = com.mohamedt.streamforge.torrent.ThroughputTracker()
        throughputContext = null
    }
    private var lastSaved = 0L
    private var ticks = 0
    private var previousChannel: Long? = null
    private var autoSkipped = HashSet<String>()
    private var numberJob: Job? = null
    private var resolveJob: Job? = null
    private var nextJob: Job? = null
    private val ahead = NextAhead(context, scope)
    /** This episode's source was found while the one before was playing. */
    private var foundAhead = false
    /** Set when mpv reports START_FILE / FILE_LOADED for the current load; events from the replaced file are ignored. */
    private var fileStarted = false
    @Volatile private var fileLoaded = false

    // Recovery after the app was in the background / the stream dropped. While away, mpv's HTTP
    // connections time out, live streams hit EOF and TorrServer may drop the torrent (or the engine may
    // be gone): instead of "Can't play", the source is re-resolved (torrent re-added, fresh headers) and
    // reloaded at the last position, or a live channel is re-tuned, behind the buffering UI.
    private var inBackground = false
    private var backgroundedAt = 0L
    /** Set when the player leaves the screen; cleared after a stretch of healthy playback. While set,
     *  load failures, errors and stalls are retried instead of shown. */
    private var unhealthySinceBackground = false
    private var lastProgressAt = SystemClock.elapsedRealtime()
    private var lastProgressPos = -1L
    private var healthyTicks = 0
    private var recoveryAttempts = 0
    /** Where playback last failed. The retry budget only resets once playback is well past it: reloading
     *  starts a little earlier, so a spot that always fails would otherwise replay forever. */
    private var failureMs: Long? = null
    /** When the engine last answered for this torrent, and when it last received data for it. */
    private var torrentAnsweredAt = Long.MIN_VALUE / 2
    private var torrentDataAt = Long.MIN_VALUE / 2
    private var recoveryJob: Job? = null
    // Live: how the channel was opened, whether its quality fits, and how often it ran dry.
    private var livePlan: LivePlan? = null
    private var liveJudge: LiveJudge? = null
    private var liveSpeed = 0.0
    private var liveStalls = 0
    private var playedFile = false
    /** Looking for another way to open a channel that didn't start. */
    private var liveWay: Job? = null
    /** Asks what a channel that doesn't start sends instead. */
    private var liveWhy: Job? = null
    private var liveFinding by mutableStateOf<LiveCheck.Finding?>(null)
    /** Ways tried since the channel was chosen. */
    private var liveTries = 0
    private var openedAt = 0L
    private var waitedMore = false
    /** Files the player began with. */
    private var files = 0
    private var foregroundJob: Job? = null
    private var lastFailure: String? = null
    // Falling back to other sources of the same movie / episode.
    var findingAlternative by mutableStateOf(false); private set
    private var alternativeJob: Job? = null
    private val attemptedSources = HashSet<String>()
    /** Automatic switches since playback was last healthy. */
    private var autoSwitches = 0
    /** Bumped by every [load], so work started for an older load never touches a newer one. */
    @Volatile private var loadGeneration = 0
    private var resolving = false
    /** What the user asked for (mpv's own pause also flips at keep-open EOF and when leaving the app). */
    private var userPaused = false
    /** mpv was paused because the player left the screen (Home on TV, screen off). */
    private var pausedForBackground = false

    val isLive get() = request.isLive
    val title get() = request.catchup?.title ?: if (isLive) currentChannel?.name ?: request.item.title else request.item.title
    val subtitle: String?
        get() = request.episode?.let { "${it.code} · ${it.title}" } ?: if (isLive) nowProgramme?.title else request.item.year?.toString()
    val currentChannel: Channel? get() = request.channelId?.let { id -> request.channelList.firstOrNull { it.id == id } ?: DispatcharrRepo.channel(id) }
    val nextEpisode: Episode? get() = request.upcoming.firstOrNull()
    val activeSegment: SkipSegment? get() = segments.firstOrNull { positionMs in it.start until it.end - 1500 }
    val showNextCard: Boolean get() = !sleepAtEnd && Settings.values.autoplayNext && nextEpisode != null && durationMs > 300_000 && (durationMs - positionMs) in 1L..35_000L
    /** How far behind the live edge the timeshift buffer is playing. */
    val behindLiveMs: Long get() = if (isLive && cachedMs > 0) maxOf(0, cachedMs - positionMs - Settings.values.liveBufferSeconds * 1000L) else 0

    /** Trakt was told that this title is playing. */
    private var scrobbling = false

    private fun scrobble(action: String) {
        if (isLive || request.catchup != null || durationMs <= 0) return
        scrobbling = action != "stop"
        com.mohamedt.streamforge.metadata.Trakt.scrobble(action, request.item, request.episode, positionMs * 100.0 / durationMs)
    }

    private fun stopScrobble() { if (scrobbling) scrobble("stop") }

    // Sleep timer state. Declared before init: load() runs there and resets it.

    /** When to stop (epoch ms), or null. */
    var sleepAt by mutableStateOf<Long?>(null); private set
    /** Stop when this film or episode ends instead of playing the next one. */
    var sleepAtEnd by mutableStateOf(false); private set
    /** The timer ran out: the screen may turn off until playback resumes. */
    var asleep by mutableStateOf(false); private set

    /** The address being played, for casting. */
    var playingUrl by mutableStateOf<String?>(null); private set
    var playingHeaders: Map<String, String> = emptyMap(); private set
    /** With those the channel must be asked with. */
    val sentHeaders: Map<String, String> get() = playingHeaders + livePlan?.own.orEmpty()
    /** This title was sent to a Chromecast. */
    var casting = false
    var choosingCast by mutableStateOf(false)

    // Sharing the sound with phones, see below. Before init as well.

    /** What the player reads through while phones listen. */
    private var tap: SoundTap? = null
    /** This film didn't play through it. */
    private var tapRefused = false
    private var tappedAt = 0L
    private val sharing = Mutex()
    private var format by mutableStateOf<String?>(null)
    /** Where the player was last told to begin. */
    private var beganAt: Double? = null

    init {
        RadioPlayer.makeWay()
        load(initial)
        scope.launch {
            while (isActive) {
                delay(1000)
                tick()
            }
        }
        WatchParty.attach(this)
    }

    // MARK: Watch together

    override val partyItem get() = request.item
    override val partyEpisode get() = request.episode
    override val partyNextEpisode get() = nextEpisode
    override val partyPositionMs get() = positionMs
    override val partyDurationMs get() = durationMs
    override val partyPaused get() = paused
    override val partyReady get() = started && !buffering && !inBackground && error == null

    override fun partyFollow(positionMs: Long?, paused: Boolean?) {
        if (positionMs != null) jumpTo(positionMs)
        if (paused != null && paused != this.paused) applyPause(paused)
    }

    override fun partyPlayNext() = playNextEpisode()
    override fun partyMessage(text: String) = showToast(text)

    /** Opens a room for this title. */
    fun startWatchParty() {
        scope.launch {
            try {
                WatchParty.create(this@PlayerController)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                showToast(e.message ?: "Couldn't start watching together")
            }
        }
    }

    // MARK: Sharing the sound with phones (docs/REMOTE.md, "Hearing the film")

    /** Phones can have this film's soundtracks. */
    val sharesSound: Boolean get() = !request.isTv && !casting && !tapRefused && (format == "hls" || format in TAPPED)

    /** What the player opens: the film's own address, or while phones listen the one where its sound is picked up. */
    private fun opening(r: PlaybackRequest, url: String, headers: Map<String, String>): Pair<String, Map<String, String>> {
        tap?.close()
        tap = null
        if (RemoteTv.listeners == 0 || tapRefused || r.isTv || casting || !SoundTap.suits(url)) return url to headers
        // About as much sound as the player reads ahead, but never what a small TV box can't spare.
        val most = (Runtime.getRuntime().maxMemory() / 8).coerceIn(12L shl 20, 48L shl 20)
        val through = runCatching { SoundTap(url, headers, most) }.getOrNull() ?: return url to headers
        tap = through
        tappedAt = SystemClock.elapsedRealtime()
        return through.address to emptyMap()
    }

    /** A track for a phone, from [at] on. The first phone makes the player open the film again, through the tap. */
    internal suspend fun share(film: Int, id: Int, text: Boolean, at: Double, phone: String): Shared {
        // The phone may be quicker than the film.
        withTimeoutOrNull(20_000) { while (film == loadGeneration && !fileLoaded && error == null) delay(100) }
        if (film != loadGeneration || !fileLoaded || !sharesSound) return Shared.No
        val list = (if (text) subtitleTracks.filter { it.isText } else audioTracks).filter { !it.external }
        val wanted = list.firstOrNull { it.id == id } ?: return Shared.No
        val url = playingUrl ?: return Shared.No
        val zero = mpv.double("demuxer-start-time") ?: 0.0
        if (format == "hls") return if (!text && RemoteWire.reachable(url)) Shared.There(url, playingHeaders, list.indexOf(wanted) + 1, zero) else Shared.No
        return sharing.withLock {
            if (film != loadGeneration) return Shared.No
            if (tap == null && !openThroughTap(phone)) return Shared.No
            val tracks = withContext(Dispatchers.IO) { tap?.store?.tracks(10_000) }
            // Files hold them in the order that the player counts them in.
            val track = tracks?.firstOrNull { it.number == wanted.source && it.isText == text } ?: tracks?.filter { it.isText == text }?.takeIf { it.size == list.size }?.getOrNull(list.indexOf(wanted))
            if (track == null) {
                // A kind of file or sound that can't be picked up here.
                if (tracks == null) tapRefused = true
                return Shared.No
            }
            if (!text) {
                // Just opened, or the TV just jumped.
                withTimeoutOrNull(5_000) { while (tap?.store?.covers(track.number, at + zero) == false) delay(100) }
                // The player read this part before the phone came, and it is no longer kept: read it again.
                if (tap?.store?.covers(track.number, at + zero) == false && kotlin.math.abs(positionMs / 1000.0 - at) < 10 && SystemClock.elapsedRealtime() - tappedAt > 30_000) openThroughTap(phone)
            }
            val store = tap?.store ?: return Shared.No
            if (film == loadGeneration) Shared.Here(store, track, zero) else Shared.No
        }
    }

    /** Opens the film again at the same moment, so that its sound passes by. A short wait on the TV. */
    private suspend fun openThroughTap(phone: String): Boolean {
        val url = playingUrl ?: return false
        if (recoveryJob != null || resolving || mpv.destroyed) return false
        val generation = loadGeneration
        // What isn't inside the film has to be added again.
        val added = subtitleTracks.filter { it.external }.mapNotNull { t -> mpv.externalFile(t)?.let { Triple(it, t, t.id == mainSubtitleId) } }
        val at = positionMs / 1000.0
        val (address, headers) = opening(request, url, playingHeaders)
        if (tap == null) return false
        showToast(tr("%s is joining with its own sound", phone))
        buffering = true
        // Events of the file being replaced must not count for the new one.
        fileStarted = false; fileLoaded = false
        lastProgressAt = SystemClock.elapsedRealtime(); lastProgressPos = -1; healthyTicks = 0
        mpv.setStartPrecision(exact = true)
        open(address, at, headers)
        withTimeoutOrNull(30_000) { while (generation == loadGeneration && !fileLoaded && tap != null) delay(50) }
        if (generation != loadGeneration || !fileLoaded || tap == null) return false
        for ((file, t, shown) in added) mpv.command("sub-add", file, if (shown) "select" else "auto", t.title ?: "", t.lang ?: "")
        return true
    }

    private fun open(address: String, at: Double?, headers: Map<String, String>) {
        beganAt = at
        mpv.load(address, at, headers, title = request.catchup?.title ?: request.item.title)
    }

    /** The film didn't open through the tap: then phones go without, and the TV plays it as ever. */
    private fun openWithoutTap(): Boolean {
        val url = playingUrl ?: return false
        if (tap == null) return false
        tapRefused = true
        tap?.close()
        tap = null
        fileStarted = false; fileLoaded = false
        lastProgressAt = SystemClock.elapsedRealtime(); lastProgressPos = -1
        open(url, if (started) positionMs / 1000.0 else beganAt, playingHeaders)
        return true
    }

    private fun load(r: PlaybackRequest) {
        stopScrobble()
        alternativeJob?.cancel(); alternativeJob = null
        findingAlternative = false
        if (r.item.id != request.item.id || r.episode != request.episode) { attemptedSources.clear(); autoSwitches = 0 }
        attemptedSources += r.source.id
        val newTitle = r.item.id != request.item.id || r.episode != request.episode
        if (newTitle) { WatchParty.moving(this); ahead.clear(r.source) }
        foundAhead = false
        request = r
        playingUrl = null
        livePlan = null; liveJudge = null
        liveWay?.cancel(); liveWay = null; liveWhy?.cancel(); liveWhy = null; liveFinding = null; liveTries = 0
        if (newTitle) WatchParty.changed(this)
        positionMs = 0; durationMs = 0; cachedMs = 0; started = false; buffering = true; error = null; status = null
        controlDFound = null
        homeJob?.cancel(); homeJob = null
        fileStarted = false; fileLoaded = false
        segments = emptyList(); addonSubtitles = emptyList(); autoSkipped.clear(); subtitleSync.clear()
        loadGeneration++
        val generation = loadGeneration
        tapRefused = false; format = null
        recoveryJob?.cancel(); recoveryJob = null
        recoveryAttempts = 0; failureMs = null; lastFailure = null
        lastProgressAt = SystemClock.elapsedRealtime(); lastProgressPos = -1
        // New content always plays: mpv keeps `pause` across loadfile (and keep-open pauses at EOF).
        userPaused = false; pausedForBackground = false; asleep = false
        mpv.setFlag("pause", false)
        // Finding out what a channel offers takes a moment: the one before must not play on under its name.
        if (r.isLive) mpv.command("stop")
        // Track numbers belong to one file: the next one could show a random language.
        mpv.set("secondary-sid", "no")
        resolveJob?.cancel()
        resolving = true
        resolveJob = scope.launch {
            try {
                val (url, headers) = resolve(r.source)
                if (generation != loadGeneration) return@launch
                mpv.setStartPrecision(exact = !r.source.isTorrent)
                val start = r.startMs?.let { it / 1000.0 } ?: resume(r)
                // Before the plan: that asks the home server when no address is saved.
                lookForHome(url)
                val plan = if (r.isLive) LiveTuner.plan(r.channelId, url) else null
                if (generation != loadGeneration) return@launch
                lastProgressAt = SystemClock.elapsedRealtime()
                playingUrl = url; playingHeaders = headers
                follow(plan)
                val (address, sent) = opening(r, url, headers)
                beganAt = start
                mpv.load(plan?.url ?: address, start, sent + plan?.sent.orEmpty(), r.isLive, r.catchup?.title ?: r.item.title, plan?.ownList == true, plan?.limit, r.isTv)
                resolving = false
                if (r.isLive) refreshProgramme()
                loadSubtitles(r)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                // A newer load owns the state now; and a failure after mpv.load (guide, subtitles) isn't a playback error.
                if (generation != loadGeneration || !resolving) return@launch
                resolving = false
                val message = e.message ?: "Can't play this"
                lastFailure = message
                if (unhealthySinceBackground) {
                    // E.g. the player left the screen while the torrent was still being fetched.
                    scheduleRecovery(message)
                } else {
                    fail(message)
                }
            }
        }
    }

    private fun resume(r: PlaybackRequest): Double? {
        if (r.isLive || r.catchup != null) return null
        val p = Library.progress(r.item, r.episode) ?: return null
        return if (!p.finished && p.position > 30_000) (p.position - 5_000) / 1000.0 else null
    }

    private suspend fun resolve(source: PlaybackSource): Pair<String, Map<String, String>> = when (val k = source.kind) {
        is SourceKind.Direct -> (HomeServer.live(k.url) ?: k.url) to k.headers
        is SourceKind.External -> throw IllegalStateException("This source opens outside the app")
        is SourceKind.Recording -> {
            val rest = DispatcharrRepo.restClient() ?: throw IllegalStateException("Sign in with your Dispatcharr account to play recordings.")
            rest.recordingUrl(k.id) to rest.recordingHeaders()
        }
        is SourceKind.Torrent -> {
            if (!TorrServer.configured) throw IllegalStateException("Torrent streaming needs a TorrServer. Set one in Settings → Torrents.")
            val (url, hash) = TorrServer.resolve(k.source) { status = it }
            torrentHash = hash
            TorrServer.contexts[hash] = TorrentContext(request.item.title, request.episode?.code, request.item.poster, k.source.addonName)
            url to TorrServer.authHeaders
        }
    }

    private suspend fun loadSubtitles(r: PlaybackRequest) {
        if (r.channelId != null) return
        val type = if (r.episode != null) "series" else "movie"
        val id = r.episode?.let { e -> e.stremioVideoId ?: r.item.imdbId?.let { "$it:${e.season}:${e.episode}" } } ?: r.item.stremioId ?: return
        val subs = r.source.subtitles + runCatching { Addons.subtitles(type, id, r.source.size, r.source.filename) }.getOrDefault(emptyList())
        val pref = Settings.values.subtitleLanguage
        addonSubtitles = subs.sortedWith(compareBy<Subtitle> { !it.lang.startsWith(pref) }.thenBy { it.lang })
    }

    private suspend fun loadSegments() {
        if (!Settings.values.skipIntros || isLive) return
        val r = request
        val found = mutableListOf<SkipSegment>()
        // Chapters named like intros/credits.
        for ((i, c) in chapters.withIndex()) {
            val name = c.title.lowercase()
            val end = chapters.getOrNull(i + 1)?.time ?: continue
            val kind = when {
                listOf("intro", "opening", " op", "theme").any { name.contains(it) } -> "intro"
                listOf("recap", "previously").any { name.contains(it) } -> "recap"
                listOf("credits", "ending", " ed", "outro").any { name.contains(it) } -> "credits"
                else -> null
            } ?: continue
            found += SkipSegment(kind, (c.time * 1000).toLong(), (end * 1000).toLong())
        }
        // Manual per-series marker.
        if (r.episode != null) Library.introMarker(r.item.id)?.let { (s, e) -> found += SkipSegment("intro", s, e) }
        // TheIntroDB.
        val remote = IntroDb.segments(r.item.tmdbId, r.item.imdbId, r.episode?.season, r.episode?.episode, durationMs.takeIf { it > 0 })
        for (s in remote) if (found.none { it.kind == s.kind }) found += SkipSegment(s.kind, s.start, s.end)
        segments = found
    }

    // MARK: Controls

    // MARK: Sleep timer

    fun sleepIn(minutes: Int) { sleepAtEnd = false; sleepAt = System.currentTimeMillis() + minutes * 60_000L; showToast("Stopping in $minutes minutes") }
    fun sleepAfterThis() {
        val end = nowProgramme?.end
        if (isLive) { if (end != null) { sleepAt = end; sleepAtEnd = false; showToast("Stopping at the end of this programme") } }
        else { sleepAt = null; sleepAtEnd = true; showToast("Stopping at the end") }
    }
    fun cancelSleep() { sleepAt = null; sleepAtEnd = false; showToast("Sleep timer off") }

    private fun fallAsleep() {
        sleepAt = null; sleepAtEnd = false
        if (!paused) setPausedByUser(true)
        asleep = true
    }

    /** False once the player was paused because it left the screen: a finished call must not restart it. */
    val canResumeAfterInterruption: Boolean get() = !inBackground || mpv.playsWithoutVideo

    fun togglePause() { setPausedByUser(!paused) }

    /** Pause/play on the user's behalf (controls, remote keys). */
    fun setPausedByUser(pause: Boolean) {
        applyPause(pause)
        WatchParty.userPaused(this, pause)
    }

    private fun applyPause(pause: Boolean) {
        userPaused = pause
        if (!pause) asleep = false
        pausedForBackground = false
        // Play pressed on the lock screen or a headset: sound only until the player is back on screen.
        if (!pause && inBackground) mpv.dropVideo()
        // Paused time is not a stall.
        lastProgressAt = SystemClock.elapsedRealtime()
        mpv.setFlag("pause", pause)
    }

    /** Long jumps in a torrent land on the keyframe just before the target, usually a few seconds early,
     *  unless [exact] is set. */
    fun seekTo(ms: Long, exact: Boolean = false) {
        if (isLive && !Settings.values.timeshiftMinutes.let { it > 0 }) return
        jumpTo(ms, exact)
        WatchParty.userChanged(this)
    }

    private fun jumpTo(ms: Long, exact: Boolean = true) {
        val target = if (durationMs > 0) ms.coerceIn(0L, maxOf(0L, durationMs - 1000L)) else maxOf(0, ms)
        // An exact seek first downloads everything from the keyframe to the target, which on a torrent
        // about doubles the wait.
        failureMs = null
        val toKeyframe = !exact && request.source.isTorrent && kotlin.math.abs(target - positionMs) > 60_000
        positionMs = target
        mpv.seek(target / 1000.0, exact = !toKeyframe)
    }

    fun seekBy(deltaMs: Long) {
        if (isLive) { mpv.seek(deltaMs / 1000.0, relative = true); return }
        seekTo(positionMs + deltaMs)
    }

    fun goLive() { if (isLive) mpv.seek(maxOf(0.0, (cachedMs / 1000.0) - Settings.values.liveBufferSeconds)) }

    fun skipSegment() {
        val s = activeSegment ?: return
        if (s.kind == "credits" && nextEpisode != null) playNextEpisode() else seekTo(s.end, exact = true)
    }

    fun markIntro(start: Boolean) {
        if (request.episode == null) return
        val existing = Library.introMarker(request.item.id)
        if (start) {
            Library.setIntroMarker(request.item.id, positionMs, existing?.second?.takeIf { it > positionMs } ?: (positionMs + 90_000))
            showToast("Intro start saved for this series")
        } else {
            Library.setIntroMarker(request.item.id, existing?.first ?: maxOf(0, positionMs - 90_000), positionMs)
            showToast("Intro end saved for this series")
        }
        scope.launch { loadSegments() }
    }

    fun selectAudio(t: Track) { mpv.set("aid", t.id.toString()); refreshTracks(); subtitleSync.newSound() }
    fun selectSubtitle(t: Track?) {
        // mpv refuses a track that is already the second subtitle.
        if (t != null && t.id == secondSubtitleId) mpv.set("secondary-sid", "no")
        mpv.set("sid", t?.id?.toString() ?: "no")
        refreshTracks()
    }
    /** Null turns the second subtitle off. */
    fun selectSecondSubtitle(t: Track?) { mpv.set("secondary-sid", t?.id?.toString() ?: "no"); refreshTracks() }
    fun loadAddonSubtitle(s: Subtitle) { mpv.command("sub-add", s.url, "select", s.lang, s.lang); scope.launch { delay(800); refreshTracks() } }
    fun changeSubtitleDelay(delta: Double) { subtitleSync.own += delta; subtitleSync.leave() }
    fun changeVolume(delta: Int) { volume = (volume + delta).coerceIn(0, 200); mpv.set("volume", volume.toString()); showToast("Volume $volume%") }
    fun toggleNightMode() {
        nightMode = !nightMode
        mpv.setNightMode(nightMode)
        Settings.update { it.copy(nightMode = nightMode) }
        showToast(if (nightMode) "Night mode on" else "Night mode off")
    }

    fun retry() {
        controlDFound = null
        if (started) {
            // Pick up where playback stopped (re-resolving the source), not from the original start.
            recoveryJob?.cancel(); recoveryJob = null
            recoveryAttempts = 0
            error = null
            scheduleRecovery("retry", delayMs = 0)
        } else {
            load(request)
        }
    }

    val canTryAnotherSource: Boolean
        get() = request.channelId == null && (request.item.type == MediaType.MOVIE || request.item.type == MediaType.SERIES)

    /** The current source is given up on: move to the next one when that's allowed, otherwise show the error. */
    private fun fail(message: String) {
        if (findingAlternative || homeLost) return
        val episode = request.episode
        if (foundAhead && !started && !request.source.isTorrent && episode != null) {
            // The link may have expired since it was found: look again.
            foundAhead = false
            return startEpisode(episode, request.upcoming)
        }
        if (recoveryAttempts == 0 && usesSavedAddress && !ServerSync.homeUnreachable) {
            // The saved address may be out of date: straight to the try that asks the server.
            recoveryAttempts = 1
            scheduleRecovery(message, delayMs = 0)
            return
        }
        // Never start something new while the user isn't watching.
        if (Settings.values.autoSwitchSource && canTryAnotherSource && autoSwitches < MAX_AUTO_SWITCHES &&
            !inBackground && !userPaused && !pausedForBackground) {
            autoSwitches++
            error = null
            buffering = true
            status = "That source failed. Trying another…"
            findAlternative(message)
        } else {
            status = null
            error = liveFinding?.text ?: message
            buffering = false
            askWhy()
            askControlD()
        }
    }

    /** A playlist channel that never started: what it sends says more than what the player makes of it. */
    private fun askWhy() {
        val plan = livePlan?.takeIf { it.channel != null } ?: return
        if (!isLive || started || liveFinding != null) return
        val generation = loadGeneration
        liveWhy?.cancel()
        liveWhy = scope.launch {
            val finding = LiveTuner.why(plan)
            if (generation != loadGeneration) return@launch
            liveWhy = null
            if (error == null || homeLost) return@launch
            liveFinding = finding
            finding.text?.let { error = it }
        }
    }

    /** For a channel that didn't start from the app's own list. False when there is nothing else to try. */
    private fun openAnotherWay(): Boolean {
        val plan = livePlan?.takeIf { it.ownList } ?: return false
        if (!isLive || started || liveTries >= 6 || mpv.destroyed) return false
        if (liveWay != null) return true
        buffering = true
        status = tr("Trying another way…")
        val generation = loadGeneration
        liveWay = scope.launch {
            val (next, finding) = LiveTuner.another(plan)
            if (generation != loadGeneration) return@launch
            liveWay = null
            // What was wrong with the first one is what there is to tell when none works.
            if (liveFinding == null && !finding.isFine) liveFinding = finding
            if (started || recoveryJob != null || error != null || mpv.destroyed) return@launch
            if (next.isLocked) {
                fileStarted = false
                mpv.command("stop")
                return@launch fail(finding.text.orEmpty())
            }
            follow(next)
            reopen(next)
        }
        return true
    }

    /** Nothing opened after a while: look what the channel sends in the meantime. What can't become a picture isn't worth the wait. */
    private fun lookEarly() {
        val plan = livePlan?.takeIf { it.channel != null } ?: return
        if (!isLive || started || fileLoaded || liveWay != null || liveWhy != null || recoveryJob != null || resolving || error != null || inBackground) return
        val waited = SystemClock.elapsedRealtime() - openedAt
        if (!plan.ownList) {
            if (waited > 30_000 && liveFinding?.isFinal == true) {
                fileStarted = false
                mpv.command("stop")
                fail(liveFinding?.text ?: "The channel isn't responding.")
            }
            return
        }
        if (waited <= 10_000) return
        val generation = loadGeneration
        val since = openedAt
        liveWhy = scope.launch {
            val finding = LiveTuner.why(plan)
            if (generation != loadGeneration) return@launch
            liveWhy = null
            if (openedAt != since) return@launch
            // Enough video comes: the player just needs its time, once.
            if (finding.isFine && !waitedMore) { waitedMore = true; openedAt = SystemClock.elapsedRealtime() + 10_000; return@launch }
            if (started || fileLoaded || recoveryJob != null || error != null) return@launch
            if (liveFinding == null && !finding.isFine) liveFinding = finding
            openAnotherWay()
        }
    }

    /** A playlist channel whose own address is saved on this device. */
    private val usesSavedAddress: Boolean
        get() = request.isLive && request.channelId?.let { DispatcharrRepo.liveSource(it) }?.let { it.client.savedUrl(it.id) } != null

    /**
     * For something on the home network that doesn't start: with the home server out of reach, say so
     * (Tailscale is off) instead of retrying for nothing.
     */
    private fun lookForHome(url: String) {
        if (homeJob?.isActive == true) return // Still looking since the last try.
        // A playlist channel plays without the server: its trouble is its own.
        if (usesSavedAddress) return
        val server = HomeServer.ADDRESSES.firstOrNull { url.startsWith("$it/") }
        if (!HomeServer.isNear(url) || (server == null && !HomeServer.isHome(ServerSync.serverUrl))) return
        val generation = loadGeneration
        homeJob = scope.launch {
            val up = HomeServer.answering().ifEmpty { delay(2_000); HomeServer.answering() }
            val playing = started && error == null && lastProgressPos >= 0 && SystemClock.elapsedRealtime() - lastProgressAt < 2_500
            if (generation != loadGeneration || playing || findingAlternative || inBackground || mpv.destroyed) return@launch
            if (up.isNotEmpty()) {
                if (server == null || server in up) return@launch
                // It moved to its other address.
                HomeServer.current = up.first()
                // Still asking the address that is gone.
                if (resolving) { resolveJob?.cancel(); resolving = false }
                recoveryJob?.cancel(); recoveryJob = null
                scheduleRecovery("the server's address changed", delayMs = 0)
            } else if (ServerSync.online()) {
                homeJob = null
                recoveryJob?.cancel(); recoveryJob = null
                fail(tr(ServerSync.HOME_HELP))
            }
        }
    }

    private fun askControlD() {
        controlDFound = null
        val url = playingUrl
        if (!canPlayWithoutControlD || url == null) return
        val generation = loadGeneration
        scope.launch {
            // Each quality can have a host of its own, and Control D goes by host.
            val quality = livePlan?.let { it.master?.variants?.getOrNull(it.index)?.url }
            // What the channel is asked with, or it may refuse for that alone.
            val headers = livePlan?.sent.orEmpty()
            val found = withContext(Dispatchers.IO) { runCatching { ControlD.diagnose(url, headers)?.let { if (it.isClean && quality != null) ControlD.diagnose(quality, headers) ?: it else it } }.getOrNull() }
            if (generation == loadGeneration && error != null) controlDFound = found
        }
    }

    fun playWithoutControlD() {
        ControlD.pause()
        retry()
    }

    /** The error panel's button; never goes back to a source that was already tried. */
    fun tryAnotherSource() = findAlternative(null)

    /** [failure]: what triggered an automatic switch, shown if nothing else is playable. */
    private fun findAlternative(failure: String?) {
        if (!canTryAnotherSource || findingAlternative) return
        findingAlternative = true
        recoveryJob?.cancel(); recoveryJob = null
        val generation = loadGeneration
        val original = request
        val resumeAt = if (started) maxOf(0L, positionMs - 2_000L) else original.startMs
        val wasTorrent = original.source.isTorrent
        alternativeJob = scope.launch {
            val model = SourcesModel(original.item, original.episode)
            try {
                model.load()
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                // Whatever arrived before the failure can still be used.
            }
            if (generation != loadGeneration) return@launch
            findingAlternative = false
            val next = model.sorted.firstOrNull {
                it.kind !is SourceKind.External && it.id !in attemptedSources && it.kind != original.source.kind &&
                    // Torrents share the user's IP address with peers: only switch to one by itself from another torrent.
                    (failure == null || !it.isTorrent || wasTorrent)
            }
            if (next == null) {
                status = null
                buffering = false
                error = failure ?: "No other source is available. Try again later or check your addons."
                askControlD()
                return@launch
            }
            saveProgress(force = true)
            flushThroughput()
            torrentHash?.let { old ->
                torrentHash = null
                CoroutineScope(Dispatchers.IO).launch { runCatching { TorrServer.drop(old) } }
            }
            load(original.copy(source = next, startMs = resumeAt))
        }
    }

    /** A new request while the (singleTask) player is already open, e.g. from PiP. */
    fun open(r: PlaybackRequest) {
        saveProgress(force = true)
        flushThroughput()
        val old = torrentHash
        val newHash = (r.source.kind as? SourceKind.Torrent)?.source?.infoHash
        if (old != null && old != newHash) {
            torrentHash = null
            CoroutineScope(Dispatchers.IO).launch { runCatching { TorrServer.drop(old) } }
        }
        previousChannel = null
        if (paused) mpv.setFlag("pause", false)
        load(r)
    }

    /** Leaving the player without PiP (Home on TV, screen off): don't keep playing audio in the background. */
    fun pauseForBackground() {
        inBackground = true
        backgroundedAt = SystemClock.elapsedRealtime()
        unhealthySinceBackground = true
        healthyTicks = 0
        foregroundJob?.cancel()
        if (!paused) {
            pausedForBackground = true
            mpv.setFlag("pause", true)
        }
    }

    /**
     * The player is on screen again (PlayerActivity.onStart). It stays paused if it was paused for the
     * background, but anything that failed meanwhile (error, unloaded file, stream ran dry) is reloaded
     * now, and a torrent's engine/torrent are revived, so pressing Play works.
     */
    fun onForeground() {
        if (!inBackground) return
        inBackground = false
        val away = SystemClock.elapsedRealtime() - backgroundedAt
        lastProgressAt = SystemClock.elapsedRealtime()
        foregroundJob?.cancel()
        foregroundJob = scope.launch {
            // Let the surface come back and mpv report its state.
            delay(1500)
            foregroundCheck(away)
        }
    }

    private suspend fun foregroundCheck(away: Long) {
        if (recoveryJob != null || resolving || mpv.destroyed) return
        val eof = mpv.flag("eof-reached")
        val nearEnd = durationMs > 0 && positionMs >= durationMs - 20_000
        if (error != null || (fileStarted && mpv.flag("idle-active")) || (eof && (isLive || !nearEnd))) {
            recoveryAttempts = 0
            error = null
            scheduleRecovery(lastFailure ?: "returned from the background", delayMs = 0)
            return
        }
        val torrent = request.source.kind as? SourceKind.Torrent ?: return
        if (away < 3_000) return
        // The engine may have died or dropped the torrent meanwhile: revive it and re-add the torrent with
        // its trackers before mpv reconnects to /stream by hash alone.
        val generation = loadGeneration
        val health = TorrServer.ensureRunning()
        if (generation != loadGeneration || recoveryJob != null) return
        if (health.restarted || !health.reachable) {
            scheduleRecovery(TorrServer.lastError ?: "the torrent engine restarted", delayMs = 0)
        } else {
            runCatching { TorrServer.add(torrent.source) }
        }
    }

    /** Watches for a stall after a background trip and resets the retry budget once playback is healthy. */
    private fun trackHealth() {
        val now = SystemClock.elapsedRealtime()
        val progressing = now - lastProgressAt < 2_500
        if (progressing && !paused) {
            healthyTicks++
            if (healthyTicks >= 20 && isPastFailure) {
                recoveryAttempts = 0
                autoSwitches = 0
                failureMs = null
                lastFailure = null
                if (!inBackground) unhealthySinceBackground = false
            }
        } else if (!paused) {
            healthyTicks = 0
        }
        if (!unhealthySinceBackground || inBackground || recoveryJob != null || findingAlternative || resolving || userPaused || pausedForBackground ||
            error != null || !fileStarted || !(started || isLive)) return
        val limit = if (isLive) 15_000L else if (torrentHash != null) torrentStallLimit else 20_000L
        if (now - lastProgressAt > limit) scheduleRecovery("playback stalled")
    }

    private val isPastFailure: Boolean
        get() = failureMs?.let { positionMs > it + 20_000 } ?: true

    /** How long a torrent may stall before it is reloaded. mpv carries on by itself when peers come back,
     *  while a reload throws the buffer away and repeats the last seconds, so be patient as long as the
     *  engine answers, and more so while data still arrives. */
    private val torrentStallLimit: Long
        get() {
            val now = SystemClock.elapsedRealtime()
            if (now - torrentAnsweredAt > 15_000) return 30_000L
            return if (now - torrentDataAt < 15_000) 180_000L else 90_000L
        }

    /**
     * Reloads the current source behind the buffering UI: VOD/torrent/catch-up at the last position
     * (re-resolved: torrent re-added, fresh headers), live channels re-tuned at the live edge (the
     * timeshift buffer starts over). Keeps the pause state. After [MAX_RECOVERY_ATTEMPTS] failures in a
     * row the error is shown.
     */
    private fun scheduleRecovery(reason: String, delayMs: Long? = null) {
        if (recoveryJob != null || findingAlternative || homeLost || mpv.destroyed) return
        liveWay?.cancel(); liveWay = null; liveWhy?.cancel(); liveWhy = null
        recoveryAttempts++
        if (recoveryAttempts > MAX_RECOVERY_ATTEMPTS) {
            fail(lastFailure ?: if (isLive) "The channel isn't responding." else "Playback stopped: $reason")
            return
        }
        val attempt = recoveryAttempts
        val wait = delayMs ?: longArrayOf(500L, 2_000L, 5_000L)[minOf(attempt - 1, 2)]
        val r = request
        val generation = loadGeneration
        // A reload that failed before reaching its start position can report 0: keep the real one.
        val from = if (positionMs < 5_000) maxOf(positionMs, failureMs ?: 0L) else positionMs
        if (started && !r.isLive) failureMs = maxOf(from, failureMs ?: 0L)
        val resumeAt: Double? = when {
            r.isLive -> null
            started -> maxOf(0L, from - 2_000L) / 1000.0
            else -> r.startMs?.let { it / 1000.0 } ?: resume(r)
        }
        val stayPaused = userPaused || pausedForBackground
        // The saved address may have changed: the second try asks the server, or already the first when nothing was
        // seen yet from that address.
        val asksServer = attempt == 2 || attempt == 1 && !started && livePlan?.fromMemory == true
        error = null
        buffering = true
        status = if (attempt == 1) "Reconnecting…" else "Reconnecting… (try $attempt of $MAX_RECOVERY_ATTEMPTS)"
        recoveryJob = scope.launch {
            try {
                if (wait > 0) delay(wait)
                if (generation != loadGeneration) return@launch
                // Pooled connections may have died while the app was away.
                Http.evictIdleConnections()
                var source = r.source
                val channelId = r.channelId
                if (r.isLive && channelId != null) {
                    DispatcharrRepo.liveSource(channelId)?.let {
                        if (asksServer && !ServerSync.homeUnreachable) it.client.liveUrl(it.id) else it.client.playUrl(it.id)
                    }?.let { source = source.copy(kind = SourceKind.Direct(it)) }
                }
                val (url, headers) = resolve(source)
                if (generation != loadGeneration) return@launch
                lastProgressPos = -1
                lookForHome(url)
                val plan = if (r.isLive) LiveTuner.plan(channelId, url) else null
                if (generation != loadGeneration) return@launch
                // Exact, also for torrents: starting at the keyframe would repeat more of what was just seen.
                mpv.setStartPrecision(exact = true)
                // Events of the file being replaced must not count for the new one.
                fileStarted = false; fileLoaded = false
                lastProgressAt = SystemClock.elapsedRealtime(); lastProgressPos = -1; healthyTicks = 0
                recoveryJob = null
                mpv.setFlag("pause", stayPaused)
                playingUrl = url; playingHeaders = headers
                follow(plan)
                val (address, sent) = opening(r, url, headers)
                beganAt = resumeAt
                mpv.load(plan?.url ?: address, resumeAt, sent + plan?.sent.orEmpty(), r.isLive, r.catchup?.title ?: r.item.title, plan?.ownList == true, plan?.limit, r.isTv)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                if (generation != loadGeneration) return@launch
                lastFailure = e.message ?: "Can't play this"
                recoveryJob = null
                scheduleRecovery(lastFailure ?: reason)
            }
        }
    }

    /** keep-open reports EOF both at the real end and when the connection died mid-file. */
    private fun handleEndOfStream() {
        if (recoveryJob != null || !fileLoaded) return
        if (isLive) {
            // Live streams don't end: the connection was cut. Re-tune.
            scheduleRecovery("stream ended")
            return
        }
        val reachedEnd = if (durationMs <= 0) started else positionMs >= durationMs - 20_000
        if (reachedEnd) onEnded() else scheduleRecovery("the stream was interrupted")
    }

    // MARK: Live TV

    private fun follow(plan: LivePlan?) {
        livePlan = plan
        liveJudge = plan?.master?.takeIf { LiveTuner.adapts && plan.ownList }?.let { LiveJudge(it, plan.index) }
        liveStalls = 0
        playedFile = false
        liveTries++
        waitedMore = false
        openedAt = SystemClock.elapsedRealtime()
    }

    /** Once a second: another quality when this one doesn't fit the connection. */
    private fun checkQuality() {
        val judge = liveJudge ?: return
        if (!fileLoaded || recoveryJob != null || liveWay != null || resolving || userPaused || pausedForBackground || inBackground || error != null) return
        val next = judge.tick((mpv.double("cache-speed") ?: 0.0) * 8, waiting = !started || buffering, started = started)
        judge.learned?.let { if (it != liveSpeed) { liveSpeed = it; LiveTuner.learned(it, judge.isLimit) } }
        if (next == null) return
        val plan = livePlan?.let { LiveTuner.open(it, next) } ?: return
        judge.opened(next)
        livePlan = plan
        reopen(plan)
    }

    /** The same channel from another list or address, without the start of a new one. */
    private fun reopen(plan: LivePlan) {
        playedFile = false
        // Events of the file being replaced must not count for the new one.
        fileStarted = false; fileLoaded = false
        lastProgressAt = SystemClock.elapsedRealtime(); lastProgressPos = -1; healthyTicks = 0
        buffering = true
        mpv.load(plan.url, null, playingHeaders + plan.sent, live = true, title = request.item.title, ownList = plan.ownList, limit = plan.limit)
    }

    /** A live channel ran dry: each time, gather a little more before going on, so it stops less often. */
    private fun ranDry() {
        liveStalls++
        val base = Settings.values.liveBufferSeconds
        mpv.set("cache-pause-wait", maxOf(base, minOf(10, base + 2 * liveStalls)).toString())
    }

    private val channelIndex: Int? get() = request.channelId?.let { id -> request.channelList.indexOfFirst { it.id == id }.takeIf { it >= 0 } }

    fun zap(offset: Int) {
        val list = request.channelList
        val i = channelIndex ?: return
        if (list.isEmpty()) return
        switchChannel(list[(i + offset + list.size) % list.size])
    }

    fun switchChannel(channel: Channel) {
        val from = DispatcharrRepo.liveSource(channel.id) ?: return
        val url = from.client.playUrl(from.id) ?: return
        previousChannel = request.channelId
        Library.recordChannel(channel.id)
        load(request.copy(item = channel.toItem(from.server.id), channelId = channel.id, catchup = null, startMs = null,
            source = PlaybackSource("live:${channel.id}", SourceKind.Direct(url), channel.name, provider = from.server.name)))
    }

    fun lastChannel() {
        val id = previousChannel ?: Library.lastChannel ?: return
        val ch = request.channelList.firstOrNull { it.id == id } ?: DispatcharrRepo.channel(id) ?: return
        switchChannel(ch)
    }

    /** Digits from a remote / keyboard: tune after a short pause. */
    fun typeDigit(d: Int) {
        if (!isLive) return
        numberEntry = (numberEntry + d).take(5)
        numberJob?.cancel()
        numberJob = scope.launch {
            delay(1500)
            val n = numberEntry.toIntOrNull()
            numberEntry = ""
            val ch = DispatcharrRepo.channels.firstOrNull { it.number == n }
            if (ch != null) switchChannel(ch) else showToast("No channel $n")
        }
    }

    private suspend fun refreshProgramme() {
        val ch = currentChannel ?: return
        GuideRepo.ensure(ch)
        nowProgramme = GuideRepo.now(ch)
        nextProgramme = GuideRepo.next(ch)
    }

    // MARK: Episodes

    fun playNextEpisode() {
        val next = request.upcoming.firstOrNull() ?: return
        if (nextJob?.isActive == true) return
        saveProgress(force = true)
        com.mohamedt.streamforge.library.Downloads.source(request.item, next)?.let {
            load(request.copy(episode = next, source = it, startMs = null, upcoming = request.upcoming.drop(1)))
            return
        }
        startEpisode(next, request.upcoming.drop(1))
    }

    private fun startEpisode(episode: Episode, upcoming: List<Episode>) {
        nextJob = scope.launch {
            status = "Finding ${episode.code}…"
            buffering = true
            val found = ahead.sources(request.item, episode)
            val sources = found ?: SourcesModel(request.item, episode).also { it.load() }
            val pick = AheadRules.pick(sources.sorted, request.source)
            if (pick == null) { error = "No source found for ${episode.code}"; buffering = false; return@launch }
            load(request.copy(episode = episode, source = pick, startMs = null, upcoming = upcoming))
            foundAhead = found != null
        }
    }

    /** Gets the next episode ready while this one finishes, if it's going to follow. */
    private fun getNextReady() {
        mpv.settleAhead(playingHeaders)
        val next = nextEpisode ?: return
        val stopsFirst = sleepAtEnd || sleepAt?.let { it < System.currentTimeMillis() + durationMs - positionMs } == true
        if (!Settings.values.autoplayNext || stopsFirst || nextJob?.isActive == true || !started || isLive || paused || casting ||
            limit != null || error != null || recoveryJob != null || findingAlternative) return
        val credits = segments.filter { it.kind == "credits" && it.start > durationMs / 2 }.minOfOrNull { it.start }
        ahead.tick(request.item, next, request.source, positionMs, durationMs, credits, tap == null && RemoteTv.listeners == 0, mpv)
    }

    // MARK: mpv events

    /** Where the film is, for phones that go along with it; null for live TV. Any thread. */
    fun filmTime(): FilmTime? {
        if (request.isLive) return null
        val film = loadGeneration
        val clock = if (fileLoaded) mpv.clock() else null
        val now = SystemClock.elapsedRealtimeNanos()
        if (clock == null) return FilmTime(now / 1e6, positionMs / 1000.0, 0.0, film)
        return FilmTime(now / 1e6, clock.position + (now - clock.at) / 1e9 * clock.speed, clock.speed, film)
    }

    /** Listens for the big moments while a phone wants to shake with them; films and episodes only. */
    fun measureIfWanted() {
        if (!soundRuns) return
        if (RemoteTv.wantsShakes && !request.isTv) mpv.measure(::heard)
        // Otherwise it stays until the next film: taking it out is a tiny skip in the sound.
        else if (request.isTv) mpv.measure(null)
    }

    /** On the thread that reads the measurements. */
    private fun heard(frame: PulseFrame) {
        val film = loadGeneration
        // What is left of another film, or of before a jump.
        if (!fileLoaded || frame.time < positionMs / 1000.0 - 1 || frame.time > positionMs / 1000.0 + 10) return
        if (film != pulseFilm) { pulseFilm = film; pulse = FilmPulse() }
        pulse.feed(frame).forEach { RemoteTv.shake(it.copy(film = film)) }
    }

    override fun onProperty(name: String, value: Any?) {
        when (name) {
            "time-pos" -> if (fileLoaded) (value as? Double)?.let {
                positionMs = (it * 1000).toLong()
                if (kotlin.math.abs(positionMs - lastProgressPos) > 50) {
                    lastProgressPos = positionMs
                    lastProgressAt = SystemClock.elapsedRealtime()
                }
                if (it > 0.3 && !started) onStarted()
            }
            "duration" -> durationMs = ((value as? Double) ?: 0.0).times(1000).toLong()
            "pause" -> {
                val now = value as? Boolean ?: false
                if (now != paused && started && scrobbling) scrobble(if (now) "pause" else "start")
                paused = now
            }
            // Between two channels nothing is loaded, and the spinner stays.
            "paused-for-cache" -> if (fileLoaded || !isLive) {
                val now = value as? Boolean ?: false
                if (now && !buffering && playedFile && isLive) ranDry()
                buffering = now
            }
            "core-idle" -> {
                if (value == false) {
                    if (fileLoaded) playedFile = true
                    if (started) buffering = false
                }
                RemoteTv.filmTurned()
            }
            "demuxer-cache-time" -> cachedMs = ((value as? Double) ?: 0.0).times(1000).toLong()
            "eof-reached" -> if (value == true) handleEndOfStream()
            "track-list" -> refreshTracks()
            "chapter-list" -> { chapters = mpv.chapters(); scope.launch { loadSegments() } }
        }
    }

    override fun onEvent(id: Int) {
        when (id) {
            // After a jump, among others.
            Mpv.EVENT_PLAYBACK_RESTART -> { soundRuns = true; RemoteTv.filmTurned(); measureIfWanted() }
            Mpv.EVENT_START_FILE -> { fileStarted = true; files++; soundRuns = false }
            Mpv.EVENT_FILE_LOADED -> {
                fileLoaded = true; status = null; error = null; refreshTracks(); chapters = mpv.chapters()
                format = mpv.string("file-format")
                // A recovery reload that stays paused never reports "playing": drop the spinner here.
                if (started && (userPaused || pausedForBackground)) buffering = false
                // Asked to play on at the end of a file, mpv pauses again at once, and the next file would start that way.
                if (!userPaused && !pausedForBackground) mpv.setFlag("pause", false)
            }
            // END_FILE of the file being replaced (channel zap, next episode) arrives before START_FILE of the new one: ignore it.
            Mpv.EVENT_END_FILE -> if (fileStarted && recoveryJob == null && liveWay == null && !findingAlternative && error == null) {
                // The next try leaves out a quality that never showed a picture.
                if (started && isLive && !playedFile) livePlan?.let { LiveTuner.failed(it) }
                if (!fileLoaded && openWithoutTap()) {
                    // Opening it directly.
                } else if (!started && openAnotherWay()) {
                    // Looking for it.
                } else if (started || unhealthySinceBackground) {
                    // Failed mid-playback or right after a background trip (dead connection): retry with
                    // backoff before showing anything. keep-open means a normal end never sends END_FILE.
                    lastFailure = if (isLive) "The channel isn't responding." else "Playback failed."
                    scheduleRecovery("playback failed")
                } else {
                    val failed = request
                    val file = files
                    scope.launch {
                        delay(1500)
                        // A plain playlist ends too, and what it names starts after it.
                        if (!started && request === failed && file == files && recoveryJob == null && liveWay == null) {
                            fail(if (isLive) "The channel isn't responding." else "Playback failed.")
                        }
                    }
                }
            }
        }
    }

    private fun onStarted() {
        started = true
        livePlan?.let { LiveTuner.worked(it) }
        buffering = false
        status = null
        scrobble("start")
        if (canChangeSource) SourceChoices.played(request.item, request.episode, request.source)
        scope.launch { loadSegments() }
        WatchParty.started(this)
    }

    /** Films and episodes; live TV and catch-up have one source. */
    /** The torrent being played, for "What's wrong?" when it stops. */
    val torrentSource get() = (request.source.kind as? SourceKind.Torrent)?.source

    val canChangeSource: Boolean
        get() = !request.isLive && request.catchup == null && (request.item.type == MediaType.MOVIE || request.item.type == MediaType.SERIES)

    /** Plays the same title from another source, from the same moment. */
    fun changeSource(source: PlaybackSource) {
        val at = if (started) (positionMs - 2_000).coerceAtLeast(0) else request.startMs
        open(request.copy(source = source, startMs = at))
    }

    private fun onEnded() {
        if (isLive) return
        saveProgress(force = true)
        stopScrobble()
        if (sleepAtEnd) fallAsleep()
        else if (Settings.values.autoplayNext && nextEpisode != null) playNextEpisode()
    }

    private fun refreshTracks() {
        val all = mpv.tracks()
        audioTracks = all.filter { it.type == "audio" }
        subtitleTracks = all.filter { it.type == "sub" }
        secondSubtitleId = mpv.string("secondary-sid")?.toIntOrNull()
    }

    private suspend fun tick() {
        saveProgress(force = false)
        trackHealth()
        sleepAt?.let { if (System.currentTimeMillis() >= it) fallAsleep() }
        if (isLive && ++ticks % 10 == 0) mpv.enforceDiskBudget()
        if (isLive) { checkQuality(); lookEarly() }
        if (!isLive && !casting) subtitleSync.tick(positionMs / 1000.0, durationMs / 1000.0, started && !buffering && !inBackground && error == null)
        WatchParty.tick(this)
        limit = WatchTime.tick(watching(), running = partyReady && !paused)
        if (limit != null && !paused) applyPause(true)
        getNextReady()
        activeSegment?.let { s ->
            if (Settings.values.autoSkip && s.kind != "credits" && autoSkipped.add("${s.kind}${s.start}")) {
                seekTo(s.end, exact = true)
                showToast(s.label.replace("Skip", "Skipped"))
            }
        }
        val hash = torrentHash
        if (hash != null) {
            runCatching { TorrServer.status(hash) }.getOrNull()?.let {
                torrentAnsweredAt = SystemClock.elapsedRealtime()
                if (it.downloadSpeed > 10_000) torrentDataAt = torrentAnsweredAt
                if (buffering && !started) status = "Buffering · ${it.activePeers} peers · ${(it.downloadSpeed / 1024 / 1024).let { s -> "%.1f".format(s) }} MB/s"
                if (!isLive) {
                    throughputContext = true to (request.source.seeders ?: it.seeders)
                    throughput.add(it.downloadSpeed)
                }
            }
        } else if (!isLive && !paused && request.source.kind is SourceKind.Direct && throughput.samples < 40) {
            // Only the first seconds count: once mpv's cache is full it stops reading at full speed.
            mpv.double("cache-speed")?.let { throughputContext = false to null; throughput.add(it) }
        }
        if (isLive) nowProgramme?.let { if (it.end < System.currentTimeMillis()) refreshProgramme() }
    }

    /** Frames per second of the current video, once known. */
    fun videoFps(): Double? = mpv.double("container-fps")?.takeIf { it > 1 }

    private fun watching(): WatchTime.Playing {
        val item = request.item
        val id = item.imdbId ?: item.tmdbId?.let { "tmdb:$it" } ?: item.id
        return when {
            isLive -> WatchTime.Playing("live", "live:${request.channelId}", title, nowProgramme?.title.orEmpty())
            request.catchup != null -> WatchTime.Playing("live", "catchup:${request.channelId}:${request.catchup?.start}", title, currentChannel?.name.orEmpty())
            item.type == MediaType.SERIES -> WatchTime.Playing("series", "series:$id:${request.episode?.code}", item.title, subtitle.orEmpty())
            item.type == MediaType.MOVIE -> WatchTime.Playing("movie", "movie:$id", item.title, "")
            else -> WatchTime.Playing("other", item.id, item.title, "")
        }
    }

    fun saveProgress(force: Boolean) {
        if (!started || isLive || durationMs <= 0 || casting) return
        if (!force && kotlin.math.abs(positionMs - lastSaved) < 10_000) return
        lastSaved = positionMs
        Library.updateProgress(request.item, request.episode, positionMs, durationMs)
    }

    /** Starts or stops recording live TV to this device. */
    fun toggleRecording() {
        val active = LiveRecorder.active
        if (active != null) {
            LiveRecorder.stop()
            showToast("Saved the recording of ${active.channel}")
            return
        }
        val channel = currentChannel ?: return
        val from = DispatcharrRepo.liveSource(channel.id) ?: return
        val url = from.client.playUrl(from.id) ?: return
        LiveRecorder.start(nowProgramme?.title?.ifBlank { null } ?: channel.name, channel.name, channel.icon, url, from.client.liveHeaders(from.id))
        showToast(if (LiveRecorder.active != null) "Recording to this device" else LiveRecorder.notice ?: "Couldn't start recording")
    }

    fun showToast(text: String) {
        toast = text
        scope.launch { delay(1800); if (toast == text) toast = null }
    }

    fun release() {
        stopScrobble()
        WatchParty.detach(this)
        WatchTime.close()
        saveProgress(force = true)
        ahead.clear(request.source)
        flushThroughput()
        tap?.close()
        // The Chromecast goes on reading a torrent from the same server.
        if (!casting) torrentHash?.let { h -> CoroutineScope(Dispatchers.IO).launch { TorrServer.drop(h) } }
        scope.cancel()
        mpv.destroy()
    }

    private companion object {
        /** Files whose soundtracks can be told apart as they pass. */
        val TAPPED = setOf("mkv", "webm", "mov,mp4,m4a,3gp,3g2,mj2")
        const val MAX_RECOVERY_ATTEMPTS = 3
        const val MAX_AUTO_SWITCHES = 3
    }
}
