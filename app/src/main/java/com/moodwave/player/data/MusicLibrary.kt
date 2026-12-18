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

object MusicLibrary {
    fun hasAudioPermission(context: Context): Boolean {
        val permission = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            Manifest.permission.READ_MEDIA_AUDIO
        } else {
            Manifest.permission.READ_EXTERNAL_STORAGE
        }
        return ContextCompat.checkSelfPermission(context, permission) == PackageManager.PERMISSION_GRANTED
    }

    fun loadTracks(context: Context): List<Track> {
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
            MediaStore.Audio.Media.MIME_TYPE
        )
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            baseProjection.add(MediaStore.Audio.Media.GENRE)
        }

        val selection = buildString {
            append(MediaStore.Audio.Media.IS_MUSIC).append(" != 0 AND ")
            append(MediaStore.Audio.Media.DURATION).append(" >= ?")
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
            val idCol = c.getColumnIndexOrThrow(MediaStore.Audio.Media._ID)
            val titleCol = c.getColumnIndexOrThrow(MediaStore.Audio.Media.TITLE)
            val artistCol = c.getColumnIndexOrThrow(MediaStore.Audio.Media.ARTIST)
            val albumCol = c.getColumnIndexOrThrow(MediaStore.Audio.Media.ALBUM)
            val albumIdCol = c.getColumnIndexOrThrow(MediaStore.Audio.Media.ALBUM_ID)
            val durationCol = c.getColumnIndexOrThrow(MediaStore.Audio.Media.DURATION)
            val trackCol = c.getColumnIndexOrThrow(MediaStore.Audio.Media.TRACK)
            val yearCol = c.getColumnIndexOrThrow(MediaStore.Audio.Media.YEAR)
            val addedCol = c.getColumnIndexOrThrow(MediaStore.Audio.Media.DATE_ADDED)
            val modifiedCol = c.getColumnIndexOrThrow(MediaStore.Audio.Media.DATE_MODIFIED)
            val mimeCol = c.getColumnIndexOrThrow(MediaStore.Audio.Media.MIME_TYPE)
            val genreCol = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                c.getColumnIndex(MediaStore.Audio.Media.GENRE)
            } else -1

            while (c.moveToNext()) {
                val id = c.getLong(idCol)
                val title = c.getString(titleCol)?.trim().orEmpty().ifBlank { "Unknown title" }
                val artist = cleanName(c.getString(artistCol), "Unknown artist")
                val album = cleanName(c.getString(albumCol), "Unknown album")
                val albumId = c.getLong(albumIdCol)
                val duration = c.getLong(durationCol)
                if (duration < 10_000L) continue
                val trackNumber = c.getInt(trackCol)
                val year = c.getInt(yearCol)
                val dateAdded = c.getLong(addedCol)
                val dateModified = c.getLong(modifiedCol)
                val mime = c.getString(mimeCol).orEmpty()
                val genre = if (genreCol >= 0) c.getString(genreCol).orEmpty() else ""
                val uri = ContentUris.withAppendedId(collection, id).toString()
                val artUri = if (albumId > 0) {
                    ContentUris.withAppendedId(
                        Uri.parse("content://media/external/audio/albumart"),
                        albumId
                    ).toString()
                } else ""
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
                        mimeType = mime
                    )
                )
            }
        }
        return tracks.sortedWith(compareBy<Track> { it.title.lowercase() }.thenBy { it.artist.lowercase() })
    }

    private fun cleanName(raw: String?, fallback: String): String {
        val value = raw?.trim().orEmpty()
        return if (value.isBlank() || value == "<unknown>" || value.equals("unknown", ignoreCase = true)) {
            fallback
        } else value
    }
}
