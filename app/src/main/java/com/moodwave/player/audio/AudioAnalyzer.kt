package com.moodwave.player.audio

import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.net.Uri
import android.os.BatteryManager
import com.moodwave.player.data.AppRepository
import com.moodwave.player.model.Track
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import java.util.concurrent.ConcurrentHashMap

data class AnalysisStatus(
    val done: Int = 0,
    val total: Int = 0,
    val audioAnalyzed: Int = 0
) {
    val isRunning: Boolean get() = done < total
    val fraction: Float get() = if (total <= 0) 1f else done.toFloat() / total
}

/**
 * Analyzes songs in the background, one at a time, and stores the result in
 * [AppRepository]. Decoding failures fall back to metadata heuristics so every
 * song always has features.
 *
 * Every song also gets one pass of the YAMNet model. Songs whose stored result
 * has a lower [YamNetMapper.MODEL_VERSION] are queued once and upgraded; their
 * old values stay in place if decoding or the model fails.
 */
class AudioAnalyzer(
    context: Context,
    private val repo: AppRepository,
    private val isPlaying: () -> Boolean = { false }
) {
    private val appContext = context.applicationContext
    private val yamNet = YamNetAnalyzer(appContext)
    // Decoding is blocking codec and file work, so it runs on the IO pool.
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val channel = Channel<Long>(Channel.UNLIMITED)
    private val pending = ConcurrentHashMap<Long, Track>()
    /** Songs queued right now. Cleared when done, so a later scan can retry. */
    private val queued = ConcurrentHashMap<Long, Boolean>()
    private var done = 0
    private var total = 0
    private var audioAnalyzed = 0
    private var sincePersist = 0

    private val _status = MutableStateFlow(AnalysisStatus())
    val status: StateFlow<AnalysisStatus> = _status

    init {
        scope.launch {
            for (trackId in channel) {
                try {
                    val track = pending.remove(trackId)
                    queued.remove(trackId)
                    if (track != null) {
                        runCatching { analyze(track) }
                        done++
                        if (sincePersist >= 4) runCatching { flush() }
                        _status.value = AnalysisStatus(done, total, audioAnalyzed)
                        // Go slower while music is playing, so playback never stutters.
                        if (isPlaying()) delay(1200)
                    }
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Throwable) {
                    // One bad song must never stop the queue or close the app.
                    queued.remove(trackId)
                    pending.remove(trackId)
                }
            }
        }
    }

    /**
     * Queues songs that are new, have no real analysis yet, or were analyzed
     * with an older model version. A later scan can retry failed songs.
     */
    fun enqueue(tracks: List<Track>) {
        val targets = tracks.filter { track ->
            val existing = repo.featureOf(track.id)
            existing == null || !existing.analyzed || existing.modelVersion < YamNetMapper.MODEL_VERSION
        }
        val added = ArrayList<Track>()
        for (track in targets) {
            if (queued.putIfAbsent(track.id, true) == null) added.add(track)
        }
        if (added.isEmpty()) return
        total += added.size
        for (track in added) {
            pending[track.id] = track
        }
        added.forEach { channel.trySend(it.id) }
        _status.value = AnalysisStatus(done, total, audioAnalyzed)
    }

    private fun analyze(track: Track) {
        val hint = HeuristicFeatures.fromTrack(track)
        val existing = repo.featureOf(track.id)
        // Already analyzed by the current model version: keep it as it is.
        if (existing != null && existing.analyzed &&
            existing.modelVersion >= YamNetMapper.MODEL_VERSION
        ) return
        // Low battery and not charging: leave the old result and retry later.
        if (!hasEnoughBattery()) return

        val samples = try {
            PcmDecoder.decode(appContext, Uri.parse(track.uri))
        } catch (_: Throwable) {
            null
        }
        if (samples == null || samples.size < 4096) {
            // Decode failed: keep an earlier real result; otherwise keep the guess.
            if (existing == null || !existing.analyzed) {
                repo.putFeature(track.id, hint.copy(source = "heuristic-failed"), persist = false)
                sincePersist++
            }
            return
        }

        val audio = AudioFeatureExtractor.analyzeSections(samples)
        audioAnalyzed++
        val base = AudioFeatureExtractor.mergeWithHint(audio, hint)

        // The model runs on fewer windows while music plays to keep the CPU calm.
        val windows = if (isPlaying()) PLAYING_WINDOWS else YamNetAnalyzer.DEFAULT_WINDOWS
        val model = runCatching { yamNet.analyze(samples, windows) }.getOrNull()

        val result = when {
            model != null -> YamNetMapper.mergeInto(base, model)
            // Model failed: keep an earlier model result when there was one.
            existing != null && existing.modelVersion >= YamNetMapper.MODEL_VERSION -> existing
            else -> base
        }
        // base has modelVersion 0, so a failed model song is tried again next scan.
        repo.putFeature(track.id, result, persist = false)
        sincePersist++
    }

    private fun hasEnoughBattery(): Boolean = runCatching {
        val intent = appContext.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
            ?: return@runCatching true
        val status = intent.getIntExtra(BatteryManager.EXTRA_STATUS, -1)
        val charging = status == BatteryManager.BATTERY_STATUS_CHARGING ||
            status == BatteryManager.BATTERY_STATUS_FULL
        if (charging) return@runCatching true
        val level = intent.getIntExtra(BatteryManager.EXTRA_LEVEL, -1)
        val scale = intent.getIntExtra(BatteryManager.EXTRA_SCALE, 100)
        if (level < 0 || scale <= 0) return@runCatching true
        level * 100 / scale >= 20
    }.getOrDefault(true)

    private fun flush() {
        runCatching { repo.persistFeatures() }
        sincePersist = 0
    }

    fun cancel() {
        runCatching { yamNet.close() }
        scope.cancel()
    }

    companion object {
        private const val PLAYING_WINDOWS = 12
    }
}
