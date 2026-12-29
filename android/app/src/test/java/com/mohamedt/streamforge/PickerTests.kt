package com.mohamedt.streamforge

import com.mohamedt.streamforge.core.MediaItem
import com.mohamedt.streamforge.core.MediaType
import com.mohamedt.streamforge.core.Origin
import com.mohamedt.streamforge.library.PickFrom
import com.mohamedt.streamforge.library.PickKind
import com.mohamedt.streamforge.library.PickMood
import com.mohamedt.streamforge.library.PickTime
import com.mohamedt.streamforge.library.PickWish
import com.mohamedt.streamforge.library.Picker
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.random.Random

class PickerTests {
    private fun item(id: String, type: MediaType = MediaType.MOVIE, genre: String = "Drama", minutes: Int? = null, tmdb: Int? = null, rating: Double? = 7.0) =
        MediaItem(id, type, "Title $id", 2020, genres = listOf(genre), tmdbId = tmdb, rating = rating, runtimeMinutes = minutes, origin = Origin("tmdb"))

    @Test fun wishesAreKept() {
        val pool = mapOf(PickFrom.POPULAR to listOf(item("a"), item("b", genre = "Dark Comedy", minutes = 95), item("c", MediaType.SERIES, "Comedy"), item("d", genre = "Comedy", minutes = 150)))
        val wish = PickWish(PickKind.MOVIE, PickMood.FUNNY, PickTime.EVENING)
        repeat(30) { assertEquals("b", Picker.choose(pool, wish, emptyMap(), emptySet(), Random(it))?.item?.id) }
        assertNull(Picker.choose(pool, wish.copy(mood = PickMood.SCARY), emptyMap(), emptySet()))
    }

    @Test fun seenTitlesStayAwayWhateverTheirSource() {
        val seen = Picker.keys(item("server-1", tmdb = 5))
        val pool = mapOf(PickFrom.POPULAR to listOf(item("tmdb:movie:5", tmdb = 5), item("other", tmdb = 6)))
        repeat(30) { assertEquals("other", Picker.choose(pool, PickWish(), emptyMap(), seen, Random(it))?.item?.id) }
        assertFalse(Picker.keys(item("x", MediaType.SERIES, tmdb = 5)).any { it in seen })
    }

    @Test fun tasteAndListRaiseTheChance() {
        val taste = Picker.taste(List(5) { item("w$it", genre = "Horror") })
        assertEquals(1.0, taste.getValue("horror"), 0.0)
        val pool = mapOf(PickFrom.POPULAR to listOf(item("a"), item("b", genre = "Horror")))
        val hits = (0 until 400).count { Picker.choose(pool, PickWish(), taste, emptySet(), Random(it))?.item?.id == "b" }
        assertTrue("$hits", hits in 250..350)
        assertTrue(Picker.taste(listOf(item("one"))).isEmpty())
    }
}
