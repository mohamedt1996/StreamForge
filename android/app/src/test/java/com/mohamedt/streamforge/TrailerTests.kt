package com.mohamedt.streamforge

import com.mohamedt.streamforge.metadata.ImdbTrailer
import com.mohamedt.streamforge.ui.pageScript
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class TrailerTests {
    @Test fun findsTheTrailerInImdbStructuredData() {
        fun page(json: String) = "<html><script type=\"application/ld+json\">$json</script></html>"
        assertEquals("vi123", ImdbTrailer.find(page("""{"@type":"Movie","trailer":{"embedUrl":"https://www.imdb.com/video/embed/vi123"}}""")))
        assertEquals("vi45", ImdbTrailer.find(page("""{"@graph":[{"name":"x"},{"trailer":["https://m.imdb.com/video/vi45/"]}]}""")))
        assertNull(ImdbTrailer.find(page("""{"trailer":{"embedUrl":"https://unrelated.example/video/vi123"}}""")))
        assertNull(ImdbTrailer.find(page("not json")))
        assertNull(ImdbTrailer.fromUrl("http://www.imdb.com/video/vi123"))
        assertNull(ImdbTrailer.fromUrl("https://www.imdb.com/video/vi12x"))
    }

    @Test fun pageScriptStartsInTheRequestedState() {
        assertTrue("want=false,muted=true" in pageScript(muted = true, active = false))
    }
}
