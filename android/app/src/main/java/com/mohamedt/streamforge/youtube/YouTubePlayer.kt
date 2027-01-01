package com.mohamedt.streamforge.youtube

import android.annotation.SuppressLint
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.view.KeyEvent
import android.view.View
import android.webkit.JavascriptInterface
import android.webkit.RenderProcessGoneDetail
import android.webkit.WebChromeClient
import android.webkit.WebResourceRequest
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.mohamedt.streamforge.core.int
import com.mohamedt.streamforge.core.obj
import com.mohamedt.streamforge.core.parseJson
import com.mohamedt.streamforge.core.str
import com.mohamedt.streamforge.ui.APP_ORIGIN
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonPrimitive

/**
 * YouTube's own embedded player in a WebView, used only through its IFrame API: it lists what a channel or
 * playlist has and plays it, with YouTube's controls, ads and branding as they are. Nothing may cover it, and
 * it never plays while it can't be seen.
 */
class YouTubePlayer(private val context: Context, private val tv: Boolean) {
    /** The videos of [list]; null while YouTube is being asked. */
    var videos by mutableStateOf<List<String>?>(null); private set
    var list by mutableStateOf<String?>(null); private set
    /** The video in the player, by its place in [videos]; -1 before the first one is chosen. */
    var current by mutableIntStateOf(-1); private set
    var playing by mutableStateOf(false); private set
    /** YouTube didn't load at all. */
    var unreachable by mutableStateOf(false); private set
    var web by mutableStateOf<WebView?>(null); private set

    /** A phone's full screen: the view to show on top of everything, null when it ends. */
    var onFullScreen: (View?, WebChromeClient.CustomViewCallback?) -> Unit = { _, _ -> }
    /** The last video of the list is over. */
    var onEnd: () -> Unit = {}

    private val main = Handler(Looper.getMainLooper())
    private var page = 0

    @SuppressLint("SetJavaScriptEnabled")
    fun open(follow: YouTubeFollow) {
        release()
        list = follow.list
        val view = try {
            WebView(context)
        } catch (_: Throwable) { // some TV boxes ship without a working WebView
            unreachable = true
            return
        }
        view.settings.javaScriptEnabled = true
        view.settings.domStorageEnabled = true
        view.settings.mediaPlaybackRequiresUserGesture = false // playing starts from this app's own list
        view.setBackgroundColor(android.graphics.Color.BLACK)
        view.isVerticalScrollBarEnabled = false
        view.isHorizontalScrollBarEnabled = false
        if (tv) passKeys(view, false)
        view.webViewClient = object : WebViewClient() {
            /** Only YouTube's links to itself ("Watch on YouTube") lead away from the page. */
            override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean {
                if (!request.isForMainFrame) return false
                openOutside(context, request.url)
                return true
            }

            /** The WebView's process was killed (low memory): don't take the app down with it. */
            override fun onRenderProcessGone(view: WebView, detail: RenderProcessGoneDetail): Boolean {
                if (view === web) { release(); unreachable = true }
                return true
            }
        }
        view.webChromeClient = object : WebChromeClient() {
            override fun onShowCustomView(view: View, callback: CustomViewCallback) = onFullScreen(view, callback)
            override fun onHideCustomView() = onFullScreen(null, null)
        }
        view.addJavascriptInterface(Bridge(++page), "SFYouTube")
        web = view
        // The page carries the app's identity, which YouTube asks for: https://<application id>.
        view.loadDataWithBaseURL("$APP_ORIGIN/", youTubePage(follow, APP_ORIGIN, fullScreenButton = !tv, post = "SFYouTube.post"), "text/html", "utf-8", null)
    }

    /** Another list in the same player: a channel's uploads or its live streams. */
    fun show(id: String) {
        if (id == list || !YouTubeLink.isPlaylist(id)) return
        list = id
        videos = null
        current = -1
        js("sfList('$id')")
    }

    fun play(index: Int) { current = index; js("sfPlayAt($index)") }
    fun toggle() = js("sfToggle()")
    fun resume() = js("sfPlay()")
    fun pause() = js("sfPause()")
    fun seek(seconds: Int) = js("sfSeek($seconds)")
    fun next() = js("sfStep(1)")
    fun previous() = js("sfStep(-1)")

    // MARK: A remote on YouTube's own buttons

    /** The remote is on the buttons inside YouTube's player: skip an ad, subtitles, quality. */
    var onButtons by mutableStateOf(false); private set

    private fun passKeys(view: WebView, on: Boolean) {
        view.isFocusable = on
        view.isFocusableInTouchMode = on
    }

    fun enterButtons() {
        val view = web ?: return
        onButtons = true
        passKeys(view, true)
        view.requestFocus()
        js("sfFocus()")
        main.postDelayed({ if (onButtons) step(true) }, 150)
    }

    fun leaveButtons() {
        if (!onButtons) return
        onButtons = false
        js("sfBlur()")
        web?.let { it.clearFocus(); passKeys(it, false) }
    }

    /** To the next button of YouTube's, or the one before, as with the Tab key of a keyboard. */
    fun step(forward: Boolean) = press(KeyEvent.KEYCODE_TAB, if (forward) 0 else KeyEvent.META_SHIFT_ON or KeyEvent.META_SHIFT_LEFT_ON)
    fun pressButton() = press(KeyEvent.KEYCODE_ENTER, 0)

    private fun press(code: Int, meta: Int) {
        val view = web ?: return
        val now = android.os.SystemClock.uptimeMillis()
        view.dispatchKeyEvent(KeyEvent(now, now, KeyEvent.ACTION_DOWN, code, 0, meta))
        view.dispatchKeyEvent(KeyEvent(now, now + 30, KeyEvent.ACTION_UP, code, 0, meta))
    }

    // MARK: Life

    fun onStop() {
        pause()
        web?.onPause()
    }

    fun onStart() { web?.onResume() }

    fun release() {
        page++
        val view = web ?: return
        web = null
        videos = null
        current = -1
        playing = false
        onButtons = false
        (view.parent as? android.view.ViewGroup)?.removeView(view)
        view.removeJavascriptInterface("SFYouTube")
        view.stopLoading()
        view.destroy()
    }

    private fun js(code: String) { web?.evaluateJavascript("try{$code}catch(e){}", null) }

    /** Called by the page on a thread of its own. */
    private inner class Bridge(private val from: Int) {
        @JavascriptInterface
        fun post(message: String) { main.post { if (from == page) told(message) } }
    }

    private fun told(message: String) {
        val o = parseJson(message).obj() ?: return
        when (o.str("t")) {
            "list" -> if (o.str("list") == list) {
                videos = (o["ids"] as? JsonArray)?.mapNotNull { (it as? JsonPrimitive)?.content?.takeIf(YouTubeLink::isVideo) } ?: emptyList()
            }
            "state" -> {
                val state = o.int("s")
                playing = state == 1 || state == 3
                // A list goes on by itself. Before something plays, the player's place in the list says nothing.
                if (playing) o.int("i")?.takeIf { it >= 0 }?.let { current = it }
                if (state == 0 && (current < 0 || current >= (videos?.size ?: 0) - 1)) onEnd()
            }
            "failed" -> unreachable = true
        }
    }

    companion object {
        private val own = setOf("youtube.com", "www.youtube.com", "m.youtube.com", "youtu.be", "support.google.com", "policies.google.com", "accounts.google.com")

        /** In the YouTube app, or the browser without it. Only YouTube's own addresses. */
        fun openOutside(context: Context, uri: Uri): Boolean {
            if (uri.scheme != "https" || uri.host !in own) return false
            return runCatching { context.startActivity(Intent(Intent.ACTION_VIEW, uri).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }.isSuccess
        }
    }
}

/**
 * The page around YouTube's player (the same one as in the Apple app). It tells the app, as JSON:
 * list (the ids of a list's videos, empty when it has none), state (YouTube's number, and the place in the list),
 * failed (YouTube didn't load).
 */
internal fun youTubePage(follow: YouTubeFollow, origin: String, fullScreenButton: Boolean, post: String): String {
    require(YouTubeLink.isId(follow.id))
    val list = follow.list
    val video = if (list == null) follow.id else null
    return """
<!doctype html><html><head>
<meta name="viewport" content="width=device-width,initial-scale=1">
<meta name="referrer" content="strict-origin-when-cross-origin">
<style>html,body{margin:0;height:100%;background:#000;overflow:hidden}#p{display:block;width:100%;height:100%;border:0}</style>
</head><body><div id="p"></div>
<script>
var player=null,api=false,ready=false,loaded=false,round=0,list='${list ?: ""}',video='${video ?: ""}',timer=null,left=0;
function post(m){try{$post(JSON.stringify(m));}catch(e){}}
function onYouTubeIframeAPIReady(){api=true;make();}
function make(){
  var mine=++round,vars={playsinline:1,enablejsapi:1,fs:${if (fullScreenButton) 1 else 0},origin:'$origin',widget_referrer:'$origin/'};
  ready=false;
  if(list){vars.listType='playlist';vars.list=list;}
  var o={width:'100%',height:'100%',playerVars:vars,events:{
    onReady:function(){if(mine===round){ready=loaded=true;ask();}},
    onStateChange:function(e){if(mine===round)post({t:'state',s:e.data,i:video?0:player.getPlaylistIndex()});},
    onError:function(){left=Math.min(left,8);}
  }};
  if(video)o.videoId=video;
  player=new YT.Player('p',o);
}
function tell(ids){clearInterval(timer);post({t:'list',list:list||null,ids:ids});}
function ask(){
  if(video){tell([video]);return;}
  left=40;clearInterval(timer);
  timer=setInterval(function(){
    var ids=(player.getPlaylist&&player.getPlaylist())||[];
    if(ids.length||--left<0)tell(ids);
  },250);
}
// A new player for another list: after cuePlaylist, getPlaylist goes on naming the videos of the list before.
function sfList(id){
  list=id;
  if(!api)return;
  clearInterval(timer);player.destroy();
  if(!document.getElementById('p')){var d=document.createElement('div');d.id='p';document.body.insertBefore(d,document.body.firstChild);}
  make();
}
function sfPlayAt(i){if(!ready)return;if(video)player.playVideo();else player.playVideoAt(i);}
function sfPlay(){if(ready)player.playVideo();}
function sfPause(){if(ready)player.pauseVideo();}
function sfToggle(){if(!ready)return;var s=player.getPlayerState();if(s===1||s===3)player.pauseVideo();else player.playVideo();}
function sfSeek(d){if(ready)player.seekTo(Math.max(0,player.getCurrentTime()+d),true);}
function sfStep(d){if(ready&&!video){if(d>0)player.nextVideo();else player.previousVideo();}}
function sfFocus(){document.getElementById('p').focus();}
function sfBlur(){document.getElementById('p').blur();window.focus();}
setTimeout(function(){if(!loaded)post({t:'failed'});},20000);
</script>
<script src="https://www.youtube.com/iframe_api" onerror="post({t:'failed'})"></script>
</body></html>
"""
}
