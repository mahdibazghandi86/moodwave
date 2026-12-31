package com.moodwave.player

import com.moodwave.player.audio.separation.Fft
import com.moodwave.player.audio.separation.Stft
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
