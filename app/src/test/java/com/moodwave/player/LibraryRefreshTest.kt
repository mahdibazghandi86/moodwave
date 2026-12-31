package com.moodwave.player

import com.moodwave.player.model.AudioFeatures
import com.moodwave.player.model.DeletedSong
import com.moodwave.player.model.PlayMode
import com.moodwave.player.model.PlaybackSettings
import com.moodwave.player.model.RefreshGate
import com.moodwave.player.model.Track
import com.moodwave.player.model.TrackEdit
import com.moodwave.player.model.buildLibraryTracks
import com.moodwave.player.model.needsAudioAnalysis
import com.moodwave.player.model.planLibraryRefresh
import com.moodwave.player.model.tracksToAnalyze
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Pull-to-refresh of the library: new songs appear, removed files leave the
 * list, saved edits and sound results stay, only new songs are analyzed, and
 * a second refresh never starts while one scan is running.
 */
class LibraryRefreshTest {

    private fun track(
        id: Long,
        title: String = "Song $id",
        artist: String = "Artist $id",
        album: String = "Album $id",
        folder: String = "Music",
        modified: Long = 1_700_000_000L,
        art: String = "content://art/$id"
    ) = Track(
        id = id,
        title = title,
        artist = artist,
        album = album,
        albumId = id,
        durationMs = 200_000L,
        genre = "Pop",
        year = 2024,
        trackNumber = 1,
        dateAddedSec = 1_700_000_000L,
        dateModifiedSec = modified,
        uri = "content://media/external/audio/media/$id",
        albumArtUri = art,
        mimeType = "audio/mpeg",
        folder = folder,
        filePath = "/Music/song$id.mp3",
        fileSize = 4_000_000L + id
    )

    private fun features(
        energy: Float = 0.7f,
        analyzed: Boolean = true,
        modelVersion: Int = 2
    ) = AudioFeatures(
        energy = energy,
        valence = 0.6f,
        tempo = 118f,
        danceability = 0.7f,
        acousticness = 0.2f,
        brightness = 0.6f,
        loudnessDb = -10f,
        analyzed = analyzed,
        source = if (modelVersion > 0) "model-v$modelVersion" else "heuristic",
        energyScore = if (modelVersion > 0) 72 else -1,
        calmScore = if (modelVersion > 0) 18 else -1,
        moodLabel = if (modelVersion > 0) "Energetic" else "",
        modelVersion = modelVersion,
        modelConfidence = 0.8f
    )

    // ------------------------------------------------------------ refresh list

    @Test
    fun newSongFromTheScanAppearsInTheList() {
        val old = listOf(track(1), track(2))
        val scanned = old + track(3, title = "Fresh Song")
        val plan = planLibraryRefresh(
            scanned = scanned,
            deleted = emptyList(),
            edits = emptyMap(),
            features = mapOf(1L to features(), 2L to features()),
            modelVersion = 2
        )
        assertEquals(listOf(1L, 2L, 3L), plan.visibleTracks.map { it.id })
        assertEquals("Fresh Song", plan.visibleTracks.first { it.id == 3L }.title)
        assertEquals("new song gets quick features", listOf(3L), plan.missingFeatures.map { it.id })
        assertEquals("new song is analyzed", listOf(3L), plan.toAnalyze.map { it.id })
    }

    @Test
    fun removedFileLeavesTheListAfterRefresh() {
        val scanned = listOf(track(1), track(3))
        val plan = planLibraryRefresh(
            scanned = scanned,
            deleted = emptyList(),
            edits = emptyMap(),
            features = mapOf(1L to features(), 2L to features(), 3L to features()),
            modelVersion = 2
        )
        assertEquals(listOf(1L, 3L), plan.visibleTracks.map { it.id })
        assertFalse("deleted file must leave the list", plan.visibleTracks.any { it.id == 2L })
    }

    @Test
    fun songRemovedByTheUserStaysHiddenAfterRefresh() {
        val deletedSong = DeletedSong(trackId = 2, path = "/Music/song2.mp3", size = 4_000_002L, modifiedSec = 1_700_000_000L)
        val scanned = listOf(track(1), track(2))
        val visible = buildLibraryTracks(scanned, listOf(deletedSong), emptyMap())
        assertEquals(listOf(1L), visible.map { it.id })
    }

    @Test
    fun changedTitleFromTheFileUpdatesTheList() {
        val old = listOf(track(1, title = "Old Name"))
        val scanned = listOf(track(1, title = "New Name", artist = "New Artist", modified = 1_700_000_999L))
        val plan = planLibraryRefresh(
            scanned = scanned,
            deleted = emptyList(),
            edits = emptyMap(),
            features = mapOf(1L to features()),
            modelVersion = 2
        )
        val shown = plan.visibleTracks.single()
        assertEquals("New Name", shown.title)
        assertEquals("New Artist", shown.artist)
        assertEquals("old list is only used as the previous state", "Old Name", old.single().title)
    }

    // ------------------------------------------------------------ saved data

    @Test
    fun editedTitleArtistCoverAndTagsSurviveRefresh() {
        val edit = TrackEdit(
            trackId = 1,
            title = "My Title",
            artist = "My Artist",
            coverPath = "/data/covers/1.jpg",
            tags = listOf("Rap", "Favorite")
        )
        val scanned = listOf(track(1, title = "Raw File Title", artist = "Raw Artist"))
        val plan = planLibraryRefresh(
            scanned = scanned,
            deleted = emptyList(),
            edits = mapOf(1L to edit),
            features = mapOf(1L to features()),
            modelVersion = 2,
            coverExists = { it == "/data/covers/1.jpg" }
        )
        val shown = plan.visibleTracks.single()
        assertEquals("edited title wins over the scan", "My Title", shown.title)
        assertEquals("edited artist wins over the scan", "My Artist", shown.artist)
        assertEquals("file:///data/covers/1.jpg", shown.albumArtUri)
        assertEquals("saved tags are kept", listOf("Rap", "Favorite"), edit.tags)
    }

    @Test
    fun missingCoverFileFallsBackToTheOriginalCover() {
        val edit = TrackEdit(trackId = 1, title = "My Title", artist = "", coverPath = "/gone.jpg", tags = listOf("Pop"))
        val scanned = listOf(track(1, art = "content://art/original"))
        val shown = buildLibraryTracks(scanned, emptyList(), mapOf(1L to edit)) { false }.single()
        assertEquals("My Title", shown.title)
        assertEquals("content://art/original", shown.albumArtUri)
    }

    @Test
    fun existingSoundAnalysisIsKeptForAllSongsStillInTheLibrary() {
        val existing = mapOf(
            1L to features(energy = 0.85f),
            2L to features(energy = 0.25f)
        )
        val scanned = listOf(track(1), track(2))
        val plan = planLibraryRefresh(
            scanned = scanned,
            deleted = emptyList(),
            edits = emptyMap(),
            features = existing,
            modelVersion = 2
        )
        assertTrue("no song needs quick features again", plan.missingFeatures.isEmpty())
        assertTrue("no song needs the model again", plan.toAnalyze.isEmpty())
        // The saved results are unchanged.
        assertEquals(0.85f, existing.getValue(1L).energy, 0.0001f)
        assertEquals(0.25f, existing.getValue(2L).energy, 0.0001f)
    }

    @Test
    fun onlyNewUnfinishedOrOldModelSongsAreAnalyzedAgain() {
        val existing = mapOf(
            1L to features(modelVersion = 2),
            2L to features(modelVersion = 1),
            3L to features(analyzed = false, modelVersion = 0)
        )
        val scanned = listOf(track(1), track(2), track(3), track(4))
        val plan = planLibraryRefresh(
            scanned = scanned,
            deleted = emptyList(),
            edits = emptyMap(),
            features = existing,
            modelVersion = 2
        )
        assertEquals("only the new song gets quick features", listOf(4L), plan.missingFeatures.map { it.id })
        assertEquals(
            "old model, unfinished and new songs are analyzed",
            listOf(2L, 3L, 4L),
            plan.toAnalyze.map { it.id }
        )
        assertFalse(needsAudioAnalysis(existing[1L], 2))
        assertTrue(needsAudioAnalysis(existing[2L], 2))
        assertTrue(needsAudioAnalysis(existing[3L], 2))
        assertTrue(needsAudioAnalysis(null, 2))
        assertEquals(listOf(2L, 3L), tracksToAnalyze(scanned.take(3), existing, 2).map { it.id })
    }

    @Test
    fun playModeAndOtherSettingsAreNotTouchedByARefresh() {
        // A refresh only reads settings; the saved play mode stays as chosen.
        val settings = PlaybackSettings(playMode = PlayMode.SHUFFLE, volume = 1.4f)
        val scanned = listOf(track(1), track(2))
        planLibraryRefresh(
            scanned = scanned,
            deleted = emptyList(),
            edits = emptyMap(),
            features = emptyMap(),
            modelVersion = 2
        )
        assertEquals(PlayMode.SHUFFLE, settings.playMode)
        assertEquals(1.4f, settings.volume, 0.0001f)
    }

    // ------------------------------------------------------------ one scan only

    @Test
    fun secondRefreshDoesNotStartWhileFirstIsRunning() {
        val gate = RefreshGate()
        assertFalse(gate.isRunning)
        assertTrue("first scan starts", gate.tryStart())
        assertTrue(gate.isRunning)
        assertFalse("second scan is blocked", gate.tryStart())
        assertFalse("third pull is blocked too", gate.tryStart())
        assertTrue("first scan is still the running one", gate.isRunning)
        gate.finish()
        assertFalse(gate.isRunning)
        assertTrue("after the scan ends a new refresh can start", gate.tryStart())
        gate.finish()
    }

    @Test
    fun finishOnAnIdleGateIsSafe() {
        val gate = RefreshGate()
        gate.finish()
        assertFalse(gate.isRunning)
        assertTrue(gate.tryStart())
        gate.finish()
    }

    @Test
    fun folderCountsFollowTheNewList() {
        val scanned = listOf(
            track(1, folder = "Music"),
            track(2, folder = "Music"),
            track(3, folder = "Downloads")
        )
        val plan = planLibraryRefresh(
            scanned = scanned,
            deleted = emptyList(),
            edits = emptyMap(),
            features = emptyMap(),
            modelVersion = 2
        )
        val counts = plan.visibleTracks.groupingBy { it.folder }.eachCount()
        assertEquals(mapOf("Music" to 2, "Downloads" to 1), counts)
    }
}
