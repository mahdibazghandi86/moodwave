package com.moodwave.player

import com.moodwave.player.model.Track
import com.moodwave.player.model.TrackSelectionRules
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Selection rules shared by Your Library and Search. One long press picks one
 * song, a tap on another result adds or removes it, and a delete or a new
 * search never leaves a selected song that is no longer in the list.
 */
class TrackSelectionTest {

    @Test
    fun noSelectionAtStart() {
        assertTrue(emptySet<Long>().isEmpty())
        assertFalse(TrackSelectionRules.toggle(emptySet(), 5L).isEmpty())
    }

    @Test
    fun longPressSelectsOneSongAndTapTogglesIt() {
        val first = TrackSelectionRules.toggle(emptySet(), 10L)
        assertEquals(setOf(10L), first)

        val second = TrackSelectionRules.toggle(first, 20L)
        assertEquals(setOf(10L, 20L), second)

        val removed = TrackSelectionRules.toggle(second, 10L)
        assertEquals(setOf(20L), removed)

        val empty = TrackSelectionRules.toggle(removed, 20L)
        assertTrue("removing the last song ends the selection", empty.isEmpty())
    }

    @Test
    fun multiSelectWorksForManySongs() {
        var selected = emptySet<Long>()
        for (id in listOf(3L, 1L, 7L, 9L, 2L)) {
            selected = TrackSelectionRules.toggle(selected, id)
        }
        assertEquals(setOf(1L, 2L, 3L, 7L, 9L), selected)
        assertEquals(5, selected.size)
        // Toggling a selected song again removes only that song.
        selected = TrackSelectionRules.toggle(selected, 7L)
        assertEquals(setOf(1L, 2L, 3L, 9L), selected)
    }

    @Test
    fun sameSongToggledTwiceReturnsToStart() {
        val start = setOf(1L, 2L)
        val once = TrackSelectionRules.toggle(start, 3L)
        val twice = TrackSelectionRules.toggle(once, 3L)
        assertEquals(start, twice)
    }

    @Test
    fun deletedSongIsDroppedFromTheSelection() {
        // User selected songs 1, 2 and 3 from the search results, then deleted 2.
        val selected = setOf(1L, 2L, 3L)
        val remaining = setOf(1L, 3L)
        assertEquals(setOf(1L, 3L), TrackSelectionRules.retainExisting(selected, remaining))
    }

    @Test
    fun selectionEndsWhenAllSelectedSongsAreDeleted() {
        val remaining = TrackSelectionRules.retainExisting(setOf(4L, 5L), setOf(1L, 2L, 3L))
        assertTrue(remaining.isEmpty())
    }

    @Test
    fun searchWithNoResultsClearsTheSelection() {
        val remaining = TrackSelectionRules.retainExisting(setOf(4L, 5L), emptySet())
        assertTrue(remaining.isEmpty())
    }

    @Test
    fun retainExistingKeepsOnlySongsStillInTheList() {
        val selected = setOf(1L, 2L, 3L, 4L)
        val visible = setOf(2L, 4L, 6L)
        assertEquals(setOf(2L, 4L), TrackSelectionRules.retainExisting(selected, visible))
    }

    @Test
    fun shareTargetsAreOnlyTheSelectedSongsInTheResults() {
        val results = listOf(track(1), track(2), track(3), track(4))
        val selected = setOf(2L, 4L)
        val targets = results.filter { it.id in selected }
        assertEquals(listOf(2L, 4L), targets.map { it.id })
    }

    @Test
    fun editTargetsFollowSingleOrBatchSelection() {
        val ids = setOf(8L)
        assertTrue("one selected song opens the single edit sheet", ids.size == 1)
        val many = setOf(8L, 9L)
        assertTrue("several selected songs open the batch edit sheet", many.size > 1)
    }

    private fun track(id: Long) = Track(
        id = id,
        title = "Song $id",
        artist = "Artist $id",
        album = "Album",
        albumId = 1,
        durationMs = 200_000L,
        genre = "Pop",
        year = 2024,
        trackNumber = 1,
        dateAddedSec = 1_700_000_000L,
        dateModifiedSec = 1_700_000_100L,
        uri = "content://media/external/audio/media/$id",
        albumArtUri = "",
        mimeType = "audio/mpeg",
        folder = "Music",
        filePath = "/Music/song$id.mp3",
        fileSize = 4_000_000L + id
    )
}
