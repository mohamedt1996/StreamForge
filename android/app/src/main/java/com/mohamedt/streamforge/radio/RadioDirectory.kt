package com.mohamedt.streamforge.radio

import com.mohamedt.streamforge.core.Http
import com.mohamedt.streamforge.core.Store
import com.mohamedt.streamforge.core.arr
import com.mohamedt.streamforge.core.buildUrl
import com.mohamedt.streamforge.core.int
import com.mohamedt.streamforge.core.obj
import com.mohamedt.streamforge.core.str
import com.mohamedt.streamforge.core.tr
import java.io.IOException
import java.util.Locale
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject

/** What to look for in the directory. Empty: the stations most people listen to. */
data class RadioQuery(val name: String = "", val country: String? = null, val language: String? = null, val genre: String? = null) {
    /** For the directory's station search. */
    fun parameters(offset: Int, limit: Int): Map<String, String?> = mapOf(
        "name" to name.trim().ifEmpty { null }, "countrycode" to country, "language" to language, "languageExact" to language?.let { "true" },
        "tag" to genre, "tagExact" to genre?.let { "true" }, "hidebroken" to "true", "order" to "clickcount", "reverse" to "true",
        "offset" to "$offset", "limit" to "$limit",
    )
}

/** A country, language or genre and how many stations it has. */
data class RadioGroup(val id: String, val name: String, val count: Int)

enum class RadioKind(val path: String, val title: String) { COUNTRIES("countries", "Country"), GENRES("tags", "Genre"), LANGUAGES("languages", "Language") }

/**
 * Radio Browser (radio-browser.info): a free public directory of radio stations, kept by volunteers. Following its
 * notes for apps: its servers come from its own list and share the load, the app says its name, and a station that
 * is played is counted. Nothing about the person is sent. These requests use the device's own DNS, not Control D.
 */
object RadioDirectory {
    const val PAGE = 100
    private const val POOL = "all.api.radio-browser.info"
    private const val SAVED = "radio.servers"
    private val uuid = Regex("[0-9a-fA-F-]{36}")

    /** The one that answered last comes first. */
    @Volatile private var servers: List<String> = emptyList()
    private val finding = Mutex()
    private val groups = HashMap<RadioKind, List<RadioGroup>>()

    suspend fun search(query: RadioQuery, offset: Int = 0): List<RadioStation> = stations(ask("/json/stations/search", query.parameters(offset, PAGE)))

    /** The directory lists some stations several times. */
    fun stations(list: List<JsonObject>): List<RadioStation> = list.mapNotNull { RadioStation.of(it) }.distinctBy { it.address }

    /** Counts the station as played, as the directory asks apps to. */
    suspend fun played(id: String) {
        if (!uuid.matches(id)) return
        try { fetch("/json/url/$id", emptyMap()) } catch (e: CancellationException) { throw e } catch (_: Exception) {}
    }

    /** Where a station is now: what the directory found at its last check, then what was entered for it. */
    suspend fun addresses(id: String): List<String> {
        if (!uuid.matches(id)) return emptyList()
        val found = try { ask("/json/stations/byuuid", mapOf("uuids" to id)).firstOrNull() } catch (e: CancellationException) { throw e } catch (_: Exception) { null }
        return listOf("url_resolved", "url").mapNotNull { found?.str(it) }.filter(RadioStation::playable)
    }

    suspend fun list(kind: RadioKind): List<RadioGroup> {
        groups[kind]?.let { return it }
        val limit = if (kind == RadioKind.COUNTRIES) "300" else "200"
        val found = groups(ask("/json/${kind.path}", mapOf("hidebroken" to "true", "order" to "stationcount", "reverse" to "true", "limit" to limit)), kind)
        if (found.isNotEmpty()) groups[kind] = found
        return found
    }

    fun groups(list: List<JsonObject>, kind: RadioKind, locale: Locale = Locale.getDefault()): List<RadioGroup> = list.mapNotNull { o ->
        val name = o.str("name")
        val count = o.int("stationcount")?.takeIf { it > 0 } ?: return@mapNotNull null
        fun title(s: String) = s.split(" ").joinToString(" ") { w -> w.replaceFirstChar { it.titlecase(locale) } }
        when (kind) {
            RadioKind.COUNTRIES -> {
                val code = o.str("iso_3166_1")?.takeIf { it != "ZZ" } ?: return@mapNotNull null // ZZ: not known
                RadioGroup(code, runCatching { Locale.Builder().setRegion(code).build().getDisplayCountry(locale) }.getOrNull()?.ifEmpty { null } ?: name ?: code, count)
            }
            RadioKind.LANGUAGES -> {
                name ?: return@mapNotNull null
                val shown = o.str("iso_639")?.let { Locale.forLanguageTag(it).getDisplayLanguage(locale).takeIf { n -> n.isNotEmpty() && n != it } }
                RadioGroup(name, title(shown ?: name), count)
            }
            RadioKind.GENRES -> RadioGroup(name ?: return@mapNotNull null, title(name), count)
        }
    }

    // MARK: Servers

    private suspend fun ask(path: String, query: Map<String, String?>): List<JsonObject> = fetch(path, query).arr()?.mapNotNull { it.obj() } ?: throw failure()

    private fun failure() = IOException(tr("The radio directory isn't answering."))

    /** Asks up to three servers until one answers. */
    private suspend fun fetch(path: String, query: Map<String, String?>): JsonElement {
        for (server in known().take(3)) {
            try {
                val answer = Http.json(buildUrl("https://$server", path, query), timeoutSeconds = 12)
                servers = listOf(server) + servers.filter { it != server }
                return answer
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
            }
        }
        // All of them failed: the list may be old.
        servers = emptyList()
        throw failure()
    }

    private suspend fun known(): List<String> = finding.withLock {
        servers.ifEmpty {
            val now = try { names(Http.json("https://$POOL/json/servers", timeoutSeconds = 10)) } catch (e: CancellationException) { throw e } catch (_: Exception) { emptyList() }
            if (now.isNotEmpty()) Store.prefs.edit().putStringSet(SAVED, now.toSet()).apply()
            now.ifEmpty { Store.prefs.getStringSet(SAVED, null)?.toList() ?: listOf(POOL) }.shuffled().also { servers = it }
        }
    }

    /** The servers by name, each once. Only the directory's own. */
    fun names(answer: JsonElement?): List<String> =
        answer.arr().orEmpty().mapNotNull { it.obj()?.str("name") }.filter { it.endsWith(".radio-browser.info") }.distinct().sorted()
}
