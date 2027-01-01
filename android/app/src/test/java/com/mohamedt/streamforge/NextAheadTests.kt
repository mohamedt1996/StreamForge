package com.mohamedt.streamforge

import com.mohamedt.streamforge.player.*
import com.mohamedt.streamforge.torrent.TorrentSource
import org.junit.Assert.*
import org.junit.Test

class NextAheadTests {
    private fun web(id: String, provider: String, resolution: Int, group: String? = null, url: String = "http://x/a.mkv") =
        PlaybackSource(id, SourceKind.Direct(url), id, provider = provider, resolution = resolution, bingeGroup = group)
    private fun torrent(id: String) = PlaybackSource(id, SourceKind.Torrent(TorrentSource(id)), id, provider = "Torrentio", resolution = 1080)

    @Test fun looksWhenTheEndIsNear() {
        assertFalse(AheadRules.isDue(0, 0, null))
        assertFalse(AheadRules.isDue(1_200_000, 2_400_000, null))
        assertTrue(AheadRules.isDue(2_230_000, 2_400_000, null))
        assertFalse(AheadRules.isDue(1_900_000, 2_400_000, 2_000_000))
        assertTrue(AheadRules.isDue(1_941_000, 2_400_000, 2_000_000))
    }

    @Test fun loadsLittleOnMobileDataAndNothingWithDataSaver() {
        assertEquals(64, AheadRules.megabytes(150, lowEnd = false, costly = false, saving = false))
        assertEquals(24, AheadRules.megabytes(150, lowEnd = true, costly = false, saving = false))
        assertEquals(10, AheadRules.megabytes(150, lowEnd = true, costly = true, saving = false))
        assertEquals(0, AheadRules.megabytes(150, lowEnd = false, costly = true, saving = true))
    }

    @Test fun picksWhatIsLikeTheOnePlaying() {
        val best = web("best", "A", 2160)
        val same = web("same", "B", 1080)
        val group = web("group", "C", 720, group = "g")
        val all = listOf(best, same, group)
        assertEquals(group, AheadRules.pick(all, web("now", "B", 1080, group = "g")))
        assertEquals(same, AheadRules.pick(all, web("now", "B", 1080)))
        assertEquals(best, AheadRules.pick(all, web("now", "D", 480)))
        assertNull(AheadRules.alike(all, web("now", "D", 480)))
        assertNull(AheadRules.pick(emptyList(), same))
    }

    @Test fun neverLoadsATorrentAfterSomethingElse() {
        assertTrue(AheadRules.mayLoad(web("a", "A", 1080), torrent("t")))
        assertTrue(AheadRules.mayLoad(torrent("t2"), torrent("t")))
        assertFalse(AheadRules.mayLoad(torrent("t"), web("a", "A", 1080)))
        assertFalse(AheadRules.mayLoad(web("a", "A", 1080, url = "/data/a.mkv"), web("b", "A", 1080)))
        assertFalse(AheadRules.mayLoad(PlaybackSource("e", SourceKind.External("https://x"), "e", provider = "A"), web("b", "A", 1080)))
    }
}
