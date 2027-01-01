package com.moodwave.player.audio.separation

import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import com.moodwave.player.Diagnostics
import com.moodwave.player.model.MDX_CHUNK_FRAMES
import com.moodwave.player.model.MDX_COMPENSATE
import com.moodwave.player.model.MDX_DIM_F
import com.moodwave.player.model.MDX_HOP
import com.moodwave.player.model.MDX_N_FFT
import com.moodwave.player.model.separationErrorText
import java.io.File
import java.nio.FloatBuffer
import java.util.Arrays
import kotlin.math.min

/** Result of one separation run; [message] is a short reason when [ok] is false. */
data class MdxSeparationResult(val ok: Boolean, val message: String = "")

/**
 * Runs UVR-MDX-NET-Voc_FT on a decoded stereo song and writes a 4-channel stem
 * WAV: vocal L, vocal R, music L, music R. The host does STFT/iSTFT, chunking
 * and overlap-add; the ONNX graph works on complex spectra chunks.
 *
 * Audio is processed chunk by chunk with a small overlap-add ring buffer, so
 * memory stays bounded for long songs. Any error returns a failed result with
 * a short reason; the caller keeps the original audio playing.
 */
class MdxSeparator(private val modelFile: File) {
    fun separate(
        stereoPcm: ShortArray,
        outFile: File,
        onProgress: (Float) -> Unit = {}
    ): MdxSeparationResult {
        val totalFrames = stereoPcm.size / 2
        if (totalFrames < MDX_HOP) return MdxSeparationResult(false, "audio too short")
        val stft = Stft(MDX_N_FFT, MDX_HOP)
        val totalStftFrames = stft.frameCount(totalFrames)
        val chunkSpan = MDX_CHUNK_FRAMES * MDX_HOP
        val bufferSize = (MDX_CHUNK_FRAMES - 1) * MDX_HOP + MDX_N_FFT
        val tail = bufferSize - chunkSpan
        val vocalL = FloatArray(bufferSize)
        val vocalR = FloatArray(bufferSize)
        val musicL = FloatArray(bufferSize)
        val musicR = FloatArray(bufferSize)
        val windowSum = FloatArray(bufferSize)
        val input = FloatArray(4 * MDX_DIM_F * MDX_CHUNK_FRAMES)
        val re = FloatArray(MDX_N_FFT)
        val im = FloatArray(MDX_N_FFT)

        var options: OrtSession.SessionOptions? = null
        var session: OrtSession? = null
        var buffer: StemWavWriter? = null
        try {
            outFile.parentFile?.let { parent ->
                if (!parent.exists() && !parent.mkdirs() && !parent.exists()) {
                    Diagnostics.error(TAG, "Could not create stem folder: ${parent.absolutePath}")
                    return MdxSeparationResult(false, "cache folder could not be created")
                }
            }
            Diagnostics.info(TAG, "Starting separation with model ${modelFile.absolutePath}")
            val env = OrtEnvironment.getEnvironment()
            val opts = OrtSession.SessionOptions()
            options = opts
            opts.setIntraOpNumThreads(2)
            opts.setOptimizationLevel(OrtSession.SessionOptions.OptLevel.ALL_OPT)
            val ortSession = env.createSession(modelFile.absolutePath, opts)
            session = ortSession
            val inputName = ortSession.inputNames.first()
            val shape = longArrayOf(1, 4, MDX_DIM_F.toLong(), MDX_CHUNK_FRAMES.toLong())
            var written = 0
            var chunkStart = 0
            var lastFlushBase = 0
            val writer = StemWavWriter(outFile)
            buffer = writer
            while (chunkStart < totalStftFrames) {
                Arrays.fill(input, 0f)
                val valid = min(MDX_CHUNK_FRAMES, totalStftFrames - chunkStart)
                for (t in 0 until valid) {
                    val frame = chunkStart + t
                    analyzePcmFrame(stereoPcm, 0, frame, re, im, stft)
                    for (f in 0 until MDX_DIM_F) {
                        input[(f) * MDX_CHUNK_FRAMES + t] = re[f]
                        input[(MDX_DIM_F + f) * MDX_CHUNK_FRAMES + t] = im[f]
                    }
                    analyzePcmFrame(stereoPcm, 1, frame, re, im, stft)
                    for (f in 0 until MDX_DIM_F) {
                        input[(2 * MDX_DIM_F + f) * MDX_CHUNK_FRAMES + t] = re[f]
                        input[(3 * MDX_DIM_F + f) * MDX_CHUNK_FRAMES + t] = im[f]
                    }
                }
                val base = chunkStart * MDX_HOP - MDX_N_FFT / 2
                val tensor = OnnxTensor.createTensor(env, FloatBuffer.wrap(input), shape)
                val result = try {
                    ortSession.run(mapOf(inputName to tensor))
                } finally {
                    tensor.close()
                }
                try {
                    val outputTensor = result.get(0) as OnnxTensor
                    @Suppress("UNCHECKED_CAST")
                    val planes = (outputTensor.value as Array<*>) [0] as Array<Array<FloatArray>>
                    for (t in 0 until valid) {
                        val frame = chunkStart + t
                        fillSpectrum(planes, 0, t, re, im)
                        addChannelFrame(
                            re, im, frame, 0, base, stereoPcm, totalFrames,
                            vocalL, musicL, windowSum, stft
                        )
                        fillSpectrum(planes, 2, t, re, im)
                        addChannelFrame(
                            re, im, frame, 1, base, stereoPcm, totalFrames,
                            vocalR, musicR, windowSum, stft
                        )
                    }
                } finally {
                    runCatching { result.close() }
                }

                // Samples before base + chunkSpan cannot get any more overlap-add
                // from later chunks, so they are final and can be written now.
                for (i in 0 until chunkSpan) {
                    val global = base + i
                    if (global in 0 until totalFrames) {
                        val w = windowSum[i].let { if (it < 1e-6f) 1e-6f else it }
                        writer.writeFrame(vocalL[i] / w, vocalR[i] / w, musicL[i] / w, musicR[i] / w)
                        written++
                    }
                }
                for (i in 0 until tail) {
                    vocalL[i] = vocalL[chunkSpan + i]
                    vocalR[i] = vocalR[chunkSpan + i]
                    musicL[i] = musicL[chunkSpan + i]
                    musicR[i] = musicR[chunkSpan + i]
                    windowSum[i] = windowSum[chunkSpan + i]
                }
                for (i in tail until bufferSize) {
                    vocalL[i] = 0f
                    vocalR[i] = 0f
                    musicL[i] = 0f
                    musicR[i] = 0f
                    windowSum[i] = 0f
                }
                lastFlushBase = base + chunkSpan
                chunkStart += MDX_CHUNK_FRAMES
                onProgress((chunkStart.toFloat() / totalStftFrames.coerceAtLeast(1)).coerceIn(0f, 1f))
            }
            // Flush the last tail of the ring buffer.
            for (i in 0 until tail) {
                val global = lastFlushBase + i
                if (global in 0 until totalFrames) {
                    val w = windowSum[i].let { if (it < 1e-6f) 1e-6f else it }
                    writer.writeFrame(vocalL[i] / w, vocalR[i] / w, musicL[i] / w, musicR[i] / w)
                    written++
                }
            }
            if (written != totalFrames) {
                Diagnostics.error(TAG, "Stem incomplete: wrote $written of $totalFrames frames")
                return MdxSeparationResult(false, "engine failed: incomplete output")
            }
            Diagnostics.info(TAG, "Stem written: ${outFile.absolutePath} ($written frames)")
            return MdxSeparationResult(true)
        } catch (e: Throwable) {
            val message = separationErrorText(e)
            Diagnostics.error(TAG, "Separation failed: $message", e)
            return MdxSeparationResult(false, message)
        } finally {
            runCatching { buffer?.close() }
            runCatching { session?.close() }
            runCatching { options?.close() }
        }
    }

    private fun analyzePcmFrame(
        pcm: ShortArray,
        channel: Int,
        frame: Int,
        re: FloatArray,
        im: FloatArray,
        stft: Stft
    ) {
        val totalFrames = pcm.size / 2
        val start = frame * MDX_HOP - MDX_N_FFT / 2
        for (i in 0 until MDX_N_FFT) {
            val pos = start + i
            val sample = if (pos in 0 until totalFrames) pcm[pos * 2 + channel] / 32768f else 0f
            re[i] = sample * stft.window[i]
            im[i] = 0f
        }
        Fft.forward(re, im)
    }

    private fun fillSpectrum(
        planes: Array<Array<FloatArray>>,
        planeOffset: Int,
        t: Int,
        re: FloatArray,
        im: FloatArray
    ) {
        Arrays.fill(re, 0f)
        Arrays.fill(im, 0f)
        val pr = planes[planeOffset]
        val pi = planes[planeOffset + 1]
        for (f in 0 until MDX_DIM_F) {
            re[f] = pr[f][t]
            im[f] = pi[f][t]
        }
    }

    private fun addChannelFrame(
        re: FloatArray,
        im: FloatArray,
        frame: Int,
        channel: Int,
        base: Int,
        pcm: ShortArray,
        totalFrames: Int,
        vocalBuf: FloatArray,
        musicBuf: FloatArray,
        windowSum: FloatArray,
        stft: Stft
    ) {
        Fft.inverse(re, im)
        val start = frame * MDX_HOP - MDX_N_FFT / 2
        val relStart = start - base
        for (i in 0 until MDX_N_FFT) {
            val idx = relStart + i
            if (idx !in 0 until vocalBuf.size) continue
            val global = start + i
            val mix = if (global in 0 until totalFrames) pcm[global * 2 + channel] / 32768f else 0f
            val w = stft.window[i]
            // re[] is the windowed vocal frame (iFFT of the model spectrum).
            // Vocal and music share the analysis/synthesis window so
            // vocal + music reconstructs the original sample.
            val vocal = re[i] * MDX_COMPENSATE
            accumulateStemSample(mix, vocal, w, vocalBuf, musicBuf, idx)
            if (channel == 0) windowSum[idx] += w * w
        }
    }

    private companion object {
        const val TAG = "MoodwaveVocal"
    }
}
