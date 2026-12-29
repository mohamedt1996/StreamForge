package com.mohamedt.streamforge.library

import android.app.DownloadManager
import android.content.Context
import android.net.Uri
import android.os.Environment
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.mohamedt.streamforge.BuildConfig
import com.mohamedt.streamforge.core.Episode
import com.mohamedt.streamforge.core.MediaItem
import com.mohamedt.streamforge.core.Settings
import com.mohamedt.streamforge.core.Store
import com.mohamedt.streamforge.player.PlaybackSource
import com.mohamedt.streamforge.player.SourceKind
import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.ListSerializer

@Serializable
data class Download(
    /** Same key as the Library, so a downloaded title resumes where the streamed one stopped. */
    val key: String,
    val item: MediaItem,
    val episode: Episode? = null,
    val url: String,
    val headers: Map<String, String> = emptyMap(),
    val systemId: Long,
    /** Set once the file is complete. */
    val path: String? = null,
    val size: Long = 0,
    val addedAt: Long,
)

/** How far an unfinished download is. */
data class DownloadState(val bytes: Long, val total: Long, val waiting: Boolean, val error: String?) {
    val fraction: Float get() = if (total > 0) (bytes.toFloat() / total).coerceIn(0f, 1f) else 0f
}

/**
 * Films and episodes saved for offline viewing (phones and tablets). Android's own download service does
 * the work: it carries on while the app is closed, resumes after a lost connection and shows a notification.
 */
object Downloads {
    private const val FILE = "downloads.json"
    private val extensions = setOf("mkv", "mp4", "m4v", "avi", "mov", "ts", "webm", "mpg", "mpeg", "wmv", "flv")
    val supported = !BuildConfig.TV_BUILD

    var all by mutableStateOf(if (supported) Store.load(ListSerializer(Download.serializer()), FILE) ?: emptyList() else emptyList())
        private set
    var states by mutableStateOf<Map<String, DownloadState>>(emptyMap())
        private set

    private fun save(list: List<Download>) {
        all = list
        Store.save(ListSerializer(Download.serializer()), list, FILE)
    }

    fun find(item: MediaItem, episode: Episode?): Download? = Library.key(item, episode).let { k -> all.firstOrNull { it.key == k } }

    /** Plain files only: torrents need the engine running, and playlists aren't one file. */
    fun canDownload(source: PlaybackSource): Boolean {
        val url = (source.kind as? SourceKind.Direct)?.url?.substringBefore('?')?.lowercase() ?: return false
        return url.startsWith("http") && !url.endsWith(".m3u8") && !url.endsWith(".m3u") && !url.endsWith(".mpd")
    }

    /** The file to play instead of streaming, when the title was downloaded. */
    fun source(item: MediaItem, episode: Episode?): PlaybackSource? {
        val d = find(item, episode) ?: return null
        val path = d.path?.takeIf { File(it).exists() } ?: return null
        return PlaybackSource("download:${d.key}", SourceKind.Direct(path), item.title, provider = "Downloaded", cached = true)
    }

    /** Null when it started, otherwise why it didn't. */
    fun start(context: Context, item: MediaItem, episode: Episode?, source: PlaybackSource): String? {
        val direct = source.kind as? SourceKind.Direct ?: return "This source can't be downloaded"
        find(item, episode)?.let { remove(context, it) }
        return enqueue(context, Download(Library.key(item, episode), item, episode, direct.url, direct.headers, 0, addedAt = System.currentTimeMillis()))
    }

    fun retry(context: Context, d: Download): String? {
        remove(context, d)
        return enqueue(context, d.copy(path = null, size = 0))
    }

    private fun enqueue(context: Context, d: Download): String? = try {
        val ext = d.url.substringBefore('?').substringAfterLast('.', "").lowercase().takeIf { it in extensions } ?: d.episode?.ext ?: "mkv"
        val name = d.key.map { if (it.isLetterOrDigit() && it.code < 128) it else '_' }.joinToString("").takeLast(100) + "." + ext
        val request = DownloadManager.Request(Uri.parse(d.url))
            .setTitle(listOfNotNull(d.item.title, d.episode?.code).joinToString(" "))
            .setDescription("StreamForge")
            .setNotificationVisibility(DownloadManager.Request.VISIBILITY_VISIBLE_NOTIFY_COMPLETED)
            .setAllowedOverMetered(!Settings.values.downloadWifiOnly)
            .setDestinationInExternalFilesDir(context, Environment.DIRECTORY_DOWNLOADS, name)
        if (d.headers.keys.none { it.equals("User-Agent", true) }) request.addRequestHeader("User-Agent", Settings.values.userAgent.ifEmpty { "StreamForge/1.0 (Android)" })
        d.headers.forEach { (k, v) -> request.addRequestHeader(k, v) }
        val id = manager(context).enqueue(request)
        states = states - d.key
        save(all + d.copy(systemId = id))
        null
    } catch (e: Exception) {
        e.message ?: "Couldn't start the download"
    }

    /** Also deletes the file. */
    fun remove(context: Context, d: Download) {
        runCatching { manager(context).remove(d.systemId) }
        d.path?.let { runCatching { File(it).delete() } }
        states = states - d.key
        save(all.filter { it.key != d.key })
    }

    private fun manager(context: Context) = context.getSystemService(DownloadManager::class.java)

    val busy: Boolean get() = all.any { it.path == null && states[it.key]?.error == null }

    /** Reads the progress of everything unfinished. */
    suspend fun refresh(context: Context) {
        val open = all.filter { it.path == null }
        if (open.isEmpty()) return
        val done = HashMap<Long, Pair<String, Long>>()
        val found = withContext(Dispatchers.IO) {
            val result = HashMap<Long, DownloadState>()
            runCatching {
                manager(context).query(DownloadManager.Query().setFilterById(*open.map { it.systemId }.toLongArray()))?.use { c ->
                    while (c.moveToNext()) {
                        val id = c.getLong(c.getColumnIndexOrThrow(DownloadManager.COLUMN_ID))
                        val bytes = c.getLong(c.getColumnIndexOrThrow(DownloadManager.COLUMN_BYTES_DOWNLOADED_SO_FAR))
                        val total = c.getLong(c.getColumnIndexOrThrow(DownloadManager.COLUMN_TOTAL_SIZE_BYTES))
                        val status = c.getInt(c.getColumnIndexOrThrow(DownloadManager.COLUMN_STATUS))
                        val reason = c.getInt(c.getColumnIndexOrThrow(DownloadManager.COLUMN_REASON))
                        val path = c.getString(c.getColumnIndexOrThrow(DownloadManager.COLUMN_LOCAL_URI))?.let { Uri.parse(it).path }
                        if (status == DownloadManager.STATUS_SUCCESSFUL && path != null) done[id] = path to bytes
                        result[id] = DownloadState(bytes, total, status == DownloadManager.STATUS_PENDING || status == DownloadManager.STATUS_PAUSED,
                            if (status == DownloadManager.STATUS_FAILED) reasonText(reason) else null)
                    }
                }
            }.getOrElse { return@withContext null }
            result
        } ?: return
        // Cancelled from the notification or Android's Downloads app: gone there, so it is gone here too.
        val gone = open.filter { it.systemId !in found }.mapTo(HashSet()) { it.systemId }
        if (done.isNotEmpty() || gone.isNotEmpty()) {
            save(all.filter { it.systemId !in gone }.map { d -> done[d.systemId]?.let { (path, size) -> d.copy(path = path, size = size) } ?: d })
        }
        val fresh = open.mapNotNull { d -> found[d.systemId]?.let { d.key to it } }.toMap()
        if (fresh != states) states = fresh
    }

    private fun reasonText(reason: Int): String = when (reason) {
        DownloadManager.ERROR_INSUFFICIENT_SPACE -> "Not enough free storage"
        DownloadManager.ERROR_CANNOT_RESUME -> "The connection was lost and this server can't resume"
        in 400..599 -> "The server answered with error $reason"
        else -> "The download failed"
    }
}
