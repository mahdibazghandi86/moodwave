package com.moodwave.player.ui

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.moodwave.player.FeatureFlags
import com.moodwave.player.MoodwaveApp
import com.moodwave.player.audio.AnalysisStatus
import com.moodwave.player.audio.HeuristicFeatures
import com.moodwave.player.audio.lyrics.LyricsTagReader
import com.moodwave.player.audio.separation.SeparationStatus
import com.moodwave.player.model.ExtractionStatus
import com.moodwave.player.model.LyricActionStatus
import com.moodwave.player.model.LyricsDoc
import com.moodwave.player.model.VocalModelStatus
import com.moodwave.player.data.MusicLibrary
import com.moodwave.player.model.AudioFeatures
import com.moodwave.player.model.DailyMix
import com.moodwave.player.model.Mood
import com.moodwave.player.model.MoodDislike
import com.moodwave.player.model.PlaybackSettings
import com.moodwave.player.model.TemporaryLike
import com.moodwave.player.model.Track
import com.moodwave.player.model.RefreshGate
import com.moodwave.player.model.TrackEdit
import com.moodwave.player.model.buildLibraryTracks
import com.moodwave.player.model.editedLyricsDoc
import com.moodwave.player.model.whisperModelByKey
import com.moodwave.player.model.planLibraryRefresh
import com.moodwave.player.model.sanitizeMixEntries
import com.moodwave.player.model.filterDeleted
import com.moodwave.player.model.withEdit
import com.moodwave.player.model.forMood
import com.moodwave.player.smart.SmartPlaylistEngine
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.time.LocalDate

enum class LibraryFilter(val label: String) {
    ALL("All"),
    LIKED("Liked")
}

class PlayerViewModel(app: Application) : AndroidViewModel(app) {
    private val moodApp = app as MoodwaveApp
    private val repo = moodApp.repository
    private val analyzer = moodApp.analyzer
    val playback = moodApp.playback

    val hasPermission = MutableStateFlow(MusicLibrary.hasAudioPermission(app))
    val loading = MutableStateFlow(false)
    /** Visible tracks: songs in disabled folders are hidden. */
    val tracks = MutableStateFlow<List<Track>>(emptyList())
    private var rawTracks: List<Track> = emptyList()
    /** Folder name -> song count, for the Folders tab. */
    val folders = MutableStateFlow<Map<String, Int>>(emptyMap())
    val dislikes: StateFlow<Map<Long, MoodDislike>> = repo.dislikes
    val disabledFolders: StateFlow<Set<String>> = repo.disabledFolders
    val lyrics: StateFlow<Map<Long, String>> = repo.lyrics
    val lyricDocs: StateFlow<Map<Long, LyricsDoc>> = repo.lyricDocs
    val moodOverrides: StateFlow<Map<Long, String>> = repo.moodOverrides
    val trackTags: StateFlow<Map<Long, List<String>>> = repo.trackTags
    /** Display overrides per song: edited title, artist, cover and tags. */
    val trackEdits: StateFlow<Map<Long, TrackEdit>> = repo.trackEdits
    val queue: StateFlow<List<Track>> = playback.queue
    val features = MutableStateFlow<Map<Long, AudioFeatures>>(repo.featuresSnapshot())
    val mix = MutableStateFlow<DailyMix?>(
        repo.loadMix()?.takeIf { it.dateIso == today() }?.let { m -> m.copy(entries = sanitizeMixEntries(m.entries)) }
    )
    val likedIds = MutableStateFlow<Set<Long>>(emptySet())
    /** Songs in the favorites list (permanent heart). */
    val lovedIds = MutableStateFlow<Set<Long>>(emptySet())
    val likedDetails = MutableStateFlow<Map<Long, TemporaryLike>>(emptyMap())
    /** Heart-tap count per song, for the counter on the heart button. */
    val likeCounts = MutableStateFlow<Map<Long, Int>>(emptyMap())
    /** Bumps on every mood reset, so the home page can show a confirmation. */
    private val _moodResetSignal = MutableStateFlow(0)
    val moodResetSignal: StateFlow<Int> = _moodResetSignal
    /** True while the active queue is the smart Daily Mix. */
    val smartQueueState = MutableStateFlow(false)
    val libraryFilter = MutableStateFlow(LibraryFilter.ALL)
    val settings: StateFlow<PlaybackSettings> = repo.settings
    val vocalModelStatus: StateFlow<VocalModelStatus> = moodApp.vocalModelStore.status
    val separationStatus: StateFlow<SeparationStatus> = moodApp.separationEngine.status
    val whisperModelStatus: StateFlow<VocalModelStatus> = moodApp.whisperModelStore.status
    val lyricsExtractionStatus: StateFlow<ExtractionStatus> = moodApp.lyricsExtractor.status
    private val _lyricActionStatus = MutableStateFlow(LyricActionStatus())
    val lyricActionStatus: StateFlow<LyricActionStatus> = _lyricActionStatus
    private val localLyricAttempted = HashSet<Long>()
    val analysis: StateFlow<AnalysisStatus> = analyzer.status
    val currentTrack: StateFlow<Track?> = playback.currentTrack
    val isPlaying: StateFlow<Boolean> = playback.isPlaying
    val positionMs: StateFlow<Long> = playback.positionMs
    val durationMs: StateFlow<Long> = playback.durationMs

    /** Only one library scan runs at a time; a second pull-to-refresh is ignored. */
    private val refreshGate = RefreshGate()

    init {
        playback.setQueueEndedListener { extendForQueue() }
        refreshLikes()
        viewModelScope.launch {
            repo.signalVersion.drop(1).collectLatest {
                delay(700)
                regenerateMix()
            }
        }
        viewModelScope.launch {
            repo.featureVersion.collectLatest {
                delay(2500)
                // While a batch is analyzed, wait for the end-of-batch rebuild below.
                if (analyzer.status.value.isRunning) return@collectLatest
                // Building the mix scans every song; keep it off the main thread.
                withContext(Dispatchers.Default) {
                    features.value = repo.featuresSnapshot()
                    if (mix.value != null) regenerateMix()
                }
            }
        }
        viewModelScope.launch {
            // When an analysis batch finishes, refresh the features and rebuild the mix once.
            analyzer.status.collectLatest { st ->
                if (st.total > 0 && st.done >= st.total && !st.isRunning) {
                    withContext(Dispatchers.Default) {
                        features.value = repo.featuresSnapshot()
                        regenerateMix(updateLiveQueue = isSmartQueue())
                    }
                }
            }
        }
        if (hasPermission.value) refresh()
    }

    fun onPermissionResult(granted: Boolean) {
        hasPermission.value = granted
        if (granted) refresh() else tracks.value = emptyList()
    }

    fun refresh() {
        val app = getApplication<Application>()
        if (!MusicLibrary.hasAudioPermission(app)) {
            hasPermission.value = false
            return
        }
        // A scan that is already running stays in charge: no second scan starts.
        if (!refreshGate.tryStart()) return
        hasPermission.value = true
        viewModelScope.launch {
            loading.value = true
            try {
                val scanned = withContext(Dispatchers.IO) { MusicLibrary.loadTracks(app) }
                // Post-processing over the whole library is heavy; keep it off the main thread.
                val plan = withContext(Dispatchers.Default) {
                    planLibraryRefresh(
                        scanned = scanned,
                        deleted = repo.deletedSnapshot(),
                        edits = repo.trackEditsSnapshot(),
                        features = repo.featuresSnapshot(),
                        modelVersion = com.moodwave.player.audio.YamNetMapper.MODEL_VERSION,
                        coverExists = { path -> java.io.File(path).isFile }
                    )
                }
                // Permission may have gone away while scanning: keep the old list.
                if (!MusicLibrary.hasAudioPermission(app)) {
                    hasPermission.value = false
                    return@launch
                }
                withContext(Dispatchers.Default) {
                    // Every new song gets heuristic features immediately so the mix can be built fast.
                    // Existing songs keep their saved features, likes, tags and edits.
                    if (plan.missingFeatures.isNotEmpty()) {
                        repo.putFeatures(
                            plan.missingFeatures.associate { it.id to HeuristicFeatures.fromTrack(it) },
                            persist = true
                        )
                    }
                    // Only new songs, unfinished songs and songs from an older model are analyzed.
                    analyzer.enqueue(plan.toAnalyze)
                    // Replace the list only after the plan is ready, so an error keeps the old list.
                    rawTracks = plan.visibleTracks
                    applyFolderFilter()
                    features.value = repo.featuresSnapshot()
                }
                // On the main thread: a playing smart mix can swap its coming songs.
                ensureMix(recreate = false)
                refreshLikes()
            } catch (e: CancellationException) {
                throw e
            } catch (_: Throwable) {
                // Keep the old list and tell the user in a short message.
                runCatching {
                    android.widget.Toast.makeText(
                        app,
                        "Could not refresh the library",
                        android.widget.Toast.LENGTH_SHORT
                    ).show()
                }
            } finally {
                loading.value = false
                refreshGate.finish()
            }
        }
    }

    private fun ensureMix(recreate: Boolean) {
        val all = tracks.value
        if (all.isEmpty()) return
        val today = today()
        val existing = mix.value
        if (!recreate && existing != null && existing.dateIso == today) {
            // Keep today's mix only when the library is the same as when it was built.
            // A new or removed song must show up in the smart playlist right away.
            val ids = all.map { it.id }.toSet()
            if (repo.loadMixLibraryIds() == ids) return
        }
        regenerateMix(updateLiveQueue = isSmartQueue())
    }

    /** Features with the user's manual mood fixes applied. */
    fun effectiveFeatures(): Map<Long, AudioFeatures> {
        val base = repo.featuresSnapshot()
        val overrides = repo.moodOverrides.value
        if (overrides.isEmpty()) return base
        val out = HashMap(base)
        for ((id, moodName) in overrides) {
            val mood = runCatching { Mood.valueOf(moodName) }.getOrNull() ?: continue
            val original = out[id] ?: HeuristicFeatures.fromTrack(
                rawTracks.firstOrNull { it.id == id } ?: continue
            )
            out[id] = original.forMood(mood)
        }
        return out
    }

    /**
     * The songs the app shows: scanned songs minus deleted ones, with display
     * overrides (title, artist, cover) applied when the cover file still exists.
     */
    private fun presentTracks(scanned: List<Track>): List<Track> =
        buildLibraryTracks(
            scanned = scanned,
            deleted = repo.deletedSnapshot(),
            edits = repo.trackEditsSnapshot(),
            coverExists = { path -> java.io.File(path).isFile }
        )

    private fun applyFolderFilter() {
        val disabled = repo.disabledFolders.value
        val visible = if (disabled.isEmpty()) rawTracks else rawTracks.filter { it.folder !in disabled }
        tracks.value = visible
        folders.value = rawTracks.groupingBy { it.folder }.eachCount()
    }

    fun setFolderEnabled(folder: String, enabled: Boolean) {
        repo.setFolderEnabled(folder, enabled)
        applyFolderFilter()
        regenerateMix()
    }

    fun playFolder(folder: String) {
        val list = tracks.value.filter { it.folder == folder }
        if (list.isNotEmpty()) {
            smartQueueState.value = false
            playback.playTracks(list, 0)
        }
    }

    /**
     * Rebuilds the smart mix from scratch with the current signals.
     * The seed is stable per day, so the same signals give the same mix and a new
     * signal (dislike, like, skip) only reshapes it the right way.
     * With [updateLiveQueue] the songs after the current one are replaced right away,
     * while the current song keeps playing.
     */
    private fun regenerateMix(
        updateLiveQueue: Boolean = false,
        keepSeed: Boolean = true,
        seedTrack: Track? = null
    ) {
        val all = tracks.value
        if (all.isEmpty()) return
        val date = today()
        val anchor = seedTrack ?: if (keepSeed) {
            mix.value?.seedTrackId?.let { id -> all.firstOrNull { it.id == id } }
        } else null
        val generated = runCatching {
            SmartPlaylistEngine.generate(
                tracks = all,
                features = effectiveFeatures(),
                events = repo.eventsSnapshot(),
                likes = repo.likesSnapshot(),
                nowMs = System.currentTimeMillis(),
                dateIso = date,
                seed = date.hashCode().toLong() * 31L,
                dislikes = repo.dislikesSnapshot(),
                seedTrack = anchor,
                tagOverrides = repo.trackTags.value,
                moodResetAtMs = repo.settings.value.moodResetAtMs
            )
        }.getOrNull() ?: return
        repo.saveMix(generated)
        repo.saveMixLibraryIds(all.map { it.id }.toSet())
        mix.value = generated
        if (updateLiveQueue && smartQueueState.value) {
            val current = playback.currentTrack.value ?: return
            val byId = all.associateBy { it.id }
            val newQueue = generated.entries.mapNotNull { byId[it.trackId] }
            if (newQueue.isNotEmpty()) playback.replaceQueueAfterCurrent(newQueue, current.id)
        }
    }

    /** Adds more songs to the mix. Returns the added songs if the mix changed. */
    private fun extendForQueue(): List<Track> {
        val current = mix.value ?: return emptyList()
        val all = tracks.value
        if (all.isEmpty()) return emptyList()
        val extended = runCatching {
            SmartPlaylistEngine.extend(
                current = current,
                tracks = all,
                features = effectiveFeatures(),
                events = repo.eventsSnapshot(),
                likes = repo.likesSnapshot(),
                nowMs = System.currentTimeMillis(),
                excludeIds = repo.dislikesInMood(currentMoodForDislikes()),
                dislikes = repo.dislikesSnapshot(),
                tagOverrides = repo.trackTags.value,
                moodResetAtMs = repo.settings.value.moodResetAtMs
            )
        }.getOrNull() ?: return emptyList()
        val newEntries = extended.entries.drop(current.entries.size)
        if (newEntries.isEmpty()) return emptyList()
        repo.saveMix(extended)
        repo.saveMixLibraryIds(all.map { it.id }.toSet())
        mix.value = extended
        val byId = all.associateBy { it.id }
        return newEntries.mapNotNull { byId[it.trackId] }
    }

    fun extendMix() {
        extendForQueue()
    }

    fun mixTracks(): List<Track> {
        val byId = tracks.value.associateBy { it.id }
        return mix.value?.entries?.mapNotNull { byId[it.trackId] } ?: emptyList()
    }

    fun playMixFrom(trackId: Long) {
        val list = mixTracks()
        val index = list.indexOfFirst { it.id == trackId }.coerceAtLeast(0)
        if (list.isNotEmpty()) {
            smartQueueState.value = true
            playback.playTracks(list, index)
        }
    }

    /**
     * Starts a smart mix anchored on the song that is playing right now.
     * The current song keeps playing without a restart; only the songs after
     * it are replaced with the new mix, whose first song is the current one.
     * Works from a normal queue too: the queue turns into the smart mix.
     * Returns false when nothing is playing.
     */
    fun startSmartMixFromCurrent(): Boolean {
        val current = currentTrack.value ?: return false
        if (tracks.value.isEmpty()) return false
        smartQueueState.value = true
        regenerateMix(updateLiveQueue = true, keepSeed = false, seedTrack = current)
        return true
    }

    /** Starts a fresh unseeded Daily Mix (no song anchor) from the top. */
    fun playDailyMix() {
        regenerateMix(keepSeed = false)
        val list = mixTracks()
        if (list.isNotEmpty()) {
            smartQueueState.value = true
            playback.playTracks(list, 0)
        }
    }

    fun playFromList(list: List<Track>, trackId: Long) {
        val index = list.indexOfFirst { it.id == trackId }.coerceAtLeast(0)
        if (list.isNotEmpty()) {
            smartQueueState.value = false
            playback.playTracks(list, index)
        }
    }

    /**
     * Plays a song from the "More like this" page.
     * In the smart mix the playlist is rebuilt around the picked song; in a normal
     * queue it plays songs that sound like the current one.
     */
    fun playSimilar(seedId: Long, similarId: Long) {
        val byId = tracks.value.associateBy { it.id }
        val seed = byId[seedId] ?: return
        val chosen = byId[similarId] ?: return
        if (smartQueueState.value) {
            regenerateMix(updateLiveQueue = false, keepSeed = false, seedTrack = chosen)
            playMixFrom(chosen.id)
            return
        }
        val similar = SmartPlaylistEngine.similarTracks(
            seedTrack = seed,
            tracks = tracks.value,
            features = effectiveFeatures(),
            limit = 8,
            dislikes = repo.dislikesSnapshot(),
            tagOverrides = repo.trackTags.value
        )
        val list = listOf(seed) + similar.mapNotNull { byId[it.trackId] }
        val index = list.indexOfFirst { it.id == similarId }.coerceAtLeast(0)
        smartQueueState.value = false
        playback.playTracks(list, index)
    }

    fun similarFor(track: Track): List<Pair<Track, String>> {
        val byId = tracks.value.associateBy { it.id }
        return SmartPlaylistEngine.similarTracks(
            seedTrack = track,
            tracks = tracks.value,
            features = effectiveFeatures(),
            limit = 5,
            dislikes = repo.dislikesSnapshot(),
            tagOverrides = repo.trackTags.value
        )
            .mapNotNull { s -> byId[s.trackId]?.let { it to s.reason } }
    }

    /** True when the current queue is the smart Daily Mix. */
    fun isSmartQueue(): Boolean = smartQueueState.value

    /** Label for the queue: smart mix, a folder, or the whole library. */
    fun queueLabel(): String {
        if (isSmartQueue()) return "Daily Mix (smart)"
        val q = playback.queue.value
        if (q.isEmpty()) return "Your playlist"
        val firstFolder = q.firstOrNull()?.folder?.takeIf { it.isNotBlank() }
        val sameFolder = firstFolder != null && q.all { it.folder == firstFolder }
        return if (sameFolder) "Folder: $firstFolder" else "Your playlist"
    }

    fun playQueueAt(index: Int) {
        // The queue page shows the real play order; resolve the row to its media item.
        playback.playQueuePosition(index)
    }

    /** The mood a dislike belongs to: the smart mix mood, or the playing song's mood. */
    fun dislikeContextMood(): Mood {
        if (smartQueueState.value) {
            mix.value?.moodContext
                ?.let { name -> runCatching { Mood.valueOf(name) }.getOrNull() }
                ?.let { return it }
        }
        return playback.currentTrack.value?.let { moodOf(it) } ?: Mood.BALANCED
    }

    fun isDislikedInContext(trackId: Long): Boolean {
        val dislike = dislikes.value[trackId] ?: return false
        return dislike.matches(dislikeContextMood().group)
    }

    fun toggleDislike(trackId: Long) {
        repo.toggleDislike(trackId, dislikeContextMood().name, System.currentTimeMillis())
        // Live smart playlist: rebuild the whole mix right away and swap the coming songs.
        regenerateMix(updateLiveQueue = true)
    }

    /**
     * One heart tap = one more like. The button shows the stored count, and it
     * never toggles off. The engine still sees one active like per song.
     */
    fun addLike(trackId: Long) {
        repo.addLike(trackId, System.currentTimeMillis())
        refreshLikes()
        // Do not keep a stale song anchor: a like must reshape the whole mix right away.
        regenerateMix(updateLiveQueue = true, keepSeed = false)
    }

    /**
     * Clears only the mood layer. Likes, tags, genres, favorite artists and
     * long-term taste stay. The mood starts neutral and forms again from
     * listening after this moment. The playing song is not stopped; the queue
     * after it is replaced right away.
     */
    fun resetMood() {
        repo.updateSettings(repo.settings.value.copy(moodResetAtMs = System.currentTimeMillis()))
        _moodResetSignal.value = _moodResetSignal.value + 1
        regenerateMix(updateLiveQueue = true)
    }

    fun setMoodOverride(trackId: Long, mood: Mood?) {
        repo.setMoodOverride(trackId, mood?.name)
        features.value = repo.featuresSnapshot()
        regenerateMix(updateLiveQueue = true, keepSeed = false)
    }

    /** Replaces the custom tags of a song; tags are separated by commas or semicolons. */
    fun setTrackTags(trackId: Long, rawTags: String) {
        repo.setTrackTags(trackId, Track.normalizeTags(rawTags))
        if (currentTrack.value?.id == trackId) features.value = repo.featuresSnapshot()
        regenerateMix(updateLiveQueue = true, keepSeed = false)
    }

    /** All tags of a song: genre tags, the mood label and custom tags (for example Balanced, Rap). */
    fun tagsOf(track: Track): List<String> {
        val custom = trackTags.value[track.id].orEmpty()
        return (track.genreKeys + moodOf(track).label + custom).distinct()
    }

    /**
     * Saves the display override for one song and shows it everywhere right
     * away: library, queue, player, mini player, notification and smart mix.
     * The audio file and its tags are never rewritten.
     */
    fun saveTrackEdit(trackId: Long, title: String, artist: String, coverPath: String, tags: List<String>) {
        repo.setTrackEdit(trackId, title, artist, coverPath, tags)
        val updated = presentTracks(rawTracks).firstOrNull { it.id == trackId }
        if (updated != null) {
            rawTracks = rawTracks.map { if (it.id == trackId) updated else it }
            applyFolderFilter()
            playback.updateTrack(updated)
        }
        regenerateMix(updateLiveQueue = true, keepSeed = false)
    }

    /**
     * Batch edit for many songs at once: set one artist name for all of them
     * and/or add one tag to all of them. Blank fields change nothing. The new
     * values show in the library, queue, player and mini player right away,
     * and the smart mix is rebuilt.
     */
    fun saveBatchEdit(ids: Set<Long>, artistText: String, tagText: String) {
        if (ids.isEmpty()) return
        val artist = artistText.trim().takeIf { it.isNotBlank() }
        val tag = Track.normalizeTags(tagText).firstOrNull()
        if (artist == null && tag == null) return
        val selected = rawTracks.filter { it.id in ids }
        if (selected.isEmpty()) return
        repo.applyBatchEdit(selected, artist, tag)
        rawTracks = presentTracks(rawTracks)
        applyFolderFilter()
        for (updated in rawTracks) {
            if (updated.id in ids) playback.updateTrack(updated)
        }
        regenerateMix(updateLiveQueue = true, keepSeed = false)
    }

    /**
     * Removes songs from the app library. The audio files stay on the phone and
     * the mix is rebuilt without them. If a deleted song was playing, playback
     * moves to the next song in the queue.
     */
    fun deleteSongs(ids: Set<Long>) {
        if (ids.isEmpty()) return
        val removed = rawTracks.filter { it.id in ids }
        if (removed.isEmpty()) return
        repo.deleteTracks(removed)
        rawTracks = rawTracks.filterNot { it.id in ids }
        applyFolderFilter()
        playback.removeTracks(ids)
        regenerateMix(updateLiveQueue = isSmartQueue())
    }

    fun setLyric(trackId: Long, text: String) {
        repo.setLyric(trackId, text)
    }

    /**
     * Saves the text shown in the lyrics editors. Manual lyrics stay manual;
     * an extracted/fetched doc (lyrics_docs_v1) is edited in place when no
     * manual text exists, so the saved text never silently replaces manual work.
     */
    fun saveLyrics(trackId: Long, text: String) {
        val manual = repo.lyricOf(trackId)
        val doc = repo.lyricDocOf(trackId)
        if (!manual.isNullOrBlank() || doc == null) {
            repo.setLyric(trackId, text)
            return
        }
        val updated = editedLyricsDoc(doc, text, System.currentTimeMillis())
        if (updated == null) repo.clearLyricDoc(trackId) else repo.setLyricDoc(trackId, updated)
    }

    fun clearLyrics(trackId: Long) {
        repo.setLyric(trackId, "")
        repo.clearLyricDoc(trackId)
    }

    /** Reads lyrics from audio tags and a sibling .lrc once per song, when no lyrics are saved. */
    fun loadLocalLyrics(track: Track) {
        if (!lyrics.value[track.id].isNullOrBlank() || lyricDocs.value[track.id] != null) return
        synchronized(localLyricAttempted) {
            if (!localLyricAttempted.add(track.id)) return
        }
        viewModelScope.launch {
            val doc = withContext(Dispatchers.IO) {
                runCatching { LyricsTagReader.readLocal(getApplication(), track) }.getOrNull()
            }
            if (doc != null && repo.lyricDocOf(track.id) == null && lyrics.value[track.id].isNullOrBlank()) {
                repo.setLyricDoc(track.id, doc)
            }
        }
    }

    /** Online LRCLIB lookup. Only runs on an explicit user tap. */
    fun searchOnlineLyrics(track: Track) {
        if (_lyricActionStatus.value.busy) return
        _lyricActionStatus.value = LyricActionStatus(true, "Searching LRCLIB…")
        viewModelScope.launch {
            val result = withContext(Dispatchers.IO) {
                runCatching { moodApp.lrcLibClient.lookup(track) }
                    .getOrElse { com.moodwave.player.audio.lyrics.LrcLibResult(message = "Could not reach LRCLIB") }
            }
            val doc = result.doc
            if (doc != null) {
                repo.setLyricDoc(track.id, doc)
                _lyricActionStatus.value = LyricActionStatus(false, result.message.ifBlank { "Lyrics saved" })
            } else {
                _lyricActionStatus.value = LyricActionStatus(false, result.message.ifBlank { "No lyrics found on LRCLIB" })
            }
        }
    }

    fun clearLyricActionMessage() {
        _lyricActionStatus.value = LyricActionStatus()
    }

    fun downloadWhisperModel() {
        if (!FeatureFlags.LYRICS_EXTRACTION) return
        moodApp.whisperModelStore.download()
    }

    fun cancelWhisperModelDownload() {
        if (!FeatureFlags.LYRICS_EXTRACTION) return
        moodApp.whisperModelStore.cancelDownload()
    }

    fun extractLyricsForCurrent() {
        if (!FeatureFlags.LYRICS_EXTRACTION) return
        val track = currentTrack.value ?: return
        moodApp.lyricsExtractor.extract(track)
    }

    fun cancelLyricsExtraction() {
        if (!FeatureFlags.LYRICS_EXTRACTION) return
        moodApp.lyricsExtractor.cancel()
    }

    fun moodOf(track: Track): Mood {
        val overrides = moodOverrides.value
        val forced = overrides[track.id]?.let { runCatching { Mood.valueOf(it) }.getOrNull() }
        if (forced != null) return forced
        return features.value[track.id]?.mood ?: HeuristicFeatures.fromTrack(track).mood
    }

    /** Temporary 7-day like. This is a smart-mix signal only, not a library action. */
    fun toggleLike(trackId: Long) {
        if (!isSmartQueue()) return
        repo.toggleLike(trackId, System.currentTimeMillis(), temporary = true)
        refreshLikes()
        regenerateMix(updateLiveQueue = true, keepSeed = false)
    }

    /**
     * One signal button for the smart mix: none -> like -> dislike -> none.
     * A like and a dislike are never active at the same time.
     */
    fun toggleSignal(trackId: Long) {
        if (!isSmartQueue()) return
        val now = System.currentTimeMillis()
        val tempLike = likedDetails.value[trackId]?.isLoved == false
        val dislikedNow = isDislikedInContext(trackId)
        val existingDislike = dislikes.value[trackId]
        when {
            dislikedNow -> repo.toggleDislike(trackId, existingDislike?.mood ?: dislikeContextMood().name, now)
            tempLike -> {
                repo.toggleLike(trackId, now, temporary = true)
                repo.toggleDislike(trackId, dislikeContextMood().name, now)
            }
            else -> {
                if (existingDislike != null) repo.toggleDislike(trackId, existingDislike.mood, now)
                repo.toggleLike(trackId, now, temporary = true)
            }
        }
        refreshLikes()
        regenerateMix(updateLiveQueue = true, keepSeed = false)
    }

    private fun currentMoodForDislikes(): Mood {
        mix.value?.moodContext
            ?.let { name -> runCatching { Mood.valueOf(name) }.getOrNull() }
            ?.let { return it }
        return dislikeContextMood()
    }

    private fun refreshLikes() {
        val now = System.currentTimeMillis()
        val active = repo.likesSnapshot().filter { it.isActive(now) }
        likedIds.value = active.map { it.trackId }.toSet()
        lovedIds.value = active.filter { it.isLoved }.map { it.trackId }.toSet()
        likedDetails.value = active.associateBy { it.trackId }
        likeCounts.value = repo.likeCountsSnapshot()
    }

    fun updateSettings(transform: (PlaybackSettings) -> PlaybackSettings) {
        val next = transform(repo.settings.value)
        val safe = if (FeatureFlags.VOCAL_SEPARATION) {
            next
        } else {
            next.copy(vocalSeparationEnabled = false, vocalGain = 1f, musicGain = 1f)
        }
        repo.updateSettings(safe)
        if (FeatureFlags.LYRICS_EXTRACTION) {
            moodApp.whisperModelStore.selectModel(whisperModelByKey(safe.whisperModel))
        }
    }

    fun downloadVocalModel() {
        if (!FeatureFlags.VOCAL_SEPARATION) return
        moodApp.vocalModelStore.download()
    }

    fun cancelVocalModelDownload() {
        if (!FeatureFlags.VOCAL_SEPARATION) return
        moodApp.vocalModelStore.cancelDownload()
    }

    /** Text search plus mood search ("sad", "happy", "غمگین", ...). */
    fun search(query: String, mood: Mood?): List<Track> {
        val q = query.trim().lowercase()
        val keywordMoods = moodKeywords(q)
        val moodSet: Set<Mood>? = when {
            mood != null -> setOf(mood)
            keywordMoods != null -> keywordMoods
            else -> null
        }
        val text = if (mood == null && keywordMoods != null) "" else q
        if (text.isEmpty() && moodSet == null) return emptyList()
        val perMoodLimit = 300
        if (moodSet != null && text.isEmpty() && keywordMoods != null) {
            // Pure mood search: rank by how strongly the song fits the requested feeling.
            return tracks.value
                .sortedByDescending { track ->
                    val f = features.value[track.id] ?: HeuristicFeatures.fromTrack(track)
                    moodFitScore(f, moodSet)
                }
                .take(perMoodLimit)
        }
        val fmap = features.value
        return tracks.value.filter { t ->
            val matchesMood = moodSet == null ||
                (fmap[t.id] ?: HeuristicFeatures.fromTrack(t)).mood in moodSet
            val matchesText = text.isEmpty() ||
                t.title.lowercase().contains(text) ||
                t.artist.lowercase().contains(text) ||
                t.album.lowercase().contains(text) ||
                t.genre.lowercase().contains(text) ||
                tagsOf(t).any { tag -> tag.lowercase().contains(text) }
            matchesMood && matchesText
        }.take(perMoodLimit)
    }

    private fun moodFitScore(f: AudioFeatures, moods: Set<Mood>): Float {
        val v = f.valence
        val e = f.energy
        return when {
            Mood.SAD in moods -> (1f - v) * 0.65f + (1f - e) * 0.35f
            Mood.MELANCHOLIC in moods -> (1f - v) * 0.80f + (1f - kotlin.math.abs(e - 0.45f)) * 0.20f
            Mood.CALM in moods -> (1f - e) * 0.75f + (1f - kotlin.math.abs(v - 0.5f)) * 0.25f
            Mood.UPLIFTING in moods -> v * 0.65f + e * 0.35f
            Mood.ENERGETIC in moods -> e * 0.75f + v * 0.25f
            else -> 1f - kotlin.math.abs(v - 0.5f) - kotlin.math.abs(e - 0.5f)
        }
    }

    private fun moodKeywords(q: String): Set<Mood>? {
        if (q.isBlank()) return null
        val happy = listOf("happy", "شاد", "خوشحال", "شادی", "جشن", "upbeat", "uplifting", "cheerful")
        val energetic = listOf("energetic", "energy", "پرانرژی", "انرژی", "ورزشی", "workout", "party", "رقص", "ریمیکس")
        val calm = listOf("calm", "آرام", "آرامش", "ریلکس", "relax", "sleep", "خواب", "مدیتیشن", "لالایی")
        val melancholic = listOf("melancholic", "ملانکولیک", "دلتنگ", "دلتنگی")
        val balanced = listOf("balanced", "متعادل")
        val sad = listOf("sad", "غمگین", "غم", "ناراحت", "گریه", "اشک", "غم انگیز", "غم‌انگیز")
        return when {
            happy.any { q.contains(it) } -> setOf(Mood.UPLIFTING, Mood.ENERGETIC)
            energetic.any { q.contains(it) } -> setOf(Mood.ENERGETIC)
            calm.any { q.contains(it) } -> setOf(Mood.CALM)
            melancholic.any { q.contains(it) } -> setOf(Mood.MELANCHOLIC, Mood.SAD)
            balanced.any { q.contains(it) } -> setOf(Mood.BALANCED)
            sad.any { q.contains(it) } -> setOf(Mood.SAD, Mood.MELANCHOLIC)
            else -> null
        }
    }

    private fun today(): String = LocalDate.now().toString()
}
