package com.mohamedt.streamforge.ui.screens

import android.annotation.SuppressLint
import android.app.Activity
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.webkit.JavascriptInterface
import android.webkit.RenderProcessGoneDetail
import android.webkit.ValueCallback
import android.webkit.WebChromeClient
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.imePadding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.viewinterop.AndroidView
import com.mohamedt.streamforge.core.Http
import com.mohamedt.streamforge.core.tr
import com.mohamedt.streamforge.ui.EmptyState
import com.mohamedt.streamforge.ui.Loading
import com.mohamedt.streamforge.ui.Palette
import java.io.IOException
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.JsonPrimitive
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.Request

/** Same scheme, host and port. */
internal fun sameServer(base: HttpUrl?, url: String): Boolean {
    val u = url.toHttpUrlOrNull() ?: return false
    return base != null && u.scheme == base.scheme && u.host == base.host && u.port == base.port
}

/** The address of a file that the page may ask the app to save, or null. */
internal fun dashboardFile(base: String, path: String): String? {
    if (!path.startsWith("/api/admin/backups/") && !path.startsWith("/recordings/")) return null
    val server = base.toHttpUrlOrNull() ?: return null
    return server.resolve(path)?.toString()?.takeIf { sameServer(server, it) }
}

/** Signs the page in before it opens. The sign-in is gone again when the page closes. */
internal fun dashboardDoor(token: String): String {
    // "</script>" in a text would end the script, so no "<" is written as itself.
    val quoted = JsonPrimitive(token).toString().replace("<", "\\u003c")
    return "<!doctype html><html style=\"background:#08070F\"><script>sessionStorage.setItem(\"sf_token\",$quoted);location.replace(\"/\")</script></html>"
}

/** Goes on when the page is closed. */
private val saving = CoroutineScope(SupervisorJob() + Dispatchers.Main)

private fun save(context: Context, address: String, token: String, to: Uri) {
    val app = context.applicationContext
    Toast.makeText(app, tr("Downloading…"), Toast.LENGTH_SHORT).show()
    saving.launch {
        val ok = runCatching {
            withContext(Dispatchers.IO) {
                val client = Http.client.newBuilder().callTimeout(0, TimeUnit.SECONDS).readTimeout(60, TimeUnit.SECONDS).build()
                client.newCall(Request.Builder().url(address).header("Authorization", "Bearer $token").build()).execute().use { r ->
                    if (!r.isSuccessful) throw IOException("HTTP ${r.code}")
                    val out = app.contentResolver.openOutputStream(to) ?: throw IOException("can't write")
                    out.use { r.body.byteStream().copyTo(it) }
                }
            }
        }.isSuccess
        Toast.makeText(app, tr(if (ok) "Saved." else "Couldn't download the file"), Toast.LENGTH_LONG).show()
    }
}

/** What the page can ask of the app (server/PROTOCOL.md §1). Called on a thread of the web view. */
private class DashboardBridge(private val view: WebView, private val base: String, private val onDownload: (String, String) -> Unit) {
    @JavascriptInterface
    fun download(path: String, name: String) {
        val address = dashboardFile(base, path) ?: return
        view.post { onDownload(address, name.replace('/', '-')) }
    }

    @JavascriptInterface
    fun copy(text: String) {
        view.post { (view.context.getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager)?.setPrimaryClip(ClipData.newPlainText("StreamForge", text)) }
    }
}

@SuppressLint("SetJavaScriptEnabled")
@Composable
internal fun DashboardPage(base: String, token: String) {
    val context = LocalContext.current
    var loading by remember { mutableStateOf(true) }
    var error by remember { mutableStateOf<String?>(null) }
    var canGoBack by remember { mutableStateOf(false) }
    var attempt by remember { mutableIntStateOf(0) }
    var web by remember { mutableStateOf<WebView?>(null) }
    var wanted by remember { mutableStateOf<String?>(null) }
    var chosen by remember { mutableStateOf<ValueCallback<Array<Uri>>?>(null) }
    val saver = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/octet-stream")) { uri ->
        wanted?.let { if (uri != null) save(context, it, token, uri) }
        wanted = null
    }
    val opener = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { r ->
        chosen?.onReceiveValue(if (r.resultCode == Activity.RESULT_OK) WebChromeClient.FileChooserParams.parseResult(r.resultCode, r.data) else null)
        chosen = null
    }
    DisposableEffect(Unit) { onDispose { chosen?.onReceiveValue(null) } }
    BackHandler(enabled = canGoBack && error == null) { web?.goBack() }

    Box(Modifier.fillMaxSize().background(Palette.background).imePadding()) {
        key(attempt) {
            AndroidView(modifier = Modifier.fillMaxSize(), factory = { c ->
                WebView(c).apply {
                    web = this
                    setBackgroundColor(android.graphics.Color.TRANSPARENT)
                    settings.javaScriptEnabled = true
                    settings.domStorageEnabled = true
                    settings.allowFileAccess = false
                    settings.allowContentAccess = true // the backup file or playlist someone picks
                    addJavascriptInterface(DashboardBridge(this, base) { address, name -> wanted = address; runCatching { saver.launch(name) } }, "StreamForgeApp")
                    val server = base.toHttpUrlOrNull()
                    webViewClient = object : WebViewClient() {
                        override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean {
                            if (sameServer(server, request.url.toString())) return false
                            // Release notes, an authenticator app: never inside the signed-in page.
                            if (request.hasGesture()) runCatching { c.startActivity(Intent(Intent.ACTION_VIEW, request.url).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
                            return true
                        }

                        override fun onPageFinished(view: WebView, url: String?) { if (sameServer(server, url ?: "")) loading = false }
                        override fun doUpdateVisitedHistory(view: WebView, url: String?, isReload: Boolean) { canGoBack = view.canGoBack() }
                        override fun onReceivedError(view: WebView, request: WebResourceRequest, e: WebResourceError) {
                            if (request.isForMainFrame) { loading = false; error = e.description?.toString() ?: "" }
                        }

                        override fun onRenderProcessGone(view: WebView, detail: RenderProcessGoneDetail): Boolean {
                            loading = false
                            error = ""
                            return true
                        }
                    }
                    webChromeClient = object : WebChromeClient() {
                        override fun onShowFileChooser(view: WebView, callback: ValueCallback<Array<Uri>>, params: FileChooserParams): Boolean {
                            chosen?.onReceiveValue(null)
                            chosen = callback
                            // Any file: Android doesn't know the type of a .sfbackup or .m3u.
                            val pick = Intent(Intent.ACTION_GET_CONTENT).addCategory(Intent.CATEGORY_OPENABLE).setType("*/*")
                            if (runCatching { opener.launch(pick) }.isFailure) { chosen = null; return false }
                            return true
                        }
                    }
                    loadDataWithBaseURL(base.trimEnd('/') + "/", dashboardDoor(token), "text/html", "utf-8", null)
                }
            }, onRelease = { it.stopLoading(); it.destroy(); if (web === it) web = null })
        }
        if (error != null) {
            Box(Modifier.fillMaxSize().background(Palette.background)) {
                EmptyState(tr("Can't open the dashboard"), error.orEmpty().ifEmpty { tr("Something went wrong.") }, tr("Try again")) { error = null; loading = true; canGoBack = false; attempt++ }
            }
        } else if (loading) Loading()
    }
}
