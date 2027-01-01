package com.mohamedt.streamforge.library

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.mohamedt.streamforge.core.Http
import com.mohamedt.streamforge.core.Store
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.util.UUID
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.ListSerializer
import okhttp3.Call
import okhttp3.Request

/** A piece of live TV saved on this device. */
@Serializable
data class LocalRecording(
    val id: String,
    val title: String,
    val channel: String,
    val icon: String? = null,
    val startedAt: Long,
    val endedAt: Long = 0,
    val bytes: Long = 0,
)

/**
 * Saves a live channel to this device by copying its transport stream to a file. It's a request of its own,
 * so changing the channel doesn't stop it. Works while the app is running; main thread only.
 */
object LiveRecorder {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val serializer = ListSerializer(LocalRecording.serializer())
    private val client by lazy { Http.live.newBuilder().readTimeout(20, TimeUnit.SECONDS).build() }

    var active by mutableStateOf<LocalRecording?>(null); private set
    var recordings by mutableStateOf<List<LocalRecording>>(emptyList()); private set
    /** Why the last recording ended by itself. */
    var notice by mutableStateOf<String?>(null); private set

    private var job: Job? = null
    @Volatile private var call: Call? = null

    private val folder: File get() = Store.file("recordings").apply { mkdirs() }
    fun file(r: LocalRecording): File = File(folder, "${r.id}.ts")

    fun init() {
        val saved = Store.load(serializer, "recordings.json") ?: emptyList()
        // One the system cut off with the app: what was saved until then still plays.
        recordings = saved.map { r -> if (r.endedAt > 0) r else file(r).let { r.copy(endedAt = maxOf(it.lastModified(), r.startedAt + 1), bytes = it.length()) } }
            .filter { it.bytes > 0 && file(it).exists() }
        if (recordings != saved) save()
    }

    /** [headers]: what the channel is asked with. */
    fun start(title: String, channel: String, icon: String?, url: String, headers: Map<String, String> = emptyMap()) {
        if (active != null) return
        notice = null
        if (folder.usableSpace < MIN_FREE) { notice = LOW_SPACE; return }
        val r = LocalRecording(UUID.randomUUID().toString(), title, channel, icon, System.currentTimeMillis())
        active = r
        recordings = listOf(r) + recordings
        save()
        job = scope.launch {
            val reason = withContext(Dispatchers.IO) { copy(r, url, headers) }
            finish(r, reason)
        }
    }

    fun stop() {
        val r = active ?: return
        job?.cancel()
        call?.cancel()
        finish(r, null)
    }

    private fun finish(r: LocalRecording, reason: String?) {
        if (active?.id != r.id) return
        active = null
        notice = reason
        val size = file(r).length()
        if (size == 0L) file(r).delete()
        recordings = recordings.mapNotNull { if (it.id != r.id) it else if (size == 0L) null else r.copy(endedAt = System.currentTimeMillis(), bytes = size) }
        save()
    }

    fun delete(r: LocalRecording) {
        if (active?.id == r.id) stop()
        file(r).delete()
        recordings = recordings.filter { it.id != r.id }
        save()
    }

    private fun save() = Store.save(serializer, recordings, "recordings.json")

    /** Copies until cancelled, or returns why it had to end. A dropped connection is picked up again, at the end of the same file. */
    private suspend fun copy(r: LocalRecording, url: String, headers: Map<String, String>): String? {
        val target = file(r)
        var failures = 0
        FileOutputStream(target, true).use { out ->
            while (true) {
                val before = target.length()
                val problem = try {
                    copyOnce(r, url, headers, target, out)
                } catch (e: IOException) {
                    kotlin.coroutines.coroutineContext.ensureActive()
                    null
                }
                if (problem != null) return problem
                failures = if (target.length() > before) 0 else failures + 1
                if (failures >= 5) return if (target.length() == 0L) "The channel couldn't be recorded." else "Recording stopped: the channel ended."
                delay(2000)
            }
        }
    }

    private suspend fun copyOnce(r: LocalRecording, url: String, headers: Map<String, String>, target: File, out: FileOutputStream): String? {
        val request = client.newCall(Request.Builder().url(url).header("User-Agent", "StreamForge/1.0 (Android)").apply { headers.forEach { (k, v) -> header(k, v) } }.build())
        call = request
        kotlin.coroutines.coroutineContext.ensureActive()
        request.execute().use { response ->
            if (!response.isSuccessful) return null
            val body = response.body ?: return null
            if (body.contentType()?.toString()?.contains("mpegurl", ignoreCase = true) == true) return PLAYLIST
            val input = body.byteStream()
            val buffer = ByteArray(128 * 1024)
            var first = true
            var sinceCheck = Long.MAX_VALUE / 2
            while (true) {
                val n = input.read(buffer)
                kotlin.coroutines.coroutineContext.ensureActive()
                if (n < 0) return null
                if (first && n > 0) {
                    if (buffer[0] == '#'.code.toByte()) return PLAYLIST
                    first = false
                }
                out.write(buffer, 0, n)
                sinceCheck += n
                if (sinceCheck > 4_000_000) {
                    sinceCheck = 0
                    if (target.usableSpace < MIN_FREE) return LOW_SPACE
                    if (System.currentTimeMillis() - r.startedAt > MAX_LENGTH_MS) return "Recording stopped after 6 hours."
                }
            }
        }
    }

    private const val MIN_FREE = 500_000_000L
    private const val MAX_LENGTH_MS = 6 * 3_600_000L
    private const val LOW_SPACE = "Less than 500 MB is free on this device."
    private const val PLAYLIST = "This channel's format can't be recorded on the device."
}
