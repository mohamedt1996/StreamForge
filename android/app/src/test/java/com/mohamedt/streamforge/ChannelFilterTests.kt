package com.mohamedt.streamforge

import com.mohamedt.streamforge.dispatcharr.Channel
import com.mohamedt.streamforge.dispatcharr.ChannelFacet
import com.mohamedt.streamforge.dispatcharr.ChannelFilter
import com.mohamedt.streamforge.dispatcharr.ChannelQuality
import org.junit.Assert.assertEquals
import org.junit.Test

class ChannelFilterTests {
    private val channels = listOf(
        Channel(1, 1, "Nile News", categoryId = "1", state = "ok", country = "EG", languages = listOf("Arabic"), quality = "fhd"),
        Channel(2, 2, "Delta Sports", categoryId = "1", state = "blocked", country = "EG", languages = listOf("Arabic", "en"), quality = "4k"),
        Channel(3, 30, "Thames One", categoryId = "2", state = "failing", country = "GB", languages = listOf("en")),
        Channel(4, 4, "Other", categoryId = "2", quality = "hd"),
    )

    private fun ids(query: String = "", vararg picks: Pair<ChannelFacet, String>) = ChannelFilter(query, mapOf(*picks)).apply(channels).map { it.id.toInt() }

    @Test fun narrowing() {
        assertEquals(listOf(1, 2, 3, 4), ids())
        assertEquals(listOf(1, 2), ids("", ChannelFacet.COUNTRY to "EG"))
        assertEquals(listOf(2), ids("", ChannelFacet.COUNTRY to "EG", ChannelFacet.STATE to "blocked"))
        assertEquals(listOf(2, 3), ids("", ChannelFacet.LANGUAGE to "en"))
        assertEquals(listOf(3), ids("", ChannelFacet.STATE to "dead")) // failed once counts too
        assertEquals(listOf(1), ids(" nile "))
        assertEquals(listOf(3), ids("30"))
        assertEquals(emptyList<Int>(), ids("nile", ChannelFacet.COUNTRY to "GB"))
    }

    @Test fun optionsLeaveOutWhatComesUpEmpty() {
        fun values(f: ChannelFilter, facet: ChannelFacet) = f.options(facet, channels).map { "${it.value} ${it.count}" }
        assertEquals(listOf("ok 1", "blocked 1", "dead 1"), values(ChannelFilter(), ChannelFacet.STATE))
        assertEquals(listOf("4k 1", "fhd 1", "hd 1"), values(ChannelFilter(), ChannelFacet.QUALITY))
        val egypt = ChannelFilter().pick(ChannelFacet.COUNTRY, "EG")
        assertEquals(listOf("ok 1", "blocked 1"), values(egypt, ChannelFacet.STATE))
        assertEquals(setOf("EG 2", "GB 1"), values(egypt, ChannelFacet.COUNTRY).toSet()) // its own choice can still be changed
        assertEquals(setOf("EG 1", "GB 0"), values(ChannelFilter("nile", mapOf(ChannelFacet.COUNTRY to "GB")), ChannelFacet.COUNTRY).toSet())
        assertEquals(ChannelFacet.entries.toList(), ChannelFilter().facets(channels))
        assertEquals(listOf(ChannelFacet.QUALITY), ChannelFilter().facets(channels.takeLast(1)))
        assertEquals(ChannelFilter(), egypt.pick(ChannelFacet.COUNTRY, null))
    }

    @Test fun qualityFromName() {
        mapOf("BBC One (1080p)" to "fhd", "TF1 UHD" to "4k", "ESPN ᴴᴰ" to "hd", "CNN 720p" to "hd", "MBC FHD" to "fhd", "Rotana Full HD" to "fhd", "Sky 576i" to "sd", "Radio 1080" to null, "Shd HDTVX" to null)
            .forEach { (name, quality) -> assertEquals(name, quality, ChannelQuality.of(name)) }
    }
}
