package com.moodwave.player.audio

import com.moodwave.player.model.AudioFeatures
import com.moodwave.player.model.Track
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.ln
import kotlin.math.log2
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * On-device audio analysis. It estimates tempo, energy, brightness and a
 * valence ("happy" vs "sad") score from PCM audio. These are estimates, not
 * ground-truth emotion labels.
 */
object AudioFeatureExtractor {
    private const val FRAME_SIZE = 2048
    private const val HOP = 1024
    private const val ANALYSIS_SAMPLE_RATE = 16000

    private val majorProfile = floatArrayOf(
        6.35f, 2.23f, 3.48f, 2.33f, 4.38f, 4.09f,
        2.52f, 5.19f, 2.39f, 3.66f, 2.29f, 2.88f
    )
    private val minorProfile = floatArrayOf(
        6.33f, 2.68f, 3.52f, 5.38f, 2.60f, 3.53f,
        2.54f, 4.75f, 3.98f, 2.69f, 3.34f, 3.17f
    )

    /**
     * @param samples mono PCM samples in [-1, 1]
     * @param sampleRate sample rate of [samples], normally 16000 Hz
     */
    fun analyze(samples: FloatArray, sampleRate: Int = ANALYSIS_SAMPLE_RATE): AudioFeatures {
        if (samples.size < FRAME_SIZE * 2) {
            // Not really analyzed, so the next scan can try again.
            return AudioFeatures.DEFAULT.copy(source = "audio-short", analyzed = false)
        }

        val window = FloatArray(FRAME_SIZE) { i ->
            0.5f - 0.5f * cos(2.0 * Math.PI * i / (FRAME_SIZE - 1)).toFloat()
        }
        val re = FloatArray(FRAME_SIZE)
        val im = FloatArray(FRAME_SIZE)
        val magnitude = FloatArray(FRAME_SIZE / 2)
        val previousMagnitude = FloatArray(FRAME_SIZE / 2)
        val frameChromas = ArrayList<FloatArray>()
        val frameRms = ArrayList<Float>()
        val vocalRatios = ArrayList<Float>()
        val vocalEnergies = ArrayList<Float>()
        val fluxSeries = ArrayList<Float>()

        var rmsSum = 0.0
        var rmsSqSum = 0.0
        var centroidSum = 0.0
        var zcrSum = 0.0
        var highEnergySum = 0.0
        var fluxSum = 0.0
        var frameCount = 0

        var offset = 0
        while (offset + FRAME_SIZE <= samples.size) {
            var rms = 0.0
            var zeroCrossings = 0
            for (i in 0 until FRAME_SIZE) {
                val s = samples[offset + i]
                rms += s * s
                if (i > 0 && (s >= 0f) != (samples[offset + i - 1] >= 0f)) zeroCrossings++
                re[i] = s * window[i]
                im[i] = 0f
            }
            rms = sqrt(rms / FRAME_SIZE)
            rmsSum += rms
            rmsSqSum += rms * rms
            zcrSum += zeroCrossings.toDouble() / FRAME_SIZE

            fft(re, im)

            var sumMag = 0.0
            var weightedFreq = 0.0
            var highEnergy = 0.0
            var totalEnergy = 0.0
            var vocalEnergy = 0.0
            val frameChroma = FloatArray(12)
            for (bin in 1 until FRAME_SIZE / 2) {
                val mag = sqrt(re[bin] * re[bin] + im[bin] * im[bin]).toDouble()
                magnitude[bin] = mag.toFloat()
                val freq = bin.toDouble() * sampleRate / FRAME_SIZE
                sumMag += mag
                weightedFreq += freq * mag
                val power = mag * mag
                totalEnergy += power
                if (freq >= 4000.0) highEnergy += power
                // Voice lives mostly in 300-3400 Hz.
                if (freq in 300.0..3400.0) vocalEnergy += power
                if (freq in 80.0..2000.0) {
                    val midi = 69.0 + 12.0 * log2(freq / 440.0)
                    val pitchClass = ((midi.roundToInt() % 12) + 12) % 12
                    frameChroma[pitchClass] += power.toFloat()
                }
            }
            frameChromas.add(frameChroma)
            frameRms.add(rms.toFloat())
            vocalRatios.add((vocalEnergy / (totalEnergy + 1e-9)).toFloat())
            vocalEnergies.add(vocalEnergy.toFloat())

            if (sumMag > 1e-9) {
                centroidSum += weightedFreq / sumMag
                highEnergySum += highEnergy / (totalEnergy + 1e-9)
            }

            var flux = 0.0
            for (bin in 1 until FRAME_SIZE / 2) {
                val diff = magnitude[bin] - previousMagnitude[bin]
                if (diff > 0f) flux += diff.toDouble()
                previousMagnitude[bin] = magnitude[bin]
            }
            val normalizedFlux = (flux / (sumMag + 1e-9)).toFloat()
            fluxSeries.add(normalizedFlux)
            fluxSum += normalizedFlux

            frameCount++
            offset += HOP
        }

        if (frameCount == 0) {
            return AudioFeatures.DEFAULT.copy(source = "audio-short", analyzed = false)
        }

        val meanRms = rmsSum / frameCount
        val rmsVariance = (rmsSqSum / frameCount - meanRms * meanRms).coerceAtLeast(0.0)
        val rmsDb = (20.0 * kotlin.math.log10(meanRms + 1e-6)).toFloat()
        val rmsNorm = clamp01((rmsDb + 32f) / 26f)

        val meanCentroid = centroidSum / frameCount
        val brightness = clamp01(((meanCentroid - 300.0) / 3500.0).toFloat())
        val meanZcr = (zcrSum / frameCount).toFloat()
        val zcrNorm = clamp01(meanZcr / 0.22f)
        val highRatio = clamp01(((highEnergySum / frameCount) * 9.0).toFloat())
        val fluxNorm = clamp01(((fluxSum / frameCount) * 4.5).toFloat())

        val (tempo, beatStrength) = estimateTempo(fluxSeries.toFloatArray(), sampleRate)
        val tempoNorm = clamp01((tempo - 55f) / 145f)

        // Key (mode) uses only loud frames, so a quiet intro or break does not
        // pull the result. Chroma of loud frames is power-weighted anyway.
        val chroma = loudFrameChroma(frameChromas, frameRms)
        val (modeScore, modeConfidence, chromaConcentration) = estimateModeScore(chroma)

        val energy = clamp01(0.55f * rmsNorm + 0.25f * fluxNorm + 0.20f * tempoNorm)
        val acousticness = clamp01(
            0.40f * (1f - brightness) +
                0.20f * (1f - highRatio) +
                0.20f * (1f - energy) +
                0.15f * (1f - fluxNorm) +
                0.05f * (1f - zcrNorm)
        )
        // Only trust major/minor when chroma is focused. When it is not (rap,
        // Persian songs, noise), tempo, energy and brightness matter more.
        val modeWeight = 0.34f * modeConfidence
        val otherWeight = 1f + (1f - modeConfidence) * 0.6f
        val valence = clamp01(
            0.46f + modeWeight * modeScore +
                otherWeight * (
                0.22f * (tempoNorm - 0.5f) +
                0.14f * (energy - 0.5f) +
                0.10f * (brightness - 0.5f) +
                0.08f * (highRatio - 0.5f)
                )
        )
        val danceability = clamp01(
            0.45f * beatStrength +
                0.35f * exp(-((tempo - 116f) / 46f).pow(2)) +
                0.20f * energy
        )
        val instrumentalness = estimateInstrumentalness(
            vocalRatios, vocalEnergies, chromaConcentration, fluxNorm
        )

        return AudioFeatures(
            energy = energy,
            valence = valence,
            tempo = tempo,
            danceability = danceability,
            acousticness = acousticness,
            brightness = brightness,
            loudnessDb = rmsDb,
            instrumentalness = instrumentalness,
            analyzed = true,
            source = "audio"
        )
    }

    /**
     * Analyzes three sections of the song (start, middle, end) and averages
     * them, so intros and outros do not dominate the mood estimate.
     */
    fun analyzeSections(samples: FloatArray, sampleRate: Int = ANALYSIS_SAMPLE_RATE): AudioFeatures {
        if (samples.size < FRAME_SIZE * 6) return analyze(samples, sampleRate)
        val third = samples.size / 3
        val parts = listOf(
            samples.copyOfRange(0, third),
            samples.copyOfRange(third, third * 2),
            samples.copyOfRange(third * 2, samples.size)
        )
        val results = parts.map { analyze(it, sampleRate) }
        val weights = floatArrayOf(0.30f, 0.45f, 0.25f)
        var energy = 0f; var valence = 0f; var dance = 0f; var acous = 0f; var bright = 0f; var loud = 0f; var inst = 0f
        results.forEachIndexed { i, f ->
            val w = weights[i]
            energy += f.energy * w; valence += f.valence * w; dance += f.danceability * w
            acous += f.acousticness * w; bright += f.brightness * w; loud += f.loudnessDb * w; inst += f.instrumentalness * w
        }
        val middle = results[1]
        return AudioFeatures(
            energy = clamp01(energy),
            valence = clamp01(valence),
            tempo = middle.tempo,
            danceability = clamp01(dance),
            acousticness = clamp01(acous),
            brightness = clamp01(bright),
            loudnessDb = loud,
            instrumentalness = clamp01(inst),
            analyzed = true,
            source = "audio"
        )
    }

    /**
     * Merges real audio measurements with lightweight metadata hints. The
     * metadata helps with mood words in titles and with genre, while audio
     * keeps the result tied to what the song actually sounds like.
     */
    fun mergeWithHint(audio: AudioFeatures, hint: AudioFeatures): AudioFeatures = AudioFeatures(
        energy = clamp01(0.65f * audio.energy + 0.35f * hint.energy),
        valence = clamp01(0.55f * audio.valence + 0.45f * hint.valence),
        tempo = audio.tempo,
        danceability = clamp01(0.65f * audio.danceability + 0.35f * hint.danceability),
        acousticness = clamp01(0.60f * audio.acousticness + 0.40f * hint.acousticness),
        brightness = clamp01(0.70f * audio.brightness + 0.30f * hint.brightness),
        loudnessDb = audio.loudnessDb,
        instrumentalness = clamp01(0.70f * audio.instrumentalness + 0.30f * hint.instrumentalness),
        analyzed = true,
        source = "audio"
    )

    private fun estimateTempo(flux: FloatArray, sampleRate: Int): Pair<Float, Float> {
        if (flux.size < 24) return 110f to 0.2f
        val hopSec = HOP.toFloat() / sampleRate
        val minLag = (60f / (185f * hopSec)).roundToInt().coerceAtLeast(1)
        val maxLag = (60f / (52f * hopSec)).roundToInt().coerceAtMost(flux.size / 2)
        if (maxLag <= minLag) return 110f to 0.2f

        val mean = flux.average().toFloat()
        val centered = FloatArray(flux.size) { flux[it] - mean }
        var totalSq = 0.0
        for (v in centered) totalSq += v * v
        if (totalSq < 1e-9) return 110f to 0.2f

        val correlations = FloatArray(maxLag + 2)
        var bestLag = minLag
        var bestCorr = -1.0
        for (lag in minLag..maxLag) {
            var corr = 0.0
            val count = centered.size - lag
            for (i in 0 until count) corr += centered[i] * centered[i + lag]
            if (count > 0) corr /= count
            correlations[lag] = corr.toFloat()
            if (corr > bestCorr) {
                bestCorr = corr
                bestLag = lag
            }
        }

        var refinedLag = bestLag.toFloat()
        if (bestLag in (minLag + 1) until maxLag) {
            val left = correlations[bestLag - 1].toDouble()
            val center = correlations[bestLag].toDouble()
            val right = correlations[bestLag + 1].toDouble()
            val denom = left - 2.0 * center + right
            if (abs(denom) > 1e-9) {
                val delta = (0.5 * (left - right) / denom).coerceIn(-0.5, 0.5)
                refinedLag += delta.toFloat()
            }
        }

        var bpm = 60f / (refinedLag * hopSec)
        while (bpm < 70f) bpm *= 2f
        while (bpm > 180f) bpm /= 2f
        val strength = clamp01((bestCorr / totalSq * 2.0).toFloat())
        return if (bestCorr <= 0.0) 110f to 0.2f else bpm to max(0.15f, strength)
    }

    /** Returns (mode score, confidence, chroma concentration). */
    private fun estimateModeScore(chroma: FloatArray): Triple<Float, Float, Float> {
        val total = chroma.sum()
        if (total < 1e-9f) return Triple(0f, 0f, 0f)
        var bestMajor = -2f
        var bestMinor = -2f
        for (shift in 0..11) {
            val rotated = FloatArray(12) { i -> chroma[(i + shift) % 12] }
            bestMajor = max(bestMajor, correlation(rotated, majorProfile))
            bestMinor = max(bestMinor, correlation(rotated, minorProfile))
        }
        val score = (bestMajor - bestMinor).coerceIn(-0.6f, 0.6f)
        // How much of the chroma sits on the strongest pitch class (1/12 is flat).
        val concentration = (chroma.maxOrNull() ?: 0f) / total
        val corrConfidence = clamp01((max(bestMajor, bestMinor) - 0.35f) / 0.45f)
        val concConfidence = clamp01((concentration - 0.14f) / 0.22f)
        val confidence = (0.55f * corrConfidence + 0.45f * concConfidence).coerceIn(0f, 1f)
        return Triple(score, confidence, concentration)
    }

    /** Chroma from the louder 60% of frames only. */
    private fun loudFrameChroma(frameChromas: List<FloatArray>, frameRms: List<Float>): FloatArray {
        val out = FloatArray(12)
        if (frameRms.isEmpty()) return out
        val sorted = frameRms.sorted()
        val threshold = sorted[(sorted.size * 0.4).toInt().coerceAtMost(sorted.size - 1)]
        for ((i, fc) in frameChromas.withIndex()) {
            if (frameRms[i] < threshold) continue
            for (p in 0..11) out[p] += fc[p]
        }
        return out
    }

    /**
     * Instrumental guess: steady energy in the voice band and a steady voice-band
     * share look instrumental. Fast changes in that share look like a voice.
     */
    private fun estimateInstrumentalness(
        vocalRatios: List<Float>,
        vocalEnergies: List<Float>,
        chromaConcentration: Float,
        fluxNorm: Float
    ): Float {
        if (vocalRatios.isEmpty()) return 0.25f
        val ratioMean = vocalRatios.average().toFloat()
        val ratioStd = stdOf(vocalRatios, ratioMean)
        val energyMean = vocalEnergies.average().toFloat()
        val energyStd = stdOf(vocalEnergies, energyMean)
        val energyCv = if (energyMean > 1e-9f) energyStd / energyMean else 0f
        val stability = clamp01(1f - energyCv)
        val steadyShare = clamp01(1f - ratioStd * 3.5f)
        val tonal = clamp01((chromaConcentration - 0.08f) / 0.40f)
        val calmFlux = clamp01(1f - fluxNorm)
        val value = 0.30f * stability + 0.30f * steadyShare + 0.20f * tonal + 0.20f * calmFlux
        return value.coerceIn(0.02f, 0.98f)
    }

    private fun stdOf(values: List<Float>, mean: Float): Float {
        if (values.isEmpty()) return 0f
        var sum = 0.0
        for (v in values) sum += (v - mean) * (v - mean)
        return sqrt(sum / values.size).toFloat()
    }

    private fun correlation(a: FloatArray, b: FloatArray): Float {
        val meanA = a.average().toFloat()
        val meanB = b.average().toFloat()
        var num = 0f
        var denA = 0f
        var denB = 0f
        for (i in a.indices) {
            val da = a[i] - meanA
            val db = b[i] - meanB
            num += da * db
            denA += da * da
            denB += db * db
        }
        val denom = sqrt(denA * denB)
        return if (denom < 1e-9f) 0f else num / denom
    }

    private fun fft(re: FloatArray, im: FloatArray) {
        val n = re.size
        var j = 0
        for (i in 1 until n) {
            var bit = n shr 1
            while (j and bit != 0) {
                j = j xor bit
                bit = bit shr 1
            }
            j = j xor bit
            if (i < j) {
                val tr = re[i]; re[i] = re[j]; re[j] = tr
                val ti = im[i]; im[i] = im[j]; im[j] = ti
            }
        }
        var len = 2
        while (len <= n) {
            val angle = -2.0 * Math.PI / len
            val wLenRe = cos(angle).toFloat()
            val wLenIm = sin(angle).toFloat()
            var i = 0
            while (i < n) {
                var wRe = 1f
                var wIm = 0f
                val half = len / 2
                for (k in 0 until half) {
                    val uRe = re[i + k]
                    val uIm = im[i + k]
                    val vRe = re[i + k + half] * wRe - im[i + k + half] * wIm
                    val vIm = re[i + k + half] * wIm + im[i + k + half] * wRe
                    re[i + k] = uRe + vRe
                    im[i + k] = uIm + vIm
                    re[i + k + half] = uRe - vRe
                    im[i + k + half] = uIm - vIm
                    val nextWRe = wRe * wLenRe - wIm * wLenIm
                    wIm = wRe * wLenIm + wIm * wLenRe
                    wRe = nextWRe
                }
                i += len
            }
            len = len shl 1
        }
    }

    private fun clamp01(v: Float): Float = if (v.isFinite()) v.coerceIn(0f, 1f) else 0f
}

/**
 * Fast, metadata-only features. They are used immediately at startup and as
 * a hint for the real audio analysis (or as a fallback if decoding fails).
 */
object HeuristicFeatures {
    private fun matchesAny(text: String, words: List<String>): Boolean = words.any { word ->
        val regex = wordRegexes[word]
        if (regex != null) regex.containsMatchIn(text) else text.contains(word)
    }

    private val sadWords = listOf(
        "sad", "cry", "tears", "lonely", "alone", "goodbye", "miss", "broken", "heartbreak",
        "pain", "hurt", "regret", "sorry", "funeral", "death", "lost", "without you", "depress",
        "blue", "numb", "empty", "fall apart", "wasted", "hopeless", "crying", "sorrow",
        "غم", "غمگین", "اشک", "گریه", "تنهایی", "تنهام", "تنهای", "جدایی", "خداحافظ", "دلتنگ",
        "دلتنگی", "بی‌وفا", "بی وفا", "درد", "زخم", "شکسته", "مرگ", "افسوس", "پشیمون", "پشیمان",
        "دوری", "نبودت", "یادت", "پایان", "تاریک", "سکوت", "انتظار", "بی‌کس", "بی کس", "جدایی"
    )
    private val happyWords = listOf(
        "happy", "dance", "party", "sun", "shine", "smile", "joy", "love", "good", "fun",
        "celebrate", "summer", "beautiful", "alive", "rise", "win", "together", "holiday",
        "blessed", "grateful", "free", "fly", "golden", "magic", "sunny", "laugh",
        "شاد", "شادی", "جشن", "تولد", "عروسی", "رقص", "آفتاب", "خنده", "خوشحال", "شکر",
        "مست", "پایکوبی", "عید", "نوروز", "بهار", "عاشقانه", "بهترین", "خوب", "زیبا", "پرواز",
        "آزادی", "امید", "لبخند"
    )
    private val energeticWords = listOf(
        "remix", "club", "bass", "drop", "metal", "power", "fire", "run", "fight", "wild",
        "fast", "rock", "تند", "ریمیکس", "کوبنده", "انرژی", "آتش", "دیوانه"
    )
    private val calmWords = listOf(
        "lullaby", "sleep", "relax", "meditation", "piano", "acoustic", "instrumental", "rain",
        "dream", "آرام", "آرامش", "لالایی", "باران", "رویا", "پیانو", "بی‌کلام", "بی کلام",
        "مدیتیشن", "خواب", "نفس"
    )

    /** Compiled once for all songs, so a big library does not recompile regexes per song. */
    private val wordRegexes: Map<String, Regex> =
        (sadWords + happyWords + energeticWords + calmWords)
            .filter { word -> word.all { it.code < 128 } }
            .associateWith { word -> Regex("(?<![a-z])" + Regex.escape(word) + "(?![a-z])") }

    fun fromTrack(track: Track): AudioFeatures {
        val title = track.title.lowercase()
        val artist = track.artist.lowercase()
        val album = track.album.lowercase()
        val genre = track.genre.lowercase()
        val all = "$title $album $genre"

        var energy = 0.5f
        var valence = 0.5f
        var tempo = 110f
        var danceability = 0.5f
        var acousticness = 0.25f
        var brightness = 0.5f
        var instrumentalness = 0.2f

        when {
            genre.contains("metal") || genre.contains("punk") || genre.contains("hard rock") -> {
                energy += 0.26f; tempo += 35f; danceability += 0.04f; brightness += 0.12f; valence -= 0.04f
            }
            genre.contains("electronic") || genre.contains("edm") || genre.contains("house") ||
                genre.contains("techno") || genre.contains("dance") || genre.contains("trance") ||
                genre.contains("dubstep") -> {
                energy += 0.20f; tempo += 12f; danceability += 0.22f; brightness += 0.12f; valence += 0.06f;
                acousticness -= 0.12f; instrumentalness += 0.15f
            }
            genre.contains("hip-hop") || genre.contains("hip hop") || genre.contains("rap") -> {
                energy += 0.12f; tempo += 2f; danceability += 0.18f; brightness += 0.04f
            }
            genre.contains("rock") -> {
                energy += 0.15f; tempo += 8f; danceability += 0.04f; brightness += 0.08f
            }
            genre.contains("pop") -> {
                energy += 0.08f; tempo += 4f; danceability += 0.14f; brightness += 0.10f; valence += 0.10f
            }
            genre.contains("r&b") || genre.contains("soul") || genre.contains("funk") -> {
                energy += 0.02f; danceability += 0.14f; acousticness += 0.04f; valence += 0.03f
            }
            genre.contains("jazz") -> {
                energy -= 0.04f; acousticness += 0.22f; brightness -= 0.05f; danceability += 0.04f
            }
            genre.contains("classical") || genre.contains("orchestra") || genre.contains("piano") -> {
                energy -= 0.12f; acousticness += 0.35f; brightness += 0.03f; instrumentalness += 0.45f
                tempo -= 8f; valence += 0.02f
            }
            genre.contains("ambient") || genre.contains("new age") -> {
                energy -= 0.20f; tempo -= 22f; acousticness += 0.25f; brightness -= 0.12f; instrumentalness += 0.4f
            }
            genre.contains("blues") || genre.contains("sad") || genre.contains("slow") -> {
                energy -= 0.12f; acousticness += 0.15f; valence -= 0.16f; tempo -= 12f
            }
            genre.contains("acoustic") || genre.contains("folk") || genre.contains("singer") ||
                genre.contains("indie") || genre.contains("lo-fi") || genre.contains("lofi") -> {
                energy -= 0.10f; acousticness += 0.24f; brightness -= 0.06f; valence -= 0.04f
            }
            genre.contains("country") -> {
                acousticness += 0.14f; tempo += 2f; valence += 0.03f; brightness += 0.03f
            }
            genre.contains("reggae") -> {
                danceability += 0.14f; valence += 0.10f; tempo -= 8f
            }
        }

        if (matchesAny(all, sadWords)) {
            valence -= 0.24f; energy -= 0.08f; tempo -= 10f; acousticness += 0.08f
        }
        if (matchesAny(all, happyWords)) {
            valence += 0.19f; energy += 0.07f; danceability += 0.06f
        }
        if (matchesAny(all, energeticWords)) {
            energy += 0.16f; tempo += 8f; brightness += 0.08f; danceability += 0.08f
        }
        if (matchesAny(all, calmWords)) {
            energy -= 0.14f; tempo -= 12f; acousticness += 0.16f; instrumentalness += 0.15f
        }
        if (all.contains("instrumental") || all.contains("karaoke") || all.contains("بی‌کلام") || all.contains("بی کلام")) {
            instrumentalness += 0.45f
        }
        if (artist.contains("piano") || album.contains("piano")) {
            acousticness += 0.12f; instrumentalness += 0.15f
        }

        // Unknown songs get neutral values only, so the same song looks the
        // same on every phone and does not pull the mix by luck.
        energy = energy.coerceIn(0.05f, 0.95f)
        valence = valence.coerceIn(0.05f, 0.95f)
        tempo = tempo.coerceIn(55f, 190f)
        danceability = danceability.coerceIn(0.05f, 0.95f)
        acousticness = acousticness.coerceIn(0.02f, 0.95f)
        brightness = brightness.coerceIn(0.05f, 0.95f)
        instrumentalness = instrumentalness.coerceIn(0f, 0.95f)
        val loudness = -24f + energy * 18f

        return AudioFeatures(
            energy = energy,
            valence = valence,
            tempo = tempo,
            danceability = danceability,
            acousticness = acousticness,
            brightness = brightness,
            loudnessDb = loudness,
            instrumentalness = instrumentalness,
            analyzed = false,
            source = "heuristic"
        )
    }
}
