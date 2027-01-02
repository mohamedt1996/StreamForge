package com.mohamedt.streamforge

import android.content.Context
import android.util.Log
import com.mohamedt.streamforge.core.*
import com.mohamedt.streamforge.player.*
import com.mohamedt.streamforge.remote.RemoteTv
import com.mohamedt.streamforge.stremio.Addons
import com.mohamedt.streamforge.stremio.Subtitle
import kotlinx.coroutines.*

/** Bench only: two episodes from an addon, the first with a subtitle that comes 3.7 s late. */
object TogetherBench {
    fun run(app: Context, site: String) = CoroutineScope(Dispatchers.Main).launch {
        try {
            Addons.install("$site/addon/manifest.json")
            Settings.update { it.copy(autoplayNext = true) }
            val item = MediaItem("tt900", MediaType.SERIES, "tt900", imdbId = "tt900", origin = Origin("tmdb"))
            val episodes = (1..2).map { Episode("tt900:1:$it", 1, it, "E$it") }
            val first = SourcesModel(item, episodes[0]).also { it.load() }.sorted.first()
            Player.play(app, PlaybackRequest(item, episodes[0], first, upcoming = listOf(episodes[1])))
            var added = false
            while (true) {
                delay(250)
                val p = RemoteTv.player ?: continue
                if (!added && p.started && p.positionMs > 1000) { added = true; p.loadAddonSubtitle(Subtitle("late", "$site/late.srt", "eng")) }
                Log.i("TOGETHER", "{\"ep\": ${episodes.indexOf(p.request.episode) + 1}, \"at\": ${p.positionMs}, \"of\": ${p.durationMs}, \"started\": ${p.started}, \"paused\": ${p.paused}, \"waits\": ${p.buffering}, \"delay\": ${p.subtitleDelay}, \"lining\": \"${p.subtitleSync.state}\", \"error\": ${p.error != null}}")
            }
        } catch (e: Exception) { Log.e("TOGETHER", "failed", e) }
    }
}
