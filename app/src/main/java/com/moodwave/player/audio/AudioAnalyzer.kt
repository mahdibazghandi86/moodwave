package com.moodwave.player.audio

import android.content.Context
import android.net.Uri
import com.moodwave.player.data.AppRepository
import com.moodwave.player.model.Track
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.channels.Channel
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
 */
class AudioAnalyzer(context: Context, private val repo: AppRepository) {
    private val appContext = context.applicationContext
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val channel = Channel<Long>(Channel.UNLIMITED)
    private val pending = ConcurrentHashMap<Long, Track>()
    private val seen = HashSet<Long>()
    private var done = 0
    private var total = 0
    private var audioAnalyzed = 0
    private var sincePersist = 0

    private val _status = MutableStateFlow(AnalysisStatus())
    val status: StateFlow<AnalysisStatus> = _status

    init {
        scope.launch {
            for (trackId in channel) {
                val track = pending.remove(trackId)
                if (track != null) {
                    analyze(track)
                    done++
                    if (sincePersist >= 4) flush()
                    _status.value = AnalysisStatus(done, total, audioAnalyzed)
                }
            }
        }
    }

    /** Queues songs that do not have stored features yet. */
    fun enqueue(tracks: List<Track>) {
        val added = ArrayList<Track>()
        synchronized(seen) {
            for (track in tracks) {
                if (seen.add(track.id)) added.add(track)
            }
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
        // Heuristics that were already stored at library load are replaced.
        if (existing != null && existing.analyzed && existing.source == "audio") return
        val features = try {
            val samples = PcmDecoder.decode(appContext, Uri.parse(track.uri))
            if (samples != null && samples.size >= 4096) {
                val audio = AudioFeatureExtractor.analyzeSections(samples)
                audioAnalyzed++
                AudioFeatureExtractor.mergeWithHint(audio, hint)
            } else {
                hint
            }
        } catch (_: Throwable) {
            hint
        }
        repo.putFeature(track.id, features, persist = false)
        sincePersist++
    }

    private fun flush() {
        repo.persistFeatures()
        sincePersist = 0
    }

    fun cancel() {
        scope.cancel()
    }
}
