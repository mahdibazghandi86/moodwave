package com.moodwave.player

import com.moodwave.player.audio.separation.Fft
import com.moodwave.player.audio.separation.Stft
import com.moodwave.player.audio.separation.accumulateStemSample
import com.moodwave.player.audio.separation.istftFrames
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.sin

/** FFT and STFT/iSTFT host code used with the MDX-Net model. */
class StftTest {

    @Test
    fun fftRoundTripWorksForSupportedSizes() {
        for (n in listOf(8, 12, 20, 64, 96, 120, 256, 7680)) {
            val re = FloatArray(n) { i -> sin(2.0 * PI * 3 * i / n).toFloat() + 0.5f * cos(2.0 * PI * 5 * i / n).toFloat() }
            val im = FloatArray(n) { i -> 0.25f * sin(2.0 * PI * 2 * i / n).toFloat() }
            val originalRe = re.copyOf()
            val originalIm = im.copyOf()
            Fft.forward(re, im)
            assertEquals("imaginary DC bin is zero for real input", 0f, im[0], 1e-4f)
            Fft.inverse(re, im)
            for (i in 0 until n) {
                assertEquals("re $n at $i", originalRe[i], re[i], 1e-3f)
                assertEquals("im $n at $i", originalIm[i], im[i], 1e-3f)
            }
        }
    }

    @Test
    fun fftFindsTheFrequencyOfASine() {
        val n = 256
        val bin = 9
        val re = FloatArray(n) { i -> cos(2.0 * PI * bin * i / n).toFloat() }
        val im = FloatArray(n)
        Fft.forward(re, im)
        val mag = FloatArray(n) { i -> kotlin.math.hypot(re[i], im[i]) }
        val peak = mag.indices.maxByOrNull { mag[it] } ?: -1
        assertEquals(bin, peak)
    }

    @Test
    fun stftIStftRebuildsASineWave() {
        val sampleRate = 44100
        val freq = 440.0
        val count = 6000
        val samples = FloatArray(count) { i -> (0.5 * sin(2.0 * PI * freq * i / sampleRate)).toFloat() }
        val nFft = 1024
        val hop = 256
        val stft = Stft(nFft, hop)
        val frames = stft.frameCount(count)
        assertTrue("frame count covers the clip", frames * hop >= count)
        val re = Array(frames) { FloatArray(nFft) }
        val im = Array(frames) { FloatArray(nFft) }
        val workRe = FloatArray(nFft)
        val workIm = FloatArray(nFft)
        for (frame in 0 until frames) {
            stft.analyzeFrame(samples, frame, workRe, workIm)
            System.arraycopy(workRe, 0, re[frame], 0, nFft)
            System.arraycopy(workIm, 0, im[frame], 0, nFft)
        }
        val rebuilt = istftFrames(stft, re, im, count)
        var maxError = 0f
        for (i in 200 until count - 200) {
            maxError = maxOf(maxError, abs(rebuilt[i] - samples[i]))
        }
        assertTrue("rebuild error is small: $maxError", maxError < 0.02f)
    }

    @Test
    fun vocalAndMusicFramesAddUpToTheMix() {
        val sampleRate = 44100
        val count = 6000
        val nFft = 1024
        val hop = 256
        val samples = FloatArray(count) { i ->
            (0.5 * sin(2.0 * PI * 440.0 * i / sampleRate)).toFloat()
        }
        val stft = Stft(nFft, hop)
        val frames = stft.frameCount(count)
        val vocal = FloatArray(count)
        val music = FloatArray(count)
        val windowSum = FloatArray(count)
        val workRe = FloatArray(nFft)
        val workIm = FloatArray(nFft)
        val modelRe = FloatArray(nFft)
        val modelIm = FloatArray(nFft)
        for (frame in 0 until frames) {
            stft.analyzeFrame(samples, frame, workRe, workIm)
            for (i in 0 until nFft) {
                modelRe[i] = workRe[i] * 0.4f
                modelIm[i] = workIm[i] * 0.4f
            }
            Fft.inverse(modelRe, modelIm)
            val start = frame * hop - nFft / 2
            for (i in 0 until nFft) {
                val idx = start + i
                if (idx !in 0 until count) continue
                val w = stft.window[i]
                accumulateStemSample(samples[idx], modelRe[i], w, vocal, music, idx)
                windowSum[idx] += w * w
            }
        }
        var maxSumError = 0f
        var maxVocalError = 0f
        for (i in 300 until count - 300) {
            val sum = (vocal[i] + music[i]) / windowSum[i]
            val v = vocal[i] / windowSum[i]
            maxSumError = maxOf(maxSumError, abs(sum - samples[i]))
            maxVocalError = maxOf(maxVocalError, abs(v - samples[i] * 0.4f))
        }
        assertTrue("vocal + music error is small: $maxSumError", maxSumError < 0.01f)
        assertTrue("vocal matches the model output: $maxVocalError", maxVocalError < 0.01f)
    }

    @Test
    fun hannWindowStartsAndEndsAtZero() {
        val stft = Stft(1024, 256)
        assertEquals(0f, stft.window.first(), 1e-6f)
        assertTrue("middle of window is near one", stft.window[512] > 0.99f)
        assertEquals(0f, stft.window.last(), 1e-3f)
    }

    @Test
    fun frameCountHandlesEmptyAndShortClips() {
        val stft = Stft(1024, 256)
        assertEquals(0, stft.frameCount(0))
        assertEquals(1, stft.frameCount(1))
        assertEquals(2, stft.frameCount(256))
    }
}
