package com.mohamedt.streamforge.radio

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.graphics.drawable.Icon
import android.os.IBinder
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import com.mohamedt.streamforge.MainActivity
import com.mohamedt.streamforge.core.tr

/** Keeps the radio going with the app in the background or the screen off, and shows it on the lock screen. */
class RadioService : Service() {
    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        // Android requires a notification right after a foreground start, even when there's nothing to show any more.
        runCatching { ServiceCompat.startForeground(this, ID, notification(this), ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK) }
        if (RadioPlayer.token == null) {
            stopSelf()
            return START_NOT_STICKY
        }
        running = true
        when (intent?.action) {
            PREVIOUS -> RadioPlayer.previous()
            TOGGLE -> RadioPlayer.toggle()
            NEXT -> RadioPlayer.next()
            STOP -> RadioPlayer.stop()
        }
        return START_NOT_STICKY
    }

    /** The app was swiped away: a station that plays goes on, like in other radio apps. */
    override fun onTaskRemoved(rootIntent: Intent?) { if (!RadioPlayer.playing) RadioPlayer.stop() }

    override fun onDestroy() {
        running = false
        super.onDestroy()
    }

    companion object {
        private const val ID = 43
        private const val CHANNEL = "radio"
        private const val PREVIOUS = "com.mohamedt.streamforge.radio.PREVIOUS"
        private const val TOGGLE = "com.mohamedt.streamforge.radio.TOGGLE"
        private const val NEXT = "com.mohamedt.streamforge.radio.NEXT"
        private const val STOP = "com.mohamedt.streamforge.radio.STOP"
        private var running = false

        /** Starts the service, or refreshes its notification. */
        fun show(context: Context) {
            if (running) runCatching { manager(context).notify(ID, notification(context)) }
            else runCatching { ContextCompat.startForegroundService(context, Intent(context, RadioService::class.java)) }
        }

        fun hide(context: Context) { if (running) context.stopService(Intent(context, RadioService::class.java)) }

        private fun manager(context: Context) = context.getSystemService(NotificationManager::class.java)

        private fun notification(context: Context): Notification {
            manager(context).createNotificationChannel(NotificationChannel(CHANNEL, tr("Radio"), NotificationManager.IMPORTANCE_LOW).apply { setShowBadge(false) })
            val builder = Notification.Builder(context, CHANNEL).setSmallIcon(android.R.drawable.ic_media_play)
                .setVisibility(Notification.VISIBILITY_PUBLIC).setOnlyAlertOnce(true).setContentTitle(RadioPlayer.station?.name ?: "StreamForge")
            val token = RadioPlayer.token ?: return builder.build()
            val immutable = PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
            fun action(icon: Int, label: String, what: String) = Notification.Action.Builder(Icon.createWithResource(context, icon), tr(label),
                PendingIntent.getService(context, what.hashCode(), Intent(context, RadioService::class.java).setAction(what), immutable)).build()
            val around = RadioPlayer.hasNext
            if (around) builder.addAction(action(android.R.drawable.ic_media_previous, "Previous station", PREVIOUS))
            builder.addAction(if (RadioPlayer.playing) action(android.R.drawable.ic_media_pause, "Pause", TOGGLE) else action(android.R.drawable.ic_media_play, "Play", TOGGLE))
            if (around) builder.addAction(action(android.R.drawable.ic_media_next, "Next station", NEXT))
            builder.addAction(action(android.R.drawable.ic_menu_close_clear_cancel, "Stop the radio", STOP))
            return builder
                .setContentText(RadioPlayer.line)
                .setLargeIcon(RadioPlayer.artwork)
                .setContentIntent(PendingIntent.getActivity(context, 2, Intent(context, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK), immutable))
                .setOngoing(RadioPlayer.playing)
                .setStyle(Notification.MediaStyle().setMediaSession(token).apply { if (around) setShowActionsInCompactView(0, 1, 2) else setShowActionsInCompactView(0) })
                .build()
        }
    }
}
