package com.mohamedt.streamforge

import com.mohamedt.streamforge.ui.screens.dashboardDoor
import com.mohamedt.streamforge.ui.screens.dashboardFile
import com.mohamedt.streamforge.ui.screens.sameServer
import okhttp3.HttpUrl.Companion.toHttpUrl
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class DashboardTests {
    private val base = "http://192.168.8.208:8484"

    @Test fun onlyTheServerItselfOpensInside() {
        val server = base.toHttpUrl()
        assertTrue(sameServer(server, "$base/#/users"))
        assertFalse(sameServer(server, "http://192.168.8.208/"))
        assertFalse(sameServer(server, "https://192.168.8.208:8484/"))
        assertFalse(sameServer(server, "https://github.com/"))
        assertFalse(sameServer(server, "otpauth://totp/x"))
    }

    @Test fun onlyBackupsAndRecordingsAreSaved() {
        assertEquals("$base/api/admin/backups/a.zip", dashboardFile(base, "/api/admin/backups/a.zip"))
        assertEquals("$base/recordings/r/s/f.ts", dashboardFile("$base/", "/recordings/r/s/f.ts"))
        assertNull(dashboardFile(base, "/api/me"))
        assertNull(dashboardFile(base, "//elsewhere.example/recordings/x"))
        assertNull(dashboardFile(base, "https://elsewhere.example/recordings/x"))
    }

    @Test fun aTokenCannotEndTheScript() {
        assertFalse("</script><b>" in dashboardDoor("x</script><b>"))
        assertTrue("\"sf_abc\"" in dashboardDoor("sf_abc"))
    }
}
