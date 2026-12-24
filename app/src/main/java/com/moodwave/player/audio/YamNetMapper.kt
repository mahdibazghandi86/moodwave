package com.moodwave.player.audio

import kotlin.math.abs

/** Result of the YAMNet model mapped to simple mood numbers. */
data class YamNetMood(
    /** 0..100: how energetic the song sounds. */
    val energyScore: Int,
    /** 0..100: how calm or relaxed the song sounds. */
    val calmScore: Int,
    /** Energetic, Calm, Sad or Balanced. */
    val moodLabel: String,
    /** 0..1: how sure the model is about the result. */
    val confidence: Float,
    /** Top five model classes with their probabilities, for debugging. */
    val topClasses: List<Pair<String, Float>> = emptyList()
)

/**
 * Pure mapping from YAMNet class scores (521 AudioSet classes) to energy,
 * calm and a mood label. It has no Android dependencies, so it can be tested
 * on the JVM with plain score arrays.
 */
object YamNetMapper {
    const val MODEL_VERSION = 1
    const val MODEL_SOURCE = "model-v1"
    const val ENERGY = "Energetic"
    const val CALM = "Calm"
    const val SAD = "Sad"
    const val BALANCED = "Balanced"

    /** AudioSet classes that sound energetic. */
    val energyClasses: List<String> = listOf(
        "Dance music",
        "Electronic dance music",
        "Electronic music",
        "Electronica",
        "House music",
        "Techno",
        "Dubstep",
        "Trance music",
        "Drum and bass",
        "Rock music",
        "Heavy metal",
        "Punk rock",
        "Hip hop music",
        "Exciting music",
        "Angry music",
        "Disco",
        "Ska"
    )

    /** AudioSet classes that sound calm and relaxed. */
    val calmClasses: List<String> = listOf(
        "Lullaby",
        "Tender music",
        "Classical music",
        "Ambient music",
        "New-age music",
        "Background music",
        "Soundtrack music"
    )

    val sadClasses: List<String> = listOf(
        "Sad music",
        "Tender music"
    )

    private val happyClasses: List<String> = listOf(
        "Happy music",
        "Exciting music",
        "Dance music"
    )

    /** Score curve: raw model strength 0.2 gives 50, 0.5 gives about 71. */
    private const val SATURATION = 0.20f

    const val WINDOW_SAMPLES = 15600
    const val EXPECTED_CLASSES = 521

    /**
     * Maps one averaged score array to mood numbers.
     * [scores] and [labels] use the same order as the YAMNet output.
     */
    fun map(scores: FloatArray, labels: List<String>): YamNetMood {
        if (scores.isEmpty() || labels.isEmpty()) {
            return YamNetMood(0, 0, BALANCED, 0f)
        }
        val indexOf = HashMap<String, Int>(labels.size * 2)
        for (i in labels.indices) indexOf[labels[i]] = i

        fun prob(label: String): Float {
            val i = indexOf[label] ?: return 0f
            return scores.getOrElse(i) { 0f }.coerceIn(0f, 1f)
        }

        val energyRaw = topMean(energyClasses.map { prob(it) })
        val calmRaw = topMean(calmClasses.map { prob(it) })
        val sadRaw = topMean(sadClasses.map { prob(it) })
        val happyRaw = topMean(happyClasses.map { prob(it) })

        val energyScore = scoreOf(energyRaw)
        val calmScore = scoreOf(calmRaw)
        val sadScore = scoreOf(sadRaw)

        val moodLabel = when {
            energyScore >= 65 -> ENERGY
            calmScore >= 65 && energyScore <= 35 -> CALM
            sadScore >= 55 -> SAD
            else -> BALANCED
        }

        val musicProb = prob("Music")
        val separation = abs(energyScore - calmScore) / 100f
        val happySad = (happyRaw - sadRaw).coerceIn(-0.5f, 0.5f) + 0.5f
        val confidence = (0.45f * musicProb + 0.35f * separation + 0.20f * happySad)
            .coerceIn(0f, 1f)

        val top = scores.withIndex()
            .sortedByDescending { it.value }
            .take(5)
            .map { (i, v) -> (labels.getOrElse(i) { i.toString() }) to v.coerceIn(0f, 1f) }

        return YamNetMood(
            energyScore = energyScore,
            calmScore = calmScore,
            moodLabel = moodLabel,
            confidence = confidence,
            topClasses = top
        )
    }

    /** How much the model result counts against the current audio analysis. */
    const val MODEL_WEIGHT = 0.60f

    /**
     * Mixes the YAMNet result (60%) with the current spectral analysis (40%)
     * so songs the model knows poorly, like Persian music, still stay useful.
     */
    fun mergeInto(base: com.moodwave.player.model.AudioFeatures, model: YamNetMood): com.moodwave.player.model.AudioFeatures {
        val modelEnergy = model.energyScore.coerceIn(0, 100) / 100f
        val modelCalm = model.calmScore.coerceIn(0, 100) / 100f
        val keep = 1f - MODEL_WEIGHT
        val energy = (MODEL_WEIGHT * modelEnergy + keep * base.energy).coerceIn(0f, 1f)
        val danceability = (MODEL_WEIGHT * modelEnergy + keep * base.danceability).coerceIn(0f, 1f)
        val acousticness = (MODEL_WEIGHT * modelCalm + keep * base.acousticness).coerceIn(0f, 1f)
        return base.copy(
            energy = energy,
            danceability = danceability,
            acousticness = acousticness,
            analyzed = true,
            source = MODEL_SOURCE,
            energyScore = model.energyScore.coerceIn(0, 100),
            calmScore = model.calmScore.coerceIn(0, 100),
            moodLabel = model.moodLabel.ifBlank { BALANCED },
            modelVersion = MODEL_VERSION,
            modelConfidence = model.confidence.coerceIn(0f, 1f)
        )
    }

    /** Averages the two strongest class scores in a group. */
    private fun topMean(values: List<Float>): Float {
        if (values.isEmpty()) return 0f
        val sorted = values.sortedDescending()
        return if (sorted.size == 1) sorted[0] else (sorted[0] + sorted[1]) / 2f
    }

    /** Maps raw class strength 0..1 to a 0..100 score with a soft curve. */
    private fun scoreOf(raw: Float): Int {
        val r = raw.coerceIn(0f, 1f)
        if (r <= 0f) return 0
        return ((r / (r + SATURATION)) * 100f).toInt().coerceIn(0, 100)
    }
}
