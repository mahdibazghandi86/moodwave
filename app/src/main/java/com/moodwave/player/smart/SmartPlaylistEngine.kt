package com.moodwave.player.smart

import com.moodwave.player.audio.HeuristicFeatures
import com.moodwave.player.model.AudioFeatures
import com.moodwave.player.model.DailyMix
import com.moodwave.player.model.EventKind
import com.moodwave.player.model.Mood
import com.moodwave.player.model.MoodChip
import com.moodwave.player.model.MoodDislike
import com.moodwave.player.model.Moods
import com.moodwave.player.model.PlayEvent
import com.moodwave.player.model.PlaylistEntry
import com.moodwave.player.model.SimilarTrack
import com.moodwave.player.model.TemporaryLike
import com.moodwave.player.model.Track
import java.util.Calendar
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.math.sqrt
import kotlin.math.tanh

/**
 * Builds a daily mix from local listening signals.
 *
 * Signals:
 *  - temporary likes (active likes count more than expired ones)
 *  - early skips (strong negative), late skips (mild negative), completions (positive)
 *  - recent plays (fatigue penalty)
 *
 * Diversity rules:
 *  - at most 2 songs per artist, even when the user loves that artist
 *  - at most 2 songs per album
 *  - a genre cap and no repeated artist/album next to each other
 *  - no more than 2 songs in a row from the same mood group
 */
object SmartPlaylistEngine {
    const val MAX_PER_ARTIST = 2
    const val MAX_PER_ALBUM = 2
    const val DEFAULT_SIZE = 25
    const val EXTEND_SIZE = 10
    const val TEMP_LIKE_DAYS = 7
    /** Number of recent songs in which an artist may not repeat (strict pass). */
    private const val ARTIST_WINDOW = 3
    private const val DAY_MS = 86_400_000.0
    /** Mood-local dislikes fade slowly, so a song can fit again weeks later. */
    private const val DISLIKE_HALF_LIFE_DAYS = 21.0
    private const val DISLIKE_STRONG_THRESHOLD = 0.20f
    /** Listening from before a mood reset counts this much in the mood. Taste is untouched. */
    internal const val PRE_RESET_WEIGHT = 0.15f

    private data class Profile(
        val affinity: Map<Long, Float>,
        val artistAffinity: Map<String, Float>,
        val centroid: FloatArray,
        val negativeCentroid: FloatArray?,
        val likedCentroid: FloatArray?,
        val favoriteGenres: Map<String, Float>,
        /** All tags (genre tags, custom tags and the mood label) of each song. */
        val tagsByTrackId: Map<Long, List<String>>,
        val recent24h: Map<Long, Int>,
        val recent72h: Map<Long, Int>,
        val lastEventKind: Map<Long, EventKind>,
        val completeCount: Map<Long, Int>,
        val playCount: Map<Long, Int>,
        val activeLikeIds: Set<Long>,
        val likedTracks: List<Track>,
        val artistSkipPenalty: Map<String, Float>,
        val daypartCentroid: FloatArray?,
        val eventCount: Int,
        val baseValence: Float,
        val baseEnergy: Float,
        val moodLabel: String,
        /** Moods the mix is built for; dislikes are strong only in this mood group. */
        val moodContext: Mood,
        val strongDislikedIds: Set<Long>,
        /** Songs in the favorites list (permanent heart). */
        val lovedIds: Set<Long>
    )

    fun generate(
        tracks: List<Track>,
        features: Map<Long, AudioFeatures>,
        events: List<PlayEvent>,
        likes: List<TemporaryLike>,
        nowMs: Long,
        dateIso: String,
        size: Int = DEFAULT_SIZE,
        seed: Long = dateIso.hashCode().toLong(),
        existing: List<PlaylistEntry> = emptyList(),
        excludeIds: Set<Long> = emptySet(),
        dislikes: List<MoodDislike> = emptyList(),
        seedTrack: Track? = null,
        tagOverrides: Map<Long, List<String>> = emptyMap(),
        moodResetAtMs: Long = 0L
    ): DailyMix {
        val tracksById = tracks.associateBy { it.id }
        val featureOf: (Track) -> AudioFeatures = { features[it.id] ?: HeuristicFeatures.fromTrack(it) }
        val profile = buildProfile(tracks, featureOf, events, likes, nowMs, dislikes, tagOverrides, moodResetAtMs)
        val selectedIds = HashSet<Long>()
        selectedIds.addAll(excludeIds)
        // Songs disliked in this mood are left out for now; dislikes from other moods only nudge the score.
        selectedIds.addAll(profile.strongDislikedIds)
        existing.forEach { selectedIds.add(it.trackId) }

        val artistCounts = HashMap<String, Int>()
        val albumCounts = HashMap<String, Int>()
        val genreCounts = HashMap<String, Int>()
        val lastArtists = ArrayDeque<String>()
        var lastAlbum: String? = null
        var lastMoodGroup: Int? = null
        var consecutiveMoodGroup = 0

        fun register(t: Track) {
            artistCounts.merge(t.artistKey, 1, Int::plus)
            albumCounts.merge(t.albumKey, 1, Int::plus)
            // Every tag of the song counts toward its tag cap, so a multi-tag song is capped by each tag.
            topicTagsOf(t, tagOverrides).forEach { tag -> genreCounts.merge(tag, 1, Int::plus) }
            lastArtists.addLast(t.artistKey)
            while (lastArtists.size > ARTIST_WINDOW) lastArtists.removeFirst()
            lastAlbum = t.albumKey
            val group = featureOf(t).mood.group
            if (lastMoodGroup == group) consecutiveMoodGroup++ else {
                lastMoodGroup = group
                consecutiveMoodGroup = 1
            }
        }
        existing.forEach { entry -> tracksById[entry.trackId]?.let(::register) }

        val seedVec = seedTrack?.let { vectorOf(featureOf(it)) }
        val seedTags = seedTrack?.let { topicTagsOf(it, tagOverrides).filter { tag -> tag != "Other" }.toSet() }
            ?.takeIf { it.isNotEmpty() }
        val anchor = if (existing.isEmpty()) {
            seedTrack?.takeIf {
                it.id in tracksById && it.id !in selectedIds && it.id !in profile.strongDislikedIds
            }
        } else null

        val totalSize = existing.size + size
        val maxPerGenre = max(3, ceil(totalSize * 0.20).toInt())
        val newEntries = ArrayList<PlaylistEntry>()

        if (anchor != null) {
            val f = featureOf(anchor)
            val score = scoreCandidate(
                track = anchor,
                f = f,
                profile = profile,
                phase = "Familiar",
                targetEnergy = profile.baseEnergy,
                targetValence = profile.baseValence,
                seed = seed,
                seedVec = seedVec,
                seedTags = seedTags
            ) + 0.5f
            newEntries.add(
                PlaylistEntry(
                    trackId = anchor.id,
                    reason = "The song you picked as the start",
                    score = score,
                    moodLabel = f.mood.label,
                    isDiscovery = false,
                    phase = "Familiar"
                )
            )
            selectedIds.add(anchor.id)
            register(anchor)
        }

        for (pos in 0 until size) {
            if (newEntries.size >= size) break
            val progress = if (totalSize <= 1) 0f else (existing.size + pos).toFloat() / (totalSize - 1).coerceAtLeast(1)
            val phase = when {
                progress < 0.25f -> "Familiar"
                progress < 0.75f -> "Discovery"
                else -> "Wind-down"
            }
            val targetEnergy = (profile.baseEnergy + 0.10f * sin(Math.PI * progress).toFloat() - 0.06f * progress)
                .coerceIn(0.12f, 0.92f)
            val targetValence = (profile.baseValence + 0.05f * sin(Math.PI * progress).toFloat() - 0.03f * progress)
                .coerceIn(0.08f, 0.92f)

            val candidates = tracks.filter { it.id !in selectedIds }
            if (candidates.isEmpty()) break

            fun allowed(t: Track, strict: Boolean): Boolean {
                val artist = t.artistKey
                if ((artistCounts[artist] ?: 0) >= MAX_PER_ARTIST) return false
                if (lastArtists.isNotEmpty() && lastArtists.last() == artist) return false
                if (!strict) return true
                if (lastArtists.size >= ARTIST_WINDOW && lastArtists.first() == artist) return false
                if ((albumCounts[t.albumKey] ?: 0) >= MAX_PER_ALBUM) return false
                if (t.albumKey == lastAlbum) return false
                if (topicTagsOf(t, tagOverrides).any { (genreCounts[it] ?: 0) >= maxPerGenre }) return false
                val group = featureOf(t).mood.group
                if (lastMoodGroup == group && consecutiveMoodGroup >= 2) return false
                return true
            }

            var pool = candidates.filter { allowed(it, strict = true) }
            if (pool.isEmpty()) pool = candidates.filter { allowed(it, strict = false) }
            if (pool.isEmpty()) break

            var bestTrack: Track? = null
            var bestScore = Float.NEGATIVE_INFINITY
            for (t in pool) {
                val f = featureOf(t)
                val score = scoreCandidate(
                    track = t,
                    f = f,
                    profile = profile,
                    phase = phase,
                    targetEnergy = targetEnergy,
                    targetValence = targetValence,
                    seed = seed,
                    seedVec = seedVec,
                    seedTags = seedTags
                )
                if (score > bestScore || (score == bestScore && bestTrack != null && t.id < bestTrack.id)) {
                    bestScore = score
                    bestTrack = t
                }
            }
            val chosen = bestTrack ?: break
            val chosenFeatures = featureOf(chosen)
            val reason = reasonFor(
                track = chosen,
                f = chosenFeatures,
                profile = profile,
                phase = phase,
                targetEnergy = targetEnergy,
                featureOf = featureOf
            )
            val isDiscovery = (profile.playCount[chosen.id] ?: 0) == 0 &&
                (profile.artistAffinity[chosen.artistKey] ?: 0f) <= 0.1f
            val entry = PlaylistEntry(
                trackId = chosen.id,
                reason = reason,
                score = bestScore,
                moodLabel = chosenFeatures.mood.label,
                isDiscovery = isDiscovery,
                phase = phase
            )
            newEntries.add(entry)
            selectedIds.add(chosen.id)
            register(chosen)
        }

        val allEntries = existing + newEntries
        val moodCounts = allEntries.groupingBy { it.moodLabel }.eachCount()
        val chips = moodCounts.entries
            .sortedWith(compareByDescending<Map.Entry<String, Int>> { it.value }.thenBy { it.key })
            .take(3)
            .map { MoodChip(it.key, (it.value * 100f / allEntries.size.coerceAtLeast(1)).roundToInt()) }

        val hasSignals = profile.eventCount > 0 || profile.activeLikeIds.isNotEmpty()
        val subtitle = when {
            allEntries.isEmpty() -> "Add some music to build your mix"
            !hasSignals -> "${allEntries.size} songs · max 2 per artist · learns as you listen"
            else -> "${allEntries.size} songs · max 2 per artist · ${profile.moodLabel.lowercase()}"
        }
        val analysisNote = when {
            features.values.any { it.analyzed } -> "Mood estimated from audio analysis + your listening"
            else -> "Mood estimated from title, genre + your listening"
        }

        return DailyMix(
            dateIso = dateIso,
            title = "Daily Mix 1",
            subtitle = subtitle,
            moodLabel = profile.moodLabel,
            moodChips = chips,
            entries = allEntries,
            generatedAtMs = nowMs,
            basedOnEvents = profile.eventCount + profile.activeLikeIds.size,
            analysisNote = analysisNote,
            moodContext = profile.moodContext.name,
            seedTrackId = anchor?.id
        )
    }

    fun extend(
        current: DailyMix,
        tracks: List<Track>,
        features: Map<Long, AudioFeatures>,
        events: List<PlayEvent>,
        likes: List<TemporaryLike>,
        nowMs: Long,
        count: Int = EXTEND_SIZE,
        excludeIds: Set<Long> = emptySet(),
        dislikes: List<MoodDislike> = emptyList(),
        tagOverrides: Map<Long, List<String>> = emptyMap(),
        moodResetAtMs: Long = 0L
    ): DailyMix {
        val existingIds = current.entries.map { it.trackId }.toSet()
        val extended = generate(
            tracks = tracks,
            features = features,
            events = events,
            likes = likes,
            nowMs = nowMs,
            dateIso = current.dateIso,
            size = count,
            seed = current.dateIso.hashCode().toLong() + current.entries.size * 31L,
            existing = current.entries,
            excludeIds = existingIds + excludeIds,
            dislikes = dislikes,
            tagOverrides = tagOverrides,
            moodResetAtMs = moodResetAtMs
        )
        return current.copy(
            entries = extended.entries,
            subtitle = extended.subtitle,
            moodChips = extended.moodChips,
            generatedAtMs = nowMs,
            basedOnEvents = extended.basedOnEvents,
            analysisNote = extended.analysisNote,
            moodContext = extended.moodContext
        )
    }

    fun similarTracks(
        seedTrack: Track,
        tracks: List<Track>,
        features: Map<Long, AudioFeatures>,
        limit: Int = 6,
        excludeIds: Set<Long> = emptySet(),
        dislikes: List<MoodDislike> = emptyList(),
        nowMs: Long = System.currentTimeMillis(),
        tagOverrides: Map<Long, List<String>> = emptyMap()
    ): List<SimilarTrack> {
        val featureOf: (Track) -> AudioFeatures = { features[it.id] ?: HeuristicFeatures.fromTrack(it) }
        val seedFeatures = featureOf(seedTrack)
        val seedGenreTags = seedTrack.genreKeys.filter { it != "Other" }.toSet()
        val seedExtraTags = (tagOverrides[seedTrack.id] ?: emptyList()).toSet()
        val contextGroup = seedFeatures.mood.group
        val strongDisliked = dislikes
            .filter { isStrongDislike(it, contextGroup, nowMs) }
            .map { it.trackId }
            .toSet()
        val candidates = tracks.asSequence()
            .filter { it.id != seedTrack.id && it.id !in excludeIds && it.id !in strongDisliked }
            .map { t ->
                val f = featureOf(t)
                val sim = weightedSimilarity(seedFeatures, f)
                val sharedGenre = t.genreKeys.any { it != "Other" && it in seedGenreTags }
                val sharedTag = sharedGenre || (tagOverrides[t.id] ?: emptyList()).any { it in seedExtraTags }
                val sameArtist = t.artistKey == seedTrack.artistKey
                val sameMood = f.mood.group == seedFeatures.mood.group
                val score = sim + (if (sharedTag) 0.12f else 0f) + (if (sameArtist) 0.04f else 0f) +
                    (if (sameMood) 0.05f else 0f)
                val reason = when {
                    sharedGenre && sim >= 0.80f -> "Same genre · similar mood"
                    sim >= 0.86f -> "Very similar sound"
                    sharedGenre -> "Same genre"
                    sharedTag -> "Shares a tag"
                    abs(seedFeatures.valence - f.valence) <= 0.10f -> "Similar mood"
                    else -> "Close in tempo & energy"
                }
                Triple(t, score, reason)
            }
            .sortedWith(compareByDescending<Triple<Track, Float, String>> { it.second }.thenBy { it.first.id })
            .toList()

        val result = ArrayList<SimilarTrack>()
        val artistCounts = HashMap<String, Int>()
        for ((t, score, reason) in candidates) {
            if (result.size >= limit) break
            if ((artistCounts[t.artistKey] ?: 0) >= 1) continue
            artistCounts.merge(t.artistKey, 1, Int::plus)
            result.add(SimilarTrack(t.id, score, reason))
        }
        // If the library is small, allow a second song from an artist but never fill with one artist.
        if (result.size < limit) {
            val chosen = result.map { it.trackId }.toSet()
            for ((t, score, reason) in candidates) {
                if (result.size >= limit) break
                if (t.id in chosen) continue
                if ((artistCounts[t.artistKey] ?: 0) >= 2) continue
                artistCounts.merge(t.artistKey, 1, Int::plus)
                result.add(SimilarTrack(t.id, score, reason))
            }
        }
        return result
    }

    /**
     * How much to trust a song's sound numbers. Real audio analysis counts
     * fully; a metadata guess (heuristic or not analyzed) counts less, so a
     * guess cannot pull the taste profile or the mix by itself.
     */
    internal fun confidenceWeight(f: AudioFeatures): Float =
        if (f.analyzed && (f.source == "audio" || f.source == "manual" || f.source.startsWith("model"))) 1f else 0.45f

    /**
     * How much the mix trusts a song's sound numbers. Songs with model scores
     * count fully. Songs with only the old audio analysis count less, so they
     * cannot pull the mix as hard until the model reaches them.
     */
    internal fun modelWeight(f: AudioFeatures): Float = when {
        f.hasModelScores || (f.analyzed && (f.source == "manual" || f.source.startsWith("model"))) -> 1f
        f.analyzed && f.source == "audio" -> 0.70f
        else -> 0.45f
    }

    /** Energy used by the mix: model score first when it exists. */
    internal fun effectiveEnergy(f: AudioFeatures): Float =
        if (f.hasModelScores) {
            (0.70f * (f.energyScore / 100f) + 0.30f * f.energy).coerceIn(0f, 1f)
        } else f.energy.coerceIn(0f, 1f)

    /** Sound vector with model energy and calm scores in place when they exist. */
    internal fun vectorOf(f: AudioFeatures): FloatArray {
        val v = f.vector()
        if (f.hasModelScores) {
            v[1] = effectiveEnergy(f)
            v[4] = (0.70f * (f.calmScore / 100f) + 0.30f * f.acousticness).coerceIn(0f, 1f)
        }
        return v
    }

    fun weightedSimilarity(a: AudioFeatures, b: AudioFeatures): Float {
        val va = vectorOf(a)
        val vb = vectorOf(b)
        val weights = floatArrayOf(1.2f, 1.0f, 0.8f, 0.7f, 0.6f, 0.6f)
        var sum = 0f
        var weightSum = 0f
        for (i in va.indices) {
            val d = va[i] - vb[i]
            sum += weights[i] * d * d
            weightSum += weights[i]
        }
        val distance = sqrt(sum / weightSum)
        val similarity = (1f - distance).coerceIn(0f, 1f)
        val trust = 0.70f + 0.30f * min(modelWeight(a), modelWeight(b))
        return similarity * trust
    }

    private fun buildProfile(
        tracks: List<Track>,
        featureOf: (Track) -> AudioFeatures,
        events: List<PlayEvent>,
        likes: List<TemporaryLike>,
        nowMs: Long,
        dislikes: List<MoodDislike> = emptyList(),
        tagOverrides: Map<Long, List<String>> = emptyMap(),
        moodResetAtMs: Long = 0L
    ): Profile {
        val affinity = HashMap<Long, Float>()
        val lastEventKind = HashMap<Long, EventKind>()
        val lastEventTime = HashMap<Long, Long>()
        val completeCount = HashMap<Long, Int>()
        val playCount = HashMap<Long, Int>()
        val recent24h = HashMap<Long, Int>()
        val recent72h = HashMap<Long, Int>()
        val artistSkipPenalty = HashMap<String, Float>()
        val tracksById = tracks.associateBy { it.id }
        val currentDaypart = daypartOf(nowMs)
        val daypartWeights = HashMap<Long, Float>()
        // Mood-only weights: listening from before a reset counts 0.15x here.
        // The taste affinity above keeps full weight; reset only clears mood.
        val moodWeights = HashMap<Long, Float>()
        var postResetMoodWeight = 0f

        for (event in events) {
            val ageDays = ((nowMs - event.timestampMs).coerceAtLeast(0L)) / DAY_MS
            if (ageDays > 120.0) continue
            val recency = exp(-ageDays / 30.0).toFloat()
            // How far into the song the listener got (0 = start, 1 = end).
            val ratio = if (event.durationMs > 0L) {
                (event.positionMs.toFloat() / event.durationMs.toFloat()).coerceIn(0f, 1f)
            } else 0f
            val base = when (event.kind) {
                EventKind.PLAY -> 0.10f
                EventKind.COMPLETE -> 1.10f
                EventKind.SKIP_LATE -> -(0.15f + 0.45f * ratio)
                EventKind.SKIP_EARLY -> -(1.50f * (1f - ratio))
            }
            val delta = base * recency
            affinity[event.trackId] = (affinity[event.trackId] ?: 0f) + delta
            if (delta < 0f) {
                tracksById[event.trackId]?.let { t ->
                    artistSkipPenalty[t.artistKey] = (artistSkipPenalty[t.artistKey] ?: 0f) + delta
                }
            }
            if (delta > 0f && daypartOf(event.timestampMs) == currentDaypart) {
                daypartWeights[event.trackId] = (daypartWeights[event.trackId] ?: 0f) + delta
            }
            if (delta > 0f) {
                val beforeReset = moodResetAtMs > 0L && event.timestampMs < moodResetAtMs
                val moodScale = if (beforeReset) PRE_RESET_WEIGHT else 1f
                moodWeights[event.trackId] = (moodWeights[event.trackId] ?: 0f) + delta * moodScale
                if (!beforeReset) postResetMoodWeight += delta
            }
            if (event.kind == EventKind.PLAY) {
                playCount.merge(event.trackId, 1, Int::plus)
                if (ageDays <= 1.0) recent24h.merge(event.trackId, 1, Int::plus)
                if (ageDays <= 3.0) recent72h.merge(event.trackId, 1, Int::plus)
            }
            if (event.kind == EventKind.COMPLETE) completeCount.merge(event.trackId, 1, Int::plus)
            val previousTime = lastEventTime[event.trackId] ?: Long.MIN_VALUE
            if (event.timestampMs >= previousTime) {
                lastEventTime[event.trackId] = event.timestampMs
                lastEventKind[event.trackId] = event.kind
            }
        }

        // The most recent skip/complete is a strong signal about the current taste.
        for ((trackId, kind) in lastEventKind) {
            val extra = when (kind) {
                EventKind.SKIP_EARLY -> -0.80f
                EventKind.SKIP_LATE -> -0.15f
                EventKind.COMPLETE -> 0.40f
                EventKind.PLAY -> 0f
            }
            affinity[trackId] = (affinity[trackId] ?: 0f) + extra
        }

        val activeLikeIds = HashSet<Long>()
        val lovedIds = HashSet<Long>()
        for (like in likes) {
            if (like.isActive(nowMs)) {
                activeLikeIds.add(like.trackId)
                if (like.isLoved) {
                    lovedIds.add(like.trackId)
                    affinity[like.trackId] = (affinity[like.trackId] ?: 0f) + 2.6f
                } else {
                    val remaining = ((like.expiresAtMs - nowMs).coerceAtLeast(0L) / (TEMP_LIKE_DAYS * DAY_MS))
                        .coerceIn(0.0, 1.0).toFloat()
                    affinity[like.trackId] = (affinity[like.trackId] ?: 0f) + 2.2f * (0.60f + 0.40f * remaining)
                }
            } else {
                val expiredDays = ((nowMs - like.expiresAtMs).coerceAtLeast(0L)) / DAY_MS
                if (expiredDays <= 45.0) {
                    affinity[like.trackId] = (affinity[like.trackId] ?: 0f) + 0.15f * exp(-expiredDays / 14.0).toFloat()
                }
            }
        }

        val likedTracks = activeLikeIds.mapNotNull { tracksById[it] }
        val likedCentroid = if (likedTracks.isNotEmpty()) {
            averageVector(likedTracks.map { featureOf(it) })
        } else null

        // Taste centroid: positive-affinity songs plus a small prior from the whole library.
        val libraryAverage = averageVector(tracks.map { featureOf(it) })
        val positive = tracks.filter { (affinity[it.id] ?: 0f) > 0.05f }
        val centroid = if (positive.isEmpty()) {
            libraryAverage
        } else {
            val weighted = weightedAverageVector(
                positive.map { featureOf(it) to (affinity[it.id] ?: 0f) * modelWeight(featureOf(it)) }
            )
            blendVectors(weighted, libraryAverage, 0.80f)
        }

        // Time-of-day taste: what the listener enjoys at this hour shapes today's sound.
        val daypartTracks = tracks.filter { (daypartWeights[it.id] ?: 0f) > 0.20f }
        val daypartCentroid = if (daypartTracks.size >= 3) {
            weightedAverageVector(
                daypartTracks.map { featureOf(it) to (daypartWeights[it.id] ?: 0f) * modelWeight(featureOf(it)) }
            )
        } else null

        var baseValence = centroid[0]
        var baseEnergy = centroid[1]
        if (moodResetAtMs > 0L) {
            // After a reset the mood starts neutral (about 0.5 / 0.5) and only
            // listening after the reset shapes it. Likes, tags and long-term
            // taste above are untouched.
            val moodTracks = tracks.filter { (moodWeights[it.id] ?: 0f) > 0f }
            val neutral = floatArrayOf(0.5f, 0.5f, 0.55f, 0.5f, 0.25f, 0.5f)
            if (moodTracks.isEmpty() || postResetMoodWeight <= 0f) {
                // No listening after the reset yet: mood is exactly neutral.
                baseValence = neutral[0]
                baseEnergy = neutral[1]
            } else {
                val weighted = weightedAverageVector(
                    moodTracks.map { featureOf(it) to (moodWeights[it.id] ?: 0f) * modelWeight(featureOf(it)) }
                )
                val totalMoodWeight = moodTracks.sumOf { (moodWeights[it.id] ?: 0f).toDouble() }.toFloat()
                // Little listening yet -> stay close to neutral.
                val neutralShare = 1f / (1f + totalMoodWeight)
                val moodCentroid = blendVectors(weighted, neutral, 1f - neutralShare)
                baseValence = moodCentroid[0]
                baseEnergy = moodCentroid[1]
            }
        } else {
            if (likedCentroid != null) {
                baseValence = 0.70f * baseValence + 0.30f * likedCentroid[0]
                baseEnergy = 0.70f * baseEnergy + 0.30f * likedCentroid[1]
            }
            if (daypartCentroid != null) {
                baseValence = 0.75f * baseValence + 0.25f * daypartCentroid[0]
                baseEnergy = 0.75f * baseEnergy + 0.25f * daypartCentroid[1]
            }
        }
        baseValence = baseValence.coerceIn(0.05f, 0.95f)
        baseEnergy = baseEnergy.coerceIn(0.05f, 0.95f)

        // The mood the listener is in right now. Dislikes are strong only in this mood group.
        val moodContext = Moods.of(AudioFeatures.DEFAULT.copy(valence = baseValence, energy = baseEnergy))
        val strongDislikedIds = HashSet<Long>()
        for (d in dislikes) {
            // Dislikes from before a reset count little in the new mood; the song stays.
            val resetScale = if (moodResetAtMs > 0L && d.timestampMs < moodResetAtMs) PRE_RESET_WEIGHT else 1f
            val weight = dislikeWeight(d.timestampMs, nowMs) * resetScale
            if (weight < 0.03f) continue
            if (d.matches(moodContext.group) && weight >= DISLIKE_STRONG_THRESHOLD) {
                strongDislikedIds.add(d.trackId)
                affinity[d.trackId] = (affinity[d.trackId] ?: 0f) - 3.0f * weight
                tracksById[d.trackId]?.let { t ->
                    artistSkipPenalty[t.artistKey] = (artistSkipPenalty[t.artistKey] ?: 0f) - 0.60f * weight
                }
            } else {
                // Disliked in another mood: only a mild, short-lived nudge. The song stays in the pool.
                affinity[d.trackId] = (affinity[d.trackId] ?: 0f) - 0.45f * weight
            }
        }
        for (id in affinity.keys.toList()) {
            affinity[id] = affinity[id]!!.coerceIn(-4.5f, 4.5f)
        }

        val negative = tracks.filter { (affinity[it.id] ?: 0f) < -0.20f }
        val negativeCentroid = if (negative.isEmpty()) null else {
            weightedAverageVector(
                negative.map { featureOf(it) to -(affinity[it.id] ?: 0f) * modelWeight(featureOf(it)) }
            )
        }

        val artistAffinity = HashMap<String, Float>()
        val artistWeights = HashMap<String, Float>()
        for (t in tracks) {
            val a = affinity[t.id] ?: 0f
            if (a != 0f) {
                artistAffinity[t.artistKey] = (artistAffinity[t.artistKey] ?: 0f) + a
                artistWeights[t.artistKey] = (artistWeights[t.artistKey] ?: 0f) + 1f
            }
        }
        for (key in artistAffinity.keys.toList()) {
            artistAffinity[key] = ((artistAffinity[key] ?: 0f) / (artistWeights[key] ?: 1f)).coerceIn(-3f, 3f)
        }

        // Every tag of a song gets its affinity, so "Balanced + Rap" counts for both Rap and Balanced.
        val tagsByTrackId = tracks.associate { t -> t.id to tagsOf(t, featureOf(t), tagOverrides) }
        val genreScores = HashMap<String, Float>()
        for (t in tracks) {
            val a = (affinity[t.id] ?: 0f).coerceAtLeast(0f)
            if (a > 0f) tagsByTrackId[t.id].orEmpty().forEach { tag -> genreScores.merge(tag, a, Float::plus) }
        }
        val maxGenre = genreScores.values.maxOrNull() ?: 1f
        val favoriteGenres = genreScores.mapValues { (_, v) -> (v / maxGenre).coerceIn(0f, 1f) }

        return Profile(
            affinity = affinity,
            artistAffinity = artistAffinity,
            centroid = centroid,
            negativeCentroid = negativeCentroid,
            likedCentroid = likedCentroid,
            favoriteGenres = favoriteGenres,
            tagsByTrackId = tagsByTrackId,
            recent24h = recent24h,
            recent72h = recent72h,
            lastEventKind = lastEventKind,
            completeCount = completeCount,
            playCount = playCount,
            activeLikeIds = activeLikeIds,
            likedTracks = likedTracks,
            artistSkipPenalty = artistSkipPenalty,
            daypartCentroid = daypartCentroid,
            eventCount = events.size,
            baseValence = baseValence,
            baseEnergy = baseEnergy,
            moodLabel = Moods.summaryFor(baseValence, baseEnergy),
            moodContext = moodContext,
            strongDislikedIds = strongDislikedIds,
            lovedIds = lovedIds
        )
    }

    private fun scoreCandidate(
        track: Track,
        f: AudioFeatures,
        profile: Profile,
        phase: String,
        targetEnergy: Float,
        targetValence: Float,
        seed: Long,
        seedVec: FloatArray? = null,
        seedTags: Set<String>? = null
    ): Float {
        val tasteSim = cosine(vectorOf(f), profile.centroid)
        val negativeSim = profile.negativeCentroid?.let { cosine(vectorOf(f), it) } ?: 0f
        val affinity = profile.affinity[track.id] ?: 0f
        val affinityNorm = tanh(affinity / 2f)
        val plays = profile.playCount[track.id] ?: 0
        val novelty = if (plays == 0) 1f else 1f / (1f + plays * 0.6f)
        val artistAff = tanh((profile.artistAffinity[track.artistKey] ?: 0f) / 2f)
        val artistPenalty = tanh((profile.artistSkipPenalty[track.artistKey] ?: 0f) / 1.5f)
        val songEnergy = effectiveEnergy(f)
        val moodFit = (1f - abs(songEnergy - targetEnergy) * 1.15f - abs(f.valence - targetValence) * 0.55f)
            .coerceIn(0f, 1f)
        // A song can have several tags; the best matching tag drives the fit.
        val topicTags = profile.tagsByTrackId[track.id].orEmpty().filter { it != "Other" }
        val genreFit = topicTags.maxOfOrNull { profile.favoriteGenres[it] ?: 0f } ?: 0f
        val likeBonus = when {
            track.id in profile.lovedIds -> 0.30f
            track.id in profile.activeLikeIds -> 0.22f
            else -> 0f
        }

        val recent24 = profile.recent24h[track.id] ?: 0
        val recent72 = profile.recent72h[track.id] ?: 0
        val fatigue = 0.28f * recent24 + 0.08f * max(0, recent72 - recent24)

        val lastKind = profile.lastEventKind[track.id]
        val skipPenalty = when (lastKind) {
            EventKind.SKIP_EARLY -> 0.55f
            EventKind.SKIP_LATE -> 0.12f
            else -> 0f
        } + if (affinity < -0.5f) 0.25f else 0f

        val weights = when (phase) {
            "Familiar" -> floatArrayOf(0.34f, 0.30f, 0.08f, 0.16f, 0.08f, 0.04f)
            "Discovery" -> floatArrayOf(0.32f, 0.16f, 0.24f, 0.14f, 0.08f, 0.06f)
            else -> floatArrayOf(0.34f, 0.20f, 0.08f, 0.26f, 0.08f, 0.04f)
        }
        // A metadata guess counts less for taste fit and mood fit.
        val confidence = modelWeight(f)
        var score = weights[0] * tasteSim * confidence +
            weights[1] * affinityNorm +
            weights[2] * novelty +
            weights[3] * moodFit * (0.60f + 0.40f * confidence) +
            weights[4] * genreFit +
            weights[5] * artistAff
        score += likeBonus
        score -= 0.18f * negativeSim
        score -= fatigue
        score -= skipPenalty
        // Artists the user often skips early get pushed down as a group.
        score += 0.10f * artistPenalty
        // Blend the time-of-day taste into the score.
        profile.daypartCentroid?.let { dc ->
            val daySim = cosine(vectorOf(f), dc)
            score = score * 0.90f + 0.10f * daySim
        }
        if (phase == "Wind-down" && songEnergy > targetEnergy + 0.10f) {
            score -= 0.12f * (songEnergy - targetEnergy)
        }
        if (phase == "Discovery" && plays == 0 && (profile.artistAffinity[track.artistKey] ?: 0f) <= 0.1f) {
            score += 0.06f
        }
        // When the mix is built around one song, pull the sound toward it.
        if (seedVec != null) {
            val seedSim = cosine(vectorOf(f), seedVec)
            score = score * 0.68f + 0.32f * seedSim
            if (seedTags != null && topicTags.any { it in seedTags }) score += 0.06f
        }
        score += deterministicJitter(track.id, seed) * 0.10f
        return score
    }

    /** Genre tags plus custom tags of a song, without its mood label. */
    private fun topicTagsOf(track: Track, tagOverrides: Map<Long, List<String>>): List<String> =
        (track.genreKeys + (tagOverrides[track.id] ?: emptyList())).distinct()

    /** Every tag of a song: genre tags, custom tags and the mood label (for example Rap, Pop, Balanced). */
    private fun tagsOf(track: Track, f: AudioFeatures, tagOverrides: Map<Long, List<String>>): List<String> =
        (topicTagsOf(track, tagOverrides) + f.mood.label).distinct()

    private fun reasonFor(
        track: Track,
        f: AudioFeatures,
        profile: Profile,
        phase: String,
        targetEnergy: Float,
        featureOf: (Track) -> AudioFeatures
    ): String {
        if (track.id in profile.lovedIds) return "In your favorites"
        if (track.id in profile.activeLikeIds) return "You liked this for the week"
        val affinity = profile.affinity[track.id] ?: 0f
        val completes = profile.completeCount[track.id] ?: 0
        if (completes > 0 && affinity > 0.5f) return "You usually let this one finish"
        val favTopicTag = profile.tagsByTrackId[track.id].orEmpty()
            .filter { it != "Other" && it != f.mood.label }
            .maxByOrNull { profile.favoriteGenres[it] ?: 0f }
        if (favTopicTag != null && (profile.favoriteGenres[favTopicTag] ?: 0f) >= 0.55f &&
            (profile.eventCount > 0 || profile.activeLikeIds.isNotEmpty())
        ) return "Because you listen to $favTopicTag"
        if ((profile.playCount[track.id] ?: 0) == 0 &&
            (profile.artistAffinity[track.artistKey] ?: 0f) <= 0.1f
        ) return "A fresh pick from an artist you haven't played"

        val nearestLiked = profile.likedTracks
            .map { it to cosine(vectorOf(f), vectorOf(featureOf(it))) }
            .maxByOrNull { it.second }
        if (nearestLiked != null && nearestLiked.second >= 0.93f) {
            return "Sounds like ${nearestLiked.first.title}"
        }
        if (phase == "Wind-down" && effectiveEnergy(f) < targetEnergy) return "Eases the mix down"
        if (phase == "Discovery") return "A small discovery for today"
        if (f.mood.group == 0) return "Fits your ${profile.moodLabel.lowercase()} mood"
        if (f.mood.group == 2) return "Adds a little lift to your mix"
        return "Keeps your mix balanced"
    }

    private fun cosine(a: FloatArray, b: FloatArray): Float {
        var dot = 0f
        var na = 0f
        var nb = 0f
        for (i in a.indices) {
            dot += a[i] * b[i]
            na += a[i] * a[i]
            nb += b[i] * b[i]
        }
        val denom = sqrt(na * nb)
        return if (denom < 1e-9f) 0.5f else (dot / denom).coerceIn(0f, 1f)
    }

    private fun averageVector(features: List<AudioFeatures>): FloatArray {
        if (features.isEmpty()) return floatArrayOf(0.5f, 0.5f, 0.55f, 0.5f, 0.25f, 0.5f)
        val out = FloatArray(6)
        var total = 0f
        for (f in features) {
            val w = modelWeight(f)
            val v = vectorOf(f)
            for (i in out.indices) out[i] += v[i] * w
            total += w
        }
        if (total > 1e-9f) for (i in out.indices) out[i] /= total
        return out
    }

    private fun weightedAverageVector(items: List<Pair<AudioFeatures, Float>>): FloatArray {
        val out = FloatArray(6)
        var total = 0f
        for ((f, w) in items) {
            val v = vectorOf(f)
            for (i in out.indices) out[i] += v[i] * w
            total += w
        }
        if (total > 1e-9f) for (i in out.indices) out[i] /= total
        return out
    }

    private fun blendVectors(a: FloatArray, b: FloatArray, weightA: Float): FloatArray =
        FloatArray(a.size) { i -> a[i] * weightA + b[i] * (1f - weightA) }

    /** 0 = night (22-5), 1 = morning (5-11), 2 = day (11-17), 3 = evening (17-22). */
    private fun daypartOf(timestampMs: Long): Int {
        val hour = Calendar.getInstance().apply { timeInMillis = timestampMs }
            .get(Calendar.HOUR_OF_DAY)
        return when (hour) {
            in 5..10 -> 1
            in 11..16 -> 2
            in 17..21 -> 3
            else -> 0
        }
    }

    private fun dislikeWeight(timestampMs: Long, nowMs: Long): Float {
        val ageDays = ((nowMs - timestampMs).coerceAtLeast(0L)) / DAY_MS
        return exp(-ageDays / DISLIKE_HALF_LIFE_DAYS).toFloat()
    }

    private fun isStrongDislike(d: MoodDislike, contextGroup: Int, nowMs: Long): Boolean =
        d.matches(contextGroup) && dislikeWeight(d.timestampMs, nowMs) >= DISLIKE_STRONG_THRESHOLD

    private fun deterministicJitter(trackId: Long, seed: Long): Float {
        var x = trackId * 0x9E3779B97F4A7C15uL.toLong() + seed * 0xBF58476D1CE4E5B9uL.toLong()
        x = x xor (x ushr 30)
        x *= 0xBF58476D1CE4E5B9uL.toLong()
        x = x xor (x ushr 27)
        x *= 0x94D049BB133111EBuL.toLong()
        x = x xor (x ushr 31)
        return ((x ushr 40).toInt() and 0xFFFF) / 65535f - 0.5f
    }
}
