package com.mohamedt.streamforge

import com.mohamedt.streamforge.core.Updates
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class UpdateTests {
    private val hour = 3_600_000L

    @Test fun looksAgainOnlyWhenItIsTime() {
        val now = 1_800_000_000_000L
        assertTrue("never looked", Updates.due(0, now, hour))
        assertFalse(Updates.due(now - 10 * 60_000, now, hour))
        assertTrue(Updates.due(now - hour, now, hour))
        // The clock was a month ahead when it was written down.
        assertTrue(Updates.due(now + 30 * 24 * hour, now, hour))
    }

    @Test fun asksForRoomBeforeDownloading() {
        // The TV file today: itself, Android's copy and the unpacked libraries.
        assertEquals(22_000_000L * 2 + 60_000_000, Updates.space(22_000_000, 0))
        assertEquals("what is here already needs no room", 22_000_000L + 60_000_000, Updates.space(22_000_000, 22_000_000))
        assertEquals(42_000_000L * 4, Updates.space(42_000_000, 0))
    }

    @Test fun readsGitHubsDigest() {
        val sum = "f9bfe65373307ab6e47c71ea88c60affaa1b6c1009b8c2ff6255aacd6ccede14"
        assertEquals(sum, Updates.sha256("sha256:" + sum.uppercase()))
        assertNull(Updates.sha256(null))
        assertNull(Updates.sha256("md5:abc"))
        assertNull(Updates.sha256("sha256:abc"))
    }
}
