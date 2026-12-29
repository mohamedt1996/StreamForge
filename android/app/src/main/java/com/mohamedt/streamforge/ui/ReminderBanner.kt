package com.mohamedt.streamforge.ui

import com.mohamedt.streamforge.core.tr
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.platform.LocalContext
import com.mohamedt.streamforge.dispatcharr.DispatcharrRepo
import com.mohamedt.streamforge.library.Reminders
import com.mohamedt.streamforge.player.Player
import kotlinx.coroutines.delay

/** "Starting now" inside the app, where there is no notification for it. Goes away by itself. */
@Composable
fun ReminderBanner() {
    val r = Reminders.due ?: return
    val context = LocalContext.current
    LaunchedEffect(r.id) {
        delay(45_000)
        Reminders.dismissBanner()
    }
    val first = remember { FocusRequester() }
    SfDialog(r.title, { Reminders.dismissBanner() }, subtitle = r.channelName, actions = {
        SfButton("Watch", {
            Reminders.dismissBanner()
            DispatcharrRepo.channel(r.channelId)?.let { Player.playChannel(context, it, DispatcharrRepo.channels) }
        }, kind = ButtonKind.PRIMARY, focusRequester = first)
        if (isTv()) SfButton("Not now", { Reminders.dismissBanner() })
    }) {
        Text(tr("Starting now"), color = Palette.secondary)
        InitialFocus(first, always = true)
    }
}
