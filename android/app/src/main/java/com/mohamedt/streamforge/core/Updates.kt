package com.mohamedt.streamforge.core

import android.app.Activity
import android.app.Application
import android.app.PendingIntent
import android.app.job.JobInfo
import android.app.job.JobParameters
import android.app.job.JobScheduler
import android.app.job.JobService
import android.content.BroadcastReceiver
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageInfo
import android.content.pm.PackageInstaller
import android.content.pm.PackageManager
import android.media.AudioManager
import android.net.ConnectivityManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.SystemClock
import android.os.storage.StorageManager
import android.provider.Settings as SystemSettings
import android.widget.Toast
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.core.content.IntentCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.ProcessLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import com.mohamedt.streamforge.BuildConfig
import com.mohamedt.streamforge.MainActivity
import com.mohamedt.streamforge.cast.Cast
import com.mohamedt.streamforge.library.LiveRecorder
import com.mohamedt.streamforge.player.PlayerSession
import com.mohamedt.streamforge.ui.screens.ArtworkDream
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.security.MessageDigest
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.Serializable
import okhttp3.Request

/**
 * Finds newer GitHub releases and replaces the app with them: it isn't in a store, so nothing else would.
 *
 * Looks when the app opens, every hour while it's used, and every few hours while it isn't. The file is fetched
 * while nothing plays. Android 12 and later let an app replace itself without a question, once it may install apps
 * at all; that happens after the viewer has left. Older ones ask each time, so there it takes a press.
 * Android only accepts a file signed with the same key as this app.
 */
object Updates {
    private const val API = "https://api.github.com/repos/mohamedt1996/StreamForge/releases/latest"
    /** Nothing from elsewhere is ever installed. */
    private const val SOURCE = "https://github.com/mohamedt1996/StreamForge/releases/download/"
    private const val FOUND = "update.json"
    private const val CHECKED = "updates.checked"
    private const val SNOOZED = "updates.snoozed"
    private const val RAN = "updates.ran"
    private const val REOPEN = "updates.reopen"
    /** The build for which Android wanted a confirmation although it shouldn't need one. */
    private const val ASKS = "updates.asks"
    internal const val ACTION_STATUS = "com.mohamedt.streamforge.INSTALL_STATUS"

    private const val MINUTE = 60_000L
    private const val HOUR = 60 * MINUTE
    private const val CHECK_EVERY = HOUR
    /** Looks again this soon after a failure, and sees this soon that the next check is due. */
    private const val LOOK_EVERY = 5 * MINUTE
    /** A closed message comes back after this. */
    private const val SNOOZE = 20 * HOUR
    /** How long the app must have been left before it is replaced; longer with a film still open in it. */
    private const val LEFT = MINUTE
    private const val LEFT_PAUSED = 30 * MINUTE
    private const val JOB_REGULAR = 5510
    private const val JOB_SOON = 5511

    @Serializable
    data class Release(val build: Int, val name: String, val url: String, val size: Long, val sha256: String? = null)

    sealed interface State {
        data object Idle : State
        data object Checking : State
        data object UpToDate : State
        data class Downloading(val percent: Int) : State
        data class Installing(val silent: Boolean) : State
        data class Failed(val message: String) : State
    }

    /** Said to the viewer as it is. [temporary]: trying again later may well help. */
    private class Trouble(message: String, val temporary: Boolean = false) : IOException(message)

    /** A newer release than this app, or null. */
    var available by mutableStateOf<Release?>(null); private set
    /** The file of [available] is here, complete and checked. */
    var ready by mutableStateOf(false); private set
    /** The message about [available] is showing. */
    var prompting by mutableStateOf(false); private set
    var state by mutableStateOf<State>(State.Idle); private set
    /** When GitHub last answered. */
    var checkedAt by mutableStateOf(0L); private set
    /** May install apps at all: a switch in Android's settings that only the viewer can turn on. */
    var allowed by mutableStateOf(false); private set

    private lateinit var app: Application
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private val lock = Mutex()
    private val client by lazy { Http.client.newBuilder().followSslRedirects(false).build() }

    /** Screens of ours other than the main one: players. */
    private var players by mutableIntStateOf(0)
    private var visible = false
    private var leftAt = 0L
    /** "Update now" was pressed: also fetched and installed with automatic updates off. */
    private var wanted = false
    /** Android's switch for installing apps was opened, to go on with the update after it. */
    private var switching = false
    private var temporary = false
    private var outcome: CompletableDeferred<Unit>? = null

    val busy: Boolean get() = state is State.Checking || state is State.Downloading || state is State.Installing

    // MARK: Rules

    /** Releases are tagged v0.1.<build>, and <build> is this app's version code. */
    fun buildOf(tag: String): Int? = Regex("""^v\d+\.\d+\.(\d+)$""").find(tag.trim())?.groupValues?.get(1)?.toIntOrNull()

    /** The release file for this app (TV or mobile) and processor, else the one that fits every processor. */
    fun assetName(tv: Boolean, abis: List<String>, names: Set<String>): String? {
        val app = if (tv) "tv" else "mobile"
        return (abis + "universal").map { "StreamForge-$app-$it.apk" }.firstOrNull { it in names }
    }

    /** [last] is long enough ago. One that lies ahead comes from a clock that was wrong. */
    internal fun due(last: Long, now: Long, every: Long): Boolean = now - last !in 0 until every

    /** Free space an update takes at its peak: what is still to come, Android's own copy, and that copy unpacked. */
    internal fun space(size: Long, have: Long): Long = (size - have) + size + maxOf(size * 2, 60_000_000L)

    /** Reads GitHub's "sha256:…". */
    internal fun sha256(digest: String?): String? = digest?.substringAfter("sha256:", "")?.lowercase()?.takeIf { it.length == 64 }

    private fun readAllowed(): Boolean { allowed = app.packageManager.canRequestPackageInstalls(); return allowed }

    /** Android won't ask for this update. */
    fun silent(): Boolean = Build.VERSION.SDK_INT >= 31 && allowed && Store.prefs.getInt(ASKS, 0) != available?.build

    /** Something is open that the viewer would notice stopping. */
    private val playing: Boolean get() = players > 0 || LiveRecorder.active != null || Cast.device != null

    /** The app can be replaced without anybody noticing. */
    private fun unnoticed(): Boolean {
        if (visible || LiveRecorder.active != null || Cast.device != null || ArtworkDream.showing) return false
        if (PlayerSession.current?.isPaused == false) return false
        // Another app's film would stutter while Android installs.
        if (app.getSystemService(AudioManager::class.java).isMusicActive) return false
        return SystemClock.elapsedRealtime() - leftAt >= if (players > 0) LEFT_PAUSED else LEFT
    }

    // MARK: When

    fun start(application: Application) {
        app = application
        readAllowed()
        // Local builds have no release number to compare.
        if (BuildConfig.VERSION_CODE <= 1) return
        leftAt = SystemClock.elapsedRealtime() - LEFT
        checkedAt = Store.prefs.getLong(CHECKED, 0)
        Store.load(Release.serializer(), FOUND)?.takeIf { it.build > BuildConfig.VERSION_CODE }?.let { available = it; ready = file(it).exists() }
        scope.launch(Dispatchers.IO) { tidy(available) }
        schedule()
        application.registerActivityLifecycleCallbacks(object : Application.ActivityLifecycleCallbacks {
            override fun onActivityCreated(a: Activity, state: Bundle?) { if (a !is MainActivity) players++ }
            override fun onActivityDestroyed(a: Activity) { if (a !is MainActivity) players-- }
            override fun onActivityStarted(a: Activity) = Unit
            override fun onActivityResumed(a: Activity) { if (a is MainActivity) returned(a) }
            override fun onActivityPaused(a: Activity) = Unit
            override fun onActivityStopped(a: Activity) = Unit
            override fun onActivitySaveInstanceState(a: Activity, state: Bundle) = Unit
        })
        scope.launch {
            ProcessLifecycleOwner.get().lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
                visible = true
                try {
                    welcome()
                    // A download stops when something starts to play, and goes on from there afterwards.
                    snapshotFlow { playing }.collectLatest { playing ->
                        if (playing) return@collectLatest
                        delay(4_000) // Not while the app is still loading.
                        while (true) { if (!prompting) look(); delay(LOOK_EVERY) }
                    }
                } finally {
                    visible = false
                    leftAt = SystemClock.elapsedRealtime()
                    if (available != null) soon(LEFT + 5_000)
                }
            }
        }
    }

    /** Settings → About. */
    fun setAutomatic(on: Boolean) {
        Settings.update { it.copy(autoUpdate = on) }
        schedule()
        if (on) scope.launch { look(prompt = false) }
        else if (!wanted) scope.launch { lock.withLock { ready = false; withContext(Dispatchers.IO) { tidy(null) } } }
    }

    private suspend fun look(prompt: Boolean = true) {
        if (!Settings.values.autoUpdate && !Settings.values.updateAlerts && !wanted) return
        prepare(force = false)
        if (available == null) return
        if (!prompt || !Settings.values.updateAlerts || busy || playing || !due(Store.prefs.getLong(SNOOZED, 0), System.currentTimeMillis(), SNOOZE)) return
        // Still on its way, or waiting for a connection: nothing to press yet.
        if (ready || !fetches() || !temporary && state is State.Failed) prompting = true
    }

    /** Settings → About → Check for updates. */
    fun check() {
        if (!busy) scope.launch { prepare(force = true) }
    }

    fun dismissPrompt() {
        Store.prefs.edit().putLong(SNOOZED, System.currentTimeMillis()).apply()
        prompting = false
    }

    /** "Update now", also after something went wrong. */
    fun updateNow(context: Context) {
        if (busy) return
        if (!readAllowed()) return openSwitch(context, thenUpdate = true)
        wanted = true
        scope.launch {
            prepare(force = available == null)
            // Something was started meanwhile: the update waits until that is over.
            if (ready && visible && !playing) install()
        }
    }

    /** Android's own switch for apps that install apps. An update that was asked for goes on when the viewer is back. */
    fun openSwitch(context: Context, thenUpdate: Boolean = false) {
        switching = thenUpdate
        val opened = listOf(
            Intent(SystemSettings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:${app.packageName}")),
            Intent(SystemSettings.ACTION_MANAGE_UNKNOWN_APP_SOURCES),
            // Some TV boxes only have it here.
            Intent(SystemSettings.ACTION_SECURITY_SETTINGS),
        ).any { runCatching { context.startActivity(it.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }.isSuccess }
        if (!opened) { switching = false; state = State.Failed(tr("Allow StreamForge under “Install unknown apps” in the system settings, then try again.")) }
    }

    private fun returned(activity: Activity) {
        readAllowed()
        if (switching) {
            switching = false
            if (allowed) updateNow(activity)
        }
        // Android's question was left without an answer. After a yes this takes a while too, but ends with this app closed.
        val asked = outcome
        if (asked != null && state == State.Installing(silent = false)) scope.launch {
            delay(MINUTE / 2)
            if (outcome === asked && visible) finished(State.Idle)
        }
    }

    /** Tells once that the app is newer than the last time it was used. */
    private fun welcome() {
        val before = Store.prefs.getInt(RAN, 0)
        if (before == BuildConfig.VERSION_CODE) return
        Store.prefs.edit().putInt(RAN, BuildConfig.VERSION_CODE).apply()
        if (before in 1 until BuildConfig.VERSION_CODE) Toast.makeText(app, tr("StreamForge was updated to version %s.", BuildConfig.VERSION_NAME), Toast.LENGTH_LONG).show()
    }

    // MARK: While the app isn't used

    private fun schedule() {
        val jobs = app.getSystemService(JobScheduler::class.java)
        if (!Settings.values.autoUpdate) { jobs.cancel(JOB_REGULAR); return }
        if (jobs.getPendingJob(JOB_REGULAR)?.networkType == network()) return
        runCatching { jobs.schedule(job(JOB_REGULAR).setPeriodic(6 * HOUR).setRequiredNetworkType(network()).setPersisted(true).build()) }
    }

    private fun soon(wait: Long) {
        if (!(Settings.values.autoUpdate || wanted) || (ready && !silent())) return
        runCatching {
            app.getSystemService(JobScheduler::class.java).schedule(job(JOB_SOON).setMinimumLatency(wait)
                .setRequiredNetworkType(if (ready) JobInfo.NETWORK_TYPE_NONE else network()).build())
        }
    }

    private fun job(id: Int) = JobInfo.Builder(id, ComponentName(app, UpdateJob::class.java)).setRequiresBatteryNotLow(true)

    /** TVs take any connection; phones and tablets keep to the choice for downloads. */
    private fun network(): Int = if (BuildConfig.TV_BUILD || !Settings.values.downloadWifiOnly) JobInfo.NETWORK_TYPE_ANY else JobInfo.NETWORK_TYPE_UNMETERED

    /** True when Android should try this again soon. */
    internal suspend fun background(): Boolean {
        if (visible || !(Settings.values.autoUpdate || wanted)) return false
        if (!playing || players > 0 && PlayerSession.current?.isPaused != false) prepare(force = false)
        if (available == null) return false
        if (!ready) return temporary
        readAllowed()
        if (!silent()) return false
        if (!unnoticed()) {
            if (!visible) soon(if (players == 0 && SystemClock.elapsedRealtime() - leftAt < LEFT) LEFT else LEFT_PAUSED)
            return false
        }
        install()
        return false
    }

    // MARK: Finding and fetching

    /** The file is wanted without another press, over a connection that is fine for it. */
    private fun fetches(): Boolean = wanted || Settings.values.autoUpdate &&
        (network() == JobInfo.NETWORK_TYPE_ANY || !app.getSystemService(ConnectivityManager::class.java).isActiveNetworkMetered)

    /** Looks for a newer release when that is due, and gets its file here. */
    private suspend fun prepare(force: Boolean) = lock.withLock {
        // Android is at it.
        if (state is State.Installing) return@withLock
        try {
            if (force || due(checkedAt, System.currentTimeMillis(), CHECK_EVERY)) {
                state = State.Checking
                find()
            }
            val release = available
            if (release != null && !ready && fetches()) {
                state = State.Downloading(0)
                fetch(release)
                ready = true
            }
            temporary = false
            state = if (force && available == null) State.UpToDate else State.Idle
        } catch (e: CancellationException) {
            state = State.Idle
            throw e
        } catch (e: Exception) {
            val trouble = e as? Trouble ?: Trouble(tr("Couldn't update. Try again later."), temporary = true)
            temporary = trouble.temporary
            // With the file already here it doesn't matter that GitHub can't be asked for a newer one.
            state = if (ready && !force) State.Idle else State.Failed(trouble.message.orEmpty())
        }
    }

    private suspend fun find() {
        val release = try {
            latest()
        } catch (e: HttpException) {
            throw Trouble(tr("GitHub isn't answering right now. Try again later."), temporary = true)
        } catch (e: IOException) {
            throw Trouble(tr("Couldn't reach GitHub. Check the internet connection."), temporary = true)
        }
        checkedAt = System.currentTimeMillis()
        Store.prefs.edit().putLong(CHECKED, checkedAt).apply()
        if (release == available) return
        available = release
        ready = false
        if (release != null) Store.save(Release.serializer(), release, FOUND) else { prompting = false; Store.file(FOUND).delete() }
        withContext(Dispatchers.IO) { tidy(release) }
    }

    private suspend fun latest(): Release? {
        val release = Http.json(API).obj() ?: throw IOException("unexpected answer from GitHub")
        val tag = release.str("tag_name") ?: return null
        val build = buildOf(tag) ?: return null
        if (build <= BuildConfig.VERSION_CODE) return null
        val assets = release.objects("assets").mapNotNull { a -> a.str("name")?.let { it to a } }.toMap()
        val asset = assets.getValue(assetName(BuildConfig.TV_BUILD, Build.SUPPORTED_ABIS.toList(), assets.keys) ?: return null)
        val url = asset.str("browser_download_url")?.takeIf { it.startsWith(SOURCE, ignoreCase = true) } ?: return null
        val size = asset.long("size")?.takeIf { it > 0 } ?: return null
        return Release(build, tag.trim().removePrefix("v"), url, size, sha256(asset.str("digest")))
    }

    /** In the cache: Android may clear it when a TV runs out of space. */
    private val folder: File get() = Store.cacheFile("updates").apply { mkdirs() }
    private fun file(r: Release) = File(folder, "${r.build}.apk")
    private fun part(r: Release) = File(folder, "${r.build}.part")

    /** Removes every file but those of [keep]. */
    private fun tidy(keep: Release?) {
        Store.cacheFile("update.apk").delete() // Versions before this one.
        val names = keep?.let { setOf(file(it).name, part(it).name) }.orEmpty()
        folder.listFiles()?.filter { it.name !in names }?.forEach { it.delete() }
        if (keep == null) Store.file(FOUND).delete()
    }

    private suspend fun fetch(release: Release) = withContext(Dispatchers.IO) {
        val part = part(release)
        if (file(release).exists()) return@withContext
        if (part.length() > release.size) part.delete()
        val free = runCatching { app.getSystemService(StorageManager::class.java).getAllocatableBytes(StorageManager.UUID_DEFAULT) }.getOrElse { folder.usableSpace }
        val missing = space(release.size, part.length()) - free
        if (missing > 0) {
            part.delete()
            throw Trouble(tr("Not enough free storage for the update. Free up about %s MB, then try again.", missing / 1_000_000 + 1))
        }
        try {
            if (part.length() < release.size) download(release, part)
            ensureActive()
        } catch (e: IOException) {
            ensureActive()
            if (e is Trouble) throw e
            if (e.message.orEmpty().contains("ENOSPC")) { part.delete(); throw Trouble(tr("Not enough free storage to update.")) }
            throw Trouble(tr("The download was cut off. It goes on when the connection is back."), temporary = true)
        }
        verify(release, part)
        if (!part.renameTo(file(release))) throw IOException("rename")
    }

    /** Goes on where an earlier try ended. */
    private suspend fun download(release: Release, part: File) = coroutineScope {
        val have = part.length()
        val call = client.newCall(Request.Builder().url(release.url).header("User-Agent", "StreamForge/1.0 (Android)").header("Accept-Encoding", "identity")
            .apply { if (have > 0) header("Range", "bytes=$have-") }.build())
        // The reading below only notices a cancellation when the connection closes.
        val closer = launch { try { awaitCancellation() } finally { call.cancel() } }
        try {
            call.execute().use { response ->
                if (response.code == 416) part.delete()
                if (!response.isSuccessful) throw IOException("download failed (${response.code})")
                val body = response.body ?: throw IOException("empty download")
                var done = if (response.code == 206) have else 0L
                FileOutputStream(part, done > 0).use { output ->
                    val buffer = ByteArray(64 * 1024)
                    val input = body.byteStream()
                    while (done <= release.size) {
                        val n = input.read(buffer)
                        if (n < 0) break
                        output.write(buffer, 0, n)
                        done += n
                        val percent = (done * 100 / release.size).toInt().coerceAtMost(100)
                        if ((state as? State.Downloading)?.percent != percent) withContext(Dispatchers.Main) { state = State.Downloading(percent) }
                    }
                }
                if (done < release.size) throw IOException("the download was cut off")
            }
        } finally {
            closer.cancel()
        }
    }

    /** Refuses a file that isn't the release's, byte for byte, or isn't this app signed with its own key. */
    private fun verify(release: Release, file: File) {
        val digest = MessageDigest.getInstance("SHA-256")
        file.inputStream().use { input ->
            val buffer = ByteArray(256 * 1024)
            while (true) { val n = input.read(buffer); if (n < 0) break; digest.update(buffer, 0, n) }
        }
        val sum = digest.digest().joinToString("") { "%02x".format(it) }
        if (file.length() != release.size || release.sha256 != null && sum != release.sha256) {
            file.delete()
            throw Trouble(tr("The downloaded file was damaged. Trying again later."), temporary = true)
        }
        val packages = app.packageManager
        val flags = signatureFlags
        val own = signers(packages.getPackageInfo(app.packageName, flags), all = false)
        val found = packages.getPackageArchiveInfo(file.path, flags)
        val theirs = signers(found, all = true)
        @Suppress("DEPRECATION")
        val same = found != null && found.packageName == app.packageName && found.versionCode == release.build
        // Some versions of Android don't say who signed a file; installing it checks that again.
        if (!same || own != null && theirs != null && own.none { it in theirs }) {
            file.delete()
            throw Trouble(tr("This release can't replace the installed app (different signing key or device type)."))
        }
    }

    @Suppress("DEPRECATION")
    private val signatureFlags get() = if (Build.VERSION.SDK_INT >= 28) PackageManager.GET_SIGNING_CERTIFICATES else PackageManager.GET_SIGNATURES

    /** [all]: also earlier keys that the file says it continues from. */
    @Suppress("DEPRECATION")
    private fun signers(info: PackageInfo?, all: Boolean): Set<String>? {
        val certificates = if (Build.VERSION.SDK_INT < 28) info?.signatures
            else info?.signingInfo?.let { if (all && !it.hasMultipleSigners()) it.signingCertificateHistory else it.apkContentsSigners }
        return certificates?.map { it.toCharsString() }?.toSet()?.takeIf { it.isNotEmpty() }
    }

    // MARK: Installing

    /** Hands the file to Android. This app is closed in the middle of it when that works. */
    private suspend fun install() {
        val release = available ?: return
        if (state is State.Installing) return
        val silent = silent()
        val done = CompletableDeferred<Unit>()
        outcome = done
        state = State.Installing(silent)
        // Only a press brings the app back by itself; after an update nobody asked for the TV is left alone.
        Store.prefs.edit().putLong(REOPEN, if (visible) System.currentTimeMillis() else 0).commit()
        try {
            withContext(Dispatchers.IO) { verify(release, file(release)); commit(file(release), silent) }
            // Also keeps the background job, and with it this process, going until Android has answered.
            if (silent && withTimeoutOrNull(3 * MINUTE) { done.await() } == null) finished(State.Failed(tr("Android couldn't install the update.")))
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            ready = file(release).exists()
            finished(State.Failed(if (e is Trouble) e.message.orEmpty() else if (e.message.orEmpty().contains("storage", ignoreCase = true)) tr("Not enough free storage to update.") else tr("Android couldn't install the update.")))
        }
    }

    private fun commit(file: File, silent: Boolean) {
        val installer = app.packageManager.packageInstaller
        // Left over from a question nobody answered.
        installer.mySessions.forEach { runCatching { installer.abandonSession(it.sessionId) } }
        val params = PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL)
        // Refuses any other app's package.
        params.setAppPackageName(app.packageName)
        params.setSize(file.length())
        if (silent && Build.VERSION.SDK_INT >= 31) params.setRequireUserAction(PackageInstaller.SessionParams.USER_ACTION_NOT_REQUIRED)
        val id = installer.createSession(params)
        try {
            installer.openSession(id).use { session ->
                session.openWrite("app", 0, file.length()).use { out ->
                    file.inputStream().use { it.copyTo(out, 64 * 1024) }
                    session.fsync(out)
                }
                // Mutable: Android fills in the result.
                val flags = PendingIntent.FLAG_UPDATE_CURRENT or if (Build.VERSION.SDK_INT >= 31) PendingIntent.FLAG_MUTABLE else 0
                session.commit(PendingIntent.getBroadcast(app, id, Intent(app, UpdateReceiver::class.java).setAction(ACTION_STATUS), flags).intentSender)
            }
        } catch (e: Exception) {
            runCatching { installer.abandonSession(id) }
            throw e
        }
    }

    private fun finished(next: State) {
        state = next
        outcome?.complete(Unit)
        outcome = null
    }

    /** Android's answer. None comes for a success: that closes this app. */
    internal fun answered(intent: Intent) {
        when (val status = intent.getIntExtra(PackageInstaller.EXTRA_STATUS, PackageInstaller.STATUS_FAILURE)) {
            PackageInstaller.STATUS_PENDING_USER_ACTION -> {
                val confirm = IntentCompat.getParcelableExtra(intent, Intent.EXTRA_INTENT, Intent::class.java)
                if (visible && confirm != null) {
                    state = State.Installing(silent = false)
                    runCatching { app.startActivity(confirm.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }.onFailure { finished(State.Failed(tr("Android couldn't install the update."))) }
                } else {
                    // Nobody is there to confirm it: the message asks for a press next time.
                    available?.let { Store.prefs.edit().putInt(ASKS, it.build).apply() }
                    runCatching { app.packageManager.packageInstaller.abandonSession(intent.getIntExtra(PackageInstaller.EXTRA_SESSION_ID, 0)) }
                    finished(State.Idle)
                }
            }
            PackageInstaller.STATUS_SUCCESS, PackageInstaller.STATUS_FAILURE_ABORTED -> finished(State.Idle)
            PackageInstaller.STATUS_FAILURE_CONFLICT, PackageInstaller.STATUS_FAILURE_INCOMPATIBLE ->
                finished(State.Failed(tr("This release can't replace the installed app (different signing key or device type).")))
            PackageInstaller.STATUS_FAILURE_STORAGE -> finished(State.Failed(tr("Not enough free storage to update.")))
            PackageInstaller.STATUS_FAILURE_BLOCKED -> finished(State.Failed(tr("This device blocked the update.")))
            else -> finished(State.Failed(tr("Android couldn't install the update.") + " ($status)"))
        }
    }

    /** The new version's first moment. */
    internal fun replaced(context: Context) {
        val pressed = Store.prefs.getLong(REOPEN, 0)
        Store.prefs.edit().remove(REOPEN).apply()
        if (due(pressed, System.currentTimeMillis(), 3 * MINUTE)) return
        // Android 10 and later mostly refuse this: then the viewer opens it again.
        runCatching { context.startActivity(Intent(context, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
    }
}

/** Android's answer to an install, and the word that this app was replaced. */
class UpdateReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        when (intent.action) {
            Updates.ACTION_STATUS -> Updates.answered(intent)
            Intent.ACTION_MY_PACKAGE_REPLACED -> Updates.replaced(context)
        }
    }
}

/** Updates while the app isn't used. */
class UpdateJob : JobService() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private val running = HashMap<Int, Job>()

    override fun onStartJob(params: JobParameters): Boolean {
        running[params.jobId] = scope.launch { jobFinished(params, Updates.background()) }
        return true
    }

    override fun onStopJob(params: JobParameters): Boolean {
        running.remove(params.jobId)?.cancel()
        return true
    }
}
