package com.moodwave.player.audio.separation

import android.content.Context
import android.net.Uri
import android.os.Process
import com.moodwave.player.Diagnostics
import com.moodwave.player.model.Track
import com.moodwave.player.model.separationErrorText
import com.moodwave.player.model.separationTargets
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
    val progress: Float = 0f,
    val message: String = ""
)

/**
 * Background queue for stem separation. It only works while the switch is on
 * and the model is installed. The current song and the next queue song are
 * prepared; finished files go to [StemCache]. One song is processed at a time
 * with a low thread priority so playback stays smooth. Errors never close the app;
 * the reason is kept in [SeparationStatus.message] and logged.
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
    private var currentTrackId: Long? = null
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
        currentTrackId = current?.id
        if (!enabled) {
            stopWork()
            _status.value = SeparationStatus(SeparationState.OFF, current?.id)
            return
        }
        if (!modelInstalled) {
            stopWork()
            Diagnostics.warn(TAG, "Vocal model not installed; separation is waiting")
            _status.value = SeparationStatus(
                SeparationState.MODEL_MISSING,
                current?.id,
                0f,
                "model file missing"
            )
            return
        }
        val currentValid = current?.let { cache.hasValid(it) } ?: true
        val nextValid = next?.let { cache.hasValid(it) } ?: true
        val targetIds = separationTargets(
            enabled = true,
            installed = true,
            currentId = current?.id,
            currentCacheValid = currentValid,
            nextId = next?.id,
            nextCacheValid = nextValid
        )
        val targets = ArrayList<Track>(2)
        if (current != null && current.id in targetIds) targets.add(current)
        if (next != null && next.id != current?.id && next.id in targetIds) targets.add(next)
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
        val targetIdSet = targets.map { it.id }.toHashSet()
        val cancelActive = activeTrackId != null && activeTrackId !in targetIdSet
        if (cancelActive) {
            stopWork()
        }
        synchronized(lock) {
            queue.removeAll { it.id !in targetIdSet }
            queuedIds.removeAll { it !in targetIdSet }
            for (track in targets) {
                if (track.id == activeTrackId || track.id in queuedIds) continue
                queue.addLast(track)
                queuedIds.add(track.id)
            }
        }
        Diagnostics.info(
            TAG,
            "Queue separation for ${targets.map { it.id }}; current=${current?.id}, cached=$currentValid"
        )
        _status.value = SeparationStatus(
            state = when {
                current != null && currentValid -> SeparationState.READY
                activeTrackId != null -> SeparationState.PREPARING
                else -> SeparationState.WAITING
            },
            trackId = current?.id ?: targets.first().id,
            progress = if (current != null && currentValid) 1f else 0f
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

    /** Records a failure for the current song and stops preparing further queued songs. */
    private fun fail(trackId: Long, message: String) {
        val text = message.ifBlank { "engine failed" }
        Diagnostics.error(TAG, "Separation failed for track $trackId: $text")
        synchronized(lock) {
            queue.clear()
            queuedIds.clear()
        }
        if (trackId == currentTrackId) {
            _status.value = SeparationStatus(SeparationState.ERROR, trackId, 0f, text)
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
                val isCurrentTrack = track.id == currentTrackId
                try {
                    if (!enabled || !modelStore.isInstalled() || cache.hasValid(track)) {
                        continue
                    }
                    val model = modelStore.modelFile()
                    if (model == null) {
                        fail(track.id, "model file missing")
                        continue
                    }
                    Diagnostics.info(TAG, "Preparing track ${track.id} from ${track.uri}")
                    if (isCurrentTrack) {
                        _status.value = SeparationStatus(SeparationState.PREPARING, track.id, 0f)
                    }
                    val pcm = try {
                        decodePcm(appContext, Uri.parse(track.uri))
                    } catch (e: Throwable) {
                        fail(track.id, "audio decode failed (${separationErrorText(e)})")
                        continue
                    }
                    if (pcm == null || pcm.isEmpty()) {
                        Diagnostics.error(TAG, "Audio decoder returned no PCM for track ${track.id}")
                        fail(track.id, "audio decode failed")
                        continue
                    }
                    val temp = cache.tempFile(track)
                    val result = try {
                        MdxSeparator(model).separate(pcm, temp) { progress ->
                            if (track.id == currentTrackId) {
                                _status.value = SeparationStatus(
                                    SeparationState.PREPARING,
                                    track.id,
                                    progress
                                )
                            }
                        }
                    } catch (e: Throwable) {
                        Diagnostics.error(TAG, "Separator threw for track ${track.id}", e)
                        MdxSeparationResult(false, separationErrorText(e))
                    }
                    if (!result.ok) {
                        runCatching { temp.delete() }
                        fail(track.id, result.message.ifBlank { "engine failed" })
                        continue
                    }
                    val target = cache.fileFor(track)
                    if (cache.commit(temp, target)) {
                        cache.evictIfNeeded(target)
                        Diagnostics.info(TAG, "Stem ready for track ${track.id}")
                        if (track.id == currentTrackId) {
                            _status.value = SeparationStatus(SeparationState.READY, track.id, 1f)
                        }
                        runCatching { onStemReady?.invoke(track.id) }
                    } else {
                        runCatching { temp.delete() }
                        fail(track.id, "cache write failed")
                    }
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Throwable) {
                    Diagnostics.error(TAG, "Unexpected failure for track ${track.id}", e)
                    fail(track.id, separationErrorText(e))
                } finally {
                    val more = synchronized(lock) {
                        activeTrackId = null
                        queue.isNotEmpty()
                    }
                    if (!more) {
                        _status.value = when (_status.value.state) {
                            SeparationState.PREPARING ->
                                SeparationStatus(SeparationState.READY, currentTrackId, 1f)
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

    private companion object {
        const val TAG = "MoodwaveVocal"
    }
}
