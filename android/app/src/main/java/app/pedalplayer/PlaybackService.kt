package app.pedalplayer

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.IBinder

/**
 * Foreground service of type "mediaPlayback". It does not play anything itself (the
 * engine in [PedalPlayerApp] does); its job is to tell Android that this process is
 * playing media, so the system does not stop it when the activity is in the background.
 * Its notification channel has low importance: the notification never makes a sound.
 */
class PlaybackService : Service() {

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        val nm = getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(
            NotificationChannel(CHANNEL, tr("Playback", "Wiedergabe"), NotificationManager.IMPORTANCE_LOW).apply {
                setSound(null, null)
                enableVibration(false)
                setShowBadge(false)
            }
        )
        val open = PendingIntent.getActivity(
            this, 0, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE,
        )
        val notification = Notification.Builder(this, CHANNEL)
            .setSmallIcon(R.drawable.ic_stat_play)
            .setContentTitle(tr("Pedal Player is running", "Pedal Player läuft"))
            .setContentText(tr("Tap to open the player", "Zum Öffnen antippen"))
            .setContentIntent(open)
            .setOngoing(true)
            .build()
        startForeground(1, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK)
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int = START_NOT_STICKY

    /** The app was swiped away from the recent apps: keep running only while music plays. */
    override fun onTaskRemoved(rootIntent: Intent?) {
        if (!(application as PedalPlayerApp).engine.anyPlaying()) stopSelf()
    }

    companion object {
        private const val CHANNEL = "playback"
    }
}
