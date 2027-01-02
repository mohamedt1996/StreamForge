package com.mohamedt.streamforge.ui

import android.os.Build
import android.os.SystemClock
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import com.mohamedt.streamforge.core.Updates
import com.mohamedt.streamforge.core.tr

/** Says that a newer version is there. Closed, it comes back a day later if the app is still the old one by then. */
@Composable
fun UpdatePrompt() {
    val release = Updates.available
    if (!Updates.prompting || release == null) return
    val context = LocalContext.current
    val tv = isTv()
    val first = remember { FocusRequester() }
    // It can open under a key that was meant for the page behind it.
    val opened = remember { SystemClock.elapsedRealtime() }
    val install = { if (SystemClock.elapsedRealtime() - opened > 700) Updates.updateNow(context) }
    val later = { Updates.dismissPrompt() }
    SfDialog(tr(if (Updates.ready) "Update ready" else "Update available"), later, actions = {
        if (!Updates.busy) {
            val label = if (!Updates.allowed) "Allow" else if (Updates.state is Updates.State.Failed) "Try again" else "Update now"
            if (tv) {
                SfButton(label, install, kind = ButtonKind.PRIMARY, focusRequester = first)
                SfButton("Later", later)
            } else TextButton(onClick = install) { Text(tr(label)) }
        }
    }) {
        val status = updateStatus()
        Text(when {
            status != null -> status
            !Updates.allowed -> tr(if (Build.VERSION.SDK_INT >= 31) "Version %s is out. Allow StreamForge to install its updates once, and from then on it updates itself."
                else "Version %s is out. Android first wants you to allow StreamForge to install its updates.", release.name)
            !Updates.ready -> tr("Version %s is out. Your settings and library stay as they are.", release.name)
            Updates.silent() -> tr("Version %s is ready. Update now, or it installs by itself after you leave the app.", release.name)
            else -> tr("Version %s is ready. Android asks you to confirm it.", release.name)
        })
        if (status == null && Updates.allowed && Updates.silent()) {
            Spacer(Modifier.height(10.dp))
            Text(tr("StreamForge closes for the update. Open it again after a few seconds."), color = Palette.secondary)
        }
        InitialFocus(first, key = Updates.busy, always = true)
    }
}

/** What the updater is doing, or null when idle. */
fun updateStatus(): String? = when (val s = Updates.state) {
    Updates.State.Idle -> null
    Updates.State.Checking -> tr("Checking…")
    Updates.State.UpToDate -> tr("You have the latest version.")
    is Updates.State.Downloading -> tr("Downloading the update: %s%", s.percent)
    is Updates.State.Installing -> tr(if (s.silent) "Updating. StreamForge closes in a moment." else "Confirm the update in the Android window.")
    is Updates.State.Failed -> s.message
}
