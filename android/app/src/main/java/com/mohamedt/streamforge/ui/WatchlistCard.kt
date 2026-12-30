package com.mohamedt.streamforge.ui

import com.mohamedt.streamforge.core.tr
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.width
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.mohamedt.streamforge.core.MediaItem

/** A saved title. Touch: a cross in the corner removes it (with Undo). Remote: a button underneath, or hold OK. */
@Composable
fun WatchlistCard(item: MediaItem, onClick: () -> Unit) {
    val toggle = LocalWatchlistAction.current
    if (!isTv()) {
        Box {
            PosterCard(item, onClick, { toggle(item) }, showWatched = false)
            GlassButton(Icons.Filled.Close, tr("Remove"), { toggle(item) }, Modifier.align(Alignment.TopEnd))
        }
        return
    }
    // Home keeps its rows close together: hold OK there, or remove it on the title's page.
    if (!LocalCardLabels.current) {
        PosterCard(item, onClick, { toggle(item) })
        return
    }
    Column(Modifier.width(Dims.poster())) {
        PosterCard(item, onClick, { toggle(item) })
        TextButton(onClick = { toggle(item) }, modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp)) {
            Text(tr("Remove"), style = MaterialTheme.typography.labelLarge)
        }
    }
}
