package com.moodwave.player

import com.moodwave.player.model.AudioFeatures
import com.moodwave.player.model.EventKind
import com.moodwave.player.model.Mood
import com.moodwave.player.model.MoodDislike
import com.moodwave.player.model.PlayEvent
import com.moodwave.player.model.TemporaryLike
import com.moodwave.player.model.Track
import com.moodwave.player.smart.SmartPlaylistEngine
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SmartPlaylistEngineTest {
    private val now = 1_800_000_000_000L

    private fun track(
        id: Long,
        artist: String,
        album: String = "Album ${id % 7}",
        genre: String = "Pop",
        title: String = "Song $id"
    ) = Track(
        id = id,
        title = title,
        artist = artist,
        album = album,
        albumId = id % 7,
        durationMs = 200_000L,
        genre = genre,
        year = 2020,
        trackNumber = (id % 10).toInt(),
        dateAddedSec = 1_700_000_000L,
        dateModifiedSec = 1_700_000_000L,
        uri = "content://media/external/audio/media/$id",
        albumArtUri = "",
        mimeType = "audio/mpeg"
    )

    private fun features(valence: Float, energy: Float, tempo: Float = 110f) = AudioFeatures(
        energy = energy,
        valence = valence,
        tempo = tempo,
        danceability = energy,
        acousticness = 1f - energy,
        brightness = valence,
        loudnessDb = -12f
    )

    private fun audioFeatures(valence: Float, energy: Float) = features(valence, energy).copy(
        analyzed = true,
        source = "audio"
    )

    private fun variedLibrary(count: Int): List<Track> =
        (1..count).map { i -> track(i.toLong(), "Artist $i") }

    private fun variedFeatures(tracks: List<Track>): Map<Long, AudioFeatures> =
        tracks.associate { t ->
            val v = ((t.id * 37) % 100) / 100f
            val e = ((t.id * 61) % 100) / 100f
            t.id to features(v, e)
        }

    @Test
    fun mixRespectsArtistAlbumAndAdjacencyRules() {
        val starTracks = (1..10).map { i -> track(i.toLong(), "Star", album = "Star Album ${i % 2}") }
        val others = (11..40).map { i -> track(i.toLong(), "Artist $i", album = "Album $i") }
        val tracks = starTracks + others
        val features = tracks.associate { it.id to features(0.5f, 0.5f) }

        val mix = SmartPlaylistEngine.generate(
            tracks = tracks,
            features = features,
            events = emptyList(),
            likes = emptyList(),
            nowMs = now,
            dateIso = "2026-12-18",
            size = 25,
            seed = 42L
        )

        assertEquals(25, mix.entries.size)
        val byId = tracks.associateBy { it.id }
        val artists = mix.entries.map { byId.getValue(it.trackId).artistKey }
        val albums = mix.entries.map { byId.getValue(it.trackId).albumKey }

        val artistCounts = artists.groupingBy { it }.eachCount()
        assertTrue(artistCounts.values.all { it <= SmartPlaylistEngine.MAX_PER_ARTIST })
        val albumCounts = albums.groupingBy { it }.eachCount()
        assertTrue(albumCounts.values.all { it <= SmartPlaylistEngine.MAX_PER_ALBUM })
        for (i in 1 until artists.size) {
            assertTrue("adjacent artists must differ", artists[i] != artists[i - 1])
        }
        assertEquals(mix.entries.size, mix.entries.map { it.trackId }.toSet().size)
    }

    @Test
    fun mixIncludesLikedSongsAndAvoidsEarlySkippedSongs() {
        val tracks = variedLibrary(40)
        val features = variedFeatures(tracks)
        val liked = tracks[0]
        val skipped = tracks[1]
        val likes = listOf(
            TemporaryLike(liked.id, now - 1_000L, now + 5 * 86_400_000L)
        )
        val events = listOf(
            PlayEvent(skipped.id, EventKind.PLAY, 0L, skipped.durationMs, now - 20_000L),
            PlayEvent(skipped.id, EventKind.SKIP_EARLY, 4_000L, skipped.durationMs, now - 18_000L),
            PlayEvent(liked.id, EventKind.PLAY, 0L, liked.durationMs, now - 16_000L),
            PlayEvent(liked.id, EventKind.COMPLETE, liked.durationMs, liked.durationMs, now - 14_000L)
        )

        val mix = SmartPlaylistEngine.generate(
            tracks = tracks,
            features = features,
            events = events,
            likes = likes,
            nowMs = now,
            dateIso = "2026-12-18",
            size = 10,
            seed = 7L
        )

        val ids = mix.entries.map { it.trackId }
        assertTrue("liked song should be in the mix", liked.id in ids)
        assertFalse("early skipped song should be avoided", skipped.id in ids)
        assertTrue(mix.entries.first { it.trackId == liked.id }.reason.contains("liked"))
        assertEquals(10, ids.size)
        assertTrue(mix.basedOnEvents > 0)
    }

    @Test
    fun extendKeepsExistingSongsAndAddsNewOnesWithoutBreakingCaps() {
        val tracks = variedLibrary(60)
        val features = variedFeatures(tracks)
        val first = SmartPlaylistEngine.generate(
            tracks = tracks,
            features = features,
            events = emptyList(),
            likes = emptyList(),
            nowMs = now,
            dateIso = "2026-12-18",
            size = 12,
            seed = 11L
        )
        val extended = SmartPlaylistEngine.extend(
            current = first,
            tracks = tracks,
            features = features,
            events = emptyList(),
            likes = emptyList(),
            nowMs = now,
            count = 10
        )
        assertTrue(extended.entries.size > first.entries.size)
        val ids = extended.entries.map { it.trackId }
        assertEquals(ids.size, ids.toSet().size)
        assertTrue(ids.take(first.entries.size) == first.entries.map { it.trackId })
        val byId = tracks.associateBy { it.id }
        val artists = extended.entries.map { byId.getValue(it.trackId).artistKey }
        assertTrue(artists.groupingBy { it }.eachCount().values.all { it <= SmartPlaylistEngine.MAX_PER_ARTIST })
        for (i in 1 until artists.size) {
            assertTrue(artists[i] != artists[i - 1])
        }
    }

    @Test
    fun similarTracksPrefersTheSameMood() {
        val seed = track(1, "Artist 1")
        val sadTracks = (2L..5L).map { id -> track(id, "Sad Artist $id", genre = "Acoustic") }
        val happyTracks = (6L..12L).map { id -> track(id, "Happy Artist $id", genre = "Dance") }
        val tracks = listOf(seed) + sadTracks + happyTracks
        val features = buildMap {
            put(seed.id, features(0.12f, 0.22f, 70f))
            sadTracks.forEach { put(it.id, features(0.18f, 0.28f, 75f)) }
            happyTracks.forEach { put(it.id, features(0.92f, 0.88f, 140f)) }
        }

        val similar = SmartPlaylistEngine.similarTracks(
            seedTrack = seed,
            tracks = tracks,
            features = features,
            limit = 4
        )

        assertEquals(4, similar.size)
        val sadIds = sadTracks.map { it.id }.toSet()
        assertEquals(sadIds, similar.map { it.trackId }.toSet())
        // Guessed features count a little less, so raw scores are a bit lower.
        assertTrue(similar.all { it.score > 0.7f })
    }

    private fun sameSoundLibrary(count: Int): List<Track> =
        (1..count).map { i -> track(i.toLong(), "Artist $i", genre = "Genre $i") }

    @Test
    fun dislikeIsStrongOnlyInsideItsOwnMoodGroup() {
        val tracks = sameSoundLibrary(10)
        val features = tracks.associate { it.id to features(0.5f, 0.5f) }
        val disliked = tracks[3]
        // Neutral sound puts the mix in the BALANCED mood group.
        val otherMood = SmartPlaylistEngine.generate(
            tracks = tracks,
            features = features,
            events = emptyList(),
            likes = emptyList(),
            nowMs = now,
            dateIso = "2026-12-18",
            size = 10,
            seed = 3L,
            dislikes = listOf(MoodDislike(disliked.id, Mood.SAD.name, now - 1_000L))
        )
        assertTrue("a dislike from another mood must not ban the song", otherMood.entries.any { it.trackId == disliked.id })

        val sameMood = SmartPlaylistEngine.generate(
            tracks = tracks,
            features = features,
            events = emptyList(),
            likes = emptyList(),
            nowMs = now,
            dateIso = "2026-12-18",
            size = 10,
            seed = 3L,
            dislikes = listOf(MoodDislike(disliked.id, Mood.BALANCED.name, now - 1_000L))
        )
        assertFalse("a dislike in this mood removes the song from the mix", sameMood.entries.any { it.trackId == disliked.id })
        assertTrue(otherMood.moodContext.isNotBlank())
    }

    @Test
    fun seedTrackStartsTheRebuiltMix() {
        val tracks = sameSoundLibrary(20)
        val features = tracks.associate { it.id to features(0.5f, 0.5f) }
        val chosen = tracks[7]
        val mix = SmartPlaylistEngine.generate(
            tracks = tracks,
            features = features,
            events = emptyList(),
            likes = emptyList(),
            nowMs = now,
            dateIso = "2026-12-18",
            size = 10,
            seed = 9L,
            seedTrack = chosen
        )
        assertEquals(chosen.id, mix.entries.first().trackId)
        assertEquals(chosen.id, mix.seedTrackId)
        assertEquals(10, mix.entries.size)
        assertEquals(mix.entries.size, mix.entries.map { it.trackId }.toSet().size)
    }

    @Test
    fun smartMixFromCurrentSongStartsWithThatSong() {
        // The player button rebuilds the mix with the playing song as seed.
        val tracks = variedLibrary(40)
        val features = variedFeatures(tracks)
        val current = tracks[13]
        val mix = SmartPlaylistEngine.generate(
            tracks = tracks,
            features = features,
            events = emptyList(),
            likes = emptyList(),
            nowMs = now,
            dateIso = "2026-12-18",
            size = 15,
            seed = 31L,
            seedTrack = current
        )
        // The current song is the first song of the new mix.
        assertEquals(current.id, mix.entries.first().trackId)
        assertEquals(current.id, mix.seedTrackId)
        assertTrue(mix.entries.isNotEmpty())
        assertEquals(mix.entries.size, mix.entries.map { it.trackId }.toSet().size)
        // Tapping the button again while the smart mix is active rebuilds
        // around the same song, so the start stays the same.
        val rebuilt = SmartPlaylistEngine.generate(
            tracks = tracks,
            features = features,
            events = emptyList(),
            likes = emptyList(),
            nowMs = now,
            dateIso = "2026-12-18",
            size = 15,
            seed = 31L,
            seedTrack = current
        )
        assertEquals(current.id, rebuilt.entries.first().trackId)
        assertEquals(mix.entries.map { it.trackId }, rebuilt.entries.map { it.trackId })
    }

    @Test
    fun aSongCanHaveSeveralGenreTags() {
        val multi = track(1, "Artist 1", genre = "Rap; Pop, pop")
        assertEquals(listOf("Rap", "Pop"), multi.genreKeys)
        assertEquals("Rap", multi.genreKey)
        assertEquals(listOf("Rap", "Pop"), Track.normalizeTags("rap / POP | "))
        assertEquals(listOf("Other"), Track.normalizeTags("<unknown>").ifEmpty { listOf("Other") })
    }

    @Test
    fun smartMixUsesCustomTagsAndCapsSharedTags() {
        // Same sound and artist rotation, so only the tags tell the songs apart.
        val rapOnly = (1..10).map { i -> track(i.toLong(), "Artist $i", album = "Album $i", genre = "Other") }
        val otherGenres = listOf("Pop", "Rock", "Jazz", "House", "Latin")
        val popTracks = (11..35).map { i ->
            track(i.toLong(), "Artist $i", album = "Album $i", genre = otherGenres[i % otherGenres.size])
        }
        val tracks = rapOnly + popTracks
        // Mixed moods, so the strict pass (and its tag cap) applies.
        val features = tracks.associate { t ->
            t.id to features(0.2f + (t.id % 5) * 0.15f, 0.2f + ((t.id * 3) % 5) * 0.15f)
        }
        val customTags = rapOnly.associate { it.id to listOf("Rap") }
        val liked = rapOnly.first()
        val likes = listOf(TemporaryLike(liked.id, now - 1_000L, now + 5 * 86_400_000L))

        val mix = SmartPlaylistEngine.generate(
            tracks = tracks,
            features = features,
            events = emptyList(),
            likes = likes,
            nowMs = now,
            dateIso = "2026-12-18",
            size = 25,
            seed = 5L,
            tagOverrides = customTags
        )

        val ids = mix.entries.map { it.trackId }
        assertTrue(liked.id in ids)
        // Other songs that share the Rap tag are picked for that tag.
        assertTrue(mix.entries.any { it.trackId in ids && it.reason.contains("Rap") })
        val otherRap = rapOnly.drop(1).firstOrNull { it.id in ids }
        assertTrue("another Rap-tagged song should be in the mix", otherRap != null)
        assertEquals("Because you listen to Rap", mix.entries.first { it.trackId == otherRap!!.id }.reason)
        // The Rap tag cap is respected even though each song also has the Other tag.
        val rapCount = rapOnly.count { it.id in ids }
        assertTrue("Rap tag cap: $rapCount", rapCount <= 5)
    }

    @Test
    fun guessedFeaturesCountLessThanAnalyzedFeatures() {
        val guessed = features(0.8f, 0.8f)
        val analyzed = audioFeatures(0.8f, 0.8f)
        assertTrue(SmartPlaylistEngine.confidenceWeight(analyzed) > SmartPlaylistEngine.confidenceWeight(guessed))
        assertEquals(1f, SmartPlaylistEngine.confidenceWeight(analyzed), 0.001f)
        assertTrue(
            SmartPlaylistEngine.weightedSimilarity(analyzed, analyzed) >
                SmartPlaylistEngine.weightedSimilarity(guessed, guessed)
        )
        // A failed decode (heuristic-failed, not analyzed) also counts less.
        val failed = guessed.copy(source = "heuristic-failed")
        assertTrue(SmartPlaylistEngine.confidenceWeight(failed) < 1f)
    }

    @Test
    fun analyzedSongIsPickedBeforeAnIdenticalGuessedSong() {
        val liked = track(1, "Artist 1")
        val analyzedCandidate = track(2, "Artist 2")
        val guessedCandidate = track(3, "Artist 3")
        val fillers = (4L..24L).map { id -> track(id, "Artist $id") }
        val tracks = listOf(liked, analyzedCandidate, guessedCandidate) + fillers
        val featureMap = buildMap {
            put(liked.id, audioFeatures(0.9f, 0.9f))
            put(analyzedCandidate.id, audioFeatures(0.9f, 0.9f))
            put(guessedCandidate.id, features(0.9f, 0.9f))
            fillers.forEach { put(it.id, features(0.5f, 0.5f)) }
        }
        val likes = listOf(TemporaryLike(liked.id, now - 1_000L, now + 5 * 86_400_000L))

        val mix = SmartPlaylistEngine.generate(
            tracks = tracks,
            features = featureMap,
            events = emptyList(),
            likes = likes,
            nowMs = now,
            dateIso = "2026-12-18",
            size = 5,
            seed = 13L
        )

        val ids = mix.entries.map { it.trackId }
        assertTrue(liked.id in ids)
        val analyzedPos = ids.indexOf(analyzedCandidate.id)
        val guessedPos = ids.indexOf(guessedCandidate.id)
        assertTrue("analyzed song must be in the mix", analyzedPos >= 0)
        assertTrue(
            "analyzed song ($analyzedPos) should come before guessed song ($guessedPos)",
            guessedPos < 0 || analyzedPos < guessedPos
        )
    }

    @Test
    fun moodResetReturnsMoodToNeutralButKeepsTasteAndLikes() {
        val tracks = variedLibrary(40)
        val features = tracks.associate { it.id to features(0.1f, 0.2f) }
        val sadSong = tracks[0]
        val preReset = now - 10L * 86_400_000L
        val resetAt = now - 1L * 86_400_000L
        val sadEvents = listOf(
            PlayEvent(sadSong.id, EventKind.COMPLETE, sadSong.durationMs, sadSong.durationMs, preReset),
            PlayEvent(tracks[1].id, EventKind.COMPLETE, sadSong.durationMs, sadSong.durationMs, preReset)
        )
        // Without a reset the sad listening rules the mood.
        val beforeReset = SmartPlaylistEngine.generate(
            tracks = tracks,
            features = features,
            events = sadEvents,
            likes = emptyList(),
            nowMs = now,
            dateIso = "2026-12-18",
            size = 10,
            seed = 21L
        )
        assertEquals("Mostly sad & slow", beforeReset.moodLabel)

        // A loved song is taste. A reset must not drop it.
        val lovedSong = tracks[5]
        val loves = listOf(TemporaryLike(lovedSong.id, preReset, Long.MAX_VALUE))
        val afterReset = SmartPlaylistEngine.generate(
            tracks = tracks,
            features = features,
            events = sadEvents,
            likes = loves,
            nowMs = now,
            dateIso = "2026-12-18",
            size = 10,
            seed = 21L,
            moodResetAtMs = resetAt
        )
        assertEquals("Balanced moods", afterReset.moodLabel)
        val ids = afterReset.entries.map { it.trackId }
        assertTrue("loved song stays in the mix after a reset", lovedSong.id in ids)
        assertTrue(
            afterReset.entries.first { it.trackId == lovedSong.id }.reason.contains("favorites")
        )
        assertEquals(10, ids.size)
        assertEquals(ids.size, ids.toSet().size)
    }

    @Test
    fun listeningAfterResetShapesTheNewMood() {
        val tracks = variedLibrary(40)
        val featureMap = tracks.associate { t ->
            if (t.id <= 4L) t.id to features(0.9f, 0.85f) else t.id to features(0.1f, 0.2f)
        }
        val preReset = now - 10L * 86_400_000L
        val resetAt = now - 1L * 86_400_000L
        val events = ArrayList<PlayEvent>()
        // Old sad listening only.
        events.add(PlayEvent(6L, EventKind.COMPLETE, 200_000L, 200_000L, preReset))
        // New happy listening after the reset.
        for (id in 1L..4L) {
            events.add(PlayEvent(id, EventKind.COMPLETE, 200_000L, 200_000L, resetAt + 1_000L * id))
        }
        val mix = SmartPlaylistEngine.generate(
            tracks = tracks,
            features = featureMap,
            events = events,
            likes = emptyList(),
            nowMs = now,
            dateIso = "2026-12-18",
            size = 10,
            seed = 22L,
            moodResetAtMs = resetAt
        )
        assertTrue(
            "new mood should follow post-reset listening, was ${mix.moodLabel}",
            mix.moodLabel == "Mostly happy & energetic" || mix.moodLabel == "Mostly uplifting"
        )
    }

    @Test
    fun dislikeFromBeforeResetDoesNotBanTheSong() {
        val tracks = sameSoundLibrary(10)
        val features = tracks.associate { it.id to features(0.5f, 0.5f) }
        val disliked = tracks[3]
        val mix = SmartPlaylistEngine.generate(
            tracks = tracks,
            features = features,
            events = emptyList(),
            likes = emptyList(),
            nowMs = now,
            dateIso = "2026-12-18",
            size = 10,
            seed = 3L,
            dislikes = listOf(MoodDislike(disliked.id, Mood.BALANCED.name, now - 10L * 86_400_000L)),
            moodResetAtMs = now - 1L * 86_400_000L
        )
        assertTrue("a pre-reset dislike must not ban the song", mix.entries.any { it.trackId == disliked.id })
        assertEquals(10, mix.entries.size)
    }

    @Test
    fun heartTapCountGoesUpAndOldLikesCountAsOne() {
        val oldLike = TemporaryLike(1L, now - 1_000L, Long.MAX_VALUE)
        assertEquals(1, oldLike.count)
        val tapped = oldLike.withTap().withTap()
        assertEquals(3, tapped.count)
        assertEquals(oldLike.trackId, tapped.trackId)
        assertTrue(tapped.isLoved)
        // The engine still treats a counted like like any other like.
        val tracks = variedLibrary(40)
        val features = variedFeatures(tracks)
        val liked = tracks[0]
        val mix = SmartPlaylistEngine.generate(
            tracks = tracks,
            features = features,
            events = emptyList(),
            likes = listOf(TemporaryLike(liked.id, now - 1_000L, Long.MAX_VALUE, count = 7)),
            nowMs = now,
            dateIso = "2026-12-18",
            size = 10,
            seed = 23L
        )
        assertTrue(liked.id in mix.entries.map { it.trackId })
    }

    @Test
    fun editedTagsCountLikeManualTagsInTheMix() {
        // Tags saved through the edit sheet are passed exactly like manual tags.
        val rapOnly = (1..10).map { i -> track(i.toLong(), "Artist $i", album = "Album $i", genre = "Other") }
        val otherGenres = listOf("Pop", "Rock", "Jazz", "House", "Latin")
        val popTracks = (11..35).map { i ->
            track(i.toLong(), "Artist $i", album = "Album $i", genre = otherGenres[i % otherGenres.size])
        }
        val tracks = rapOnly + popTracks
        val features = tracks.associate { t ->
            t.id to features(0.2f + (t.id % 5) * 0.15f, 0.2f + ((t.id * 3) % 5) * 0.15f)
        }
        val editTags = rapOnly.associate { it.id to listOf("Rap") }
        val liked = rapOnly.first()
        val likes = listOf(TemporaryLike(liked.id, now - 1_000L, now + 5 * 86_400_000L))
        val mix = SmartPlaylistEngine.generate(
            tracks = tracks,
            features = features,
            events = emptyList(),
            likes = likes,
            nowMs = now,
            dateIso = "2026-12-18",
            size = 25,
            seed = 5L,
            tagOverrides = editTags
        )
        val ids = mix.entries.map { it.trackId }
        assertTrue(liked.id in ids)
        val otherRap = rapOnly.drop(1).firstOrNull { it.id in ids }
        assertTrue("an edit-tagged Rap song should be in the mix", otherRap != null)
        assertEquals("Because you listen to Rap", mix.entries.first { it.trackId == otherRap!!.id }.reason)
    }

    @Test
    fun likeOfTheSeedSongChangesTheMixWhenTheSeedIsReleased() {
        // This is the live update flow: the user starts a smart mix from a song
        // and likes that song. The anchor must not freeze the playlist.
        val tracks = variedLibrary(60)
        val features = variedFeatures(tracks)
        val current = tracks[10]
        val anchored = SmartPlaylistEngine.generate(
            tracks = tracks,
            features = features,
            events = emptyList(),
            likes = emptyList(),
            nowMs = now,
            dateIso = "2026-12-18",
            size = 15,
            seed = 42L,
            seedTrack = current
        )
        val rebuiltAfterLike = SmartPlaylistEngine.generate(
            tracks = tracks,
            features = features,
            events = emptyList(),
            likes = listOf(TemporaryLike(current.id, now - 1_000L, Long.MAX_VALUE)),
            nowMs = now,
            dateIso = "2026-12-18",
            size = 15,
            seed = 42L
        )
        assertEquals(current.id, rebuiltAfterLike.entries.first().trackId)
        assertTrue(rebuiltAfterLike.entries.first().reason.contains("favorites"))
        assertTrue(
            "a like must change the playlist, not keep the old order",
            anchored.entries.map { it.trackId } != rebuiltAfterLike.entries.map { it.trackId }
        )
    }

    private fun modelFeatures(
        energyScore: Int,
        calmScore: Int,
        moodLabel: String,
        valence: Float = 0.5f,
        energy: Float = energyScore / 100f
    ) = features(valence, energy).copy(
        analyzed = true,
        source = "model-v1",
        energyScore = energyScore,
        calmScore = calmScore,
        moodLabel = moodLabel,
        modelVersion = 1,
        modelConfidence = 0.8f
    )

    @Test
    fun moodUsesModelEnergyAndCalmScores() {
        // The model label wins even when the old features point another way.
        assertEquals(Mood.ENERGETIC, modelFeatures(80, 10, "Energetic", valence = 0.3f, energy = 0.3f).mood)
        assertEquals(Mood.CALM, modelFeatures(15, 75, "Calm", valence = 0.8f).mood)
        assertEquals(Mood.SAD, modelFeatures(30, 40, "Sad", valence = 0.2f).mood)
        // Thresholds work without a label too: energy 65+ is Energetic, calm 65+ with energy 35- is Calm.
        assertEquals(Mood.ENERGETIC, modelFeatures(66, 10, "Balanced").mood)
        assertEquals(Mood.CALM, modelFeatures(20, 65, "Balanced").mood)
        assertEquals(Mood.BALANCED, modelFeatures(45, 40, "Balanced").mood)
        // A song without model scores keeps the old valence/energy rules.
        assertEquals(Mood.CALM, features(0.5f, 0.2f).mood)
    }

    @Test
    fun modelSongsCountForMoreThanOldAudioAndGuesses() {
        val model = modelFeatures(80, 10, "Energetic")
        val oldAudio = audioFeatures(0.8f, 0.8f)
        val guessed = features(0.8f, 0.8f)
        assertEquals(1f, SmartPlaylistEngine.modelWeight(model), 0.001f)
        assertTrue(SmartPlaylistEngine.modelWeight(oldAudio) < SmartPlaylistEngine.modelWeight(model))
        assertTrue(SmartPlaylistEngine.modelWeight(guessed) < SmartPlaylistEngine.modelWeight(oldAudio))
        assertTrue(
            SmartPlaylistEngine.weightedSimilarity(model, model) >
                SmartPlaylistEngine.weightedSimilarity(oldAudio, oldAudio)
        )
        assertTrue(
            SmartPlaylistEngine.weightedSimilarity(oldAudio, oldAudio) >
                SmartPlaylistEngine.weightedSimilarity(guessed, guessed)
        )
    }

    @Test
    fun modelEnergyScoreDrivesTheSoundVector() {
        // Raw energy says quiet, the model says loud: the model wins.
        val energetic = modelFeatures(90, 5, "Energetic", energy = 0.2f)
        val calm = modelFeatures(10, 90, "Calm", energy = 0.2f)
        assertTrue(SmartPlaylistEngine.effectiveEnergy(energetic) > 0.6f)
        assertTrue(SmartPlaylistEngine.effectiveEnergy(calm) < 0.2f)
        val vec = SmartPlaylistEngine.vectorOf(energetic)
        assertTrue(vec[1] > 0.6f)
        assertTrue(SmartPlaylistEngine.vectorOf(calm)[4] > 0.6f)
        // The two songs sound far apart even though their old numbers are equal.
        assertTrue(SmartPlaylistEngine.weightedSimilarity(energetic, calm) < 0.8f)
    }

    @Test
    fun mixFollowsModelEnergyForAnEnergeticListener() {
        val energeticTracks = (1..14).map { i -> track(i.toLong(), "E Artist $i", album = "E Album $i") }
        val calmTracks = (15..28).map { i -> track(i.toLong(), "C Artist $i", album = "C Album $i") }
        val tracks = energeticTracks + calmTracks
        val featureMap = buildMap {
            energeticTracks.forEach { put(it.id, modelFeatures(88, 8, "Energetic", valence = 0.8f)) }
            calmTracks.forEach { put(it.id, modelFeatures(10, 88, "Calm", valence = 0.3f)) }
        }
        val liked = energeticTracks.first()
        val likes = listOf(TemporaryLike(liked.id, now - 1_000L, Long.MAX_VALUE))
        val mix = SmartPlaylistEngine.generate(
            tracks = tracks,
            features = featureMap,
            events = emptyList(),
            likes = likes,
            nowMs = now,
            dateIso = "2026-12-18",
            size = 12,
            seed = 17L
        )
        val ids = mix.entries.map { it.trackId }
        assertTrue(liked.id in ids)
        val energeticCount = mix.entries.count { it.moodLabel == "Energetic" }
        val calmCount = mix.entries.count { it.moodLabel == "Calm" }
        assertTrue("energetic songs ($energeticCount) should beat calm songs ($calmCount)", energeticCount > calmCount)
    }

    @Test
    fun mixNeverFillsWithOneArtistEvenInASmallLibrary() {
        val tracks = (1..8).map { i -> track(i.toLong(), "Only Artist", album = "Only Album") }
        val features = tracks.associate { it.id to features(0.5f, 0.5f) }
        val mix = SmartPlaylistEngine.generate(
            tracks = tracks,
            features = features,
            events = emptyList(),
            likes = emptyList(),
            nowMs = now,
            dateIso = "2026-12-18",
            size = 25
        )
        val byId = tracks.associateBy { it.id }
        val artists = mix.entries.map { byId.getValue(it.trackId).artistKey }
        assertTrue(mix.entries.size <= SmartPlaylistEngine.MAX_PER_ARTIST)
        assertTrue(artists.groupingBy { it }.eachCount().values.all { it <= SmartPlaylistEngine.MAX_PER_ARTIST })
    }
}
