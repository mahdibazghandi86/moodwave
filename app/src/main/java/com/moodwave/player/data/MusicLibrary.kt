package com.moodwave.player.data

import android.Manifest
import android.content.ContentUris
import android.content.Context
import android.content.pm.PackageManager
import android.database.Cursor
import android.net.Uri
import android.os.Build
import android.provider.MediaStore
import androidx.core.content.ContextCompat
import com.moodwave.player.model.Track
import com.moodwave.player.model.TrackNameCleaner

object MusicLibrary {
    fun hasAudioPermission(context: Context): Boolean {
        val permission = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            Manifest.permission.READ_MEDIA_AUDIO
        } else {
            Manifest.permission.READ_EXTERNAL_STORAGE
        }
        return ContextCompat.checkSelfPermission(context, permission) == PackageManager.PERMISSION_GRANTED
    }

    fun loadTracks(context: Context): List<Track> =
        runCatching { loadTracksUnsafe(context) }.getOrDefault(emptyList())

    private fun loadTracksUnsafe(context: Context): List<Track> {
        if (!hasAudioPermission(context)) return emptyList()
        val collection = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            MediaStore.Audio.Media.getContentUri(MediaStore.VOLUME_EXTERNAL)
        } else {
            MediaStore.Audio.Media.EXTERNAL_CONTENT_URI
        }

        val baseProjection = mutableListOf(
            MediaStore.Audio.Media._ID,
            MediaStore.Audio.Media.TITLE,
            MediaStore.Audio.Media.ARTIST,
            MediaStore.Audio.Media.ALBUM,
            MediaStore.Audio.Media.ALBUM_ID,
            MediaStore.Audio.Media.DURATION,
            MediaStore.Audio.Media.TRACK,
            MediaStore.Audio.Media.YEAR,
            MediaStore.Audio.Media.DATE_ADDED,
            MediaStore.Audio.Media.DATE_MODIFIED,
            MediaStore.Audio.Media.SIZE,
            MediaStore.Audio.Media.DISPLAY_NAME,
            MediaStore.Audio.Media.DATA,
            MediaStore.Audio.Media.MIME_TYPE
        )
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            baseProjection.add(MediaStore.Audio.Media.GENRE)
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            baseProjection.add(MediaStore.Audio.Media.RELATIVE_PATH)
        } else {
            baseProjection.add(MediaStore.Audio.Media.DATA)
        }

        val selection = buildString {
            // MediaStore marks many real songs in download or messenger folders as IS_MUSIC = 0.
            // Keep them; only drop system sounds and spoken audio.
            append("(").append(MediaStore.Audio.Media.IS_MUSIC).append(" != 0 OR (")
            append(MediaStore.Audio.Media.IS_RINGTONE).append(" = 0 AND ")
            append(MediaStore.Audio.Media.IS_NOTIFICATION).append(" = 0 AND ")
            append(MediaStore.Audio.Media.IS_ALARM).append(" = 0 AND ")
            append(MediaStore.Audio.Media.IS_PODCAST).append(" = 0 AND ")
            append(MediaStore.Audio.Media.IS_AUDIOBOOK).append(" = 0))")
            append(" AND ").append(MediaStore.Audio.Media.DURATION).append(" >= ?")
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                append(" AND ").append(MediaStore.Audio.Media.IS_PENDING).append(" = 0")
            }
        }
        val selectionArgs = arrayOf("10000")

        val cursor = try {
            context.contentResolver.query(
                collection,
                baseProjection.toTypedArray(),
                selection,
                selectionArgs,
                null
            )
        } catch (e: Exception) {
            // Some OEM MediaStore builds do not expose GENRE. Retry without it.
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                try {
                    context.contentResolver.query(
                        collection,
                        baseProjection.filter { it != MediaStore.Audio.Media.GENRE }.toTypedArray(),
                        selection,
                        selectionArgs,
                        null
                    )
                } catch (e2: Exception) {
                    null
                }
            } else null
        } ?: return emptyList()

        val tracks = ArrayList<Track>()
        cursor.use { c ->
            // Do not throw when a vendor MediaStore omits a column; fall back to defaults.
            val idCol = c.getColumnIndex(MediaStore.Audio.Media._ID)
            val titleCol = c.getColumnIndex(MediaStore.Audio.Media.TITLE)
            val artistCol = c.getColumnIndex(MediaStore.Audio.Media.ARTIST)
            val albumCol = c.getColumnIndex(MediaStore.Audio.Media.ALBUM)
            val albumIdCol = c.getColumnIndex(MediaStore.Audio.Media.ALBUM_ID)
            val durationCol = c.getColumnIndex(MediaStore.Audio.Media.DURATION)
            val trackCol = c.getColumnIndex(MediaStore.Audio.Media.TRACK)
            val yearCol = c.getColumnIndex(MediaStore.Audio.Media.YEAR)
            val addedCol = c.getColumnIndex(MediaStore.Audio.Media.DATE_ADDED)
            val modifiedCol = c.getColumnIndex(MediaStore.Audio.Media.DATE_MODIFIED)
            val mimeCol = c.getColumnIndex(MediaStore.Audio.Media.MIME_TYPE)
            if (idCol < 0) return@use
            val sizeCol = c.getColumnIndex(MediaStore.Audio.Media.SIZE)
            val nameCol = c.getColumnIndex(MediaStore.Audio.Media.DISPLAY_NAME)
            val dataCol = c.getColumnIndex(MediaStore.Audio.Media.DATA)
            val genreCol = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                c.getColumnIndex(MediaStore.Audio.Media.GENRE)
            } else -1
            val folderCol = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                c.getColumnIndex(MediaStore.Audio.Media.RELATIVE_PATH)
            } else {
                c.getColumnIndex(MediaStore.Audio.Media.DATA)
            }

            while (c.moveToNext()) {
                val id = c.getLong(idCol)
                val rawTitle = colString(c, titleCol)?.trim().orEmpty().ifBlank { "Unknown title" }
                val title = TrackNameCleaner.clean(rawTitle).ifBlank { rawTitle }
                val rawArtist = cleanName(colString(c, artistCol), "Unknown artist")
                val artist = TrackNameCleaner.clean(rawArtist).ifBlank { rawArtist }
                val album = cleanName(colString(c, albumCol), "Unknown album")
                val albumId = colLong(c, albumIdCol)
                val duration = colLong(c, durationCol)
                if (duration < 10_000L) continue
                val trackNumber = colLong(c, trackCol).toInt()
                val year = colLong(c, yearCol).toInt()
                val dateAdded = colLong(c, addedCol)
                val dateModified = colLong(c, modifiedCol)
                val mime = colString(c, mimeCol).orEmpty()
                val fileSize = if (sizeCol >= 0) c.getLong(sizeCol) else 0L
                val filePath = (if (dataCol >= 0) c.getString(dataCol).orEmpty() else "").ifBlank {
                    // Scoped storage: build the path from folder + file name.
                    val rel = if (folderCol >= 0) c.getString(folderCol).orEmpty() else ""
                    val name = if (nameCol >= 0) c.getString(nameCol).orEmpty() else ""
                    (rel.trimEnd('/') + "/" + name).trimStart('/')
                }
                val genre = if (genreCol >= 0) c.getString(genreCol).orEmpty() else ""
                val uri = ContentUris.withAppendedId(collection, id).toString()
                val artUri = if (albumId > 0) {
                    ContentUris.withAppendedId(
                        Uri.parse("content://media/external/audio/albumart"),
                        albumId
                    ).toString()
                } else ""
                val folder = folderOf(c, folderCol)
                tracks.add(
                    Track(
                        id = id,
                        title = title,
                        artist = artist,
                        album = album,
                        albumId = albumId,
                        durationMs = duration,
                        genre = genre,
                        year = year,
                        trackNumber = trackNumber,
                        dateAddedSec = dateAdded,
                        dateModifiedSec = dateModified,
                        uri = uri,
                        albumArtUri = artUri,
                        mimeType = mime,
                        folder = folder,
                        filePath = filePath,
                        fileSize = fileSize,
                        // Original names stay available; the cleaned ones are shown.
                        originalTitle = if (title != rawTitle) rawTitle else "",
                        originalArtist = if (artist != rawArtist) rawArtist else ""
                    )
                )
            }
        }
        return tracks.sortedWith(compareBy<Track> { it.title.lowercase() }.thenBy { it.artist.lowercase() })
    }

    private fun colString(c: Cursor, col: Int): String? = if (col >= 0) c.getString(col) else null

    private fun colLong(c: Cursor, col: Int): Long = if (col >= 0) c.getLong(col) else 0L

    private fun folderOf(c: Cursor, col: Int): String {
        if (col < 0) return "Other"
        val raw = c.getString(col)?.trim().orEmpty()
        if (raw.isBlank()) return "Other"
        // RELATIVE_PATH looks like "Music/Pop/" and DATA like a full file path.
        val parts = raw.trim('/', '\\').split('/', '\\').filter { it.isNotBlank() }
        if (parts.isEmpty()) return "Other"
        // A file path (DATA column) ends with a file name, so take the parent.
        val looksLikeFile = parts.last().contains('.')
        val folder = if (looksLikeFile) parts.getOrNull(parts.size - 2) ?: "Other" else parts.last()
        return folder.ifBlank { "Other" }
    }

    private fun cleanName(raw: String?, fallback: String): String {
        val value = raw?.trim().orEmpty()
        return if (value.isBlank() || value == "<unknown>" || value.equals("unknown", ignoreCase = true)) {
            fallback
        } else value
    }
}
