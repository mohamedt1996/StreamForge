package com.mohamedt.streamforge.player

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.view.Surface
import com.mohamedt.streamforge.core.ControlD
import com.mohamedt.streamforge.core.Settings
import dev.jdtech.mpv.MPVLib
import dev.jdtech.mpv.MPVLib.MpvEvent
import dev.jdtech.mpv.MPVLib.MpvFormat
import java.io.File
import org.json.JSONArray
import org.json.JSONObject

data class Track(val id: Int, val type: String, val title: String?, val lang: String?, val codec: String?, val selected: Boolean, val external: Boolean, val channels: Int?,
    /** The file's own number for it. */
    val source: Long? = null,
) {
    /** Subtitles inside the film that are words, not pictures of them. */
    val isText: Boolean get() = type == "sub" && !external && codec in setOf("subrip", "ass", "ssa", "webvtt", "webvtt-webm", "mov_text", "text")

    val label: String
        get() {
            val language = lang?.let { java.util.Locale.forLanguageTag(it).displayLanguage.takeIf { d -> d.isNotBlank() && d != it } ?: it.uppercase() }
            val parts = listOfNotNull(language, title?.takeIf { it.isNotBlank() && !it.equals(lang, true) })
            val extra = listOfNotNull(codec?.uppercase(), channels?.let { c -> when (c) { 6 -> "5.1"; 8 -> "7.1"; else -> "${c}ch" } }, if (external) "External" else null)
            return (parts.ifEmpty { listOf("Track $id") }).joinToString(" · ") + if (extra.isEmpty()) "" else "  (${extra.joinToString(", ")})"
        }
}

interface MpvListener {
    fun onProperty(name: String, value: Any?)
    fun onEvent(id: Int)
}

/**
 * Thin wrapper over libmpv (dev.jdtech.mpv) with the options StreamForge uses everywhere.
 * [preview]: only for a small still picture while seeking; no sound, and it reads as little as it can.
 * [tile]: one of several small players on screen (multiview), with little memory and no rewind.
 */
class Mpv(context: Context, private val listener: MpvListener, private val tile: Boolean = false, private val preview: Boolean = false) : MPVLib.EventObserver {
    private val lib: MPVLib = MPVLib.create(context) ?: throw IllegalStateException("libmpv failed to start")
    private val main = Handler(Looper.getMainLooper())
    var destroyed = false
        private set

    /**
     * Low-end devices (Chromecast with Google TV: Mali-G31 GPU drawing a 4K surface) use mpv's
     * classic "gpu" renderer with cheap bilinear scaling and no debanding/dithering/peak detection.
     * The default gpu-next path with high-quality scalers drops frames there, which shows as
     * stutter on 4K and HDR streams. Decoding stays in hardware (MediaCodec) either way.
     */
    private val lowEnd = com.mohamedt.streamforge.ui.Perf.lowEnd(context)
    private val videoOutput = if (lowEnd || preview) "gpu" else "gpu-next"

    // Above init, which sets the first of them.
    private var night = ""
    private var pulse: PulseTap? = null

    init {
        val config = File(context.filesDir, "mpv").apply { mkdirs() }
        val cache = File(context.cacheDir, "mpv").apply { mkdirs() }
        val s = Settings.values
        val opts = listOf(
            "config" to "yes", "config-dir" to config.path, "gpu-shader-cache-dir" to cache.path,
            "vo" to videoOutput, "gpu-context" to "android", "opengl-es" to "yes", "ao" to "audiotrack,opensles",
            "hwdec" to s.hwdec, "hwdec-codecs" to "h264,hevc,mpeg4,mpeg2video,vp8,vp9,av1",
            "tls-verify" to "no", "cache" to "yes", "demuxer-max-bytes" to "${s.cacheMb}MiB",
            "demuxer-max-back-bytes" to "${maxOf(32, s.cacheMb / 3)}MiB", "network-timeout" to "30",
            "stream-lavf-o" to "reconnect=1,reconnect_streamed=1,reconnect_on_network_error=1,reconnect_delay_max=6",
            "keep-open" to "yes", "force-window" to "no", "ytdl" to "no", "hr-seek" to "yes",
            "alang" to "${s.audioLanguage},eng,en", "slang" to "${s.subtitleLanguage},eng,en",
            "sid" to if (s.autoSubtitles) "auto" else "no", "sub-auto" to "fuzzy",
            "volume-max" to "200", "user-agent" to s.userAgent.ifEmpty { "StreamForge/1.0 (Android; mpv)" },
            "sub-scale-with-window" to "yes", "sub-use-margins" to "no",
        )
        for ((k, v) in opts) lib.setOptionString(k, v)
        // Several software decoders at once would overwhelm any device.
        if (tile && s.hwdec == "no") lib.setOptionString("hwdec", "mediacodec")
        // Software decoding: one picture is quick, and the film keeps the hardware decoder to itself.
        if (preview) for ((k, v) in listOf(
            "hwdec" to "no", "aid" to "no", "sid" to "no", "pause" to "yes", "hr-seek" to "no", "cache" to "no",
            "demuxer-max-bytes" to "1MiB", "demuxer-max-back-bytes" to "0", "demuxer-readahead-secs" to "0", "network-timeout" to "10",
            "vd-lavc-fast" to "yes", "vd-lavc-skiploopfilter" to "all",
        )) lib.setOptionString(k, v)
        if (lowEnd || tile || preview) {
            for ((k, v) in listOf(
                "scale" to "bilinear", "cscale" to "bilinear", "dscale" to "bilinear",
                "dither-depth" to "no", "correct-downscaling" to "no", "linear-downscaling" to "no",
                "sigmoid-upscaling" to "no", "deband" to "no", "hdr-compute-peak" to "no",
                "interpolation" to "no", "video-sync" to "audio",
            )) lib.setOptionString(k, v)
        }
        lib.init()
        lib.addObserver(this)
        for ((name, fmt) in listOf(
            "time-pos" to MpvFormat.MPV_FORMAT_DOUBLE, "duration" to MpvFormat.MPV_FORMAT_DOUBLE,
            "pause" to MpvFormat.MPV_FORMAT_FLAG, "paused-for-cache" to MpvFormat.MPV_FORMAT_FLAG,
            "eof-reached" to MpvFormat.MPV_FORMAT_FLAG, "demuxer-cache-time" to MpvFormat.MPV_FORMAT_DOUBLE,
            "cache-buffering-state" to MpvFormat.MPV_FORMAT_INT64, "track-list" to MpvFormat.MPV_FORMAT_STRING,
            "core-idle" to MpvFormat.MPV_FORMAT_FLAG, "chapter-list" to MpvFormat.MPV_FORMAT_STRING,
        )) lib.observeProperty(name, fmt)
        applySubtitleStyle()
        setNightMode(s.nightMode)
    }

    /** True while a Surface is attached; loadfile is deferred until then (like mpv-android) so the VO can initialise. */
    private var surfaceAttached = false
    private var pendingLoad: (() -> Unit)? = null

    fun attach(surface: Surface) {
        if (destroyed) return
        lib.attachSurface(surface)
        lib.setOptionString("force-window", "yes")
        lib.setOptionString("vo", videoOutput)
        surfaceAttached = true
        if (videoDropped) {
            videoDropped = false
            lib.setPropertyString("vid", "auto")
        }
        pendingLoad?.let { pendingLoad = null; it() }
    }

    fun detach() {
        if (destroyed) return
        surfaceAttached = false
        lib.setOptionString("vo", "null")
        lib.setOptionString("force-window", "no")
        lib.detachSurface()
    }
    fun setSurfaceSize(w: Int, h: Int) { if (!destroyed) lib.setPropertyString("android-surface-size", "${w}x$h") }

    /**
     * [ownList]: [url] is a list the app wrote for a live channel, see [LiveTuner]. [limit]: the most to take of a channel with several qualities.
     * [tv]: a channel, live or catch-up.
     */
    fun load(url: String, start: Double? = null, headers: Map<String, String> = emptyMap(), live: Boolean = false, title: String? = null, ownList: Boolean = false, limit: Long? = null, tv: Boolean = live) {
        if (destroyed) return
        if (!surfaceAttached && !videoDropped) {
            pendingLoad = { load(url, start, headers, live, title, ownList, limit, tv) }
            return
        }
        pulse?.let { pulse = null; applySoundFilters(); it.close() }
        val s = Settings.values
        // libmpv only knows the system DNS: with Control D on, it connects through the app instead. Channels only.
        lib.setPropertyString("http-proxy", if (tv) ControlD.playerProxy else "")
        setHeaders(headers)
        lib.setPropertyString("demuxer-lavf-o", if (ownList) LiveTuner.LIST_OPTIONS else "")
        // When ffmpeg can't open that list, mpv would take it for a plain playlist and play what it finds there one by one.
        lib.setPropertyString("demuxer", if (ownList) "lavf" else "")
        lib.setPropertyString("hls-bitrate", limit?.coerceAtMost(2_000_000_000)?.toString() ?: "max")
        lib.setPropertyString("start", start?.let { "%.2f".format(java.util.Locale.US, it) } ?: "none")
        lib.setPropertyString("force-media-title", title ?: "")
        if (preview) {
            // Everything is set for it already.
        } else if (tile) {
            for ((k, v) in listOf("cache-on-disk" to "no", "demuxer-max-bytes" to "24MiB", "demuxer-max-back-bytes" to "1MiB",
                "demuxer-readahead-secs" to "10", "cache-pause-initial" to "yes", "cache-pause-wait" to s.liveBufferSeconds.toString())) lib.setPropertyString(k, v)
        } else if (live) {
            // Timeshift: keep a rewindable buffer of the live stream, in a temporary file when there's
            // room for one. mpv deletes it when the stream closes.
            diskBudget = if (s.timeshiftMinutes > 0) timeshiftDiskBudget() else 0L
            if (diskBudget > 0) {
                lib.setPropertyString("demuxer-cache-dir", timeshiftDir.path)
                lib.setPropertyString("cache-on-disk", "yes")
                // With the packets on disk these only limit the index kept in memory (about 50 MB an hour).
                lib.setPropertyString("demuxer-max-back-bytes", "64MiB")
                lib.setPropertyString("demuxer-max-bytes", "64MiB")
            } else {
                useMemoryTimeshift()
            }
            lib.setPropertyString("demuxer-seekable-cache", "yes")
            lib.setPropertyString("force-seekable", "yes")
            lib.setPropertyString("cache-pause-initial", "yes")
            lib.setPropertyString("cache-pause-wait", s.liveBufferSeconds.toString())
            lib.setPropertyString("demuxer-readahead-secs", "${s.timeshiftMinutes * 60}")
        } else {
            diskBudget = 0L
            lib.setPropertyString("cache-on-disk", "no")
            lib.setPropertyString("demuxer-max-bytes", "${s.cacheMb}MiB")
            lib.setPropertyString("demuxer-max-back-bytes", "${maxOf(32, s.cacheMb / 3)}MiB")
            lib.setPropertyString("cache-pause-initial", "no")
            lib.setPropertyString("demuxer-readahead-secs", "30")
        }
        command("loadfile", url, "replace")
        if (ahead == Ahead.ASKED) stopAsking()
        ahead = null
    }

    // MARK: The next file

    private enum class Ahead { ASKED, READING }
    private var ahead: Ahead? = null

    /** Everything up to the end is in memory, so the connection is free, and nothing was loaded ahead yet. */
    val canLoadAhead: Boolean
        get() = ahead == null && string("demuxer-cache-state")?.let { runCatching { JSONObject(it).optBoolean("eof") }.getOrNull() } == true

    /** Opens another file and reads its start while this one plays to its end. A [load] of the same address goes on with it. */
    fun loadAhead(url: String, headers: Map<String, String>, megabytes: Int) {
        if (destroyed || ahead != null || !surfaceAttached && !videoDropped) return
        ahead = Ahead.ASKED
        // Applies to both files. The one playing needs no more.
        lib.setPropertyString("demuxer-max-bytes", "${megabytes}MiB")
        lib.setPropertyString("keep-open", "always")
        lib.setPropertyString("prefetch-playlist", "yes")
        setHeaders(headers)
        command("loadfile", url, "append")
    }

    /**
     * A moment later: mpv is reading, and no longer needs the entry. It would play it by itself if this file failed.
     * [headers]: those of the file that plays.
     */
    fun settleAhead(headers: Map<String, String>) {
        if (destroyed || ahead != Ahead.ASKED) return
        ahead = Ahead.READING
        command("playlist-clear")
        stopAsking()
        setHeaders(headers)
    }

    private fun stopAsking() {
        set("prefetch-playlist", "no")
        set("keep-open", "yes")
    }

    private fun setHeaders(headers: Map<String, String>) {
        // The fields are told apart by commas, which values may hold too.
        // Set to nothing, mpv sends an empty line in their place: the request ends there, before the proxy's password.
        if (headers.isEmpty()) lib.command(arrayOf("change-list", "http-header-fields", "clr", ""))
        else lib.setPropertyString("http-header-fields", headers.entries.joinToString(",") { "${it.key}: ${it.value.replace(",", "\\,")}" })
    }

    // MARK: Live rewind buffer

    private val timeshiftDir = File(context.cacheDir, "mpv-timeshift").apply { mkdirs() }
    /** Bytes the rewind file of the current stream may take; 0 while the buffer is in memory. */
    private var diskBudget = 0L

    /** Up to 2 GB, and never more than half of what is free beyond a 512 MB reserve. */
    private fun timeshiftDiskBudget(): Long {
        val budget = minOf(2048L * MIB, (timeshiftDir.usableSpace - 512L * MIB) / 2)
        return if (budget >= 256L * MIB) budget else 0L
    }

    private fun useMemoryTimeshift() {
        val s = Settings.values
        lib.setPropertyString("cache-on-disk", "no")
        lib.setPropertyString("demuxer-max-back-bytes", "${if (lowEnd) 64 else maxOf(64, s.timeshiftMinutes * 6)}MiB")
        lib.setPropertyString("demuxer-max-bytes", "${if (lowEnd) 64 else maxOf(64, s.cacheMb)}MiB")
    }

    /**
     * mpv only ever appends to its cache file, so a channel left on for hours would fill the storage:
     * past the budget, carry on with the (shorter) in-memory buffer. Playback isn't interrupted.
     */
    fun enforceDiskBudget() {
        if (diskBudget <= 0L || destroyed) return
        val used = runCatching { JSONObject(string("demuxer-cache-state") ?: return).optLong("file-cache-bytes") }.getOrDefault(0L)
        if (used < diskBudget) return
        diskBudget = 0L
        useMemoryTimeshift()
    }

    /** Sound only, for playing while the screen is off; [attach] brings the picture back. */
    fun dropVideo() {
        if (destroyed || videoDropped) return
        videoDropped = true
        lib.setPropertyString("vid", "no")
    }

    private var videoDropped = false
    val playsWithoutVideo: Boolean get() = videoDropped

    fun command(vararg args: String) { if (!destroyed) lib.command(arrayOf(*args)) }
    fun set(name: String, value: String) { if (!destroyed) lib.setPropertyString(name, value) }
    fun setFlag(name: String, value: Boolean) { if (!destroyed) lib.setPropertyBoolean(name, value) }
    fun setDouble(name: String, value: Double) { if (!destroyed) lib.setPropertyDouble(name, value) }
    fun string(name: String): String? = if (destroyed) null else lib.getPropertyString(name)
    fun double(name: String): Double? = if (destroyed) null else lib.getPropertyDouble(name)
    fun int(name: String): Int? = if (destroyed) null else lib.getPropertyInt(name)
    /** Held while another thread asks for the clock, so the player isn't taken away meanwhile. */
    private val gate = Any()

    /** At [at] (ns since the device started) the film was at [position] s, going on at [speed]. */
    class Clock(val position: Double, val at: Long, val speed: Double)

    /** The moment of the film that is heard and seen now; null while it stands still. Any thread. */
    fun clock(): Clock? {
        synchronized(gate) {
            if (destroyed || lib.getPropertyBoolean("core-idle") != false) return null
            val speed = lib.getPropertyDouble("speed") ?: 1.0
            var best: Clock? = null
            var took = Long.MAX_VALUE
            for (i in 1..3) {
                val before = SystemClock.elapsedRealtimeNanos()
                // The sound's own clock: the picture's goes up in steps of a frame.
                val position = lib.getPropertyDouble("audio-pts") ?: lib.getPropertyDouble("time-pos") ?: break
                val after = SystemClock.elapsedRealtimeNanos()
                // mpv answers when it gets to it: a slow answer says less about the moment it was true.
                if (after - before < took) { took = after - before; best = Clock(position, (before + after) / 2, speed) }
                if (took < 2_000_000) break
            }
            return best
        }
    }

    fun flag(name: String): Boolean = if (destroyed) false else lib.getPropertyBoolean(name) ?: false

    /** [exact] false lands on the keyframe just before [seconds]. */
    fun seek(seconds: Double, relative: Boolean = false, exact: Boolean = true) = command("seek", "%.3f".format(java.util.Locale.US, seconds),
        if (relative) "relative" else if (exact) "absolute+exact" else "absolute+keyframes")

    /** Whether `start` in the next [load] is exact, or the keyframe just before it (quicker on slow
     *  sources). [seek] names its own precision, except when relative (live TV only). */
    fun setStartPrecision(exact: Boolean) = set("hr-seek", if (exact) "yes" else "no")

    fun tracks(): List<Track> {
        val json = string("track-list") ?: return emptyList()
        return runCatching {
            val arr = JSONArray(json)
            (0 until arr.length()).map { i ->
                val o = arr.getJSONObject(i)
                Track(o.optInt("id"), o.optString("type"), o.optString("title").takeIf { it.isNotEmpty() },
                    o.optString("lang").takeIf { it.isNotEmpty() }, o.optString("codec").takeIf { it.isNotEmpty() },
                    o.optBoolean("selected"), o.optBoolean("external"), o.optInt("demux-channel-count").takeIf { it > 0 }, o.optLong("src-id", -1).takeIf { it >= 0 })
            }
        }.getOrDefault(emptyList())
    }

    /** The address of a track that isn't inside the film. */
    fun externalFile(t: Track): String? {
        val arr = runCatching { JSONArray(string("track-list")) }.getOrNull() ?: return null
        return (0 until arr.length()).map { arr.getJSONObject(it) }.firstOrNull { it.optString("type") == t.type && it.optInt("id") == t.id }
            ?.optString("external-filename")?.takeIf { it.isNotEmpty() }
    }

    data class Chapter(val title: String, val time: Double)

    fun chapters(): List<Chapter> {
        val json = string("chapter-list") ?: return emptyList()
        return runCatching {
            val arr = JSONArray(json)
            (0 until arr.length()).map { i -> arr.getJSONObject(i).let { Chapter(it.optString("title", "Chapter ${i + 1}"), it.optDouble("time")) } }
        }.getOrDefault(emptyList())
    }

    /**
     * Writes what is loaded between two moments to a Matroska file, and returns where that starts: at the keyframe
     * before [from]. mpv does nothing else meanwhile, a few hundredths of a second. Not for the main thread.
     */
    fun writeLoaded(from: Double, to: Double, path: String): Double? = synchronized(lib) {
        if (destroyed) return null
        // mpv only tells where it would cut through its A-B loop, which stays off.
        lib.setPropertyString("ab-loop-count", "0")
        lib.setPropertyString("ab-loop-a", "%.3f".format(java.util.Locale.US, from))
        lib.setPropertyString("ab-loop-b", "%.3f".format(java.util.Locale.US, to))
        lib.command(arrayOf("ab-loop-align-cache"))
        val start = lib.getPropertyDouble("ab-loop-a")
        lib.setPropertyString("ab-loop-a", "no")
        lib.setPropertyString("ab-loop-b", "no")
        if (start != null) lib.command(arrayOf("dump-cache", "%.3f".format(java.util.Locale.US, from), "%.3f".format(java.util.Locale.US, to), path))
        start
    }

    fun applySubtitleStyle() {
        val s = Settings.values
        set("sub-scale", "%.2f".format(java.util.Locale.US, s.subtitleScale))
        set("sub-color", s.subtitleColor)
        set("sub-bold", if (s.subtitleBold) "yes" else "no")
        set("sub-pos", s.subtitlePosition.toString())
        if (s.subtitleBackground) {
            set("sub-border-style", "background-box")
            set("sub-back-color", "#99000000")
        } else {
            set("sub-border-style", "outline-and-shadow")
            set("sub-border-size", "2.5")
            set("sub-border-color", "#FF000000")
        }
    }

    /** Night mode: compress dynamics so dialogue is audible without loud peaks. */
    fun setNightMode(on: Boolean) {
        night = if (on) "lavfi=[acompressor=threshold=0.089:ratio=4:attack=5:release=50:makeup=2],lavfi=[dynaudnorm=f=150:g=15]" else ""
        applySoundFilters()
    }

    /**
     * Measures the sound a good second before it is heard, see [PulseTap]; null stops that. Only while sound plays: then
     * mpv goes on without a filter that it can't use, but a film that begins with one stays silent. [load] ends it too.
     */
    fun measure(onFrame: ((PulseFrame) -> Unit)?) {
        if (destroyed) return
        set("audio-buffer", if (onFrame != null) "1.2" else "0.2")
        if ((onFrame == null) == (pulse == null)) return
        val old = pulse
        pulse = onFrame?.let { PulseTap(it) }
        applySoundFilters()
        old?.close()
    }

    // The film as it is comes first: night mode makes the loud parts quiet.
    private fun applySoundFilters() = set("af", listOfNotNull(pulse?.filter, night.ifEmpty { null }).joinToString(","))

    fun destroy() {
        // Never in the middle of [clock] or [writeLoaded].
        synchronized(gate) {
            synchronized(lib) {
                if (destroyed) return
                destroyed = true
            }
        }
        pendingLoad = null
        lib.removeObserver(this)
        lib.destroy()
        pulse?.close()
    }

    // MPVLib.EventObserver — called on mpv's thread; forward to main.
    override fun eventProperty(property: String) { main.post { listener.onProperty(property, null) } }
    override fun eventProperty(property: String, value: Long) { main.post { listener.onProperty(property, value) } }
    override fun eventProperty(property: String, value: Double) { main.post { listener.onProperty(property, value) } }
    override fun eventProperty(property: String, value: Boolean) { main.post { listener.onProperty(property, value) } }
    override fun eventProperty(property: String, value: String) { main.post { listener.onProperty(property, value) } }
    override fun event(eventId: Int) { main.post { listener.onEvent(eventId) } }

    companion object {
        private const val MIB = 1024L * 1024L
        /** MPV_EVENT_START_FILE from mpv's client.h (stable ABI value). */
        const val EVENT_START_FILE = 6
        const val EVENT_FILE_LOADED = MpvEvent.MPV_EVENT_FILE_LOADED
        const val EVENT_END_FILE = MpvEvent.MPV_EVENT_END_FILE
        const val EVENT_PLAYBACK_RESTART = MpvEvent.MPV_EVENT_PLAYBACK_RESTART
    }
}
