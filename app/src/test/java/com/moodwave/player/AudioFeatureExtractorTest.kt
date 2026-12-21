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
        // Not really analyzed, so a later scan can try again.
        assertTrue(!features.analyzed)
        assertEquals("audio-short", features.source)
    }

    private fun tone(freqs: List<Double>, seconds: Int = 8, sampleRate: Int = 16000): FloatArray {
        val samples = FloatArray(sampleRate * seconds)
        for (i in samples.indices) {
            var v = 0.0
            for (f in freqs) v += sin(2.0 * PI * f * i / sampleRate)
            samples[i] = (v / freqs.size * 0.5).toFloat()
        }
        return samples
    }

    @Test
    fun steadyToneLooksMoreInstrumentalThanMovingVoiceLikeTone() {
        val steady = AudioFeatureExtractor.analyze(tone(listOf(440.0)), 16000)
        // Voice-like: the pitch jumps across the voice band, like syllables.
        val sampleRate = 16000
        val seconds = 8
        val moving = FloatArray(sampleRate * seconds)
        val segment = sampleRate / 5
        for (i in moving.indices) {
            val high = (i / segment) % 2 == 0
            val freq = if (high) 1200.0 else 300.0
            val vowel = sin(2.0 * PI * freq * i / sampleRate) +
                0.5 * sin(2.0 * PI * freq * 2.0 * i / sampleRate)
            moving[i] = (vowel * 0.35).toFloat()
        }
        val vocalLike = AudioFeatureExtractor.analyze(moving, sampleRate)
        assertTrue(
            "steady ${steady.instrumentalness} vs moving ${vocalLike.instrumentalness}",
            steady.instrumentalness > vocalLike.instrumentalness + 0.10f
        )
        assertTrue(steady.instrumentalness in 0f..1f)
        assertTrue(vocalLike.instrumentalness in 0f..1f)
    }

    @Test
    fun majorChordSoundsHappierThanMinorChord() {
        val major = AudioFeatureExtractor.analyze(tone(listOf(261.63, 329.63, 392.0)), 16000)
        val minor = AudioFeatureExtractor.analyze(tone(listOf(261.63, 311.13, 392.0)), 16000)
        assertTrue("major ${major.valence} vs minor ${minor.valence}", major.valence > minor.valence)
    }

    @Test
    fun noiseDoesNotGetAnExtremeValenceFromTheModeGuess() {
        val sampleRate = 16000
        val random = java.util.Random(7L)
        val noise = FloatArray(sampleRate * 8) { (random.nextFloat() * 2f - 1f) * 0.3f }
        val features = AudioFeatureExtractor.analyze(noise, sampleRate)
        // Flat chroma means low mode trust, so valence stays near the middle.
        assertTrue("noise valence was ${features.valence}", features.valence in 0.25f..0.75f)
        assertTrue(features.instrumentalness in 0f..1f)
    }

    @Test
    fun unknownSongsGetNeutralFeaturesWithoutRandomJitter() {
        val first = HeuristicFeatures.fromTrack(track("Some Plain Song"))
        val second = HeuristicFeatures.fromTrack(
            Track(
                id = 99,
                title = "Another Tune",
                artist = "Different Artist",
                album = "Different Album",
                albumId = 99,
                durationMs = 200_000L,
                genre = "",
                year = 2020,
                trackNumber = 1,
                dateAddedSec = 0,
                dateModifiedSec = 0,
                uri = "content://media/external/audio/media/99",
                albumArtUri = "",
                mimeType = "audio/mpeg"
            )
        )
        // No genre and no mood words: both are neutral, not lucky or unlucky.
        assertEquals(first, second)
        assertEquals(0.5f, first.energy, 0.001f)
        assertEquals(0.5f, first.valence, 0.001f)
        assertEquals(110f, first.tempo, 0.001f)
        assertTrue(!first.analyzed)
        assertEquals("heuristic", first.source)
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
