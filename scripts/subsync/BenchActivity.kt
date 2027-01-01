package com.mohamedt.streamforge

import android.app.Activity
import android.os.Bundle
import com.mohamedt.streamforge.core.*
import com.mohamedt.streamforge.player.*
import com.mohamedt.streamforge.stremio.Subtitle

/** For scripts/subsync/device.py only: starts a film with a subtitle. */
class BenchActivity : Activity() {
    override fun onCreate(state: Bundle?) {
        super.onCreate(state)
        val sub = Subtitle("bench", intent.getStringExtra("sub")!!, "en")
        Player.play(this, PlaybackRequest(MediaItem("bench", MediaType.MOVIE, "Bench", imdbId = "tt0000000", origin = Origin("tmdb")),
            source = PlaybackSource("bench", SourceKind.Direct(intent.getStringExtra("film")!!), "Bench", provider = "Bench", subtitles = listOf(sub)), startMs = intent.getLongExtra("at", 0)))
        finish()
    }
}
