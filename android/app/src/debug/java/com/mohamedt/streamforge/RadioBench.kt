package com.mohamedt.streamforge

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.util.Log
import com.mohamedt.streamforge.core.MediaItem
import com.mohamedt.streamforge.core.MediaType
import com.mohamedt.streamforge.core.Origin
import com.mohamedt.streamforge.library.Library
import com.mohamedt.streamforge.player.PlaybackRequest
import com.mohamedt.streamforge.player.PlaybackSource
import com.mohamedt.streamforge.player.Player
import com.mohamedt.streamforge.player.SourceKind
import com.mohamedt.streamforge.radio.RadioDirectory
import com.mohamedt.streamforge.radio.RadioPlayer
import com.mohamedt.streamforge.radio.RadioQuery
import com.mohamedt.streamforge.radio.RadioStation
import com.mohamedt.streamforge.remote.RemotePlace
import com.mohamedt.streamforge.remote.RemoteTv
import com.mohamedt.streamforge.ui.Screen
import com.mohamedt.streamforge.ui.Tab
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/** For the bench only: says what the radio does and plays what the bench asks for. */
class RadioBench : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val p = RadioPlayer
        when (intent.action) {
            "play" -> p.play(context, station(intent))
            "favorite" -> Library.toggleFavorite(station(intent))
            "resume" -> p.resume()
            "stop" -> p.stop()
            "page" -> RemoteTv.place = RemotePlace(Tab.LIVE, Screen.Radio)
            "home" -> RemoteTv.place = RemotePlace(Tab.HOME)
            "video" -> Player.play(context, PlaybackRequest(MediaItem("torrent:x", MediaType.OTHER, "Clip", origin = Origin("tmdb")),
                source = PlaybackSource("x", SourceKind.Direct(intent.getStringExtra("url")!!), "Clip", provider = "Bench")))
            "sample" -> sample(context)
        }
        resultData = listOf(p.station?.name, if (p.playing) "playing" else "silent", if (p.waiting) "waiting" else "heard", "error=${p.error}", "song=${p.song}",
            "list=${p.list.joinToString(",") { it.name }}", "favorites=${Library.favoriteRadio.size}").joinToString("|")
    }

    private fun station(i: Intent) = RadioStation(i.getStringExtra("id") ?: "bench", i.getStringExtra("name") ?: "Bench", i.getStringExtra("url")!!, country = i.getStringExtra("country"))

    private fun sample(context: Context) = CoroutineScope(Dispatchers.Main).launch {
        var played = 0
        var all = 0
        for ((kind, query) in listOf("egypt" to RadioQuery(country = "EG"), "arabic" to RadioQuery(language = "arabic"), "world" to RadioQuery(), "quran" to RadioQuery(genre = "quran"))) {
            val list = runCatching { RadioDirectory.search(query) }.onFailure { Log.i("RadioBench", "FAILED $kind $it") }.getOrNull().orEmpty().take(12)
            for (s in list) {
                all++
                RadioPlayer.play(context, s, list)
                var ms = 0
                while (ms < 30_000 && RadioPlayer.waiting) { delay(250); ms += 250 }
                val ok = RadioPlayer.playing && !RadioPlayer.waiting
                if (ok) { played++; delay(2500) }
                Log.i("RadioBench", "SAMPLE $kind ${if (ok) "OK" else "NO"} ${ms}ms ${s.name} [${s.codec}] song=${RadioPlayer.song} error=${RadioPlayer.error}")
            }
        }
        RadioPlayer.stop()
        Log.i("RadioBench", "SAMPLE DONE $played of $all")
    }
}
