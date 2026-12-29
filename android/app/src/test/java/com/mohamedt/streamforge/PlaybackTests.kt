package com.mohamedt.streamforge

import com.mohamedt.streamforge.core.TitleCleaner
import com.mohamedt.streamforge.core.Updates
import com.mohamedt.streamforge.core.buildUrl
import com.mohamedt.streamforge.core.normalizedBase
import com.mohamedt.streamforge.dispatcharr.normalizedTitle
import com.mohamedt.streamforge.player.FrameRate
import com.mohamedt.streamforge.player.StreamText
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PlaybackTests {
    @Test fun streamTextReadsQualitySizeAndSeeds() {
        val p = StreamText.parse("Movie 2160p HDR10+ REMUX [RD+] 1,5 GiB seeders: 42")
        assertEquals(2160, p.resolution)
        assertEquals(1_610_612_736L, p.size)
        assertEquals(42, p.seeders)
        assertTrue(p.cached)
        assertTrue("HDR10+" in p.tags)
    }

    @Test fun titlesMatchAcrossAccentsAndPunctuation() {
        assertEquals(normalizedTitle("Amelie"), normalizedTitle("Amélie"))
        assertEquals(normalizedTitle("Spiderman"), normalizedTitle("Spider-Man"))
        assertEquals("Dune" to 2021, TitleCleaner.clean("EN | Dune (2021) 4K"))
    }

    @Test fun serverAddresses() {
        assertEquals("http://192.168.1.10:9191", normalizedBase(" 192.168.1.10:9191/ "))
        assertNull(normalizedBase("  "))
        assertEquals("http://a/xmltv.php?password=p%26w", buildUrl("http://a/", "xmltv.php", mapOf("password" to "p&w", "days" to null)))
    }

    @Test fun refreshRateFollowsTheFilm() {
        val tv = listOf(23.976f, 24f, 25f, 29.97f, 30f, 50f, 59.94f, 60f)
        assertEquals(23.976f, FrameRate.best(23.976, tv))
        assertEquals(24f, FrameRate.best(24.0, tv))
        assertEquals(50f, FrameRate.best(25.0, tv))
        assertEquals(59.94f, FrameRate.best(29.97, tv))
        assertNull(FrameRate.best(23.976, listOf(60f)))
        assertNull(FrameRate.best(0.0, tv))
    }

    @Test fun releaseTags() {
        assertEquals(57, Updates.buildOf("v0.1.57"))
        assertNull(Updates.buildOf("nightly"))
        val files = setOf("StreamForge-tv-armeabi-v7a.apk", "StreamForge-tv-universal.apk", "StreamForge-mobile-arm64-v8a.apk")
        assertEquals("StreamForge-tv-armeabi-v7a.apk", Updates.assetName(true, listOf("armeabi-v7a", "armeabi"), files))
        assertEquals("StreamForge-tv-universal.apk", Updates.assetName(true, listOf("arm64-v8a"), files))
        assertNull(Updates.assetName(false, listOf("x86"), files))
    }
}

class KidsFilterTests {
    private fun item(genres: List<String>, kind: String = "tmdb") =
        com.mohamedt.streamforge.core.MediaItem("x", com.mohamedt.streamforge.core.MediaType.MOVIE, "x", genres = genres,
            origin = com.mohamedt.streamforge.core.Origin(kind))

    @Test fun kidsSeeFamilyTitlesOnly() {
        assertTrue(com.mohamedt.streamforge.library.KidsFilter.allows(item(listOf("Adventure", "Animation"))))
        assertEquals(false, com.mohamedt.streamforge.library.KidsFilter.allows(item(listOf("Horror"))))
        assertEquals(false, com.mohamedt.streamforge.library.KidsFilter.allows(item(emptyList())))
        // Titles from the server are filtered when the library is built.
        assertTrue(com.mohamedt.streamforge.library.KidsFilter.allows(item(emptyList(), "xc-movie")))
        assertTrue(com.mohamedt.streamforge.library.KidsFilter.category("UK | Kids"))
        assertEquals(false, com.mohamedt.streamforge.library.KidsFilter.category("UK | Movies"))
    }
}

class I18nTests {
    @Test fun placeholdersAreFilledInOrder() {
        assertEquals("Next · 20:00 News", com.mohamedt.streamforge.core.I18n.fill("Next · %s %s", arrayOf("20:00", "News")))
        assertEquals("Buffering 40%", com.mohamedt.streamforge.core.I18n.fill("Buffering %s%", arrayOf(40)))
        // A title that itself looks like a placeholder is left alone.
        assertEquals("Remove %s", com.mohamedt.streamforge.core.I18n.fill("Remove %s", arrayOf("%s")))
    }

    @Test fun everyLanguageHasTheSameTexts() {
        val files = java.io.File("src/main/assets/i18n").listFiles().orEmpty()
        assertTrue(files.size >= 3)
        val keys = files.map { f -> kotlinx.serialization.json.Json.parseToJsonElement(f.readText()).let { it as kotlinx.serialization.json.JsonObject }.keys }
        assertTrue(keys.all { it == keys.first() })
    }
}
