package com.mohamedt.streamforge.ui.screens

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.mohamedt.streamforge.core.tr
import com.mohamedt.streamforge.sync.AdminAddon
import com.mohamedt.streamforge.sync.AdminBackups
import com.mohamedt.streamforge.sync.AdminEvent
import com.mohamedt.streamforge.sync.AdminHealth
import com.mohamedt.streamforge.sync.AdminRequest
import com.mohamedt.streamforge.sync.ServerAdmin
import com.mohamedt.streamforge.sync.ServerSync
import com.mohamedt.streamforge.sync.SyncDevice
import com.mohamedt.streamforge.sync.SyncUser
import com.mohamedt.streamforge.ui.Dims
import com.mohamedt.streamforge.ui.EmptyState
import com.mohamedt.streamforge.ui.InitialFocus
import com.mohamedt.streamforge.ui.Loading
import com.mohamedt.streamforge.ui.PageTitle
import com.mohamedt.streamforge.ui.Palette
import com.mohamedt.streamforge.ui.SfButton
import com.mohamedt.streamforge.ui.SfDialog
import com.mohamedt.streamforge.ui.SfListRow
import com.mohamedt.streamforge.ui.isTv
import java.text.DateFormat
import java.util.Date
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

/**
 * The admin's dashboard. Phones and tablets show the server's own web page, signed in as this device, so whatever
 * the server can do is here too. A remote can't work that page, so TVs get what is handy from the couch.
 */
@Composable
fun DashboardScreen() {
    if (!ServerSync.isAdmin) {
        Box(Modifier.fillMaxSize()) { EmptyState(tr("Only for admins"), tr("Sign in with an admin account to see the dashboard.")) }
        return
    }
    if (isTv()) TvDashboard() else key(ServerSync.serverUrl, ServerSync.dashboardToken) { DashboardPage(ServerSync.serverUrl, ServerSync.dashboardToken) }
}

private fun whenText(ms: Long): String =
    if (ms <= 0) tr("Never") else DateFormat.getDateTimeInstance(DateFormat.MEDIUM, DateFormat.SHORT).format(Date(ms))

/** Null when the server is older, or this device may not see it. */
private suspend fun <T> optional(work: suspend () -> T): T? = try { work() } catch (e: CancellationException) { throw e } catch (_: Exception) { null }

@Composable
private fun TvDashboard() {
    val scope = rememberCoroutineScope()
    var health by remember { mutableStateOf<AdminHealth?>(null) }
    var update by remember { mutableStateOf<String?>(null) }
    var signup by remember { mutableStateOf<String?>(null) }
    var users by remember { mutableStateOf<List<SyncUser>>(emptyList()) }
    var requests by remember { mutableStateOf<List<AdminRequest>>(emptyList()) }
    var backups by remember { mutableStateOf<AdminBackups?>(null) }
    var events by remember { mutableStateOf<List<AdminEvent>?>(null) }
    var loaded by remember { mutableStateOf(false) }
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    var note by remember { mutableStateOf<String?>(null) }
    var revision by remember { mutableIntStateOf(0) }
    var open by remember { mutableStateOf<SyncUser?>(null) }
    var adding by remember { mutableStateOf(false) }
    var answering by remember { mutableStateOf<AdminRequest?>(null) }

    LaunchedEffect(revision) {
        try {
            health = ServerAdmin.health()
            users = ServerAdmin.users()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            error = e.message
        }
        update = optional { ServerAdmin.update() }
        signup = optional { ServerAdmin.signup() }
        requests = optional { ServerAdmin.requests() }.orEmpty().filter { it.status == "open" }
        backups = optional { ServerAdmin.backups() }
        loaded = true
    }
    fun run(done: String? = null, work: suspend () -> Unit) {
        if (busy) return
        busy = true
        error = null
        note = null
        scope.launch {
            runCatching { work() }.onSuccess { note = done }.onFailure { error = it.message }
            revision++
            busy = false
        }
    }

    val first = remember { FocusRequester() }
    InitialFocus(first, enabled = loaded && health != null)
    if (!loaded) { Box(Modifier.fillMaxSize()) { Loading() }; return }
    LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(start = Dims.gutter(), end = Dims.gutter(), top = Dims.overscanY, bottom = Dims.overscanY + 40.dp)) {
        item { PageTitle(tr("Dashboard")) }
        error?.let { item { Text(it, color = Palette.live, fontSize = 18.sp) } }
        health?.let { h ->
            item {
                Section("Server health") {
                    update?.let { Text(tr("Version %s is out", it), color = Palette.accent) }
                    Text("${tr("Version")} ${h.version} · ${tr("%s devices in the last 15 minutes", h.recentDevices)} · ${"%.1f".format(h.databaseBytes / 1048576.0)} MB")
                    SfButton("Refresh", { error = null; note = null; revision++ }, focusRequester = first)
                }
            }
        }
        if (requests.isNotEmpty()) item {
            Section("Requests") { requests.forEach { r -> SfListRow(r.item.label, { answering = r }, trailing = r.user) } }
        }
        item {
            Section("Users") {
                users.forEach { u -> SfListRow(u.username, { open = u }, trailing = tr(if (u.disabled) "Disabled" else if (u.role == "admin") "Admin" else "Member")) }
                ActionText(onClick = { adding = true }) { Text(tr("Add a user")) }
            }
        }
        signup?.let { mode ->
            item {
                Section("New accounts", "Who can create an account in the app by themselves. They always become members, never admins.") {
                    Choice("Who can create an account", ServerAdmin.SIGNUP_MODES.map { it.first to tr(it.second) }, mode) { v -> run { ServerAdmin.setSignup(v) } }
                }
            }
        }
        backups?.let { b ->
            item {
                Section("Backups") {
                    Text("${tr("Last backup")}: ${whenText(b.backups.firstOrNull()?.createdAt ?: 0)}")
                    Toggle("Daily backups", b.daily) { v -> run { ServerAdmin.setDailyBackups(v) } }
                    ActionText(enabled = !busy, onClick = { run("Backup ready.") { ServerAdmin.backUp() } }) { Text(tr("Back up now")) }
                    note?.let { Text(tr(it), color = Palette.accent) }
                }
            }
        }
        item {
            Section("Activity", "The dashboard on a phone or tablet has everything the server's web page has, such as playlists, Dispatcharr servers and default settings.") {
                ActionText(onClick = { scope.launch { runCatching { ServerAdmin.activity() }.onSuccess { events = it }.onFailure { error = it.message } } }) { Text(tr("Show activity")) }
            }
        }
    }

    open?.let { u -> UserDialog(u) { open = null; revision++ } }
    if (adding) AddUserDialog { adding = false; revision++ }
    answering?.let { r ->
        SfDialog(r.item.label, { answering = null }, subtitle = r.user) {
            listOf("approved" to "Approve", "added" to "Ready to watch", "declined" to "Decline").forEach { (status, label) ->
                SfListRow(tr(label), { answering = null; run { ServerAdmin.answer(r.id, status) } })
            }
        }
    }
    events?.let { list ->
        SfDialog(tr("Activity"), { events = null }) {
            LazyColumn { items(list, key = { it.id }) { e -> SfListRow(e.detail.ifEmpty { e.event }, {}, detail = "${e.username} · ${whenText(e.ts)}") } }
        }
    }
}

@Composable
private fun UserDialog(user: SyncUser, onClose: () -> Unit) {
    val scope = rememberCoroutineScope()
    var u by remember { mutableStateOf(user) }
    var devices by remember { mutableStateOf<List<SyncDevice>>(emptyList()) }
    var addons by remember { mutableStateOf<List<AdminAddon>>(emptyList()) }
    var password by remember { mutableStateOf("") }
    // What a second press confirms: a device's id, "disable" or "delete".
    var confirm by remember { mutableStateOf<String?>(null) }
    var message by remember { mutableStateOf<Pair<String, Boolean>?>(null) }
    var busy by remember { mutableStateOf(false) }
    val isMe = u.username.equals(ServerSync.username, ignoreCase = true)

    suspend fun load() {
        optional { ServerAdmin.users() }?.firstOrNull { it.id == u.id }?.let { u = it }
        optional { ServerAdmin.devices(u.id) }?.let { devices = it }
        optional { ServerAdmin.addons() }?.let { addons = it }
    }
    LaunchedEffect(Unit) { load() }
    fun run(done: String? = null, work: suspend () -> Unit) {
        if (busy) return
        busy = true
        confirm = null
        message = null
        scope.launch {
            runCatching { work() }.onSuccess { done?.let { message = tr(it) to true } }.onFailure { message = (it.message ?: "") to false }
            load()
            busy = false
        }
    }

    SfDialog(u.username, onClose, subtitle = tr(if (u.disabled) "Disabled" else if (u.role == "admin") "Admin" else "Member")) {
        LazyColumn(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            message?.let { (text, ok) -> item { Text(text, color = if (ok) Palette.accent else Palette.live, fontSize = 17.sp) } }
            item { Text(tr("Devices"), fontWeight = FontWeight.Bold, fontSize = 18.sp) }
            items(devices, key = { it.id }) { d ->
                SfListRow(d.name, { if (confirm == d.id) run { ServerAdmin.removeDevice(d.id) } else confirm = d.id },
                    detail = if (confirm == d.id) tr("Press again to sign it out") else whenText(d.lastSeenAt))
            }
            if (devices.isEmpty()) item { Text(tr("No devices."), color = Palette.secondary, fontSize = 16.sp) }
            if (addons.isNotEmpty()) item { Text(tr("Addons"), fontWeight = FontWeight.Bold, fontSize = 18.sp) }
            items(addons, key = { it.id }) { a ->
                val on = a.allUsers || a.users.any { it.id == u.id }
                SfListRow(a.name, { if (!a.allUsers) run { ServerAdmin.giveAddon(a.id, u.id, !on) } }, selected = on, detail = if (a.allUsers) tr("For all users") else null)
            }
            item {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Field("New password", password, secret = true) { password = it }
                    ActionText(enabled = !busy && password.length >= 8, onClick = { run("Password changed.") { ServerAdmin.setPassword(u.id, password); password = "" } }) { Text(tr("Reset password")) }
                }
            }
            if (!isMe) {
                item { Toggle("Admin", u.role == "admin") { v -> run { ServerAdmin.setAdmin(u.id, v) } } }
                item {
                    SfListRow(tr(if (u.disabled) "Enable" else "Disable"), {
                        if (u.disabled) run { ServerAdmin.setDisabled(u.id, false) }
                        else if (confirm == "disable") run { ServerAdmin.setDisabled(u.id, true) } else confirm = "disable"
                    }, detail = if (confirm == "disable") tr("Press again. They're signed out everywhere, and their data is kept.") else null)
                }
                item {
                    SfListRow(tr("Delete"), {
                        if (confirm == "delete") {
                            confirm = null
                            scope.launch { runCatching { ServerAdmin.deleteUser(u.id) }.onSuccess { onClose() }.onFailure { message = (it.message ?: "") to false } }
                        } else confirm = "delete"
                    }, detail = if (confirm == "delete") tr("Press again. The account, its devices and all its data are deleted for good.") else null)
                }
            }
        }
    }
}

@Composable
private fun AddUserDialog(onClose: () -> Unit) {
    val scope = rememberCoroutineScope()
    var name by remember { mutableStateOf("") }
    var password by remember { mutableStateOf("") }
    var admin by remember { mutableStateOf(false) }
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    SfDialog(tr("Add a user"), onClose, subtitle = tr("At least 8 characters for the password.")) {
        Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Field("Username", name) { name = it }
            Field("Password", password, secret = true) { password = it }
            Toggle("Admin", admin) { admin = it }
            Row {
                ActionPrimary(enabled = !busy && name.isNotBlank() && password.length >= 8, onClick = {
                    busy = true
                    scope.launch {
                        runCatching { ServerAdmin.addUser(name, password, admin) }.onSuccess { onClose() }.onFailure { error = it.message }
                        busy = false
                    }
                }) { Text(tr("Create account")) }
            }
            error?.let { Text(it, color = Palette.live, fontSize = 16.sp) }
        }
    }
}
