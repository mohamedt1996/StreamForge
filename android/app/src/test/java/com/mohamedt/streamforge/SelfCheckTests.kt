package com.mohamedt.streamforge

import com.mohamedt.streamforge.core.CheckState
import com.mohamedt.streamforge.core.HttpException
import com.mohamedt.streamforge.core.SelfCheck
import com.mohamedt.streamforge.core.TorrentLook
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException

class SelfCheckTests {
    private fun torrent(files: Boolean = true, peers: Int = 12, speed: Double = 4e6, needed: Double? = 2e6) = SelfCheck.torrentLine(TorrentLook(files, peers, 0, speed, needed))

    @Test fun torrentProblemsAreToldApart() {
        assertEquals(CheckState.GOOD, torrent().state)
        assertEquals(CheckState.GOOD, torrent(needed = null).state)
        assertEquals("Nobody is sharing it right now", torrent(files = false, peers = 0, speed = 0.0).found)
        assertTrue(torrent(files = false, speed = 0.0).found!!.startsWith("The others sharing it"))
        assertTrue(torrent(speed = 0.0).found!!.startsWith("Nothing arrives"))
        assertEquals(CheckState.WEAK, torrent(speed = 1e6).state)
    }

    @Test fun serverProblemsAreToldApart() {
        assertTrue(SelfCheck.serverProblem(HttpException(401, "Wrong username or password"), "tv.example.com", false).fix!!.startsWith("Sign in"))
        assertTrue(SelfCheck.serverProblem(HttpException(502, "Bad gateway"), "tv.example.com", false).found!!.contains("502"))
        assertTrue(SelfCheck.serverProblem(IOException("timeout"), "192.168.1.5", true).fix!!.contains("home network"))
        assertTrue(SelfCheck.isLocal("192.168.1.5") && SelfCheck.isLocal("172.20.0.2") && SelfCheck.isLocal("nas.local") && SelfCheck.isLocal("nas"))
        assertFalse(SelfCheck.isLocal("172.40.0.2") || SelfCheck.isLocal("tv.example.com"))
    }

    @Test fun speeds() {
        assertEquals(CheckState.GOOD, SelfCheck.speedLine(4e6).state)
        assertEquals(CheckState.WEAK, SelfCheck.speedLine(5e5).state)
        assertEquals(CheckState.WEAK, SelfCheck.speedLine(null).state)
    }
}
