package com.mohamedt.streamforge.library

import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.view.View
import android.widget.RemoteViews
import androidx.compose.runtime.snapshotFlow
import com.mohamedt.streamforge.MainActivity
import com.mohamedt.streamforge.R
import com.mohamedt.streamforge.core.Http
import com.mohamedt.streamforge.dispatcharr.Channel
import com.mohamedt.streamforge.dispatcharr.DispatcharrRepo
import com.mohamedt.streamforge.dispatcharr.GuideRepo
import java.text.DateFormat
import java.util.Date
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import okhttp3.Request

/** Home screen widgets of the phone app: Continue Watching, and what favourite channels show now. */
object Widgets {
    /** Redraws the widgets when what they show changes while the app runs. */
    fun start(context: Context, scope: CoroutineScope) {
        scope.launch {
            snapshotFlow { Library.continueWatching.filter { !it.finished }.take(4).map { it.key to it.position / 60_000 } }
                .distinctUntilChanged().collectLatest { delay(4_000); draw(context, ContinueWidget::class.java) }
        }
        scope.launch {
            snapshotFlow { Triple(channels().map { it.id }, GuideRepo.updatedAt, Profiles.activeId) }
                .distinctUntilChanged().collectLatest { delay(4_000); draw(context, ChannelsWidget::class.java) }
        }
    }

    internal suspend fun draw(context: Context, provider: Class<out AppWidgetProvider>) {
        val manager = AppWidgetManager.getInstance(context) ?: return
        val ids = manager.getAppWidgetIds(ComponentName(context, provider))
        if (ids.isEmpty()) return
        runCatching {
            for (id in ids) {
                val options = manager.getAppWidgetOptions(id)
                val width = options.getInt(AppWidgetManager.OPTION_APPWIDGET_MIN_WIDTH, 250)
                val height = options.getInt(AppWidgetManager.OPTION_APPWIDGET_MIN_HEIGHT, 160)
                val views = if (provider == ContinueWidget::class.java) continueWatching(context, (width / 80).coerceIn(1, 4))
                else onNow(context, ((height - 40) / 44).coerceIn(1, 6))
                manager.updateAppWidget(id, views)
            }
        }
    }

    private fun base(context: Context, title: Int, empty: String?): RemoteViews = RemoteViews(context.packageName, R.layout.widget).apply {
        setTextViewText(R.id.widget_title, context.getString(title))
        removeAllViews(R.id.widget_row)
        removeAllViews(R.id.widget_column)
        setViewVisibility(R.id.widget_row, View.GONE)
        setViewVisibility(R.id.widget_column, View.GONE)
        setViewVisibility(R.id.widget_empty, if (empty != null) View.VISIBLE else View.GONE)
        setTextViewText(R.id.widget_empty, empty ?: "")
        setOnClickPendingIntent(R.id.widget_root, open(context, Intent(context, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)))
    }

    /** The intents differ by their data, so each item keeps its own. */
    private fun open(context: Context, intent: Intent): PendingIntent =
        PendingIntent.getActivity(context, 0, intent, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)

    private suspend fun continueWatching(context: Context, count: Int): RemoteViews {
        val items = Library.continueWatching.filter { !it.finished }.take(count)
        if (items.isEmpty()) return base(context, R.string.widget_continue, "Start a film or episode and it shows up here.")
        val art = images(items.map { it.item.poster ?: it.item.backdrop }, 260)
        return base(context, R.string.widget_continue, null).apply {
            setViewVisibility(R.id.widget_row, View.VISIBLE)
            items.forEachIndexed { i, p ->
                addView(R.id.widget_row, RemoteViews(context.packageName, R.layout.widget_poster).apply {
                    setTextViewText(R.id.widget_name, p.episode?.let { "${it.code} ${p.item.title}" } ?: p.item.title)
                    setProgressBar(R.id.widget_bar, 100, (p.fraction * 100).toInt(), false)
                    art[i]?.let { setImageViewBitmap(R.id.widget_image, it) }
                    setOnClickPendingIntent(R.id.widget_item, open(context, DeepLink.resume(context, p.key)))
                })
            }
        }
    }

    private fun channels(): List<Channel> = Library.favoriteChannels.ifEmpty { Library.recentChannels }.mapNotNull { DispatcharrRepo.channel(it) }

    private suspend fun onNow(context: Context, count: Int): RemoteViews {
        // Woken only for this widget: the saved channel list takes a moment to load.
        withTimeoutOrNull(5_000) { while (DispatcharrRepo.channels.isEmpty() && DispatcharrRepo.isConfigured) delay(200) }
        val list = channels().take(count)
        if (list.isEmpty()) return base(context, R.string.widget_channels, "Add favourite channels in Live TV and they show up here.")
        val logos = images(list.map { it.icon }, 96)
        return base(context, R.string.widget_channels, null).apply {
            setViewVisibility(R.id.widget_column, View.VISIBLE)
            list.forEachIndexed { i, ch ->
                val now = GuideRepo.now(ch)
                addView(R.id.widget_column, RemoteViews(context.packageName, R.layout.widget_channel).apply {
                    setTextViewText(R.id.widget_name, ch.name)
                    setTextViewText(R.id.widget_detail, now?.let { "${it.title} · until ${DateFormat.getTimeInstance(DateFormat.SHORT).format(Date(it.end))}" } ?: "Live")
                    logos[i]?.let { setImageViewBitmap(R.id.widget_image, it) }
                    setOnClickPendingIntent(R.id.widget_item, open(context, DeepLink.channel(context, ch.id)))
                })
            }
        }
    }

    /** Small copies: Android limits how much picture data a widget may hold. */
    private suspend fun images(urls: List<String?>, maxPixels: Int): List<Bitmap?> = coroutineScope {
        urls.map { url -> async { if (url == null) null else withTimeoutOrNull(4_000) { image(url, maxPixels) } } }.awaitAll()
    }

    private suspend fun image(url: String, maxPixels: Int): Bitmap? = withContext(Dispatchers.IO) {
        runCatching {
            val bytes = Http.client.newCall(Request.Builder().url(url).build()).execute().use { r -> if (r.isSuccessful) r.body?.bytes() else null }
                ?: return@runCatching null
            val size = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeByteArray(bytes, 0, bytes.size, size)
            var sample = 1
            while (maxOf(size.outWidth, size.outHeight) / (sample * 2) >= maxPixels) sample *= 2
            val bitmap = BitmapFactory.decodeByteArray(bytes, 0, bytes.size, BitmapFactory.Options().apply { inSampleSize = sample })
                ?: return@runCatching null
            val scale = maxPixels.toFloat() / maxOf(bitmap.width, bitmap.height)
            if (scale >= 1f) bitmap
            else Bitmap.createScaledBitmap(bitmap, maxOf(1, (bitmap.width * scale).toInt()), maxOf(1, (bitmap.height * scale).toInt()), true)
        }.getOrNull()
    }
}

/** Android asks for a redraw every half hour, when a widget is added, and when it is resized. */
abstract class StreamForgeWidget : AppWidgetProvider() {
    override fun onUpdate(context: Context, manager: AppWidgetManager, ids: IntArray) = redraw(context)
    override fun onAppWidgetOptionsChanged(context: Context, manager: AppWidgetManager, id: Int, options: android.os.Bundle) = redraw(context)

    private fun redraw(context: Context) {
        val result = goAsync()
        CoroutineScope(Dispatchers.Main).launch {
            try {
                Widgets.draw(context.applicationContext, this@StreamForgeWidget.javaClass)
            } finally {
                result?.finish()
            }
        }
    }
}

class ContinueWidget : StreamForgeWidget()
class ChannelsWidget : StreamForgeWidget()
