package com.mohamedt.streamforge.dispatcharr

import kotlinx.coroutines.delay
import androidx.compose.runtime.mutableLongStateOf
import android.util.Xml
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.mohamedt.streamforge.core.Http
import com.mohamedt.streamforge.core.Settings
import com.mohamedt.streamforge.core.Store
import java.io.File
import java.util.Calendar
import java.util.TimeZone
import java.util.concurrent.ConcurrentHashMap
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.builtins.MapSerializer
import kotlinx.serialization.builtins.serializer
import org.xmlpull.v1.XmlPullParser

/**
 * The full TV guide: Dispatcharr's XMLTV export (xmltv.php) downloaded, parsed in a streaming
 * pull parser, cached on disk and refreshed every few hours. XMLTV channel ids are Dispatcharr
 * channel numbers, which match the XC `epg_channel_id`.
 */
object GuideRepo {
    private const val STALE_MS = 4 * 3600_000L
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)

    var programmes by mutableStateOf<Map<String, List<Programme>>>(emptyMap()); private set
    var updatedAt by mutableStateOf(0L); private set
    var refreshing by mutableStateOf(false); private set
    var lastError by mutableStateOf<String?>(null); private set
    var programmeCount by mutableStateOf(0); private set

    /** End of the last programme in the downloaded guide (epoch ms), for the day picker. */
    var latest by mutableStateOf(0L); private set

    /** The current minute. What's on now is read against it, so progress bars move and the next programme takes over by itself. */
    var minute by mutableLongStateOf(System.currentTimeMillis()); private set

    /** Keeps [minute] current; runs while the app is on screen. */
    suspend fun keepTime() {
        while (true) {
            minute = System.currentTimeMillis()
            delay(60_000 - minute % 60_000)
        }
    }

    /** One state per channel, so loading a channel's programmes only redraws that channel. */
    private val fallback = ConcurrentHashMap<Long, MutableState<Pair<Long, List<Programme>>?>>()
    private fun fallbackState(id: Long) = fallback.getOrPut(id) { mutableStateOf(null) }
    /** The active source's guide, and with "All sources" the others' under keys of their own. */
    private var own: Map<String, List<Programme>> = emptyMap()
    private val others = HashMap<String, Map<String, List<Programme>>>()
    private var refreshJob: Job? = null
    /** The guide changed on the server while it was being downloaded. */
    private var outdated = false
    private val serializer = MapSerializer(String.serializer(), ListSerializer(Programme.serializer()))

    // Each server (or playlist) has its own guide: channel ids and numbers mean something else on another one.
    private fun cacheName(server: String) = "guide-cache-$server.json"
    private fun updatedKey(server: String) = "guide.updated.$server"

    fun init() {
        Store.file("guide-cache.json").delete() // older versions: all servers shared one file
        loadCache()
    }

    private fun loadCache() {
        val server = DispatcharrRepo.active?.id ?: return
        updatedAt = Store.prefs.getLong(updatedKey(server), 0L)
        scope.launch {
            val loaded = withContext(Dispatchers.IO) { Store.loadLarge(serializer, cacheName(server)) }
            if (loaded != null && own.isEmpty() && DispatcharrRepo.active?.id == server) applyProgrammes(loaded)
        }
    }

    /** The active server changed: drop its guide and show the new one's (refreshAll downloads it when it's old). */
    internal fun serverChanged() {
        refreshJob?.cancel()
        refreshJob = null
        outdated = false
        fallback.clear()
        applyProgrammes(emptyMap())
        updatedAt = 0L
        lastError = null
        loadCache()
    }

    internal fun forget(server: String) {
        Store.file(cacheName(server)).delete()
        others.remove(server)
        Store.prefs.edit().remove(updatedKey(server)).apply()
    }

    private fun applyProgrammes(map: Map<String, List<Programme>>) {
        own = map
        DispatcharrRepo.active?.id?.let(others::remove) // read again from its file once another one is active
        val rest = others.values
        programmes = if (rest.isEmpty()) map else HashMap(map).apply { rest.forEach(::putAll) }
        programmeCount = programmes.values.sumOf { it.size }
        latest = programmes.values.maxOfOrNull { it.lastOrNull()?.end ?: 0L } ?: 0L
    }

    internal fun dropOthers() {
        others.clear()
        applyProgrammes(own)
    }

    /** The guide of another source than the active, for "All sources". */
    internal suspend fun loadOther(server: Server, cacheOnly: Boolean = false) {
        val id = server.id
        if (id !in others) {
            withContext(Dispatchers.IO) { Store.loadLarge(serializer, cacheName(id)) }?.let { showOther(id, it) }
        }
        if (cacheOnly || (id in others && System.currentTimeMillis() - Store.prefs.getLong(updatedKey(id), 0L) < STALE_MS)) return
        try {
            val file = Store.cacheFile("guide-$id.xml")
            Http.download(LiveMix.client(server).xmltvUrl(Settings.values.guideDays, 1), file)
            val parsed = withContext(Dispatchers.Default) { parse(file, 1) }
            file.delete()
            if (parsed.isEmpty()) return
            withContext(Dispatchers.IO) { Store.saveLarge(serializer, parsed, cacheName(id)) }
            Store.prefs.edit().putLong(updatedKey(id), System.currentTimeMillis()).apply()
            showOther(id, parsed)
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            // Away, or no guide: the channels' own listings are asked for one by one.
        }
    }

    private suspend fun showOther(server: String, map: Map<String, List<Programme>>) {
        val tagged = withContext(Dispatchers.Default) { map.mapKeys { (k, _) -> LiveMix.guideKey(server, k) } }
        if (!LiveMix.on) return
        others[server] = tagged
        applyProgrammes(own)
    }

    internal fun key(channel: Channel): String = channel.epgId?.takeIf { it.isNotEmpty() } ?: channel.number?.toString() ?: channel.id.toString()

    fun forChannel(channel: Channel): List<Programme> {
        programmes[key(channel)]?.let { return it }
        if (!LiveMix.isOther(channel.id)) programmes[channel.number?.toString() ?: ""]?.let { return it }
        return fallbackState(channel.id).value?.second ?: emptyList()
    }

    fun now(channel: Channel): Programme? {
        minute // Redraws whoever shows this when the minute changes.
        return forChannel(channel).firstOrNull { it.isLive }
    }
    fun next(channel: Channel): Programme? {
        minute
        val t = System.currentTimeMillis()
        return forChannel(channel).filter { it.start > t }.minByOrNull { it.start }
    }

    /** Airings that aren't over whose title has [text]: the first one of each title on each channel, by time. */
    suspend fun search(text: String, channels: List<Channel>, limit: Int): List<Airing> {
        val all = programmes
        val now = System.currentTimeMillis()
        return withContext(Dispatchers.Default) {
            val found = ArrayList<Airing>()
            for (ch in channels) {
                val list = all[key(ch)] ?: (if (LiveMix.isOther(ch.id)) null else all[ch.number?.toString() ?: ""]) ?: continue
                val titles = HashSet<String>()
                for (p in list) if (p.end > now && p.title.contains(text, ignoreCase = true) && titles.add(p.title)) found += Airing(ch, p)
            }
            found.sortedBy { it.programme.start }.take(limit)
        }
    }

    /** Per-channel API fallback for channels the XMLTV export doesn't cover. */
    suspend fun ensure(channel: Channel) {
        if (programmes.containsKey(key(channel))) return
        val cached = fallbackState(channel.id).value
        if (cached != null && System.currentTimeMillis() - cached.first < 10 * 60_000) return
        val source = DispatcharrRepo.liveSource(channel.id) ?: return
        val active = DispatcharrRepo.active?.id
        val list = runCatching { withContext(Dispatchers.IO) { source.client.channelGuide(source.id) } }.getOrDefault(emptyList())
        if (DispatcharrRepo.active?.id != active) return
        fallbackState(channel.id).value = System.currentTimeMillis() to list
    }

    fun refreshIfStale() {
        if (System.currentTimeMillis() - updatedAt > STALE_MS || own.isEmpty()) refresh()
    }

    /** The sync server has a new guide for this playlist. */
    internal fun changedOnServer(server: String) {
        if (DispatcharrRepo.active?.id == server) {
            if (refreshJob?.isActive == true) outdated = true else refresh()
        } else {
            Store.prefs.edit().remove(updatedKey(server)).apply() // downloaded when it's switched to
            LiveMix.refresh(only = server)
        }
    }

    fun refresh() {
        if (refreshJob?.isActive == true) return
        val client = DispatcharrRepo.client ?: return
        refreshJob = scope.launch {
            refreshing = true
            lastError = null
            try {
                val prevDays = DispatcharrRepo.channels.maxOfOrNull { it.archiveDays }?.coerceIn(0, 7) ?: 1
                val url = client.xmltvUrl(Settings.values.guideDays, maxOf(1, prevDays))
                val file = Store.cacheFile("guide-${client.server.id}.xml")
                Http.download(url, file)
                val parsed = withContext(Dispatchers.Default) { parse(file, prevDays) }
                file.delete()
                if (parsed.isNotEmpty() && DispatcharrRepo.active?.id == client.server.id) {
                    applyProgrammes(parsed)
                    updatedAt = System.currentTimeMillis()
                    Store.prefs.edit().putLong(updatedKey(client.server.id), updatedAt).apply()
                    withContext(Dispatchers.IO) { Store.saveLarge(serializer, parsed, cacheName(client.server.id)) }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                lastError = e.message ?: "Couldn't download the guide"
            } finally {
                // A job cancelled by a server switch must not end the new server's spinner.
                if (refreshJob == null || refreshJob === coroutineContext[Job]) refreshing = false
            }
            if (outdated) {
                outdated = false
                refreshJob = null
                refresh()
            }
        }
    }

    private fun parse(file: File, prevDays: Int): Map<String, List<Programme>> {
        val from = System.currentTimeMillis() - maxOf(1, prevDays) * 86_400_000L
        val result = HashMap<String, MutableList<Programme>>()
        file.inputStream().buffered().use { input ->
            val parser = Xml.newPullParser()
            parser.setFeature(XmlPullParser.FEATURE_PROCESS_NAMESPACES, false)
            parser.setInput(input, null)
            var channel: String? = null
            var start = 0L
            var stop = 0L
            var title = ""
            var desc: String? = null
            var sub: String? = null
            val cats = mutableListOf<String>()
            var event = parser.eventType
            while (event != XmlPullParser.END_DOCUMENT) {
                when (event) {
                    XmlPullParser.START_TAG -> when (parser.name) {
                        "programme" -> {
                            channel = parser.getAttributeValue(null, "channel")
                            start = parseDate(parser.getAttributeValue(null, "start"))
                            stop = parseDate(parser.getAttributeValue(null, "stop")).takeIf { it > start } ?: 0L
                            title = ""; desc = null; sub = null; cats.clear()
                        }
                        "title" -> if (channel != null && title.isEmpty()) title = parser.nextText().trim()
                        "desc" -> if (channel != null && desc == null) desc = parser.nextText().trim().ifEmpty { null }
                        "sub-title" -> if (channel != null && sub == null) sub = parser.nextText().trim().ifEmpty { null }
                        "category" -> if (channel != null && cats.size < 6) parser.nextText().trim().takeIf { it.isNotEmpty() }?.let { cats.add(it) }
                    }
                    XmlPullParser.END_TAG -> if (parser.name == "programme") {
                        val ch = channel
                        if (ch != null && start > 0 && (if (stop == 0L) start + 1800_000 else stop) > from) {
                            result.getOrPut(ch) { mutableListOf() }.add(Programme(start, stop, title, desc, sub, cats.toList()))
                        }
                        channel = null
                    }
                }
                event = parser.next()
            }
        }
        return result.mapValues { (_, list) -> GuideTidy.tidy(list) }
    }

    /** XMLTV dates: "20261014120000 +0000". */
    private fun parseDate(s: String?): Long {
        if (s == null || s.length < 12) return 0
        return try {
            val cal = Calendar.getInstance(TimeZone.getTimeZone("UTC"))
            cal.clear()
            cal.set(s.substring(0, 4).toInt(), s.substring(4, 6).toInt() - 1, s.substring(6, 8).toInt(),
                s.substring(8, 10).toInt(), s.substring(10, 12).toInt(), if (s.length >= 14) s.substring(12, 14).toIntOrNull() ?: 0 else 0)
            var ms = cal.timeInMillis
            val tz = s.substring(minOf(14, s.length)).trim()
            if (tz.length >= 5 && (tz[0] == '+' || tz[0] == '-')) {
                val sign = if (tz[0] == '-') -1 else 1
                val h = tz.substring(1, 3).toInt()
                val m = tz.substring(3, 5).toInt()
                ms -= sign * (h * 3600_000L + m * 60_000L)
            }
            ms
        } catch (_: Exception) {
            0
        }
    }

    // MARK: Sports

    private val sportsWords = Regex(
        """(?i)\b(sports?|ppv|events?|nba|nfl|nhl|mlb|ufc|wwe|f1|formula|golf|tennis|football|soccer|cricket|rugby|boxing|motogp|dazn|espn|bein|eurosport|laliga|serie a|bundesliga|premier league|champions league)\b""")
    private val matchWords = Regex("""(?i)(\bvs?\.?\s|\s@\s|\blive:|\bgrand prix\b|\bfinal\b|\bmatch\b|\bround \d+)""")

    fun isSportsChannel(channel: Channel): Boolean =
        sportsWords.containsMatchIn(channel.name) || sportsWords.containsMatchIn(DispatcharrRepo.categoryName(channel.categoryId))

    fun isEvent(p: Programme): Boolean =
        matchWords.containsMatchIn(p.title) || p.categories.any { sportsWords.containsMatchIn(it) }

    /** Sports channels showing something that looks like a match or event right now. */
    fun liveSports(): List<Pair<Channel, Programme>> {
        // Home asks on every recomposition: matching every channel's titles is only worth doing when the
        // guide or lineup changed, or two minutes passed. (Reading both keeps Compose subscribed.)
        val guide = programmes
        val lineup = DispatcharrRepo.channels
        val t = System.currentTimeMillis()
        sportsCache?.let { if (it.guide === guide && it.lineup === lineup && t - it.at < 120_000) return it.entries }
        val entries = lineup.mapNotNull { ch ->
            val now = now(ch) ?: return@mapNotNull null
            val event = isEvent(now)
            if (event || (isSportsChannel(ch) && now.title.isNotBlank())) Triple(ch, now, event) else null
        }.sortedByDescending { it.third }.take(40).map { it.first to it.second }
        sportsCache = SportsCache(guide, lineup, t, entries)
        return entries
    }

    private class SportsCache(
        val guide: Map<String, List<Programme>>,
        val lineup: List<Channel>,
        val at: Long,
        val entries: List<Pair<Channel, Programme>>,
    )

    private var sportsCache: SportsCache? = null
}

class Airing(val channel: Channel, val programme: Programme)
