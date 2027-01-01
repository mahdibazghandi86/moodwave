package com.moodwave.player.model

import kotlin.math.pow
import kotlin.math.roundToInt
import kotlin.random.Random

enum class Mood(val label: String) {
    SAD("Sad"),
    MELANCHOLIC("Melancholic"),
    CALM("Calm"),
    BALANCED("Balanced"),
    UPLIFTING("Uplifting"),
    ENERGETIC("Energetic");

    val group: Int
        get() = when (this) {
            SAD, MELANCHOLIC, CALM -> 0
            BALANCED -> 1
            UPLIFTING, ENERGETIC -> 2
        }
}

data class Track(
    val id: Long,
    val title: String,
    val artist: String,
    val album: String,
    val albumId: Long,
    val durationMs: Long,
    val genre: String,
    val year: Int,
    val trackNumber: Int,
    val dateAddedSec: Long,
    val dateModifiedSec: Long,
    val uri: String,
    val albumArtUri: String,
    val mimeType: String,
    val folder: String = "",
    /** Real file path when the scanner knows it. Used to keep deleted songs deleted. */
    val filePath: String = "",
    val fileSize: Long = 0L,
    /** Raw title from the file before site-name cleanup. Blank means same as [title]. */
    val originalTitle: String = "",
    /** Raw artist from the file before site-name cleanup. Blank means same as [artist]. */
    val originalArtist: String = ""
) {
    val key: String get() = id.toString()
    val artistKey: String get() = artist.trim().lowercase().ifBlank { "unknown artist" }
    val albumKey: String get() = artistKey + "|" + album.trim().lowercase().ifBlank { "unknown album" }
    /** All genre tags of this song, for example "Rap; Pop" gives Rap and Pop. */
    val genreKeys: List<String> get() = normalizeTags(genre).ifEmpty { listOf("Other") }
    val genreKey: String get() = genreKeys.first()

    companion object {
        /** Splits a raw tag text like "Rap; Pop, Pop" into clean, unique tags. */
        fun normalizeTags(raw: String): List<String> = raw
            .split(';', ',', '/', '|')
            .map { it.trim().lowercase() }
            .filter { it.isNotBlank() && it != "<unknown>" && it != "unknown" }
            .map { it.replaceFirstChar { c -> c.uppercase() } }
            .distinct()

        fun normalizeGenre(raw: String): String = normalizeTags(raw).firstOrNull() ?: "Other"
    }
}

/**
 * Local display override for one song: edited title, artist, cover and tags.
 * The audio file itself is never changed; every screen shows these values.
 */
data class TrackEdit(
    val trackId: Long,
    val title: String,
    val artist: String,
    /** Absolute path of the cover copy inside the app folder. Blank means none. */
    val coverPath: String = "",
    val tags: List<String> = emptyList()
) {
    /**
     * Batch edit merge: only the fields the user filled change. A blank artist
     * keeps the old artist; a blank tag keeps the old tags. A new tag is added
     * to the old ones. Title and cover are always kept.
     */
    fun mergedBatch(artist: String?, tag: String?): TrackEdit {
        val newArtist = artist?.trim()?.takeIf { it.isNotBlank() } ?: this.artist
        val cleanTag = tag?.let { Track.normalizeTags(it).firstOrNull() }
        val newTags = if (cleanTag == null) tags else (tags + cleanTag).distinct()
        return copy(artist = newArtist, tags = newTags)
    }
}

/**
 * Applies a display override to a song. Title and artist come from the edit;
 * the cover comes from [artUri] when the saved cover file still exists,
 * otherwise the original cover is kept.
 */
fun Track.withEdit(edit: TrackEdit, artUri: String): Track = copy(
    title = edit.title.ifBlank { title },
    artist = edit.artist.ifBlank { artist },
    albumArtUri = artUri.ifBlank { albumArtUri }
)

/** A song the user removed from the app library. The audio file stays on the phone. */
data class DeletedSong(
    val trackId: Long,
    val path: String,
    val size: Long,
    val modifiedSec: Long
) {
    /** Same song even if the scanner gives it a new id, as long as path, size and time match. */
    fun matches(track: Track): Boolean {
        if (track.id == trackId) return true
        if (path.isBlank() || track.filePath.isBlank()) return false
        return path == track.filePath && size == track.fileSize && modifiedSec == track.dateModifiedSec
    }
}

/** True when the song is on the deleted list, so a new scan must not bring it back. */
fun isDeletedSong(track: Track, deleted: Collection<DeletedSong>): Boolean =
    deleted.any { it.matches(track) }

/** Keeps only songs that are not on the deleted list. */
fun filterDeleted(tracks: List<Track>, deleted: Collection<DeletedSong>): List<Track> =
    if (deleted.isEmpty()) tracks else tracks.filterNot { isDeletedSong(it, deleted) }

/**
 * Removes download-site junk from song titles and artist names, for example
 * "New Song - www.example.com" or "دانلود آهنگ غمگین - site.ir".
 *
 * Only things that look like a website address or a download prefix are
 * removed. Real words of the title stay untouched. When nothing is left,
 * the caller keeps the original name.
 */
object TrackNameCleaner {
    /**
     * Common Persian and English download-site names. Add new sites here;
     * they are removed as whole words from titles and artist names.
     */
    val siteWords: List<String> = listOf(
        "musicfa", "melodyfa", "ahangfa", "taranehfa", "sevilmusic", "nex1music",
        "behmusic", "rozmusic", "irmp3", "mp3ir", "nicmusic", "topmusic",
        "zingmp3", "songslover", "nhaccuatui", "mp3teca", "raagtune", "pagalworld",
        "djmaza", "wapking", "sensongs", "naasongs", "beemp3", "mp3bee", "songspk",
        "mrjatt", "mirchi", "musicbadshah", "hindiwap", "downloadming",
        "موزیکفا", "ملودیفا", "آهنگفا", "ترانهفا", "سویل موزیک", "نیک موزیک",
        "به موزیک", "رز موزیک", "زیگ‌ام‌پی‌تری"
    )

    private val tlds = listOf(
        "com", "ir", "net", "org", "io", "info", "biz", "me", "co", "tv", "xyz",
        "top", "online", "site", "shop", "app", "link", "click", "one", "ru", "de",
        "fr", "us", "uk", "in", "cn", "tr", "az", "se", "nl", "es", "it", "ca",
        "au", "ch", "at", "be", "pl", "gr", "pt", "cz", "hu", "no", "fi", "dk",
        "ie", "nz", "za", "ae", "sa", "il", "pk", "bd", "id", "my", "th", "vn",
        "ph", "kr", "jp", "tw", "hk", "sg", "ar", "cl", "mx", "pe", "edu", "gov",
        "mil", "int", "pro", "name", "mobi", "tel", "asia", "eu", "su", "la", "cc",
        "pw", "space", "host", "press", "fun", "icu", "cyou", "quest", "day"
    )

    private val bracketSite = Regex("""[\(\[]\s*(?:https?://|www\.)[^\\)\]]*[\)\]]""", RegexOption.IGNORE_CASE)
    private val urlPattern = Regex("""https?://\S+""", RegexOption.IGNORE_CASE)
    private val domainPattern = Regex(
        """\b(?:www\.)?[A-Za-z0-9][A-Za-z0-9-]*\.(?:${tlds.joinToString("|")})\b(?:/\S*)?""",
        RegexOption.IGNORE_CASE
    )
    private val separators = Regex("""[-_|:]+""")
    private val spaces = Regex("""\s+""")
    private val quality = Regex("""\b(?:320|256|192|128|64)\b""")

    private fun wordRegex(word: String): Regex =
        Regex(
            """(?<![\p{L}\p{N}])${Regex.escape(word)}(?![\p{L}\p{N}])""",
            RegexOption.IGNORE_CASE
        )

    /** Compiled once; titles and artists of every scanned song use these. */
    private val wordPatterns: List<Regex> =
        (listOf("download", "دانلود", "سایت", "site", "mp3", "kbps") + siteWords).map { wordRegex(it) }

    private fun endsRegex(phrase: String): Regex {
        val escaped = Regex.escape(phrase)
        val sep = """(?:\s*[-_|:|]*\s*)"""
        return Regex(
            """^${sep}${escaped}${sep}$|^${escaped}${sep}|${sep}${escaped}$""",
            RegexOption.IGNORE_CASE
        )
    }

    /** Decoration signs that have no meaning at the start or end of a name. */
    private const val edgeJunk = "-_|:•♪·.,;~+–—"

    private fun trimEdges(value: String): String {
        var start = 0
        var end = value.length
        while (start < end && isEdgeJunk(value[start])) start++
        while (end > start && isEdgeJunk(value[end - 1])) end--
        return value.substring(start, end)
    }

    private fun isEdgeJunk(c: Char): Boolean = c.isWhitespace() || edgeJunk.indexOf(c) >= 0

    fun clean(raw: String): String {
        var s = raw.trim()
        if (s.isEmpty()) return ""
        // (www.site.com) style leftovers first, then plain links and domains.
        s = bracketSite.replace(s, " ")
        s = urlPattern.replace(s, " ")
        s = domainPattern.replace(s, " ")
        // Download phrases are removed only at the ends of the name.
        s = endsRegex("دانلود آهنگ جدید").replace(s, " ")
        s = endsRegex("دانلود آهنگ").replace(s, " ")
        s = endsRegex("آهنگ جدید").replace(s, " ")
        // Download words and known site names, as whole words.
        for (pattern in wordPatterns) {
            s = pattern.replace(s, " ")
        }
        s = quality.replace(s, " ")
        // Separators between words become spaces; repeated spaces go away.
        s = separators.replace(s, " ")
        s = spaces.replace(s, " ")
        // Leftover signs after a removed site name, at the ends only.
        // Signs in the middle of a real name stay, for example "Rock • Roll".
        s = trimEdges(s)
        // Nothing left: the caller falls back to the original name.
        return s.ifBlank { raw.trim() }
    }
}

data class AudioFeatures(
    val energy: Float,
    val valence: Float,
    val tempo: Float,
    val danceability: Float,
    val acousticness: Float,
    val brightness: Float,
    val loudnessDb: Float,
    val instrumentalness: Float = 0.2f,
    val analyzed: Boolean = false,
    val source: String = "heuristic",
    /** 0..100 energy score from the sound model; -1 means not analyzed by the model yet. */
    val energyScore: Int = -1,
    /** 0..100 calm score from the sound model; -1 means not analyzed by the model yet. */
    val calmScore: Int = -1,
    /** Energetic, Calm, Sad or Balanced; blank when the model has not run yet. */
    val moodLabel: String = "",
    /** Model version that produced the scores. 0 means the old analysis only. */
    val modelVersion: Int = 0,
    /** 0..1 confidence of the model result. */
    val modelConfidence: Float = 0f
) {
    /** True when the YAMNet model produced energy and calm scores for this song. */
    val hasModelScores: Boolean
        get() = modelVersion >= 1 && energyScore in 0..100 && calmScore in 0..100

    val mood: Mood get() = Moods.of(this)

    fun vector(): FloatArray = floatArrayOf(
        valence,
        energy,
        (tempo / 200f).coerceIn(0f, 1f),
        danceability,
        acousticness,
        brightness
    )

    fun valencePercent(): Int = (valence * 100f).roundToInt().coerceIn(0, 100)

    companion object {
        val DEFAULT = AudioFeatures(
            energy = 0.5f,
            valence = 0.5f,
            tempo = 110f,
            danceability = 0.5f,
            acousticness = 0.25f,
            brightness = 0.5f,
            loudnessDb = -16f,
            instrumentalness = 0.2f
        )
    }
}

private fun Float.finiteIn(min: Float, max: Float, fallback: Float): Float =
    if (isFinite()) coerceIn(min, max) else fallback

/**
 * Returns a copy where every number is a finite value in its safe range.
 * A NaN or infinite number must never reach the saved JSON or the mix math:
 * org.json rejects it, and Kotlin rounding of NaN throws.
 */
fun AudioFeatures.sanitized(): AudioFeatures = copy(
    energy = energy.finiteIn(0f, 1f, 0.5f),
    valence = valence.finiteIn(0f, 1f, 0.5f),
    tempo = tempo.finiteIn(30f, 300f, 110f),
    danceability = danceability.finiteIn(0f, 1f, 0.5f),
    acousticness = acousticness.finiteIn(0f, 1f, 0.25f),
    brightness = brightness.finiteIn(0f, 1f, 0.5f),
    loudnessDb = loudnessDb.finiteIn(-120f, 20f, -16f),
    instrumentalness = instrumentalness.finiteIn(0f, 1f, 0.2f),
    energyScore = energyScore.coerceIn(-1, 100),
    calmScore = calmScore.coerceIn(-1, 100),
    modelVersion = modelVersion.coerceAtLeast(0),
    modelConfidence = modelConfidence.finiteIn(0f, 1f, 0f)
)

/**
 * Drops repeated or invalid mix rows and non-finite scores. A saved mix can be
 * old or damaged; a repeated song id would otherwise make the song lists in
 * the UI crash, because every row needs a unique key.
 */
fun sanitizeMixEntries(entries: List<PlaylistEntry>): List<PlaylistEntry> {
    val seen = HashSet<Long>()
    val out = ArrayList<PlaylistEntry>(entries.size)
    for (entry in entries) {
        if (entry.trackId <= 0L) continue
        if (!seen.add(entry.trackId)) continue
        val score = if (entry.score.isFinite()) entry.score else 0f
        out.add(if (score == entry.score) entry else entry.copy(score = score))
    }
    return out
}

/** Pure selection rules shared by the Library and Search song lists. */
object TrackSelectionRules {
    /** Adds a song to the selection or removes it when it was already selected. */
    fun toggle(selected: Set<Long>, trackId: Long): Set<Long> =
        if (trackId in selected) selected - trackId else selected + trackId

    /** Drops ids of songs that no longer exist, after a delete or a new search. */
    fun retainExisting(selected: Set<Long>, existingIds: Set<Long>): Set<Long> =
        selected.filterTo(HashSet()) { it in existingIds }
}

object Moods {
    fun of(features: AudioFeatures): Mood {
        val safe = features.sanitized()
        val v = safe.valence
        val e = safe.energy
        if (safe.hasModelScores) {
            val es = safe.energyScore
            val cs = safe.calmScore
            val label = safe.moodLabel
            when {
                label == "Energetic" || es >= 60 -> return Mood.ENERGETIC
                label == "Sad" && es < 55 -> return if (v < 0.45f) Mood.SAD else Mood.MELANCHOLIC
                cs >= 60 && es <= 30 -> return Mood.CALM
                es >= 50 && cs <= 45 && v >= 0.55f -> return Mood.UPLIFTING
            }
        }
        return when {
            v < 0.34f && e < 0.58f -> Mood.SAD
            v < 0.43f -> Mood.MELANCHOLIC
            e < 0.36f && v < 0.64f -> Mood.CALM
            v > 0.60f && e > 0.68f -> Mood.ENERGETIC
            v > 0.60f -> Mood.UPLIFTING
            e > 0.76f -> Mood.ENERGETIC
            else -> Mood.BALANCED
        }
    }

    fun summaryFor(valence: Float, energy: Float): String = when {
        valence < 0.38f && energy < 0.55f -> "Mostly sad & slow"
        valence < 0.45f -> "Mostly melancholic"
        energy < 0.40f -> "Mostly calm"
        valence > 0.60f && energy > 0.65f -> "Mostly happy & energetic"
        valence > 0.56f -> "Mostly uplifting"
        energy > 0.70f -> "Mostly high-energy"
        else -> "Balanced moods"
    }
}

/** Returns features that point at the mood the user chose manually. */
fun AudioFeatures.forMood(mood: Mood): AudioFeatures {
    val (v, e) = when (mood) {
        Mood.SAD -> 0.15f to 0.30f
        Mood.MELANCHOLIC -> 0.33f to 0.45f
        Mood.CALM -> 0.52f to 0.22f
        Mood.BALANCED -> 0.50f to 0.50f
        Mood.UPLIFTING -> 0.72f to 0.55f
        Mood.ENERGETIC -> 0.75f to 0.85f
    }
    return copy(valence = v, energy = e, source = "manual", analyzed = true)
}

enum class EventKind {
    PLAY,
    SKIP_EARLY,
    SKIP_LATE,
    COMPLETE
}

data class PlayEvent(
    val trackId: Long,
    val kind: EventKind,
    val positionMs: Long,
    val durationMs: Long,
    val timestampMs: Long
)

/**
 * A dislike that belongs to the mood the listener was in.
 * It is strong inside that mood and only a mild nudge in other moods, so a song
 * can still fit when the listener's mood changes later.
 * [mood] is a Mood name, or "ANY" for old global dislikes.
 */
data class MoodDislike(
    val trackId: Long,
    val mood: String,
    val timestampMs: Long
) {
    val moodGroup: Int?
        get() = runCatching { Mood.valueOf(mood).group }.getOrNull()

    fun matches(contextGroup: Int): Boolean = moodGroup == null || moodGroup == contextGroup
}

data class TemporaryLike(
    val trackId: Long,
    val createdAtMs: Long,
    val expiresAtMs: Long,
    /** How many times the heart was tapped for this song. Old likes count as 1. */
    val count: Int = 1
) {
    val isLoved: Boolean get() = expiresAtMs == Long.MAX_VALUE

    /** One more heart tap: same like, count one higher. */
    fun withTap(): TemporaryLike = copy(count = count + 1)

    fun isActive(nowMs: Long): Boolean = expiresAtMs > nowMs

    fun remainingDays(nowMs: Long): Int {
        val left = expiresAtMs - nowMs
        if (left <= 0L) return 0
        val days = (left + 86_399_000L) / 86_400_000L
        return days.coerceAtMost(Int.MAX_VALUE.toLong()).toInt()
    }
}

data class EqBand(val frequency: String, val name: String)

object EqualizerPresets {
    val bands: List<EqBand> = listOf(
        EqBand("60 Hz", "Bass"),
        EqBand("230 Hz", "Low"),
        EqBand("910 Hz", "Mid"),
        EqBand("3.6 kHz", "High"),
        EqBand("14 kHz", "Air")
    )

    val presets: Map<String, List<Float>> = linkedMapOf(
        "Flat" to listOf(0f, 0f, 0f, 0f, 0f),
        "Bass" to listOf(7f, 4f, 1f, 0f, 0f),
        "Vocal" to listOf(-2f, 0f, 4f, 3f, 1f),
        "Treble" to listOf(0f, 0f, 1f, 4f, 7f),
        "Rock" to listOf(5f, 2f, -1f, 2f, 5f),
        "Electronic" to listOf(6f, 2f, 0f, 3f, 6f),
        "Acoustic" to listOf(2f, 1f, 2f, 3f, 2f)
    )
}

/** Play order from the player button: normal list, shuffle, or repeat one song. */
enum class PlayMode {
    OFF,
    SHUFFLE,
    REPEAT_ONE;

    /** One tap moves on: off -> shuffle -> repeat one -> off. */
    fun next(): PlayMode = when (this) {
        OFF -> SHUFFLE
        SHUFFLE -> REPEAT_ONE
        REPEAT_ONE -> OFF
    }

    /** True when the mode changes playback (shuffle or repeat one). */
    val isActive: Boolean get() = this != OFF
}

/** Reads a saved mode name; an old or broken value falls back to the normal list. */
fun playModeFromName(name: String?): PlayMode =
    PlayMode.entries.firstOrNull { it.name == name } ?: PlayMode.OFF

/**
 * Pure rules for the three play modes. They have no Android types, so tests
 * check the three-state cycle, the shuffle order, and which song comes next
 * or before in each mode.
 */
object PlayModeRules {
    /**
     * Shuffle order for a queue of [size] songs: a random permutation where the
     * current song stays first. So the current song does not repeat right away,
     * and every other song in the queue plays before the shuffle ends.
     */
    fun shuffleOrder(size: Int, currentIndex: Int, random: Random = Random.Default): List<Int> {
        if (size <= 0) return emptyList()
        val current = currentIndex.coerceIn(0, size - 1)
        val rest = (0 until size).filter { it != current }.toMutableList()
        for (i in rest.lastIndex downTo 1) {
            val j = random.nextInt(i + 1)
            val swap = rest[i]
            rest[i] = rest[j]
            rest[j] = swap
        }
        return listOf(current) + rest
    }

    /**
     * Media indices in the order the queue page must show. In shuffle mode this
     * is the same order the player uses; otherwise it is the normal list order.
     * A missing or broken shuffle order falls back to the normal order.
     */
    fun visibleOrder(size: Int, mode: PlayMode, order: List<Int>): List<Int> {
        if (size <= 0) return emptyList()
        val normal = (0 until size).toList()
        if (mode != PlayMode.SHUFFLE) return normal
        if (order.size != size || order.toSet() != normal.toSet()) return normal
        return order
    }

    /** Media index for a row position in the visible queue, or null when out of range. */
    fun mediaIndexForVisiblePosition(
        size: Int,
        mode: PlayMode,
        order: List<Int>,
        position: Int
    ): Int? = visibleOrder(size, mode, order).getOrNull(position)

    /** Removes deleted media indices from a shuffle order and shifts the rest down. */
    fun removeFromShuffleOrder(order: List<Int>, removed: Set<Int>): List<Int> {
        if (removed.isEmpty()) return order
        return order
            .filter { it !in removed }
            .map { old -> old - removed.count { it < old } }
    }

    /** Keeps the existing shuffle order and places shuffled new songs after it. */
    fun appendToShuffleOrder(
        order: List<Int>,
        oldSize: Int,
        newSize: Int,
        random: Random = Random.Default
    ): List<Int> {
        if (newSize <= oldSize) return order
        val oldNormal = (0 until oldSize).toList()
        val base = if (oldSize == 0) {
            emptyList()
        } else if (order.size == oldSize && order.toSet() == oldNormal.toSet()) {
            order
        } else {
            return shuffleOrder(newSize, 0, random)
        }
        val added = (oldSize until newSize).toMutableList()
        for (i in added.lastIndex downTo 1) {
            val j = random.nextInt(i + 1)
            val swap = added[i]
            added[i] = added[j]
            added[j] = swap
        }
        return base + added
    }

    /** Index of the next song for the mode, or null when the queue has no next song. */
    fun nextIndex(mode: PlayMode, currentIndex: Int, size: Int, order: List<Int>): Int? {
        if (size <= 0) return null
        val current = currentIndex.coerceIn(0, size - 1)
        return when (mode) {
            PlayMode.REPEAT_ONE -> current
            PlayMode.OFF -> if (current < size - 1) current + 1 else null
            PlayMode.SHUFFLE -> {
                val pos = order.indexOf(current)
                if (pos in 0 until order.lastIndex) order[pos + 1] else null
            }
        }
    }

    /** Index of the previous song for the mode, or null when there is no previous song. */
    fun previousIndex(mode: PlayMode, currentIndex: Int, size: Int, order: List<Int>): Int? {
        if (size <= 0) return null
        val current = currentIndex.coerceIn(0, size - 1)
        return when (mode) {
            PlayMode.REPEAT_ONE -> current
            PlayMode.OFF -> if (current > 0) current - 1 else null
            PlayMode.SHUFFLE -> {
                val pos = order.indexOf(current)
                if (pos > 0) order[pos - 1] else null
            }
        }
    }
}

data class PlaybackSettings(
    val speed: Float = 1f,
    val pitchSemitones: Float = 0f,
    val eqGains: List<Float> = listOf(0f, 0f, 0f, 0f, 0f),
    val bassBoost: Float = 0f,
    val virtualizer: Float = 0f,
    /** Volume slider: 0..2 (0%..200%). Above 1.0 the extra level is a loudness boost. */
    val volume: Float = 1f,
    val preset: String = "Flat",
    /** Equalizer is off by default; the user turns it on from settings. */
    val eqEnabled: Boolean = false,
    /** Accent color key for the theme (see Theme.kt accent colors). */
    val accent: String = "green",
    /** When the mood was last reset. 0 means never. Listening before this counts little. */
    val moodResetAtMs: Long = 0L,
    /** Play order from the player button. Saved with the other settings. */
    val playMode: PlayMode = PlayMode.OFF,
    /** Vocal separation switch. Off means no separation work and normal playback. */
    val vocalSeparationEnabled: Boolean = false,
    /** Vocal slider: 0..1 (0%..100%). */
    val vocalGain: Float = 1f,
    /** Music (beat) slider: 0..1 (0%..100%). */
    val musicGain: Float = 1f,
    /** Whisper model key: base, small or medium. */
    val whisperModel: String = "base",
    /** Explicit lyrics language code: fa or en. No auto-detection. */
    val whisperLanguage: String = "fa"
) {
    val pitchFactor: Float get() = 2.0.pow(pitchSemitones / 12.0).toFloat()
    val isDefault: Boolean
        get() = speed == 1f && pitchSemitones == 0f && !eqEnabled &&
            bassBoost == 0f && virtualizer == 0f && volume == 1f

    fun withEqGains(gains: List<Float>): PlaybackSettings {
        val normalized = List(5) { i -> (gains.getOrElse(i) { 0f }).coerceIn(-12f, 12f) }
        val matchingPreset = EqualizerPresets.presets.entries
            .firstOrNull { (_, values) -> values.indices.all { normalized[it] == values[it] } }
            ?.key ?: "Custom"
        return copy(eqGains = normalized, preset = matchingPreset, eqEnabled = true)
    }
}

/**
 * Gain in millibels for the loudness booster above 100%. 100% and lower give 0.
 * 150% is about +3.5 dB and 200% is about +6 dB.
 */
fun loudnessBoostMb(volume: Float): Int {
    val v = volume.coerceIn(1f, 2f)
    if (v <= 1.0001f) return 0
    return ((20.0 * kotlin.math.log10(v.toDouble())) * 1000.0).toInt()
}

data class PlaylistEntry(
    val trackId: Long,
    val reason: String,
    val score: Float,
    val moodLabel: String,
    val isDiscovery: Boolean,
    val phase: String
)

data class MoodChip(val label: String, val percent: Int)

data class DailyMix(
    val dateIso: String,
    val title: String = "Daily Mix 1",
    val subtitle: String,
    val moodLabel: String,
    val moodChips: List<MoodChip> = emptyList(),
    val entries: List<PlaylistEntry> = emptyList(),
    val generatedAtMs: Long = 0L,
    val basedOnEvents: Int = 0,
    val analysisNote: String = "",
    /** The Mood the mix was built for, used to keep dislikes mood-local. */
    val moodContext: String = "",
    /** When the mix is shaped around one song, this is that song. */
    val seedTrackId: Long? = null
)

data class SimilarTrack(
    val trackId: Long,
    val score: Float,
    val reason: String
)

data class SearchResult(
    val tracks: List<Track>,
    val matchedMood: String? = null
)
