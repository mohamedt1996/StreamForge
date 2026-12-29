package com.mohamedt.streamforge.ui

import com.mohamedt.streamforge.core.tr
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.platform.LocalContext
import com.mohamedt.streamforge.core.Updates
import kotlinx.coroutines.delay

/** Tells once about each newer release and offers to install it. */
@Composable
fun UpdatePrompt() {
    val context = LocalContext.current
    val tv = isTv()
    LaunchedEffect(Unit) {
        delay(4_000) // Not while the app is still loading.
        Updates.checkAtLaunch()
    }
    val release = Updates.available
    if (!Updates.prompting || release == null) return
    val install = { Updates.install(context) }
    SfDialog(tr("Update available"), { Updates.dismissPrompt() }, actions = {
        if (!Updates.busy && Updates.state !is Updates.State.Installing) {
            if (tv) SfButton("Update now", install, kind = ButtonKind.PRIMARY) else TextButton(onClick = install) { Text(tr("Update now")) }
        }
    }) {
        Text(updateStatus() ?: "StreamForge build ${release.build} is out. Your settings and library stay as they are.")
    }
}

/** What the updater is doing, or null when idle. */
fun updateStatus(): String? = when (val s = Updates.state) {
    Updates.State.Idle -> null
    Updates.State.Checking -> "Checking…"
    Updates.State.UpToDate -> "You have the latest version."
    is Updates.State.Downloading -> "Downloading… ${s.percent}%"
    Updates.State.Installing -> "Confirm the update in the Android window."
    is Updates.State.Failed -> s.message
}
