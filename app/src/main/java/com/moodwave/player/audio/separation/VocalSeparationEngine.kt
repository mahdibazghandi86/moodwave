package com.moodwave.player.audio.separation

import android.content.Context
import android.net.Uri
import android.os.Process
import com.moodwave.player.model.Track
import com.moodwave.player.model.shouldQueuePreparation
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

enum class SeparationState { OFF, MODEL_MISSING, WAITING, PREPARING, READY, ERROR }

data class SeparationStatus(
    val state: SeparationState = SeparationState.OFF,
    val trackId: Long? = null,
    val progress: Float = 0f
)

/**
 * Background queue for stem separation. It only works while the switch is on
 * and the model is installed. The current song and the next queue song are
 * prepared; finished files go to [StemCache]. One song is processed at a time
 * with a low thread priority so playback stays smooth. Errors never close the app.
 */
class VocalSeparationEngine(
    context: Context,
    val modelStore: VocalModelStore,
    val cache: StemCache,
    private val decodePcm: (Context, Uri) -> ShortArray? = { ctx, uri ->
        StereoDecoder.decodeToStereoPcm(ctx, uri)
    }
) {
    private val appContext = context.applicationContext
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val lock = Any()
    private val _status = MutableStateFlow(SeparationStatus())
    val status: StateFlow<SeparationStatus> = _status

    /** Called on a worker thread after a stem file for this track is ready. */
    @Volatile
    var onStemReady: ((Long) -> Unit)? = null

    private var enabled = false
    private var activeTrackId: Long? = null
    private val queue = ArrayDeque<Track>()
    private val queuedIds = HashSet<Long>()
    private var worker: Job? = null

    /**
     * Tells the engine what the player needs now. When the switch is off or the
     * model is missing it stops all work immediately. The active song is kept
     * if it is still needed, so a song change does not throw away work already
     * running for the song that just became current.
     */
    fun updateWanted(enabled: Boolean, modelInstalled: Boolean, current: Track?, next: Track?) {
        this.enabled = enabled
        if (!enabled) {
            stopWork()
            _status.value = SeparationStatus(SeparationState.OFF, current?.id)
            return
        }
        if (!modelInstalled) {
            stopWork()
            _status.value = SeparationStatus(SeparationState.MODEL_MISSING, current?.id)
            return
        }
        val targets = ArrayList<Track>(2)
        if (current != null && shouldQueuePreparation(true, true, cache.hasValid(current))) {
            targets.add(current)
        }
        if (next != null && next.id != current?.id &&
            shouldQueuePreparation(true, true, cache.hasValid(next))
        ) {
            targets.add(next)
        }
        if (targets.isEmpty()) {
            synchronized(lock) {
                queue.clear()
                queuedIds.clear()
            }
            if (activeTrackId == null) {
                _status.value = if (current != null) {
                    SeparationStatus(SeparationState.READY, current.id, 1f)
                } else SeparationStatus(SeparationState.WAITING)
            }
            return
        }
        val targetIds = targets.map { it.id }.toHashSet()
        val cancelActive = activeTrackId != null && activeTrackId !in targetIds
        if (cancelActive) {
            stopWork()
        }
        synchronized(lock) {
            queue.removeAll { it.id !in targetIds }
            queuedIds.removeAll { it !in targetIds }
            for (track in targets) {
                if (track.id == activeTrackId || track.id in queuedIds) continue
                queue.addLast(track)
                queuedIds.add(track.id)
            }
        }
        _status.value = SeparationStatus(
            if (activeTrackId != null) SeparationState.PREPARING else SeparationState.WAITING,
            current?.id ?: targets.first().id,
            0f
        )
        startWorkerIfNeeded()
    }

    /** Stops all background work (switch off or app leaving the feature). */
    fun stopWork() {
        synchronized(lock) {
            queue.clear()
            queuedIds.clear()
            activeTrackId = null
            worker?.cancel()
            worker = null
        }
    }

    private fun startWorkerIfNeeded() {
        synchronized(lock) {
            if (worker?.isActive == true) return
            worker = scope.launch {
                try {
                    runWorker()
                } finally {
                    synchronized(lock) {
                        activeTrackId = null
                        worker = null
                    }
                }
            }
        }
    }

    private suspend fun runWorker() {
        val previousPriority = runCatching { Process.getThreadPriority(Process.myTid()) }.getOrDefault(0)
        runCatching { Process.setThreadPriority(Process.THREAD_PRIORITY_BACKGROUND) }
        try {
            while (currentCoroutineContext().isActive) {
                var nextTrack: Track? = null
                synchronized(lock) {
                    nextTrack = queue.removeFirstOrNull()
                    nextTrack?.let {
                        queuedIds.remove(it.id)
                        activeTrackId = it.id
                    }
                }
                val track = nextTrack ?: break
                try {
                    if (!enabled || !modelStore.isInstalled() || cache.hasValid(track)) {
                        continue
                    }
                    val model = modelStore.modelFile() ?: continue
                    _status.value = SeparationStatus(SeparationState.PREPARING, track.id, 0f)
                    val pcm = decodePcm(appContext, Uri.parse(track.uri))
                    if (pcm == null) {
                        _status.value = SeparationStatus(SeparationState.ERROR, track.id, 0f)
                        continue
                    }
                    val temp = cache.tempFile(track)
                    val ok = runCatching {
                        MdxSeparator(model).separate(pcm, temp) { progress ->
                            _status.value = SeparationStatus(SeparationState.PREPARING, track.id, progress)
                        }
                    }.getOrDefault(false)
                    if (!ok) {
                        runCatching { temp.delete() }
                        _status.value = SeparationStatus(SeparationState.ERROR, track.id, 0f)
                        continue
                    }
                    val target = cache.fileFor(track)
                    if (cache.commit(temp, target)) {
                        cache.evictIfNeeded(target)
                        _status.value = SeparationStatus(SeparationState.READY, track.id, 1f)
                        runCatching { onStemReady?.invoke(track.id) }
                    } else {
                        runCatching { temp.delete() }
                        _status.value = SeparationStatus(SeparationState.ERROR, track.id, 0f)
                    }
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Throwable) {
                    _status.value = SeparationStatus(SeparationState.ERROR, track.id, 0f)
                } finally {
                    val more = synchronized(lock) {
                        activeTrackId = null
                        queue.isNotEmpty()
                    }
                    if (!more) {
                        _status.value = when (_status.value.state) {
                            SeparationState.PREPARING -> SeparationStatus(SeparationState.READY)
                            else -> _status.value
                        }
                    }
                }
            }
        } finally {
            runCatching { Process.setThreadPriority(previousPriority) }
            synchronized(lock) {
                activeTrackId = null
            }
        }
    }
}
