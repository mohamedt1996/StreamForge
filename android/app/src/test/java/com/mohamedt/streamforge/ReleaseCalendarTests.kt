package com.mohamedt.streamforge

import com.mohamedt.streamforge.core.Episode
import com.mohamedt.streamforge.core.MediaItem
import com.mohamedt.streamforge.core.MediaType
import com.mohamedt.streamforge.core.Origin
import com.mohamedt.streamforge.library.Release
import com.mohamedt.streamforge.library.ReleaseCalendar
import com.mohamedt.streamforge.library.ReleaseKind
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate

class ReleaseCalendarTests {
    private val film = MediaItem("f", MediaType.MOVIE, "Low Tide", 2027, origin = Origin("tmdb"))
    private val dates = Json.parseToJsonElement("""{"release_date":"2027-01-08","release_dates":{"results":[
        {"iso_3166_1":"US","release_dates":[{"type":4,"release_date":"2027-02-20T00:00:00.000Z"},{"type":3,"release_date":"2027-01-08T00:00:00.000Z"}]},
        {"iso_3166_1":"EG","release_dates":[{"type":3,"release_date":"2027-01-13T00:00:00.000Z"}]}]}}""").jsonObject

    @Test fun filmsUseTheCountrysDateThenTheUs() {
        val eg = ReleaseCalendar.movieReleases(film, dates, "EG")
        assertEquals(listOf("2027-01-13" to ReleaseKind.CINEMA, "2027-02-20" to ReleaseKind.HOME), eg.map { it.date to it.kind })
        assertEquals("2027-01-08", ReleaseCalendar.movieReleases(film, dates, "FR").first().date)
        assertTrue(ReleaseCalendar.movieReleases(film, Json.parseToJsonElement("""{"release_date":""}""").jsonObject, "FR").isEmpty())
    }

    @Test fun onlyDatesAroundTodayInOrder() {
        val today = LocalDate.of(2026, 12, 29)
        fun ep(n: Int, date: String) = Release(film.copy(id = "s", type = MediaType.SERIES), date, ReleaseKind.EPISODE, Episode("e$n", 2, n, "Part $n"))
        val out = ReleaseCalendar.sorted(listOf(ep(4, "2027-01-05"), ep(3, "2026-12-29"), ep(1, "2026-12-15"), ep(2, "2026-12-22"), ep(3, "2026-12-29"), ep(9, "soon"), ep(8, "2028-01-01")), today)
        assertEquals(listOf(2, 3, 4), out.map { it.episode?.episode })
    }
}
