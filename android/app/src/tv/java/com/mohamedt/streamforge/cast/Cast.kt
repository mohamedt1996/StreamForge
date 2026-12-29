package com.mohamedt.streamforge.cast

import android.content.Context
import com.mohamedt.streamforge.player.PlaybackRequest

data class CastDevice(val id: String, val name: String)

/** The TV app is the big screen already: nothing to cast to. Same shape as the phone app's Cast. */
@Suppress("UNUSED_PARAMETER")
object Cast {
    const val supported = false
    val devices: List<CastDevice> = emptyList()
    val device: String? = null
    val title: String? = null
    val positionMs = 0L
    val durationMs = 0L
    val paused = false
    val connecting = false
    val error: String? = null

    fun start(context: Context) = Unit
    fun scan(on: Boolean) = Unit
    fun obstacle(url: String?, headers: Map<String, String>): String? = null
    fun play(device: CastDevice, request: PlaybackRequest, url: String, startMs: Long) = Unit
    fun togglePause() = Unit
    fun seekBy(ms: Long) = Unit
    fun stop() = Unit
}
