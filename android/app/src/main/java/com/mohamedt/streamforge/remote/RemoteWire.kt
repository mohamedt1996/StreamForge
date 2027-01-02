package com.mohamedt.streamforge.remote

import com.mohamedt.streamforge.core.Episode
import com.mohamedt.streamforge.core.MediaItem
import com.mohamedt.streamforge.core.MediaType
import com.mohamedt.streamforge.core.Origin
import com.mohamedt.streamforge.core.bool
import com.mohamedt.streamforge.core.child
import com.mohamedt.streamforge.core.dbl
import com.mohamedt.streamforge.core.int
import com.mohamedt.streamforge.core.long
import com.mohamedt.streamforge.core.objects
import com.mohamedt.streamforge.core.str
import com.mohamedt.streamforge.core.strings
import com.mohamedt.streamforge.player.PlaybackRequest
import com.mohamedt.streamforge.player.PlaybackSource
import com.mohamedt.streamforge.player.SourceKind
import com.mohamedt.streamforge.stremio.Addons
import com.mohamedt.streamforge.sync.SyncMapping
import com.mohamedt.streamforge.sync.SyncState
import com.mohamedt.streamforge.torrent.TorrentSource
import com.mohamedt.streamforge.ui.Screen
import com.mohamedt.streamforge.ui.Tab
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put

/** A page of the app: what the phone shows and the TV follows. */
data class RemotePlace(val tab: Tab, val screen: Screen? = null, val query: String? = null)

data class RemoteTrack(
    val id: Int,
    val name: String,
    val on: Boolean,
    /** As the file writes it, such as "fre" or "pt-BR". */
    val lang: String? = null,
    /** Subtitles that a phone can read aloud from the film itself. */
    val text: Boolean = false,
)

/** What the TV is playing. Times in seconds, as in the protocol. */
data class RemotePlaying(
    val title: String,
    val subtitle: String? = null,
    val poster: String? = null,
    val item: MediaItem? = null,
    val live: Boolean = false,
    val paused: Boolean = false,
    val buffering: Boolean = false,
    val position: Double = 0.0,
    val duration: Double = 0.0,
    val next: Boolean = false,
    val skip: String? = null,
    val audio: List<RemoteTrack> = emptyList(),
    val subtitles: List<RemoteTrack> = emptyList(),
    val episode: Episode? = null,
    /** The film's file, for finding subtitles that fit it. */
    val file: String? = null,
    val size: Long? = null,
    /** Phones can have the film's soundtracks. */
    val shares: Boolean = false,
)

data class RemoteState(
    val tab: Tab = Tab.HOME,
    val title: String? = null,
    val arrows: Boolean = false,
    val kids: Boolean = false,
    /** The TV answers `clock`. */
    val clock: Boolean = false,
    /** The TV can find the big moments of a film, see [FilmShaker]. */
    val shake: Boolean = false,
    val player: RemotePlaying? = null,
    /** The TV can play a radio station it is given. */
    val radio: Boolean = false,
)

/** App data ⇄ the remote's JSON (docs/REMOTE.md). Items look the same as in the sync protocol. */
internal object RemoteWire {
    const val PHONE_VERSION = 1

    private fun mapping() = SyncState().also { SyncMapping.learnServers(it) }

    fun item(item: MediaItem): JsonObject {
        val st = mapping()
        val key = SyncMapping.itemKey(item, st)
        val base = if (key != null) SyncMapping.itemJson(item, key, st) else buildJsonObject {
            put("type", "other")
            put("id", item.id)
            put("title", item.title)
            item.poster?.let { put("poster", it) }
        }
        return if (item.genres.isEmpty()) base else JsonObject(base + ("genres" to JsonArray(item.genres.map { JsonPrimitive(it) })))
    }

    fun item(o: JsonObject?): MediaItem? {
        o ?: return null
        val found = if (o.str("type") == "other") {
            MediaItem(o.str("id") ?: return null, MediaType.OTHER, o.str("title") ?: "", poster = o.str("poster"), origin = Origin("tmdb"))
        } else SyncMapping.itemFromJson(o, mapping())
        return found?.copy(genres = o.strings("genres"))
    }

    fun source(s: PlaybackSource): JsonObject? {
        val where: Pair<String, kotlinx.serialization.json.JsonElement> = when (val k = s.kind) {
            is SourceKind.Direct -> {
                // Files on this phone and its own torrent engine mean nothing to the TV.
                if (!reachable(k.url)) return null
                "url" to JsonPrimitive(k.url)
            }
            is SourceKind.Torrent -> "torrent" to buildJsonObject {
                put("infoHash", k.source.infoHash)
                k.source.fileIdx?.let { put("fileIdx", it) }
                k.source.filename?.let { put("filename", it) }
                put("trackers", JsonArray(k.source.trackers.map { JsonPrimitive(it) }))
                k.source.title?.let { put("title", it) }
                k.source.season?.let { put("season", it) }
                k.source.episode?.let { put("episode", it) }
            }
            is SourceKind.Recording -> "recording" to JsonPrimitive(k.id)
            is SourceKind.External -> return null
        }
        return buildJsonObject {
            put("id", s.id)
            put("title", s.title)
            put("provider", s.provider)
            s.detail?.let { put("detail", it) }
            if (s.resolution > 0) put("resolution", s.resolution)
            s.size?.let { put("size", it) }
            s.bingeGroup?.let { put("bingeGroup", it) }
            s.filename?.let { put("filename", it) }
            put(where.first, where.second)
            (s.kind as? SourceKind.Direct)?.headers?.takeIf { it.isNotEmpty() }
                ?.let { h -> put("headers", JsonObject(h.mapValues { JsonPrimitive(it.value) })) }
        }
    }

    fun reachable(url: String): Boolean {
        val u = runCatching { java.net.URI(url) }.getOrNull()
        val scheme = u?.scheme?.lowercase() ?: url.substringBefore(':', "").lowercase()
        if (scheme != "http" && scheme != "https") return false
        val host = u?.host?.lowercase()?.trim('[', ']') ?: return u == null
        return host != "localhost" && host != "::1" && !host.startsWith("127.")
    }

    fun source(o: JsonObject?): PlaybackSource? {
        o ?: return null
        val torrent = o.child("torrent")
        val recording = o.long("recording")
        val url = o.str("url")
        val kind = when {
            torrent != null -> SourceKind.Torrent(TorrentSource(torrent.str("infoHash") ?: return null, torrent.int("fileIdx"), torrent.str("filename"),
                torrent.strings("trackers"), torrent.str("title"), season = torrent.int("season"), episode = torrent.int("episode")))
            recording != null -> SourceKind.Recording(recording)
            url != null && reachable(url) -> SourceKind.Direct(url, o.child("headers")?.mapNotNull { (k, _) -> o.child("headers")?.str(k)?.let { k to it } }?.toMap().orEmpty())
            else -> return null
        }
        return PlaybackSource(o.str("id") ?: "remote", kind, o.str("title") ?: "", o.str("detail"), o.str("provider") ?: "Phone",
            resolution = o.int("resolution") ?: 0, size = o.long("size"), bingeGroup = o.str("bingeGroup"), filename = o.str("filename"))
    }

    fun play(r: PlaybackRequest): JsonObject = buildJsonObject {
        put("t", "play")
        put("item", item(r.item))
        r.episode?.let { put("episode", SyncMapping.episodeJson(it)) }
        source(r.source)?.let { put("source", it) }
        r.startMs?.let { put("position", it / 1000.0) }
        if (r.upcoming.isNotEmpty()) put("upcoming", JsonArray(r.upcoming.take(60).map { SyncMapping.episodeJson(it) }))
    }

    fun episode(o: JsonObject?, item: MediaItem): Episode? {
        val s = o?.int("season") ?: return null
        return SyncMapping.episodeFor(item, s, o.int("episode") ?: return null, o)
    }

    /** Null source: the TV has to choose one itself. */
    class Play(val item: MediaItem, val episode: Episode?, val source: PlaybackSource?, val startMs: Long?, val upcoming: List<Episode>)

    fun play(o: JsonObject): Play? {
        val item = item(o.child("item")) ?: return null
        return Play(item, episode(o.child("episode"), item), source(o.child("source")), o.dbl("position")?.let { (it * 1000).toLong() },
            o.objects("upcoming").mapNotNull { episode(it, item) })
    }

    fun place(p: RemotePlace): JsonObject = buildJsonObject {
        put("t", "place")
        put("tab", p.tab.name.lowercase())
        p.query?.let { put("query", it) }
        screen(p.screen)?.let { put("screen", it) }
    }

    private fun screen(s: Screen?): JsonObject? = when (s) {
        null -> null
        is Screen.Detail -> buildJsonObject { put("kind", "detail"); put("item", item(s.item)) }
        is Screen.Person -> buildJsonObject { put("kind", "person"); s.id?.let { put("id", it) }; put("name", s.name) }
        is Screen.Collection -> buildJsonObject { put("kind", "collection"); put("id", s.id); put("name", s.name) }
        is Screen.Catalog -> buildJsonObject {
            put("kind", "catalog"); put("addonId", s.entry.addon.id); put("type", s.entry.catalog.type); put("id", s.entry.catalog.id); put("name", s.entry.title)
        }
        is Screen.Category -> buildJsonObject {
            put("kind", "category"); put("type", if (s.kind == MediaType.SERIES) "series" else "movie"); put("id", s.categoryId); put("name", s.title)
        }
        Screen.Guide -> buildJsonObject { put("kind", "guide") }
        Screen.Recordings -> buildJsonObject { put("kind", "recordings") }
        Screen.Calendar -> buildJsonObject { put("kind", "calendar") }
        Screen.Radio -> buildJsonObject { put("kind", "radio") }
        // Each device would pick something else, and has media servers and a server sign-in of its own.
        Screen.Pick, Screen.Dashboard, is Screen.MediaServer -> null
    }

    fun tab(name: String?): Tab? = Tab.entries.firstOrNull { it.name.equals(name, ignoreCase = true) }

    fun place(o: JsonObject): RemotePlace? {
        val tab = tab(o.str("tab")) ?: return null
        val s = o.child("screen")
        val name = s?.str("name") ?: ""
        val screen: Screen? = when (s?.str("kind")) {
            "detail" -> item(s.child("item"))?.let { Screen.Detail(it) }
            "person" -> Screen.Person(s.int("id"), name)
            "collection" -> s.int("id")?.let { Screen.Collection(it, name) }
            "catalog" -> Addons.catalogs.firstOrNull { it.addon.id == s.str("addonId") && it.catalog.type == s.str("type") && it.catalog.id == s.str("id") }?.let { Screen.Catalog(it) }
            "category" -> s.str("id")?.let { Screen.Category(if (s.str("type") == "series") MediaType.SERIES else MediaType.MOVIE, it, name) }
            "guide" -> Screen.Guide
            "recordings" -> Screen.Recordings
            "calendar" -> Screen.Calendar
            "radio" -> Screen.Radio
            else -> null
        }
        // A page this device can't show: leave the TV where it is.
        if (s != null && screen == null) return null
        return RemotePlace(tab, screen, o.str("query"))
    }

    private fun tracks(list: List<RemoteTrack>) = JsonArray(list.map { buildJsonObject { put("id", it.id); put("name", it.name); put("on", it.on); it.lang?.let { l -> put("lang", l) }; if (it.text) put("text", true) } })
    private fun tracks(o: JsonObject, key: String) = o.objects(key).mapNotNull { t -> t.int("id")?.let { RemoteTrack(it, t.str("name") ?: "", t.bool("on"), t.str("lang"), t.bool("text")) } }

    fun state(s: RemoteState): JsonObject = buildJsonObject {
        put("t", "state")
        put("radio", s.radio)
        put("tab", s.tab.name.lowercase())
        s.title?.let { put("title", it) }
        put("arrows", s.arrows)
        put("kids", s.kids)
        put("clock", s.clock)
        put("shake", s.shake)
        s.player?.let { p ->
            put("player", buildJsonObject {
                put("title", p.title)
                p.subtitle?.let { put("subtitle", it) }
                p.poster?.let { put("poster", it) }
                p.item?.let { put("item", item(it)) }
                put("live", p.live)
                put("paused", p.paused)
                put("buffering", p.buffering)
                put("position", p.position)
                put("duration", p.duration)
                put("next", p.next)
                p.skip?.let { put("skip", it) }
                put("audio", tracks(p.audio))
                put("subtitles", tracks(p.subtitles))
                p.episode?.let { put("episode", SyncMapping.episodeJson(it)) }
                p.file?.let { put("file", it) }
                p.size?.let { put("size", it) }
                put("shares", p.shares)
            })
        }
    }

    fun state(o: JsonObject): RemoteState = RemoteState(
        tab(o.str("tab")) ?: Tab.HOME, o.str("title"), o.bool("arrows"), o.bool("kids"), o.bool("clock"), o.bool("shake"),
        o.child("player")?.let { p ->
            val item = item(p.child("item"))
            RemotePlaying(p.str("title") ?: "", p.str("subtitle"), p.str("poster"), item, p.bool("live"), p.bool("paused"), p.bool("buffering"),
                p.dbl("position") ?: 0.0, p.dbl("duration") ?: 0.0, p.bool("next"), p.str("skip"), tracks(p, "audio"), tracks(p, "subtitles"),
                item?.let { episode(p.child("episode"), it) }, p.str("file"), p.long("size"), p.bool("shares"))
        })
}
