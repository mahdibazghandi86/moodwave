package com.moodwave.player.playback

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.media3.exoplayer.DefaultRenderersFactory
import androidx.media3.exoplayer.audio.AudioSink
import androidx.media3.exoplayer.audio.DefaultAudioSink
import com.moodwave.player.Diagnostics
import com.moodwave.player.FeatureFlags
import com.moodwave.player.audio.separation.StemMixAudioProcessor
import com.moodwave.player.audio.separation.VocalSeparationEngine
import com.moodwave.player.model.clampVocalGain
import com.moodwave.player.model.shouldUseStem
import androidx.core.content.ContextCompat
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.PlaybackException
import androidx.media3.common.PlaybackParameters
import androidx.media3.common.Player
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.ShuffleOrder
import androidx.media3.session.MediaController
import androidx.media3.session.SessionToken
import com.google.common.util.concurrent.ListenableFuture
import com.moodwave.player.data.AppRepository
import com.moodwave.player.model.EventKind
import com.moodwave.player.model.PlayEvent
import com.moodwave.player.model.PlayMode
import com.moodwave.player.model.PlayModeRules
import com.moodwave.player.model.PlaybackSettings
import com.moodwave.player.model.Track
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

/**
 * Owns the single ExoPlayer instance. It records listening signals:
 * a PLAY when a song starts, then COMPLETE, SKIP_EARLY or SKIP_LATE when the
 * song ends or is skipped.
 */
class PlaybackManager(
    context: Context,
    private val repo: AppRepository,
    val separationEngine: VocalSeparationEngine
) {
    private val appContext = context.applicationContext
    private val stemProcessor = StemMixAudioProcessor()
    private var currentSettings = PlaybackSettings()
    private var lastSeparationKey: String? = null
    private val renderersFactory = object : DefaultRenderersFactory(appContext) {
        override fun buildAudioSink(
            context: Context,
            enableFloatOutput: Boolean,
            enableAudioTrackPlaybackParams: Boolean
        ): AudioSink {
            // Keeps the default speed/pitch and silence processors after the stem mixer.
            return DefaultAudioSink.Builder(context)
                .setEnableFloatOutput(false)
                .setEnableAudioTrackPlaybackParams(enableAudioTrackPlaybackParams)
                .setAudioProcessors(arrayOf(stemProcessor))
                .build()
        }
    }
    val player: ExoPlayer = ExoPlayer.Builder(appContext, renderersFactory)
        .setAudioAttributes(
            AudioAttributes.Builder()
                .setContentType(C.AUDIO_CONTENT_TYPE_MUSIC)
                .setUsage(C.USAGE_MEDIA)
                .build(),
            true
        )
        .setHandleAudioBecomingNoisy(true)
        .build()

    private val effects = AudioEffectsController()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    /** Canonical media-item order; matches ExoPlayer's media item indices. */
    private val _queue = MutableStateFlow<List<Track>>(emptyList())
    private val _visibleQueue = MutableStateFlow<List<Track>>(emptyList())

    /** Real play order shown in the queue page (shuffle order while shuffle is on). */
    val queue: StateFlow<List<Track>> = _visibleQueue

    private val _currentTrack = MutableStateFlow<Track?>(null)
    val currentTrack: StateFlow<Track?> = _currentTrack

    private val _isPlaying = MutableStateFlow(false)
    val isPlaying: StateFlow<Boolean> = _isPlaying

    private val _positionMs = MutableStateFlow(0L)
    val positionMs: StateFlow<Long> = _positionMs

    private val _durationMs = MutableStateFlow(0L)
    val durationMs: StateFlow<Long> = _durationMs

    private var activeTrack: Track? = null
    private var activeFinalized = true
    private var lastPosition = 0L
    private var lastDuration = 0L
    private var endedHandled = false
    private var onQueueEnded: (() -> List<Track>)? = null
    /** Current play order from the shared settings. OFF = normal list order. */
    private var playMode = PlayMode.OFF
    /** Indices in shuffle order for the current queue; kept in sync with ExoPlayer. */
    private var shuffleOrder: List<Int> = emptyList()
    private var controllerFuture: ListenableFuture<MediaController>? = null
    private var mediaController: MediaController? = null

    init {
        separationEngine.onStemReady = {
            scope.launch { runCatching { syncMediaItems() } }
        }
        runCatching { effects.attach(player.audioSessionId) }
        scope.launch {
            repo.settings.collect { settings -> runCatching { applySettings(settings) } }
        }
        player.addListener(object : Player.Listener {
            override fun onIsPlayingChanged(isPlaying: Boolean) {
                _isPlaying.value = isPlaying
            }

            override fun onAudioSessionIdChanged(audioSessionId: Int) {
                // ExoPlayer creates or replaces its audio session lazily; bind
                // the effects to the new session so they stay in the sound path.
                runCatching { effects.attach(audioSessionId, force = true) }
            }

            override fun onPlayerError(error: PlaybackException) {
                Diagnostics.error(TAG, "Playback error: ${error.errorCodeName}", error)
                // If the stem WAV cannot play on this device, keep the same song on the original audio.
                if (fallbackToOriginalOnStemError()) return
                // A broken file must not stop the whole mix.
                if (player.hasNextMediaItem()) {
                    player.seekToNextMediaItem()
                    player.play()
                } else {
                    player.pause()
                }
            }
        })
        scope.launch {
            while (isActive) {
                runCatching { tick() }
                delay(250)
            }
        }
    }

    fun setQueueEndedListener(listener: (() -> List<Track>)?) {
        onQueueEnded = listener
    }

    /**
     * Starts the playback service and connects a MediaController to it.
     *
     * The controller connection is what makes Media3 post the notification and
     * enter the foreground safely. Starting the service as a foreground service
     * without a connected controller makes Android kill the app after a few
     * seconds, because nothing ever calls startForeground(). That was the cause
     * of the crash in the earlier notification build.
     *
     * Every step is wrapped so a failure only means "no notification": music
     * keeps playing and the app never crashes because of it.
     */
    private fun ensurePlaybackService() {
        runCatching {
            val existing = mediaController
            if (existing != null && existing.isConnected) return
            if (existing != null) {
                runCatching { existing.release() }
                mediaController = null
            }
            if (controllerFuture?.isDone == false) return
            controllerFuture = null
            appContext.startService(Intent(appContext, PlaybackService::class.java))
            val token = SessionToken(appContext, ComponentName(appContext, PlaybackService::class.java))
            val future = MediaController.Builder(appContext, token).buildAsync()
            controllerFuture = future
            future.addListener(
                {
                    try {
                        mediaController = future.get()
                    } catch (_: Throwable) {
                        controllerFuture = null
                    }
                },
                ContextCompat.getMainExecutor(appContext)
            )
        }
    }

    fun playTracks(tracks: List<Track>, startIndex: Int = 0) {
        if (tracks.isEmpty()) return
        syncPosition()
        finishActive()
        val safeIndex = startIndex.coerceIn(0, tracks.lastIndex)
        _queue.value = tracks
        activeTrack = null
        activeFinalized = true
        endedHandled = false
        if (playMode != PlayMode.SHUFFLE) shuffleOrder = emptyList()
        player.setMediaItems(tracks.map { toMediaItem(it) }, safeIndex, 0L)
        if (playMode == PlayMode.SHUFFLE) applyShuffleOrder(tracks.size, safeIndex)
        else refreshVisibleQueue()
        player.prepare()
        ensurePlaybackService()
        player.play()
        startActive(tracks[safeIndex])
    }

    fun togglePlayPause() {
        if (player.isPlaying) {
            player.pause()
            return
        }
        if (player.mediaItemCount == 0) return
        if (player.playbackState == Player.STATE_ENDED) {
            player.seekTo(0, 0L)
        }
        ensurePlaybackService()
        player.play()
    }

    fun next() {
        syncPosition()
        finishActive()
        if (playMode == PlayMode.REPEAT_ONE && player.mediaItemCount > 0) {
            // Repeat one: the same song starts again from the beginning.
            val index = player.currentMediaItemIndex
            val same = PlayModeRules.nextIndex(playMode, index, player.mediaItemCount, shuffleOrder) ?: index
            restartAt(same)
            return
        }
        if (player.hasNextMediaItem()) {
            player.seekToNextMediaItem()
            player.play()
            return
        }
        val more = runCatching { onQueueEnded?.invoke() }.getOrNull().orEmpty()
        if (more.isNotEmpty()) {
            appendTracks(more)
            player.seekTo(_queue.value.size - more.size, 0L)
            player.play()
        } else {
            player.seekTo(0, 0L)
            player.play()
        }
    }

    fun previous() {
        syncPosition()
        if (player.currentPosition > 3_000L) {
            player.seekTo(0L)
            return
        }
        if (player.mediaItemCount == 0) return
        finishActive()
        if (playMode == PlayMode.REPEAT_ONE) {
            // Repeat one: previous starts the same song again.
            val index = player.currentMediaItemIndex
            restartAt(index)
            return
        }
        if (player.hasPreviousMediaItem()) {
            player.seekToPreviousMediaItem()
        } else {
            player.seekTo(0, 0L)
        }
        player.play()
    }

    fun seekTo(positionMs: Long) {
        if (player.mediaItemCount == 0) return
        val target = positionMs.coerceIn(0L, lastDuration.coerceAtLeast(0L))
        player.seekTo(target)
        _positionMs.value = target
        if (!activeFinalized) lastPosition = target
    }

    fun appendTracks(tracks: List<Track>) {
        if (tracks.isEmpty()) return
        val oldSize = _queue.value.size
        _queue.value = _queue.value + tracks
        player.addMediaItems(tracks.map { toMediaItem(it) })
        if (playMode == PlayMode.SHUFFLE) {
            shuffleOrder = PlayModeRules.appendToShuffleOrder(
                shuffleOrder,
                oldSize,
                _queue.value.size
            )
            applyShuffleOrderToPlayer()
            refreshVisibleQueue()
        } else {
            refreshVisibleQueue()
        }
    }

    /** Plays the song at [position] in the visible queue order. */
    fun playQueuePosition(position: Int) {
        val mediaIndex = PlayModeRules.mediaIndexForVisiblePosition(
            _queue.value.size,
            playMode,
            shuffleOrder,
            position
        ) ?: return
        if (mediaIndex !in _queue.value.indices) return
        playTracks(_queue.value, mediaIndex)
    }

    /**
     * Swaps only the songs after the current one, so the playing song keeps
     * going without a pause while the smart mix is rebuilt live.
     */
    fun replaceQueueAfterCurrent(newTracks: List<Track>, currentTrackId: Long) {
        if (newTracks.isEmpty()) return
        val queue = _queue.value
        val queueIndex = queue.indexOfFirst { it.id == currentTrackId }
        if (queueIndex < 0) {
            playTracks(newTracks, 0)
            return
        }
        val index = player.currentMediaItemIndex
            .takeIf { it == queueIndex || (it in queue.indices && queue[it].id == currentTrackId) }
            ?: queueIndex
        val prefix = queue.subList(0, index + 1).toList()
        val prefixIds = prefix.map { it.id }.toHashSet()
        val tail = newTracks.filter { it.id !in prefixIds }
        val count = player.mediaItemCount
        if (count > index + 1) player.removeMediaItems(index + 1, count)
        if (tail.isNotEmpty()) player.addMediaItems(tail.map { toMediaItem(it) })
        _queue.value = prefix + tail
        if (playMode == PlayMode.SHUFFLE) {
            applyShuffleOrder(_queue.value.size, player.currentMediaItemIndex)
        } else {
            refreshVisibleQueue()
        }
    }

    /**
     * Removes songs from the queue and the player. The audio file is untouched.
     * If the playing song is removed, playback moves to the next song in the
     * queue (or pauses when there is none).
     */
    fun removeTracks(ids: Set<Long>) {
        if (ids.isEmpty()) return
        val queue = _queue.value
        if (queue.none { it.id in ids }) return
        val currentIndex = player.currentMediaItemIndex
        val currentId = queue.getOrNull(currentIndex)?.id
        val currentRemoved = currentId != null && currentId in ids
        val removedIndices = queue.indices.filter { queue[it].id in ids }.toSet()
        val oldShuffleOrder = shuffleOrder
        val newShuffleOrder = if (playMode == PlayMode.SHUFFLE) {
            PlayModeRules.removeFromShuffleOrder(oldShuffleOrder, removedIndices)
        } else emptyList()
        // Remove from the back so earlier indices stay valid.
        for (i in queue.indices.reversed()) {
            if (queue[i].id in ids && i < player.mediaItemCount) {
                runCatching { player.removeMediaItem(i) }
            }
        }
        _queue.value = _queue.value.filterNot { it.id in ids }
        if (currentRemoved) {
            syncPosition()
            finishActive()
            if (player.mediaItemCount > 0) {
                val nextIndex = nextIndexAfterRemoval(
                    queue.size,
                    currentIndex,
                    removedIndices,
                    oldShuffleOrder
                ).coerceAtMost(player.mediaItemCount - 1)
                player.seekTo(nextIndex, 0L)
                player.play()
            } else {
                player.pause()
                _currentTrack.value = null
            }
        }
        if (playMode == PlayMode.SHUFFLE) {
            val newSize = _queue.value.size
            val valid = newShuffleOrder.size == newSize &&
                newShuffleOrder.toSet() == (0 until newSize).toSet()
            if (valid) {
                shuffleOrder = newShuffleOrder
                if (newSize > 0) applyShuffleOrderToPlayer()
            } else if (newSize > 0) {
                applyShuffleOrder(newSize, player.currentMediaItemIndex)
                return
            } else {
                shuffleOrder = emptyList()
            }
        }
        refreshVisibleQueue()
    }

    /** Chooses the next media item when the playing song is deleted. */
    private fun nextIndexAfterRemoval(
        oldSize: Int,
        currentIndex: Int,
        removed: Set<Int>,
        oldShuffleOrder: List<Int>
    ): Int {
        val newSize = oldSize - removed.size
        if (newSize <= 0) return 0
        if (playMode != PlayMode.SHUFFLE) {
            return currentIndex.coerceAtMost(newSize - 1)
        }
        val order = PlayModeRules.visibleOrder(oldSize, PlayMode.SHUFFLE, oldShuffleOrder)
        val pos = order.indexOf(currentIndex)
        if (pos >= 0) {
            for (i in pos + 1 until order.size) {
                if (order[i] !in removed) {
                    return order[i] - removed.count { it < order[i] }
                }
            }
            for (i in pos - 1 downTo 0) {
                if (order[i] !in removed) {
                    return order[i] - removed.count { it < order[i] }
                }
            }
        }
        return currentIndex.coerceAtMost(newSize - 1)
    }

    /**
     * Refreshes the shown title, artist and cover of a queued song in place.
     * The playing song keeps its position; only its metadata changes.
     */
    fun updateTrack(track: Track) {
        val index = _queue.value.indexOfFirst { it.id == track.id }
        if (index < 0 || index >= player.mediaItemCount) return
        val isCurrent = index == player.currentMediaItemIndex
        val position = if (isCurrent) player.currentPosition.coerceAtLeast(0L) else 0L
        val wasPlaying = player.isPlaying
        player.replaceMediaItem(index, toMediaItem(track))
        if (isCurrent && position > 0L) player.seekTo(position)
        _queue.value = _queue.value.toMutableList().also { it[index] = track }
        refreshVisibleQueue()
        if (isCurrent) {
            activeTrack = track
            _currentTrack.value = track
            if (wasPlaying && !player.isPlaying) player.play()
        }
    }

    private fun applySettings(settings: PlaybackSettings) {
        // Up to 100% is plain player volume. The extra level above 100% is
        // added by the loudness enhancer in AudioEffectsController.
        runCatching { player.volume = settings.volume.coerceIn(0f, 1f) }
        runCatching {
            player.playbackParameters = PlaybackParameters(
                settings.speed.coerceIn(0.25f, 4f),
                settings.pitchFactor.coerceIn(0.25f, 4f)
            )
        }
        effects.apply(settings)
        applyPlayMode(settings.playMode)
        currentSettings = settings
        if (FeatureFlags.VOCAL_SEPARATION) {
            stemProcessor.vocalGain = clampVocalGain(settings.vocalGain)
            stemProcessor.musicGain = clampVocalGain(settings.musicGain)
            runCatching { syncSeparation() }
                .onFailure { Diagnostics.error(TAG, "Could not sync separation", it) }
        }
    }

    /** Chooses the cached stem file only when separation is on, ready and valid. */
    private fun mediaUri(track: Track): Uri {
        if (!FeatureFlags.VOCAL_SEPARATION) return Uri.parse(track.uri)
        val settings = currentSettings
        val installed = separationEngine.modelStore.isInstalled()
        val cacheValid = separationEngine.cache.hasValid(track)
        return if (shouldUseStem(settings.vocalSeparationEnabled, installed, cacheValid)) {
            Uri.fromFile(separationEngine.cache.fileFor(track))
        } else {
            Uri.parse(track.uri)
        }
    }

    /** Starts or stops separation work for the current and next song when the need changes. */
    private fun syncSeparation() {
        if (!FeatureFlags.VOCAL_SEPARATION) return
        val settings = currentSettings
        val installed = separationEngine.modelStore.isInstalled()
        val queueList = _queue.value
        val index = player.currentMediaItemIndex
        val current = queueList.getOrNull(index) ?: activeTrack
        val next = queueList.getOrNull(index + 1)
        val key = "${settings.vocalSeparationEnabled}|$installed|${current?.id}|${next?.id}|${queueList.size}"
        if (key == lastSeparationKey) return
        lastSeparationKey = key
        separationEngine.updateWanted(settings.vocalSeparationEnabled, installed, current, next)
        syncMediaItems()
    }

    /** Swaps queued media items between original audio and the cached stem WAV without stopping playback. */
    private fun syncMediaItems() {
        val count = player.mediaItemCount
        if (count <= 0) return
        val tracksById = _queue.value.associateBy { it.id.toString() }
        val currentIndex = player.currentMediaItemIndex
        val position = runCatching { player.currentPosition.coerceAtLeast(0L) }.getOrDefault(0L)
        val wasPlaying = player.isPlaying
        for (i in 0 until count) {
            val item = player.getMediaItemAt(i)
            val track = tracksById[item.mediaId] ?: continue
            val desired = mediaUri(track)
            if (item.localConfiguration?.uri == desired) continue
            runCatching {
                if (i == currentIndex) {
                    player.replaceMediaItem(i, toMediaItem(track))
                    if (position > 0L) player.seekTo(i, position)
                    if (player.playbackState == Player.STATE_IDLE) player.prepare()
                    if (wasPlaying) player.play()
                } else {
                    player.replaceMediaItem(i, toMediaItem(track))
                }
            }.onFailure {
                Diagnostics.error(TAG, "Could not switch media item $i to stem for track ${track.id}", it)
            }
        }
    }

    /**
     * If a stem WAV fails to play on this device, delete the bad cache entry and
     * resume the same song with its original file. Returns true when handled.
     */
    private fun fallbackToOriginalOnStemError(): Boolean {
        if (!FeatureFlags.VOCAL_SEPARATION) return false
        val index = player.currentMediaItemIndex
        val track = _queue.value.getOrNull(index) ?: activeTrack ?: return false
        val currentUri = player.currentMediaItem?.localConfiguration?.uri ?: return false
        val stemFile = separationEngine.cache.fileFor(track)
        if (currentUri != Uri.fromFile(stemFile)) return false
        Diagnostics.warn(TAG, "Stem playback failed; falling back to original for track ${track.id}")
        runCatching { stemFile.delete() }
        val position = runCatching { player.currentPosition.coerceAtLeast(0L) }.getOrDefault(0L)
        val shouldPlay = runCatching { player.playWhenReady }.getOrDefault(true)
        runCatching {
            player.replaceMediaItem(index, toMediaItem(track))
            if (position > 0L) player.seekTo(index, position)
            player.prepare()
            if (shouldPlay) player.play()
        }.onFailure {
            Diagnostics.error(TAG, "Fallback to original audio failed for track ${track.id}", it)
        }
        return true
    }

    /** Applies shuffle or repeat one to ExoPlayer from the shared play mode. */
    private fun applyPlayMode(mode: PlayMode) {
        val wasShuffle = playMode == PlayMode.SHUFFLE
        playMode = mode
        runCatching {
            player.repeatMode = if (mode == PlayMode.REPEAT_ONE) {
                Player.REPEAT_MODE_ONE
            } else {
                Player.REPEAT_MODE_OFF
            }
            player.shuffleModeEnabled = mode == PlayMode.SHUFFLE
        }
        if (mode == PlayMode.SHUFFLE) {
            if (!wasShuffle || shuffleOrder.size != player.mediaItemCount) {
                applyShuffleOrder(player.mediaItemCount, player.currentMediaItemIndex)
            } else {
                refreshVisibleQueue()
            }
        } else {
            refreshVisibleQueue()
        }
    }

    /** Builds a new random order with the current song first and gives it to ExoPlayer. */
    private fun applyShuffleOrder(count: Int, current: Int) {
        if (count <= 0) {
            shuffleOrder = emptyList()
            refreshVisibleQueue()
            return
        }
        val index = current.coerceIn(0, count - 1)
        shuffleOrder = PlayModeRules.shuffleOrder(count, index)
        applyShuffleOrderToPlayer()
        refreshVisibleQueue()
    }

    /** Gives the player the same order that the queue page shows. */
    private fun applyShuffleOrderToPlayer() {
        if (shuffleOrder.isEmpty()) return
        val order = ShuffleOrder.DefaultShuffleOrder(shuffleOrder.toIntArray(), System.nanoTime())
        runCatching { player.setShuffleOrder(order) }
            .onFailure { Diagnostics.error(TAG, "Could not set shuffle order", it) }
    }

    /** Recomputes the visible queue from the player's current play order. */
    private fun refreshVisibleQueue() {
        val media = _queue.value
        val order = PlayModeRules.visibleOrder(media.size, playMode, shuffleOrder)
        _visibleQueue.value = order.mapNotNull { media.getOrNull(it) }
    }

    /** Starts the song at [index] from the beginning and records a new play. */
    private fun restartAt(index: Int) {
        val safe = index.coerceIn(0, (player.mediaItemCount - 1).coerceAtLeast(0))
        player.seekTo(safe, 0L)
        player.play()
        val track = _queue.value.getOrNull(safe)
        if (track != null) startActive(track)
    }

    private fun tick() {
        // First chance to bind the effects when no session event arrived yet,
        // and a retry if the device failed to create the effect earlier.
        runCatching { effects.attach(player.audioSessionId) }
        val index = player.currentMediaItemIndex
        val track = _queue.value.getOrNull(index)
        val state = player.playbackState
        if (state != Player.STATE_ENDED) endedHandled = false

        if (track == null) return
        if (activeTrack?.id != track.id) {
            finishActive()
            startActive(track)
        }
        runCatching { syncSeparation() }
            .onFailure { Diagnostics.error(TAG, "Could not sync separation in tick", it) }

        val playerDuration = player.duration
        val duration = playerDuration.takeIf { it > 0L && it != C.TIME_UNSET } ?: track.durationMs
        lastDuration = duration

        if (state == Player.STATE_ENDED) {
            lastPosition = duration
            _positionMs.value = duration
            _durationMs.value = duration
            handleEnded()
        } else {
            val position = player.currentPosition.coerceAtLeast(0L)
            if (!activeFinalized) lastPosition = position
            _positionMs.value = position
            _durationMs.value = duration
        }
    }

    private fun handleEnded() {
        if (endedHandled) return
        endedHandled = true
        finishActive(forcedComplete = true)
        val more = runCatching { onQueueEnded?.invoke() }.getOrNull().orEmpty()
        if (more.isNotEmpty()) {
            appendTracks(more)
            player.seekTo(_queue.value.size - more.size, 0L)
            player.prepare()
            player.play()
        }
    }

    private fun startActive(track: Track) {
        activeTrack = track
        activeFinalized = false
        lastPosition = 0L
        lastDuration = track.durationMs
        _currentTrack.value = track
        _durationMs.value = track.durationMs
        repo.addEvent(
            PlayEvent(
                trackId = track.id,
                kind = EventKind.PLAY,
                positionMs = 0L,
                durationMs = track.durationMs,
                timestampMs = System.currentTimeMillis()
            )
        )
    }

    private fun finishActive(forcedComplete: Boolean = false) {
        val track = activeTrack ?: return
        if (activeFinalized) return
        activeFinalized = true
        val duration = lastDuration.takeIf { it > 0L } ?: track.durationMs
        val position = if (forcedComplete) duration else lastPosition.coerceIn(0L, duration.coerceAtLeast(0L))
        val kind = when {
            forcedComplete || (duration > 0L && position >= duration * 0.85) -> EventKind.COMPLETE
            duration > 0L && position < duration * 0.30 -> EventKind.SKIP_EARLY
            else -> EventKind.SKIP_LATE
        }
        repo.addEvent(
            PlayEvent(
                trackId = track.id,
                kind = kind,
                positionMs = position,
                durationMs = duration,
                timestampMs = System.currentTimeMillis()
            )
        )
    }

    private fun syncPosition() {
        if (activeTrack == null) return
        lastPosition = player.currentPosition.coerceAtLeast(0L)
        val d = player.duration
        if (d > 0L && d != C.TIME_UNSET) lastDuration = d
    }

    private fun toMediaItem(track: Track): MediaItem {
        val extras = android.os.Bundle().apply {
            putLong("trackId", track.id)
            putLong("durationMs", track.durationMs)
        }
        return MediaItem.Builder()
            .setMediaId(track.id.toString())
            .setUri(mediaUri(track))
            .setMediaMetadata(
                MediaMetadata.Builder()
                    .setTitle(track.title)
                    .setArtist(track.artist)
                    .setAlbumTitle(track.album)
                    .apply {
                        val art = track.albumArtUri
                        if (art.isNotBlank()) setArtworkUri(Uri.parse(art))
                    }
                    .setExtras(extras)
                    .build()
            )
            .build()
    }

    private companion object {
        const val TAG = "MoodwavePlayback"
    }
}
