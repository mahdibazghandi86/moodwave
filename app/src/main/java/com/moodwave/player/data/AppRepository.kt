package com.moodwave.player.data

import android.content.Context
import com.moodwave.player.model.AudioFeatures
import com.moodwave.player.model.DailyMix
import com.moodwave.player.model.EventKind
import com.moodwave.player.model.MoodChip
import com.moodwave.player.model.PlayEvent
import com.moodwave.player.model.PlaybackSettings
import com.moodwave.player.model.PlaylistEntry
import com.moodwave.player.model.TemporaryLike
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import org.json.JSONArray
import org.json.JSONObject

/**
 * Local, offline storage for listening signals, audio features, the daily mix
 * and playback settings. Everything is kept in SharedPreferences as JSON.
 */
class AppRepository(context: Context) {
    private val prefs = context.applicationContext
        .getSharedPreferences("moodwave_store", Context.MODE_PRIVATE)
    private val lock = Any()
    private val events = ArrayList<PlayEvent>()
    private val likes = LinkedHashMap<Long, TemporaryLike>()
    private val features = HashMap<Long, AudioFeatures>()
    private val dislikeSet = LinkedHashSet<Long>()
    private val disabledFolderSet = LinkedHashSet<String>()
    private val lyricMap = HashMap<Long, String>()
    private val moodOverrideMap = HashMap<Long, String>()
    private var savedMix: DailyMix? = null

    private val _dislikes = MutableStateFlow<Set<Long>>(emptySet())
    val dislikes: StateFlow<Set<Long>> = _dislikes

    private val _disabledFolders = MutableStateFlow<Set<String>>(emptySet())
    val disabledFolders: StateFlow<Set<String>> = _disabledFolders

    private val _lyrics = MutableStateFlow<Map<Long, String>>(emptyMap())
    val lyrics: StateFlow<Map<Long, String>> = _lyrics

    private val _moodOverrides = MutableStateFlow<Map<Long, String>>(emptyMap())
    val moodOverrides: StateFlow<Map<Long, String>> = _moodOverrides

    private val _settings = MutableStateFlow(PlaybackSettings())
    val settings: StateFlow<PlaybackSettings> = _settings

    /** Bumps on every new play event or like change. */
    private val _signalVersion = MutableStateFlow(0)
    val signalVersion: StateFlow<Int> = _signalVersion

    /** Bumps when new audio features are stored. */
    private val _featureVersion = MutableStateFlow(0)
    val featureVersion: StateFlow<Int> = _featureVersion

    init {
        load()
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

    // -------------------------------------------------------------- dislikes

    fun toggleDislike(trackId: Long): Boolean {
        val disliked: Boolean = synchronized(lock) {
            if (dislikeSet.contains(trackId)) dislikeSet.remove(trackId) else dislikeSet.add(trackId)
            persistSets()
            dislikeSet.contains(trackId)
        }
        _dislikes.value = synchronized(lock) { dislikeSet.toSet() }
        _signalVersion.value = _signalVersion.value + 1
        return disliked
    }

    fun setDislike(trackId: Long, value: Boolean) {
        synchronized(lock) {
            if (value) dislikeSet.add(trackId) else dislikeSet.remove(trackId)
            persistSets()
        }
        _dislikes.value = synchronized(lock) { dislikeSet.toSet() }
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

    // ------------------------------------------------------- mood overrides

    fun setMoodOverride(trackId: Long, moodName: String?) {
        synchronized(lock) {
            if (moodName == null) moodOverrideMap.remove(trackId) else moodOverrideMap[trackId] = moodName
            persistOverrides()
        }
        _moodOverrides.value = synchronized(lock) { HashMap(moodOverrideMap) }
        _signalVersion.value = _signalVersion.value + 1
    }

    // -------------------------------------------------------------- features

    fun featuresSnapshot(): Map<Long, AudioFeatures> = synchronized(lock) { HashMap(features) }

    fun featureOf(trackId: Long): AudioFeatures? = synchronized(lock) { features[trackId] }

    fun hasFeature(trackId: Long): Boolean = synchronized(lock) { features.containsKey(trackId) }

    fun putFeature(trackId: Long, value: AudioFeatures, persist: Boolean = false) {
        synchronized(lock) {
            features[trackId] = value
            if (persist) persistFeatures()
        }
        _featureVersion.value = _featureVersion.value + 1
    }

    fun putFeatures(values: Map<Long, AudioFeatures>, persist: Boolean = true) {
        if (values.isEmpty()) return
        synchronized(lock) {
            features.putAll(values)
            if (persist) persistFeatures()
        }
        _featureVersion.value = _featureVersion.value + 1
    }

    fun persistFeatures() {
        synchronized(lock) {
            val root = JSONObject()
            for ((id, f) in features) {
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
                )
            }
            prefs.edit().putString(KEY_FEATURES, root.toString()).apply()
        }
    }

    // ------------------------------------------------------------------- mix

    fun loadMix(): DailyMix? = synchronized(lock) { savedMix }

    fun saveMix(mix: DailyMix) {
        synchronized(lock) {
            savedMix = mix
            prefs.edit().putString(KEY_MIX, mixToJson(mix).toString()).apply()
        }
    }

    // -------------------------------------------------------------- settings

    fun updateSettings(value: PlaybackSettings) {
        _settings.value = value
        prefs.edit().putString(KEY_SETTINGS, settingsToJson(value).toString()).apply()
    }

    // ----------------------------------------------------------- persistence

    private fun load() {
        runCatching {
            prefs.getString(KEY_EVENTS, null)?.let { raw ->
                val arr = JSONArray(raw)
                for (i in 0 until arr.length()) {
                    val a = arr.getJSONArray(i)
                    events.add(
                        PlayEvent(
                            trackId = a.getLong(0),
                            kind = EventKind.valueOf(a.getString(1)),
                            positionMs = a.getLong(2),
                            durationMs = a.getLong(3),
                            timestampMs = a.getLong(4)
                        )
                    )
                }
            }
        }
        runCatching {
            prefs.getString(KEY_LIKES, null)?.let { raw ->
                val arr = JSONArray(raw)
                for (i in 0 until arr.length()) {
                    val a = arr.getJSONArray(i)
                    val like = TemporaryLike(a.getLong(0), a.getLong(1), a.getLong(2))
                    likes[like.trackId] = like
                }
            }
        }
        runCatching {
            prefs.getString(KEY_FEATURES, null)?.let { raw ->
                val root = JSONObject(raw)
                val keys = root.keys()
                while (keys.hasNext()) {
                    val key = keys.next()
                    val id = key.toLongOrNull() ?: continue
                    val o = root.getJSONObject(key)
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
                        source = o.optString("s", "heuristic")
                    )
                }
            }
        }
        runCatching {
            prefs.getString(KEY_SETTINGS, null)?.let { raw ->
                val o = JSONObject(raw)
                val gainsArr = o.optJSONArray("eq")
                val gains = if (gainsArr != null) {
                    List(5) { i -> gainsArr.optDouble(i, 0.0).toFloat() }
                } else listOf(0f, 0f, 0f, 0f, 0f)
                _settings.value = PlaybackSettings(
                    speed = o.optDouble("speed", 1.0).toFloat(),
                    pitchSemitones = o.optDouble("pitch", 0.0).toFloat(),
                    eqGains = gains,
                    bassBoost = o.optDouble("bass", 0.0).toFloat(),
                    virtualizer = o.optDouble("virt", 0.0).toFloat(),
                    preset = o.optString("preset", "Flat"),
                    eqEnabled = o.optBoolean("eqOn", false),
                    accent = o.optString("accent", "green")
                )
            }
        }
        runCatching {
            prefs.getString(KEY_MIX, null)?.let { raw ->
                savedMix = mixFromJson(JSONObject(raw))
            }
        }
        runCatching {
            prefs.getString(KEY_SETS, null)?.let { raw ->
                val o = JSONObject(raw)
                o.optJSONArray("dislikes")?.let { arr ->
                    for (i in 0 until arr.length()) dislikeSet.add(arr.getLong(i))
                }
                o.optJSONArray("folders")?.let { arr ->
                    for (i in 0 until arr.length()) disabledFolderSet.add(arr.getString(i))
                }
            }
        }
        runCatching {
            prefs.getString(KEY_LYRICS, null)?.let { raw ->
                val o = JSONObject(raw)
                val keys = o.keys()
                while (keys.hasNext()) {
                    val key = keys.next()
                    val id = key.toLongOrNull() ?: continue
                    o.optString(key).takeIf { it.isNotBlank() }?.let { lyricMap[id] = it }
                }
            }
        }
        runCatching {
            prefs.getString(KEY_OVERRIDES, null)?.let { raw ->
                val o = JSONObject(raw)
                val keys = o.keys()
                while (keys.hasNext()) {
                    val key = keys.next()
                    val id = key.toLongOrNull() ?: continue
                    o.optString(key).takeIf { it.isNotBlank() }?.let { moodOverrideMap[id] = it }
                }
            }
        }
        _dislikes.value = dislikeSet.toSet()
        _disabledFolders.value = disabledFolderSet.toSet()
        _lyrics.value = HashMap(lyricMap)
        _moodOverrides.value = HashMap(moodOverrideMap)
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
        prefs.edit().putString(KEY_EVENTS, arr.toString()).apply()
    }

    private fun persistLikes() {
        val arr = JSONArray()
        for (l in likes.values) {
            arr.put(JSONArray().put(l.trackId).put(l.createdAtMs).put(l.expiresAtMs))
        }
        prefs.edit().putString(KEY_LIKES, arr.toString()).apply()
    }

    private fun settingsToJson(s: PlaybackSettings): JSONObject {
        val eq = JSONArray()
        s.eqGains.forEach { eq.put(it.toDouble()) }
        return JSONObject()
            .put("speed", s.speed.toDouble())
            .put("pitch", s.pitchSemitones.toDouble())
            .put("eq", eq)
            .put("bass", s.bassBoost.toDouble())
            .put("virt", s.virtualizer.toDouble())
            .put("preset", s.preset)
            .put("eqOn", s.eqEnabled)
            .put("accent", s.accent)
    }

    private fun persistSets() {
        val disArr = JSONArray()
        for (id in dislikeSet) disArr.put(id)
        val foldArr = JSONArray()
        for (folder in disabledFolderSet) foldArr.put(folder)
        prefs.edit()
            .putString(KEY_SETS, JSONObject().put("dislikes", disArr).put("folders", foldArr).toString())
            .apply()
    }

    private fun persistLyrics() {
        val o = JSONObject()
        for ((id, text) in lyricMap) o.put(id.toString(), text)
        prefs.edit().putString(KEY_LYRICS, o.toString()).apply()
    }

    private fun persistOverrides() {
        val o = JSONObject()
        for ((id, mood) in moodOverrideMap) o.put(id.toString(), mood)
        prefs.edit().putString(KEY_OVERRIDES, o.toString()).apply()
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
                    .put("s", e.score.toDouble())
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
    }

    private fun mixFromJson(o: JSONObject): DailyMix {
        val chips = ArrayList<MoodChip>()
        o.optJSONArray("chips")?.let { arr ->
            for (i in 0 until arr.length()) {
                val c = arr.getJSONObject(i)
                chips.add(MoodChip(c.optString("l"), c.optInt("p")))
            }
        }
        val entries = ArrayList<PlaylistEntry>()
        o.optJSONArray("entries")?.let { arr ->
            for (i in 0 until arr.length()) {
                val e = arr.getJSONObject(i)
                entries.add(
                    PlaylistEntry(
                        trackId = e.optLong("id"),
                        reason = e.optString("r"),
                        score = e.optDouble("s", 0.0).toFloat(),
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
            entries = entries,
            generatedAtMs = o.optLong("gen"),
            basedOnEvents = o.optInt("events"),
            analysisNote = o.optString("note")
        )
    }

    companion object {
        const val TEMP_LIKE_DAYS = 7
        const val TEMP_LIKE_MS = TEMP_LIKE_DAYS * 24L * 60L * 60L * 1000L
        private const val MAX_EVENTS = 4000
        private const val KEY_EVENTS = "play_events_v1"
        private const val KEY_LIKES = "temp_likes_v1"
        private const val KEY_FEATURES = "audio_features_v1"
        private const val KEY_MIX = "daily_mix_v1"
        private const val KEY_SETTINGS = "playback_settings_v1"
        private const val KEY_SETS = "sets_v1"
        private const val KEY_LYRICS = "lyrics_v1"
        private const val KEY_OVERRIDES = "mood_overrides_v1"
    }
}
