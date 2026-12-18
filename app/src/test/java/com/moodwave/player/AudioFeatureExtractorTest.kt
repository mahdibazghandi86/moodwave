package com.moodwave.player

import com.moodwave.player.audio.AudioFeatureExtractor
import com.moodwave.player.audio.HeuristicFeatures
import com.moodwave.player.model.Mood
import com.moodwave.player.model.Track
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.PI
import kotlin.math.exp
import kotlin.math.sin

class AudioFeatureExtractorTest {
    private fun clickTrack(bpm: Double, seconds: Int = 30, sampleRate: Int = 16000): FloatArray {
        val samples = FloatArray(sampleRate * seconds)
        val beatSec = 60.0 / bpm
        val burstSec = 0.05
        val burstLen = (burstSec * sampleRate).toInt()
        var beat = 0.0
        while (beat + burstSec < seconds) {
            val start = (beat * sampleRate).toInt()
            for (i in 0 until burstLen) {
                if (start + i >= samples.size) break
                val env = exp(-i / (burstLen * 0.22))
                val tone = sin(2.0 * PI * 900.0 * i / sampleRate) * 0.7
                samples[start + i] += (env * tone).toFloat()
            }
            beat += beatSec
        }
        return samples
    }

    @Test
    fun estimatesTempoNear120Bpm() {
        val samples = clickTrack(120.0)
        val features = AudioFeatureExtractor.analyze(samples, 16000)
        assertTrue("tempo was ${features.tempo}", features.tempo in 114f..126f)
        assertTrue(features.analyzed)
        assertEquals("audio", features.source)
        assertTrue(features.energy in 0f..1f)
        assertTrue(features.valence in 0f..1f)
        assertTrue(features.danceability in 0f..1f)
        assertTrue(features.brightness in 0f..1f)
    }

    @Test
    fun shortInputFallsBackToDefault() {
        val features = AudioFeatureExtractor.analyze(FloatArray(100), 16000)
        assertTrue(features.analyzed)
        assertEquals("audio-short", features.source)
    }

    @Test
    fun louderAudioHasMoreEnergyThanQuietAudio() {
        val samples = clickTrack(120.0, seconds = 8)
        val quiet = FloatArray(samples.size) { samples[it] * 0.05f }
        val loudFeatures = AudioFeatureExtractor.analyze(samples, 16000)
        val quietFeatures = AudioFeatureExtractor.analyze(quiet, 16000)
        assertTrue(loudFeatures.energy > quietFeatures.energy)
    }

    private fun track(title: String, genre: String = "") = Track(
        id = 1,
        title = title,
        artist = "Artist",
        album = "Album",
        albumId = 1,
        durationMs = 200_000L,
        genre = genre,
        year = 2020,
        trackNumber = 1,
        dateAddedSec = 0,
        dateModifiedSec = 0,
        uri = "content://media/external/audio/media/1",
        albumArtUri = "",
        mimeType = "audio/mpeg"
    )

    @Test
    fun sadTitlesGetLowerValenceThanHappyTitles() {
        val sad = HeuristicFeatures.fromTrack(track("Sad goodbye, alone in tears"))
        val happy = HeuristicFeatures.fromTrack(track("Happy dance party sunshine"))
        assertTrue(sad.valence < happy.valence)
        assertTrue(sad.mood == Mood.SAD || sad.mood == Mood.MELANCHOLIC)
        assertTrue(happy.mood == Mood.UPLIFTING || happy.mood == Mood.ENERGETIC)
    }

    @Test
    fun persianMoodWordsAreUnderstood() {
        val sad = HeuristicFeatures.fromTrack(track("دلتنگ‌ترین آدم"))
        val happy = HeuristicFeatures.fromTrack(track("جشن تولد شاد"))
        assertTrue(sad.valence < 0.45f)
        assertTrue(happy.valence > 0.55f)
    }

    @Test
    fun genresShapeEnergy() {
        val metal = HeuristicFeatures.fromTrack(track("Track", "Metal"))
        val classical = HeuristicFeatures.fromTrack(track("Track", "Classical"))
        assertTrue(metal.energy > classical.energy)
        assertTrue(metal.tempo > classical.tempo)
    }
}
