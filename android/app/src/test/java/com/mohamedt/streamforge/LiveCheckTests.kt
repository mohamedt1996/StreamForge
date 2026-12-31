package com.mohamedt.streamforge

import com.mohamedt.streamforge.player.LiveCheck
import com.mohamedt.streamforge.player.LiveCheck.Answer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class LiveCheckTests {
    private fun bytes(vararg b: Int) = ByteArray(b.size) { b[it].toByte() }
    private val stream = ByteArray(188 * 5) { if (it % 188 == 0) 0x47 else 0x2A }

    @Test fun knowsVideoFromAMessage() {
        assertEquals(Answer.Nothing, LiveCheck.sniff(ByteArray(0)))
        assertEquals(Answer.Fine, LiveCheck.sniff(stream))
        // Some channels hide their video behind a picture.
        assertEquals(Answer.Fine, LiveCheck.sniff(bytes(0x89, 0x50, 0x4E, 0x47, 13, 10, 26, 10, 0, 0, 0, 1) + stream))
        assertEquals(Answer.Fine, LiveCheck.sniff(bytes(0, 0, 0, 24) + "stypmsdh".toByteArray()))
        assertEquals(Answer.Locked, LiveCheck.sniff(bytes(0, 0, 0, 24) + "ftypiso6....moov....encv".toByteArray()))
        assertEquals(Answer.Fine, LiveCheck.sniff("ID3".toByteArray() + bytes(4, 0)))
        assertEquals(Answer.Fine, LiveCheck.sniff(bytes(0xFF, 0xF1, 0x50)))
        assertEquals(Answer.Notice, LiveCheck.sniff("<!DOCTYPE html><p>Not in your area</p>".toByteArray()))
        assertEquals(Answer.Notice, LiveCheck.sniff("{\"error\":\"geo\"}".toByteArray()))
        assertEquals(Answer.Fine, LiveCheck.sniff("<?xml version=\"1.0\"?><MPD></MPD>".toByteArray()))
        assertEquals(Answer.Locked, LiveCheck.sniff("<MPD><ContentProtection/></MPD>".toByteArray()))
        assertEquals(Answer.Unknown, LiveCheck.sniff(bytes(0x89, 0x50, 0x4E, 0x47, 13, 10, 26, 10, 0, 0, 0, 13)))
    }

    @Test fun readsAQualitysList() {
        val plain = LiveCheck.Media("#EXTM3U\r\n#EXTINF:4,\r\na.ts\r\n#EXTINF:4,\r\nb.ts\r\n#EXTINF:4,\r\nc.ts\r\n#EXTINF:4,\r\nd.ts\r\n")
        assertEquals("b.ts", plain.entry); assertNull(plain.key); assertFalse(plain.isLocked)
        assertNull(LiveCheck.Media("#EXTM3U\n#EXT-X-TARGETDURATION:6\n").entry)
        assertTrue(LiveCheck.opens("#EXTM3U \r\n#EXTINF:4,\r\n"))
        for (odd in listOf("\n#EXTM3U\n", "\uFEFF#EXTM3U\n", " #EXTM3U\n")) { assertTrue(LiveCheck.isList(odd)); assertFalse(LiveCheck.opens(odd)) }
        val parts = LiveCheck.Media("#EXTM3U\n#EXT-X-MAP:URI=\"i.mp4\",BYTERANGE=\"700@0\"\n#EXTINF:4,\n#EXT-X-BYTERANGE:100@700\nv.mp4\n#EXTINF:4,\n#EXT-X-BYTERANGE:50\nv.mp4\n")
        assertEquals("i.mp4", parts.map); assertEquals(0L, parts.mapFrom); assertEquals(700L, parts.entryFrom)
    }

    /** The Control D check may find the same: once is enough. */
    @Test fun tellsARefusalOnce() {
        val refused = LiveCheck.Finding(LiveCheck.Step.QUALITY, Answer.Refused(403), "cdn.example")
        assertTrue(refused.tells("CDN.example", 403))
        assertFalse(refused.tells("cdn.example", 451)); assertFalse(refused.tells("other.example", 403))
        assertFalse(refused.copy(answer = Answer.Silent).tells("cdn.example", 403))
    }

    @Test fun tellsAKeyFromCopyProtection() {
        fun media(key: String) = LiveCheck.Media("#EXTM3U\n#EXT-X-KEY:$key\n#EXTINF:4,\na.ts\n")
        val open = media("METHOD=AES-128,URI=\"https://k.example/1.key\",IV=0x1")
        assertEquals("https://k.example/1.key", open.key); assertFalse(open.isLocked)
        assertFalse(media("METHOD=NONE").isLocked)
        assertTrue(media("METHOD=SAMPLE-AES,URI=\"skd://a\",KEYFORMAT=\"com.apple.streamingkeydelivery\"").isLocked)
        assertTrue(media("METHOD=SAMPLE-AES-CTR,URI=\"data:a\",KEYFORMAT=\"urn:uuid:edef8ba9-79d6-4ace-a3c8-27dcd51d21ed\"").isLocked)
    }
}
