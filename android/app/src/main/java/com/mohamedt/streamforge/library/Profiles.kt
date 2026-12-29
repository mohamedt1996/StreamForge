package com.mohamedt.streamforge.library

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.mohamedt.streamforge.core.MediaItem
import com.mohamedt.streamforge.core.Store
import com.mohamedt.streamforge.dispatcharr.DispatcharrRepo
import com.mohamedt.streamforge.sync.RemoteSync
import java.util.UUID
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.ListSerializer

/** One person of the household, with their own list, favourites and positions. */
@Serializable
data class UserProfile(
    /** "default" for the first profile (the same id on every device), otherwise a UUID. */
    val id: String,
    val name: String,
    val emoji: String = "🍿",
    val color: Int = 0,
    val kids: Boolean = false,
    /** False until someone edits the profile the app starts with, so a new device never renames it for the others. */
    val edited: Boolean = true,
)

object Profiles {
    const val DEFAULT = "default"
    private const val FILE = "profiles.json"
    val emojis = listOf("🍿", "🎬", "📺", "🦊", "🐼", "🚀", "⚽️", "🎮", "🌟", "🦄", "🐶", "🎧")
    const val COLORS = 8

    private val first = UserProfile(DEFAULT, "Me", edited = false)

    var all by mutableStateOf(Store.load(ListSerializer(UserProfile.serializer()), FILE)?.takeIf { l -> l.any { it.id == DEFAULT } } ?: listOf(first))
        private set
    var activeId by mutableStateOf(Store.prefs.getString("profile.active", null)?.takeIf { id -> all.any { it.id == id } } ?: DEFAULT)
        private set
    /** Shows "Who's watching?": at start when there are several profiles, and from the profile button. */
    var choosing by mutableStateOf(all.size > 1)
    /** Settings were opened with the parent PIN while a kids profile is active. */
    private var settingsOpened by mutableStateOf(false)

    val active: UserProfile get() = all.firstOrNull { it.id == activeId } ?: all.first()
    val kidsMode: Boolean get() = active.kids

    // MARK: PINs

    fun pin(id: String): String = Store.secret("profile.pin.$id")
    fun hasPin(id: String) = pin(id).isNotEmpty()

    fun setPin(id: String, pin: String) {
        Store.setSecret("profile.pin.$id", pin)
        RemoteSync.changed()
    }

    /** Guards Settings (and so every profile's options) while a kids profile is active. */
    var parentPin: String
        get() = Store.secret("profiles.parentPIN")
        set(v) {
            Store.setSecret("profiles.parentPIN", v)
            RemoteSync.changed()
        }

    val settingsLocked: Boolean get() = kidsMode && !settingsOpened && parentPin.isNotEmpty()

    fun openSettings(pin: String): Boolean {
        if (pin != parentPin) return false
        settingsOpened = true
        return true
    }

    // MARK: Switching

    /** False when the profile needs another PIN. */
    fun select(id: String, pin: String = ""): Boolean {
        if (all.none { it.id == id }) return false
        if (hasPin(id) && pin != pin(id)) return false
        settingsOpened = false
        activate(id)
        choosing = false
        return true
    }

    private fun activate(id: String) {
        if (id == activeId) return
        activeId = id
        Store.prefs.edit().putString("profile.active", id).apply()
        Library.switchProfile(id)
        DispatcharrRepo.reapplyFilters()
    }

    // MARK: Editing

    private fun save(list: List<UserProfile>) {
        val wasKids = kidsMode
        all = list
        Store.save(ListSerializer(UserProfile.serializer()), list, FILE)
        RemoteSync.changed()
        if (kidsMode != wasKids) DispatcharrRepo.reapplyFilters()
    }

    fun add(name: String, emoji: String, color: Int, kids: Boolean): UserProfile {
        val p = UserProfile(UUID.randomUUID().toString(), name.trim().ifEmpty { "Profile ${all.size + 1}" }, emoji, color, kids)
        save(all + p)
        return p
    }

    fun update(p: UserProfile) = save(all.map { if (it.id == p.id) p.copy(edited = true) else it })

    /** The first profile always stays: it is the household's "default" on every device. */
    fun remove(id: String) {
        if (id == DEFAULT || all.none { it.id == id }) return
        if (activeId == id) {
            activate(DEFAULT)
            // The PIN of the profile it falls back to still counts.
            if (hasPin(DEFAULT)) choosing = true
        }
        save(all.filter { it.id != id })
        Store.setSecret("profile.pin.$id", "")
        Library.deleteProfile(id)
    }

    // MARK: Sync

    internal fun upsertFromSync(p: UserProfile) {
        if (all.any { it.id == p.id }) { if (all.none { it == p }) save(all.map { if (it.id == p.id) p else it }) } else save(all + p)
    }
}

/** What a kids profile may see: family and animation genres and categories (same rules as the Apple app). */
object KidsFilter {
    private val categoryWords = listOf("kid", "child", "cartoon", "family", "animation", "animated", "junior", "jr", "disney", "nick",
        "boomerang", "baby", "toon", "enfant", "infantil", "kinder", "niños", "bambini", "أطفال", "اطفال", "كرتون")
    private val genreWords = listOf("animation", "family", "kids", "children", "cartoon", "animación", "familia", "infantil")

    fun category(name: String?): Boolean = name?.lowercase()?.let { n -> categoryWords.any { it in n } } == true
    fun genre(name: String?): Boolean = name?.lowercase()?.let { n -> genreWords.any { it in n } } == true

    /** Titles from the server were filtered when the library was built; anything else goes by its genres. */
    fun allows(item: MediaItem): Boolean = item.origin.kind.startsWith("xc-") || item.genres.any { genre(it) }
}

/** The list as the active profile may see it. */
fun List<MediaItem>.forProfile(): List<MediaItem> = if (Profiles.kidsMode) filter { KidsFilter.allows(it) } else this
