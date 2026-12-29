package com.mohamedt.streamforge

import com.mohamedt.streamforge.player.PlaybackSource
import com.mohamedt.streamforge.player.SeekPreviews
import com.mohamedt.streamforge.player.SeekPreviews.From
import com.mohamedt.streamforge.player.SourceKind
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SeekPreviewTests {
    @Test fun neverSlowsAFilmDown() {
        assertTrue(SeekPreviews.allowed("auto", From.FILE, 0))
        assertTrue(SeekPreviews.allowed("auto", From.LINK, 0))
        assertFalse(SeekPreviews.allowed("auto", From.TORRENT, 5))
        assertTrue(SeekPreviews.allowed("auto", From.TORRENT, 60))
        assertFalse(SeekPreviews.allowed("auto", From.SERVER, 600))
        assertTrue(SeekPreviews.allowed("all", From.SERVER, 0))
        assertFalse(SeekPreviews.allowed("off", From.FILE, 600))
    }

    @Test fun knowsTheOwnServer() {
        fun from(id: String, url: String) = SeekPreviews.from(PlaybackSource(id, SourceKind.Direct(url), "", provider = ""))
        assertEquals(From.SERVER, from("server:http://a/b.mkv", "http://a/b.mkv"))
        assertEquals(From.SERVER, from("xc-ep-5", "http://a/5.mkv"))
        assertEquals(From.LINK, from("addon:0:x", "https://cdn/b.mkv"))
        assertEquals(From.FILE, from("download:x", "/data/b.mkv"))
    }
}
