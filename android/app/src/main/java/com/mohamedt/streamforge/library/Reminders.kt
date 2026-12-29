package com.mohamedt.streamforge.library

import android.Manifest
import android.app.AlarmManager
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.mohamedt.streamforge.BuildConfig
import com.mohamedt.streamforge.R
import com.mohamedt.streamforge.core.Store
import com.mohamedt.streamforge.dispatcharr.Channel
import com.mohamedt.streamforge.dispatcharr.Programme
import java.text.DateFormat
import java.util.Date
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.serialization.Serializable
import kotlinx.serialization.builtins.ListSerializer

@Serializable
data class Reminder(
    val id: String,
    val channelId: Long,
    val channelName: String,
    val title: String,
    val start: Long,
    val end: Long,
)

/**
 * "Remind me" for upcoming programmes: a notification on phones, a banner inside the app on TV
 * (Android TV shows no notifications) and wherever notifications are turned off.
 */
object Reminders {
    private const val FILE = "reminders.json"
    private const val NOTIFICATIONS = "reminders"

    var all by mutableStateOf(Store.load(ListSerializer(Reminder.serializer()), FILE) ?: emptyList())
        private set

    /** The reminder the in-app banner shows. */
    var due by mutableStateOf<Reminder?>(null)
        private set

    private val announced = HashSet<String>()

    private fun idOf(channelId: Long, start: Long) = "$channelId-${start / 1000}"

    fun has(channelId: Long, p: Programme) = idOf(channelId, p.start).let { id -> all.any { it.id == id } }

    fun toggle(context: Context, channel: Channel, p: Programme) {
        val id = idOf(channel.id, p.start)
        if (all.any { it.id == id }) {
            remove(context, id)
        } else if (p.start > System.currentTimeMillis()) {
            val r = Reminder(id, channel.id, channel.name, p.title, p.start, p.end)
            save((all + r).sortedBy { it.start })
            schedule(context, r)
        }
    }

    fun remove(context: Context, id: String) {
        all.firstOrNull { it.id == id }?.let { alarms(context).cancel(alarmIntent(context, it)) }
        save(all.filter { it.id != id })
    }

    fun dismissBanner() { due = null }

    private fun save(list: List<Reminder>) {
        all = list
        Store.save(ListSerializer(Reminder.serializer()), list, FILE)
    }

    fun start(context: Context, scope: CoroutineScope) {
        scheduleAll(context)
        scope.launch {
            while (true) {
                tick(context)
                delay(15_000)
            }
        }
    }

    private fun tick(context: Context) {
        if (all.isEmpty()) return
        val now = System.currentTimeMillis()
        if (all.any { it.end <= now }) save(all.filter { it.end > now })
        if (canNotify(context)) return
        val next = all.firstOrNull { it.start <= now + 60_000 && it.id !in announced } ?: return
        announced += next.id
        due = next
    }

    // MARK: Notifications (phones)

    fun canNotify(context: Context): Boolean {
        if (BuildConfig.TV_BUILD) return false
        if (Build.VERSION.SDK_INT >= 33 &&
            context.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) return false
        return context.getSystemService(NotificationManager::class.java).areNotificationsEnabled()
    }

    private fun alarms(context: Context) = context.getSystemService(AlarmManager::class.java)

    private fun alarmIntent(context: Context, r: Reminder): PendingIntent = PendingIntent.getBroadcast(context, r.id.hashCode(),
        Intent(context, ReminderReceiver::class.java).setData(Uri.parse("streamforge://reminder/${r.id}")),
        PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)

    /** Alarms are lost on restart and when the app is updated, so they are set again each time. */
    fun scheduleAll(context: Context) {
        if (BuildConfig.TV_BUILD) return
        val now = System.currentTimeMillis()
        all.filter { it.start > now }.forEach { schedule(context, it) }
    }

    private fun schedule(context: Context, r: Reminder) {
        if (BuildConfig.TV_BUILD) return
        val manager = alarms(context)
        val exact = Build.VERSION.SDK_INT < 31 || manager.canScheduleExactAlarms()
        runCatching {
            if (exact) manager.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, r.start, alarmIntent(context, r))
            // Without the "Alarms & reminders" permission Android may be a few minutes late: aim early.
            else manager.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, maxOf(System.currentTimeMillis() + 1_000, r.start - 5 * 60_000), alarmIntent(context, r))
        }
    }

    fun notify(context: Context, id: String) {
        val r = all.firstOrNull { it.id == id } ?: return
        if (r.end <= System.currentTimeMillis() || !canNotify(context)) return
        val manager = context.getSystemService(NotificationManager::class.java)
        manager.createNotificationChannel(NotificationChannel(NOTIFICATIONS, "Programme reminders", NotificationManager.IMPORTANCE_HIGH))
        val open = PendingIntent.getActivity(context, r.id.hashCode(), DeepLink.channel(context, r.channelId),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        val minutes = (r.start - System.currentTimeMillis()) / 60_000
        val time = DateFormat.getTimeInstance(DateFormat.SHORT).format(Date(r.start))
        val text = if (minutes >= 1) "Starts at $time on ${r.channelName}. Tap to watch." else "Starting now on ${r.channelName}. Tap to watch."
        manager.notify(r.id.hashCode(), Notification.Builder(context, NOTIFICATIONS)
            .setSmallIcon(R.drawable.ic_stat_reminder)
            .setContentTitle(r.title)
            .setContentText(text)
            .setCategory(Notification.CATEGORY_REMINDER)
            .setAutoCancel(true)
            .setContentIntent(open)
            .setTimeoutAfter(maxOf(60_000, r.end - System.currentTimeMillis()))
            .build())
    }
}

/** An alarm went off, or the phone restarted / the app was updated (alarms must be set again). */
class ReminderReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val data = intent.data
        if (data?.scheme == "streamforge" && data.host == "reminder") data.lastPathSegment?.let { Reminders.notify(context, it) }
        else Reminders.scheduleAll(context)
    }
}
