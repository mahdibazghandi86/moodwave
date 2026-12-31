package com.moodwave.player.audio

import android.content.Context
import android.media.AudioFormat
import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import android.net.Uri
import com.moodwave.player.Diagnostics
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.floor

/**
 * Decodes the first part of an audio file to mono PCM. It is intentionally
 * bounded (35 seconds by default) so analyzing a large library stays fast.
 */
object PcmDecoder {
    private const val DEFAULT_MAX_SECONDS = 60
    private const val TARGET_SAMPLE_RATE = 16000

    fun decode(
        context: Context,
        uri: Uri,
        maxSeconds: Int = DEFAULT_MAX_SECONDS,
        targetSampleRate: Int = TARGET_SAMPLE_RATE
    ): FloatArray? {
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
                // Not all decoders accept this key. The output format is checked below.
            }

            codec = MediaCodec.createDecoderByType(mime)
            codec.configure(format, null, null, 0)
            codec.start()

            val maxSamples = maxSeconds * sampleRate
            val builder = FloatBuilder(maxSamples.coerceAtMost(2_000_000))
            val info = MediaCodec.BufferInfo()
            var inputDone = false
            var outputDone = false
            var loops = 0

            while (!outputDone && builder.size < maxSamples && loops < 60_000) {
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
                        appendPcm(outputBuffer, channels, pcmEncoding, builder, maxSamples)
                    }
                    codec.releaseOutputBuffer(outputIndex, false)
                    if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) outputDone = true
                }
            }

            if (builder.size < 2048) return null
            val raw = builder.toArray()
            return resample(raw, sampleRate, targetSampleRate, maxSeconds)
        } catch (e: Exception) {
            Diagnostics.error("MoodwaveWhisper", "Could not decode audio for $uri", e)
            return null
        } finally {
            try {
                codec?.stop()
            } catch (_: Exception) {
            }
            try {
                codec?.release()
            } catch (_: Exception) {
            }
            try {
                extractor.release()
            } catch (_: Exception) {
            }
        }
    }

    private fun appendPcm(
        buffer: ByteBuffer,
        channels: Int,
        pcmEncoding: Int,
        out: FloatBuilder,
        maxSamples: Int
    ) {
        buffer.order(ByteOrder.LITTLE_ENDIAN)
        if (pcmEncoding == AudioFormat.ENCODING_PCM_FLOAT) {
            val fb = buffer.asFloatBuffer()
            val frames = fb.remaining() / channels
            for (i in 0 until frames) {
                if (out.size >= maxSamples) return
                var sum = 0f
                for (c in 0 until channels) sum += fb.get()
                out.add(safeSample(sum / channels))
            }
        } else {
            val sb = buffer.asShortBuffer()
            val frames = sb.remaining() / channels
            for (i in 0 until frames) {
                if (out.size >= maxSamples) return
                var sum = 0f
                for (c in 0 until channels) sum += sb.get() / 32768f
                out.add(safeSample(sum / channels))
            }
        }
    }

    /** Decoders can output NaN or out-of-range values from a broken file. Keep only real samples. */
    private fun safeSample(value: Float): Float =
        if (value.isFinite()) value.coerceIn(-1f, 1f) else 0f

    private fun resample(input: FloatArray, sourceRate: Int, targetRate: Int, maxSeconds: Int): FloatArray {
        if (sourceRate <= 0 || targetRate <= 0) return input
        if (sourceRate == targetRate) return input
        val maxOut = maxSeconds * targetRate
        val outLength = ((input.size.toLong() * targetRate) / sourceRate).toInt().coerceAtMost(maxOut)
        if (outLength <= 0) return FloatArray(0)
        val out = FloatArray(outLength)
        val ratio = sourceRate.toDouble() / targetRate.toDouble()
        for (i in 0 until outLength) {
            val pos = i * ratio
            val idx = floor(pos).toInt()
            val frac = (pos - idx).toFloat()
            val a = input.getOrElse(idx) { 0f }
            val b = input.getOrElse(idx + 1) { a }
            out[i] = a + (b - a) * frac
        }
        return out
    }

    private class FloatBuilder(initialCapacity: Int) {
        private var data = FloatArray(initialCapacity.coerceAtLeast(4096))
        var size: Int = 0
            private set

        fun add(value: Float) {
            if (size == data.size) {
                data = data.copyOf(data.size * 2)
            }
            data[size++] = value
        }

        fun toArray(): FloatArray = data.copyOf(size)
    }
}
