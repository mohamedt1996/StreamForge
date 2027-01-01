package com.mohamedt.streamforge.ui.screens

import android.net.Uri
import androidx.compose.foundation.background
import androidx.compose.foundation.focusGroup
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.SmartDisplay
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material.icons.filled.PersonRemove
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRestorer
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.mohamedt.streamforge.YouTubeActivity
import com.mohamedt.streamforge.core.tr
import com.mohamedt.streamforge.library.Library
import com.mohamedt.streamforge.ui.Artwork
import com.mohamedt.streamforge.ui.ButtonKind
import com.mohamedt.streamforge.ui.Dims
import com.mohamedt.streamforge.ui.EmptyState
import com.mohamedt.streamforge.ui.InitialFocus
import com.mohamedt.streamforge.ui.Palette
import com.mohamedt.streamforge.ui.SfButton
import com.mohamedt.streamforge.ui.SfDialog
import com.mohamedt.streamforge.ui.SfListRow
import com.mohamedt.streamforge.ui.SfTextField
import com.mohamedt.streamforge.ui.card
import com.mohamedt.streamforge.ui.hairline
import com.mohamedt.streamforge.ui.isTv
import com.mohamedt.streamforge.youtube.YouTubeFollow
import com.mohamedt.streamforge.youtube.YouTubeInfo
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

/** The YouTube channels, playlists and live streams this profile follows: a group of Live TV. */
@OptIn(ExperimentalComposeUiApi::class)
@Composable
fun YouTubeChannels(modifier: Modifier = Modifier, first: FocusRequester = remember { FocusRequester() }) {
    val tv = isTv()
    val context = LocalContext.current
    val followed = Library.youtube
    var adding by remember { mutableStateOf(false) }
    var asked by remember { mutableStateOf<YouTubeFollow?>(null) }

    if (followed.isEmpty()) {
        EmptyState("No YouTube channels yet", "Follow a channel, a playlist or a live stream with its link. It then shows here on all your devices.",
            "Follow a channel", Icons.Filled.SmartDisplay) { adding = true }
    } else {
        // From the groups the remote lands on a channel, not on whatever is at the same height.
        LazyColumn(modifier.fillMaxSize().then(if (tv) Modifier.focusRestorer(first).focusGroup() else Modifier), contentPadding = PaddingValues(start = if (tv) 10.dp else Dims.gutter(), end = Dims.gutter(), top = 6.dp, bottom = Dims.overscanY + 24.dp),
            verticalArrangement = Arrangement.spacedBy(if (tv) 10.dp else 8.dp)) {
            itemsIndexed(followed, key = { _, f -> f.id }) { i, follow ->
                FollowRow(follow, if (i == 0) first else null, onUnfollow = { asked = follow }) { YouTubeActivity.open(context, follow) }
            }
            item(key = "add") {
                Column(Modifier.padding(top = 6.dp)) {
                    SfButton("Follow a channel", { adding = true }, icon = Icons.Filled.Add)
                    if (tv) Text(tr("Tip: hold OK on a channel to unfollow it."), Modifier.padding(top = 10.dp), fontSize = 14.sp, color = Palette.tertiary)
                }
            }
        }
    }
    if (adding) FollowDialog { adding = false }
    asked?.let { follow ->
        val yes = remember { FocusRequester() }
        SfDialog(shownName(follow), { asked = null }) {
            SfListRow(tr("Unfollow"), { asked = null; Library.followYouTube(follow, false) }, focusRequester = yes)
            SfListRow(tr("Cancel"), { asked = null })
            InitialFocus(yes, always = true)
        }
    }
}

private fun shownName(follow: YouTubeFollow): String {
    val info = YouTubeInfo.of(follow.id)
    return (if (follow.kind == YouTubeFollow.Kind.CHANNEL) info?.author else info?.title)?.ifEmpty { null } ?: follow.name.ifEmpty { follow.id }
}

@Composable
private fun FollowRow(follow: YouTubeFollow, requester: FocusRequester?, onUnfollow: () -> Unit, onClick: () -> Unit) {
    val tv = isTv()
    LaunchedEffect(follow.id) { YouTubeInfo.load(follow.id) }
    val shape = RoundedCornerShape(if (tv) 18.dp else 16.dp)
    Row(Modifier.fillMaxWidth().card(onClick, onUnfollow, shape, focusScale = 1.02f, glow = false, focusKey = "yt/${follow.id}", focusRequester = requester)
        .background(Palette.surface).hairline(shape).padding(start = 10.dp, end = 4.dp, top = 10.dp, bottom = 10.dp), verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.size(width = 114.dp, height = 64.dp).clip(RoundedCornerShape(10.dp))) { Artwork(YouTubeInfo.of(follow.id)?.thumbnail, Modifier.fillMaxSize()) }
        Spacer(Modifier.width(14.dp))
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
            Text(shownName(follow), fontSize = if (tv) 19.sp else 16.sp, fontWeight = FontWeight.SemiBold, maxLines = 2, overflow = TextOverflow.Ellipsis)
            Text(tr(when (follow.kind) {
                YouTubeFollow.Kind.CHANNEL -> "YouTube channel"
                YouTubeFollow.Kind.PLAYLIST -> "YouTube playlist"
                YouTubeFollow.Kind.VIDEO -> "YouTube video"
            }), fontSize = if (tv) 15.sp else 13.sp, color = Palette.secondary, maxLines = 1)
        }
        if (!tv) IconButton(onClick = onUnfollow) { Icon(Icons.Filled.PersonRemove, tr("Unfollow"), tint = Palette.secondary, modifier = Modifier.size(22.dp)) }
    }
}

/** Following something by its link. */
@Composable
fun FollowDialog(onDone: () -> Unit) {
    val tv = isTv()
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val field = remember { FocusRequester() }
    var link by remember { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    var problem by remember { mutableStateOf<String?>(null) }
    val small = if (tv) 15.sp else 13.sp
    fun follow() {
        if (busy || link.isBlank()) return
        busy = true
        problem = null
        scope.launch {
            try {
                Library.followYouTube(YouTubeInfo.find(link), true)
                onDone()
            } catch (e: CancellationException) {
                throw e
            } catch (e: IllegalArgumentException) {
                problem = e.message
            } catch (_: Exception) {
                problem = tr("YouTube didn't answer. Check the internet connection and try again.")
            }
            busy = false
        }
    }
    SfDialog(tr("Follow on YouTube"), onDone) {
        SfTextField(link, { link = it; problem = null }, tr("Link, @name or channel ID"), onSubmit = ::follow, focusRequester = field)
        problem?.let { Text(it, Modifier.padding(top = 10.dp), fontSize = small, color = Palette.live) }
        Spacer(Modifier.height(12.dp))
        SfButton(if (busy) "Checking…" else "Follow", ::follow, kind = ButtonKind.PRIMARY, enabled = !busy && link.isNotBlank())
        Text(tr("A channel's ID: open the channel on YouTube's website on a computer, press its description, then Share channel and Copy channel ID. Links to playlists, videos and live streams work as they are."),
            Modifier.padding(top = 14.dp), fontSize = small, lineHeight = small * 1.4f, color = Palette.secondary)
        Text(tr("Everything plays in YouTube's own player. By following you agree to YouTube's Terms of Service (youtube.com/t/terms)."),
            Modifier.padding(top = 8.dp), fontSize = small, lineHeight = small * 1.4f, color = Palette.secondary)
        if (!tv) Row {
            fun open(address: String) = runCatching { context.startActivity(android.content.Intent(android.content.Intent.ACTION_VIEW, Uri.parse(address))) }
            TextButton(onClick = { open("https://www.youtube.com/t/terms") }) { Text(tr("YouTube's terms")) }
            TextButton(onClick = { open("https://policies.google.com/privacy") }) { Text(tr("Google's privacy policy")) }
        } else Text("policies.google.com/privacy", fontSize = small, color = Palette.tertiary)
        InitialFocus(field, always = true)
    }
}
