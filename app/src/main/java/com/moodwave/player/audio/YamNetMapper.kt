package com.moodwave.player.audio

import com.moodwave.player.model.AudioFeatures
import com.moodwave.player.model.sanitized
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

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
 *
 * Version 2 fixes a calibration problem: generic classes such as
 * "Background music" or "Tender music" fire on almost any music, so calm was
 * too easy to reach, while specific dance genres are often weak. Each class now
 * has a weight, calm is reduced by energy evidence, loud sections count more
 * than the average, and tempo/loudness from the audio analysis adjust the final
 * numbers.
 */
object YamNetMapper {
    const val MODEL_VERSION = 2
    const val MODEL_SOURCE = "model-v2"
    const val ENERGY = "Energetic"
    const val CALM = "Calm"
    const val SAD = "Sad"
    const val BALANCED = "Balanced"

    /** Score needed to call a song Energetic. */
    const val ENERGETIC_MIN = 60

    /** Score needed to call a song Calm, and the highest energy it may have. */
    const val CALM_MIN = 60
    const val CALM_MAX_ENERGY = 30

    const val SAD_MIN = 55
    const val SAD_MAX_ENERGY = 45

    /**
     * AudioSet classes that sound energetic, with their weight.
     * Dance, electronic and urban genres weigh the most, because a dance or pop
     * song is the main case these scores must get right.
     */
    private val energyWeights: Map<String, Float> = linkedMapOf(
        "Dance music" to 1.0f,
        "Electronic dance music" to 1.0f,
        "House music" to 0.95f,
        "Techno" to 0.95f,
        "Dubstep" to 0.95f,
        "Trance music" to 0.95f,
        "Drum and bass" to 0.95f,
        "Hip hop music" to 0.95f,
        "Exciting music" to 0.90f,
        "Disco" to 0.90f,
        "Electronica" to 0.90f,
        "Electronic music" to 0.85f,
        "Pop music" to 0.85f,
        "Heavy metal" to 0.85f,
        "Rock music" to 0.80f,
        "Punk rock" to 0.80f,
        "Rock and roll" to 0.75f,
        "Angry music" to 0.75f,
        "Ska" to 0.75f,
        "Funk" to 0.70f,
        "Afrobeat" to 0.70f,
        "Reggae" to 0.65f,
        "Salsa music" to 0.65f,
        "Happy music" to 0.65f
    )

    /**
     * AudioSet classes that sound calm, with their weight.
     * Generic classes (Background, Soundtrack, Theme music) get a low weight:
     * they also fire on dance and pop songs, so they cannot make a song Calm.
     */
    private val calmWeights: Map<String, Float> = linkedMapOf(
        "Lullaby" to 1.0f,
        "Ambient music" to 0.95f,
        "New-age music" to 0.90f,
        "Tender music" to 0.80f,
        "Classical music" to 0.65f,
        "Background music" to 0.30f,
        "Soundtrack music" to 0.30f,
        "Theme music" to 0.25f
    )

    private val sadWeights: Map<String, Float> = linkedMapOf(
        "Sad music" to 1.0f,
        "Tender music" to 0.60f,
        "Blues" to 0.40f
    )

    private val happyWeights: Map<String, Float> = linkedMapOf(
        "Happy music" to 1.0f,
        "Exciting music" to 0.90f,
        "Dance music" to 0.80f,
        "Pop music" to 0.60f
    )

    /** AudioSet classes that sound energetic. */
    val energyClasses: List<String> = energyWeights.keys.toList()

    /** AudioSet classes that sound calm and relaxed. */
    val calmClasses: List<String> = calmWeights.keys.toList()

    val sadClasses: List<String> = sadWeights.keys.toList()

    /** Windows whose "Music" probability is below this are silence, noise or speech. */
    const val MIN_MUSIC_WINDOW = 0.15f

    /** Share of the loudest windows used for the peak score. */
    private const val PEAK_FRACTION = 0.30f

    /** How much the loud sections count for energy (the rest is the average). */
    private const val PEAK_BLEND = 0.55f

    private const val ENERGY_SATURATION = 0.15f
    private const val CALM_SATURATION = 0.22f
    private const val SAD_SATURATION = 0.20f

    const val WINDOW_SAMPLES = 15600
    const val EXPECTED_CLASSES = 521

    /**
     * Maps one score array to mood numbers.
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
            return safeProbability(scores.getOrElse(i) { 0f })
        }

        val energyStrength = weightedStrength(scores, indexOf, energyWeights)
        val calmStrength = weightedStrength(scores, indexOf, calmWeights)
        val sadStrength = weightedStrength(scores, indexOf, sadWeights)
        val happyStrength = weightedStrength(scores, indexOf, happyWeights)

        val energyScore = scoreOf(energyStrength, ENERGY_SATURATION)
        // Calm and energy are two ends of one line: strong dance/pop/rock
        // evidence pulls the calm score down.
        val calmBase = scoreOf(calmStrength, CALM_SATURATION)
        val calmScore = (calmBase * (1f - 0.75f * energyStrength.coerceIn(0f, 1f)))
            .roundToInt()
            .coerceIn(0, 100)
        val sadScore = scoreOf(sadStrength, SAD_SATURATION)

        val moodLabel = labelOf(energyScore, calmScore, sadScore)

        val musicProb = prob("Music")
        val separation = abs(energyScore - calmScore) / 100f
        val happySad = (happyStrength - sadStrength).coerceIn(-0.5f, 0.5f) + 0.5f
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

    /**
     * Combines the model scores of many windows of one song.
     *
     * Windows with no music (silence, noise, speech) are skipped, so a quiet
     * intro does not lower the song. Energy uses the loud windows too: the top
     * 30% of windows count 55%, the average counts 45%. Calm and sad use the
     * average only, so a short soft moment cannot make a dance song calm.
     */
    fun aggregate(windows: List<FloatArray>, labels: List<String>): YamNetMood? {
        if (windows.isEmpty() || labels.isEmpty()) return null
        val size = windows.minOfOrNull { it.size } ?: 0
        if (size <= 0) return null
        val musicIndex = labels.indexOf("Music")
        val musicWindows = if (musicIndex in 0 until size) {
            windows.filter { safeProbability(it[musicIndex]) >= MIN_MUSIC_WINDOW }
        } else windows
        val kept = musicWindows.ifEmpty { windows }

        val mean = FloatArray(size)
        for (window in kept) {
            for (i in 0 until size) mean[i] += safeProbability(window[i])
        }
        for (i in 0 until size) mean[i] /= kept.size

        val topCount = max(1, (kept.size * PEAK_FRACTION).roundToInt())
        val peak = FloatArray(size)
        for (i in 0 until size) {
            val sorted = kept.map { safeProbability(it[i]) }.sortedDescending()
            val n = min(topCount, sorted.size)
            var sum = 0f
            for (k in 0 until n) sum += sorted[k]
            peak[i] = sum / n
        }

        val averageOnly = calmWeights.keys + sadWeights.keys
        val combined = FloatArray(size)
        for (i in 0 until size) {
            val label = labels.getOrElse(i) { "" }
            combined[i] = if (label in averageOnly) {
                mean[i]
            } else {
                (1f - PEAK_BLEND) * mean[i] + PEAK_BLEND * peak[i]
            }
        }
        return map(combined, labels)
    }

    /**
     * Adjusts the model result with tempo, loudness and spectral energy from
     * the audio analysis. Fast, loud and bright songs get more energy and less
     * calm; slow and quiet songs get the opposite. This keeps a dance song with
     * weak genre scores from falling into Calm, and stops a soft song from
     * looking energetic from one noisy model label.
     */
    fun calibrate(model: YamNetMood, base: AudioFeatures): YamNetMood {
        val safe = base.sanitized()
        val fast = ((safe.tempo - 100f) / 40f).coerceIn(0f, 1f)
        val slow = ((95f - safe.tempo) / 35f).coerceIn(0f, 1f)
        val loud = ((safe.loudnessDb + 20f) / 12f).coerceIn(0f, 1f)
        val quiet = ((-14f - safe.loudnessDb) / 12f).coerceIn(0f, 1f)
        val audioEnergy = safe.energy.coerceIn(0f, 1f)

        val drive = (0.45f * fast + 0.35f * loud + 0.20f * audioEnergy).coerceIn(0f, 1f)
        val calmHint = (0.50f * slow + 0.30f * quiet + 0.20f * (1f - audioEnergy))
            .coerceIn(0f, 1f)

        val energyScore = (model.energyScore.coerceIn(0, 100) + 35f * drive - 12f * calmHint)
            .roundToInt()
            .coerceIn(0, 100)
        val calmScore = (model.calmScore.coerceIn(0, 100) - 22f * drive + 12f * calmHint)
            .roundToInt()
            .coerceIn(0, 100)

        val sadScore = if (model.moodLabel == SAD) SAD_MIN else 0
        val label = labelOf(energyScore, calmScore, sadScore)
        return model.copy(
            energyScore = energyScore,
            calmScore = calmScore,
            moodLabel = label
        )
    }

    /** How much the model result counts against the current audio analysis. */
    const val MODEL_WEIGHT = 0.60f

    /**
     * Mixes the YAMNet result (60%) with the current spectral analysis (40%)
     * so songs the model knows poorly, like Persian music, still stay useful.
     * The scores are first calibrated with tempo and loudness.
     */
    fun mergeInto(base: AudioFeatures, model: YamNetMood): AudioFeatures {
        val safeBase = base.sanitized()
        val tuned = calibrate(model, safeBase)
        val modelEnergy = tuned.energyScore.coerceIn(0, 100) / 100f
        val modelCalm = tuned.calmScore.coerceIn(0, 100) / 100f
        val keep = 1f - MODEL_WEIGHT
        val energy = (MODEL_WEIGHT * modelEnergy + keep * safeBase.energy).coerceIn(0f, 1f)
        val danceability = (MODEL_WEIGHT * modelEnergy + keep * safeBase.danceability).coerceIn(0f, 1f)
        val acousticness = (MODEL_WEIGHT * modelCalm + keep * safeBase.acousticness).coerceIn(0f, 1f)
        return safeBase.copy(
            energy = energy,
            danceability = danceability,
            acousticness = acousticness,
            analyzed = true,
            source = MODEL_SOURCE,
            energyScore = tuned.energyScore.coerceIn(0, 100),
            calmScore = tuned.calmScore.coerceIn(0, 100),
            moodLabel = tuned.moodLabel.ifBlank { BALANCED },
            modelVersion = MODEL_VERSION,
            modelConfidence = tuned.confidence.coerceIn(0f, 1f)
        )
    }

    private fun labelOf(energyScore: Int, calmScore: Int, sadScore: Int): String {
        return when {
            energyScore >= ENERGETIC_MIN -> ENERGY
            calmScore >= CALM_MIN && energyScore <= CALM_MAX_ENERGY -> CALM
            sadScore >= SAD_MIN && energyScore <= SAD_MAX_ENERGY -> SAD
            else -> BALANCED
        }
    }

    /**
     * Strength of one class group: the strongest weighted class counts 60%,
     * the next two add up to 40%. More than one matching class makes the group
     * stronger, but one clear class is enough.
     */
    private fun weightedStrength(
        scores: FloatArray,
        indexOf: Map<String, Int>,
        weights: Map<String, Float>
    ): Float {
        val values = ArrayList<Float>()
        for ((name, weight) in weights) {
            val i = indexOf[name] ?: continue
            val p = safeProbability(scores.getOrElse(i) { 0f }) * weight
            if (p > 0f) values.add(p)
        }
        if (values.isEmpty()) return 0f
        values.sortDescending()
        val shares = floatArrayOf(0.60f, 0.25f, 0.15f)
        var sum = 0f
        var used = 0f
        for (k in 0 until min(3, values.size)) {
            sum += values[k] * shares[k]
            used += shares[k]
        }
        return if (used > 0f) (sum / used).coerceIn(0f, 1f) else 0f
    }

    /** Maps raw class strength 0..1 to a 0..100 score with a soft curve. */
    private fun scoreOf(raw: Float, saturation: Float): Int {
        if (!raw.isFinite()) return 0
        val r = raw.coerceIn(0f, 1f)
        if (r <= 0f) return 0
        return ((r / (r + saturation)) * 100f).toInt().coerceIn(0, 100)
    }

    /** A model output of NaN or Infinity must count as zero, never reach rounding or JSON. */
    private fun safeProbability(value: Float): Float =
        if (value.isFinite()) value.coerceIn(0f, 1f) else 0f
}
