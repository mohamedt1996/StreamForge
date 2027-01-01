package com.mohamedt.streamforge.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import com.mohamedt.streamforge.core.MediaItem
import com.mohamedt.streamforge.core.MediaType
import com.mohamedt.streamforge.stremio.Addons

enum class Tab(val title: String) { HOME("Home"), LIVE("Live TV"), MOVIES("Movies"), SERIES("Series"), SEARCH("Search"), ACTIVITY("Activity"), SETTINGS("Settings") }

sealed interface Screen {
    /** [autoPlay]: start playback as soon as the page knows what to play (Home billboard "Play"). */
    data class Detail(val item: MediaItem, val autoPlay: Boolean = false) : Screen
    /** [photo]: the face already shown on the cast card, shown at once (and when TMDB has none). */
    data class Person(val id: Int?, val name: String, val photo: String? = null) : Screen
    data class Collection(val id: Int, val name: String) : Screen
    data class Catalog(val entry: Addons.CatalogEntry) : Screen
    data class Category(val kind: MediaType, val categoryId: String, val title: String) : Screen
    data object Guide : Screen
    data object Recordings : Screen
    data object Radio : Screen
    /** "Pick something for me". */
    data object Pick : Screen
    data object Calendar : Screen
    /** The sync server's admin page. */
    data object Dashboard : Screen
    data class MediaServer(val accountId: String) : Screen
}

/** A tiny back stack: tabs at the root, pushed screens on top. */
class Navigator {
    val stack = mutableStateListOf<Screen>()
    /** Per-screen focus memory (keyed like the saveable state), so Back restores focus. */
    val memories = HashMap<String, FocusMemory>()
    fun memory(key: String): FocusMemory = memories.getOrPut(key) { FocusMemory() }
    fun push(s: Screen) { stack.add(s) }
    fun pop(): Boolean = if (stack.isNotEmpty()) { stack.removeAt(stack.lastIndex); true } else false
    fun clear() = stack.clear()
    /** Goes up when the tab that is already open is tapped again: its list scrolls to the top. */
    var reselected by mutableIntStateOf(0)
        private set
    fun reselect() { reselected++ }
}

val LocalNav = compositionLocalOf { Navigator() }

@Composable
fun ScrollToTop(tab: Tab, scroll: suspend () -> Unit) {
    val nav = LocalNav.current
    val seen = remember(tab) { intArrayOf(nav.reselected) }
    LaunchedEffect(nav.reselected) {
        if (nav.reselected == seen[0]) return@LaunchedEffect
        seen[0] = nav.reselected
        scroll()
    }
}
