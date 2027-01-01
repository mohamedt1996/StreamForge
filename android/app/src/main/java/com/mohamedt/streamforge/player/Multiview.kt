package com.mohamedt.streamforge.player

import android.content.Context
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.mohamedt.streamforge.dispatcharr.Channel
import com.mohamedt.streamforge.dispatcharr.DispatcharrRepo
import com.mohamedt.streamforge.sync.ServerSync
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/** The tiles of the multiview grid, each with its own mpv; exactly one is heard. */
class Multiview(private val context: Context, private val limit: Int) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    val tiles = mutableStateListOf<Tile>()
    var active by mutableStateOf<Tile?>(null)
        private set
    /** Another app has the sound. */
    private var silenced = false
    private var nextId = 0

    init { com.mohamedt.streamforge.radio.RadioPlayer.makeWay() }

    val canAdd: Boolean get() = tiles.size < limit

    fun add(channel: Channel) {
        if (!canAdd || tiles.any { it.channel.id == channel.id }) return
        val tile = runCatching { Tile(nextId++, channel) }.getOrNull() ?: return
        tiles += tile
        if (active == null) listen(tile)
        tile.load()
    }

    fun remove(tile: Tile) {
        tiles -= tile
        tile.release()
        if (active === tile) {
            active = null
            tiles.firstOrNull()?.let { listen(it) }
        }
    }

    fun listen(tile: Tile) {
        active = tile
        applySound()
    }

    fun silence(on: Boolean) {
        silenced = on
        applySound()
    }

    private fun applySound() = tiles.forEach { it.mpv.set("mute", if (it === active && !silenced) "no" else "yes") }

    fun pause() = tiles.forEach { it.stop() }
    fun resume() = tiles.forEach { if (it.stopped) it.load() }

    fun release() {
        tiles.forEach { it.release() }
        scope.cancel()
    }

    inner class Tile(val id: Int, channel: Channel) : MpvListener {
        var channel by mutableStateOf(channel); private set
        var buffering by mutableStateOf(true); private set
        var failed by mutableStateOf(false); private set
        var stopped = false; private set
        val mpv = Mpv(context, this, tile = true).also { it.set("mute", "yes") }
        /** mpv reports the end of the stream being replaced before the start of the new one: that end doesn't count. */
        private var fileStarted = false
        private var attempts = 0
        private var retry: Job? = null
        private var opening: Job? = null

        fun show(c: Channel) {
            channel = c
            load()
        }

        fun load() {
            attempts = 0
            open()
        }

        private fun open() {
            retry?.cancel()
            stopped = false
            failed = false
            buffering = true
            fileStarted = false
            opening?.cancel()
            val showing = channel
            // The saved address may have changed: another try asks the server, when it can be reached.
            val asksServer = attempts > 0 && !ServerSync.homeUnreachable
            val url = DispatcharrRepo.liveSource(showing.id)?.let { if (asksServer) it.client.liveUrl(it.id) else it.client.playUrl(it.id) }
            if (url == null) { failed = true; buffering = false; return }
            opening = scope.launch {
                val plan = try {
                    LiveTuner.plan(showing.id, url, tile = true)
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Exception) {
                    opening = null
                    return@launch lost()
                }
                show(plan)
            }
        }

        private var plan: LivePlan? = null
        private var started = false
        private var files = 0

        private fun show(next: LivePlan) {
            plan = next
            started = false
            fileStarted = false
            mpv.load(next.url, headers = next.headers, live = true, title = channel.name, ownList = next.ownList, limit = next.limit)
        }

        /** Another quality, or the channel's address as it is. False when that was tried. */
        private fun openAnotherWay(): Boolean {
            val failed = plan?.takeIf { it.ownList && !started && !stopped } ?: return false
            buffering = true
            opening?.cancel()
            opening = scope.launch { show(LiveTuner.another(failed).first) }
            return true
        }

        fun stop() {
            retry?.cancel()
            opening?.cancel()
            stopped = true
            fileStarted = false
            mpv.command("stop")
        }

        fun release() {
            retry?.cancel()
            opening?.cancel()
            // Lets go of the picture first: the tile may be removed while its surface is still on screen.
            mpv.detach()
            mpv.destroy()
        }

        private fun lost() {
            if (stopped || retry?.isActive == true) return
            if (++attempts > 3) { failed = true; buffering = false; return }
            buffering = true
            retry = scope.launch {
                delay(attempts * 1_500L)
                open()
            }
        }

        override fun onProperty(name: String, value: Any?) {
            when (name) {
                "paused-for-cache" -> buffering = value as? Boolean ?: false
                "core-idle" -> if (value == false) buffering = false
                "time-pos" -> {
                    val at = (value as? Double) ?: 0.0
                    if (at > 10) attempts = 0
                    if (at > 0.3 && !started && fileStarted) { started = true; plan?.let { LiveTuner.worked(it) } }
                }
                // Live streams have no end: the connection was cut.
                "eof-reached" -> if (value == true) lost()
            }
        }

        override fun onEvent(id: Int) {
            if (id == Mpv.EVENT_START_FILE) { fileStarted = true; files++ }
            if (id == Mpv.EVENT_END_FILE && fileStarted) { 
                fileStarted = false
                if (openAnotherWay()) return
                val file = files
                // A plain playlist ends too, and what it names starts after it.
                scope.launch { delay(500); if (file == files) lost() }
            }
        }
    }
}
