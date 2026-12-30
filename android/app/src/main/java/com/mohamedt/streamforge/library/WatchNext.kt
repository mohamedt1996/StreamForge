package com.mohamedt.streamforge.library

import android.content.ContentUris
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.media.tv.TvContract
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Mirrors Continue Watching into Android TV's "Play next" list, which the Android TV home screen and
 * other launchers show. Google TV's own home screen fills its row from apps Google has approved
 * (Engage SDK), so it may leave StreamForge out whatever is written here.
 */
object WatchNext {
    private val table = TvContract.WatchNextPrograms.CONTENT_URI

    /** What the TV holds for us after the last update, for Settings > About. */
    var status by mutableStateOf<String?>(null)
        private set

    fun start(context: Context, scope: CoroutineScope) {
        scope.launch {
            snapshotFlow { Library.continueWatching.filter { !it.finished }.take(10) }
                // Playback saves its position every few seconds; the row only needs it by the minute.
                .distinctUntilChanged { a, b -> a.map { it.key to it.position / 60_000 } == b.map { it.key to it.position / 60_000 } }
                .collectLatest { items ->
                    delay(3_000)
                    withContext(Dispatchers.IO) {
                        // Finished once started: a newer list waits, so two updates never add the same title twice.
                        withContext(NonCancellable) {
                            status = runCatching { publish(context, items) }.fold(
                                { "$it ${if (it == 1) "title" else "titles"} given to the TV's home screen for Continue Watching." },
                                { "The TV didn't accept Continue Watching: ${it.message ?: it.javaClass.simpleName}" })
                        }
                    }
                }
        }
    }

    private class Row(val id: Long, val removedByUser: Boolean, val engagedAt: Long)

    /** The number of titles the TV has from us afterwards. */
    private fun publish(context: Context, items: List<Progress>): Int {
        val resolver = context.contentResolver
        val existing = HashMap<String, Row>()
        // Apps only see their own rows here.
        resolver.query(table, arrayOf(TvContract.WatchNextPrograms._ID, TvContract.WatchNextPrograms.COLUMN_INTERNAL_PROVIDER_ID,
            TvContract.WatchNextPrograms.COLUMN_BROWSABLE, TvContract.WatchNextPrograms.COLUMN_LAST_ENGAGEMENT_TIME_UTC_MILLIS), null, null, null)?.use { c ->
            while (c.moveToNext()) existing[c.getString(1) ?: continue] = Row(c.getLong(0), c.getInt(2) == 0, c.getLong(3))
        }
        for (p in items) {
            val row = existing.remove(p.key)
            // Taken off the home screen by the user: stays off until it's watched again.
            if (row != null && row.removedByUser && p.updatedAt <= row.engagedAt) continue
            val uri = row?.let { ContentUris.withAppendedId(table, it.id) }
            if (uri != null && !row.removedByUser) resolver.update(uri, values(context, p), null, null)
            else {
                if (uri != null) resolver.delete(uri, null, null)
                resolver.insert(table, values(context, p))
            }
        }
        // Finished, or no longer in progress.
        for (row in existing.values) resolver.delete(ContentUris.withAppendedId(table, row.id), null, null)
        return resolver.query(table, arrayOf(TvContract.WatchNextPrograms._ID), null, null, null)?.use { it.count } ?: 0
    }

    private fun values(context: Context, p: Progress) = ContentValues().apply {
        val episode = p.episode
        val open = DeepLink.resume(context, p.key)
        put(TvContract.WatchNextPrograms.COLUMN_WATCH_NEXT_TYPE, TvContract.WatchNextPrograms.WATCH_NEXT_TYPE_CONTINUE)
        put(TvContract.WatchNextPrograms.COLUMN_TYPE,
            if (episode != null) TvContract.WatchNextPrograms.TYPE_TV_EPISODE else TvContract.WatchNextPrograms.TYPE_MOVIE)
        put(TvContract.WatchNextPrograms.COLUMN_TITLE, p.item.title)
        if (episode != null) {
            put(TvContract.WatchNextPrograms.COLUMN_EPISODE_TITLE, episode.title)
            put(TvContract.WatchNextPrograms.COLUMN_SEASON_DISPLAY_NUMBER, episode.season.toString())
            put(TvContract.WatchNextPrograms.COLUMN_EPISODE_DISPLAY_NUMBER, episode.episode.toString())
        }
        put(TvContract.WatchNextPrograms.COLUMN_SHORT_DESCRIPTION, p.item.overview)
        put(TvContract.WatchNextPrograms.COLUMN_POSTER_ART_URI, episode?.still ?: p.item.backdrop ?: p.item.poster)
        put(TvContract.WatchNextPrograms.COLUMN_POSTER_ART_ASPECT_RATIO,
            if (episode?.still != null || p.item.backdrop != null) TvContract.WatchNextPrograms.ASPECT_RATIO_16_9 else TvContract.WatchNextPrograms.ASPECT_RATIO_2_3)
        put(TvContract.WatchNextPrograms.COLUMN_LAST_PLAYBACK_POSITION_MILLIS, p.position.toInt())
        put(TvContract.WatchNextPrograms.COLUMN_DURATION_MILLIS, p.duration.toInt())
        put(TvContract.WatchNextPrograms.COLUMN_LAST_ENGAGEMENT_TIME_UTC_MILLIS, p.updatedAt)
        put(TvContract.WatchNextPrograms.COLUMN_INTERNAL_PROVIDER_ID, p.key)
        put(TvContract.WatchNextPrograms.COLUMN_INTENT_URI, open.toUri(Intent.URI_INTENT_SCHEME))
    }
}
