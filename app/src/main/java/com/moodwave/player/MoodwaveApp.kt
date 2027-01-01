package com.moodwave.player

import android.app.Application
import com.moodwave.player.audio.AudioAnalyzer
import com.moodwave.player.audio.lyrics.LrcLibClient
import com.moodwave.player.audio.lyrics.LyricsExtractor
import com.moodwave.player.audio.lyrics.WhisperModelStore
import com.moodwave.player.audio.separation.StemCache
import com.moodwave.player.audio.separation.VocalModelStore
import com.moodwave.player.audio.separation.VocalSeparationEngine
import com.moodwave.player.data.AppRepository
import com.moodwave.player.model.whisperModelByKey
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
    lateinit var whisperModelStore: WhisperModelStore
        private set
    lateinit var lyricsExtractor: LyricsExtractor
        private set
    lateinit var lrcLibClient: LrcLibClient
        private set

    override fun onCreate() {
        super.onCreate()
        repository = AppRepository(this)
        val stemCache = StemCache(this)
        vocalModelStore = VocalModelStore(this)
        separationEngine = VocalSeparationEngine(this, vocalModelStore, stemCache)
        whisperModelStore = WhisperModelStore(
            this,
            whisperModelByKey(repository.settings.value.whisperModel)
        )
        lyricsExtractor = LyricsExtractor(this, whisperModelStore, stemCache, repository)
        lrcLibClient = LrcLibClient()
        playback = PlaybackManager(this, repository, separationEngine)
        analyzer = AudioAnalyzer(this, repository) { playback.isPlaying.value }
    }
}
