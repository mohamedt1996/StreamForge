package com.mohamedt.streamforge.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.PriorityHigh
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Remove
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.mohamedt.streamforge.core.CheckLine
import com.mohamedt.streamforge.core.CheckState
import com.mohamedt.streamforge.core.SelfCheck
import com.mohamedt.streamforge.core.tr
import com.mohamedt.streamforge.torrent.TorrentSource
import kotlinx.coroutines.launch

private val Good = Color(0xFF34C27B)
private val Weak = Color(0xFFE9A23B)

/** In Settings. */
@Composable
fun SelfCheckSection() {
    val context = LocalContext.current
    val check = remember { SelfCheck(context.applicationContext) }
    var run by remember { mutableIntStateOf(0) }
    LaunchedEffect(run) { check.run() }
    val scope = rememberCoroutineScope()
    Column(Modifier.fillMaxWidth().widthIn(max = 900.dp).padding(vertical = 8.dp), verticalArrangement = Arrangement.spacedBy(if (isTv()) 10.dp else 8.dp)) {
        CheckSummary(check)
        check.lines.forEach { CheckRow(it) }
        Row(Modifier.padding(top = 8.dp), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            SfButton("Check again", { run++ }, icon = Icons.Filled.Refresh, enabled = !check.running)
            if (check.speedSkipped && !check.running) SfButton("Test the speed", { scope.launch { check.speed() } })
        }
    }
}

/** From the player, when a torrent stopped. */
@Composable
fun SelfCheckDialog(torrent: TorrentSource, minutes: Int?, onDismiss: () -> Unit) {
    val context = LocalContext.current
    val check = remember { SelfCheck(context.applicationContext, torrent, minutes) }
    var run by remember { mutableIntStateOf(0) }
    LaunchedEffect(run) { check.run() }
    val first = remember { FocusRequester() }
    SfDialog(tr("What's wrong?"), onDismiss, actions = {
        if (isTv()) SfButton("Close", onDismiss, focusRequester = first)
        SfButton("Check again", { run++ }, enabled = !check.running)
    }) {
        LazyColumn(if (isTv()) Modifier else Modifier.height(420.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            item(key = "summary") { CheckSummary(check) }
            items(check.lines.toList(), key = { it.id }) { CheckRow(it, focusable = isTv()) }
        }
    }
}

@Composable
internal fun CheckSummary(check: SelfCheck) {
    val tv = isTv()
    val n = check.problems
    Text(when {
        check.running && n == 0 -> tr("Checking…")
        n == 0 -> tr("Everything works")
        n == 1 -> tr("1 thing needs attention")
        else -> tr("%s things need attention", n)
    }, style = display(if (tv) 24.sp else 20.sp), modifier = Modifier.padding(bottom = 4.dp))
}

@Composable
internal fun CheckRow(l: CheckLine, focusable: Boolean = isTv()) {
    val tv = isTv()
    val shape = RoundedCornerShape(16.dp)
    // On TV a line can be focused, so the remote can scroll through them.
    val row = if (focusable) Modifier.card({}, shape = shape, focusScale = 1.01f, glow = false) else Modifier
    Row(row.fillMaxWidth().background(Palette.surface, shape).hairline(shape).padding(if (tv) 16.dp else 13.dp), verticalAlignment = Alignment.Top) {
        val color = when (l.state) { CheckState.GOOD -> Good; CheckState.WEAK -> Weak; CheckState.BAD -> Palette.live; else -> Color.White.copy(alpha = 0.16f) }
        Box(Modifier.size(if (tv) 30.dp else 26.dp).background(if (l.state == CheckState.RUNNING) Color.Transparent else color, CircleShape), contentAlignment = Alignment.Center) {
            if (l.state == CheckState.RUNNING) CircularProgressIndicator(Modifier.size(20.dp), color = Color.White, strokeWidth = 2.dp)
            else {
                val (icon, says) = when (l.state) {
                    CheckState.GOOD -> Icons.Filled.Check to "Works"
                    CheckState.WEAK -> Icons.Filled.PriorityHigh to "Needs attention"
                    CheckState.BAD -> Icons.Filled.Close to "Doesn't work"
                    else -> Icons.Filled.Remove to "Not used"
                }
                Icon(icon, tr(says), tint = Color.White, modifier = Modifier.size(if (tv) 20.dp else 17.dp))
            }
        }
        Spacer(Modifier.width(if (tv) 16.dp else 12.dp))
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
            Text(tr(l.title), fontSize = if (tv) 18.sp else 15.sp, fontWeight = FontWeight.SemiBold)
            l.found?.let { Text(tr(it), fontSize = if (tv) 16.sp else 13.sp, color = Palette.secondary) }
            l.fix?.let { Text(tr(it), fontSize = if (tv) 16.sp else 13.sp, lineHeight = if (tv) 22.sp else 18.sp) }
        }
    }
}
