package com.mohamedt.streamforge

import com.mohamedt.streamforge.core.ControlD
import com.mohamedt.streamforge.core.Http
import okhttp3.Dns
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Test

class ControlDTests {
    @Test fun onlyLiveTvUsesIt() {
        assertSame(Dns.SYSTEM, Http.client.dns)
        assertSame(ControlD, Http.live.dns)
        // Off: the player connects by itself, also for channels.
        assertEquals("", ControlD.playerProxy)
    }
}
