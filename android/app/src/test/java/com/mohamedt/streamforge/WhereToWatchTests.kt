package com.mohamedt.streamforge

import com.mohamedt.streamforge.metadata.StreamingApp
import com.mohamedt.streamforge.metadata.WatchKind
import com.mohamedt.streamforge.metadata.WhereToWatch
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class WhereToWatchTests {
    private val results = Json.parseToJsonElement("""{
        "EG":{"link":"https://www.themoviedb.org/movie/1/watch?locale=EG",
            "buy":[{"provider_id":2,"provider_name":"Apple TV Store","logo_path":"/a.jpg","display_priority":4}],
            "rent":[{"provider_id":2,"provider_name":"Apple TV Store","logo_path":"/a.jpg","display_priority":4}],
            "ads":[{"provider_id":1715,"provider_name":"Shahid VIP","logo_path":"/s.jpg","display_priority":50}],
            "flatrate":[{"provider_id":1715,"provider_name":"Shahid VIP","logo_path":"/s.jpg","display_priority":50},
                {"provider_id":1796,"provider_name":"Netflix Standard with Ads","logo_path":"/m.jpg","display_priority":9},
                {"provider_id":8,"provider_name":"Netflix","logo_path":"/n.jpg","display_priority":0},
                {"provider_id":201,"provider_name":"MUBI Amazon Channel","logo_path":null,"display_priority":60}, {"provider_id":null}]},
        "FR":{"link":"https://example.com/","flatrate":[{"provider_id":9999,"provider_name":"Une chaîne"}]}}""").jsonObject

    @Test fun eachServiceOnceWithEverythingItOffers() {
        val eg = WhereToWatch.listing(results, "EG")
        assertEquals(listOf("Netflix", "Shahid VIP", "MUBI Amazon Channel", "Apple TV Store"), eg.offers.map { it.name })
        assertEquals(listOf(WatchKind.SUBSCRIPTION, WatchKind.ADS), eg.offers[1].kinds)
        assertEquals(listOf(WatchKind.RENT, WatchKind.BUY), eg.offers[3].kinds)
        assertEquals("https://image.tmdb.org/t/p/w92/n.jpg", eg.offers[0].logo)
        assertEquals("https://www.themoviedb.org/movie/1/watch?locale=EG", eg.page)
    }

    @Test fun anotherCountryAnotherList() {
        assertTrue(WhereToWatch.listing(results, "US").offers.isEmpty())
        val fr = WhereToWatch.listing(results, "FR")
        assertEquals(listOf("Une chaîne"), fr.offers.map { it.name })
        assertNull(fr.offers[0].app)
        // Only TMDB's own page is opened.
        assertNull(fr.page)
    }

    @Test fun theCountryOfTheClockComesFirst() {
        assertEquals("EG", WhereToWatch.guess("EG", "US"))
        assertEquals("FR", WhereToWatch.guess("001", "FR"))
        assertEquals("US", WhereToWatch.guess(null, ""))
        assertEquals(139, WhereToWatch.countries.size)
        assertTrue(WhereToWatch.countries.all { it.length == 2 })
    }

    @Test fun linksHoldTheTitle() {
        fun link(id: Int, title: String = "Kira & El Gin", language: String = "fr") = StreamingApp.of(id, "")!!.link(title, "EG", language)
        assertEquals("https://www.netflix.com/search?q=Kira%20%26%20El%20Gin", link(8))
        assertEquals("https://www.netflix.com/search?q=%D9%83%D9%8A%D8%B1%D8%A9", link(8, "كيرة"))
        assertEquals("https://tv.apple.com/eg/search?term=Dune", link(2, "Dune"))
        assertEquals("https://shahid.mbc.net/en", link(1715))
        assertEquals("https://shahid.mbc.net/ar", link(1715, language = "ar"))
        assertEquals("prime", StreamingApp.of(201, "MUBI Amazon Channel")?.key)
        assertEquals("appletv", StreamingApp.of(202, "MUBI Apple TV Channel")?.key)
        // A service has its ids for itself.
        assertEquals(StreamingApp.all.sumOf { it.ids.size }, StreamingApp.all.flatMap { it.ids }.toSet().size)
    }
}
