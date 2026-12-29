package com.mohamedt.streamforge

import com.mohamedt.streamforge.player.*
import com.mohamedt.streamforge.torrent.TorrentSource
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class SourceLabelTests {
    private fun source(provider: String, detail: String? = null, addon: String? = null, tags: List<String> = emptyList()) = PlaybackSource("1",
        if (addon == null) SourceKind.Direct("http://x") else SourceKind.Torrent(TorrentSource("a".repeat(40), addonName = addon)), "Film.2160p", detail, provider, tags = tags)

    @Test fun addonNameLosesItsQuality() {
        assertEquals("Torrentio", source("Torrentio 4k DV | HDR10+").addonLabel)
        assertEquals("Comet", source("[RD⚡] Comet 1080p").addonLabel)
        assertEquals("Home server", source("Home server").addonLabel)
        assertEquals("4K", source("4K").addonLabel)
        assertEquals("Torrentio", source("Torrentio 720p", addon = "Torrentio").addonLabel)
    }

    @Test fun siteAndLanguagesComeFromTheDetails() {
        val s = source("Torrentio", "👤 312 💾 18.4 GB ⚙️ TorrentGalaxy · Multi Audio / 🇬🇧 / 🇫🇷")
        assertEquals("TorrentGalaxy", s.siteLabel)
        assertEquals(listOf("🇬🇧", "🇫🇷"), s.flags)
        assertNull(source("Comet", "👤 3 💾 1 GB").siteLabel)
        assertNull(source("Home server", "From your server").siteLabel)
    }

    @Test fun pictureFormatIsShownOnce() {
        val s = source("x", tags = listOf("DV", "HDR", "HEVC", "CAM"))
        assertEquals("DV", s.pictureLabel)
        assertEquals(listOf("HEVC"), s.extraTags)
    }
}
