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

    @Test fun addressesOnTheHomeNetworkAreNotSaved() {
        for (a in listOf("http://192.168.8.208:9191/proxy/ts/stream/x", "http://10.0.0.5/a", "http://172.20.1.1/a", "http://100.100.1.1/a", "http://nas.local/a", "rtsp://tv.example.com/a")) assertFalse(a, ChannelAddresses.isUseful(a))
        for (a in listOf("https://tv.example.com/a.m3u8", "http://203.0.113.5:8080/1.ts", "http://172.40.1.1/a", "http://me:pw@tv.example.com/a")) assertTrue(a, ChannelAddresses.isUseful(a))
    }

    @Test fun onlyPlaylistsHaveThem() {
        assertTrue(ChannelAddresses.isPlaylist(Server(name = "a", baseUrl = "http://192.168.8.208:8484/playlists/x", username = "u")))
        assertFalse(ChannelAddresses.isPlaylist(Server(name = "a", baseUrl = "http://192.168.8.208:9191", username = "u")))
    }
}
