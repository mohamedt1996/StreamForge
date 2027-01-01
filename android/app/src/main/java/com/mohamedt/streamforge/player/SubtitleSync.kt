package com.mohamedt.streamforge.player

import android.content.Context
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.mohamedt.streamforge.core.Http
import com.mohamedt.streamforge.core.Settings
import com.mohamedt.streamforge.ui.Perf
import dev.jdtech.mpv.MPVLib
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.math.abs
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONObject

/**
 * Puts a subtitle from an addon on the voices by itself. It listens to what the player has already loaded, so it
 * costs no data: pieces of it are written to a small file, a second, silent player turns that into plain sound, and
 * [VoiceDetector] says where somebody speaks. [HeardVoices] then finds the shift that puts the subtitle there.
 */
class SubtitleSync(private val context: Context, private val scope: CoroutineScope, private val mpv: Mpv) {
    enum class State { OFF, LISTENING, MOVED, IN_TIME, UNSURE, UNDONE }

    var state by mutableStateOf(State.OFF); private set
    /** What is added to the subtitle's times now, in seconds, on top of the viewer's own delay. */
    var shift by mutableStateOf(0.0); private set
    private var ownState by mutableStateOf(0.0)
    /** The viewer's own delay. */
    var own: Double
        get() = ownState
        set(value) { ownState = value; push() }
    /** Called when a subtitle was moved, with the shift. */
    var onMoved: (Double) -> Unit = {}

    /** A weak TV gets small pieces, so the picture never waits. */
    private val plan = if (Perf.lowEnd(context)) SyncPlan(3e6) else SyncPlan()
    private var hearing = Hearing()
    private val fits = HashMap<String, SubtitleFit>()
    /** Subtitles the viewer moved or put back by hand: theirs stays. */
    private val left = HashSet<String>()
    private var address: String? = null
    private var times: SubtitleTimes? = null
    private var reading: Job? = null
    private var listening: Job? = null
    private var broken = 0
    /** What was heard before hasn't been held against this subtitle yet. */
    private var due = false

    /** Another film, or another sound of it. */
    fun clear() {
        listening?.cancel(); listening = null
        reading?.cancel(); reading = null
        plan.clear(); hearing = Hearing(); fits.clear(); left.clear()
        address = null; times = null; broken = 0
        state = State.OFF
        move(0.0)
    }

    /** Another sound track: what was heard no longer counts, what was found does. */
    fun newSound() { listening?.cancel(); listening = null; plan.clear(); hearing = Hearing() }

    /** The viewer set the delay by hand: nothing moves by itself any more, only a known drift goes on. */
    fun leave() {
        val a = address ?: return
        left += a
        if (state == State.LISTENING) state = State.UNDONE
    }

    fun undo() {
        val a = address ?: return
        left += a; fits -= a
        state = State.UNDONE
        move(0.0)
    }

    fun again() {
        val a = address ?: return
        left -= a; fits -= a; broken = 0
        plan.again(); due = true
        state = State.LISTENING
        move(0.0)
    }

    /** Once a second. [position] and [duration] in seconds; [calm]: playing or paused, with enough loaded. */
    fun tick(position: Double, duration: Double, calm: Boolean) {
        val now = if (Settings.values.subtitleSync) mpv.string("current-tracks/sub/external-filename")?.takeIf { it.startsWith("http") } else null
        if (now != address) turnTo(now)
        val a = address ?: return
        fits[a]?.let { move(wanted(it, position)) }
        val t = times ?: return
        if (a in left || broken >= 3 || !calm || listening?.isActive == true) return
        if (!plan.wants(position)) { if (fits[a] == null && state == State.LISTENING) state = State.UNSURE; return }
        val piece = if (due) null else plan.next(position, duration, loaded()) ?: return
        due = false
        val hearing = hearing
        listening = scope.launch {
            try {
                if (piece != null) {
                    val voices = withContext(Dispatchers.IO) { listen(piece, hearing) }
                    if (voices == null) { broken++; if (broken >= 3 && fits[a] == null) state = State.UNSURE; return@launch }
                    broken = 0
                    plan.add(voices.first, voices.second, piece.to)
                }
                // The same sound serves every subtitle of this film.
                val fit = withContext(Dispatchers.Default) { plan.fit(t) }
                if (address == a && a !in left && fit != null) found(a, fit, position)
                // The picture comes first on a slow device.
                if (Perf.lowEnd(context)) delay(1000)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                broken++
            }
        }
    }

    private fun turnTo(new: String?) {
        address = new; times = null
        reading?.cancel()
        if (new == null) { state = State.OFF; move(0.0); return }
        state = if (new in left) State.UNDONE else if (fits[new] != null) State.MOVED else State.LISTENING
        move(0.0)
        plan.again(); due = true
        reading = scope.launch {
            val file = File(context.cacheDir, "listen").apply { mkdirs() }.let { File(it, "times-${new.hashCode()}") }
            val read = try {
                Http.download(new, file)
                withContext(Dispatchers.IO) { SubtitleTimes.parse(file.readBytes()) }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                null
            } finally {
                file.delete()
            }
            if (address != new) return@launch
            times = read
            if (read == null) state = State.UNSURE
        }
    }

    /** A subtitle that is right, or too close to it to tell, stays as it is. */
    private fun wanted(fit: SubtitleFit, position: Double) = if (fit.rate == 1.0 && abs(fit.shift) < SyncPlan.SAME) 0.0 else fit.delayAt(position)

    private fun found(a: String, fit: SubtitleFit, position: Double) {
        val known = fits[a]
        val before = own + (known?.let { wanted(it, position) } ?: 0.0)
        val after = wanted(fit, position)
        plan.settled(position, known != null && abs(after - before) < SyncPlan.WORTH_SAYING)
        fits[a] = fit
        state = if (after == 0.0) State.IN_TIME else State.MOVED
        // Set by hand for another subtitle, or before the viewer asked to line this one up.
        if (own != 0.0) own = 0.0
        move(after)
        if (abs(after - before) >= SyncPlan.WORTH_SAYING) onMoved(after)
    }

    private fun move(to: Double) {
        if (abs(to - shift) < 0.02 && to != 0.0) return
        if (to == shift) return
        shift = to
        push()
    }

    private fun push() = mpv.setDouble("sub-delay", own + shift)

    // MARK: Listening

    private fun loaded(): Loaded? = runCatching {
        val o = JSONObject(mpv.string("demuxer-cache-state") ?: return null)
        val r = o.optJSONArray("seekable-ranges") ?: return null
        val ranges = (0 until r.length()).map { r.getJSONObject(it).let { x -> x.getDouble("start")..x.getDouble("end") } }
        Loaded(ranges, o.optLong("total-bytes"), o.optBoolean("eof"))
    }.getOrNull()

    /** Where the piece really starts, and how likely somebody speaks from there on. */
    private fun listen(piece: SyncPlan.Piece, hearing: Hearing): Pair<Double, FloatArray>? {
        val folder = File(context.cacheDir, "listen").apply { mkdirs() }
        val film = File.createTempFile("piece", ".mkv", folder); val sound = File(film.path + ".wav")
        try {
            val start = mpv.writeLoaded(piece.from, piece.to, film.path) ?: return null
            if (film.length() == 0L) return null
            play(film, sound)
            val samples = if (sound.exists()) VoiceDetector.voiceChannel(sound.readBytes()) else null
            return samples?.let { hearing.hear(start, it) }?.takeIf { it.second.isNotEmpty() }
        } finally {
            film.delete(); sound.delete()
        }
    }

    /** A second player without picture or loudspeaker: as fast as it can, into a file. */
    private fun play(film: File, sound: File) {
        val lib = MPVLib.create(context) ?: return
        for ((k, v) in listOf(
            "config" to "no", "terminal" to "no", "vo" to "null", "vid" to "no", "sid" to "no", "cache" to "no", "audio-display" to "no",
            "ao" to "pcm", "ao-pcm-file" to sound.path, "audio-samplerate" to "${VoiceDetector.RATE}", "audio-format" to "s16",
            "audio-channels" to "auto", "gapless-audio" to "no",
        )) lib.setOptionString(k, v)
        lib.init()
        val done = CountDownLatch(1)
        val observer = object : MPVLib.EventObserver {
            override fun eventProperty(property: String) {}
            override fun eventProperty(property: String, value: Long) {}
            override fun eventProperty(property: String, value: Double) {}
            override fun eventProperty(property: String, value: Boolean) {}
            override fun eventProperty(property: String, value: String) {}
            override fun event(eventId: Int) { if (eventId == Mpv.EVENT_END_FILE) done.countDown() }
        }
        lib.addObserver(observer)
        try {
            lib.command(arrayOf("loadfile", film.path))
            done.await(30, TimeUnit.SECONDS)
        } finally {
            lib.removeObserver(observer)
            // The file is only complete once the player is gone.
            lib.destroy()
        }
    }
}
