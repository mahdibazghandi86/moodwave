package com.moodwave.player.audio.lyrics

import com.moodwave.player.Diagnostics
import com.moodwave.player.model.WhisperSegment
import com.moodwave.player.model.whisperErrorText
import java.io.File
import java.util.concurrent.atomic.AtomicBoolean

interface WhisperTranscriber {
    fun transcribe(
        modelFile: File,
        samples: FloatArray,
        threads: Int,
        onProgress: (Float) -> Unit
    ): List<WhisperSegment>?

    fun cancel()

    /** Short reason for the last null result, or null when none was recorded. */
    val lastError: String? get() = null
}

/**
 * Small JNI bridge to whisper.cpp. The native library is built from the
 * pinned source in app/src/main/cpp/whisper.cpp (MIT license).
 */
class WhisperEngine : WhisperTranscriber {
    private val ptrLock = Any()
    private val busy = AtomicBoolean(false)

    @Volatile
    private var sessionPtr: Long = 0L

    @Volatile
    override var lastError: String? = null
        private set

    override fun transcribe(
        modelFile: File,
        samples: FloatArray,
        threads: Int,
        onProgress: (Float) -> Unit
    ): List<WhisperSegment>? {
        lastError = null
        if (samples.isEmpty()) {
            lastError = "No audio to transcribe"
            return null
        }
        if (!modelFile.isFile) {
            lastError = "Whisper model file missing"
            Diagnostics.error(TAG, "Whisper model file is missing: ${modelFile.absolutePath}")
            return null
        }
        val libError = libraryError
        if (libError != null) {
            lastError = libError
            Diagnostics.error(TAG, libError)
            return null
        }
        if (!busy.compareAndSet(false, true)) {
            lastError = "Whisper engine is busy"
            return null
        }
        var ptr = 0L
        try {
            activeProgressListener = onProgress
            ptr = try {
                nativeInit(modelFile.absolutePath)
            } catch (e: Throwable) {
                lastError = whisperErrorText(e)
                Diagnostics.error(TAG, "nativeInit failed", e)
                0L
            }
            if (ptr == 0L) {
                if (lastError == null) lastError = "Whisper model could not be loaded"
                Diagnostics.error(TAG, "Whisper model init failed: ${modelFile.absolutePath}")
                return null
            }
            synchronized(ptrLock) { sessionPtr = ptr }
            val raw = try {
                nativeTranscribe(ptr, samples, threads)
            } catch (e: Throwable) {
                lastError = whisperErrorText(e)
                Diagnostics.error(TAG, "nativeTranscribe failed", e)
                null
            }
            if (raw == null) {
                if (lastError == null) lastError = "Whisper engine failed"
                Diagnostics.error(TAG, "Whisper transcription returned no result")
                return null
            }
            val parsed = parseNativeSegments(raw)
            Diagnostics.info(TAG, "Whisper produced ${parsed.size} segments from ${samples.size} samples")
            return parsed
        } catch (e: Throwable) {
            lastError = whisperErrorText(e)
            Diagnostics.error(TAG, "Whisper transcription crashed", e)
            return null
        } finally {
            activeProgressListener = null
            synchronized(ptrLock) {
                if (sessionPtr == ptr) sessionPtr = 0L
                if (ptr != 0L) runCatching { nativeFree(ptr) }
            }
            busy.set(false)
        }
    }

    override fun cancel() {
        synchronized(ptrLock) {
            val ptr = sessionPtr
            if (ptr != 0L) {
                try {
                    nativeCancel(ptr)
                } catch (e: Throwable) {
                    Diagnostics.error(TAG, "nativeCancel failed", e)
                }
            }
        }
    }

    private fun parseNativeSegments(raw: Array<String>): List<WhisperSegment> {
        val out = ArrayList<WhisperSegment>(raw.size)
        for (line in raw) {
            val parts = line.split('\t', limit = 3)
            if (parts.size != 3) continue
            val start = parts[0].toLongOrNull() ?: continue
            val end = parts[1].toLongOrNull() ?: start
            val text = parts[2]
            if (text.isNotBlank()) out.add(WhisperSegment(start, end, text))
        }
        return out
    }

    private external fun nativeInit(modelPath: String): Long
    private external fun nativeTranscribe(ptr: Long, samples: FloatArray, threads: Int): Array<String>?
    private external fun nativeCancel(ptr: Long)
    private external fun nativeFree(ptr: Long)

    companion object {
        private const val TAG = "MoodwaveWhisper"

        @Volatile
        private var activeProgressListener: ((Float) -> Unit)? = null

        @Volatile
        private var libraryError: String? = null

        @JvmStatic
        fun onNativeProgress(progress: Float) {
            val p = if (progress.isFinite()) progress.coerceIn(0f, 1f) else 0f
            activeProgressListener?.invoke(p)
        }

        init {
            try {
                System.loadLibrary("moodwave_whisper")
                Diagnostics.info(TAG, "Native Whisper library loaded")
            } catch (e: Throwable) {
                libraryError = whisperErrorText(e)
                Diagnostics.error(TAG, "Could not load native Whisper library", e)
            }
        }
    }
}
