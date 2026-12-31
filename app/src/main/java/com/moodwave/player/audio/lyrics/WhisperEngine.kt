package com.moodwave.player.audio.lyrics

import com.moodwave.player.model.WhisperSegment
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

    override fun transcribe(
        modelFile: File,
        samples: FloatArray,
        threads: Int,
        onProgress: (Float) -> Unit
    ): List<WhisperSegment>? {
        if (samples.isEmpty() || !modelFile.isFile) return null
        if (!busy.compareAndSet(false, true)) return null
        var ptr = 0L
        try {
            activeProgressListener = onProgress
            ptr = runCatching { nativeInit(modelFile.absolutePath) }.getOrDefault(0L)
            if (ptr == 0L) return null
            synchronized(ptrLock) { sessionPtr = ptr }
            val raw = runCatching { nativeTranscribe(ptr, samples, threads) }.getOrNull() ?: return null
            return parseNativeSegments(raw)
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
            if (ptr != 0L) runCatching { nativeCancel(ptr) }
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
        @Volatile
        private var activeProgressListener: ((Float) -> Unit)? = null

        @JvmStatic
        fun onNativeProgress(progress: Float) {
            val p = if (progress.isFinite()) progress.coerceIn(0f, 1f) else 0f
            activeProgressListener?.invoke(p)
        }

        init {
            runCatching { System.loadLibrary("moodwave_whisper") }
        }
    }
}
