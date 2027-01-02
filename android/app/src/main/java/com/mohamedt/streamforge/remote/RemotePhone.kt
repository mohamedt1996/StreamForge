package com.mohamedt.streamforge.remote

import android.content.Context
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import android.os.Build
import android.os.SystemClock
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.ProcessLifecycleOwner
import com.mohamedt.streamforge.core.Store
import com.mohamedt.streamforge.core.dbl
import com.mohamedt.streamforge.core.str
import com.mohamedt.streamforge.core.tr
import com.mohamedt.streamforge.dispatcharr.Channel
import com.mohamedt.streamforge.dispatcharr.Programme
import com.mohamedt.streamforge.player.PlaybackRequest
import com.mohamedt.streamforge.core.bool
import com.mohamedt.streamforge.radio.RadioStation
import com.mohamedt.streamforge.sync.SyncMapping
import com.mohamedt.streamforge.ui.DeviceInput
import java.net.InetSocketAddress
import java.net.Socket
import kotlin.concurrent.thread
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/** Phones and tablets: finds TVs that have StreamForge open, and is their remote (docs/REMOTE.md). */
object RemotePhone {
    /** [id] starts with "?" while only the address is known. */
    data class Tv(val id: String, val name: String, val host: java.net.InetAddress, val port: Int) {
        val unknown get() = id.startsWith("?")
    }

    /** Numbers to compare; [confirmed] is this side's yes, [allowed] the TV's. */
    data class Pairing(val tv: Tv, val code: String, val confirmed: Boolean = false, val allowed: Boolean = false)

    var tvs by mutableStateOf<List<Tv>>(emptyList()); private set
    /** Name of the TV this phone controls. */
    var connected by mutableStateOf<String?>(null); private set
    var connecting by mutableStateOf<String?>(null); private set
    var pairing by mutableStateOf<Pairing?>(null); private set
    var error by mutableStateOf<String?>(null); private set
    var state by mutableStateOf(RemoteState()); private set
    /** When [state] arrived, to count the position on until the next one. */
    var stateAt by mutableStateOf(0L); private set
    var note by mutableStateOf<String?>(null)
    /** The TV shows the page this phone shows. */
    var follow by mutableStateOf(true); private set
    /** The remote's own screen is open. */
    var open by mutableStateOf(false)
    /** A page the remote asks this phone to open (the sources of what the TV plays). */
    var goTo by mutableStateOf<com.mohamedt.streamforge.ui.Screen?>(null)
    /** Id and name of every TV this phone may control. */
    var paired by mutableStateOf<List<Pair<String, String>>>(emptyList()); private set
    /** What is typed on the search page. */
    var query by mutableStateOf("")

    /** Where the TV's film is, while somebody follows it ([followFilm]). Main thread. */
    val clock get() = filmClock
    private var filmClock = FilmClock()
    private var followers = 0
    private var asking: Job? = null

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private val pairs = RemotePairs("remote.tvs")
    private lateinit var app: Context
    private var link: RemoteLink? = null
    private var attempt = 0
    private var pendingKey: ByteArray? = null
    private var discovery: NsdManager.DiscoveryListener? = null
    private var looking = false
    internal var foreground = false; private set
    private var pinger: Job? = null
    private val found = LinkedHashMap<String, Tv>()
    private val waiting = ArrayDeque<NsdServiceInfo>()
    private var resolving = false
    private var sweeper: Job? = null

    private const val LAST = "remote.last"
    private const val ADDRESS = "remote.address"
    private const val LAST_AT = "remote.last.at"
    /** Reconnecting by itself is for a phone that went to sleep during a film, not for the next day. */
    private const val RECONNECT_MS = 2 * 60 * 60_000L

    fun init(context: Context) {
        app = context.applicationContext
        if (DeviceInput.isTv(app)) return
        follow = Store.prefs.getBoolean("remote.follow", true)
        FilmShaker.init(app)
        listPaired()
        ProcessLifecycleOwner.get().lifecycle.addObserver(object : DefaultLifecycleObserver {
            override fun onStart(owner: LifecycleOwner) { foreground = true; discover(); FilmShaker.update() }
            override fun onStop(owner: LifecycleOwner) { foreground = false; discover(); FilmShaker.update() }
        })
    }

    private fun listPaired() { paired = pairs.all().map { it.id to it.name } }

    val active: Boolean get() = connected != null

    fun changeFollow(on: Boolean) { follow = on; Store.prefs.edit().putBoolean("remote.follow", on).apply() }

    // MARK: Finding TVs

    /** Only while the list is on screen, or to come back to the TV used a moment ago. */
    fun look(on: Boolean) { looking = on; if (on) error = null; discover() }

    private val returning: String?
        get() = Store.prefs.getString(LAST, null)?.takeIf { System.currentTimeMillis() - Store.prefs.getLong(LAST_AT, 0) < RECONNECT_MS }

    private val nsd get() = app.getSystemService(Context.NSD_SERVICE) as NsdManager

    private fun discover() {
        val want = foreground && (looking || (link == null && returning != null))
        if (want == (discovery != null)) return
        if (!want) {
            discovery?.let { runCatching { nsd.stopServiceDiscovery(it) } }
            discovery = null
            sweeper?.cancel()
            return
        }
        found.clear(); tvs = emptyList(); waiting.clear(); resolving = false
        val listener = object : NsdManager.DiscoveryListener {
            override fun onDiscoveryStarted(type: String) = Unit
            override fun onDiscoveryStopped(type: String) = Unit
            override fun onStartDiscoveryFailed(type: String, code: Int) { scope.launch { discovery = null; error = tr("Couldn't look for TVs on this network") } }
            override fun onStopDiscoveryFailed(type: String, code: Int) = Unit
            override fun onServiceFound(info: NsdServiceInfo) { scope.launch { waiting.add(info); resolve() } }
            override fun onServiceLost(info: NsdServiceInfo) { scope.launch { found.remove(info.serviceName); tvs = found.values.toList() } }
        }
        discovery = listener
        if (runCatching { nsd.discoverServices(RemoteTv.SERVICE, NsdManager.PROTOCOL_DNS_SD, listener) }.isFailure) discovery = null
        sweep()
    }

    /** Some routers and TV boxes keep the search by name from arriving: then ask every address of the home network. */
    private fun sweep() {
        sweeper?.cancel()
        sweeper = scope.launch {
            delay(3000)
            while (isActive && link == null && pairing == null) {
                if (tvs.isEmpty()) {
                    val near = withContext(Dispatchers.IO) {
                        val mine = RemoteAddress.mine() ?: return@withContext emptyList()
                        val gate = Semaphore(48)
                        RemoteAddress.neighbours(mine).map { host -> async { gate.withPermit { ask(host) } } }.awaitAll().filterNotNull()
                    }
                    if (found.isEmpty() && near.isNotEmpty() && link == null) {
                        tvs = near
                        near.firstOrNull { it.id == returning }?.let { connect(it) }
                    }
                }
                if (!looking) break
                delay(8000)
            }
        }
    }

    /** The TV at this address, if there is one with StreamForge open. */
    private fun ask(host: String, port: Int = RemoteAddress.PORT): Tv? {
        val socket = Socket()
        return try {
            socket.connect(InetSocketAddress(host, port), 700)
            val l = RemoteLink(socket)
            try {
                l.waitLonger(3000)
                val (id, name) = l.phoneWho()
                Tv(id ?: "?$host", name ?: "TV ($host)", socket.inetAddress, port)
            } finally { l.close() }
        } catch (_: Exception) { null } finally { runCatching { socket.close() } }
    }

    /** What was typed the last time. */
    val typed: String get() = Store.prefs.getString(ADDRESS, null) ?: ""

    /** Connects to the address that the TV shows in its settings. */
    fun connect(address: String) {
        val (host, port) = RemoteAddress.parse(address) ?: run { error = tr("Type the address as the TV shows it, such as %s", "192.168.1.20"); return }
        Store.prefs.edit().putString(ADDRESS, address.trim()).apply()
        // Numbers only: this asks no name server.
        connect(Tv("?$host", host, java.net.InetAddress.getByName(host), port))
    }

    /** Android resolves one service at a time. */
    @Suppress("DEPRECATION")
    private fun resolve() {
        if (resolving) return
        val info = waiting.removeFirstOrNull() ?: return
        resolving = true
        val listener = object : NsdManager.ResolveListener {
            override fun onResolveFailed(info: NsdServiceInfo, code: Int) { scope.launch { resolving = false; resolve() } }
            override fun onServiceResolved(r: NsdServiceInfo) {
                scope.launch {
                    resolving = false
                    val id = r.attributes["id"]?.let { String(it) }
                    val host = r.host
                    if (id != null && host != null && discovery != null) {
                        found[info.serviceName] = Tv(id, info.serviceName, host, r.port)
                        tvs = found.values.distinctBy { it.id }
                        if (link == null && pairing == null && id == returning) found[info.serviceName]?.let { connect(it) }
                    }
                    resolve()
                }
            }
        }
        if (runCatching { nsd.resolveService(info, listener) }.isFailure) { resolving = false; resolve() }
    }

    fun isPaired(tv: Tv) = pairs.find(tv.id) != null

    // MARK: Connecting

    private fun me() = RemoteSelf(RemotePairs.myId(),
        android.provider.Settings.Global.getString(app.contentResolver, android.provider.Settings.Global.DEVICE_NAME)?.takeIf { it.isNotBlank() } ?: Build.MODEL)

    fun connect(to: Tv) {
        close()
        val mine = ++attempt
        error = null
        connecting = to.name
        val me = me()
        thread(name = "remote-tv", isDaemon = true) {
            var l: RemoteLink? = null
            fun ui(block: () -> Unit) { scope.launch { if (attempt == mine) block() } }
            var tv = to
            try {
                if (tv.unknown) ask(tv.host.hostAddress ?: "", tv.port)?.let { tv = it }
                val socket = Socket().apply { connect(InetSocketAddress(tv.host, tv.port), 6000) }
                l = RemoteLink(socket)
                val opened = l
                ui { link = opened }
                val key = pairs.find(tv.id)?.key
                if (key == null) { pair(opened, tv, me, ::ui); return@thread }
                if (!opened.phoneHello(me, tv.id, key)) {
                    // Forgotten on the TV: pair again.
                    pairs.remove(tv.id)
                    ui { connect(tv) }
                    return@thread
                }
                while (true) {
                    val m = opened.read()
                    val at = SystemClock.elapsedRealtimeNanos() / 1e9
                    when (m.str("t")) {
                        "clock" -> FilmTime.parse(m)?.let { t -> ui {
                            val turns = filmClock.turns
                            filmClock.feed(t, m.dbl("at")?.div(1000), at)
                            if (filmClock.turns != turns) FilmShaker.turned()
                        } }
                        "shake" -> FilmShake.parse(m)?.let { s -> ui { FilmShaker.take(s) } }
                        "state" -> { val s = RemoteWire.state(m).copy(radio = m.bool("radio")); ui { arrived(tv, opened, s) } }
                        "note" -> ui { note = m.str("text") }
                        "bye" -> { ui { Store.prefs.edit().putLong(LAST_AT, System.currentTimeMillis()).apply() }; break }
                    }
                }
                ui { lost(null) }
            } catch (e: Exception) {
                val before = connected == null
                ui { lost(if (before) tr("Couldn't connect to %s", tv.name) else null) }
            } finally {
                l?.close()
            }
        }
    }

    private fun pair(l: RemoteLink, tv: Tv, me: RemoteSelf, ui: (() -> Unit) -> Unit) {
        val p = try { l.phonePair(me) } catch (e: java.io.IOException) {
            ui { lost(if (e.message == "busy") tr("The TV can't pair right now. Close what it plays, or open StreamForge on it again.") else tr("Couldn't connect to %s", tv.name)) }
            return
        }
        ui { connecting = null; pendingKey = p.key; pairing = Pairing(tv.copy(id = p.otherId, name = if (tv.unknown) p.otherName else tv.name), p.code) }
        l.waitLonger(120_000)
        val answer = l.read().str("t")
        ui {
            if (answer == "allowed") { pairing = pairing?.copy(allowed = true); finishPairing() } else lost(tr("%s said no", tv.name))
        }
    }

    /** The person says both screens show the same number. */
    fun confirmPairing() { pairing = pairing?.copy(confirmed = true); finishPairing() }

    private fun finishPairing() {
        val p = pairing ?: return
        val key = pendingKey ?: return
        if (!p.confirmed || !p.allowed) return
        pairs.save(p.tv.id, p.tv.name, key)
        listPaired()
        pairing = null
        pendingKey = null
        connect(p.tv)
    }

    private fun arrived(tv: Tv, l: RemoteLink, s: RemoteState) {
        state = s
        stateAt = System.currentTimeMillis()
        if (connected != null) return FilmShaker.update()
        connected = tv.name
        connecting = null
        Store.prefs.edit().putString(LAST, tv.id).putLong(LAST_AT, stateAt).apply()
        pinger = scope.launch {
            while (isActive) {
                delay(5000)
                l.send(buildJsonObject { put("t", "ping") })
                Store.prefs.edit().putLong(LAST_AT, System.currentTimeMillis()).apply()
            }
        }
        discover()
        askClock()
        FilmShaker.update()
    }

    /** Keeps [clock] right until called with false as often as with true. */
    fun followFilm(on: Boolean) {
        followers += if (on) 1 else -1
        askClock()
    }

    private fun askClock() {
        if (followers <= 0 || connected == null) { asking?.cancel(); asking = null; return }
        if (asking?.isActive == true) return
        filmClock = FilmClock()
        asking = scope.launch {
            var turns = -1
            var quick = 0
            while (isActive) {
                link?.send(buildJsonObject { put("t", "clock"); put("at", SystemClock.elapsedRealtimeNanos() / 1e6) })
                if (filmClock.turns != turns) { turns = filmClock.turns; quick = 8 }
                delay(if (quick-- > 0) 150 else 1000)
            }
        }
    }

    private fun lost(why: String?) {
        close()
        error = why
        // Found again: connects by itself (see resolve).
        discover()
    }

    private fun close() {
        attempt++
        pinger?.cancel()
        asking?.cancel()
        asking = null
        filmClock = FilmClock()
        link?.close()
        link = null
        connected = null
        connecting = null
        pairing = null
        pendingKey = null
        state = RemoteState()
        FilmShaker.update()
    }

    /** Back to playing on this phone. */
    fun disconnect() {
        Store.prefs.edit().remove(LAST).apply()
        close()
        open = false
        discover()
    }

    fun forget(id: String) { pairs.remove(id); listPaired(); if (active) disconnect() }

    // MARK: Commands

    /** The TV tells this phone about the film's big moments, or no longer does. */
    fun askForShakes(on: Boolean) { link?.send(buildJsonObject { put("t", "shake"); put("on", on) }) }

    fun act(what: String, value: Double? = null) {
        link?.send(buildJsonObject { put("t", "do"); put("what", what); value?.let { put("value", it) } })
    }

    /** [front]: also leaves the player. */
    fun show(place: RemotePlace, front: Boolean = false) {
        if (!active) return
        val o = RemoteWire.place(place)
        link?.send(if (front) JsonObject(o + ("front" to kotlinx.serialization.json.JsonPrimitive(true))) else o)
    }

    /** True when the TV plays it instead of this phone. */
    fun takes(r: PlaybackRequest): Boolean {
        if (!active) return false
        link?.send(RemoteWire.play(r))
        note = tr("Playing on %s", connected ?: "")
        return true
    }

    /** A radio station: one of a playlist is a channel there too. */
    fun takes(station: RadioStation): Boolean {
        if (!active) return false
        val channel = station.channelId
        if (channel == null && !state.radio) return false
        link?.send(buildJsonObject {
            if (channel != null) {
                put("t", "channel")
                put("id", channel)
                put("name", station.name)
            } else {
                put("t", "radio")
                put("id", station.id)
                put("station", SyncMapping.stationJson(station))
            }
        })
        note = tr("Playing on %s", connected ?: "")
        return true
    }

    fun takes(ch: Channel, p: Programme? = null): Boolean {
        if (!active) return false
        link?.send(buildJsonObject {
            put("t", if (p == null) "channel" else "catchup")
            put("id", ch.id)
            put("name", ch.name)
            p?.let { put("start", it.start); put("end", it.end); put("title", it.title) }
        })
        note = tr("Playing on %s", connected ?: "")
        return true
    }
}
