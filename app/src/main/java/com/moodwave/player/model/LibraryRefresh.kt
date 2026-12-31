package com.moodwave.player.model

/**
 * Guards a library scan so two scans never run at the same time. While a scan
 * is running, a second refresh request is ignored and the running scan keeps
 * the refresh indicator on.
 */
class RefreshGate {
    private var running = false

    val isRunning: Boolean get() = running

    /** Returns true only when no scan is running. The caller must call [finish]. */
    @Synchronized
    fun tryStart(): Boolean {
        if (running) return false
        running = true
        return true
    }

    @Synchronized
    fun finish() {
        running = false
    }
}

/**
 * Songs the app shows after a scan: scanned songs minus deleted ones, with the
 * saved edits (title, artist, cover) applied. [coverExists] tells whether a
 * saved cover file is still on disk.
 */
fun buildLibraryTracks(
    scanned: List<Track>,
    deleted: Collection<DeletedSong>,
    edits: Map<Long, TrackEdit>,
    coverExists: (String) -> Boolean = { false }
): List<Track> {
    val visible = filterDeleted(scanned, deleted)
    if (visible.none { edits.containsKey(it.id) }) return visible
    return visible.map { track ->
        val rawEdit = edits[track.id] ?: return@map track
        // Old saved edits may still hold site junk; clean them on the way out too.
        val edit = rawEdit.copy(
            title = TrackNameCleaner.clean(rawEdit.title),
            artist = TrackNameCleaner.clean(rawEdit.artist)
        )
        val artUri = if (edit.coverPath.isNotBlank() && coverExists(edit.coverPath)) {
            "file://${edit.coverPath}"
        } else ""
        track.withEdit(edit, artUri)
    }
}

/** True when a song needs one pass of the sound model: new, unfinished, or an older model. */
fun needsAudioAnalysis(existing: AudioFeatures?, modelVersion: Int): Boolean =
    existing == null || !existing.analyzed || existing.modelVersion < modelVersion

/** Songs with no saved features yet; they get quick metadata features right away. */
fun missingFeatureTracks(tracks: List<Track>, features: Map<Long, AudioFeatures>): List<Track> =
    tracks.filter { it.id !in features }

/** Songs that need the sound analysis pass. Songs already analyzed keep their result. */
fun tracksToAnalyze(
    tracks: List<Track>,
    features: Map<Long, AudioFeatures>,
    modelVersion: Int
): List<Track> = tracks.filter { needsAudioAnalysis(features[it.id], modelVersion) }

/** Everything one library refresh has to do, computed from the new scan. */
data class RefreshPlan(
    /** Songs to show in the library. */
    val visibleTracks: List<Track>,
    /** Songs with no saved features yet. */
    val missingFeatures: List<Track>,
    /** Songs that need the sound analysis pass. */
    val toAnalyze: List<Track>
)

/**
 * Plans a refresh without touching saved user data. Likes, tags, edits and the
 * sound results of songs that still exist stay as they are; only new songs get
 * features and analysis. Songs whose files are gone leave the list.
 */
fun planLibraryRefresh(
    scanned: List<Track>,
    deleted: Collection<DeletedSong>,
    edits: Map<Long, TrackEdit>,
    features: Map<Long, AudioFeatures>,
    modelVersion: Int,
    coverExists: (String) -> Boolean = { false }
): RefreshPlan {
    val visible = buildLibraryTracks(scanned, deleted, edits, coverExists)
    return RefreshPlan(
        visibleTracks = visible,
        missingFeatures = missingFeatureTracks(visible, features),
        toAnalyze = tracksToAnalyze(visible, features, modelVersion)
    )
}
