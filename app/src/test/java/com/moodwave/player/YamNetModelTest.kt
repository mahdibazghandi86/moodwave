package com.moodwave.player

import com.moodwave.player.audio.YamNetMapper
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.security.MessageDigest

class YamNetModelTest {

    private val assetsDir = File("src/main/assets")
    private val modelFile = File(assetsDir, "yamnet.tflite")
    private val labelsFile = File(assetsDir, "yamnet_labels.txt")

    private fun labels(): List<String> =
        labelsFile.readLines().map { it.trim() }.filter { it.isNotEmpty() }

    private fun scoresFor(vararg pairs: Pair<String, Float>): FloatArray {
        val labels = labels()
        val scores = FloatArray(labels.size)
        for ((name, value) in pairs) {
            val index = labels.indexOf(name)
            assertTrue("label $name must exist in yamnet_labels.txt", index >= 0)
            scores[index] = value
        }
        return scores
    }

    @Test
    fun modelFileIsPresentAndValid() {
        assertTrue("yamnet.tflite is missing", modelFile.exists())
        val bytes = modelFile.readBytes()
        assertEquals(4_126_810, bytes.size)
        val digest = MessageDigest.getInstance("SHA-256").digest(bytes)
            .joinToString("") { "%02x".format(it) }
        assertEquals("4d8b4a53282dc83ef04e3e7dbc4fbc98082e34e44ed798e16c3a0cdd4c584faf", digest)
        // A TensorFlow Lite flatbuffer starts with a 4-byte offset, then the magic "TFL3".
        assertEquals("TFL3", String(bytes, 4, 4, Charsets.US_ASCII))
    }

    @Test
    fun labelsMatchTheModelClasses() {
        val labels = labels()
        assertEquals(521, labels.size)
        assertEquals("Speech", labels[0])
        assertEquals("Music", labels[132])
        assertEquals("Dance music", labels[269])
        assertEquals("Lullaby", labels[266])
        assertEquals("Happy music", labels[271])
        assertEquals("Sad music", labels[272])
        assertEquals("Tender music", labels[273])
        assertEquals("Exciting music", labels[274])
        // Every class the mapper uses must exist in the label file.
        val required = YamNetMapper.energyClasses + YamNetMapper.calmClasses + YamNetMapper.sadClasses
        for (name in required) {
            assertTrue("missing class: $name", labels.contains(name))
        }
    }

    @Test
    fun strongDanceScoreIsEnergetic() {
        val result = YamNetMapper.map(
            scoresFor(
                "Music" to 0.9f,
                "Dance music" to 0.8f,
                "Exciting music" to 0.6f
            ),
            labels()
        )
        assertTrue(result.energyScore >= 65)
        assertEquals(YamNetMapper.ENERGY, result.moodLabel)
        assertTrue(result.confidence > 0.6f)
        assertTrue(result.topClasses.isNotEmpty())
    }

    @Test
    fun strongLullabyScoreIsCalm() {
        val result = YamNetMapper.map(
            scoresFor(
                "Music" to 0.8f,
                "Lullaby" to 0.7f,
                "Tender music" to 0.5f
            ),
            labels()
        )
        assertTrue(result.calmScore >= 65)
        assertEquals(YamNetMapper.CALM, result.moodLabel)
    }

    @Test
    fun strongSadScoreIsSad() {
        val result = YamNetMapper.map(
            scoresFor(
                "Music" to 0.7f,
                "Sad music" to 0.6f
            ),
            labels()
        )
        assertEquals(YamNetMapper.SAD, result.moodLabel)
    }

    @Test
    fun noMusicSignalIsBalancedWithLowConfidence() {
        val result = YamNetMapper.map(scoresFor("Speech" to 0.9f), labels())
        assertEquals(0, result.energyScore)
        assertEquals(0, result.calmScore)
        assertEquals(YamNetMapper.BALANCED, result.moodLabel)
        assertTrue(result.confidence < 0.5f)
    }

    @Test
    fun scoresAlwaysStayInRange() {
        val result = YamNetMapper.map(scoresFor("Music" to 1f, "Dance music" to 1f, "Exciting music" to 1f), labels())
        assertTrue(result.energyScore in 0..100)
        assertTrue(result.calmScore in 0..100)
        assertTrue(result.confidence in 0f..1f)
    }

    @Test
    fun modelResultIsBlendedWithCurrentAnalysis() {
        val base = com.moodwave.player.model.AudioFeatures(
            energy = 0.2f,
            valence = 0.4f,
            tempo = 95f,
            danceability = 0.3f,
            acousticness = 0.1f,
            brightness = 0.5f,
            loudnessDb = -14f,
            analyzed = true,
            source = "audio"
        )
        val model = YamNetMapper.map(
            scoresFor("Music" to 0.9f, "Dance music" to 0.8f, "Lullaby" to 0.9f, "Tender music" to 0.9f),
            labels()
        )
        val merged = YamNetMapper.mergeInto(base, model)
        val expectedEnergy = 0.6f * (model.energyScore / 100f) + 0.4f * 0.2f
        val expectedCalm = 0.6f * (model.calmScore / 100f) + 0.4f * 0.1f
        assertEquals(expectedEnergy, merged.energy, 0.0001f)
        assertEquals(expectedCalm, merged.acousticness, 0.0001f)
        assertEquals(0.6f * (model.energyScore / 100f) + 0.4f * 0.3f, merged.danceability, 0.0001f)
        assertEquals(model.energyScore, merged.energyScore)
        assertEquals(model.calmScore, merged.calmScore)
        assertEquals(model.moodLabel, merged.moodLabel)
        assertEquals(YamNetMapper.MODEL_VERSION, merged.modelVersion)
        assertEquals(YamNetMapper.MODEL_SOURCE, merged.source)
        assertTrue(merged.analyzed)
        assertEquals(0.4f, merged.valence, 0.0001f)
        assertEquals(95f, merged.tempo, 0.0001f)
    }

    @Test
    fun mergeKeepsScoresInRange() {
        val base = com.moodwave.player.model.AudioFeatures(
            energy = 1f, valence = 1f, tempo = 200f, danceability = 1f,
            acousticness = 1f, brightness = 1f, loudnessDb = 0f
        )
        val model = com.moodwave.player.audio.YamNetMood(
            energyScore = 150, calmScore = -20, moodLabel = "", confidence = 2f
        )
        val merged = YamNetMapper.mergeInto(base, model)
        assertTrue(merged.energy in 0f..1f)
        assertTrue(merged.calmScore in 0..100)
        assertEquals(YamNetMapper.BALANCED, merged.moodLabel)
        assertEquals(1f, merged.modelConfidence, 0.0001f)
    }

    @Test
    fun emptyInputGivesNeutralResult() {
        val result = YamNetMapper.map(FloatArray(0), emptyList())
        assertEquals(YamNetMapper.BALANCED, result.moodLabel)
        assertEquals(0, result.energyScore)
        assertEquals(0, result.calmScore)
    }
}
