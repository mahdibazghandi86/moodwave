package com.moodwave.player

import com.moodwave.player.audio.YamNetMapper
import com.moodwave.player.model.AudioFeatures
import com.moodwave.player.model.Mood
import com.moodwave.player.model.Moods
import com.moodwave.player.model.PlaylistEntry
import com.moodwave.player.model.sanitizeMixEntries
import com.moodwave.player.model.sanitized
import com.moodwave.player.ui.components.ImageSizing
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * Tests for the crash fixes in v1.4.5: bad numbers must never reach JSON or
 * the mix math, saved mixes must not contain repeated rows, and huge cover
 * photos must be decoded small.
 */
class StabilityTest {

    private fun entry(id: Long, score: Float = 0.5f) = PlaylistEntry(
        trackId = id,
        reason = "test",
        score = score,
        moodLabel = "Balanced",
        isDiscovery = false,
        phase = "Familiar"
    )

    // ------------------------------------------------------- bad feature numbers

    @Test
    fun featuresWithNaNOrInfinityAreRepaired() {
        val bad = AudioFeatures(
            energy = Float.NaN,
            valence = Float.POSITIVE_INFINITY,
            tempo = Float.NaN,
            danceability = Float.NEGATIVE_INFINITY,
            acousticness = Float.NaN,
            brightness = Float.POSITIVE_INFINITY,
            loudnessDb = Float.NaN,
            instrumentalness = Float.NaN,
            analyzed = true,
            source = "audio",
            energyScore = 500,
            calmScore = -50,
            moodLabel = "",
            modelVersion = -3,
            modelConfidence = Float.NaN
        )
        val safe = bad.sanitized()

        assertTrue(safe.energy.isFinite() && safe.energy in 0f..1f)
        assertTrue(safe.valence.isFinite() && safe.valence in 0f..1f)
        assertTrue(safe.tempo.isFinite() && safe.tempo in 30f..300f)
        assertTrue(safe.danceability.isFinite() && safe.danceability in 0f..1f)
        assertTrue(safe.acousticness.isFinite() && safe.acousticness in 0f..1f)
        assertTrue(safe.brightness.isFinite() && safe.brightness in 0f..1f)
        assertTrue(safe.loudnessDb.isFinite() && safe.loudnessDb in -120f..20f)
        assertTrue(safe.instrumentalness.isFinite() && safe.instrumentalness in 0f..1f)
        assertTrue(safe.modelConfidence.isFinite() && safe.modelConfidence in 0f..1f)
        assertTrue(safe.energyScore in -1..100)
        assertTrue(safe.calmScore in -1..100)
        assertTrue(safe.modelVersion >= 0)
        // The mood rule must answer without throwing.
        assertNotNull(Moods.of(bad))
    }

    @Test
    fun validFeaturesAreNotChanged() {
        val good = AudioFeatures(
            energy = 0.72f,
            valence = 0.61f,
            tempo = 118f,
            danceability = 0.7f,
            acousticness = 0.15f,
            brightness = 0.6f,
            loudnessDb = -9.5f,
            instrumentalness = 0.3f,
            analyzed = true,
            source = "model-v2",
            energyScore = 74,
            calmScore = 18,
            moodLabel = "Energetic",
            modelVersion = 2,
            modelConfidence = 0.8f
        )
        assertEquals(good, good.sanitized())
        assertEquals(Mood.ENERGETIC, good.mood)
    }

    @Test
    fun modelScoresThatAreNaNGiveNeutralResultWithoutCrash() {
        val labels = File("src/main/assets/yamnet_labels.txt")
            .readLines().map { it.trim() }.filter { it.isNotEmpty() }
        assertEquals(521, labels.size)

        val scores = FloatArray(labels.size) { Float.NaN }
        val mapped = YamNetMapper.map(scores, labels)
        assertEquals(0, mapped.energyScore)
        assertEquals(0, mapped.calmScore)
        assertEquals(YamNetMapper.BALANCED, mapped.moodLabel)
        assertTrue(mapped.confidence.isFinite() && mapped.confidence in 0f..1f)

        val aggregated = YamNetMapper.aggregate(listOf(scores, scores), labels)
        assertNotNull(aggregated)
        assertEquals(0, aggregated!!.energyScore)
        assertEquals(0, aggregated.calmScore)

        val nanBase = AudioFeatures(
            energy = Float.NaN, valence = Float.NaN, tempo = Float.NaN,
            danceability = Float.NaN, acousticness = Float.NaN, brightness = Float.NaN,
            loudnessDb = Float.NaN
        )
        val merged = YamNetMapper.mergeInto(nanBase, mapped)
        assertTrue(merged.energy.isFinite() && merged.energy in 0f..1f)
        assertTrue(merged.acousticness.isFinite() && merged.acousticness in 0f..1f)
        assertTrue(merged.danceability.isFinite() && merged.danceability in 0f..1f)
        assertTrue(merged.energyScore in 0..100)
        assertTrue(merged.calmScore in 0..100)
    }

    // ------------------------------------------------------- saved mix rows

    @Test
    fun sanitizeMixEntriesDropsRepeatedAndInvalidRows() {
        val rows = listOf(
            entry(10),
            entry(20),
            entry(10), // repeated song id: crashes a list that keys rows by id
            entry(0),
            entry(-4),
            entry(20)
        )
        val clean = sanitizeMixEntries(rows)
        assertEquals(listOf(10L, 20L), clean.map { it.trackId })
    }

    @Test
    fun sanitizeMixEntriesKeepsGoodScoresAndFixesBadOnes() {
        val clean = sanitizeMixEntries(
            listOf(entry(1, 0.75f), entry(2, Float.NaN), entry(3, Float.POSITIVE_INFINITY))
        )
        assertEquals(3, clean.size)
        assertEquals(0.75f, clean[0].score, 0.0001f)
        assertEquals(0f, clean[1].score, 0.0001f)
        assertEquals(0f, clean[2].score, 0.0001f)
        assertTrue(clean.all { it.score.isFinite() })
    }

    @Test
    fun emptyMixStaysEmpty() {
        assertTrue(sanitizeMixEntries(emptyList()).isEmpty())
    }

    // ------------------------------------------------------- cover size

    @Test
    fun hugeCoverPhotoIsDecodedSmall() {
        // A 12 megapixel phone photo: 4000 x 3000.
        val sample = ImageSizing.inSampleSize(4000, 3000)
        assertEquals(8, sample)
        assertTrue(4000 / sample <= ImageSizing.MAX_ART_PX)
        assertTrue(3000 / sample <= ImageSizing.MAX_ART_PX)
        // Every side of a very large image is capped far below its real size.
        val huge = ImageSizing.inSampleSize(12000, 9000)
        assertTrue(12000 / huge <= ImageSizing.MAX_ART_PX)
        assertTrue(9000 / huge <= ImageSizing.MAX_ART_PX)
        val extreme = ImageSizing.inSampleSize(100000, 100000)
        assertTrue(extreme <= 256)
        assertTrue(100000 / extreme <= ImageSizing.MAX_ART_PX)
    }

    @Test
    fun smallCoverPhotoIsNotScaled() {
        assertEquals(1, ImageSizing.inSampleSize(512, 512))
        assertEquals(1, ImageSizing.inSampleSize(300, 200))
        assertEquals(2, ImageSizing.inSampleSize(1024, 1024))
    }

    @Test
    fun unknownImageSizeDoesNotBreak() {
        assertEquals(1, ImageSizing.inSampleSize(0, 0))
        assertEquals(1, ImageSizing.inSampleSize(-10, 200))
        assertEquals(1, ImageSizing.inSampleSize(400, 400, 0))
    }

    @Test
    fun sampleSizeIsAlwaysAPowerOfTwo() {
        for (size in listOf(600, 1000, 1500, 2048, 3000, 4096, 8192, 16000)) {
            val sample = ImageSizing.inSampleSize(size, size)
            assertTrue("sample $sample for $size", sample > 0 && (sample and (sample - 1)) == 0)
            assertTrue(size / sample <= ImageSizing.MAX_ART_PX)
            assertNotEquals(0, sample)
        }
    }
}
