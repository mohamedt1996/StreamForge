package com.mohamedt.streamforge.radio

import com.mohamedt.streamforge.remote.RemotePlaying
import com.mohamedt.streamforge.remote.RemoteState

/** For the phone that controls this TV: it can give it stations, and sees the one that plays when no film does. */
fun RemoteState.withRadio(): RemoteState = copy(radio = true, player = player ?: RadioPlayer.station?.let { s ->
    RemotePlaying(title = s.name, subtitle = RadioPlayer.line, poster = s.picture, live = true, paused = !RadioPlayer.playing,
        buffering = RadioPlayer.waiting, next = RadioPlayer.hasNext)
})
