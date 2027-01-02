package com.mohamedt.streamforge.radio

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.Typeface
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.media.MediaMetadata
import android.media.session.MediaSession
import android.media.session.PlaybackState
import android.net.ConnectivityManager
import android.net.Network
import android.net.wifi.WifiManager
import android.os.PowerManager
import android.os.SystemClock
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.core.content.ContextCompat
import coil3.SingletonImageLoader
import coil3.request.ImageRequest
import coil3.request.allowHardware
import coil3.toBitmap
import com.mohamedt.streamforge.core.tr
import com.mohamedt.streamforge.dispatcharr.DispatcharrRepo
import com.mohamedt.streamforge.library.Library
import com.mohamedt.streamforge.player.LivePlan
import com.mohamedt.streamforge.player.LiveTuner
import com.mohamedt.streamforge.remote.RemotePhone
import com.mohamedt.streamforge.sync.ServerSync
import com.mohamedt.streamforge.ui.DeviceInput
import java.io.IOException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

/**
 * Plays radio, apart from the video player and from every screen of the app: it goes on while the person looks
 * around and with the screen off, and the lock screen, a headset, a watch or a car can control it. Everything
 * here runs on the main thread.
 */
object RadioPlayer {
    var station by mutableStateOf<RadioStation?>(null); private set
    /** What next and previous go through: the favorites, or the list the station was picked from. */
    var list by mutableStateOf<List<RadioStation>>(emptyList()); private set
    var paused by mutableStateOf(false); private set
    var waiting by mutableStateOf(false); private set
    var error by mutableStateOf<String?>(null); private set
    /** What is on, when the station says it. */
    var song by mutableStateOf<String?>(null); private set
    var artwork by mutableStateOf<Bitmap?>(null); private set

    val playing: Boolean get() = station != null && !paused && error == null
    val hasNext: Boolean get() = list.size > 1
    /** Under the station's name. */
    val line: String get() = error ?: song ?: station?.detail.orEmpty()

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private lateinit var app: Context
    private var engine: RadioEngine? = null
    /** Each opening has a number: news from an older one is not about this one. */
    private var turn = 0
    private var opening: Job? = null
    private var watch: Job? = null
    private var tries = 0
    private var heardAt = 0L
    private var lastPosition = 0.0
    /** Where the directory says the station is now, asked once the saved address failed. */
    private var addresses: List<String> = emptyList()
    private val waits = listOf(500L, 2_000L, 5_000L, 10_000L, 15_000L)
    /** When this station was last heard; 0: not yet. */
    private var soundAt = 0L
    /** Waiting to try again. */
    private var resting = false

    // MARK: For screens, the lock screen and the car

    fun play(context: Context, next: RadioStation, from: List<RadioStation> = emptyList()) {
        app = context.applicationContext
        if (RemotePhone.takes(next)) return
        list = RadioList.around(next, from, list, Library.favoriteRadio)
        Library.recordStation(next)
        if (station?.id != next.id) artwork = null
        station = next
        start()
        loadArtwork(next)
    }

    fun toggle() = if (playing) pause() else resume()

    /** Live radio can't wait: pausing closes the stream, and playing opens it where the station is then. */
    fun pause() {
        if (station == null) return
        paused = true
        pausedForFocus = false
        silence()
        publish()
    }

    fun resume() { if (station != null) start() }
    fun next() = step(1)
    fun previous() = step(-1)

    fun stop() {
        if (station == null) return
        silence()
        station = null
        song = null
        error = null
        artwork = null
        paused = false
        letGo()
    }

    /** A film or channel starts: it takes the sound and the lock screen. The station stays in the bar, paused. */
    fun makeWay() {
        if (station == null) return
        paused = true
        silence()
        letGo()
    }

    private fun step(by: Int) {
        RadioList.neighbour(station ?: return, list, by)?.let { play(app, it, list) }
    }

    // MARK: Playing

    private fun start() {
        val s = station ?: return
        paused = false
        pausedForFocus = false
        error = null
        song = null
        tries = 0
        soundAt = 0
        addresses = emptyList()
        takeOver()
        // Refused during a phone call.
        if (!hasFocus) return pause()
        if (s.channelId == null) scope.launch { RadioDirectory.played(s.id) }
        open()
        publish()
    }

    private fun open() {
        val s = station ?: return
        val mine = ++turn
        resting = false
        waiting = true
        heardAt = SystemClock.elapsedRealtime()
        lastPosition = 0.0
        stayAwake()
        engine?.close()
        engine = runCatching { RadioEngine(app) { if (turn == mine) heard(it) } }.getOrNull() ?: return fail()
        val retry = tries > 0
        opening?.cancel()
        opening = scope.launch {
            try {
                val (url, plan) = address(s, retry)
                if (turn == mine) engine?.open(url, s.channelId != null, plan)
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                if (turn == mine) lost()
            }
        }
        watch?.cancel()
        watch = scope.launch {
            while (isActive) {
                delay(2_000)
                if (turn != mine) return@launch
                // Nothing for this long: the connection is dead even if nobody says so.
                if (SystemClock.elapsedRealtime() - heardAt > 25_000) return@launch lost()
            }
        }
    }

    private suspend fun address(s: RadioStation, retry: Boolean): Pair<String, LivePlan?> {
        val channel = s.channelId
        if (channel == null) {
            if (!retry) return s.address to null
            if (addresses.isEmpty()) addresses = RadioDirectory.addresses(s.id).filter { it != s.address } + s.address
            return addresses[(tries - 1).coerceAtLeast(0) % addresses.size] to null
        }
        val live = DispatcharrRepo.liveSource(channel)
        val url = live?.let { if (retry && !ServerSync.homeUnreachable) it.client.liveUrl(it.id) else it.client.playUrl(it.id) }
            ?: throw IOException("This channel isn't there any more")
        return url to LiveTuner.plan(channel, url)
    }

    private fun heard(event: RadioEngine.Event) {
        when (event) {
            is RadioEngine.Event.Position -> {
                if (event.seconds == lastPosition) return
                lastPosition = event.seconds
                heardAt = SystemClock.elapsedRealtime()
                if (event.seconds > 0) soundAt = heardAt
                if (waiting && event.seconds > 0) { waiting = false; publish() }
                if (event.seconds > 30) tries = 0
            }
            is RadioEngine.Event.Waiting -> {
                // Before the first sound it waits anyway.
                if (lastPosition <= 0 || event.on == waiting) return
                waiting = event.on
                publish()
            }
            is RadioEngine.Event.Song -> {
                val now = RadioStation.song(event.text, station)
                if (now != song) { song = now; publish() }
            }
            RadioEngine.Event.Ended -> lost()
        }
    }

    /**
     * The stream broke off or didn't open: again, a little later each time. A station that was heard gets ten
     * minutes, which is a long tunnel; one that wasn't gets three tries.
     */
    private fun lost() {
        if (station == null || paused) return
        if (if (soundAt > 0) SystemClock.elapsedRealtime() - soundAt > 600_000 else tries >= 2) return fail()
        val wait = waits[minOf(tries++, waits.size - 1)]
        waiting = true
        val mine = ++turn
        watch?.cancel()
        opening?.cancel()
        engine?.close()
        engine = null
        publish()
        resting = true
        opening = scope.launch {
            delay(wait)
            if (turn == mine) open()
        }
    }

    private fun fail() {
        silence()
        error = tr("This station isn't answering.")
        publish()
    }

    private fun silence() {
        turn++
        resting = false
        opening?.cancel()
        watch?.cancel()
        engine?.close()
        engine = null
        waiting = false
        sleepAgain()
    }

    // MARK: Awake with the screen off

    private var awake: PowerManager.WakeLock? = null
    private var wifi: WifiManager.WifiLock? = null

    private fun stayAwake() {
        if (awake == null) awake = (app.getSystemService(Context.POWER_SERVICE) as PowerManager).newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "streamforge:radio").apply { setReferenceCounted(false) }
        @Suppress("DEPRECATION")
        if (wifi == null) wifi = (app.getSystemService(Context.WIFI_SERVICE) as WifiManager).createWifiLock(WifiManager.WIFI_MODE_FULL_HIGH_PERF, "streamforge:radio").apply { setReferenceCounted(false) }
        // Held until the station is paused or stopped.
        runCatching { awake?.acquire(); wifi?.acquire() }
    }

    private fun sleepAgain() {
        runCatching { if (awake?.isHeld == true) awake?.release() }
        runCatching { if (wifi?.isHeld == true) wifi?.release() }
    }

    // MARK: The rest of the device

    private var session: MediaSession? = null
    val token: MediaSession.Token? get() = session?.sessionToken
    private var hasFocus = false
    /** Paused by a call or another app, not by the person: goes on when the sound comes back. */
    private var pausedForFocus = false
    private val audio get() = app.getSystemService(Context.AUDIO_SERVICE) as AudioManager

    private val focusRequest by lazy {
        AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN)
            .setAudioAttributes(AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA).setContentType(AudioAttributes.CONTENT_TYPE_MUSIC).build())
            .setOnAudioFocusChangeListener { change ->
                when (change) {
                    AudioManager.AUDIOFOCUS_GAIN -> { hasFocus = true; if (pausedForFocus) resume() }
                    AudioManager.AUDIOFOCUS_LOSS -> { hasFocus = false; if (playing) pause() else pausedForFocus = false }
                    AudioManager.AUDIOFOCUS_LOSS_TRANSIENT -> if (playing) { pause(); pausedForFocus = true }
                    // Short prompts (navigation, notifications): Android lowers the volume by itself.
                }
            }
            .build()
    }

    private val receiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            if (!playing) return
            when (intent.action) {
                // Headphones pulled out, or the car switched off: not on through the phone's own speaker.
                AudioManager.ACTION_AUDIO_BECOMING_NOISY -> pause()
                // On a TV that means switched off.
                Intent.ACTION_SCREEN_OFF -> if (DeviceInput.isTv(app)) pause()
            }
        }
    }

    /** The network is back: no need to wait for the next try. */
    private val network = object : ConnectivityManager.NetworkCallback() {
        override fun onAvailable(network: Network) { scope.launch { if (resting && !paused) { opening?.cancel(); open() } } }
    }
    private val networks get() = app.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager

    private fun takeOver() {
        if (!hasFocus) hasFocus = audio.requestAudioFocus(focusRequest) == AudioManager.AUDIOFOCUS_REQUEST_GRANTED
        if (session != null) return
        session = MediaSession(app, "StreamForge radio").apply {
            setCallback(object : MediaSession.Callback() {
                override fun onPlay() = resume()
                override fun onPause() = pause()
                override fun onStop() = stop()
                override fun onSkipToNext() = next()
                override fun onSkipToPrevious() = previous()
            })
            isActive = true
        }
        ContextCompat.registerReceiver(app, receiver, IntentFilter(AudioManager.ACTION_AUDIO_BECOMING_NOISY).apply { addAction(Intent.ACTION_SCREEN_OFF) },
            ContextCompat.RECEIVER_NOT_EXPORTED)
        runCatching { networks.registerDefaultNetworkCallback(network) }
    }

    private fun letGo() {
        pausedForFocus = false
        if (hasFocus) audio.abandonAudioFocusRequest(focusRequest)
        hasFocus = false
        session?.let {
            runCatching { app.unregisterReceiver(receiver) }
            runCatching { networks.unregisterNetworkCallback(network) }
            it.isActive = false
            it.release()
        }
        session = null
        RadioService.hide(app)
    }

    private fun publish() {
        val s = station ?: return
        val session = session ?: return
        session.setMetadata(MediaMetadata.Builder()
            .putString(MediaMetadata.METADATA_KEY_TITLE, s.name)
            .putString(MediaMetadata.METADATA_KEY_ARTIST, line)
            .putLong(MediaMetadata.METADATA_KEY_DURATION, -1L)
            .apply { artwork?.let { putBitmap(MediaMetadata.METADATA_KEY_ART, it) } }
            .build())
        var actions = PlaybackState.ACTION_PLAY or PlaybackState.ACTION_PAUSE or PlaybackState.ACTION_PLAY_PAUSE or PlaybackState.ACTION_STOP
        if (hasNext) actions = actions or PlaybackState.ACTION_SKIP_TO_NEXT or PlaybackState.ACTION_SKIP_TO_PREVIOUS
        val state = when {
            error != null -> PlaybackState.STATE_ERROR
            paused -> PlaybackState.STATE_PAUSED
            waiting -> PlaybackState.STATE_BUFFERING
            else -> PlaybackState.STATE_PLAYING
        }
        session.setPlaybackState(PlaybackState.Builder().setActions(actions).setErrorMessage(error)
            .setState(state, PlaybackState.PLAYBACK_POSITION_UNKNOWN, if (state == PlaybackState.STATE_PLAYING) 1f else 0f).build())
        RadioService.show(app)
    }

    private fun loadArtwork(s: RadioStation) {
        if (artwork != null) return
        artwork = picture(null, s.name)
        publish()
        val url = s.picture ?: return
        scope.launch {
            val logo = runCatching {
                SingletonImageLoader.get(app).execute(ImageRequest.Builder(app).data(url).size(512).allowHardware(false).build()).image?.toBitmap()
            }.getOrNull() ?: return@launch
            if (station?.id != s.id) return@launch
            artwork = runCatching { picture(logo, s.name) }.getOrNull() ?: return@launch
            publish()
        }
    }

    /** A square for the lock screen: station logos come in every shape, small, and often transparent. */
    private fun picture(logo: Bitmap?, name: String): Bitmap {
        val side = 512f
        val out = Bitmap.createBitmap(side.toInt(), side.toInt(), Bitmap.Config.ARGB_8888)
        val canvas = Canvas(out)
        canvas.drawPaint(Paint().apply { shader = LinearGradient(0f, 0f, side, side, 0xFF4D338C.toInt(), 0xFF141224.toInt(), Shader.TileMode.CLAMP) })
        if (logo != null && logo.width > 0 && logo.height > 0) {
            val scale = minOf(side * 0.8f / logo.width, side * 0.8f / logo.height)
            val w = logo.width * scale
            val h = logo.height * scale
            canvas.drawBitmap(logo, null, RectF((side - w) / 2, (side - h) / 2, (side + w) / 2, (side + h) / 2), Paint(Paint.FILTER_BITMAP_FLAG or Paint.ANTI_ALIAS_FLAG))
        } else {
            val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = -1; textSize = 190f; typeface = Typeface.DEFAULT_BOLD; textAlign = Paint.Align.CENTER }
            val initials = name.split(" ").filter { it.isNotEmpty() }.take(2).joinToString("") { it.take(1) }.uppercase()
            canvas.drawText(initials, side / 2, side / 2 - (paint.descent() + paint.ascent()) / 2, paint)
        }
        return out
    }
}
