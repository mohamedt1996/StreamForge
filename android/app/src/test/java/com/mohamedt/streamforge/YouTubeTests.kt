package com.mohamedt.streamforge

import com.mohamedt.streamforge.youtube.YouTubeFollow
import com.mohamedt.streamforge.youtube.YouTubeInfo
import com.mohamedt.streamforge.youtube.YouTubeLink
import com.mohamedt.streamforge.youtube.youTubePage
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

/** The same cases as in the Apple app's YouTubeTests. */
class YouTubeTests {
    private val nasa = "UCLA_DiR1FfKNvjuUpBHmylQ"

    @Test
    fun linksToOneThing() {
        val same = mapOf(
            nasa to nasa,
            "  https://www.youtube.com/channel/$nasa  " to nasa,
            "youtube.com/channel/$nasa/streams" to nasa,
            "https://m.youtube.com/channel/$nasa?si=abc" to nasa,
            "https://www.youtube.com/playlist?list=UULA_DiR1FfKNvjuUpBHmylQ" to nasa,
            "https://www.youtube.com/playlist?si=x&list=PL2aBZuCeDwlSfUjD-FZbsZJVVKvGVAzR9" to "PL2aBZuCeDwlSfUjD-FZbsZJVVKvGVAzR9",
            "https://youtu.be/rDQq1ERybPI?si=abc" to "rDQq1ERybPI",
            "https://www.youtube.com/watch?v=rDQq1ERybPI&t=10" to "rDQq1ERybPI",
            "https://www.youtube.com/live/rDQq1ERybPI?feature=shared" to "rDQq1ERybPI",
            "https://www.youtube.com/shorts/rDQq1ERybPI" to "rDQq1ERybPI",
        )
        for ((text, id) in same) assertEquals(text, YouTubeLink.Direct(id), YouTubeLink.parse(text))
    }

    @Test
    fun namesNeedLookingUp() {
        assertEquals(YouTubeLink.Named("forHandle", "@nasa"), YouTubeLink.parse("@nasa"))
        assertEquals(YouTubeLink.Named("forHandle", "@aljazeera"), YouTubeLink.parse("https://www.youtube.com/@aljazeera/streams?si=x"))
        assertEquals(YouTubeLink.Named("forHandle", "@قناة"), YouTubeLink.parse("https://youtube.com/@%D9%82%D9%86%D8%A7%D8%A9"))
        assertEquals(YouTubeLink.Named("forUsername", "NASAtelevision"), YouTubeLink.parse("youtube.com/user/NASAtelevision"))
    }

    @Test
    fun everythingElseIsRefused() {
        for (text in listOf("", "nasa", "https://example.com/channel/$nasa", "https://youtube.com.example.com/watch?v=rDQq1ERybPI",
            "https://someone@www.youtube.com/channel/$nasa", "javascript:alert(1)", "https://www.youtube.com/playlist?list=WL",
            "https://www.youtube.com/playlist?list=RDrDQq1ERybPI", "https://www.youtube.com/watch?v=short", "https://www.youtube.com/",
            "https://www.youtube.com/channel/UC'+alert(1)+'")) assertNull(text, YouTubeLink.parse(text))
    }

    @Test
    fun whatThePlayerOpens() {
        val channel = YouTubeFollow(nasa)
        assertEquals(YouTubeFollow.Kind.CHANNEL, channel.kind)
        assertEquals("UULA_DiR1FfKNvjuUpBHmylQ", channel.list)
        assertEquals("UULVLA_DiR1FfKNvjuUpBHmylQ", channel.liveList)
        assertTrue(YouTubeLink.isPlaylist(channel.liveList!!))
        val video = YouTubeFollow("rDQq1ERybPI")
        assertEquals(YouTubeFollow.Kind.VIDEO, video.kind)
        assertNull(video.list)
        assertEquals("https://www.youtube.com/oembed?format=json&url=https%3A%2F%2Fwww.youtube.com%2Fwatch%3Fv%3DrDQq1ERybPI", YouTubeInfo.address(video.id))
        assertEquals("https://www.youtube.com/oembed?format=json&url=https%3A%2F%2Fwww.youtube.com%2Fplaylist%3Flist%3DUULA_DiR1FfKNvjuUpBHmylQ", YouTubeInfo.address(nasa))
    }

    @Test
    fun thePageNamesTheAppAndTakesNoForeignCode() {
        val page = youTubePage(YouTubeFollow(nasa), "https://com.mohamedt.streamforge", fullScreenButton = true, post = "SFYouTube.post")
        assertTrue(page.contains("origin:'https://com.mohamedt.streamforge'"))
        assertTrue(page.contains("list='UULA_DiR1FfKNvjuUpBHmylQ',video=''"))
        assertFalse(page.contains("noreferrer") || page.contains("autoplay") || page.contains("controls:0"))
        assertThrows(IllegalArgumentException::class.java) { youTubePage(YouTubeFollow("');alert(1);('"), "", fullScreenButton = true, post = "x") }
    }
}
