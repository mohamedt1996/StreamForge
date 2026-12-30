package com.mohamedt.streamforge.ui

import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.platform.LocalContext
import com.mohamedt.streamforge.core.tr
import com.mohamedt.streamforge.sync.ServerSync

private const val TAILSCALE = "com.tailscale.ipn"

/** Opens Tailscale, or its store page when it isn't installed. */
fun openTailscale(context: Context) {
    val pm = context.packageManager
    val app = pm.getLeanbackLaunchIntentForPackage(TAILSCALE).takeIf { ServerSync.isTvDevice } ?: pm.getLaunchIntentForPackage(TAILSCALE)
    val choices = listOfNotNull(
        app,
        Intent(Intent.ACTION_VIEW, Uri.parse("market://details?id=$TAILSCALE")),
        Intent(Intent.ACTION_VIEW, Uri.parse("https://play.google.com/store/apps/details?id=$TAILSCALE")),
    )
    for (intent in choices) {
        if (runCatching { context.startActivity(intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }.isSuccess) return
    }
}

/** Shown when the home server answers on neither of its addresses. Closes by itself once it does. */
@Composable
fun TailscalePrompt() {
    if (!ServerSync.homePrompt) return
    val context = LocalContext.current
    val open = { ServerSync.closeHomePrompt(); openTailscale(context) }
    SfDialog(tr("Can't see your server"), { ServerSync.snoozeHomePrompt() }, actions = {
        if (isTv()) {
            SfButton(tr("Open Tailscale"), open, kind = ButtonKind.PRIMARY)
            SfButton(tr("Try again"), { ServerSync.retryHome() })
        } else {
            TextButton(onClick = { ServerSync.retryHome() }) { Text(tr("Try again")) }
            TextButton(onClick = open) { Text(tr("Open Tailscale")) }
        }
    }) {
        Text(tr(ServerSync.HOME_HELP))
    }
}
