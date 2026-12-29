package com.mohamedt.streamforge.core

import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.IntentSender
import android.content.pm.PackageInstaller
import android.net.Uri
import android.os.Build
import android.provider.Settings as SystemSettings
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.core.content.ContextCompat
import androidx.core.content.IntentCompat
import com.mohamedt.streamforge.BuildConfig
import java.io.File
import java.io.IOException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.Request

/**
 * Finds newer GitHub releases and installs them: the app isn't in a store, so nothing else would.
 * Android asks the user to confirm, and only accepts a file signed with the same key as this app.
 */
object Updates {
    private const val API = "https://api.github.com/repos/mohamedt1996/StreamForge/releases/latest"
    private const val SEEN = "updates.seen"
    private const val ACTION_STATUS = "com.mohamedt.streamforge.INSTALL_STATUS"

    data class Release(val build: Int, val url: String, val size: Long)

    sealed interface State {
        data object Idle : State
        data object Checking : State
        data object UpToDate : State
        data class Downloading(val percent: Int) : State
        data object Installing : State
        data class Failed(val message: String) : State
    }

    /** A newer release than this app, or null. */
    var available by mutableStateOf<Release?>(null); private set
    /** The start-up message about [available] is showing. */
    var prompting by mutableStateOf(false); private set
    var state by mutableStateOf<State>(State.Idle); private set

    private val scope by lazy { CoroutineScope(SupervisorJob() + Dispatchers.Main) }

    /** Releases are tagged v0.1.<build>, and <build> is this app's version code. */
    fun buildOf(tag: String): Int? = Regex("""^v\d+\.\d+\.(\d+)$""").find(tag.trim())?.groupValues?.get(1)?.toIntOrNull()

    /** The release file for this app (TV or mobile) and processor, else the one that fits every processor. */
    fun assetName(tv: Boolean, abis: List<String>, names: Set<String>): String? {
        val app = if (tv) "tv" else "mobile"
        return (abis + "universal").map { "StreamForge-$app-$it.apk" }.firstOrNull { it in names }
    }

    /** Once at start-up: tells about each new release a single time. */
    suspend fun checkAtLaunch() {
        // Local builds have no release number to compare.
        if (!Settings.values.updateAlerts || BuildConfig.VERSION_CODE <= 1) return
        available = runCatching { latest() }.getOrNull() ?: return
        prompting = available!!.build > Store.prefs.getInt(SEEN, 0)
    }

    /** Settings → About → Check for updates. */
    fun check() {
        if (busy) return
        state = State.Checking
        scope.launch {
            state = try {
                available = latest()
                if (available == null) State.UpToDate else State.Idle
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                State.Failed("Couldn't check for updates: ${e.message}")
            }
        }
    }

    fun dismissPrompt() {
        available?.let { Store.prefs.edit().putInt(SEEN, it.build).apply() }
        prompting = false
    }

    val busy: Boolean get() = state is State.Checking || state is State.Downloading

    private suspend fun latest(): Release? {
        val release = Http.json(API).obj() ?: throw IOException("unexpected answer from GitHub")
        val build = release.str("tag_name")?.let(::buildOf) ?: return null
        if (build <= BuildConfig.VERSION_CODE) return null
        val assets = release.objects("assets").mapNotNull { a -> a.str("name")?.let { it to a } }.toMap()
        val name = assetName(BuildConfig.TV_BUILD, Build.SUPPORTED_ABIS.toList(), assets.keys) ?: return null
        val asset = assets.getValue(name)
        return Release(build, asset.str("browser_download_url") ?: return null, asset.long("size") ?: 0L)
    }

    /** Downloads the release and hands it to Android's installer. */
    fun install(context: Context) {
        val app = context.applicationContext
        val release = available ?: return
        if (busy) return
        if (!app.packageManager.canRequestPackageInstalls()) {
            // Android's own switch for apps from outside the store; the user comes back and presses again.
            state = State.Failed("Allow StreamForge to install apps in the screen that just opened, then try again.")
            val intent = Intent(SystemSettings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:${app.packageName}")).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            runCatching { app.startActivity(intent) }
                .onFailure { state = State.Failed("Allow StreamForge under “Install unknown apps” in the system settings, then try again.") }
            return
        }
        state = State.Downloading(0)
        scope.launch {
            val file = Store.cacheFile("update.apk")
            try {
                download(release, file)
                state = State.Installing
                withContext(Dispatchers.IO) { commit(app, file) }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                state = State.Failed("Couldn't update: ${e.message}")
            } finally {
                file.delete()
            }
        }
    }

    private suspend fun download(release: Release, file: File) = withContext(Dispatchers.IO) {
        Http.client.newCall(Request.Builder().url(release.url).build()).execute().use { response ->
            if (!response.isSuccessful) throw IOException("download failed (${response.code})")
            val body = response.body ?: throw IOException("empty download")
            val total = body.contentLength().takeIf { it > 0 } ?: release.size
            var done = 0L
            body.byteStream().use { input ->
                file.outputStream().use { output ->
                    val buffer = ByteArray(64 * 1024)
                    while (true) {
                        val n = input.read(buffer)
                        if (n < 0) break
                        output.write(buffer, 0, n)
                        done += n
                        val percent = if (total > 0) (done * 100 / total).toInt().coerceAtMost(100) else 0
                        if ((state as? State.Downloading)?.percent != percent) withContext(Dispatchers.Main) { state = State.Downloading(percent) }
                    }
                }
            }
            if (total > 0 && done != total) throw IOException("the download was cut off")
        }
    }

    private fun commit(app: Context, file: File) {
        val installer = app.packageManager.packageInstaller
        val params = PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL)
        // Refuses any other app's package.
        params.setAppPackageName(app.packageName)
        params.setSize(file.length())
        val id = installer.createSession(params)
        installer.openSession(id).use { session ->
            session.openWrite("app", 0, file.length()).use { out ->
                file.inputStream().use { it.copyTo(out, 64 * 1024) }
                session.fsync(out)
            }
            session.commit(statusSender(app, id))
        }
    }

    private fun statusSender(app: Context, id: Int): IntentSender {
        val receiver = object : BroadcastReceiver() {
            override fun onReceive(context: Context, intent: Intent) {
                when (val status = intent.getIntExtra(PackageInstaller.EXTRA_STATUS, PackageInstaller.STATUS_FAILURE)) {
                    PackageInstaller.STATUS_PENDING_USER_ACTION -> {
                        val confirm = IntentCompat.getParcelableExtra(intent, Intent.EXTRA_INTENT, Intent::class.java)
                        if (confirm != null) runCatching { app.startActivity(confirm.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
                        return
                    }
                    PackageInstaller.STATUS_SUCCESS, PackageInstaller.STATUS_FAILURE_ABORTED -> state = State.Idle
                    PackageInstaller.STATUS_FAILURE_CONFLICT, PackageInstaller.STATUS_FAILURE_INCOMPATIBLE ->
                        state = State.Failed("This release can't replace the installed app (different signing key or device type).")
                    PackageInstaller.STATUS_FAILURE_STORAGE -> state = State.Failed("Not enough free storage to update.")
                    else -> state = State.Failed("Android couldn't install the update (code $status).")
                }
                runCatching { app.unregisterReceiver(this) }
            }
        }
        ContextCompat.registerReceiver(app, receiver, IntentFilter("$ACTION_STATUS.$id"), ContextCompat.RECEIVER_NOT_EXPORTED)
        // Mutable: Android fills in the result.
        val flags = PendingIntent.FLAG_UPDATE_CURRENT or if (Build.VERSION.SDK_INT >= 31) PendingIntent.FLAG_MUTABLE else 0
        return PendingIntent.getBroadcast(app, id, Intent("$ACTION_STATUS.$id").setPackage(app.packageName), flags).intentSender
    }
}
