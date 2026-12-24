package com.moodwave.player.audio

import android.content.Context
import android.os.Process
import org.tensorflow.lite.Interpreter
import java.io.Closeable
import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * Runs the YAMNet model on mono 16 kHz PCM audio on the device.
 *
 * The model file (assets/yamnet.tflite, Apache-2.0, see MODEL_LICENSE) takes
 * 15600 samples (0.96 s) and returns 521 AudioSet class scores. It is not used
 * by the library scan yet; step v1.4.1 connects it to [AudioAnalyzer].
 */
class YamNetAnalyzer(context: Context) : Closeable {
    private val appContext = context.applicationContext
    private var interpreter: Interpreter? = null
    private var outputSize = YamNetMapper.EXPECTED_CLASSES

    /** Class names in model output order. */
    val labels: List<String> by lazy { loadLabels() }

    /** True when the model file is in assets and loads without an error. */
    @Synchronized
    fun prepare(): Boolean = interpreter != null || openModel()

    private fun openModel(): Boolean {
        return runCatching {
            val bytes = loadModelBytes()
            val interp = Interpreter(bytes, Interpreter.Options().setNumThreads(2))
            val shape = interp.getOutputTensor(0).shape()
            outputSize = shape.lastOrNull() ?: YamNetMapper.EXPECTED_CLASSES
            interpreter = interp
            true
        }.getOrDefault(false)
    }

    private fun loadModelBytes(): ByteBuffer {
        // Read by stream, so it works even when the asset is compressed in the APK.
        val bytes = appContext.assets.open(MODEL_ASSET).use { it.readBytes() }
        return ByteBuffer.allocateDirect(bytes.size)
            .order(ByteOrder.nativeOrder())
            .apply {
                put(bytes)
                rewind()
            }
    }

    private fun loadLabels(): List<String> =
        runCatching {
            appContext.assets.open(LABELS_ASSET).bufferedReader().useLines { lines ->
                lines.map { it.trim() }.filter { it.isNotEmpty() }.toList()
            }
        }.getOrDefault(emptyList())

    /**
     * Scores one window of exactly [YamNetMapper.WINDOW_SAMPLES] samples in
     * [-1, 1]. Returns 521 scores, or null if the model is not available.
     */
    @Synchronized
    fun analyzeWindow(window: FloatArray): FloatArray? {
        if (window.size != YamNetMapper.WINDOW_SAMPLES) return null
        if (interpreter == null && !openModel()) return null
        val interp = interpreter ?: return null
        return runCatching {
            val input = arrayOf(window)
            val outShape = interp.getOutputTensor(0).shape()
            if (outShape.size >= 2) {
                val out = Array(1) { FloatArray(outputSize) }
                interp.run(input, out)
                out[0]
            } else {
                val out = FloatArray(outputSize)
                interp.run(input, out)
                out
            }
        }.getOrNull()
    }

    /**
     * Analyzes up to [maxWindows] windows spread over the given clip and maps
     * the average scores to energy, calm and a mood label.
     */
    fun analyze(samples: FloatArray, maxWindows: Int = DEFAULT_WINDOWS): YamNetMood? {
        if (samples.size < YamNetMapper.WINDOW_SAMPLES) return null
        if (labels.isEmpty()) return null
        val previousPriority = runCatching { Process.getThreadPriority(Process.myTid()) }.getOrDefault(0)
        runCatching { Process.setThreadPriority(Process.THREAD_PRIORITY_BACKGROUND) }
        try {
            val windows = buildWindows(samples.size, maxWindows)
            val average = FloatArray(outputSize)
            var count = 0
            for (start in windows) {
                val window = FloatArray(YamNetMapper.WINDOW_SAMPLES)
                System.arraycopy(samples, start, window, 0, YamNetMapper.WINDOW_SAMPLES)
                val scores = analyzeWindow(window) ?: continue
                val n = minOf(average.size, scores.size)
                for (i in 0 until n) average[i] += scores[i]
                count++
            }
            if (count == 0) return null
            for (i in average.indices) average[i] /= count
            return YamNetMapper.map(average, labels)
        } finally {
            runCatching { Process.setThreadPriority(previousPriority) }
        }
    }

    /** Start sample of each window, spread from the start to the end of the clip. */
    private fun buildWindows(sampleCount: Int, maxWindows: Int): List<Int> {
        val w = YamNetMapper.WINDOW_SAMPLES
        if (sampleCount <= w) return listOf(0)
        val lastStart = sampleCount - w
        val windows = maxWindows.coerceAtLeast(1)
        if (windows == 1) return listOf(0)
        val starts = LinkedHashSet<Int>()
        for (i in 0 until windows) {
            val pos = ((i.toLong() * lastStart) / (windows - 1)).toInt().coerceIn(0, lastStart)
            starts.add(pos)
        }
        return starts.toList()
    }

    @Synchronized
    override fun close() {
        runCatching { interpreter?.close() }
        interpreter = null
    }

    companion object {
        const val MODEL_ASSET = "yamnet.tflite"
        const val LABELS_ASSET = "yamnet_labels.txt"
        /** SHA-256 of the MediaPipe YAMNet model file; checked by unit tests. */
        const val MODEL_SHA256 = "4d8b4a53282dc83ef04e3e7dbc4fbc98082e34e44ed798e16c3a0cdd4c584faf"
        const val MODEL_LICENSE = "Apache-2.0 (MediaPipe YAMNet, AudioSet ontology CC-BY-4.0)"
        const val DEFAULT_WINDOWS = 30
    }
}
