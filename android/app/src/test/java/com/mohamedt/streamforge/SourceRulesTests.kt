package com.mohamedt.streamforge

import com.mohamedt.streamforge.player.*
import com.mohamedt.streamforge.torrent.StartEstimator
import com.mohamedt.streamforge.torrent.TorrentSource
import org.junit.Assert.*
import org.junit.Test

class SourceRulesTests {
    private val gb = 1_073_741_824L
    private fun torrent(hash: String, resolution: Int, size: Long, seeders: Int = 50, addon: String = "Torrentio", title: String = "Film.2020.$resolution", binge: String? = null) =
        PlaybackSource("$addon:$hash", SourceKind.Torrent(TorrentSource(hash, addonName = addon)), title, provider = addon, resolution = resolution, size = size, seeders = seeders, bingeGroup = binge)
    private val uhd = torrent("a", 2160, 60 * gb)
    private val hd = torrent("b", 1080, 8 * gb)
    private val small = torrent("c", 720, 2 * gb)
    private fun first(p: SourcePreferences, last: LastSource? = null, series: LastSource? = null) = SourceRules.rank(listOf(uhd, hd, small), p, last, series).first()

    @Test fun preferencesDecideTheBestMatch() {
        assertEquals(uhd, first(SourcePreferences()))
        assertEquals(hd, first(SourcePreferences(quality = 1080)))
        assertEquals(hd, first(SourcePreferences(maxSizeGb = 10)))
        assertEquals(small, first(SourcePreferences(maxSizeGb = 5)))
        val french = torrent("d", 720, 2 * gb, title = "Film.2020.FRENCH.720p")
        assertEquals(french, SourceRules.rank(listOf(uhd, hd, french), SourcePreferences(language = "fr"), null, null).first())
    }

    @Test fun ownServerIsNotHeldBackForAnUnknownQuality() {
        val server = PlaybackSource("server:x", SourceKind.Direct("http://x"), "Film", provider = "Home", cached = true)
        assertEquals(server, SourceRules.rank(listOf(uhd, hd, server), SourcePreferences(quality = 1080), null, null).first())
    }

    @Test fun lastSourceComesFirst() {
        assertEquals(small, first(SourcePreferences(quality = 2160), last = LastSource("t:c", "Torrentio", 720)))
        assertEquals(hd, first(SourcePreferences(), series = LastSource("t:old", "Torrentio", 1080)))
        val same = torrent("e", 720, gb, binge = "g")
        assertEquals(same, SourceRules.rank(listOf(uhd, same), SourcePreferences(), null, LastSource("t:old", "Other", 480, "g")).first())
    }

    @Test fun sameTorrentFromTwoAddonsIsOneRow() {
        val rows = SourceRules.group(listOf(uhd, hd, torrent("A", 2160, 60 * gb, addon = "Comet")))
        assertEquals(2, rows.size)
        assertEquals(listOf("Torrentio", "Comet"), rows[0].addons)
    }

    @Test fun likelyStallsAreFoldedAwayUnlessNothingElseIsLeft() {
        fun estimate(stall: Boolean) = StartEstimator.Estimate(5.0, 1.0, 2.0, StartEstimator.Estimate.Rating.FAST, stall)
        val rows = SourceRules.group(listOf(uhd, hd, torrent("f", 1080, gb, seeders = 1)))
        val shelf = SourceRules.shelve(rows) { estimate(it == uhd) }
        assertEquals(listOf(hd), shelf.good.map { it.source })
        assertEquals(2, shelf.weak.size)
        assertEquals(listOf(uhd, hd), SourceRules.shelve(rows, setOf(uhd.signature)) { estimate(it == uhd) }.good.map { it.source })
        assertEquals(3, SourceRules.shelve(rows) { estimate(true) }.good.size)
    }

    @Test fun releaseNamesAreReadIntoWords() {
        val s = torrent("g", 2160, gb, title = "The.French.Dispatch.2021.2160p.BluRay.REMUX.TrueHD.7.1.x265.ITA.ENG").copy(tags = listOf("REMUX", "HEVC", "Atmos"))
        assertEquals(listOf("it", "en"), s.languages)
        assertEquals("TrueHD Atmos 7.1", s.soundLabel)
        assertEquals("Blu-ray REMUX", s.originLabel)
        assertEquals("HEVC", s.codecLabel)
        assertTrue(hd.speaks("en")); assertFalse(hd.speaks("fr"))
    }
}
