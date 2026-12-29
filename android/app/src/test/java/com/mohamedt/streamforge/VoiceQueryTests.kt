package com.mohamedt.streamforge

import com.mohamedt.streamforge.ui.VoiceQuery
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Test

class VoiceQueryTests {
    private fun clean(s: String, title: Boolean = false) = runBlocking { VoiceQuery.clean(s) { title } }

    @Test fun commandsAreLeftOut() {
        assertEquals("Night Ferry", clean("Search for Night Ferry on StreamForge."))
        assertEquals("night ferry", clean("play night ferry"))
        assertEquals("Night Ferry", clean("Night Ferry on Stream Forge"))
        assertEquals("Le Bac de nuit", clean("cherche Le Bac de nuit"))
        assertEquals("ليلى", clean("ابحث عن ليلى"))
    }

    @Test fun titlesStayWhole() {
        assertEquals("Play Dirty", clean("Play Dirty", title = true))
        assertEquals("Playtime", clean("Playtime"))
        assertEquals("Search", clean("Search"))
        assertEquals("The Lights Go Out in Rome", clean("The Lights Go Out in Rome"))
    }
}
