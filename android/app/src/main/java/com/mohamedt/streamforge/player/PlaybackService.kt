package com.mohamedt.streamforge.player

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
import com.mohamedt.streamforge.PlayerActivity

/**
 * The media notification (lock screen controls) of the open player. Being a foreground service, it also
 * lets the sound continue when the user presses play on the lock screen.
 */
class PlaybackService : Service() {
    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val session = PlayerSession.current
        // Android requires a notification right after a foreground start, even when there's nothing to show any more.
        runCatching { ServiceCompat.startForeground(this, ID, notification(this, session), ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK) }
        if (session == null) {
            stopSelf()
            return START_NOT_STICKY
        }
        running = true
        if (intent?.action == ACTION_TOGGLE) session.togglePause()
        return START_NOT_STICKY
    }

    override fun onTaskRemoved(rootIntent: Intent?) = stopSelf()

    override fun onDestroy() {
        running = false
        super.onDestroy()
    }

    companion object {
        private const val ID = 41
        private const val CHANNEL = "playback"
        private const val ACTION_TOGGLE = "com.mohamedt.streamforge.TOGGLE"
        private var running = false

        /** Starts the service, or refreshes its notification. */
        fun show(context: Context) {
            if (running) {
                runCatching { manager(context).notify(ID, notification(context, PlayerSession.current)) }
            } else {
                // Refused when the app is already in the background: playback works without the notification.
                runCatching { ContextCompat.startForegroundService(context, Intent(context, PlaybackService::class.java)) }
            }
        }

        fun hide(context: Context) {
            if (running) context.stopService(Intent(context, PlaybackService::class.java))
        }

        private fun manager(context: Context) = context.getSystemService(NotificationManager::class.java)

        private fun notification(context: Context, session: PlayerSession?): Notification {
            manager(context).createNotificationChannel(
                NotificationChannel(CHANNEL, "Playback", NotificationManager.IMPORTANCE_LOW).apply { setShowBadge(false) })
            val builder = Notification.Builder(context, CHANNEL)
                .setSmallIcon(android.R.drawable.ic_media_play)
                .setVisibility(Notification.VISIBILITY_PUBLIC)
                .setOnlyAlertOnce(true)
                .setContentTitle(session?.title ?: "StreamForge")
            if (session == null) return builder.build()
            val open = PendingIntent.getActivity(context, 0, Intent(context, PlayerActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
                PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
            val toggle = PendingIntent.getService(context, 1, Intent(context, PlaybackService::class.java).setAction(ACTION_TOGGLE),
                PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
            val icon = if (session.isPaused) android.R.drawable.ic_media_play else android.R.drawable.ic_media_pause
            return builder
                .setContentText(session.subtitle)
                .setLargeIcon(session.artwork)
                .setContentIntent(open)
                .setOngoing(!session.isPaused)
                .addAction(Notification.Action.Builder(Icon.createWithResource(context, icon), if (session.isPaused) "Play" else "Pause", toggle).build())
                .setStyle(Notification.MediaStyle().setMediaSession(session.token).setShowActionsInCompactView(0))
                .build()
        }
    }
}
