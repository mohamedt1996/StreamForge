package com.mohamedt.streamforge.ui

import com.mohamedt.streamforge.core.tr
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.mohamedt.streamforge.library.Profiles
import com.mohamedt.streamforge.library.UserProfile

private val profileColors = listOf(Color(0xFF7C5CFF), Color(0xFFFF5C8A), Color(0xFF2DD4BF), Color(0xFFFFB020),
    Color(0xFF4C9AFF), Color(0xFF8BC34A), Color(0xFFFF7043), Color(0xFFB0BEC5))

fun profileColor(index: Int): Color = profileColors[Math.floorMod(index, profileColors.size)]

@Composable
fun ProfileAvatar(p: UserProfile, size: Dp) {
    Box(Modifier.size(size).clip(CircleShape).background(profileColor(p.color).copy(alpha = 0.55f)), contentAlignment = Alignment.Center) {
        Text(p.emoji, fontSize = (size.value * 0.5f).sp)
    }
}

/** "Who's watching?" over the whole app. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun ProfilePicker() {
    val tv = isTv()
    var locked by remember { mutableStateOf<UserProfile?>(null) }
    val first = remember { FocusRequester() }
    // Leaving without choosing stays on the profile that was active, unless a PIN guards it.
    BackHandler(enabled = locked != null) { locked = null }
    BackHandler(enabled = locked == null && !Profiles.hasPin(Profiles.activeId)) { Profiles.choosing = false }

    Box(Modifier.fillMaxSize().background(Palette.background).safeDrawingPadding(), contentAlignment = Alignment.Center) {
        val target = locked
        if (target != null) {
            PinPad("${target.name}'s PIN", onCancel = { locked = null }) { Profiles.select(target.id, it) }
            return@Box
        }
        Column(Modifier.verticalScroll(rememberScrollState()).padding(24.dp), horizontalAlignment = Alignment.CenterHorizontally) {
            Text(tr("Who's watching?"), fontSize = if (tv) 40.sp else 28.sp, fontWeight = FontWeight.Black)
            Spacer(Modifier.height(if (tv) 40.dp else 28.dp))
            FlowRow(horizontalArrangement = Arrangement.spacedBy(if (tv) 32.dp else 20.dp, Alignment.CenterHorizontally),
                verticalArrangement = Arrangement.spacedBy(24.dp), maxItemsInEachRow = if (tv) 6 else 3) {
                Profiles.all.forEach { p ->
                    Column(Modifier.width(if (tv) 140.dp else 96.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                        Box(Modifier.card({ if (Profiles.hasPin(p.id)) locked = p else Profiles.select(p.id) }, shape = CircleShape,
                            focusRequester = if (p.id == Profiles.activeId) first else null)) {
                            ProfileAvatar(p, if (tv) 120.dp else 84.dp)
                        }
                        Spacer(Modifier.height(10.dp))
                        Text(p.name, fontSize = if (tv) 19.sp else 15.sp, fontWeight = FontWeight.SemiBold, maxLines = 1,
                            overflow = TextOverflow.Ellipsis, textAlign = TextAlign.Center)
                        val note = listOfNotNull(if (p.kids) "Kids" else null, if (Profiles.hasPin(p.id)) "PIN" else null).joinToString(" · ")
                        if (note.isNotEmpty()) Text(note, fontSize = if (tv) 15.sp else 12.sp, color = Palette.secondary)
                    }
                }
            }
        }
        InitialFocus(first, always = true)
    }
}

/** Four digits, by touch or remote. [onEntered] returns false when the PIN is wrong. */
@Composable
fun PinPad(title: String, onCancel: () -> Unit, onEntered: (String) -> Boolean) {
    val tv = isTv()
    var digits by remember { mutableStateOf("") }
    var wrong by remember { mutableStateOf(false) }
    val first = remember { FocusRequester() }
    val press: (String) -> Unit = { key ->
        wrong = false
        if (key == "⌫") {
            digits = digits.dropLast(1)
        } else if (digits.length < 4) {
            val entered = digits + key
            digits = entered
            if (entered.length == 4 && !onEntered(entered)) {
                wrong = true
                digits = ""
            }
        }
    }
    Column(horizontalAlignment = Alignment.CenterHorizontally) {
        Text(title, fontSize = if (tv) 28.sp else 22.sp, fontWeight = FontWeight.Bold)
        Spacer(Modifier.height(16.dp))
        Row(horizontalArrangement = Arrangement.spacedBy(14.dp)) {
            repeat(4) { i ->
                Box(Modifier.size(16.dp).clip(CircleShape).background(if (i < digits.length) Color.White else Palette.surfaceHigh))
            }
        }
        Text(if (wrong) "Wrong PIN" else " ", color = Palette.live, modifier = Modifier.padding(vertical = 10.dp))
        listOf(listOf("1", "2", "3"), listOf("4", "5", "6"), listOf("7", "8", "9"), listOf("", "0", "⌫")).forEach { row ->
            Row(horizontalArrangement = Arrangement.spacedBy(14.dp), modifier = Modifier.padding(vertical = 7.dp)) {
                row.forEach { key ->
                    if (key.isEmpty()) Spacer(Modifier.size(64.dp))
                    else Box(Modifier.size(64.dp).card({ press(key) }, shape = CircleShape, focusRequester = if (key == "1") first else null)
                        .background(Palette.surfaceHigh), contentAlignment = Alignment.Center) {
                        Text(key, fontSize = 24.sp, fontWeight = FontWeight.SemiBold)
                    }
                }
            }
        }
        Spacer(Modifier.height(10.dp))
        SfButton("Cancel", onCancel, kind = ButtonKind.GHOST)
        InitialFocus(first, always = true)
    }
}

/** Emoji and colour choices of the profile editor. */
@Composable
fun AvatarChoice(emoji: String, color: Int, onEmoji: (String) -> Unit, onColor: (Int) -> Unit) {
    Row(Modifier.horizontalScroll(rememberScrollState()).padding(vertical = 6.dp), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        Profiles.emojis.forEach { e ->
            Box(Modifier.size(48.dp).card({ onEmoji(e) }, shape = CircleShape)
                .background(if (e == emoji) profileColor(color).copy(alpha = 0.6f) else Palette.surfaceHigh), contentAlignment = Alignment.Center) {
                Text(e, fontSize = 22.sp)
            }
        }
    }
    Row(Modifier.horizontalScroll(rememberScrollState()).padding(vertical = 6.dp), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        repeat(Profiles.COLORS) { i ->
            Box(Modifier.size(48.dp).card({ onColor(i) }, shape = CircleShape).background(profileColor(i))
                .border(if (i == color) 4.dp else 0.dp, if (i == color) Color.White else Color.Transparent, CircleShape))
        }
    }
}
