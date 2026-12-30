package com.mohamedt.streamforge

import com.mohamedt.streamforge.sync.HomeServer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class HomeServerTests {
    @After fun reset() { HomeServer.current = HomeServer.ADDRESSES.first() }

    @Test fun bothAddressesAreHome() {
        assertTrue(HomeServer.isHome("192.168.8.208:8484/") && HomeServer.isHome("http://192.168.8.209:8484"))
        assertFalse(HomeServer.isHome("http://192.168.8.209:9191") || HomeServer.isHome("https://sync.example.com") || HomeServer.isHome(""))
    }

    @Test fun whatRunsNextToTheServerIsNear() {
        assertTrue(HomeServer.isNear("http://192.168.8.208:8484/live/u/p/1.ts") && HomeServer.isNear("http://192.168.8.50:9191/x"))
        assertFalse(HomeServer.isNear("http://192.168.80.5/x") || HomeServer.isNear("https://tv.example.com/192.168.8.208") || HomeServer.isNear("http://192.168.8.example.com/x"))
    }

    @Test fun playlistsFollowTheAddressThatWorks() {
        HomeServer.current = "http://192.168.8.209:8484"
        assertEquals("http://192.168.8.209:8484/playlists/a", HomeServer.live("http://192.168.8.208:8484/playlists/a"))
        assertEquals("http://192.168.8.209:8484", HomeServer.live("http://192.168.8.208:8484"))
        // Dispatcharr on the same machine, and lookalikes, stay as entered.
        assertEquals("http://192.168.8.208:9191", HomeServer.live("http://192.168.8.208:9191"))
        assertEquals("http://192.168.8.208:84840/x", HomeServer.live("http://192.168.8.208:84840/x"))
        assertEquals(null, HomeServer.live(null))
    }
}
