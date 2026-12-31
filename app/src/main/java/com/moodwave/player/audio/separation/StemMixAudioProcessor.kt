package com.moodwave.player.audio.separation

import androidx.media3.common.C
import androidx.media3.common.audio.AudioProcessor
import androidx.media3.common.audio.BaseAudioProcessor
import com.moodwave.player.model.STEM_CHANNELS
import com.moodwave.player.model.clampVocalGain
import com.moodwave.player.model.mixGainSample
import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * Mixes the four-channel stem WAV (vocal L, vocal R, music L, music R) into
 * stereo using the two slider gains. The gains are volatile fields, so a slider
 * change affects the next audio buffer without a seek or a player rebuild.
 *
 * Normal stereo songs (two channels) bypass the processor completely, so with
 * vocal separation off the audio path is the same as before.
 */
class StemMixAudioProcessor : BaseAudioProcessor() {
    @Volatile
    var vocalGain: Float = 1f

    @Volatile
    var musicGain: Float = 1f

    override fun onConfigure(inputAudioFormat: AudioProcessor.AudioFormat): AudioProcessor.AudioFormat {
        if (inputAudioFormat.channelCount == STEM_CHANNELS &&
            inputAudioFormat.encoding == C.ENCODING_PCM_16BIT
        ) {
            return AudioProcessor.AudioFormat(
                inputAudioFormat.sampleRate,
                2,
                C.ENCODING_PCM_16BIT
            )
        }
        return inputAudioFormat
    }

    override fun isActive(): Boolean =
        inputAudioFormat.channelCount == STEM_CHANNELS &&
            inputAudioFormat.encoding == C.ENCODING_PCM_16BIT &&
            outputAudioFormat.channelCount == 2

    override fun queueInput(inputBuffer: ByteBuffer) {
        val frames = inputBuffer.remaining() / 8
        if (frames <= 0) {
            inputBuffer.position(inputBuffer.limit())
            return
        }
        val output = replaceOutputBuffer(frames * 4)
        inputBuffer.order(ByteOrder.LITTLE_ENDIAN)
        output.order(ByteOrder.LITTLE_ENDIAN)
        val vg = clampVocalGain(vocalGain)
        val mg = clampVocalGain(musicGain)
        val input = inputBuffer.asShortBuffer()
        for (i in 0 until frames) {
            val vocalL = input.get() / 32768f
            val vocalR = input.get() / 32768f
            val musicL = input.get() / 32768f
            val musicR = input.get() / 32768f
            val left = mixGainSample(vocalL, musicL, vg, mg)
            val right = mixGainSample(vocalR, musicR, vg, mg)
            output.putShort((left * 32767f).toInt().toShort())
            output.putShort((right * 32767f).toInt().toShort())
        }
        inputBuffer.position(inputBuffer.limit())
        output.flip()
    }

    override fun onReset() {
        // Gains are kept across songs; only buffers are reset by BaseAudioProcessor.
    }
}
