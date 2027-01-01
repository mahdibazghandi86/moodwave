package com.moodwave.player.audio.separation

import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin

/**
 * Small mixed-radix FFT (factors 2, 3 and 5) and STFT/iSTFT host code for the
 * MDX-Net model. Pure Kotlin, so unit tests run on the JVM.
 */
object Fft {
    private const val TWO_PI = (2.0 * PI).toFloat()

    /** In-place forward DFT: X[k] = sum x[n] exp(-2*pi*i*n*k/N). */
    fun forward(re: FloatArray, im: FloatArray) {
        require(re.size == im.size)
        if (re.isEmpty()) return
        val outRe = re.copyOf()
        val outIm = im.copyOf()
        transform(outRe, outIm)
        System.arraycopy(outRe, 0, re, 0, re.size)
        System.arraycopy(outIm, 0, im, 0, im.size)
    }

    /** In-place inverse DFT, scaled by 1/N. */
    fun inverse(re: FloatArray, im: FloatArray) {
        require(re.size == im.size)
        val n = re.size
        if (n == 0) return
        for (i in 0 until n) im[i] = -im[i]
        forward(re, im)
        val inv = 1f / n
        for (i in 0 until n) {
            re[i] *= inv
            im[i] = -im[i] * inv
        }
    }

    private fun transform(re: FloatArray, im: FloatArray) {
        val n = re.size
        if (n <= 1) return
        val radix = when {
            n % 2 == 0 -> 2
            n % 3 == 0 -> 3
            n % 5 == 0 -> 5
            else -> throw IllegalArgumentException("Unsupported FFT size: $n")
        }
        val m = n / radix
        val subRe = Array(radix) { FloatArray(m) }
        val subIm = Array(radix) { FloatArray(m) }
        for (j in 0 until radix) {
            val sr = subRe[j]
            val si = subIm[j]
            for (i in 0 until m) {
                sr[i] = re[i * radix + j]
                si[i] = im[i * radix + j]
            }
            transform(sr, si)
        }
        val outRe = FloatArray(n)
        val outIm = FloatArray(n)
        for (k1 in 0 until m) {
            for (k2 in 0 until radix) {
                var sumRe = 0f
                var sumIm = 0f
                for (j in 0 until radix) {
                    // W_n^(j*k1) * W_radix^(j*k2), forward sign is negative.
                    val a = -TWO_PI * (((j * k1) % n).toFloat() / n + ((j * k2) % radix).toFloat() / radix)
                    val wr = cos(a)
                    val wi = sin(a)
                    val yr = subRe[j][k1]
                    val yi = subIm[j][k1]
                    sumRe += yr * wr - yi * wi
                    sumIm += yr * wi + yi * wr
                }
                val k = k1 + m * k2
                outRe[k] = sumRe
                outIm[k] = sumIm
            }
        }
        System.arraycopy(outRe, 0, re, 0, n)
        System.arraycopy(outIm, 0, im, 0, n)
    }
}

/**
 * Centered STFT / overlap-add iSTFT with a periodic Hann window.
 * [frameCount] frames cover a clip of [sampleCount] samples with hop [hop]
 * and FFT size [nFft]; frame t starts at sample `t*hop - nFft/2`.
 */
class Stft(val nFft: Int, val hop: Int) {
    init {
        require(nFft > 0 && hop > 0) { "Bad STFT size" }
    }

    val window: FloatArray = FloatArray(nFft) { i ->
        (0.5 - 0.5 * cos(2.0 * PI * i / nFft)).toFloat()
    }

    fun frameCount(sampleCount: Int): Int =
        if (sampleCount <= 0) 0 else sampleCount / hop + 1

    /** Fills [re]/[im] with the windowed FFT of one stereo channel for frame [frame]. */
    fun analyzeFrame(
        samples: FloatArray,
        frame: Int,
        re: FloatArray,
        im: FloatArray
    ) {
        val start = frame * hop - nFft / 2
        for (i in 0 until nFft) {
            val pos = start + i
            val sample = if (pos in samples.indices) samples[pos] else 0f
            re[i] = sample * window[i]
            im[i] = 0f
        }
        Fft.forward(re, im)
    }

    /**
     * Inverse FFT of one frame and adds the windowed result into [out] and the
     * squared window sum into [windowSum]. Samples outside [out] are skipped.
     */
    fun synthesizeFrame(
        re: FloatArray,
        im: FloatArray,
        frame: Int,
        out: FloatArray,
        windowSum: FloatArray? = null
    ) {
        Fft.inverse(re, im)
        val start = frame * hop - nFft / 2
        for (i in 0 until nFft) {
            val pos = start + i
            if (pos in out.indices) {
                val w = window[i]
                out[pos] += re[i] * w
                if (windowSum != null) windowSum[pos] += w * w
            }
        }
    }
}

/**
 * Adds one synthesis frame to the vocal and music overlap-add buffers.
 * [vocalWindowed] is the inverse FFT of the model spectrum (already
 * windowed by analysis); [mix] is the original unwindowed sample. Both
 * outputs then go through the synthesis window, so the two stems add up to
 * the original mix.
 */
fun accumulateStemSample(
    mix: Float,
    vocalWindowed: Float,
    window: Float,
    vocalOut: FloatArray,
    musicOut: FloatArray,
    index: Int
) {
    vocalOut[index] += vocalWindowed * window
    musicOut[index] += (mix * window - vocalWindowed) * window
}

/** Reconstructs a mono signal from a list of STFT frames (used by tests and small buffers). */
fun istftFrames(stft: Stft, spectraRe: Array<FloatArray>, spectraIm: Array<FloatArray>, sampleCount: Int): FloatArray {
    val out = FloatArray(sampleCount)
    val windowSum = FloatArray(sampleCount)
    for (frame in spectraRe.indices) {
        stft.synthesizeFrame(spectraRe[frame], spectraIm[frame], frame, out, windowSum)
    }
    for (i in 0 until sampleCount) {
        val w = windowSum[i]
        out[i] = if (w > 1e-6f) out[i] / w else 0f
    }
    return out
}
