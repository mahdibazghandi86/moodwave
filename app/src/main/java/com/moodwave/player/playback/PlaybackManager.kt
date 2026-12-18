package com.moodwave.player.playback

import android.content.Context
import android.content.Intent
import androidx.core.content.ContextCompat
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.PlaybackException
import androidx.media3.common.PlaybackParameters
import androidx.media3.common.Player
import androidx.media3.exoplayer.ExoPlayer
import com.moodwave.player.data.AppRepository
import com.moodwave.player.model.EventKind
import com.moodwave.player.model.PlayEvent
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
class PlaybackManager(context: Context, private val repo: AppRepository) {
    private val appContext = context.applicationContext
    val player: ExoPlayer = ExoPlayer.Builder(appContext)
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

    private val _queue = MutableStateFlow<List<Track>>(emptyList())
    val queue: StateFlow<List<Track>> = _queue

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

    /**
     * True after the media session service has built its session. Playback is
     * only started once this is true, so the player never starts playing
     * before the notification handler exists. Starting the player first and
     * creating the service later made Android kill the app (foreground
     * service deadline) and the notification never appeared.
     */
    private var serviceReady = false
    private var pendingStart: (() -> Unit)? = null

    init {
        runCatching { effects.attach(player.audioSessionId) }
        scope.launch {
            repo.settings.collect { settings -> applySettings(settings) }
        }
        player.addListener(object : Player.Listener {
            override fun onIsPlayingChanged(isPlaying: Boolean) {
                _isPlaying.value = isPlaying
            }

            override fun onPlayerError(error: PlaybackException) {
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
                tick()
                delay(250)
            }
        }
    }

    /** Called by the service once its session exists. */
    fun notifyServiceReady() {
        serviceReady = true
        val pending = pendingStart
        pendingStart = null
        pending?.invoke()
    }

    /** Called when the service goes away so the next play starts it again. */
    fun notifyServiceDestroyed() {
        serviceReady = false
    }

    fun setQueueEndedListener(listener: (() -> List<Track>)?) {
        onQueueEnded = listener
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
        val startPlayback = {
            player.setMediaItems(tracks.map { toMediaItem(it) }, safeIndex, 0L)
            player.prepare()
            player.play()
            startActive(tracks[safeIndex])
        }
        // Start the service first; play only after its session is ready.
        if (serviceReady) {
            startPlayback()
        } else {
            pendingStart = startPlayback
            // If the service cannot start (for example the app is in the
            // background), fall back to playing without the notification
            // instead of not playing at all.
            if (!startNotificationService()) {
                pendingStart = null
                startPlayback()
            }
        }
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
        val resume = { player.play() }
        if (serviceReady) {
            resume()
        } else {
            pendingStart = resume
            if (!startNotificationService()) {
                pendingStart = null
                resume()
            }
        }
    }

    /**
     * Starts the media session service so the notification with controls
     * appears. Returns false when Android refuses (app in the background).
     */
    private fun startNotificationService(): Boolean {
        return try {
            val intent = Intent(appContext, PlaybackService::class.java)
            ContextCompat.startForegroundService(appContext, intent)
            true
        } catch (_: Exception) {
            false
        }
    }

    fun next() {
        syncPosition()
        finishActive()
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
        _queue.value = _queue.value + tracks
        player.addMediaItems(tracks.map { toMediaItem(it) })
    }

    private fun applySettings(settings: PlaybackSettings) {
        runCatching {
            player.playbackParameters = PlaybackParameters(
                settings.speed.coerceIn(0.25f, 4f),
                settings.pitchFactor.coerceIn(0.25f, 4f)
            )
        }
        effects.apply(settings)
    }

    private fun tick() {
        val index = player.currentMediaItemIndex
        val track = _queue.value.getOrNull(index)
        val state = player.playbackState
        if (state != Player.STATE_ENDED) endedHandled = false

        if (track == null) return
        if (activeTrack?.id != track.id) {
            finishActive()
            startActive(track)
        }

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
            .setUri(track.uri)
            .setMediaMetadata(
                MediaMetadata.Builder()
                    .setTitle(track.title)
                    .setArtist(track.artist)
                    .setAlbumTitle(track.album)
                    .setExtras(extras)
                    .build()
            )
            .build()
    }
}
