package com.mohamedt.streamforge.radio

import android.content.Context
import android.os.Handler
import android.os.Looper
import com.mohamedt.streamforge.core.ControlD
import com.mohamedt.streamforge.core.Settings
import com.mohamedt.streamforge.player.LivePlan
import com.mohamedt.streamforge.player.LiveTuner
import dev.jdtech.mpv.MPVLib
import dev.jdtech.mpv.MPVLib.MpvEvent
import dev.jdtech.mpv.MPVLib.MpvFormat
import java.util.concurrent.Executors

/**
 * Plays one sound stream with libmpv: no picture, no window, little memory. Like the video player it knows every
 * format stations use (MP3, AAC, HLS, Ogg, Opus, FLAC). One engine plays one address: the next one gets its own.
 */
class RadioEngine(context: Context, private val report: (Event) -> Unit) : MPVLib.EventObserver {
    sealed interface Event {
        /** Seconds heard since the address was opened. */
        data class Position(val seconds: Double) : Event
        data class Waiting(val on: Boolean) : Event
        data class Song(val text: String) : Event
        /** The stream ended, or never began. */
        data object Ended : Event
    }

    private val lib: MPVLib = MPVLib.create(context.applicationContext) ?: throw IllegalStateException("libmpv failed to start")
    private val main = Handler(Looper.getMainLooper())
    @Volatile private var closed = false

    init {
        for ((name, value) in listOf(
            "config" to "no", "vid" to "no", "vo" to "null", "sid" to "no", "audio-display" to "no", "force-window" to "no",
            "ao" to "audiotrack,opensles", "idle" to "yes", "keep-open" to "no", "ytdl" to "no", "tls-verify" to "no",
            // With nothing kept behind, mpv never tells a song after the first.
            "cache" to "yes", "demuxer-max-bytes" to "8MiB", "demuxer-max-back-bytes" to "1MiB", "demuxer-readahead-secs" to "20",
            // Two seconds in hand before it starts and after a gap, so a weak signal doesn't stutter.
            "cache-pause-initial" to "yes", "cache-pause-wait" to "2", "network-timeout" to "20",
            "stream-lavf-o" to "reconnect=1,reconnect_streamed=1,reconnect_on_network_error=1,reconnect_delay_max=6",
            "user-agent" to Settings.values.userAgent.ifEmpty { "StreamForge/1.0 (Android; mpv)" },
        )) lib.setOptionString(name, value)
        lib.init()
        lib.addObserver(this)
        lib.observeProperty("time-pos", MpvFormat.MPV_FORMAT_DOUBLE)
        lib.observeProperty("paused-for-cache", MpvFormat.MPV_FORMAT_FLAG)
        lib.observeProperty(SONG, MpvFormat.MPV_FORMAT_STRING)
    }

    /** [channel]: of a playlist, which connects like any other of its channels. The directory's stations use the device's own DNS. */
    fun open(url: String, channel: Boolean, plan: LivePlan?) {
        if (closed) return
        lib.setPropertyString("http-proxy", if (channel) ControlD.playerProxy else "")
        plan?.headers?.takeIf { it.isNotEmpty() }?.let { h ->
            lib.setPropertyString("http-header-fields", h.entries.joinToString(",") { "${it.key}: ${it.value.replace(",", "\\,")}" })
        }
        if (plan?.ownList == true) {
            lib.setPropertyString("demuxer-lavf-o", LiveTuner.LIST_OPTIONS)
            lib.setPropertyString("demuxer", "lavf")
        }
        lib.command(arrayOf("loadfile", plan?.url ?: url, "replace"))
    }

    fun close() {
        if (closed) return
        closed = true
        lib.removeObserver(this)
        // Ending can wait for the network, which the screen shouldn't.
        closer.execute { lib.destroy() }
    }

    private fun tell(event: Event) { if (!closed) main.post { if (!closed) report(event) } }

    override fun eventProperty(property: String) = Unit
    override fun eventProperty(property: String, value: Long) = Unit
    override fun eventProperty(property: String, value: Double) { if (property == "time-pos") tell(Event.Position(value)) }
    override fun eventProperty(property: String, value: Boolean) { if (property == "paused-for-cache") tell(Event.Waiting(value)) }
    override fun eventProperty(property: String, value: String) { if (property == SONG) tell(Event.Song(value)) }
    override fun event(eventId: Int) { if (eventId == MpvEvent.MPV_EVENT_END_FILE) tell(Event.Ended) }

    private companion object {
        const val SONG = "metadata/by-key/icy-title"
        val closer = Executors.newCachedThreadPool { Thread(it, "radio-close").apply { isDaemon = true } }
    }
}
