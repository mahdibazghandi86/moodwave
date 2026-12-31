package com.moodwave.player.audio.separation

import com.moodwave.player.model.STEM_CHANNELS
import com.moodwave.player.model.STEM_SAMPLE_RATE
import java.io.Closeable
import java.io.File
import java.io.RandomAccessFile

data class WavInfo(
    val sampleRate: Int,
    val channels: Int,
    val bitsPerSample: Int,
    val dataBytes: Long
)

/** Header helpers for the 4-channel 16-bit PCM stem cache file. */
object StemWav {
    const val HEADER_SIZE = 44

    fun header(sampleRate: Int, channels: Int, dataBytes: Long): ByteArray {
        val byteRate = sampleRate * channels * 2
        val blockAlign = channels * 2
        val out = ByteArray(HEADER_SIZE)
        var p = 0
        fun text(s: String) {
            for (c in s) out[p++] = c.code.toByte()
        }
        fun int32(v: Int) {
            out[p++] = (v and 0xFF).toByte()
            out[p++] = ((v shr 8) and 0xFF).toByte()
            out[p++] = ((v shr 16) and 0xFF).toByte()
            out[p++] = ((v shr 24) and 0xFF).toByte()
        }
        fun int16(v: Int) {
            out[p++] = (v and 0xFF).toByte()
            out[p++] = ((v shr 8) and 0xFF).toByte()
        }
        text("RIFF")
        int32((36L + dataBytes).coerceAtMost(0x7FFFFFFFL).toInt())
        text("WAVE")
        text("fmt ")
        int32(16)
        int16(1) // PCM
        int16(channels)
        int32(sampleRate)
        int32(byteRate)
        int16(blockAlign)
        int16(16)
        text("data")
        int32(dataBytes.coerceAtMost(0x7FFFFFFFL).toInt())
        return out
    }

    /** Parses and checks a standard PCM WAV header. Returns null for broken or short data. */
    fun parseHeader(bytes: ByteArray): WavInfo? {
        if (bytes.size < HEADER_SIZE) return null
        fun text(off: Int, len: Int): String {
            val sb = StringBuilder()
            for (i in 0 until len) sb.append((bytes[off + i].toInt() and 0xFF).toChar())
            return sb.toString()
        }
        fun int32(off: Int): Int =
            (bytes[off].toInt() and 0xFF) or
                ((bytes[off + 1].toInt() and 0xFF) shl 8) or
                ((bytes[off + 2].toInt() and 0xFF) shl 16) or
                ((bytes[off + 3].toInt() and 0xFF) shl 24)
        fun int16(off: Int): Int =
            (bytes[off].toInt() and 0xFF) or ((bytes[off + 1].toInt() and 0xFF) shl 8)
        if (text(0, 4) != "RIFF" || text(8, 4) != "WAVE") return null
        if (text(12, 4) != "fmt " || int32(16) < 16) return null
        val format = int16(20)
        if (format != 1) return null
        val channels = int16(22)
        val sampleRate = int32(24)
        val bits = int16(34)
        if (channels <= 0 || sampleRate <= 0 || bits != 16) return null
        if (text(36, 4) != "data") return null
        val dataBytes = int32(40).toLong() and 0xFFFFFFFFL
        if (dataBytes <= 0L) return null
        return WavInfo(sampleRate, channels, bits, dataBytes)
    }

    fun readHeader(file: File): WavInfo? = runCatching {
        val buf = ByteArray(HEADER_SIZE)
        RandomAccessFile(file, "r").use { raf ->
            if (raf.length() < HEADER_SIZE) return null
            raf.readFully(buf)
        }
        parseHeader(buf)
    }.getOrNull()

    fun isValidStemFile(file: File): Boolean {
        if (!file.isFile || file.length() <= HEADER_SIZE) return false
        val info = readHeader(file) ?: return false
        if (info.channels != STEM_CHANNELS || info.sampleRate != STEM_SAMPLE_RATE) return false
        return file.length() >= HEADER_SIZE + info.dataBytes
    }

    fun readAsShorts(file: File): ShortArray? = runCatching {
        val len = file.length()
        if (len <= HEADER_SIZE) return null
        val bytes = ByteArray(len.toInt())
        RandomAccessFile(file, "r").use { it.readFully(bytes) }
        val dataLen = (bytes.size - HEADER_SIZE) / 2
        val out = ShortArray(dataLen)
        var p = HEADER_SIZE
        for (i in 0 until dataLen) {
            out[i] = ((bytes[p].toInt() and 0xFF) or (bytes[p + 1].toInt() shl 8)).toShort()
            p += 2
        }
        out
    }.getOrNull()
}

/** Writes interleaved 4-channel 16-bit PCM and patches the WAV sizes on close. */
class StemWavWriter(
    private val file: File,
    private val sampleRate: Int = STEM_SAMPLE_RATE,
    private val channels: Int = STEM_CHANNELS
) : Closeable {
    private val raf = RandomAccessFile(file, "rw")
    private var frames = 0L
    private val buffer = ByteArray(8192 * 4)
    private var bufferPos = 0

    init {
        raf.setLength(0)
        raf.write(StemWav.header(sampleRate, channels, 0L))
    }

    /** Writes one stereo frame: vocal L/R then music L/R. Values are floats in [-1, 1]. */
    fun writeFrame(vocalL: Float, vocalR: Float, musicL: Float, musicR: Float) {
        writeSample(vocalL)
        writeSample(vocalR)
        writeSample(musicL)
        writeSample(musicR)
        frames++
    }

    fun writeShorts(vocalL: Short, vocalR: Short, musicL: Short, musicR: Short) {
        writeShort(vocalL)
        writeShort(vocalR)
        writeShort(musicL)
        writeShort(musicR)
        frames++
    }

    private fun writeSample(value: Float) {
        val safe = if (value.isFinite()) value.coerceIn(-1f, 1f) else 0f
        writeShort((safe * 32767f).toInt().toShort())
    }

    private fun writeShort(value: Short) {
        val v = value.toInt()
        buffer[bufferPos++] = (v and 0xFF).toByte()
        buffer[bufferPos++] = ((v shr 8) and 0xFF).toByte()
        if (bufferPos >= buffer.size) flushBuffer()
    }

    private fun flushBuffer() {
        if (bufferPos > 0) {
            raf.write(buffer, 0, bufferPos)
            bufferPos = 0
        }
    }

    override fun close() {
        flushBuffer()
        val dataBytes = frames * channels * 2L
        raf.seek(0)
        raf.write(StemWav.header(sampleRate, channels, dataBytes))
        raf.close()
    }
}

/** Short-to-float helper used by decoders and the mixer. */
fun shortToFloat(value: Short): Float = value / 32768f
