package com.mohamedt.streamforge.ui

import android.annotation.SuppressLint
import android.content.Context
import android.net.ConnectivityManager
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.webkit.JavascriptInterface
import android.webkit.RenderProcessGoneDetail
import android.webkit.WebChromeClient
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.FrameLayout
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.VolumeOff
import androidx.compose.material.icons.automirrored.filled.VolumeUp
import androidx.compose.material.icons.filled.Replay
import androidx.compose.material3.Icon
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import com.mohamedt.streamforge.core.Settings
import com.mohamedt.streamforge.core.tr
import com.mohamedt.streamforge.library.Profiles
import com.mohamedt.streamforge.metadata.ImdbTrailer
import kotlinx.coroutines.Job
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.launch

// Netflix-style hero trailers: the hero shows its backdrop first; after a short delay (only while
// the hero is on screen, the app is in front and nothing covers it, on an unmetered network
// without Data Saver) a muted trailer fades in over it, edge to edge, with no player chrome.
// It pauses whenever the host says it isn't active and resumes when it is again. At the end it
// fades back to the artwork and offers replay (phones/tablets). Unmuting lasts for the session.
//
// Sources, tried in turn like in the Apple app; any failure is silent and moves on to the next:
//   1. YouTube's own embed page for each trailer id, opened directly with the app's identity as the
//      Referer and driven by a small script (YouTube turned down players wrapped in a local page).
//   2. The same ids in YouTube's iframe player, for a WebView where the embed page doesn't start.
//   3. The trailer on the title's IMDb page.
// They all run in a WebView without controls that takes no touches or focus.

object TrailerPolicy {
    const val START_DELAY_MS = 2500L
    const val FADE_MS = 800
    /** Try the next source when nothing has played after this much on-screen time. */
    const val LOAD_TIMEOUT_MS = 9_000L

    /** Unmuting sticks for the rest of the session (never persisted: a relaunch starts silent). */
    @Volatile
    var sessionPrefersSound = false

    /** No trailers on metered networks (mobile data, hotspots), with Data Saver on or for a kids profile. */
    fun allowsAutoplay(context: Context): Boolean {
        if (!Settings.values.trailerAutoplay || Profiles.kidsMode) return false
        val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager ?: return false
        return runCatching {
            cm.activeNetwork != null && !cm.isActiveNetworkMetered &&
                cm.restrictBackgroundStatus != ConnectivityManager.RESTRICT_BACKGROUND_STATUS_ENABLED
        }.getOrDefault(false)
    }
}

/** A WebView that never takes touches or focus, so the list still scrolls and TV focus is untouched. */
private class TrailerWebView(context: Context) : WebView(context) {
    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(event: MotionEvent): Boolean = false
    override fun dispatchTouchEvent(event: MotionEvent): Boolean = false
}

class TrailerController(private val context: Context) {
    enum class Phase { IDLE, LOADING, PLAYING, ENDED, UNAVAILABLE }

    private sealed interface Source {
        data class Page(val key: String) : Source
        data class Frame(val keys: List<String>) : Source
        data class Imdb(val titleId: String) : Source
    }

    var phase by mutableStateOf(Phase.IDLE)
        private set
    var muted by mutableStateOf(true)
        private set
    var paused by mutableStateOf(false)
        private set
    var webView by mutableStateOf<WebView?>(null)
        private set

    /** True while the video covers the artwork. */
    val revealed: Boolean get() = phase == Phase.PLAYING

    private val main = Handler(Looper.getMainLooper())
    private val scope = MainScope()
    private var lookup: Job? = null
    private var keys: List<String> = emptyList()
    private var imdbId: String? = null
    private var queue: List<Source> = emptyList()
    /** Bumped for every source, so late messages from an earlier page are ignored. */
    private var page = 0
    /** Started from the Trailer button: plays with sound and doesn't ask about autoplay. */
    private var manual = false
    private var isActive = false
    private var generation = 0
    private var startToken = 0
    private var loadingMs = 0L
    private var playingSince = 0L

    /** Trailer ids for the current title, best first, and its IMDb id as the backup. New ones reset everything. */
    fun updateKeys(newKeys: List<String>, imdb: String? = null, delayMs: Long = TrailerPolicy.START_DELAY_MS) {
        val cleaned = newKeys.map { k -> k.filter { it.code < 128 && it.isLetterOrDigit() || it == '-' || it == '_' } }.filter { it.isNotEmpty() }.distinct()
        val title = imdb?.takeIf { it.startsWith("tt") && it.length > 2 && it.drop(2).all { c -> c.isDigit() } }
        if (cleaned == keys && title == imdbId) return
        reset()
        keys = cleaned
        imdbId = title
        scheduleStart(delayMs)
    }

    /** The Trailer button: starts at once, with sound. */
    fun playManually() {
        manual = true
        isActive = true
        if (phase == Phase.IDLE || phase == Phase.UNAVAILABLE) begin()
    }

    fun togglePause() {
        if (phase != Phase.PLAYING) return
        paused = !paused
        js(if (paused) "sfPause()" else "sfPlay()")
    }

    /** Whether the hero is on screen and uncovered. Pauses / resumes. */
    fun updateActive(value: Boolean) {
        if (value == isActive) return
        isActive = value
        if (value) {
            when (phase) {
                Phase.IDLE -> scheduleStart(TrailerPolicy.START_DELAY_MS)
                Phase.LOADING, Phase.PLAYING -> if (!paused) js("sfPlay()")
                Phase.ENDED, Phase.UNAVAILABLE -> Unit
            }
        } else {
            startToken++
            js("sfPause()")
        }
    }

    fun toggleMute() {
        muted = !muted
        if (!manual) TrailerPolicy.sessionPrefersSound = !muted
        js("sfMute($muted)")
    }

    fun replay() {
        if (phase != Phase.ENDED || webView == null) return
        muted = !manual && !TrailerPolicy.sessionPrefersSound
        paused = false
        js("sfMute($muted)")
        loadingMs = 0L
        playingSince = 0L
        phase = Phase.LOADING
        js("sfReplay()")
        if (!isActive) js("sfPause()")
        startMonitor()
    }

    fun release() = reset()

    private fun reset() {
        generation++
        startToken++
        main.removeCallbacksAndMessages(null)
        lookup?.cancel()
        lookup = null
        destroyWeb()
        keys = emptyList()
        imdbId = null
        queue = emptyList()
        paused = false
        loadingMs = 0L
        playingSince = 0L
        phase = Phase.IDLE
    }

    private fun scheduleStart(delayMs: Long) {
        if (!isActive || phase != Phase.IDLE || (keys.isEmpty() && imdbId == null)) return
        val token = ++startToken
        main.postDelayed({
            if (token == startToken && isActive && phase == Phase.IDLE && TrailerPolicy.allowsAutoplay(context)) begin()
        }, delayMs.coerceAtLeast(0L))
    }

    private fun begin() {
        phase = Phase.LOADING
        muted = !manual && !TrailerPolicy.sessionPrefersSound
        queue = keys.take(3).map { Source.Page(it) } + listOfNotNull(
            keys.take(4).takeIf { it.isNotEmpty() }?.let { Source.Frame(it) }, imdbId?.let { Source.Imdb(it) })
        advance()
        startMonitor()
    }

    /** Opens the next source, or stays on the artwork quietly. */
    private fun advance() {
        destroyWeb()
        loadingMs = 0L
        playingSince = 0L
        val next = queue.firstOrNull()
        if (next == null) {
            phase = Phase.UNAVAILABLE
            return
        }
        queue = queue.drop(1)
        when (next) {
            is Source.Page -> open { it.loadUrl(embedUrl(next.key), mapOf("Referer" to "$APP_ORIGIN/")) }
            // The page must identify the app, not YouTube: YouTube documents https://<application id>.
            is Source.Frame -> open { it.loadDataWithBaseURL("$APP_ORIGIN/", trailerHtml(next.keys, muted), "text/html", "utf-8", null) }
            is Source.Imdb -> {
                val current = page
                lookup = scope.launch {
                    val video = ImdbTrailer.videoId(next.titleId)
                    if (current != page || phase != Phase.LOADING) return@launch
                    if (video == null) advance() else open { it.loadUrl("https://www.imdb.com/video/embed/$video/") }
                }
            }
        }
    }

    @SuppressLint("SetJavaScriptEnabled")
    private fun open(load: (WebView) -> Unit) {
        // Some TV boxes ship without a working WebView: stay on the artwork quietly.
        val web: WebView = try {
            TrailerWebView(context)
        } catch (_: Throwable) {
            queue = emptyList()
            phase = Phase.UNAVAILABLE
            return
        }
        web.settings.javaScriptEnabled = true
        web.settings.domStorageEnabled = true
        web.settings.mediaPlaybackRequiresUserGesture = false
        web.setBackgroundColor(android.graphics.Color.TRANSPARENT)
        web.isVerticalScrollBarEnabled = false
        web.isHorizontalScrollBarEnabled = false
        web.isFocusable = false
        web.isFocusableInTouchMode = false
        web.descendantFocusability = ViewGroup.FOCUS_BLOCK_DESCENDANTS
        web.importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
        web.webChromeClient = WebChromeClient()
        web.webViewClient = object : WebViewClient() {
            // Both moments: the first is early enough to mute, the second is certain to have a page.
            override fun onPageCommitVisible(view: WebView, url: String?) = drive(view, url)
            override fun onPageFinished(view: WebView, url: String?) = drive(view, url)

            override fun onReceivedError(view: WebView, request: WebResourceRequest, error: WebResourceError) {
                if (request.isForMainFrame) failed(view)
            }

            override fun onReceivedHttpError(view: WebView, request: WebResourceRequest, response: WebResourceResponse) {
                if (request.isForMainFrame) failed(view)
            }

            /** The WebView's process was killed (low memory): drop it instead of taking the app down. */
            override fun onRenderProcessGone(view: WebView, detail: RenderProcessGoneDetail): Boolean {
                if (view === webView) {
                    queue = emptyList()
                    giveUp()
                }
                return true
            }
        }
        web.addJavascriptInterface(Bridge(++page), "SFTrailer")
        webView = web
        load(web)
        if (!isActive) js("sfPause()")
    }

    private fun drive(view: WebView, url: String?) {
        if (view !== webView || url == null || url.startsWith(APP_ORIGIN) || url == "about:blank") return
        view.evaluateJavascript(pageScript(muted, isActive && !paused), null)
    }

    private fun failed(view: WebView) {
        main.post { if (view === webView && phase == Phase.LOADING) advance() }
    }

    /** Called by the page's script on a binder thread; hops to the main thread. */
    private inner class Bridge(private val from: Int) {
        @JavascriptInterface
        fun post(message: String) {
            main.post { if (from == page) onEvent(message) }
        }
    }

    private fun onEvent(message: String) {
        when (message) {
            "playing" -> {
                if (phase == Phase.LOADING && playingSince == 0L) playingSince = SystemClock.uptimeMillis()
                if (!isActive) js("sfPause()")
            }
            "ended" -> if (phase == Phase.LOADING || phase == Phase.PLAYING) finish()
            "failed" -> when (phase) {
                Phase.LOADING -> advance()
                Phase.PLAYING -> finish()
                else -> Unit
            }
        }
    }

    /** Reveals the video a moment after YouTube reports playing (its title overlay is gone by then) and enforces the load timeout. */
    private fun startMonitor() {
        val gen = generation
        main.postDelayed(object : Runnable {
            override fun run() {
                if (gen != generation || phase != Phase.LOADING) return
                if (isActive) loadingMs += 250
                if (playingSince > 0L && SystemClock.uptimeMillis() - playingSince > 1000) {
                    phase = Phase.PLAYING
                    return
                }
                if (loadingMs > TrailerPolicy.LOAD_TIMEOUT_MS) {
                    advance()
                    if (phase != Phase.LOADING) return
                }
                main.postDelayed(this, 250)
            }
        }, 250)
    }

    private fun finish() {
        phase = Phase.ENDED
        js("sfPause()")
    }

    private fun giveUp() {
        destroyWeb()
        phase = Phase.UNAVAILABLE
    }

    private fun js(code: String) {
        webView?.evaluateJavascript("try{$code}catch(e){}", null)
    }

    private fun destroyWeb() {
        page++
        val w = webView ?: return
        webView = null
        runCatching {
            w.evaluateJavascript("try{sfPause()}catch(e){}", null)
            w.removeJavascriptInterface("SFTrailer")
            w.stopLoading()
            (w.parent as? ViewGroup)?.removeView(w)
            w.destroy()
        }
    }
}

/** The app's identity for YouTube's embedded player (fixed, so debug builds match too). */
internal const val APP_ORIGIN = "https://com.mohamedt.streamforge"

private fun embedUrl(key: String) = "https://www.youtube-nocookie.com/embed/$key?autoplay=1&mute=1&controls=0&playsinline=1&rel=0" +
    "&iv_load_policy=3&disablekb=1&fs=0&cc_load_policy=0&modestbranding=1&enablejsapi=1&origin=$APP_ORIGIN&widget_referrer=$APP_ORIGIN"

/**
 * Drives the <video> element of YouTube's embed page or IMDb's (the same script as in the Apple app).
 * Reports `playing` once frames flow, `ended` just before the end, so YouTube's end screen never
 * shows, and `failed` for its error screen or a media error before playback started.
 */
internal fun pageScript(muted: Boolean, active: Boolean): String = """
(function(){
  if(window.__sfTrailer)return;window.__sfTrailer=true;
  var want=$active,muted=$muted,done=false,started=false,failed=false,attached=new WeakSet();
  function post(m){try{window.SFTrailer.post(m);}catch(e){}}
  function videos(){return Array.prototype.slice.call(document.querySelectorAll('video'));}
  function play(v){try{var p=v.play();if(p&&p.catch)p.catch(function(){});}catch(e){}}
  function apply(){videos().forEach(function(v){v.muted=muted;if(want&&!done)play(v);else v.pause();});}
  function fail(){if(failed||started)return;failed=true;post('failed');}
  function playing(v){if(!want||done){v.pause();return;}if(!started){started=true;v.muted=muted;post('playing');}}
  window.sfPlay=function(){want=true;apply();};
  window.sfPause=function(){want=false;apply();};
  window.sfMute=function(m){muted=m;videos().forEach(function(v){v.muted=m;});};
  window.sfReplay=function(){done=false;started=false;want=true;videos().forEach(function(v){try{v.currentTime=0;}catch(e){}});apply();};
  function attach(){
    videos().forEach(function(v){
      if(attached.has(v))return;attached.add(v);
      v.muted=muted;v.setAttribute('playsinline','');
      v.addEventListener('playing',function(){playing(v);});
      v.addEventListener('timeupdate',function(){var d=v.duration,t=v.currentTime;if(started&&!done&&d>1&&t>0&&d-t<0.9){done=true;v.pause();post('ended');}});
      v.addEventListener('ended',function(){if(!done){done=true;post('ended');}});
      v.addEventListener('error',fail);
      if(!v.paused&&v.readyState>2)playing(v);
      else if(want&&!done)play(v);else v.pause();
    });
    var err=document.querySelector('.ytp-error');
    if(err&&err.offsetWidth>0&&err.offsetHeight>0)fail();
  }
  new MutationObserver(attach).observe(document.documentElement,{childList:true,subtree:true});
  attach();
})();
"""

private fun trailerHtml(keys: List<String>, muted: Boolean): String {
    val list = keys.joinToString(",", "[", "]") { "\"" + it + "\"" }
    val mutedJs = if (muted) "true" else "false"
    return """
<!doctype html><html><head>
<meta name="viewport" content="width=device-width,initial-scale=1,maximum-scale=1,user-scalable=no">
<meta name="referrer" content="strict-origin-when-cross-origin">
<style>
html,body{margin:0;padding:0;background:#000;overflow:hidden;width:100%;height:100%;}
#wrap{position:absolute;inset:0;pointer-events:none;}
#wrap iframe,#p{width:100%;height:100%;border:0;pointer-events:none;}
</style></head><body><div id="wrap"><div id="p"></div></div>
<script>
var keys=$list,idx=0,player=null,muted=$mutedJs,want=true,done=false,started=false;
function post(m){try{window.SFTrailer.post(m);}catch(e){}}
if(!keys.length){post('failed');}
function onYouTubeIframeAPIReady(){
  if(!keys.length)return;
  player=new YT.Player('p',{host:'https://www.youtube-nocookie.com',videoId:keys[0],
    playerVars:{autoplay:1,mute:1,controls:0,playsinline:1,modestbranding:1,rel:0,iv_load_policy:3,
                disablekb:1,fs:0,cc_load_policy:0,enablejsapi:1,origin:'$APP_ORIGIN'},
    events:{
      onReady:function(e){if(muted){e.target.mute();}else{e.target.unMute();} if(want){e.target.playVideo();}},
      onStateChange:function(e){
        if(e.data===1){ if(!want){player.pauseVideo();return;} if(!started){started=true;post('playing');} }
        else if(e.data===0){finish();}
      },
      onError:function(){next();}
    }});
}
function next(){idx++;started=false;if(idx<keys.length){player.loadVideoById(keys[idx]);}else{post('failed');}}
function finish(){if(done)return;done=true;try{player.pauseVideo();}catch(e){}post('ended');}
setInterval(function(){try{
  if(!player||!player.getDuration||done||!started)return;
  var d=player.getDuration(),t=player.getCurrentTime();
  if(d>1&&t>0&&d-t<0.9){finish();}
}catch(e){}},250);
function sfPlay(){want=true;if(player&&!done&&player.playVideo)player.playVideo();}
function sfPause(){want=false;if(player&&player.pauseVideo)player.pauseVideo();}
function sfMute(m){muted=m;if(player&&player.mute){if(m){player.mute();}else{player.unMute();}}}
function sfReplay(){if(!player||!player.seekTo)return;done=false;started=false;want=true;player.seekTo(0,true);player.playVideo();}
</script>
<script src="https://www.youtube.com/iframe_api" onerror="post('failed')"></script>
</body></html>
"""
}

@Composable
fun rememberTrailerController(): TrailerController {
    val context = LocalContext.current
    val controller = remember { TrailerController(context) }
    DisposableEffect(controller) { onDispose { controller.release() } }
    return controller
}

/** Lays the page out at 16:9: whole ([fit]), or large enough to cover the space with YouTube's bars cropped away. */
private class TrailerFrame(context: Context, private val fit: Boolean) : FrameLayout(context) {
    override fun onMeasure(widthSpec: Int, heightSpec: Int) {
        val w = MeasureSpec.getSize(widthSpec)
        val h = MeasureSpec.getSize(heightSpec)
        setMeasuredDimension(w, h)
        val height = if (fit) h.toFloat() else maxOf(h.toFloat(), w * 9f / 16f) * 1.18f
        val width = if (fit) w.toFloat() else height * 16f / 9f
        for (i in 0 until childCount) {
            getChildAt(i).measure(MeasureSpec.makeMeasureSpec(width.toInt(), MeasureSpec.EXACTLY), MeasureSpec.makeMeasureSpec(height.toInt(), MeasureSpec.EXACTLY))
        }
    }

    override fun onLayout(changed: Boolean, left: Int, top: Int, right: Int, bottom: Int) {
        for (i in 0 until childCount) {
            val c = getChildAt(i)
            val x = (right - left - c.measuredWidth) / 2
            val y = (bottom - top - c.measuredHeight) / 2
            c.layout(x, y, x + c.measuredWidth, y + c.measuredHeight)
        }
    }
}

/**
 * The video layer: put it over the artwork; it fades in when the trailer plays and out at the end.
 * [fit] shows the whole picture; otherwise it covers the space.
 */
@Composable
fun TrailerSurface(controller: TrailerController, modifier: Modifier = Modifier, fit: Boolean = false) {
    val alpha by animateFloatAsState(if (controller.revealed) 1f else 0f, tween(TrailerPolicy.FADE_MS), label = "trailer-fade")
    val web = controller.webView ?: return
    AndroidView(
        factory = { ctx ->
            TrailerFrame(ctx, fit).apply {
                isFocusable = false
                descendantFocusability = ViewGroup.FOCUS_BLOCK_DESCENDANTS
                importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
                clipChildren = true
            }
        },
        update = { frame ->
            if (web.parent !== frame) {
                (web.parent as? ViewGroup)?.removeView(web)
                frame.removeAllViews()
                frame.addView(web)
            }
            frame.alpha = alpha
        },
        modifier = modifier.clipToBounds(),
    )
}

/** Round mute/unmute button while the trailer plays, replay once it ended. Phones/tablets only (TV focus stays as it was). */
@Composable
fun TrailerButton(controller: TrailerController, modifier: Modifier = Modifier) {
    if (isTv()) return
    val phase = controller.phase
    if (phase != TrailerController.Phase.PLAYING && phase != TrailerController.Phase.ENDED) return
    val playing = phase == TrailerController.Phase.PLAYING
    Box(
        modifier
            .size(38.dp)
            .clip(CircleShape)
            .background(Color.Black.copy(alpha = 0.35f))
            .border(1.dp, Color.White.copy(alpha = 0.7f), CircleShape)
            .clickable { if (playing) controller.toggleMute() else controller.replay() },
        contentAlignment = Alignment.Center,
    ) {
        val icon = when {
            !playing -> Icons.Filled.Replay
            controller.muted -> Icons.AutoMirrored.Filled.VolumeOff
            else -> Icons.AutoMirrored.Filled.VolumeUp
        }
        val label = when {
            !playing -> "Replay trailer"
            controller.muted -> "Unmute trailer"
            else -> "Mute trailer"
        }
        Icon(icon, tr(label), tint = Color.White, modifier = Modifier.size(18.dp))
    }
}
