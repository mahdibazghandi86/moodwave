package com.moodwave.player

import android.app.Application
import com.moodwave.player.audio.AudioAnalyzer
import com.moodwave.player.audio.separation.StemCache
import com.moodwave.player.audio.separation.VocalModelStore
import com.moodwave.player.audio.separation.VocalSeparationEngine
import com.moodwave.player.data.AppRepository
import com.moodwave.player.playback.PlaybackManager

class MoodwaveApp : Application() {
    lateinit var repository: AppRepository
        private set
    lateinit var analyzer: AudioAnalyzer
        private set
    lateinit var playback: PlaybackManager
        private set
    lateinit var vocalModelStore: VocalModelStore
        private set
    lateinit var separationEngine: VocalSeparationEngine
        private set

    override fun onCreate() {
        super.onCreate()
        repository = AppRepository(this)
        vocalModelStore = VocalModelStore(this)
        separationEngine = VocalSeparationEngine(this, vocalModelStore, StemCache(this))
        playback = PlaybackManager(this, repository, separationEngine)
        analyzer = AudioAnalyzer(this, repository) { playback.isPlaying.value }
    }
}
