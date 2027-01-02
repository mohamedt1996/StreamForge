package com.mohamedt.streamforge.remote

import android.app.Activity
import android.app.Instrumentation
import android.content.Context
import android.media.AudioManager
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import android.net.wifi.WifiManager
import android.os.Build
import android.os.SystemClock
import android.view.KeyEvent
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.ProcessLifecycleOwner
import com.mohamedt.streamforge.BuildConfig
import com.mohamedt.streamforge.MainActivity
import com.mohamedt.streamforge.MultiviewActivity
import com.mohamedt.streamforge.PlayerActivity
import com.mohamedt.streamforge.core.MediaItem
import com.mohamedt.streamforge.core.MediaType
import com.mohamedt.streamforge.core.Store
import com.mohamedt.streamforge.core.bool
import com.mohamedt.streamforge.core.child
import com.mohamedt.streamforge.core.dbl
import com.mohamedt.streamforge.core.int
import com.mohamedt.streamforge.core.long
import com.mohamedt.streamforge.core.str
import com.mohamedt.streamforge.core.tr
import com.mohamedt.streamforge.dispatcharr.DispatcharrRepo
import com.mohamedt.streamforge.dispatcharr.Programme
import com.mohamedt.streamforge.library.KidsFilter
import com.mohamedt.streamforge.radio.RadioPlayer
import com.mohamedt.streamforge.radio.withRadio
import com.mohamedt.streamforge.sync.SyncMapping
import com.mohamedt.streamforge.library.Profiles
import com.mohamedt.streamforge.player.PlaybackRequest
import com.mohamedt.streamforge.player.Player
import com.mohamedt.streamforge.player.PlayerController
import com.mohamedt.streamforge.player.Shared
import com.mohamedt.streamforge.player.SourcesModel
import com.mohamedt.streamforge.sound.SoundFile
import com.mohamedt.streamforge.ui.DeviceInput
import com.mohamedt.streamforge.ui.Screen
import com.mohamedt.streamforge.ui.Tab
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.Executors
import kotlin.concurrent.thread
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/** Android TV: listens for paired phones while the app is open and does what they say (docs/REMOTE.md). */
object RemoteTv {
    const val SERVICE = "_sfremote._tcp"

    /** A phone wants to pair: the same number is on its screen. */
    class Request internal constructor(val name: String, val code: String, private val answer: (Boolean) -> Unit) {
        fun allow() = answer(true)
        fun deny() = answer(false)
    }

    private class Phone(val id: String, val name: String, val link: RemoteLink) {
        /** When it last asked where the film is. */
        @Volatile var followedAt = Long.MIN_VALUE / 2
        /** It wants to shake with the film. */
        @Volatile var shakes = false
    }

    var request by mutableStateOf<Request?>(null); private set
    /** Where the phone wants the app to be, until the UI goes there. */
    var place by mutableStateOf<RemotePlace?>(null)
    /** Text for the search page, until it takes it. */
    var search by mutableStateOf<String?>(null)
    /** Names of the phones connected now. */
    var connected by mutableStateOf<List<String>>(emptyList()); private set
    var paired by mutableStateOf<List<Pair<String, String>>>(emptyList()); private set
    var enabled by mutableStateOf(true); private set
    /** What to type on the phone when it doesn't find this TV. */
    var address by mutableStateOf<String?>(null); private set

    /** What the shell shows, for the phone's screen. */
    internal var tab = Tab.HOME
    internal var title: String? = null
    @Volatile internal var player: PlayerController? = null
    internal var activity: Activity? = null

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private val phones = CopyOnWriteArrayList<Phone>()
    private val pairs = RemotePairs("remote.phones")
    private val keys = Executors.newSingleThreadExecutor { Thread(it, "remote-keys").apply { isDaemon = true } }
    private lateinit var app: Context
    private var server: ServerSocket? = null
    private var registration: NsdManager.RegistrationListener? = null
    private var multicast: WifiManager.MulticastLock? = null
    private var announcing: Job? = null
    private var pusher: Job? = null
    private var starting: Job? = null
    private var refusals = 0

    fun init(context: Context) {
        app = context.applicationContext
        if (!DeviceInput.isTv(app)) return
        enabled = Store.prefs.getBoolean("remote.enabled", true)
        paired = pairs.all().map { it.id to it.name }
        ProcessLifecycleOwner.get().lifecycle.addObserver(object : DefaultLifecycleObserver {
            override fun onStart(owner: LifecycleOwner) = start()
            override fun onStop(owner: LifecycleOwner) = stop()
        })
    }

    fun enable(on: Boolean) {
        enabled = on
        Store.prefs.edit().putBoolean("remote.enabled", on).apply()
        if (on) start() else stop()
    }

    fun forget(id: String) {
        pairs.remove(id)
        paired = pairs.all().map { it.id to it.name }
        phones.filter { it.id == id }.forEach { it.link.finish(buildJsonObject { put("t", "bye") }) }
    }

    val deviceName: String
        get() = android.provider.Settings.Global.getString(app.contentResolver, android.provider.Settings.Global.DEVICE_NAME)?.takeIf { it.isNotBlank() } ?: Build.MODEL

    private fun me() = RemoteSelf(RemotePairs.myId(), deviceName)

    // MARK: Listening

    private fun start() {
        if (!enabled || server != null) return
        refusals = 0
        val socket = runCatching { ServerSocket().apply { reuseAddress = true; bind(InetSocketAddress(RemoteAddress.PORT)) } }.getOrNull()
            ?: runCatching { ServerSocket(0) }.getOrNull() ?: return
        server = socket
        thread(name = "remote-listen", isDaemon = true) {
            // Every phone that listens takes two.
            val busy = java.util.concurrent.Semaphore(16)
            while (!socket.isClosed) {
                val s = runCatching { socket.accept() }.getOrNull() ?: break
                if (!busy.tryAcquire()) { runCatching { s.close() }; continue }
                thread(name = "remote-phone", isDaemon = true) { try { serve(s) } finally { busy.release() } }
            }
        }
        // Without this lock the Wi-Fi chip of many TV boxes drops the question "which TVs are there?".
        multicast = runCatching {
            (app.getSystemService(Context.WIFI_SERVICE) as WifiManager).createMulticastLock("streamforge-remote").apply { setReferenceCounted(false); acquire() }
        }.getOrNull()
        announce(socket.localPort)
        pusher = scope.launch { pushStates() }
        scope.launch {
            while (server === socket) {
                address = withContext(Dispatchers.IO) { RemoteAddress.mine() }?.let { if (socket.localPort == RemoteAddress.PORT) it else "$it:${socket.localPort}" }
                delay(10_000)
            }
        }
    }

    private fun announce(at: Int) {
        val info = NsdServiceInfo().apply {
            // At most 63 bytes, and Arabic letters take two each.
            var name = deviceName
            while (name.toByteArray().size > 60) name = name.dropLast(1)
            serviceName = name.trim().ifEmpty { "TV" }
            serviceType = SERVICE
            port = at
            setAttribute("id", RemotePairs.myId())
            setAttribute("v", "1")
        }
        val listener = object : NsdManager.RegistrationListener {
            override fun onServiceRegistered(info: NsdServiceInfo) = Unit
            override fun onRegistrationFailed(info: NsdServiceInfo, code: Int) { scope.launch { if (registration != null) again(at) } }
            override fun onServiceUnregistered(info: NsdServiceInfo) = Unit
            override fun onUnregistrationFailed(info: NsdServiceInfo, code: Int) = Unit
        }
        registration = listener
        if (runCatching { nsd.registerService(info, NsdManager.PROTOCOL_DNS_SD, listener) }.isFailure) again(at)
    }

    /** The network wasn't there yet, or Android was busy. */
    private fun again(at: Int) {
        registration = null
        announcing?.cancel()
        announcing = scope.launch { delay(5000); if (server?.localPort == at) announce(at) }
    }

    private val nsd get() = app.getSystemService(Context.NSD_SERVICE) as NsdManager

    private fun stop() {
        registration?.let { runCatching { nsd.unregisterService(it) } }
        registration = null
        announcing?.cancel()
        multicast?.let { runCatching { it.release() } }
        multicast = null
        runCatching { server?.close() }
        server = null
        address = null
        pusher?.cancel()
        phones.forEach { it.link.finish(buildJsonObject { put("t", "bye") }) }
        request = null
    }

    /** One phone, from hello to goodbye. Runs on its own thread. */
    private fun serve(socket: Socket) {
        val link = runCatching { RemoteLink(socket) }.getOrNull() ?: return
        try {
            val first = link.read()
            when (first.str("t")) {
                // Says no more than the announcement on the network does.
                "who" -> link.finish(buildJsonObject { put("t", "who"); put("v", 1); put("id", RemotePairs.myId()); put("name", deviceName.take(60)) })
                "pair" -> pair(link, first)
                "hello" -> {
                    val known = pairs.find(first.str("id"))
                    if (known == null) { link.finish(buildJsonObject { put("t", "unknown") }); return }
                    link.tvHello(me(), first, known.key)
                    if (first.str("for") == "sound") return listen(link, known.name)
                    val phone = Phone(known.id, known.name, link)
                    // The same phone again: its old connection died without a goodbye.
                    phones.filter { it.id == phone.id }.forEach { it.link.close() }
                    phones.add(phone)
                    listPhones()
                    scope.launch { link.send(RemoteWire.state(state().withRadio())) }
                    try {
                        while (true) {
                            val message = link.read()
                            when (message.str("t")) {
                                "ping" -> link.send(buildJsonObject { put("t", "pong") })
                                // Here and now: every wait makes the answer worth less.
                                "clock" -> {
                                    phone.followedAt = SystemClock.elapsedRealtime()
                                    player?.filmTime()?.let { link.send(it.json(message.dbl("at"))) }
                                }
                                "shake" -> {
                                    phone.shakes = message.bool("on")
                                    scope.launch { player?.measureIfWanted() }
                                }
                                else -> scope.launch { runCatching { handle(message, phone) } }
                            }
                        }
                    } finally {
                        phones.remove(phone)
                        listPhones()
                    }
                }
            }
        } catch (_: Exception) {
        } finally {
            if (link.isClosed.not() && phones.none { it.link === link }) link.finish(buildJsonObject { put("t", "bye") })
        }
    }

    // MARK: Phones that listen

    private val listening = CopyOnWriteArrayList<RemoteLink>()
    /** How many phones get their sound from here (docs/REMOTE.md, "Hearing the film"). */
    val listeners: Int get() = listening.size

    /** A connection of its own, so the sound never keeps the remote waiting. */
    private fun listen(link: RemoteLink, name: String) {
        var running: Thread? = null
        fun hush() { running?.interrupt(); running?.join(2000); running = null }
        listening.add(link)
        try {
            while (true) {
                val m = link.read()
                when (m.str("t")) {
                    "ping" -> link.send(buildJsonObject { put("t", "pong") })
                    "hear", "read" -> {
                        hush()
                        running = thread(name = "remote-sound", isDaemon = true) { try { feed(link, name, m, m.str("t") == "read") } catch (_: InterruptedException) { } }
                    }
                    "hush" -> hush()
                }
            }
        } finally {
            listening.remove(link)
            link.close()
            hush()
        }
    }

    /** One track from one moment on, until the phone asks for something else. */
    private fun feed(link: RemoteLink, name: String, m: JsonObject, text: Boolean) {
        val film = m.int("film") ?: return
        val track = m.int("track") ?: return
        val from = m.dbl("at") ?: return
        // Sent back, so the phone can tell the answer from what it asked for before.
        val question = m.int("n") ?: 0
        val shared = runBlocking(Dispatchers.Main) { player?.share(film, track, text, from, name) } ?: Shared.No
        fun answer(more: kotlinx.serialization.json.JsonObjectBuilder.() -> Unit) = link.send(buildJsonObject { put("t", "sound"); put("n", question); put("film", film); put("track", track); more() })
        when (shared) {
            Shared.No -> answer { put("none", true) }
            is Shared.There -> answer {
                put("zero", shared.zero)
                put("url", shared.url)
                put("index", shared.index)
                if (shared.headers.isNotEmpty()) put("headers", JsonObject(shared.headers.mapValues { kotlinx.serialization.json.JsonPrimitive(it.value) }))
            }
            is Shared.Here -> {
                answer { put("zero", shared.zero) }
                val reader = shared.store.Reader(shared.track.number, from.coerceAtLeast(0.0) + shared.zero)
                if (text) while (true) {
                    val lines = reader.lines(10_000) ?: break
                    for (l in lines) link.send(buildJsonObject { put("t", "line"); put("n", question); put("start", l.time - shared.zero); l.end?.let { put("end", it - shared.zero) }; put("text", l.text) })
                } else {
                    if (!link.sendData(shared.store.start(shared.track))) return
                    while (true) {
                        val blocks = reader.next(10_000) ?: break
                        if (blocks.isNotEmpty() && !link.sendData(SoundFile.more(blocks))) return
                    }
                }
                // The TV opened something else, or the same film anew.
                answer { put("over", true) }
            }
        }
    }

    private fun listPhones() { scope.launch { connected = phones.map { it.name }.distinct() } }

    private fun pair(link: RemoteLink, first: JsonObject) {
        // Somebody on the network keeps asking: enough until the app is opened again.
        if (refusals >= 3 || request != null) { link.finish(buildJsonObject { put("t", "busy") }); return }
        val pairing = link.tvPair(me(), first)
        val ask = Request(pairing.otherName, pairing.code) { yes ->
            request = null
            if (yes) {
                pairs.save(pairing.otherId, pairing.otherName, pairing.key)
                paired = pairs.all().map { it.id to it.name }
            } else refusals++
            link.finish(buildJsonObject { put("t", if (yes) "allowed" else "denied") })
        }
        scope.launch { if (request == null) request = ask else link.close() }
        // Until it was answered here, or the phone gave up.
        link.waitLonger(120_000)
        try { link.read() } catch (_: Exception) {
        } finally {
            link.close()
            scope.launch { if (request === ask) request = null }
        }
    }

    // MARK: Telling the phone

    private suspend fun pushStates() {
        var last: JsonObject? = null
        while (scope.isActive) {
            delay(500)
            if (phones.isEmpty()) { last = null; continue }
            val now = RemoteWire.state(state().withRadio())
            if (now != last) { phones.forEach { it.link.send(now) }; last = now }
        }
    }

    /** The film started, stopped or jumped: phones that go along with it shouldn't have to find out. */
    fun filmTurned() {
        val following = phones.filter { SystemClock.elapsedRealtime() - it.followedAt < 5000 }.ifEmpty { return }
        scope.launch(Dispatchers.IO) { player?.filmTime()?.json(null)?.let { now -> following.forEach { it.link.send(now) } } }
    }

    /** A phone wants to know about the big moments of the film. */
    val wantsShakes: Boolean get() = phones.any { it.shakes }

    /** Any thread. */
    fun shake(s: FilmShake) {
        val message = s.json()
        phones.forEach { if (it.shakes) it.link.send(message) }
    }

    private fun note(phone: Phone, text: String) = phone.link.send(buildJsonObject { put("t", "note"); put("text", text) })

    internal fun state(): RemoteState = RemoteState(tab, title, arrows = true, kids = Profiles.kidsMode, clock = true, shake = BuildConfig.MEASURES_SOUND, player = player?.let { c ->
        RemotePlaying(
            title = c.title, subtitle = c.subtitle, poster = c.request.item.poster ?: c.request.item.backdrop,
            item = c.request.item.takeIf { it.type == MediaType.MOVIE || it.type == MediaType.SERIES },
            live = c.isLive, paused = c.paused, buffering = c.buffering,
            // Whole seconds: the phone counts on by itself between them.
            position = (c.positionMs / 1000).toDouble(), duration = (c.durationMs / 1000).toDouble(),
            next = c.isLive || c.nextEpisode != null, skip = c.activeSegment?.label,
            audio = c.audioTracks.map { RemoteTrack(it.id, it.label, it.selected, it.lang) },
            subtitles = c.subtitleTracks.map { RemoteTrack(it.id, it.label, it.selected, it.lang, it.isText) },
            episode = c.request.episode, file = c.request.source.filename, size = c.request.source.size, shares = c.sharesSound,
        )
    })

    // MARK: Doing what the phone says

    private suspend fun handle(m: JsonObject, phone: Phone) {
        if (Profiles.choosing) return note(phone, tr("Choose a profile on the TV first"))
        when (m.str("t")) {
            "place" -> {
                val front = m.bool("front")
                if (player != null && !front) return
                val p = RemoteWire.place(m) ?: return
                (p.screen as? Screen.Detail)?.let { if (!allowed(it.item)) return note(phone, tr("Not available in the kids profile on the TV")) }
                if (front) closePlayer()
                starting?.cancel()
                p.query?.let { search = it }
                place = p.copy(query = null)
            }
            "play" -> RemoteWire.play(m)?.let { play(it, phone) }
            "channel" -> m.long("id")?.let { id ->
                val ch = DispatcharrRepo.channel(id) ?: return note(phone, tr("The TV doesn't have %s", m.str("name") ?: ""))
                starting?.cancel()
                Player.playChannel(front(), ch, DispatcharrRepo.channels)
            }
            "catchup" -> m.long("id")?.let { id ->
                val ch = DispatcharrRepo.channel(id) ?: return note(phone, tr("The TV doesn't have %s", m.str("name") ?: ""))
                starting?.cancel()
                Player.playCatchup(front(), ch, Programme(m.long("start") ?: return, m.long("end") ?: return, m.str("title") ?: ch.name))
            }
            "radio" -> {
                if (Profiles.kidsMode) return note(phone, tr("Not available in the kids profile on the TV"))
                val station = SyncMapping.station(m.str("id") ?: return, m.child("station") ?: return) ?: return
                starting?.cancel()
                closePlayer()
                place = RemotePlace(Tab.LIVE, Screen.Radio)
                RadioPlayer.play(app, station)
            }
            "do" -> act(m.str("what") ?: return, m.dbl("value"))
        }
    }

    private fun front(): Context = activity ?: app

    private fun allowed(item: MediaItem): Boolean = !Profiles.kidsMode || when (item.origin.kind) {
        // The kids profile's own library was filtered already.
        "xc-movie" -> DispatcharrRepo.movieItems.any { it.id == item.id }
        "xc-series" -> DispatcharrRepo.seriesItems.any { it.id == item.id }
        else -> item.type != MediaType.OTHER && KidsFilter.allows(item)
    }

    private fun play(p: RemoteWire.Play, phone: Phone) {
        if (!allowed(p.item)) return note(phone, tr("Not available in the kids profile on the TV"))
        starting?.cancel()
        if (p.source != null) {
            Player.play(front(), PlaybackRequest(p.item, p.episode, p.source, p.startMs, p.upcoming))
            return
        }
        // Playing from a file on the phone: the TV looks for its own copy.
        closePlayer()
        place = RemotePlace(if (p.item.type == MediaType.SERIES) Tab.SERIES else Tab.MOVIES, Screen.Detail(p.item))
        note(phone, tr("Finding sources on the TV…"))
        starting = scope.launch {
            val sources = SourcesModel(p.item, p.episode)
            withContext(Dispatchers.Main) { sources.load() }
            val best = sources.sorted.firstOrNull() ?: return@launch note(phone, tr("The TV found no source"))
            Player.play(front(), PlaybackRequest(p.item, p.episode, best, p.startMs, p.upcoming))
        }
    }

    private fun closePlayer() { (activity as? PlayerActivity)?.finish() }

    private fun act(what: String, value: Double?) {
        val c = player
        if (c == null && RadioPlayer.station != null && activity !is MultiviewActivity) when (what) {
            "toggle" -> return RadioPlayer.toggle()
            "play" -> return RadioPlayer.resume()
            "pause" -> return RadioPlayer.pause()
            "next" -> return RadioPlayer.next()
            "previous" -> return RadioPlayer.previous()
            "stop" -> return RadioPlayer.stop()
        }
        when (what) {
            "toggle" -> c?.togglePause()
            "play" -> c?.setPausedByUser(false)
            "pause" -> c?.setPausedByUser(true)
            "seek" -> value?.let { c?.seekTo((it * 1000).toLong()) }
            "seekBy" -> value?.let { c?.seekBy((it * 1000).toLong()) }
            "next" -> c?.let { if (it.isLive) it.zap(1) else it.playNextEpisode() }
            "previous" -> c?.let { if (it.isLive) it.zap(-1) else it.seekTo(0) }
            "stop" -> closePlayer()
            "audio" -> c?.audioTracks?.firstOrNull { it.id == value?.toInt() }?.let(c::selectAudio)
            "subtitle" -> c?.selectSubtitle(c.subtitleTracks.firstOrNull { it.id == value?.toInt() })
            "skip" -> c?.skipSegment()
            "volumeBy" -> (app.getSystemService(Context.AUDIO_SERVICE) as AudioManager).adjustStreamVolume(AudioManager.STREAM_MUSIC,
                if ((value ?: 0.0) < 0) AudioManager.ADJUST_LOWER else AudioManager.ADJUST_RAISE, AudioManager.FLAG_SHOW_UI)
            "home" -> { closePlayer(); place = RemotePlace(Tab.HOME) }
            else -> KEYS[what]?.let(::press)
        }
    }

    private val KEYS = mapOf("up" to KeyEvent.KEYCODE_DPAD_UP, "down" to KeyEvent.KEYCODE_DPAD_DOWN, "left" to KeyEvent.KEYCODE_DPAD_LEFT,
        "right" to KeyEvent.KEYCODE_DPAD_RIGHT, "ok" to KeyEvent.KEYCODE_DPAD_CENTER, "back" to KeyEvent.KEYCODE_BACK)

    /** As if the key came from the TV's own remote; Android lets an app do this only for its own windows. */
    private fun press(key: Int) {
        val a = activity ?: return
        keys.execute {
            if (runCatching { Instrumentation().sendKeyDownUpSync(key) }.isFailure) a.runOnUiThread {
                // The keyboard is on top, for instance.
                a.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, key))
                a.dispatchKeyEvent(KeyEvent(KeyEvent.ACTION_UP, key))
            }
        }
    }

    internal fun shown(a: Activity) { activity = a }
    internal fun hidden(a: Activity) { if (activity === a) activity = null }
}
