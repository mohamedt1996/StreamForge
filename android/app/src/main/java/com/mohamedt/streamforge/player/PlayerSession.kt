package com.mohamedt.streamforge.player

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.graphics.Bitmap
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.media.MediaMetadata
import android.media.session.MediaSession
import android.media.session.PlaybackState
import android.os.SystemClock
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.core.content.ContextCompat
import coil3.SingletonImageLoader
import coil3.request.ImageRequest
import coil3.request.allowHardware
import coil3.toBitmap
import com.mohamedt.streamforge.ui.DeviceInput
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.launch

/**
 * Makes the player a good citizen: pauses for calls and other apps' audio, pauses when headphones are
 * unplugged, and publishes a media session, which headset buttons, the lock screen and the
 * picture-in-picture window's buttons all talk to.
 */
class PlayerSession(context: Context, private val controller: PlayerController) {
    private val app = context.applicationContext
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private val audio = app.getSystemService(Context.AUDIO_SERVICE) as AudioManager
    private val session = MediaSession(app, "StreamForge")
    /** Phones and tablets show a media notification (lock screen controls); TVs have no use for one. */
    private val showsNotification = !DeviceInput.isTv(app)

    val token: MediaSession.Token get() = session.sessionToken
    val title: String get() = controller.title
    val subtitle: String? get() = controller.subtitle
    val isPaused: Boolean get() = controller.paused
    var artwork by mutableStateOf<Bitmap?>(null); private set

    private var hasFocus = false
    /** Paused by a call or another app, not by the user: resumes when the audio focus comes back. */
    private var pausedForFocus = false
    private var publishedPosition = 0L
    private var publishedAt = 0L

    private val focusRequest = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN)
        .setAudioAttributes(AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA)
            .setContentType(AudioAttributes.CONTENT_TYPE_MOVIE).build())
        .setOnAudioFocusChangeListener { change ->
            when (change) {
                AudioManager.AUDIOFOCUS_GAIN -> {
                    hasFocus = true
                    if (pausedForFocus && controller.paused && controller.canResumeAfterInterruption) controller.setPausedByUser(false)
                    pausedForFocus = false
                }
                AudioManager.AUDIOFOCUS_LOSS -> {
                    // Another app took over for good: stay paused until the user presses play.
                    hasFocus = false
                    pausedForFocus = false
                    if (!controller.paused) controller.setPausedByUser(true)
                }
                AudioManager.AUDIOFOCUS_LOSS_TRANSIENT -> if (!controller.paused) {
                    controller.setPausedByUser(true)
                    pausedForFocus = true
                }
                // Short prompts (navigation, notifications): Android lowers the volume by itself.
            }
        }
        .build()

    private val noisy = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            if (!controller.paused) controller.setPausedByUser(true)
        }
    }

    init {
        current = this
        session.setCallback(object : MediaSession.Callback() {
            override fun onPlay() = setPaused(false)
            override fun onPause() = setPaused(true)
            override fun onSeekTo(pos: Long) = controller.seekTo(pos)
            override fun onFastForward() = controller.seekBy(SEEK_MS)
            override fun onRewind() = controller.seekBy(-SEEK_MS)
            override fun onSkipToNext() { if (controller.isLive) controller.zap(1) else controller.playNextEpisode() }
            override fun onSkipToPrevious() { if (controller.isLive) controller.zap(-1) else controller.seekTo(0) }
        })
        session.isActive = true
        ContextCompat.registerReceiver(app, noisy, IntentFilter(AudioManager.ACTION_AUDIO_BECOMING_NOISY), ContextCompat.RECEIVER_NOT_EXPORTED)

        scope.launch {
            snapshotFlow { controller.paused }.collect { paused ->
                if (!paused && !hasFocus) {
                    hasFocus = audio.requestAudioFocus(focusRequest) == AudioManager.AUDIOFOCUS_REQUEST_GRANTED
                    // Refused during a phone call.
                    if (!hasFocus) controller.setPausedByUser(true)
                }
                if (!paused) pausedForFocus = false
            }
        }
        scope.launch {
            snapshotFlow { controller.request.item.let { it.backdrop ?: it.poster } }.distinctUntilChanged().collectLatest { url ->
                artwork = null
                if (url != null) artwork = loadArtwork(url)
            }
        }
        scope.launch {
            snapshotFlow { listOf(controller.title, controller.subtitle, controller.durationMs, artwork) }.collect {
                publishMetadata()
                refreshNotification()
            }
        }
        scope.launch {
            snapshotFlow { listOf(controller.paused, controller.buffering, controller.started, controller.error, controller.nextEpisode, controller.isLive) }
                .collect {
                    publishState()
                    refreshNotification()
                }
        }
        // The system extrapolates the position; only seeks and stalls need a correction.
        scope.launch {
            snapshotFlow { controller.positionMs }.collect { position ->
                val playing = !controller.paused && !controller.buffering
                val expected = publishedPosition + if (playing) SystemClock.elapsedRealtime() - publishedAt else 0L
                if (kotlin.math.abs(position - expected) > 1_500) publishState()
            }
        }
    }

    fun togglePause() = setPaused(!controller.paused)

    private fun setPaused(paused: Boolean) {
        pausedForFocus = false
        controller.setPausedByUser(paused)
    }

    private suspend fun loadArtwork(url: String): Bitmap? = runCatching {
        SingletonImageLoader.get(app).execute(ImageRequest.Builder(app).data(url).size(512).allowHardware(false).build()).image?.toBitmap()
    }.getOrNull()

    private fun publishMetadata() {
        session.setMetadata(MediaMetadata.Builder()
            .putString(MediaMetadata.METADATA_KEY_TITLE, controller.title)
            .putString(MediaMetadata.METADATA_KEY_ARTIST, controller.subtitle)
            .putLong(MediaMetadata.METADATA_KEY_DURATION, if (controller.isLive || controller.durationMs <= 0) -1L else controller.durationMs)
            .apply { artwork?.let { putBitmap(MediaMetadata.METADATA_KEY_ART, it) } }
            .build())
    }

    private fun publishState() {
        var actions = PlaybackState.ACTION_PLAY or PlaybackState.ACTION_PAUSE or PlaybackState.ACTION_PLAY_PAUSE
        if (!controller.isLive) {
            actions = actions or PlaybackState.ACTION_SEEK_TO or PlaybackState.ACTION_FAST_FORWARD or
                PlaybackState.ACTION_REWIND or PlaybackState.ACTION_SKIP_TO_PREVIOUS
        }
        if (controller.isLive) actions = actions or PlaybackState.ACTION_SKIP_TO_PREVIOUS
        if (controller.isLive || controller.nextEpisode != null) actions = actions or PlaybackState.ACTION_SKIP_TO_NEXT
        val state = when {
            controller.error != null -> PlaybackState.STATE_ERROR
            controller.paused -> PlaybackState.STATE_PAUSED
            controller.buffering || !controller.started -> PlaybackState.STATE_BUFFERING
            else -> PlaybackState.STATE_PLAYING
        }
        publishedPosition = controller.positionMs
        publishedAt = SystemClock.elapsedRealtime()
        session.setPlaybackState(PlaybackState.Builder().setActions(actions)
            .setState(state, publishedPosition, if (state == PlaybackState.STATE_PLAYING) 1f else 0f).build())
    }

    private fun refreshNotification() {
        if (showsNotification && controller.started) PlaybackService.show(app)
    }

    fun release() {
        if (current === this) {
            current = null
            PlaybackService.hide(app)
        }
        scope.cancel()
        runCatching { app.unregisterReceiver(noisy) }
        audio.abandonAudioFocusRequest(focusRequest)
        session.isActive = false
        session.release()
    }

    companion object {
        private const val SEEK_MS = 10_000L
        /** The open player's session, for [PlaybackService]'s notification. */
        var current: PlayerSession? = null
            private set
    }
}
