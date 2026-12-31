package com.moodwave.player.audio.lyrics

import android.content.Context
import android.net.Uri
import com.moodwave.player.Diagnostics
import com.moodwave.player.audio.PcmDecoder
import com.moodwave.player.audio.separation.StemWav
import com.moodwave.player.model.STEM_SAMPLE_RATE
import com.moodwave.player.model.WHISPER_SAMPLE_RATE
import java.io.BufferedInputStream
import java.io.File
import java.io.FileInputStream
import kotlin.math.floor

/** Prepares 16 kHz mono audio for Whisper. */
object LyricsPcmDecoder {
    private const val MAX_SECONDS = 1200 // 20 minutes; long songs still fit
    private const val STEM_HEADER_SIZE = 44L

    fun decodeTrack(context: Context, uri: Uri): FloatArray? =
        PcmDecoder.decode(context, uri, maxSeconds = MAX_SECONDS, targetSampleRate = WHISPER_SAMPLE_RATE)
            ?.takeIf { it.isNotEmpty() }

    /**
     * Reads vocal L/R channels (0 and 1) from the 4-channel stem cache WAV,
     * mixes them to mono and resamples 44.1 kHz -> 16 kHz for Whisper.
     */
    fun decodeVocalStem(file: File, targetRate: Int = WHISPER_SAMPLE_RATE): FloatArray? {
        if (!StemWav.isValidStemFile(file)) return null
        val info = StemWav.readHeader(file) ?: return null
        if (info.channels != 4 || info.sampleRate != STEM_SAMPLE_RATE) return null
        val frames = (info.dataBytes / 8L).coerceAtMost(Int.MAX_VALUE.toLong()).toInt()
        if (frames <= 1) return null
        val outFrames = ((frames.toDouble() * targetRate) / STEM_SAMPLE_RATE).toInt().coerceAtLeast(1)
        val out = FloatArray(outFrames)
        val ratio = STEM_SAMPLE_RATE.toDouble() / targetRate.toDouble()
        try {
            BufferedInputStream(FileInputStream(file), 64 * 1024).use { input ->
                skipFully(input, STEM_HEADER_SIZE)
                val frame = ByteArray(8)
                fun readFrame(): Float {
                    if (!readFully(input, frame)) return 0f
                    val left = ((frame[0].toInt() and 0xFF) or (frame[1].toInt() shl 8)).toShort() / 32768f
                    val right = ((frame[2].toInt() and 0xFF) or (frame[3].toInt() shl 8)).toShort() / 32768f
                    val v = (left + right) * 0.5f
                    return if (v.isFinite()) v.coerceIn(-1f, 1f) else 0f
                }
                var a = readFrame()
                var b = readFrame()
                var bIndex = 1
                for (i in 0 until outFrames) {
                    val sourcePos = i * ratio
                    val idx = floor(sourcePos).toInt()
                    while (bIndex < idx + 1 && bIndex < frames) {
                        a = b
                        b = readFrame()
                        bIndex++
                    }
                    val frac = (sourcePos - idx).toFloat()
                    val v = a + (b - a) * frac
                    out[i] = if (v.isFinite()) v.coerceIn(-1f, 1f) else 0f
                }
            }
        } catch (e: Throwable) {
            Diagnostics.error("MoodwaveWhisper", "Could not decode vocal stem $file", e)
            return null
        }
        return out
    }

    private fun skipFully(input: BufferedInputStream, count: Long) {
        var left = count
        while (left > 0) {
            val skipped = input.skip(left)
            if (skipped <= 0) {
                if (input.read() < 0) break
                left--
            } else {
                left -= skipped
            }
        }
    }

    private fun readFully(input: BufferedInputStream, buf: ByteArray): Boolean {
        var off = 0
        while (off < buf.size) {
            val n = input.read(buf, off, buf.size - off)
            if (n < 0) return false
            off += n
        }
        return true
    }
}
