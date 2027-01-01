package com.moodwave.player.data

import android.content.Context
import android.content.SharedPreferences
import com.moodwave.player.model.AudioFeatures
import com.moodwave.player.model.DailyMix
import com.moodwave.player.model.EventKind
import com.moodwave.player.model.Mood
import com.moodwave.player.model.MoodChip
import com.moodwave.player.model.MoodDislike
import com.moodwave.player.model.PlayEvent
import com.moodwave.player.model.DeletedSong
import com.moodwave.player.model.LyricLine
import com.moodwave.player.model.LyricsDoc
import com.moodwave.player.model.PlaybackSettings
import com.moodwave.player.model.clampVocalGain
import com.moodwave.player.model.playModeFromName
import com.moodwave.player.model.whisperLanguageByCode
import com.moodwave.player.model.whisperModelByKey
import com.moodwave.player.model.PlaylistEntry
import com.moodwave.player.model.TemporaryLike
import com.moodwave.player.model.Track
import com.moodwave.player.model.TrackEdit
import com.moodwave.player.model.TrackNameCleaner
import com.moodwave.player.model.sanitizeMixEntries
import com.moodwave.player.model.sanitized
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import org.json.JSONArray
import org.json.JSONObject
import org.json.JSONTokener
import java.io.File
import java.util.concurrent.Executors

/**
 * Local, offline storage for listening signals, audio features, the daily mix
 * and playback settings.
 *
 * Every piece of data is stored as its own JSON file under files/store. Writes
 * are crash-safe (temp file, then rename) and run on a background thread.
 * A corrupt or half-written file is discarded on load and rebuilt, so a bad
 * file can never lock the app out. Old data from the earlier SharedPreferences
 * store is moved over on first read.
 */
class AppRepository(context: Context) {
    private val appContext = context.applicationContext
    private val store = SafeFileStore(
        dir = File(appContext.filesDir, STORE_DIR),
        legacy = ::legacyValue,
        validate = ::looksLikeJson
    )

    /** One background thread writes files, so the UI thread never waits on disk. */
    private val writerLock = Any()
    private val pendingWrites = LinkedHashMap<String, String>()
    private var writerScheduled = false
    private val writer = Executors.newSingleThreadExecutor { r ->
        Thread(r, WRITER_THREAD).apply { isDaemon = true }
    }

    private val lock = Any()
    private val events = ArrayList<PlayEvent>()
    private val likes = LinkedHashMap<Long, TemporaryLike>()
    private val features = HashMap<Long, AudioFeatures>()
    private val dislikeMap = LinkedHashMap<Long, MoodDislike>()
    private val disabledFolderSet = LinkedHashSet<String>()
    private val lyricMap = HashMap<Long, String>()
    private val lyricDocMap = HashMap<Long, LyricsDoc>()
    private val moodOverrideMap = HashMap<Long, String>()
    private val tagMap = HashMap<Long, List<String>>()
    /** Display overrides: edited title, artist, cover and tags per song. */
    private val editMap = HashMap<Long, TrackEdit>()
    /** Songs removed from the app library. Files stay on the phone. */
    private val deletedMap = HashMap<Long, DeletedSong>()
    private var savedMix: DailyMix? = null
    /** Library track ids the saved mix was built for; a library change rebuilds the mix. */
    private var mixLibraryIds: Set<Long>? = null

    private val _dislikes = MutableStateFlow<Map<Long, MoodDislike>>(emptyMap())
    val dislikes: StateFlow<Map<Long, MoodDislike>> = _dislikes

    private val _disabledFolders = MutableStateFlow<Set<String>>(emptySet())
    val disabledFolders: StateFlow<Set<String>> = _disabledFolders

    private val _lyrics = MutableStateFlow<Map<Long, String>>(emptyMap())
    val lyrics: StateFlow<Map<Long, String>> = _lyrics

    private val _lyricDocs = MutableStateFlow<Map<Long, LyricsDoc>>(emptyMap())
    val lyricDocs: StateFlow<Map<Long, LyricsDoc>> = _lyricDocs

    private val _moodOverrides = MutableStateFlow<Map<Long, String>>(emptyMap())
    val moodOverrides: StateFlow<Map<Long, String>> = _moodOverrides

    /** Custom tags of each song (for example Rap, Pop), on top of its genre tags and mood. */
    private val _trackTags = MutableStateFlow<Map<Long, List<String>>>(emptyMap())
    val trackTags: StateFlow<Map<Long, List<String>>> = _trackTags

    /** Display overrides (title, artist, cover, tags) per song. */
    private val _trackEdits = MutableStateFlow<Map<Long, TrackEdit>>(emptyMap())
    val trackEdits: StateFlow<Map<Long, TrackEdit>> = _trackEdits

    /** Songs the user removed from the app library. */
    private val _deletedSongs = MutableStateFlow<Map<Long, DeletedSong>>(emptyMap())
    val deletedSongs: StateFlow<Map<Long, DeletedSong>> = _deletedSongs

    private val _settings = MutableStateFlow(PlaybackSettings())
    val settings: StateFlow<PlaybackSettings> = _settings

    /** Bumps on every new play event or like change. */
    private val _signalVersion = MutableStateFlow(0)
    val signalVersion: StateFlow<Int> = _signalVersion

    /** Bumps when new audio features are stored. */
    private val _featureVersion = MutableStateFlow(0)
    val featureVersion: StateFlow<Int> = _featureVersion

    init {
        runCatching { load() }
    }

    // ---------------------------------------------------------------- events

    fun eventsSnapshot(): List<PlayEvent> = synchronized(lock) { events.toList() }

    fun addEvent(event: PlayEvent) {
        synchronized(lock) {
            events.add(event)
            if (events.size > MAX_EVENTS) {
                events.subList(0, events.size - MAX_EVENTS).clear()
            }
            persistEvents()
        }
        _signalVersion.value = _signalVersion.value + 1
    }

    // ----------------------------------------------------------------- likes

    fun likesSnapshot(): List<TemporaryLike> = synchronized(lock) { likes.values.toList() }

    fun activeLikeIds(nowMs: Long): Set<Long> = synchronized(lock) {
        likes.values.filter { it.isActive(nowMs) }.map { it.trackId }.toSet()
    }

    fun activeLike(trackId: Long, nowMs: Long): TemporaryLike? = synchronized(lock) {
        likes[trackId]?.takeIf { it.isActive(nowMs) }
    }

    /**
     * Returns the active like after the toggle, or null if the like was removed.
     * In the smart mix a like is temporary (7 days). In a normal playlist it stays.
     */
    fun toggleLike(trackId: Long, nowMs: Long, temporary: Boolean = true): TemporaryLike? {
        val result: TemporaryLike? = synchronized(lock) {
            val existing = likes[trackId]
            if (existing != null && existing.isActive(nowMs)) {
                likes.remove(trackId)
                persistLikes()
                null
            } else {
                val created = TemporaryLike(
                    trackId = trackId,
                    createdAtMs = nowMs,
                    expiresAtMs = if (temporary) nowMs + TEMP_LIKE_MS else Long.MAX_VALUE
                )
                likes[trackId] = created
                persistLikes()
                created
            }
        }
        _signalVersion.value = _signalVersion.value + 1
        return result
    }

    /**
     * One heart tap: records one more like for the song and returns the new
     * count. The heart never toggles off. The engine still sees one active
     * like per song, exactly like before; only the stored count grows.
     */
    fun addLike(trackId: Long, nowMs: Long): Int {
        val count: Int = synchronized(lock) {
            val existing = likes[trackId]
            val updated = if (existing != null && existing.isActive(nowMs)) {
                existing.withTap()
            } else {
                TemporaryLike(trackId, nowMs, Long.MAX_VALUE)
            }
            likes[trackId] = updated
            persistLikes()
            updated.count
        }
        _signalVersion.value = _signalVersion.value + 1
        return count
    }

    /** Stored heart-tap count per song. Old likes without a count are 1. */
    fun likeCountsSnapshot(): Map<Long, Int> = synchronized(lock) {
        likes.mapValues { (_, like) -> like.count }
    }

    // -------------------------------------------------------------- dislikes

    fun dislikesSnapshot(): List<MoodDislike> = synchronized(lock) { dislikeMap.values.toList() }

    fun dislikesInMood(mood: Mood): Set<Long> = synchronized(lock) {
        dislikeMap.values
            .filter { it.matches(mood.group) }
            .map { it.trackId }
            .toSet()
    }

    /**
     * Toggles a dislike in the context of [mood]. The same song can be disliked
     * in one mood and still be liked in another mood later.
     * Returns true when the song is now disliked in this mood.
     */
    fun toggleDislike(trackId: Long, mood: String, nowMs: Long = System.currentTimeMillis()): Boolean {
        val disliked: Boolean = synchronized(lock) {
            val existing = dislikeMap[trackId]
            val result = if (existing != null && existing.mood == mood) {
                dislikeMap.remove(trackId)
                false
            } else {
                dislikeMap[trackId] = MoodDislike(trackId, mood, nowMs)
                true
            }
            persistDislikes()
            result
        }
        _dislikes.value = synchronized(lock) { HashMap(dislikeMap) }
        _signalVersion.value = _signalVersion.value + 1
        return disliked
    }

    fun setDislike(trackId: Long, mood: String, value: Boolean, nowMs: Long = System.currentTimeMillis()) {
        synchronized(lock) {
            if (value) {
                dislikeMap[trackId] = MoodDislike(trackId, mood, nowMs)
            } else {
                dislikeMap.remove(trackId)
            }
            persistDislikes()
        }
        _dislikes.value = synchronized(lock) { HashMap(dislikeMap) }
        _signalVersion.value = _signalVersion.value + 1
    }

    // ----------------------------------------------------------- folders

    fun setFolderEnabled(folder: String, enabled: Boolean) {
        synchronized(lock) {
            if (enabled) disabledFolderSet.remove(folder) else disabledFolderSet.add(folder)
            persistSets()
        }
        _disabledFolders.value = synchronized(lock) { disabledFolderSet.toSet() }
    }

    // -------------------------------------------------------------- lyrics

    fun lyricOf(trackId: Long): String? = synchronized(lock) { lyricMap[trackId] }

    fun setLyric(trackId: Long, text: String) {
        synchronized(lock) {
            if (text.isBlank()) lyricMap.remove(trackId) else lyricMap[trackId] = text.trim()
            persistLyrics()
        }
        _lyrics.value = synchronized(lock) { HashMap(lyricMap) }
    }

    /** Saved extracted/fetched lyrics for one song. Manual lyrics stay separate in [lyricMap]. */
    fun lyricDocOf(trackId: Long): LyricsDoc? = synchronized(lock) { lyricDocMap[trackId] }

    fun setLyricDoc(trackId: Long, doc: LyricsDoc) {
        synchronized(lock) {
            if (doc.isEmpty) lyricDocMap.remove(trackId) else lyricDocMap[trackId] = doc
            persistLyricDocs()
        }
        _lyricDocs.value = synchronized(lock) { HashMap(lyricDocMap) }
    }

    fun clearLyricDoc(trackId: Long) {
        synchronized(lock) {
            lyricDocMap.remove(trackId)
            persistLyricDocs()
        }
        _lyricDocs.value = synchronized(lock) { HashMap(lyricDocMap) }
    }

    // ------------------------------------------------------- mood overrides

    fun setMoodOverride(trackId: Long, moodName: String?) {
        synchronized(lock) {
            if (moodName == null) moodOverrideMap.remove(trackId) else moodOverrideMap[trackId] = moodName
            persistOverrides()
        }
        _moodOverrides.value = synchronized(lock) { HashMap(moodOverrideMap) }
        _signalVersion.value = _signalVersion.value + 1
    }

    // ----------------------------------------------------------- song tags

    fun setTrackTags(trackId: Long, tags: List<String>) {
        val clean = Track.normalizeTags(tags.joinToString(","))
        synchronized(lock) {
            if (clean.isEmpty()) tagMap.remove(trackId) else tagMap[trackId] = clean
            // Keep the edit table in sync so tags live in one place.
            editMap[trackId]?.let { editMap[trackId] = it.copy(tags = clean) }
            persistTags()
            persistEdits()
        }
        _trackTags.value = synchronized(lock) { HashMap(tagMap) }
        _trackEdits.value = synchronized(lock) { HashMap(editMap) }
        _signalVersion.value = _signalVersion.value + 1
    }

    // ------------------------------------------------------- song edits

    fun trackEditOf(trackId: Long): TrackEdit? = synchronized(lock) { editMap[trackId] }

    fun trackEditsSnapshot(): Map<Long, TrackEdit> = synchronized(lock) { HashMap(editMap) }

    /**
     * Saves the display override for one song. Tags are normalized like manual
     * tags everywhere else, so the smart mix uses them the same way.
     */
    fun setTrackEdit(trackId: Long, title: String, artist: String, coverPath: String, tags: List<String>) {
        val cleanTags = Track.normalizeTags(tags.joinToString(","))
        synchronized(lock) {
            editMap[trackId] = TrackEdit(
                trackId = trackId,
                // Clean site junk and edge signs from edited names too.
                title = TrackNameCleaner.clean(title),
                artist = TrackNameCleaner.clean(artist),
                coverPath = coverPath.trim(),
                tags = cleanTags
            )
            if (cleanTags.isEmpty()) tagMap.remove(trackId) else tagMap[trackId] = cleanTags
            persistEdits()
            persistTags()
        }
        _trackEdits.value = synchronized(lock) { HashMap(editMap) }
        _trackTags.value = synchronized(lock) { HashMap(tagMap) }
        _signalVersion.value = _signalVersion.value + 1
    }

    /**
     * Batch edit for many songs in the same override table as single edits.
     * Only filled fields change; songs with an old override keep their other
     * values (title, cover, old tags). A null or blank field changes nothing.
     */
    fun applyBatchEdit(tracks: List<Track>, artist: String?, tag: String?) {
        if (tracks.isEmpty()) return
        if (artist.isNullOrBlank() && tag.isNullOrBlank()) return
        synchronized(lock) {
            for (track in tracks) {
                val base = editMap[track.id]
                    ?: TrackEdit(
                        trackId = track.id,
                        title = track.title,
                        artist = track.artist,
                        tags = tagMap[track.id].orEmpty()
                    )
                val merged = base.mergedBatch(artist?.let { TrackNameCleaner.clean(it) }, tag)
                editMap[track.id] = merged
                if (merged.tags.isEmpty()) tagMap.remove(track.id) else tagMap[track.id] = merged.tags
            }
            persistEdits()
            persistTags()
        }
        _trackEdits.value = synchronized(lock) { HashMap(editMap) }
        _trackTags.value = synchronized(lock) { HashMap(tagMap) }
        _signalVersion.value = _signalVersion.value + 1
    }

    // ----------------------------------------------------- deleted songs

    fun deletedSnapshot(): List<DeletedSong> = synchronized(lock) { deletedMap.values.toList() }

    fun isDeleted(track: Track): Boolean = synchronized(lock) {
        deletedMap.values.any { it.matches(track) }
    }

    /**
     * Removes songs from the app library only. The audio file is never touched.
     * The deleted list survives restarts, so the next scan will not add them back.
     */
    fun deleteTracks(tracks: List<Track>) {
        if (tracks.isEmpty()) return
        synchronized(lock) {
            for (track in tracks) {
                deletedMap[track.id] = DeletedSong(
                    trackId = track.id,
                    path = track.filePath,
                    size = track.fileSize,
                    modifiedSec = track.dateModifiedSec
                )
            }
            persistDeleted()
        }
        _deletedSongs.value = synchronized(lock) { HashMap(deletedMap) }
        _signalVersion.value = _signalVersion.value + 1
    }

    // -------------------------------------------------------------- features

    fun featuresSnapshot(): Map<Long, AudioFeatures> = synchronized(lock) { HashMap(features) }

    fun featureOf(trackId: Long): AudioFeatures? = synchronized(lock) { features[trackId] }

    fun hasFeature(trackId: Long): Boolean = synchronized(lock) { features.containsKey(trackId) }

    fun putFeature(trackId: Long, value: AudioFeatures, persist: Boolean = false) {
        synchronized(lock) {
            features[trackId] = value.sanitized()
            if (persist) persistFeatures()
        }
        _featureVersion.value = _featureVersion.value + 1
    }

    fun putFeatures(values: Map<Long, AudioFeatures>, persist: Boolean = true) {
        if (values.isEmpty()) return
        synchronized(lock) {
            for ((id, value) in values) features[id] = value.sanitized()
            if (persist) persistFeatures()
        }
        _featureVersion.value = _featureVersion.value + 1
    }

    fun persistFeatures() {
        synchronized(lock) {
            val root = JSONObject()
            for ((id, raw) in features) {
                val f = raw.sanitized()
                root.put(
                    id.toString(),
                    JSONObject()
                        .put("e", f.energy.toDouble())
                        .put("v", f.valence.toDouble())
                        .put("t", f.tempo.toDouble())
                        .put("d", f.danceability.toDouble())
                        .put("a", f.acousticness.toDouble())
                        .put("b", f.brightness.toDouble())
                        .put("l", f.loudnessDb.toDouble())
                        .put("i", f.instrumentalness.toDouble())
                        .put("an", f.analyzed)
                        .put("s", f.source)
                        .put("es", f.energyScore)
                        .put("cs", f.calmScore)
                        .put("ml", f.moodLabel)
                        .put("mv", f.modelVersion)
                        .put("mc", f.modelConfidence.toDouble())
                )
            }
            persist(KEY_FEATURES) { root.toString() }
        }
    }

    // ------------------------------------------------------------------- mix

    fun loadMix(): DailyMix? = synchronized(lock) { savedMix }

    fun saveMix(mix: DailyMix) {
        val safe = runCatching {
            mix.copy(entries = sanitizeMixEntries(mix.entries))
        }.getOrDefault(mix)
        synchronized(lock) {
            savedMix = safe
            persist(KEY_MIX) { mixToJson(safe).toString() }
        }
    }

    fun loadMixLibraryIds(): Set<Long>? = synchronized(lock) { mixLibraryIds }

    fun saveMixLibraryIds(ids: Set<Long>) {
        synchronized(lock) {
            mixLibraryIds = ids
            val text = ids.joinToString(",")
            persist(KEY_MIX_TRACKS) { text }
        }
    }

    // -------------------------------------------------------------- settings

    fun updateSettings(value: PlaybackSettings) {
        _settings.value = value
        persist(KEY_SETTINGS) { settingsToJson(value).toString() }
    }

    // ----------------------------------------------------------- persistence

    /** Reads a value saved by an older Moodwave from SharedPreferences. */
    private fun legacyValue(key: String): String? = runCatching {
        appContext.getSharedPreferences(LEGACY_PREFS, Context.MODE_PRIVATE)
            .getString(key, null)
    }.getOrNull()

    private fun looksLikeJson(raw: String): Boolean = runCatching {
        val tokener = JSONTokener(raw)
        val value = tokener.nextValue()
        value != null && tokener.nextClean() == '\u0000'
    }.getOrDefault(false)

    /**
     * Loads one saved value. A broken value is deleted from disk so the app
     * starts with clean data instead of failing again on the next launch.
     */
    private fun section(key: String, block: (String) -> Unit) {
        val raw = store.read(key) ?: return
        try {
            block(raw)
        } catch (_: Throwable) {
            store.discard(key)
        }
    }

    /**
     * Saves one value in the background. Only the newest value of a key is
     * written, so fast slider moves do not queue up many writes.
     */
    private fun persist(key: String, produce: () -> String) {
        val text = runCatching { produce() }.getOrNull() ?: return
        synchronized(writerLock) {
            pendingWrites[key] = text
            if (!writerScheduled) {
                writerScheduled = runCatching {
                    writer.execute { drainWrites() }
                    true
                }.getOrDefault(false)
            }
        }
    }

    private fun drainWrites() {
        while (true) {
            val batch: Map<String, String> = synchronized(writerLock) {
                if (pendingWrites.isEmpty()) {
                    writerScheduled = false
                    return
                }
                val copy = LinkedHashMap(pendingWrites)
                pendingWrites.clear()
                copy
            }
            for ((key, text) in batch) {
                runCatching { store.write(key, text) }
            }
        }
    }

    private fun load() {
        section(KEY_EVENTS) { raw ->
            val arr = JSONArray(raw)
            val loaded = ArrayList<PlayEvent>()
            for (i in 0 until arr.length()) {
                val a = arr.getJSONArray(i)
                val kind = runCatching { EventKind.valueOf(a.getString(1)) }.getOrNull() ?: continue
                loaded.add(
                    PlayEvent(
                        trackId = a.getLong(0),
                        kind = kind,
                        positionMs = a.getLong(2),
                        durationMs = a.getLong(3),
                        timestampMs = a.getLong(4)
                    )
                )
            }
            events.addAll(loaded.takeLast(MAX_EVENTS))
        }
        section(KEY_LIKES) { raw ->
            val arr = JSONArray(raw)
            for (i in 0 until arr.length()) {
                val a = arr.getJSONArray(i)
                val like = TemporaryLike(
                    a.getLong(0),
                    a.getLong(1),
                    a.getLong(2),
                    a.optInt(3, 1).coerceAtLeast(1)
                )
                likes[like.trackId] = like
            }
        }
        section(KEY_FEATURES) { raw ->
            val root = JSONObject(raw)
            val keys = root.keys()
            while (keys.hasNext()) {
                val key = keys.next()
                val id = key.toLongOrNull() ?: continue
                val o = root.optJSONObject(key) ?: continue
                features[id] = AudioFeatures(
                    energy = o.optDouble("e", 0.5).toFloat(),
                    valence = o.optDouble("v", 0.5).toFloat(),
                    tempo = o.optDouble("t", 110.0).toFloat(),
                    danceability = o.optDouble("d", 0.5).toFloat(),
                    acousticness = o.optDouble("a", 0.25).toFloat(),
                    brightness = o.optDouble("b", 0.5).toFloat(),
                    loudnessDb = o.optDouble("l", -16.0).toFloat(),
                    instrumentalness = o.optDouble("i", 0.2).toFloat(),
                    analyzed = o.optBoolean("an", false),
                    source = o.optString("s", "heuristic"),
                    energyScore = o.optInt("es", -1),
                    calmScore = o.optInt("cs", -1),
                    moodLabel = o.optString("ml", ""),
                    modelVersion = o.optInt("mv", 0),
                    modelConfidence = o.optDouble("mc", 0.0).toFloat()
                ).sanitized()
            }
        }
        section(KEY_SETTINGS) { raw ->
            val o = JSONObject(raw)
            val gainsArr = o.optJSONArray("eq")
            val gains = if (gainsArr != null) {
                List(5) { i ->
                    finite(gainsArr.optDouble(i), 0.0).toFloat().coerceIn(-12f, 12f)
                }
            } else listOf(0f, 0f, 0f, 0f, 0f)
            _settings.value = PlaybackSettings(
                speed = finite(o.optDouble("speed", 1.0), 1.0).toFloat().coerceIn(0.25f, 4f),
                pitchSemitones = finite(o.optDouble("pitch", 0.0), 0.0).toFloat().coerceIn(-12f, 12f),
                eqGains = gains,
                bassBoost = finite(o.optDouble("bass", 0.0), 0.0).toFloat().coerceIn(0f, 1f),
                virtualizer = finite(o.optDouble("virt", 0.0), 0.0).toFloat().coerceIn(0f, 1f),
                volume = finite(o.optDouble("vol", 1.0), 1.0).toFloat().coerceIn(0f, 2f),
                preset = o.optString("preset", "Flat"),
                eqEnabled = o.optBoolean("eqOn", false),
                accent = o.optString("accent", "green"),
                moodResetAtMs = o.optLong("moodResetAtMs", 0L),
                playMode = playModeFromName(o.optString("playMode", "OFF")),
                vocalSeparationEnabled = o.optBoolean("vocalOn", false),
                vocalGain = clampVocalGain(finite(o.optDouble("vocalGain", 1.0), 1.0).toFloat()),
                musicGain = clampVocalGain(finite(o.optDouble("musicGain", 1.0), 1.0).toFloat()),
                whisperModel = whisperModelByKey(o.optString("whisperModel", "base")).key,
                whisperLanguage = whisperLanguageByCode(o.optString("whisperLang", "fa")).code
            )
        }
        section(KEY_MIX) { raw ->
            savedMix = mixFromJson(JSONObject(raw))
        }
        section(KEY_MIX_TRACKS) { raw ->
            mixLibraryIds = raw.split(",").mapNotNull { it.trim().toLongOrNull() }.toSet()
        }
        var loadedMoodDislikes = false
        section(KEY_DISLIKES) { raw ->
            val arr = JSONArray(raw)
            for (i in 0 until arr.length()) {
                val a = arr.getJSONArray(i)
                val d = MoodDislike(a.getLong(0), a.optString(1, "ANY"), a.optLong(2, 0L))
                dislikeMap[d.trackId] = d
                loadedMoodDislikes = true
            }
        }
        section(KEY_SETS) { raw ->
            val o = JSONObject(raw)
            // Old dislikes had no mood context; keep them as gentle dislikes for all moods.
            if (!loadedMoodDislikes) {
                o.optJSONArray("dislikes")?.let { arr ->
                    for (i in 0 until arr.length()) {
                        val id = arr.getLong(i)
                        dislikeMap[id] = MoodDislike(id, "ANY", System.currentTimeMillis())
                    }
                }
            }
            o.optJSONArray("folders")?.let { arr ->
                for (i in 0 until arr.length()) {
                    arr.optString(i).takeIf { it.isNotBlank() }?.let { disabledFolderSet.add(it) }
                }
            }
        }
        section(KEY_LYRICS) { raw ->
            val o = JSONObject(raw)
            val keys = o.keys()
            while (keys.hasNext()) {
                val key = keys.next()
                val id = key.toLongOrNull() ?: continue
                o.optString(key).takeIf { it.isNotBlank() }?.let { lyricMap[id] = it }
            }
        }
        section(KEY_LYRIC_DOCS) { raw ->
            val root = JSONObject(raw)
            val keys = root.keys()
            while (keys.hasNext()) {
                val key = keys.next()
                val id = key.toLongOrNull() ?: continue
                val o = root.optJSONObject(key) ?: continue
                val arr = o.optJSONArray("lines") ?: continue
                val lines = ArrayList<LyricLine>()
                for (i in 0 until arr.length()) {
                    val lo = arr.optJSONObject(i) ?: continue
                    val text = lo.optString("t")
                    if (text.isBlank()) continue
                    val start = if (lo.isNull("s")) null else lo.optLong("s")
                    val end = if (lo.isNull("e")) null else lo.optLong("e")
                    lines.add(LyricLine(startMs = start, endMs = end, text = text))
                }
                if (lines.isEmpty()) continue
                lyricDocMap[id] = LyricsDoc(
                    lines = lines,
                    synced = o.optBoolean("synced", false),
                    source = o.optString("source"),
                    language = o.optString("language"),
                    updatedAtMs = o.optLong("updatedAtMs", 0L),
                    modelVersion = o.optInt("modelVersion", 0)
                )
            }
        }
        section(KEY_OVERRIDES) { raw ->
            val o = JSONObject(raw)
            val keys = o.keys()
            while (keys.hasNext()) {
                val key = keys.next()
                val id = key.toLongOrNull() ?: continue
                o.optString(key).takeIf { it.isNotBlank() }?.let { moodOverrideMap[id] = it }
            }
        }
        section(KEY_TAGS) { raw ->
            val o = JSONObject(raw)
            val keys = o.keys()
            while (keys.hasNext()) {
                val key = keys.next()
                val id = key.toLongOrNull() ?: continue
                val arr = o.optJSONArray(key) ?: continue
                val list = ArrayList<String>()
                for (i in 0 until arr.length()) {
                    arr.optString(i).takeIf { it.isNotBlank() }?.let { list.add(it) }
                }
                if (list.isNotEmpty()) tagMap[id] = list
            }
        }
        section(KEY_EDITS) { raw ->
            val o = JSONObject(raw)
            val keys = o.keys()
            while (keys.hasNext()) {
                val key = keys.next()
                val id = key.toLongOrNull() ?: continue
                val e = o.optJSONObject(key) ?: continue
                val tagsArr = e.optJSONArray("g")
                val tags = ArrayList<String>()
                if (tagsArr != null) for (i in 0 until tagsArr.length()) {
                    tagsArr.optString(i).takeIf { it.isNotBlank() }?.let { tags.add(it) }
                }
                editMap[id] = TrackEdit(
                    trackId = id,
                    title = e.optString("t"),
                    artist = e.optString("a"),
                    coverPath = e.optString("c"),
                    tags = tags
                )
            }
        }
        section(KEY_DELETED) { raw ->
            val arr = JSONArray(raw)
            for (i in 0 until arr.length()) {
                val a = arr.getJSONArray(i)
                val d = DeletedSong(a.getLong(0), a.optString(1), a.optLong(2), a.optLong(3))
                deletedMap[d.trackId] = d
            }
        }
        _dislikes.value = HashMap(dislikeMap)
        _disabledFolders.value = disabledFolderSet.toSet()
        _lyrics.value = HashMap(lyricMap)
        _lyricDocs.value = HashMap(lyricDocMap)
        _moodOverrides.value = HashMap(moodOverrideMap)
        _trackTags.value = HashMap(tagMap)
        _trackEdits.value = HashMap(editMap)
        _deletedSongs.value = HashMap(deletedMap)
    }

    private fun persistEvents() {
        val arr = JSONArray()
        for (e in events) {
            arr.put(
                JSONArray()
                    .put(e.trackId)
                    .put(e.kind.name)
                    .put(e.positionMs)
                    .put(e.durationMs)
                    .put(e.timestampMs)
            )
        }
        persist(KEY_EVENTS) { arr.toString() }
    }

    private fun persistLikes() {
        val arr = JSONArray()
        for (l in likes.values) {
            arr.put(JSONArray().put(l.trackId).put(l.createdAtMs).put(l.expiresAtMs).put(l.count))
        }
        persist(KEY_LIKES) { arr.toString() }
    }

    private fun settingsToJson(s: PlaybackSettings): JSONObject {
        val eq = JSONArray()
        s.eqGains.forEach { eq.put(safeNumber(it)) }
        return JSONObject()
            .put("speed", safeNumber(s.speed))
            .put("pitch", safeNumber(s.pitchSemitones))
            .put("eq", eq)
            .put("bass", safeNumber(s.bassBoost))
            .put("virt", safeNumber(s.virtualizer))
            .put("vol", safeNumber(s.volume))
            .put("preset", s.preset)
            .put("eqOn", s.eqEnabled)
            .put("accent", s.accent)
            .put("moodResetAtMs", s.moodResetAtMs)
            .put("playMode", s.playMode.name)
            .put("vocalOn", s.vocalSeparationEnabled)
            .put("vocalGain", safeNumber(clampVocalGain(s.vocalGain)))
            .put("musicGain", safeNumber(clampVocalGain(s.musicGain)))
            .put("whisperModel", whisperModelByKey(s.whisperModel).key)
            .put("whisperLang", whisperLanguageByCode(s.whisperLanguage).code)
    }

    private fun persistSets() {
        val foldArr = JSONArray()
        for (folder in disabledFolderSet) foldArr.put(folder)
        val text = JSONObject().put("folders", foldArr).toString()
        persist(KEY_SETS) { text }
    }

    private fun persistDislikes() {
        val arr = JSONArray()
        for (d in dislikeMap.values) {
            arr.put(JSONArray().put(d.trackId).put(d.mood).put(d.timestampMs))
        }
        persist(KEY_DISLIKES) { arr.toString() }
    }

    private fun persistLyrics() {
        val o = JSONObject()
        for ((id, text) in lyricMap) o.put(id.toString(), text)
        persist(KEY_LYRICS) { o.toString() }
    }

    private fun persistLyricDocs() {
        val root = JSONObject()
        for ((id, doc) in lyricDocMap) {
            val lines = JSONArray()
            for (line in doc.lines) {
                val lo = JSONObject()
                lo.put("s", line.startMs?.let { it as Any } ?: JSONObject.NULL)
                lo.put("e", line.endMs?.let { it as Any } ?: JSONObject.NULL)
                lo.put("t", line.text)
                lines.put(lo)
            }
            root.put(
                id.toString(),
                JSONObject()
                    .put("lines", lines)
                    .put("synced", doc.synced)
                    .put("source", doc.source)
                    .put("language", doc.language)
                    .put("updatedAtMs", doc.updatedAtMs)
                    .put("modelVersion", doc.modelVersion)
            )
        }
        persist(KEY_LYRIC_DOCS) { root.toString() }
    }

    private fun persistOverrides() {
        val o = JSONObject()
        for ((id, mood) in moodOverrideMap) o.put(id.toString(), mood)
        persist(KEY_OVERRIDES) { o.toString() }
    }

    private fun persistEdits() {
        val o = JSONObject()
        for ((id, e) in editMap) {
            val tags = JSONArray()
            for (tag in e.tags) tags.put(tag)
            o.put(
                id.toString(),
                JSONObject()
                    .put("t", e.title)
                    .put("a", e.artist)
                    .put("c", e.coverPath)
                    .put("g", tags)
            )
        }
        persist(KEY_EDITS) { o.toString() }
    }

    private fun persistDeleted() {
        val arr = JSONArray()
        for (d in deletedMap.values) {
            arr.put(JSONArray().put(d.trackId).put(d.path).put(d.size).put(d.modifiedSec))
        }
        persist(KEY_DELETED) { arr.toString() }
    }

    private fun persistTags() {
        val o = JSONObject()
        for ((id, tags) in tagMap) {
            val arr = JSONArray()
            for (tag in tags) arr.put(tag)
            o.put(id.toString(), arr)
        }
        persist(KEY_TAGS) { o.toString() }
    }

    private fun mixToJson(mix: DailyMix): JSONObject {
        val chips = JSONArray()
        mix.moodChips.forEach { c ->
            chips.put(JSONObject().put("l", c.label).put("p", c.percent))
        }
        val entries = JSONArray()
        mix.entries.forEach { e ->
            entries.put(
                JSONObject()
                    .put("id", e.trackId)
                    .put("r", e.reason)
                    .put("s", safeNumber(e.score))
                    .put("m", e.moodLabel)
                    .put("d", e.isDiscovery)
                    .put("p", e.phase)
            )
        }
        return JSONObject()
            .put("date", mix.dateIso)
            .put("title", mix.title)
            .put("subtitle", mix.subtitle)
            .put("mood", mix.moodLabel)
            .put("chips", chips)
            .put("entries", entries)
            .put("gen", mix.generatedAtMs)
            .put("events", mix.basedOnEvents)
            .put("note", mix.analysisNote)
            .put("mc", mix.moodContext)
            .put("seed", mix.seedTrackId ?: -1L)
    }

    private fun mixFromJson(o: JSONObject): DailyMix {
        val chips = ArrayList<MoodChip>()
        o.optJSONArray("chips")?.let { arr ->
            for (i in 0 until arr.length()) {
                val c = arr.optJSONObject(i) ?: continue
                chips.add(MoodChip(c.optString("l"), c.optInt("p")))
            }
        }
        val entries = ArrayList<PlaylistEntry>()
        o.optJSONArray("entries")?.let { arr ->
            for (i in 0 until arr.length()) {
                val e = arr.optJSONObject(i) ?: continue
                entries.add(
                    PlaylistEntry(
                        trackId = e.optLong("id"),
                        reason = e.optString("r"),
                        score = finite(e.optDouble("s", 0.0), 0.0).toFloat(),
                        moodLabel = e.optString("m"),
                        isDiscovery = e.optBoolean("d", false),
                        phase = e.optString("p")
                    )
                )
            }
        }
        return DailyMix(
            dateIso = o.optString("date"),
            title = o.optString("title", "Daily Mix 1"),
            subtitle = o.optString("subtitle"),
            moodLabel = o.optString("mood", "Balanced"),
            moodChips = chips,
            // Repeated or broken rows in an old mix would crash the song lists,
            // because every row needs a unique key. Drop them here once.
            entries = sanitizeMixEntries(entries),
            generatedAtMs = o.optLong("gen"),
            basedOnEvents = o.optInt("events"),
            analysisNote = o.optString("note"),
            moodContext = o.optString("mc", ""),
            seedTrackId = o.optLong("seed", -1L).takeIf { it > 0L }
        )
    }

    companion object {
        const val TEMP_LIKE_DAYS = 7
        const val TEMP_LIKE_MS = TEMP_LIKE_DAYS * 24L * 60L * 60L * 1000L
        private const val MAX_EVENTS = 4000
        private const val STORE_DIR = "store"
        private const val WRITER_THREAD = "moodwave-store"
        private const val LEGACY_PREFS = "moodwave_store"
        private const val KEY_EVENTS = "play_events_v1"
        private const val KEY_LIKES = "temp_likes_v1"
        private const val KEY_FEATURES = "audio_features_v1"
        private const val KEY_MIX = "daily_mix_v1"
        private const val KEY_MIX_TRACKS = "mix_library_ids_v1"
        private const val KEY_SETTINGS = "playback_settings_v1"
        private const val KEY_SETS = "sets_v1"
        private const val KEY_LYRICS = "lyrics_v1"
        private const val KEY_LYRIC_DOCS = "lyrics_docs_v1"
        private const val KEY_OVERRIDES = "mood_overrides_v1"
        private const val KEY_TAGS = "track_tags_v1"
        private const val KEY_DISLIKES = "mood_dislikes_v1"
        private const val KEY_EDITS = "track_edits_v1"
        private const val KEY_DELETED = "deleted_tracks_v1"
    }
}

private fun finite(value: Double, fallback: Double): Double =
    if (value.isFinite()) value else fallback

private fun safeNumber(value: Float): Double =
    if (value.isFinite()) value.toDouble() else 0.0
