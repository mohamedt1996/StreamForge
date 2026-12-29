package com.mohamedt.streamforge.ui.screens

import com.mohamedt.streamforge.core.tr
import android.content.Intent
import android.net.Uri
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.width
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.mohamedt.streamforge.library.Profiles
import com.mohamedt.streamforge.library.UserProfile
import com.mohamedt.streamforge.metadata.Trakt
import com.mohamedt.streamforge.ui.AvatarChoice
import com.mohamedt.streamforge.ui.Palette
import com.mohamedt.streamforge.ui.ProfileAvatar
import com.mohamedt.streamforge.ui.isTv

private fun cleanPin(s: String) = s.filter { it in '0'..'9' }.take(4)

/** A PIN is either empty (none) or four digits; anything in between isn't saved. */
private fun validPin(s: String) = s.isEmpty() || s.length == 4

@Composable
internal fun ProfilesSection() {
    // What is being edited: a profile, or a new one.
    var editing by remember { mutableStateOf<UserProfile?>(null) }
    var adding by remember { mutableStateOf(false) }
    val small = if (isTv()) 15.sp else 12.sp
    Section("Profiles", "Each profile has its own list, favourites and Continue Watching. A kids profile only shows family and animation titles and kids channel groups.") {
        Profiles.all.forEach { p ->
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                ProfileAvatar(p, 40.dp)
                Spacer(Modifier.width(12.dp))
                Column(Modifier.weight(1f)) {
                    Text(p.name, fontWeight = FontWeight.Bold)
                    val note = listOfNotNull(if (p.id == Profiles.activeId) "Active" else null, if (p.kids) "Kids" else null,
                        if (Profiles.hasPin(p.id)) "PIN" else null).joinToString(" · ")
                    if (note.isNotEmpty()) Text(note, fontSize = small, color = Palette.secondary)
                }
                ActionText(onClick = { adding = false; editing = if (editing?.id == p.id) null else p }) { Text(tr("Edit")) }
            }
            if (editing?.id == p.id) ProfileEditor(p, isNew = false) { editing = null }
        }
        if (adding) ProfileEditor(UserProfile("", "", Profiles.emojis[Profiles.all.size % Profiles.emojis.size], Profiles.all.size % Profiles.COLORS), isNew = true) { adding = false }
        Row {
            if (!adding) ActionText(onClick = { editing = null; adding = true }) { Text(tr("Add profile")) }
            if (Profiles.all.size > 1) ActionText(onClick = { Profiles.choosing = true }) { Text(tr("Switch profile")) }
        }
        if (Profiles.all.any { it.kids }) {
            var pin by remember { mutableStateOf(Profiles.parentPin) }
            Field("Parent PIN (4 digits, opens Settings from a kids profile)", pin, secret = true) {
                pin = cleanPin(it)
                if (validPin(pin)) Profiles.parentPin = pin
            }
        }
    }
}

@Composable
private fun ProfileEditor(p: UserProfile, isNew: Boolean, onDone: () -> Unit) {
    var name by remember(p.id) { mutableStateOf(p.name) }
    var emoji by remember(p.id) { mutableStateOf(p.emoji) }
    var color by remember(p.id) { mutableStateOf(p.color) }
    var kids by remember(p.id) { mutableStateOf(p.kids) }
    var pin by remember(p.id) { mutableStateOf(if (isNew) "" else Profiles.pin(p.id)) }
    var confirm by remember(p.id) { mutableStateOf(false) }
    Column(Modifier.fillMaxWidth()) {
        Field("Name", name) { name = it.take(30) }
        AvatarChoice(emoji, color, { emoji = it }, { color = it })
        Toggle("Kids mode", kids) { kids = it }
        Field("PIN (4 digits, optional)", pin, secret = true) { pin = cleanPin(it) }
        Row(verticalAlignment = Alignment.CenterVertically) {
            ActionPrimary(enabled = validPin(pin) && (isNew || name.isNotBlank()), onClick = {
                val id = if (isNew) Profiles.add(name, emoji, color, kids).id
                else p.id.also { Profiles.update(p.copy(name = name.trim(), emoji = emoji, color = color, kids = kids)) }
                if (pin != Profiles.pin(id)) Profiles.setPin(id, pin)
                onDone()
            }) { Text(tr("Save")) }
            ActionText(onClick = onDone) { Text(tr("Cancel")) }
            if (!isNew && p.id != Profiles.DEFAULT) ActionText(onClick = { if (confirm) { Profiles.remove(p.id); onDone() } else confirm = true }) {
                Text(if (confirm) "Press again to delete" else "Delete", color = Palette.live)
            }
        }
    }
}

@Composable
internal fun TraktSection() {
    val context = LocalContext.current
    val small = if (isTv()) 16.sp else 13.sp
    var id by remember { mutableStateOf(Trakt.clientId) }
    var secret by remember { mutableStateOf(Trakt.clientSecret) }
    Section("Trakt", "Marks what you watch on Trakt and brings your watchlist, positions and next episodes here. Create a free API app at trakt.tv/oauth/applications (redirect URI urn:ietf:wg:oauth:2.0:oob) and enter its keys.") {
        val code = Trakt.code
        when {
            Trakt.signedIn -> {
                Text(Trakt.username?.let { "Signed in as $it" } ?: "Signed in", fontWeight = FontWeight.Bold)
                // A sign-in that arrived through sync still needs the keys on this device.
                if (Trakt.clientId.isEmpty() || Trakt.clientSecret.isEmpty()) TraktKeys(id, secret, { id = it }, { secret = it })
                Row {
                    ActionText(onClick = { Trakt.refresh(force = true) }) { Text(tr("Refresh")) }
                    ActionText(onClick = { Trakt.signOut() }) { Text(tr("Sign out"), color = Palette.live) }
                }
            }
            code != null -> {
                Text("Open ${code.url.removePrefix("https://")} and enter this code:", fontSize = small, color = Palette.secondary)
                Text(code.userCode, fontSize = if (isTv()) 52.sp else 36.sp, fontWeight = FontWeight.Black)
                Row {
                    if (!isTv()) ActionPrimary(onClick = {
                        runCatching { context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(code.url)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
                    }) { Text(tr("Open Trakt")) }
                    ActionText(onClick = { Trakt.cancelSignIn() }) { Text(tr("Cancel")) }
                }
            }
            else -> {
                TraktKeys(id, secret, { id = it }, { secret = it })
                ActionPrimary(enabled = id.isNotBlank() && secret.isNotBlank(), onClick = { Trakt.signIn() }) { Text(tr("Sign in")) }
            }
        }
        Trakt.message?.let { Text(it, color = Palette.live, fontSize = small) }
    }
}

@Composable
private fun TraktKeys(id: String, secret: String, onId: (String) -> Unit, onSecret: (String) -> Unit) {
    Field("Client ID", id) { onId(it); Trakt.clientId = it }
    Field("Client secret", secret, secret = true) { onSecret(it); Trakt.clientSecret = it }
}
