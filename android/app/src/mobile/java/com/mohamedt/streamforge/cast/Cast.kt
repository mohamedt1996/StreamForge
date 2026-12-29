package com.mohamedt.streamforge.cast

import android.content.Context
import android.net.Uri
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.mediarouter.media.MediaRouteSelector
import androidx.mediarouter.media.MediaRouter
import com.google.android.gms.cast.CastMediaControlIntent
import com.google.android.gms.cast.MediaInfo
import com.google.android.gms.cast.MediaLoadRequestData
import com.google.android.gms.cast.MediaMetadata
import com.google.android.gms.cast.MediaSeekOptions
import com.google.android.gms.cast.MediaStatus
import com.google.android.gms.cast.framework.CastContext
import com.google.android.gms.cast.framework.CastOptions
import com.google.android.gms.cast.framework.CastSession
import com.google.android.gms.cast.framework.OptionsProvider
import com.google.android.gms.cast.framework.SessionManagerListener
import com.google.android.gms.cast.framework.SessionProvider
import com.google.android.gms.cast.framework.media.CastMediaOptions
import com.google.android.gms.cast.framework.media.NotificationOptions
import com.google.android.gms.cast.framework.media.RemoteMediaClient
import com.google.android.gms.common.images.WebImage
import com.mohamedt.streamforge.MainActivity
import com.mohamedt.streamforge.library.Library
import com.mohamedt.streamforge.player.PlaybackRequest
import java.util.concurrent.Executors

/** Named in the manifest; the Cast SDK creates it. Uses Google's own player on the Chromecast. */
class CastSetup : OptionsProvider {
    override fun getCastOptions(context: Context): CastOptions = CastOptions.Builder()
        .setReceiverApplicationId(CastMediaControlIntent.DEFAULT_MEDIA_RECEIVER_APPLICATION_ID)
        .setCastMediaOptions(CastMediaOptions.Builder()
            .setNotificationOptions(NotificationOptions.Builder().setTargetActivityClassName(MainActivity::class.java.name).build())
            .build())
        .build()

    override fun getAdditionalSessionProviders(context: Context): List<SessionProvider>? = null
}

data class CastDevice(val id: String, val name: String)

/** Plays films and episodes on a Chromecast; the phone becomes the remote. */
object Cast {
    const val supported = true

    var devices by mutableStateOf<List<CastDevice>>(emptyList()); private set
    /** The Chromecast in use. */
    var device by mutableStateOf<String?>(null); private set
    var title by mutableStateOf<String?>(null); private set
    var positionMs by mutableStateOf(0L); private set
    var durationMs by mutableStateOf(0L); private set
    var paused by mutableStateOf(false); private set
    var connecting by mutableStateOf(false); private set
    var error by mutableStateOf<String?>(null); private set

    private class Pending(val request: PlaybackRequest, val url: String, val startMs: Long)
    private var pending: Pending? = null
    private var request: PlaybackRequest? = null
    private var router: MediaRouter? = null
    private var cast: CastContext? = null
    private var client: RemoteMediaClient? = null
    private var lastSaved = 0L
    private val selector = MediaRouteSelector.Builder()
        .addControlCategory(CastMediaControlIntent.categoryForCast(CastMediaControlIntent.DEFAULT_MEDIA_RECEIVER_APPLICATION_ID)).build()

    /** Phones without Google Play services simply find no device. */
    fun start(context: Context) {
        if (router != null) return
        val app = context.applicationContext
        router = MediaRouter.getInstance(app)
        runCatching {
            CastContext.getSharedInstance(app, Executors.newSingleThreadExecutor()).addOnSuccessListener { c ->
                cast = c
                c.sessionManager.addSessionManagerListener(sessions, CastSession::class.java)
                // Still playing from before the app was closed.
                c.sessionManager.currentCastSession?.let { attach(it) }
            }
        }
    }

    private val routes = object : MediaRouter.Callback() {
        override fun onRouteAdded(router: MediaRouter, route: MediaRouter.RouteInfo) = list()
        override fun onRouteRemoved(router: MediaRouter, route: MediaRouter.RouteInfo) = list()
        override fun onRouteChanged(router: MediaRouter, route: MediaRouter.RouteInfo) = list()
    }

    /** Looks for devices only while the list is on screen. */
    fun scan(on: Boolean) {
        val r = router ?: return
        if (on) {
            error = null
            r.addCallback(selector, routes, MediaRouter.CALLBACK_FLAG_REQUEST_DISCOVERY or MediaRouter.CALLBACK_FLAG_PERFORM_ACTIVE_SCAN)
            list()
        } else {
            r.removeCallback(routes)
        }
    }

    private fun list() {
        devices = router?.routes.orEmpty().filter { it.isEnabled && !it.isDefault && it.matchesSelector(selector) }.map { CastDevice(it.id, it.name) }
    }

    /** Why this can't be cast, or null when it can be tried. */
    fun obstacle(url: String?, headers: Map<String, String>): String? {
        val uri = url?.let { Uri.parse(it) } ?: return "Wait until playback has started."
        return when {
            uri.scheme != "http" && uri.scheme != "https" -> "Downloaded files play on this device only."
            uri.host == "127.0.0.1" || uri.host == "localhost" -> "This torrent runs on your phone, where a Chromecast can't reach it."
            headers.isNotEmpty() -> "This source needs sign-in details that a Chromecast can't send."
            uri.path.orEmpty().endsWith(".ts") -> "Chromecast can't play this format."
            else -> null
        }
    }

    fun play(device: CastDevice, request: PlaybackRequest, url: String, startMs: Long) {
        error = null
        connecting = true
        pending = Pending(request, url, startMs)
        val session = cast?.sessionManager?.currentCastSession
        if (session != null && session.isConnected && session.castDevice?.friendlyName == device.name) { attach(session); load(session); return }
        val route = router?.routes?.firstOrNull { it.id == device.id }
        if (cast == null || route == null) return fail("Can't reach ${device.name}.")
        router?.selectRoute(route)
    }

    private fun fail(message: String) {
        error = message
        connecting = false
        pending = null
    }

    private fun load(session: CastSession) {
        val p = pending ?: return
        val remote = session.remoteMediaClient ?: return fail("Can't reach ${session.castDevice?.friendlyName ?: "the Chromecast"}.")
        val item = p.request.item
        val episode = p.request.episode
        val meta = MediaMetadata(if (episode != null) MediaMetadata.MEDIA_TYPE_TV_SHOW else MediaMetadata.MEDIA_TYPE_MOVIE).apply {
            putString(MediaMetadata.KEY_TITLE, item.title)
            episode?.let { putString(MediaMetadata.KEY_SUBTITLE, "${it.code} ${it.title}") }
            (item.poster ?: item.backdrop)?.let { addImage(WebImage(Uri.parse(it))) }
        }
        val info = MediaInfo.Builder(p.url).setStreamType(MediaInfo.STREAM_TYPE_BUFFERED).setContentType(contentType(p.url)).setMetadata(meta).build()
        remote.load(MediaLoadRequestData.Builder().setMediaInfo(info).setAutoplay(true).setCurrentTime(p.startMs).build()).setResultCallback { result ->
            if (pending !== p) return@setResultCallback
            if (!result.status.isSuccess) {
                fail("The Chromecast couldn't play this format. Try another source.")
                stop()
                return@setResultCallback
            }
            pending = null
            connecting = false
            request = p.request
            lastSaved = 0L
            title = item.title
        }
    }

    private fun contentType(url: String): String = when (Uri.parse(url).path.orEmpty().substringAfterLast('.', "").lowercase()) {
        "m3u8" -> "application/x-mpegurl"
        "webm" -> "video/webm"
        "mkv" -> "video/x-matroska"
        else -> "video/mp4"
    }

    fun togglePause() { client?.togglePlayback() }
    fun seekBy(ms: Long) {
        val to = (positionMs + ms).coerceIn(0, maxOf(0, durationMs - 1_000))
        client?.seek(MediaSeekOptions.Builder().setPosition(to).build())
        positionMs = to
    }
    fun stop() { cast?.sessionManager?.endCurrentSession(true) }

    private val progress = RemoteMediaClient.ProgressListener { position, duration ->
        positionMs = position
        durationMs = duration
        if (kotlin.math.abs(position - lastSaved) >= 10_000) save()
    }

    private fun save() {
        val r = request ?: return
        lastSaved = positionMs
        if (durationMs > 0) Library.updateProgress(r.item, r.episode, positionMs, durationMs)
    }

    private val status = object : RemoteMediaClient.Callback() {
        override fun onStatusUpdated() {
            val c = client ?: return
            paused = c.isPaused
            c.mediaInfo?.metadata?.getString(MediaMetadata.KEY_TITLE)?.let { title = it }
            if (c.playerState != MediaStatus.PLAYER_STATE_IDLE || pending != null) return
            when (c.idleReason) {
                MediaStatus.IDLE_REASON_FINISHED -> {
                    request?.let { Library.updateProgress(it.item, it.episode, durationMs, durationMs) }
                    request = null
                    stop()
                }
                MediaStatus.IDLE_REASON_ERROR -> {
                    save()
                    request = null
                    stop()
                    error = "The Chromecast couldn't play this format. Try another source."
                }
            }
        }
    }

    private fun attach(session: CastSession) {
        detach()
        device = session.castDevice?.friendlyName ?: "Chromecast"
        client = session.remoteMediaClient?.also {
            it.registerCallback(status)
            it.addProgressListener(progress, 1_000)
        }
        status.onStatusUpdated()
    }

    private fun detach() {
        client?.unregisterCallback(status)
        client?.removeProgressListener(progress)
        client = null
        device = null
        title = null
    }

    private fun ended() {
        save()
        request = null
        detach()
        connecting = false
    }

    private val sessions = object : SessionManagerListener<CastSession> {
        override fun onSessionStarted(session: CastSession, id: String) { attach(session); load(session) }
        override fun onSessionResumed(session: CastSession, wasSuspended: Boolean) = attach(session)
        override fun onSessionStartFailed(session: CastSession, code: Int) = fail("Can't connect to the Chromecast.")
        override fun onSessionResumeFailed(session: CastSession, code: Int) = ended()
        override fun onSessionEnded(session: CastSession, code: Int) = ended()
        override fun onSessionEnding(session: CastSession) = Unit
        override fun onSessionStarting(session: CastSession) = Unit
        override fun onSessionResuming(session: CastSession, id: String) = Unit
        override fun onSessionSuspended(session: CastSession, reason: Int) = Unit
    }
}
