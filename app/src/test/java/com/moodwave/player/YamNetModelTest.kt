package com.moodwave.player

import com.moodwave.player.audio.YamNetMood
import com.moodwave.player.audio.YamNetMapper
import com.moodwave.player.model.AudioFeatures
import com.moodwave.player.model.Mood
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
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

    private fun base(
        energy: Float,
        tempo: Float,
        loudnessDb: Float,
        valence: Float = 0.7f,
        danceability: Float = 0.7f
    ) = AudioFeatures(
        energy = energy,
        valence = valence,
        tempo = tempo,
        danceability = danceability,
        acousticness = 0.1f,
        brightness = 0.5f,
        loudnessDb = loudnessDb,
        analyzed = true,
        source = "audio"
    )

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
    fun modelVersionIsBumpedSoOldSongsAreAnalyzedAgain() {
        assertEquals(2, YamNetMapper.MODEL_VERSION)
        assertEquals("model-v2", YamNetMapper.MODEL_SOURCE)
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
        assertTrue(result.energyScore >= 60)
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
        assertTrue(result.calmScore >= 60)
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
    fun emptyInputGivesNeutralResult() {
        val result = YamNetMapper.map(FloatArray(0), emptyList())
        assertEquals(YamNetMapper.BALANCED, result.moodLabel)
        assertEquals(0, result.energyScore)
        assertEquals(0, result.calmScore)
    }

    // ---------------------------------------------------------------- calibration

    /**
     * The Belly Dancer case: a dance/pop song with weak genre scores and
     * generic calm classes that fire on any music. It must not be Calm.
     */
    @Test
    fun danceSongWithGenericCalmClassesIsEnergetic() {
        val mapped = YamNetMapper.map(
            scoresFor(
                "Music" to 0.85f,
                "Dance music" to 0.28f,
                "Pop music" to 0.22f,
                "Electronic dance music" to 0.12f,
                "Hip hop music" to 0.08f,
                "Tender music" to 0.35f,
                "Background music" to 0.30f,
                "Soundtrack music" to 0.25f,
                "Classical music" to 0.15f
            ),
            labels()
        )
        assertNotEquals(YamNetMapper.CALM, mapped.moodLabel)
        assertTrue("calm score must stay under the Calm threshold", mapped.calmScore < 60)
        assertTrue("dance evidence must pass the Energetic threshold", mapped.energyScore >= 60)
        assertEquals(YamNetMapper.ENERGY, mapped.moodLabel)

        val song = base(energy = 0.82f, tempo = 124f, loudnessDb = -8f, valence = 0.65f)
        val merged = YamNetMapper.mergeInto(song, mapped)
        assertTrue(merged.energyScore >= 60)
        assertTrue(merged.calmScore <= 30)
        assertEquals(YamNetMapper.ENERGY, merged.moodLabel)
        assertEquals(Mood.ENERGETIC, merged.mood)
    }

    /** Generic background/soundtrack classes alone must not make a song Calm. */
    @Test
    fun genericCalmClassesAloneAreNotCalm() {
        val mapped = YamNetMapper.map(
            scoresFor(
                "Music" to 0.7f,
                "Background music" to 0.6f,
                "Soundtrack music" to 0.55f,
                "Theme music" to 0.5f,
                "Tender music" to 0.2f
            ),
            labels()
        )
        assertTrue(mapped.calmScore < 60)
        assertNotEquals(YamNetMapper.CALM, mapped.moodLabel)
    }

    /** A real calm song: slow, quiet, lullaby/ambient classes. It must stay Calm. */
    @Test
    fun realCalmAcousticSongIsCalm() {
        val mapped = YamNetMapper.map(
            scoresFor(
                "Music" to 0.8f,
                "Lullaby" to 0.55f,
                "Ambient music" to 0.45f,
                "Tender music" to 0.40f,
                "New-age music" to 0.30f
            ),
            labels()
        )
        assertEquals(0, mapped.energyScore)
        assertTrue(mapped.calmScore >= 60)
        assertEquals(YamNetMapper.CALM, mapped.moodLabel)

        val song = base(energy = 0.18f, tempo = 70f, loudnessDb = -23f, valence = 0.45f, danceability = 0.2f)
        val merged = YamNetMapper.mergeInto(song, mapped)
        assertEquals(YamNetMapper.CALM, merged.moodLabel)
        assertEquals(Mood.CALM, merged.mood)
        assertTrue(merged.calmScore >= 60)
        assertTrue(merged.energyScore <= 30)
    }

    /** A lullaby class cannot win against strong dance evidence. */
    @Test
    fun calmClassWithDanceClassIsNotCalm() {
        val result = YamNetMapper.map(
            scoresFor("Music" to 0.8f, "Dance music" to 0.3f, "Lullaby" to 0.3f),
            labels()
        )
        assertNotEquals(YamNetMapper.CALM, result.moodLabel)
        assertTrue(result.calmScore < 60)
    }

    /** Fast, loud song: the beat lifts a weak model result to Energetic. */
    @Test
    fun loudFastBasePushesWeakDanceModelToEnergetic() {
        val weak = YamNetMood(38, 42, YamNetMapper.BALANCED, 0.4f)
        val tuned = YamNetMapper.calibrate(weak, base(energy = 0.85f, tempo = 128f, loudnessDb = -8f))
        assertTrue(tuned.energyScore >= 60)
        assertTrue(tuned.calmScore <= 30)
        assertEquals(YamNetMapper.ENERGY, tuned.moodLabel)
        // The same weak result on a slow quiet song must not become Energetic.
        val slow = YamNetMapper.calibrate(weak, base(energy = 0.2f, tempo = 68f, loudnessDb = -22f))
        assertTrue(slow.energyScore < 60)
        assertNotEquals(YamNetMapper.ENERGY, slow.moodLabel)
    }

    /** Slow, quiet song with a calm model result stays Calm after calibration. */
    @Test
    fun slowQuietBaseKeepsCalmSongCalm() {
        val calm = YamNetMood(22, 55, YamNetMapper.CALM, 0.6f)
        val tuned = YamNetMapper.calibrate(calm, base(energy = 0.15f, tempo = 68f, loudnessDb = -22f))
        assertTrue(tuned.calmScore >= 60)
        assertTrue(tuned.energyScore <= 30)
        assertEquals(YamNetMapper.CALM, tuned.moodLabel)
    }

    /** A mid-tempo pop song with some calm evidence must not be Calm. */
    @Test
    fun moderateEnergySongIsNotCalm() {
        val mid = YamNetMood(45, 58, YamNetMapper.BALANCED, 0.5f)
        val tuned = YamNetMapper.calibrate(mid, base(energy = 0.65f, tempo = 112f, loudnessDb = -11f))
        assertNotEquals(YamNetMapper.CALM, tuned.moodLabel)
        assertTrue(tuned.energyScore > tuned.calmScore)
    }

    /** A wrong old Calm label cannot win over a high energy score in the mood rule. */
    @Test
    fun oldCalmLabelWithHighEnergyIsNotCalm() {
        val features = AudioFeatures(
            energy = 0.8f, valence = 0.7f, tempo = 124f, danceability = 0.8f,
            acousticness = 0.2f, brightness = 0.6f, loudnessDb = -8f,
            analyzed = true, source = "model-v1",
            energyScore = 72, calmScore = 80, moodLabel = "Calm",
            modelVersion = 1, modelConfidence = 0.7f
        )
        assertEquals(Mood.ENERGETIC, features.mood)
    }

    // ---------------------------------------------------------------- windows

    /**
     * Loud chorus windows must count more than the average, so a quiet intro
     * does not hide the dance beat.
     */
    @Test
    fun loudChorusWindowsRaiseEnergyOverTheAverage() {
        val labels = labels()
        val verse = scoresFor("Music" to 0.8f, "Pop music" to 0.15f, "Tender music" to 0.45f, "Background music" to 0.3f)
        val chorus = scoresFor(
            "Music" to 0.95f, "Dance music" to 0.65f, "Electronic music" to 0.4f,
            "Hip hop music" to 0.3f, "Tender music" to 0.25f, "Background music" to 0.2f
        )
        val windows = listOf(verse, verse, chorus, chorus, chorus)

        val mean = FloatArray(labels.size)
        for (w in windows) for (i in mean.indices) mean[i] += w[i] / windows.size
        val meanOnly = YamNetMapper.map(mean, labels)!!

        val result = YamNetMapper.aggregate(windows, labels)!!
        assertTrue(
            "peak windows must raise energy (${result.energyScore} vs ${meanOnly.energyScore})",
            result.energyScore > meanOnly.energyScore
        )
        assertTrue(result.energyScore >= 60)
        assertEquals(YamNetMapper.ENERGY, result.moodLabel)
        assertTrue("calm uses the average only", result.calmScore < 60)
    }

    /** Silence, noise and speech windows are skipped, so they cannot lower energy. */
    @Test
    fun silentAndSpeechWindowsAreSkipped() {
        val labels = labels()
        val noise = scoresFor("Speech" to 0.9f, "Music" to 0.02f, "Tender music" to 0.6f, "Background music" to 0.5f)
        val dance = scoresFor("Music" to 0.9f, "Dance music" to 0.5f, "Pop music" to 0.4f)
        val windows = listOf(noise, noise, noise, dance, dance)

        val result = YamNetMapper.aggregate(windows, labels)!!
        assertTrue(result.energyScore >= 60)
        assertEquals(YamNetMapper.ENERGY, result.moodLabel)
        assertTrue("quiet non-music windows must not add calm", result.calmScore < 40)
    }

    @Test
    fun aggregateHandlesEmptyAndSingleWindow() {
        assertEquals(null, YamNetMapper.aggregate(emptyList(), labels()))
        val one = scoresFor("Music" to 0.9f, "Dance music" to 0.6f)
        val single = YamNetMapper.aggregate(listOf(one), labels())!!
        val direct = YamNetMapper.map(one, labels())
        assertEquals(direct.energyScore, single.energyScore)
        assertEquals(direct.calmScore, single.calmScore)
    }

    // ---------------------------------------------------------------- merge

    @Test
    fun modelResultIsBlendedWithCurrentAnalysis() {
        val audioBase = AudioFeatures(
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
        val tuned = YamNetMapper.calibrate(model, audioBase)
        val merged = YamNetMapper.mergeInto(audioBase, model)
        val expectedEnergy = 0.6f * (tuned.energyScore / 100f) + 0.4f * 0.2f
        val expectedCalm = 0.6f * (tuned.calmScore / 100f) + 0.4f * 0.1f
        assertEquals(expectedEnergy, merged.energy, 0.0001f)
        assertEquals(expectedCalm, merged.acousticness, 0.0001f)
        assertEquals(0.6f * (tuned.energyScore / 100f) + 0.4f * 0.3f, merged.danceability, 0.0001f)
        assertEquals(tuned.energyScore, merged.energyScore)
        assertEquals(tuned.calmScore, merged.calmScore)
        assertEquals(tuned.moodLabel, merged.moodLabel)
        assertEquals(YamNetMapper.MODEL_VERSION, merged.modelVersion)
        assertEquals(YamNetMapper.MODEL_SOURCE, merged.source)
        assertTrue(merged.analyzed)
        assertEquals(0.4f, merged.valence, 0.0001f)
        assertEquals(95f, merged.tempo, 0.0001f)
    }

    @Test
    fun mergeKeepsScoresInRange() {
        val loudBase = AudioFeatures(
            energy = 1f, valence = 1f, tempo = 200f, danceability = 1f,
            acousticness = 1f, brightness = 1f, loudnessDb = 0f
        )
        val model = YamNetMood(
            energyScore = 150, calmScore = -20, moodLabel = "", confidence = 2f
        )
        val merged = YamNetMapper.mergeInto(loudBase, model)
        assertTrue(merged.energy in 0f..1f)
        assertTrue(merged.energyScore in 0..100)
        assertTrue(merged.calmScore in 0..100)
        assertEquals(YamNetMapper.ENERGY, merged.moodLabel)
        assertEquals(1f, merged.modelConfidence, 0.0001f)
    }

    @Test
    fun neutralScoresGiveBalancedMood() {
        val neutral = AudioFeatures(
            energy = 0.4f, valence = 0.5f, tempo = 100f, danceability = 0.4f,
            acousticness = 0.3f, brightness = 0.5f, loudnessDb = -19f
        )
        val model = YamNetMood(0, 0, "", 0.2f)
        val merged = YamNetMapper.mergeInto(neutral, model)
        assertEquals(YamNetMapper.BALANCED, merged.moodLabel)
        assertTrue(merged.energyScore < 20)
        assertTrue(merged.calmScore < 20)
    }
}
