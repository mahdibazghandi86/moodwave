package com.moodwave.player

import android.app.Application
import com.moodwave.player.audio.AudioAnalyzer
import com.moodwave.player.data.AppRepository
import com.moodwave.player.playback.PlaybackManager

class MoodwaveApp : Application() {
    lateinit var repository: AppRepository
        private set
    lateinit var analyzer: AudioAnalyzer
        private set
    lateinit var playback: PlaybackManager
        private set

    override fun onCreate() {
        super.onCreate()
        repository = AppRepository(this)
        playback = PlaybackManager(this, repository)
        analyzer = AudioAnalyzer(this, repository) { playback.isPlaying.value }
    }
}
