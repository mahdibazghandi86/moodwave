package com.moodwave.player.playback

import android.app.PendingIntent
import android.content.Intent
import androidx.media3.session.MediaSession
import androidx.media3.session.MediaSessionService
import com.moodwave.player.MainActivity
import com.moodwave.player.MoodwaveApp

/**
 * Hosts the Media3 session so playback keeps going in the background and the
 * notification with play/pause/skip controls appears.
 *
 * The player lives in the application, so the UI and the session share one
 * player. The notification is posted by Media3 once the app's MediaController
 * connects and a song plays. Any failure here is swallowed so a broken session
 * can never close the app; music still plays without the notification.
 */
class PlaybackService : MediaSessionService() {
    private var session: MediaSession? = null

    override fun onCreate() {
        super.onCreate()
        session = runCatching {
            val app = application as MoodwaveApp
            val openApp = PendingIntent.getActivity(
                this,
                0,
                Intent(this, MainActivity::class.java).apply {
                    flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
                },
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )
            MediaSession.Builder(this, app.playback.player)
                .setSessionActivity(openApp)
                .build()
        }.getOrNull()
    }

    override fun onGetSession(controllerInfo: MediaSession.ControllerInfo): MediaSession? = session

    override fun onTaskRemoved(rootIntent: Intent?) {
        // If the user swipes the app away while music is paused, close the service.
        // While a song is playing, keep it and the notification alive.
        runCatching {
            val player = session?.player
            if (player == null || !player.playWhenReady || player.mediaItemCount == 0) {
                stopSelf()
            }
        }
        super.onTaskRemoved(rootIntent)
    }

    override fun onDestroy() {
        runCatching { session?.release() }
        session = null
        super.onDestroy()
    }
}
