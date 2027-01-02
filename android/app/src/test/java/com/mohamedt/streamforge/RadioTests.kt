package com.mohamedt.streamforge

import com.mohamedt.streamforge.core.obj
import com.mohamedt.streamforge.core.parseJson
import com.mohamedt.streamforge.dispatcharr.Channel
import com.mohamedt.streamforge.radio.RadioDirectory
import com.mohamedt.streamforge.radio.RadioKind
import com.mohamedt.streamforge.radio.RadioList
import com.mohamedt.streamforge.radio.RadioQuery
import com.mohamedt.streamforge.radio.RadioStation
import com.mohamedt.streamforge.sync.SyncMapping
import java.util.Locale
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** The same cases as the Apple tests (Tests/RadioTests.swift). */
class RadioTests {
    private fun json(s: String): JsonObject = parseJson(s).obj()!!
    private val entry = json("""{"stationuuid":"8e63e8b6-4e70-4bc0-9f5d-07e8477a4480","name":" 87.8\tMix  FM ","url":"http://a.example/listen.pls","url_resolved":"https://a.example/live",
        "favicon":"","tags":"pop, hits,,arabic","countrycode":"eg","codec":"MP3","bitrate":128}""")
    private fun entry(vararg more: Pair<String, String>) = JsonObject(entry + more.associate { (k, v) -> k to JsonPrimitive(v) as JsonElement })

    @Test fun readsTheDirectory() {
        val s = RadioStation.of(entry)!!
        assertEquals(RadioStation("8e63e8b6-4e70-4bc0-9f5d-07e8477a4480", "87.8 Mix FM", "https://a.example/live", null, "EG", listOf("pop", "hits", "arabic"), "MP3", 128), s)
        assertEquals("http://a.example/listen.pls", RadioStation.of(entry("url_resolved" to ""))?.address)
        assertNull(RadioStation.of(entry("url_resolved" to "file:///etc/hosts", "url" to "")))
        assertNull("a television channel", RadioStation.of(entry("codec" to "AAC,H.264")))
        assertNull(RadioStation.of(entry("name" to " ")))
        // The same address entered twice is one station.
        assertEquals(2, RadioDirectory.stations(listOf(entry, entry("stationuuid" to "other"), entry("stationuuid" to "third", "url_resolved" to "https://b.example/"))).size)
    }

    @Test fun asksTheDirectory() = assertEquals(
        mapOf("countrycode" to "EG", "tag" to "quran", "tagExact" to "true", "hidebroken" to "true", "order" to "clickcount", "reverse" to "true", "offset" to "100", "limit" to "50"),
        RadioQuery(country = "EG", genre = "quran").parameters(100, 50).filterValues { it != null })

    @Test fun onlyTheDirectorysOwnServers() {
        val answer = parseJson("""[{"name":"de1.api.radio-browser.info"},{"name":"de1.api.radio-browser.info"},{"name":"fi1.api.radio-browser.info"},{"name":"evil.example"}]""")
        assertEquals(listOf("de1.api.radio-browser.info", "fi1.api.radio-browser.info"), RadioDirectory.names(answer))
        assertEquals(emptyList<String>(), RadioDirectory.names(null))
    }

    @Test fun groups() {
        val countries = RadioDirectory.groups(listOf(json("""{"name":"","iso_3166_1":"ZZ","stationcount":9}"""),
            json("""{"name":"The United States Of America","iso_3166_1":"US","stationcount":5}"""), json("""{"name":"Egypt","iso_3166_1":"EG","stationcount":3}""")), RadioKind.COUNTRIES, Locale.US)
        assertEquals(listOf("United States", "Egypt"), countries.map { it.name })
        val languages = RadioDirectory.groups(listOf(json("""{"name":"arabic","iso_639":"ar","stationcount":5}"""), json("""{"name":"american english","iso_639":null,"stationcount":2}""")), RadioKind.LANGUAGES, Locale.US)
        assertEquals(listOf("arabic" to "Arabic", "american english" to "American English"), languages.map { it.id to it.name })
    }

    @Test fun whatIsOn() {
        val nogoum = RadioStation("x", "Nogoum FM", "http://a.example/", country = "EG")
        assertEquals("Amr Diab - Tamally Maak", RadioStation.song("Amr Diab - Tamally Maak", nogoum))
        assertEquals("Fairuz - Nassam", RadioStation.song("Fairuz - Nassam\";StreamUrl=\"http://x", nogoum))
        assertEquals("عمرو دياب - تملي معاك", RadioStation.song("عمرو دياب - تملي معاك", nogoum))
        for (nothing in listOf(null, "", " - ", "nogoum fm", "http://a.example")) assertNull(RadioStation.song(nothing, nogoum))
        val old = String("عمرو دياب - تملي معاك".toByteArray(charset("windows-1256")), charset("windows-1252"))
        assertEquals("عمرو دياب - تملي معاك", RadioStation.song(old, nogoum))
        assertEquals("only where it is spoken", old, RadioStation.song(old, nogoum.copy(country = "FR")))
        assertEquals("إ ا", RadioStation("x", "إذاعة القرآن الكريم", "").initials)
        assertEquals("1S", RadioStation("x", "101 smooth jazz", "").initials)
        // Titles in an old alphabet arrive as nonsense: better none.
        assertNull(RadioStation.song("\u01E1\u03D5\u0451 \u0161\u0254", nogoum))
        assertNull(RadioStation.song("Beyonc\u982D Halo", nogoum.copy(country = "US")))
        assertEquals("Beyoncé - Halo", RadioStation.song("Beyoncé - Halo", nogoum))
        assertEquals("米津玄師 - Lemon", RadioStation.song("米津玄師 - Lemon", nogoum.copy(country = "JP")))
    }

    @Test fun nextAndPreviousGoAround() {
        val (a, b, c) = listOf("a", "b", "c").map { RadioStation(it, it, "http://a.example/$it") }
        val list = listOf(a, b, c)
        assertEquals(a, RadioList.neighbour(c, list, 1))
        assertEquals(c, RadioList.neighbour(a, list, -1))
        assertNull(RadioList.neighbour(a, listOf(a), 1))
        assertEquals("a favorite goes through the favorites", listOf(b, c), RadioList.around(b, list, emptyList(), listOf(b, c)))
        assertEquals(list, RadioList.around(a, list, emptyList(), listOf(b, c)))
        assertEquals("nothing picked from: the favorites follow", listOf(a, b, c), RadioList.around(a, emptyList(), emptyList(), listOf(b, c)))
    }

    @Test fun playlistsRadioKeepsItsChannel() {
        val s = RadioStation.of(Channel(id = 42, name = "Nile FM", icon = "http://a.example/p.png", categoryId = "1", isRadio = true))
        assertEquals(42L, s.channelId)
        assertNull(RadioStation.of(entry)?.channelId)
    }

    @Test fun syncsAStation() {
        val s = RadioStation("8e63e8b6-4e70-4bc0-9f5d-07e8477a4480", "إذاعة", "http://a.example/", "https://a.example/p.png", "EG", listOf("quran"), "MP3", 64, 5)
        assertEquals(s, SyncMapping.station(s.id, SyncMapping.stationJson(s, "default")))
        assertNull(SyncMapping.station("x", json("""{"name":"X","url":"file:///etc/hosts"}""")))
    }
}
