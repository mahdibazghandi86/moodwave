package com.moodwave.player.audio.separation

import android.content.Context
import android.media.AudioFormat
import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import android.net.Uri
import com.moodwave.player.Diagnostics
import com.moodwave.player.model.STEM_SAMPLE_RATE
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.floor

/**
 * Decodes one song to stereo 16-bit PCM at [STEM_SAMPLE_RATE] for the vocal
 * separator. Stereo channels stay separate; mono songs are copied to both.
 * Any failure returns null so the player keeps working normally.
 */
object StereoDecoder {
    fun decodeToStereoPcm(
        context: Context,
        uri: Uri,
        targetRate: Int = STEM_SAMPLE_RATE
    ): ShortArray? {
        val extractor = MediaExtractor()
        var codec: MediaCodec? = null
        try {
            extractor.setDataSource(context, uri, null)
            var trackIndex = -1
            var format: MediaFormat? = null
            for (i in 0 until extractor.trackCount) {
                val f = extractor.getTrackFormat(i)
                val mime = f.getString(MediaFormat.KEY_MIME).orEmpty()
                if (mime.startsWith("audio/")) {
                    trackIndex = i
                    format = f
                    break
                }
            }
            if (trackIndex < 0 || format == null) return null
            extractor.selectTrack(trackIndex)

            val mime = format.getString(MediaFormat.KEY_MIME) ?: return null
            var sampleRate = format.getInteger(MediaFormat.KEY_SAMPLE_RATE)
            var channels = format.getInteger(MediaFormat.KEY_CHANNEL_COUNT).coerceAtLeast(1)
            var pcmEncoding = AudioFormat.ENCODING_PCM_16BIT
            try {
                format.setInteger(MediaFormat.KEY_PCM_ENCODING, AudioFormat.ENCODING_PCM_16BIT)
            } catch (_: Exception) {
                // Some decoders refuse this key; the output format is checked below.
            }
            codec = MediaCodec.createDecoderByType(mime)
            codec.configure(format, null, null, 0)
            codec.start()

            val left = FloatBuilder(1_048_576)
            val right = FloatBuilder(1_048_576)
            val info = MediaCodec.BufferInfo()
            var inputDone = false
            var outputDone = false
            var loops = 0

            while (!outputDone && loops < 2_000_000) {
                loops++
                if (!inputDone) {
                    val inputIndex = codec.dequeueInputBuffer(10_000)
                    if (inputIndex >= 0) {
                        val inputBuffer = codec.getInputBuffer(inputIndex)
                        if (inputBuffer != null) {
                            val sampleSize = extractor.readSampleData(inputBuffer, 0)
                            if (sampleSize < 0) {
                                codec.queueInputBuffer(
                                    inputIndex, 0, 0, 0, MediaCodec.BUFFER_FLAG_END_OF_STREAM
                                )
                                inputDone = true
                            } else {
                                codec.queueInputBuffer(
                                    inputIndex, 0, sampleSize, extractor.sampleTime, 0
                                )
                                extractor.advance()
                            }
                        }
                    }
                }
                val outputIndex = codec.dequeueOutputBuffer(info, 10_000)
                if (outputIndex == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                    val outFormat = codec.outputFormat
                    sampleRate = outFormat.getInteger(MediaFormat.KEY_SAMPLE_RATE)
                    channels = outFormat.getInteger(MediaFormat.KEY_CHANNEL_COUNT).coerceAtLeast(1)
                    if (outFormat.containsKey(MediaFormat.KEY_PCM_ENCODING)) {
                        pcmEncoding = outFormat.getInteger(MediaFormat.KEY_PCM_ENCODING)
                    }
                } else if (outputIndex >= 0) {
                    val outputBuffer = codec.getOutputBuffer(outputIndex)
                    if (outputBuffer != null && info.size > 0 &&
                        (info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG) == 0
                    ) {
                        outputBuffer.position(info.offset)
                        outputBuffer.limit(info.offset + info.size)
                        appendStereo(outputBuffer, channels, pcmEncoding, left, right)
                    }
                    codec.releaseOutputBuffer(outputIndex, false)
                    if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) outputDone = true
                }
            }

            val frames = minOf(left.size, right.size)
            if (frames < 4096) return null
            val outFrames = if (sampleRate == targetRate) frames
            else ((frames.toLong() * targetRate) / sampleRate.coerceAtLeast(1)).toInt()
            if (outFrames <= 0) return null
            val out = ShortArray(outFrames * 2)
            val ratio = sampleRate.toDouble() / targetRate.toDouble()
            for (i in 0 until outFrames) {
                val srcPos = i * ratio
                val idx = floor(srcPos).toInt()
                val frac = (srcPos - idx).toFloat()
                val l = resampleSample(left, idx, frac)
                val r = resampleSample(right, idx, frac)
                out[i * 2] = (l.coerceIn(-1f, 1f) * 32767f).toInt().toShort()
                out[i * 2 + 1] = (r.coerceIn(-1f, 1f) * 32767f).toInt().toShort()
            }
            return out
        } catch (e: Throwable) {
            Diagnostics.error("MoodwaveVocal", "Could not decode stereo audio for $uri", e)
            return null
        } finally {
            runCatching { codec?.stop() }
            runCatching { codec?.release() }
            runCatching { extractor.release() }
        }
    }

    private fun resampleSample(data: FloatBuilder, idx: Int, frac: Float): Float {
        val a = data.getOrElse(idx) { 0f }
        val b = data.getOrElse(idx + 1) { a }
        val v = a + (b - a) * frac
        return if (v.isFinite()) v else 0f
    }

    private fun appendStereo(
        buffer: ByteBuffer,
        channels: Int,
        pcmEncoding: Int,
        left: FloatBuilder,
        right: FloatBuilder
    ) {
        buffer.order(ByteOrder.LITTLE_ENDIAN)
        if (pcmEncoding == AudioFormat.ENCODING_PCM_FLOAT) {
            val fb = buffer.asFloatBuffer()
            val frames = fb.remaining() / channels
            for (i in 0 until frames) {
                val l = fb.get()
                val r = if (channels > 1) fb.get() else l
                for (c in 2 until channels) fb.get()
                left.add(safe(l))
                right.add(safe(r))
            }
        } else {
            val sb = buffer.asShortBuffer()
            val frames = sb.remaining() / channels
            for (i in 0 until frames) {
                val l = sb.get() / 32768f
                val r = if (channels > 1) sb.get() / 32768f else l
                for (c in 2 until channels) sb.get()
                left.add(safe(l))
                right.add(safe(r))
            }
        }
    }

    private fun safe(v: Float): Float = if (v.isFinite()) v.coerceIn(-1f, 1f) else 0f

    private class FloatBuilder(initialCapacity: Int) {
        private var data = FloatArray(initialCapacity.coerceAtLeast(4096))
        var size: Int = 0
            private set

        fun add(value: Float) {
            if (size == data.size) data = data.copyOf(data.size * 2)
            data[size++] = value
        }

        fun getOrElse(index: Int, fallback: () -> Float): Float =
            if (index in 0 until size) data[index] else fallback()
    }
}
