package com.mohamedt.streamforge.library

import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.mohamedt.streamforge.core.Http
import com.mohamedt.streamforge.core.MediaItem
import com.mohamedt.streamforge.core.MediaType
import com.mohamedt.streamforge.core.enc
import com.mohamedt.streamforge.core.obj
import com.mohamedt.streamforge.core.objects
import com.mohamedt.streamforge.core.str
import com.mohamedt.streamforge.core.tr
import com.mohamedt.streamforge.dispatcharr.normalizedTitle
import com.mohamedt.streamforge.metadata.Tmdb
import com.mohamedt.streamforge.metadata.Trakt
import java.io.ByteArrayInputStream
import java.util.zip.ZipInputStream
import kotlin.math.abs
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** One title of a list from elsewhere. [added] is an ISO date, when the list has one. */
data class ListEntry(val title: String, val year: Int?, val imdb: String? = null, val tmdb: Int? = null, val series: Boolean = false, val added: String? = null)

enum class ListTarget { WATCHLIST, WATCHED, SKIP }

/** A list that can be brought in. [count] is null until it is known; [load] gets the titles. */
data class FoundList(val id: String, val name: String, val source: String, val count: Int?, val target: ListTarget, val load: suspend () -> List<ListEntry>)

/** Reads the files Letterboxd and IMDb hand out: a ZIP with several CSV files, or one CSV. */
object ListFiles {
    private const val MAX = 20_000_000

    fun read(fileName: String, bytes: ByteArray): List<FoundList> {
        val zipped = bytes.size > 3 && bytes[0] == 'P'.code.toByte() && bytes[1] == 'K'.code.toByte()
        if (!zipped) return listOfNotNull(list(fileName, text(bytes)))
        val out = ArrayList<FoundList>()
        ZipInputStream(ByteArrayInputStream(bytes)).use { zip ->
            var left = MAX
            while (left > 0) {
                val e = zip.nextEntry ?: break
                if (e.isDirectory || !wanted(e.name)) continue
                val data = readUpTo(zip, left)
                left -= data.size
                list(e.name, text(data))?.let { out += it }
            }
        }
        return out.sortedBy { it.target }
    }

    private fun readUpTo(input: java.io.InputStream, max: Int): ByteArray {
        val out = java.io.ByteArrayOutputStream()
        val buffer = ByteArray(16_384)
        while (out.size() < max) {
            val n = input.read(buffer)
            if (n < 0) break
            out.write(buffer, 0, n)
        }
        return out.toByteArray()
    }

    /** Letterboxd's export also has ratings, a diary and reviews, all of films that are in watched.csv anyway. */
    internal fun wanted(path: String): Boolean {
        val p = path.lowercase()
        if (!p.endsWith(".csv") || "__macosx" in p || "deleted/" in p || "orphaned/" in p) return false
        return p == "watchlist.csv" || p == "watched.csv" || p.startsWith("lists/") || p.endsWith("/watchlist.csv") || p.endsWith("/watched.csv") || "/lists/" in p
    }

    private fun text(bytes: ByteArray): String {
        val utf = bytes.toString(Charsets.UTF_8)
        return (if ('\uFFFD' in utf) bytes.toString(Charsets.ISO_8859_1) else utf).removePrefix("\uFEFF")
    }

    fun list(path: String, text: String): FoundList? {
        val rows = csv(text)
        // Letterboxd's lists begin with a few lines about the list itself.
        val top = rows.indexOfFirst { r -> r.map(::plain).let { h -> ("year" in h || "const" in h) && ("name" in h || "title" in h || "const" in h) } }
        if (top < 0) return null
        val head = rows[top].map(::plain)
        fun col(vararg names: String) = names.firstNotNullOfOrNull { n -> head.indexOf(n).takeIf { it >= 0 } }
        val title = col("name", "title")
        val year = col("year")
        val const = col("const", "imdbid")
        val type = col("titletype", "type")
        val date = col("dateadded", "created", "daterated", "watcheddate", "date")
        val tmdb = col("tmdbid")
        val entries = rows.drop(top + 1).mapNotNull { r ->
            fun at(i: Int?) = i?.let { r.getOrNull(it) }?.trim()?.takeIf { it.isNotEmpty() }
            val kind = at(type)?.let(::plain).orEmpty()
            if (kind == "tvepisode" || kind.endsWith("game") || kind.startsWith("podcast") || kind == "musicvideo") return@mapNotNull null
            val imdb = at(const)?.takeIf { it.startsWith("tt") }
            val name = at(title) ?: return@mapNotNull null
            ListEntry(name, at(year)?.take(4)?.toIntOrNull(), imdb, at(tmdb)?.toIntOrNull(), kind.endsWith("series") || kind == "show" || kind == "tv", at(date))
        }
        if (entries.isEmpty()) return null
        val file = path.substringAfterLast('/').removeSuffix(".csv")
        val lower = file.lowercase()
        val rated = "yourrating" in head && "position" !in head
        val own = rows.take(top).zipWithNext().firstOrNull { (h, _) -> "name" in h.map(::plain) }?.let { (h, r) -> r.getOrNull(h.map(::plain).indexOf("name")) }?.takeIf { it.isNotBlank() }
        val (name, target) = when {
            own != null -> own to ListTarget.SKIP
            "watchlist" in lower -> "Watchlist" to ListTarget.WATCHLIST
            rated || lower == "watched" || lower == "ratings" || lower == "diary" -> "Watched" to ListTarget.WATCHED
            else -> file to ListTarget.WATCHLIST
        }
        val source = if (const != null && "titletype" in head) "IMDb" else if ("letterboxduri" in head || own != null) "Letterboxd" else "CSV"
        return FoundList("$source/$path", name, source, entries.size, target) { entries }
    }

    private fun plain(s: String) = s.lowercase().filter { it.isLetterOrDigit() }

    /** CSV with quoted fields, which may hold commas, quotes and line breaks. */
    internal fun csv(text: String): List<List<String>> {
        val rows = ArrayList<List<String>>()
        var row = ArrayList<String>()
        val field = StringBuilder()
        var quoted = false
        var i = 0
        fun endRow() {
            row.add(field.toString()); field.clear()
            if (row.size > 1 || row[0].isNotEmpty()) rows += row
            row = ArrayList()
        }
        while (i < text.length) {
            val c = text[i]
            when {
                quoted -> if (c != '"') field.append(c) else if (text.getOrNull(i + 1) == '"') { field.append('"'); i++ } else quoted = false
                c == '"' -> quoted = true
                c == ',' -> { row.add(field.toString()); field.clear() }
                c == '\n' -> endRow()
                c != '\r' -> field.append(c)
            }
            i++
        }
        if (field.isNotEmpty() || row.isNotEmpty()) endRow()
        return rows
    }
}

/** Brings lists from Letterboxd, IMDb and Trakt into the watchlist, or marks their films as watched. */
object ListImport {
    data class Result(val added: Int, val known: Int, val missing: List<ListEntry>)

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    val lists = mutableStateListOf<FoundList>()
    var message by mutableStateOf<String?>(null); private set
    var loading by mutableStateOf(false); private set
    var running by mutableStateOf(false); private set
    var done by mutableStateOf(0); private set
    var total by mutableStateOf(0); private set
    var result by mutableStateOf<Result?>(null); private set
    private var job: Job? = null

    fun target(list: FoundList, target: ListTarget) {
        val i = lists.indexOfFirst { it.id == list.id }
        if (i >= 0) lists[i] = lists[i].copy(target = target)
    }

    private fun add(found: List<FoundList>) {
        result = null
        found.forEach { f -> lists.removeAll { it.id == f.id }; lists += f }
    }

    fun open(context: Context, files: List<Uri>) {
        scope.launch {
            loading = true
            message = null
            var unread = 0
            for (uri in files) {
                val found = withContext(Dispatchers.IO) {
                    runCatching {
                        val name = context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)
                            ?.use { c -> if (c.moveToFirst()) c.getString(0) else null } ?: "list.csv"
                        val bytes = context.contentResolver.openInputStream(uri)!!.use { it.readBytes() }
                        ListFiles.read(name, bytes)
                    }.getOrDefault(emptyList())
                }
                if (found.isEmpty()) unread++ else add(found)
            }
            if (unread > 0) message = tr("No list found in that file. Choose the ZIP from Letterboxd or a CSV from IMDb.")
            loading = false
        }
    }

    fun openTrakt() {
        scope.launch {
            loading = true
            message = null
            val found = runCatching { Trakt.lists() }.getOrNull()
            if (found == null) message = tr("Trakt didn't answer. Try again in a minute.") else add(found)
            loading = false
        }
    }

    fun start() {
        if (running) return
        running = true
        result = null
        message = null
        done = 0
        total = 0
        job = scope.launch {
            try { result = run(lists.toList()) } finally { running = false }
            lists.clear()
        }
    }

    fun stop() { job?.cancel() }

    private suspend fun run(chosen: List<FoundList>): Result {
        // Watched marks are for films only: a series is watched episode by episode.
        val work = chosen.filter { it.target != ListTarget.SKIP }.mapNotNull { l ->
            val entries = try { l.load() } catch (e: CancellationException) { throw e } catch (e: Exception) {
                message = tr("%s couldn't be read.", l.name); return@mapNotNull null
            }
            l.target to order(if (l.target == ListTarget.WATCHED) entries.filter { !it.series } else entries)
        }
        total = work.sumOf { it.second.size }
        var added = 0
        var known = 0
        val missing = ArrayList<ListEntry>()
        for ((target, entries) in work) {
            val have = (if (target == ListTarget.WATCHED) Library.watchedItems else Library.favorites).flatMapTo(HashSet()) { keys(it) }
            for (part in entries.chunked(8)) {
                val items = coroutineScope { part.map { e -> async { if (keys(e).any { it in have }) null to true else find(e) to false } }.awaitAll() }
                val fresh = ArrayList<MediaItem>()
                items.forEachIndexed { i, (item, there) ->
                    when {
                        there -> known++
                        item == null -> missing += part[i]
                        keys(item).any { it in have } -> known++
                        else -> { fresh += item; have += keys(item) }
                    }
                }
                // The newest is last in the part, and first in the watchlist.
                if (fresh.isNotEmpty()) Library.addTitles(fresh.reversed(), watched = target == ListTarget.WATCHED)
                added += fresh.size
                done += part.size
            }
        }
        return Result(added, known, missing)
    }

    /** Oldest first. Without dates the first of the list counts as the newest, so it ends up on top. */
    internal fun order(entries: List<ListEntry>): List<ListEntry> =
        if (entries.all { it.added != null }) entries.sortedBy { it.added } else entries.reversed()

    private fun titleKey(title: String, year: Int?, series: Boolean) = year?.let { "${normalizedTitle(title)}|$it|$series" }?.takeIf { !it.startsWith("|") }
    private fun keys(e: ListEntry) = listOfNotNull(e.imdb, e.tmdb?.let { "tmdb$it${e.series}" }, titleKey(e.title, e.year, e.series))
    private fun keys(m: MediaItem): List<String> {
        val series = m.type == MediaType.SERIES
        return listOfNotNull(m.id, m.imdbId, m.tmdbId?.let { "tmdb$it$series" }, titleKey(m.title, m.year, series))
    }

    private suspend fun find(e: ListEntry): MediaItem? {
        val type = if (e.series) MediaType.SERIES else MediaType.MOVIE
        Trakt.mediaItem(type, e.title, e.year, e.imdb, e.tmdb)?.let { return it }
        val kind = type.stremio
        val metas = try {
            Http.json("https://v3-cinemeta.strem.io/catalog/$kind/top/search=${enc(e.title)}.json").obj()?.objects("metas").orEmpty()
        } catch (x: CancellationException) { throw x } catch (_: Exception) { emptyList() }
        best(e, metas) { m -> m.str("name") to (m.str("releaseInfo") ?: m.str("year"))?.take(4)?.toIntOrNull() }?.let { m ->
            (m.str("imdb_id") ?: m.str("id"))?.takeIf { it.startsWith("tt") }?.let { id -> return Trakt.mediaItem(type, m.str("name") ?: e.title, e.year, id, null) }
        }
        if (!Tmdb.configured) return null
        val results = try { Tmdb.search(e.title) } catch (x: CancellationException) { throw x } catch (_: Exception) { emptyList() }
        return best(e, results.filter { it.type == type }) { it.title to it.year }
    }

    /** The same title, at most a year apart: release years differ between countries. A wrong film is worse than a missing one. */
    internal fun <T> best(e: ListEntry, candidates: List<T>, of: (T) -> Pair<String?, Int?>): T? {
        val wanted = normalizedTitle(e.title)
        fun apart(c: T): Int { val y = of(c).second; return if (y == null || e.year == null) 1 else abs(y - e.year) }
        val same = candidates.filter { c -> of(c).first?.let(::normalizedTitle) == wanted && apart(c) <= 1 }.minByOrNull(::apart)
        if (same != null || wanted.length < 4) return same
        return candidates.firstOrNull { c ->
            val name = of(c).first?.let(::normalizedTitle).orEmpty()
            e.year != null && apart(c) == 0 && name.length >= 4 && (name.startsWith(wanted) || wanted.startsWith(name))
        }
    }
}
