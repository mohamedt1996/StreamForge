package com.mohamedt.streamforge

import com.mohamedt.streamforge.dispatcharr.ChannelAddresses
import com.mohamedt.streamforge.dispatcharr.Server
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ChannelAddressTests {
    @Test fun addressesAreSealed() {
        val key = ByteArray(32) { it.toByte() }
        val sealed = ChannelAddresses.seal("http://tv.example.com/me/secret/1.ts".toByteArray(), key)
        assertFalse(String(sealed, Charsets.ISO_8859_1).contains("secret"))
        assertEquals("http://tv.example.com/me/secret/1.ts", String(ChannelAddresses.open(sealed, key)))
    }

    @Test fun onlyPlaylistsHaveThem() {
        assertTrue(ChannelAddresses.isPlaylist(Server(name = "a", baseUrl = "http://192.168.8.208:8484/playlists/x", username = "u")))
        assertFalse(ChannelAddresses.isPlaylist(Server(name = "a", baseUrl = "http://192.168.8.208:9191", username = "u")))
    }
}
