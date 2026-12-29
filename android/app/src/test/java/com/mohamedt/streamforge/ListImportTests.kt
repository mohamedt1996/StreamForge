package com.mohamedt.streamforge

import com.mohamedt.streamforge.library.ListEntry
import com.mohamedt.streamforge.library.ListFiles
import com.mohamedt.streamforge.library.ListImport
import com.mohamedt.streamforge.library.ListTarget
import java.io.ByteArrayOutputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class ListImportTests {
    @Test fun letterboxdZip() {
        val out = ByteArrayOutputStream()
        ZipOutputStream(out).use { zip ->
            fun put(name: String, text: String) { zip.putNextEntry(ZipEntry(name)); zip.write(text.toByteArray()); zip.closeEntry() }
            put("profile.csv", "Date Joined,Username\n2020-01-01,me\n")
            put("ratings.csv", "Date,Name,Year,Letterboxd URI,Rating\n2024-01-01,Heat,1995,https://boxd.it/a,5\n")
            put("watched.csv", "Date,Name,Year,Letterboxd URI\n2024-01-01,Heat,1995,https://boxd.it/a\n")
            put("watchlist.csv", "Date,Name,Year,Letterboxd URI\n2024-01-02,\"The Good, the Bad and the Ugly\",1966,https://boxd.it/b\n2024-01-03,Amélie,2001,https://boxd.it/c\n")
            put("lists/rainy-days.csv", "Letterboxd list export v7\nDate,Name,Tags,URL,Description\n2024-01-01,Rainy days,,https://boxd.it/d,\"two\nlines\"\n\nPosition,Name,Year,URL,Description\n1,Paddington 2,2017,https://boxd.it/e,\n")
        }
        val lists = ListFiles.read("letterboxd-me.zip", out.toByteArray())
        assertEquals(listOf("Watchlist", "Watched", "Rainy days"), lists.map { it.name })
        assertEquals(listOf(ListTarget.WATCHLIST, ListTarget.WATCHED, ListTarget.SKIP), lists.map { it.target })
        val watchlist = runBlocking { lists[0].load() }
        assertEquals(ListEntry("The Good, the Bad and the Ugly", 1966, added = "2024-01-02"), watchlist[0])
        assertEquals("Amélie", watchlist[1].title)
        assertEquals("Paddington 2", runBlocking { lists[2].load() }.single().title)
        assertEquals("Letterboxd", lists[2].source)
    }

    @Test fun imdbFiles() {
        val list = ListFiles.list("WATCHLIST.csv", "Position,Const,Created,Modified,Description,Title,Original Title,URL,Title Type,IMDb Rating,Runtime (mins),Year\r\n" +
            "1,tt0113277,2024-01-02,2024-01-02,,Heat,Heat,https://x,Movie,8.3,170,1995\r\n2,tt0903747,2024-01-01,2024-01-01,,Breaking Bad,Breaking Bad,https://x,TV Series,9.5,45,2008\r\n" +
            "3,tt2301451,2024-01-01,2024-01-01,,Ozymandias,Ozymandias,https://x,TV Episode,10,47,2013\r\n")!!
        assertEquals("IMDb", list.source)
        val entries = runBlocking { list.load() }
        assertEquals(listOf("tt0113277", "tt0903747"), entries.map { it.imdb })
        assertEquals(listOf(false, true), entries.map { it.series })
        val rated = ListFiles.list("a1b2.csv", "Const,Your Rating,Date Rated,Title,URL,Title Type,Year\ntt0113277,9,2024-01-01,Heat,https://x,movie,1995\n")!!
        assertEquals(ListTarget.WATCHED, rated.target)
        assertNull(ListFiles.list("notes.csv", "a,b\n1,2\n"))
    }

    @Test fun matchesOnlyTheSameFilm() {
        fun best(title: String, year: Int?, vararg c: Pair<String, Int?>) = ListImport.best(ListEntry(title, year), c.toList()) { it }
        assertEquals("Heat" to 1995, best("Heat", 1995, "Heat" to 2013, "Heat" to 1995))
        assertEquals("Amélie" to 2001, best("Amelie", 2002, "Amélie" to 2001))
        assertNull(best("Heat", 1995, "Heat" to 2013, "The Heat" to 1995))
        assertEquals("Birdman or (The Unexpected Virtue of Ignorance)" to 2014, best("Birdman", 2014, "Birdman or (The Unexpected Virtue of Ignorance)" to 2014))
    }

    @Test fun newestLast() {
        val a = ListEntry("a", 1, added = "2024-02-01"); val b = ListEntry("b", 1, added = "2024-01-01")
        assertEquals(listOf(b, a), ListImport.order(listOf(a, b)))
        assertEquals(listOf("second", "first"), ListImport.order(listOf(ListEntry("first", 1), ListEntry("second", 1))).map { it.title })
    }
}
