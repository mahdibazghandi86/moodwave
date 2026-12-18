package com.moodwave.player.playback

import android.app.PendingIntent
import android.content.Intent
import androidx.media3.session.MediaSession
import androidx.media3.session.MediaSessionService

/**
 * Hosts the Media3 session for background playback and the media notification.
 * The player itself lives in the application so the UI and the session share it.
 */
class PlaybackService : MediaSessionService() {
    private var session: MediaSession? = null

    override fun onCreate() {
        super.onCreate()
        val app = application as com.moodwave.player.MoodwaveApp
        val openApp = PendingIntent.getActivity(
            this,
            0,
            Intent(this, com.moodwave.player.MainActivity::class.java).apply {
                flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
            },
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        session = MediaSession.Builder(this, app.playback.player)
            .setSessionActivity(openApp)
            .build()
        // The session now exists. Playback that was waiting for it can start,
        // and from here the notification will appear as soon as a song plays.
        app.playback.notifyServiceReady()
    }

    override fun onGetSession(controllerInfo: MediaSession.ControllerInfo): MediaSession? = session

    override fun onDestroy() {
        session?.release()
        session = null
        (application as? com.moodwave.player.MoodwaveApp)?.playback?.notifyServiceDestroyed()
        super.onDestroy()
    }
}
