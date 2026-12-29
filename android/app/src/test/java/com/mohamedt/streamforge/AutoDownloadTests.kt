package com.mohamedt.streamforge

import com.mohamedt.streamforge.core.Episode
import com.mohamedt.streamforge.library.AutoDownloads
import org.junit.Assert.assertEquals
import org.junit.Test

class AutoDownloadTests {
    private fun ep(n: Int, date: String? = null, server: Boolean = false) = Episode("e$n", 1, n, "Episode $n", airDate = date, xcEpisodeId = if (server) n.toLong() else null)
    private fun wanted(list: List<Episode>, last: Int? = null, watched: Set<Int> = emptySet()) =
        AutoDownloads.wanted(list, last?.let { ep(it) }, "2026-12-29") { it.episode in watched }.map { it.episode }

    @Test fun startsAfterTheLastWatchedOne() {
        val all = (1..5).map { ep(it) }
        assertEquals(listOf(1, 2, 3, 4, 5), wanted(all))
        assertEquals(listOf(4, 5), wanted(all, last = 3))
        assertEquals(listOf(5), wanted(all, last = 3, watched = setOf(4)))
    }

    @Test fun waitsUntilAnEpisodeIsOut() {
        val all = listOf(ep(1, "2026-12-20"), ep(2, "2026-12-29"), ep(3, "2027-01-05"), ep(4))
        assertEquals(listOf(1, 2), wanted(all))
        assertEquals("on the server is out, whatever the date says", listOf(1, 2, 3), wanted(all.take(2) + ep(3, "2027-01-05", server = true) + ep(4)))
    }
}
