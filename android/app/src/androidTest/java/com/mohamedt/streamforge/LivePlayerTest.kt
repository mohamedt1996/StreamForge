package com.mohamedt.streamforge

import android.util.Log
import androidx.test.platform.app.InstrumentationRegistry
import com.mohamedt.streamforge.core.Http
import com.mohamedt.streamforge.player.HlsMaster
import com.mohamedt.streamforge.player.LiveCheck
import com.mohamedt.streamforge.player.LivePlan
import com.mohamedt.streamforge.player.LiveTuner
import dev.jdtech.mpv.MPVLib
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import okhttp3.Request
import org.junit.Assert.assertTrue
import org.junit.Test

/** Opens every test channel with the app's real player library, the way the app does. Needs scripts/formats/site.py. */
class LivePlayerTest {
    private val site = "http://10.0.2.2:8099/"
    private val context get() = InstrumentationRegistry.getInstrumentation().targetContext

    private fun play(plan: LivePlan, seconds: Int = 14): String? {
        val lib = MPVLib.create(context) ?: return "no player"
        val ends = AtomicInteger(); val starts = AtomicInteger()
        try {
            for ((k, v) in listOf("vo" to "null", "ao" to "null", "idle" to "yes", "hwdec" to "no", "cache" to "yes", "network-timeout" to "30", "keep-open" to "yes", "tls-verify" to "no",
                "cache-pause-initial" to "yes", "demuxer-readahead-secs" to "4", "user-agent" to "StreamForge/1.0 (Android; mpv)",
                "stream-lavf-o" to "reconnect=1,reconnect_streamed=1,reconnect_on_network_error=1,reconnect_delay_max=6")) lib.setOptionString(k, v)
            lib.init()
            lib.addObserver(object : MPVLib.EventObserver {
                override fun eventProperty(property: String) {}
                override fun eventProperty(property: String, value: Long) {}
                override fun eventProperty(property: String, value: Double) {}
                override fun eventProperty(property: String, value: Boolean) {}
                override fun eventProperty(property: String, value: String) {}
                override fun event(eventId: Int) { if (eventId == MPVLib.MpvEvent.MPV_EVENT_END_FILE) ends.incrementAndGet(); if (eventId == MPVLib.MpvEvent.MPV_EVENT_START_FILE) starts.incrementAndGet() }
            })
            // As Mpv.load does.
            lib.setPropertyString("http-proxy", com.mohamedt.streamforge.core.ControlD.playerProxy)
            if (plan.headers.isEmpty()) lib.command(arrayOf("change-list", "http-header-fields", "clr", "")) else lib.setPropertyString("http-header-fields", plan.headers.entries.joinToString(",") { "${it.key}: ${it.value.replace(",", "\\,")}" })
            lib.setPropertyString("demuxer-lavf-o", if (plan.ownList) LiveTuner.LIST_OPTIONS else "")
            lib.setPropertyString("demuxer", if (plan.ownList) "lavf" else "")
            lib.setPropertyString("hls-bitrate", plan.limit?.toString() ?: "max")
            lib.command(arrayOf("loadfile", plan.url, "replace"))
            val until = System.currentTimeMillis() + seconds * 1000
            while (System.currentTimeMillis() < until) {
                Thread.sleep(100)
                if ((lib.getPropertyDouble("time-pos") ?: 0.0) > 0.3) return null
                if (plan.ownList && ends.get() > 0) return "didn't open"
                if (ends.get() > 0) { val n = starts.get(); Thread.sleep(1500); if ((lib.getPropertyDouble("time-pos") ?: 0.0) > 0.3) return null; if (starts.get() == n && ends.get() >= n) return "didn't open" }
            }
            return "nothing shown"
        } finally {
            lib.destroy()
        }
    }

    private fun opened(address: String, channel: Long): LivePlan {
        val plain = LivePlan(address, channel = channel)
        if ("/master/" !in address) return plain
        val text = Http.client.newCall(Request.Builder().url(address).build()).execute().use { it.body.string() }
        val master = (HlsMaster.parse(text, address) as? HlsMaster.Found.Master)?.master ?: return plain
        return LiveTuner.open(plain.copy(master = master, slow = true, headers = if ("cookie" in address) mapOf("Cookie" to "pass=1") else emptyMap()), master.choose(4_000_000.0)) ?: plain
    }

    private fun label(p: LivePlan) = if (p.whole) "all" else if (!p.ownList) "as it is" else "${p.master?.variants?.get(p.index)?.height}p"

    @Test fun everyChannel() = runBlocking {
        withContext(Dispatchers.IO) { com.mohamedt.streamforge.core.ControlD.enable("p2") }
        val lines = withContext(Dispatchers.IO) { Http.client.newCall(Request.Builder().url(site + "channels.txt").build()).execute().use { it.body.string() } }.trim().lines()
        for ((i, line) in lines.withIndex()) {
            val (kind, name, path) = line.split(' ')
            var plan = opened(site + path, i.toLong())
            val tried = mutableListOf(label(plan))
            var finding: LiveCheck.Finding? = null
            var said = play(plan)
            while (said != null && plan.ownList) {
                val (next, why) = LiveTuner.another(plan)
                if (finding == null && !why.isFine) finding = why
                plan = next
                tried += label(plan)
                said = play(plan)
            }
            if (said != null && finding == null) finding = LiveTuner.why(plan)
            Log.i("LIVE", "$kind $name: ${if (said == null) "PLAYS" else "no ($said)"} by ${tried.joinToString(" > ")}${finding?.let { ", ${it.step} ${it.answer}" }.orEmpty()}")
        }
        assertTrue(lines.isNotEmpty())
    }
}
