package com.moodwave.player

import com.moodwave.player.model.DeletedSong
import com.moodwave.player.model.Track
import com.moodwave.player.model.TrackEdit
import com.moodwave.player.model.filterDeleted
import com.moodwave.player.model.isDeletedSong
import com.moodwave.player.model.withEdit
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class TrackEditDeleteTest {
    private fun track(id: Long, title: String = "Old Title", artist: String = "Old Artist") = Track(
        id = id,
        title = title,
        artist = artist,
        album = "Album",
        albumId = 1,
        durationMs = 200_000L,
        genre = "Pop",
        year = 2020,
        trackNumber = 1,
        dateAddedSec = 1_700_000_000L,
        dateModifiedSec = 1_700_000_100L,
        uri = "content://media/external/audio/media/$id",
        albumArtUri = "content://art/original",
        mimeType = "audio/mpeg",
        folder = "Music",
        filePath = "/Music/song$id.mp3",
        fileSize = 4_000_000L + id
    )

    @Test
    fun savedEditShowsNewTitleArtistAndCover() {
        val cover = File.createTempFile("cover", ".jpg")
        cover.deleteOnExit()
        val original = track(1)
        val edit = TrackEdit(
            trackId = 1,
            title = "New Title",
            artist = "New Artist",
            coverPath = cover.absolutePath,
            tags = listOf("Rap", "Pop")
        )
        val shown = original.withEdit(edit, "file://" + cover.absolutePath)
        assertEquals("New Title", shown.title)
        assertEquals("New Artist", shown.artist)
        assertEquals("file://" + cover.absolutePath, shown.albumArtUri)
        assertEquals(listOf("Rap", "Pop"), edit.tags)
        // The original song is untouched.
        assertEquals("Old Title", original.title)
    }

    @Test
    fun missingOrBrokenCoverFallsBackToOriginalCover() {
        val original = track(2)
        val edit = TrackEdit(
            trackId = 2,
            title = "New Title",
            artist = "New Artist",
            coverPath = "/definitely/not/here/cover.jpg"
        )
        // No real file: the caller passes no art uri, so the original stays.
        val resolvedArt = if (File(edit.coverPath).exists()) "file://" + edit.coverPath else ""
        val shown = original.withEdit(edit, resolvedArt)
        assertEquals("New Title", shown.title)
        assertEquals("content://art/original", shown.albumArtUri)
    }

    @Test
    fun blankEditFieldsKeepOriginalValues() {
        val original = track(3)
        val shown = original.withEdit(TrackEdit(trackId = 3, title = "", artist = ""), "")
        assertEquals("Old Title", shown.title)
        assertEquals("Old Artist", shown.artist)
    }

    @Test
    fun deletedSongStaysDeletedAfterRescan() {
        val song = track(10)
        val other = track(11)
        val deleted = listOf(
            DeletedSong(trackId = song.id, path = song.filePath, size = song.fileSize, modifiedSec = song.dateModifiedSec)
        )
        // A fresh scan returns the same songs again.
        val rescanned = listOf(song.copy(), other.copy())
        val visible = filterDeleted(rescanned, deleted)
        assertEquals(listOf(other.id), visible.map { it.id })
        assertTrue(isDeletedSong(song, deleted))
        assertFalse(isDeletedSong(other, deleted))
    }

    @Test
    fun deletedSongMatchesByPathSizeAndTimeEvenWithNewId() {
        val song = track(20)
        val deleted = listOf(
            DeletedSong(trackId = 999L, path = song.filePath, size = song.fileSize, modifiedSec = song.dateModifiedSec)
        )
        // Scanner gave the same file a new id after a re-add.
        val sameFileNewId = song.copy(id = 555L)
        assertTrue(isDeletedSong(sameFileNewId, deleted))
        // A different file in the same folder is not deleted.
        val differentFile = song.copy(id = 556L, filePath = "/Music/other.mp3")
        assertFalse(isDeletedSong(differentFile, deleted))
        // Same path but changed content (size differs) is not deleted.
        val changedFile = song.copy(id = 557L, fileSize = song.fileSize + 1L)
        assertFalse(isDeletedSong(changedFile, deleted))
    }

    @Test
    fun deleteListWithoutMatchesKeepsEverything() {
        val songs = listOf(track(30), track(31))
        assertEquals(songs, filterDeleted(songs, emptyList()))
    }
}
