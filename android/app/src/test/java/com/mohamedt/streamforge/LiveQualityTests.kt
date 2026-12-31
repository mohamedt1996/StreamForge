package com.mohamedt.streamforge

import com.mohamedt.streamforge.player.HlsMaster
import com.mohamedt.streamforge.player.LiveJudge
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class LiveQualityTests {
    private val list = """
        #EXTM3U
        #EXT-X-VERSION:4
        #EXT-X-MEDIA:TYPE=AUDIO,GROUP-ID="a",NAME="English",LANGUAGE="en",DEFAULT=YES,URI="audio/en.m3u8?x=1,2"
        #EXT-X-MEDIA:TYPE=AUDIO,GROUP-ID="a",NAME="Français",LANGUAGE="fr",URI="audio/fr.m3u8"
        #EXT-X-MEDIA:TYPE=AUDIO,GROUP-ID="a",NAME="عربي",LANGUAGE="ar",URI="/audio/ar.m3u8"
        #EXT-X-MEDIA:TYPE=AUDIO,GROUP-ID="b",NAME="Other",LANGUAGE="en",URI="audio/b.m3u8"
        #EXT-X-MEDIA:TYPE=CLOSED-CAPTIONS,GROUP-ID="cc",NAME="CC",INSTREAM-ID="CC1"
        #EXT-X-I-FRAME-STREAM-INF:BANDWIDTH=100000,URI="iframes.m3u8"
        #EXT-X-STREAM-INF:BANDWIDTH=1500000,AVERAGE-BANDWIDTH=1200000,RESOLUTION=854x480,CODECS="avc1.4d401f,mp4a.40.2",AUDIO="a"
        480/index.m3u8
        #EXT-X-STREAM-INF:BANDWIDTH=8000000,AVERAGE-BANDWIDTH=5000000,RESOLUTION=1920x1080,CODECS="avc1.640028,mp4a.40.2",AUDIO="a"
        https://other.example/1080/index.m3u8?t=9
        #EXT-X-STREAM-INF:BANDWIDTH=3000000,RESOLUTION=1280x720,CODECS="avc1.640020,mp4a.40.2",AUDIO="a"
        720/index.m3u8
        #EXT-X-STREAM-INF:BANDWIDTH=64000,CODECS="mp4a.40.2"
        sound/index.m3u8
    """.trimIndent()

    private fun master(text: String = list) = (HlsMaster.parse(text, "https://cdn.example/live/master.m3u8?k=1") as HlsMaster.Found.Master).master

    @Test fun picksWhatTheConnectionCarries() {
        val m = master()
        assertEquals(1080, m.variants[m.choose(null)].height)
        assertEquals(1080, m.variants[m.choose(8_000_000.0)].height)
        assertEquals(720, m.variants[m.choose(4_000_000.0)].height)
        assertEquals(480, m.variants[m.choose(2_000_000.0)].height)
        // Never the one without a picture, however slow it is.
        assertEquals(480, m.variants[m.choose(50_000.0)].height)
        assertEquals(2, m.below(1)); assertEquals(0, m.below(2)); assertNull(m.below(0))
    }

    @Test fun givesThePlayerOneQualityWithItsSound() {
        val all = master().only(2, "ar", slow = false).lines()
        assertEquals("#EXTM3U", all[0])
        assertEquals(3, all.count { it.startsWith("#EXT-X-MEDIA:TYPE=AUDIO") })
        assertTrue(all.any { "URI=\"https://cdn.example/live/audio/en.m3u8?x=1,2\"" in it } && all.any { "URI=\"https://cdn.example/audio/ar.m3u8\"" in it })
        assertEquals(1, all.count { it.startsWith("#EXT-X-STREAM-INF") })
        assertEquals("https://cdn.example/live/720/index.m3u8", all.last { it.isNotEmpty() })
        assertFalse(all.any { "GROUP-ID=\"b\"" in it || "I-FRAME" in it })
        val slow = master().only(1, "ar", slow = true).lines()
        assertEquals(listOf("en", "ar"), slow.filter { it.startsWith("#EXT-X-MEDIA") }.map { it.substringAfter("LANGUAGE=\"").take(2) })
        assertEquals("https://other.example/1080/index.m3u8?t=9", slow.last { it.isNotEmpty() })
    }

    @Test fun leavesTheRestToThePlayer() {
        assertSame(HlsMaster.Found.Single, HlsMaster.parse("#EXTM3U\n#EXT-X-TARGETDURATION:6\n#EXTINF:6,\n1.ts\n", "https://a.example/x"))
        assertNull(HlsMaster.parse("<html>", "https://a.example/x"))
        // A plain playlist, and a variable nobody knows.
        assertNull(HlsMaster.parse("#EXTM3U\n#EXTINF:-1,Radio\nhttp://a.example/radio\n", "https://a.example/x"))
        assertNull(HlsMaster.parse("#EXTM3U\n#EXT-X-DEFINE:IMPORT=\"q\"\n#EXT-X-STREAM-INF:BANDWIDTH=1\n{\$q}.m3u8\n", "https://a.example/x"))
        assertNull(HlsMaster.parse("#EXTM3U\n", "https://a.example/x"))
        for (yes in listOf("https://a.example/live/x.m3u8?t=1", "http://a.example/play?id=4&type=m3u8", "https://a.example/stvp-USBD1", "https://a.example/hls/channel")) assertTrue(yes, HlsMaster.mayBeList(yes))
        for (no in listOf("http://a.example:8080/user/pass/1234", "https://a.example/two.ts", "http://a.example/live/u/p/9.ts?x=1", "rtmp://a.example/x", "http://192.168.1.2:9191/proxy/ts/stream/0b1c-9f", "http://192.168.1.3:5004/auto/v5.1", "https://a.example/", "https://a.example"))
            assertFalse(no, HlsMaster.mayBeList(no))
    }

    @Test fun fillsInTheListsOwnVariables() {
        val m = master("#EXTM3U\n#EXT-X-DEFINE:NAME=\"q\",VALUE=\"hd/1\"\n#EXT-X-DEFINE:QUERYPARAM=\"k\"\n#EXT-X-STREAM-INF:BANDWIDTH=1\n{\$q}.m3u8?k={\$k}\n")
        assertEquals("https://cdn.example/live/hd/1.m3u8?k=1", m.variants[0].url)
        assertFalse("DEFINE" in m.only(0, "en", slow = false))
    }

    @Test fun leavesOutWhatDidNotOpen() {
        val m = master()
        // 720p: the next one down, then up. Never the one without a picture.
        assertEquals(listOf(0, 1), m.insteadOf(2))
        val without = m.without(setOf(2))
        assertEquals(480, m.variants[without.choose(4_000_000.0)].height)
        assertEquals(0, without.below(1))
        assertEquals(listOf(0), without.insteadOf(1))
        // Something is better than nothing.
        assertEquals(720, m.variants[m.without(setOf(0, 1, 2)).choose(4_000_000.0)].height)
    }

    @Test fun movesDownWhenItRunsDry() {
        val j = LiveJudge(master(), 1)
        // Still opening, then reading 2.4 Mbit/s for a 6 Mbit/s channel without a picture.
        assertNull(j.tick(0.0, waiting = true, started = false))
        assertNull(j.tick(2_400_000.0, waiting = true, started = false))
        assertNull(j.tick(2_300_000.0, waiting = true, started = false))
        assertEquals(0, j.tick(2_400_000.0, waiting = true, started = false))
        assertEquals(2_400_000.0, j.learned!!, 1.0)
        assertTrue(j.isLimit)
        j.opened(0)
        repeat(3) { assertNull(j.tick(2_400_000.0, waiting = true, started = false)) }
        // The lowest one: nothing left but to wait.
        repeat(30) { assertNull(j.tick(300_000.0, waiting = true, started = true)) }
    }

    @Test fun shortPausesAreNoReason() {
        val j = LiveJudge(master(), 1)
        repeat(40) { assertNull(j.tick(9_000_000.0, waiting = it % 10 == 9, started = true)) }
    }

    @Test fun movesUpOnceSoonAfterTheStart() {
        val j = LiveJudge(master(), 2)
        var to: Int? = null
        repeat(8) { to = to ?: j.tick(30_000_000.0, waiting = false, started = true) }
        assertEquals(1, to)
        j.opened(1)
        repeat(30) { assertNull(j.tick(30_000_000.0, waiting = false, started = true)) }
        // Not for a speed that only just carries more.
        val k = LiveJudge(master(), 2)
        repeat(30) { assertNull(k.tick(7_000_000.0, waiting = false, started = true)) }
        assertEquals(7_000_000.0, k.learned!!, 1.0)
        // A channel that plays well says nothing worse of the connection than that it carries it.
        val l = LiveJudge(master(), 2)
        repeat(10) { assertNull(l.tick(1_000_000.0, waiting = false, started = true)) }
        assertEquals(3_900_000.0, l.learned!!, 1.0)
        assertFalse(l.isLimit)
    }
}
