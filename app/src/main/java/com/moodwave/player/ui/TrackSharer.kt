package com.moodwave.player.ui

import android.content.ClipData
import android.content.Context
import android.content.Intent
import android.net.Uri
import com.moodwave.player.model.Track

/** Result of preparing a share: the intent to start and how many files were found. */
data class SharePrep(val intent: Intent?, val requested: Int, val found: Int)

/**
 * Builds a share intent for the audio files of the given songs.
 *
 * The songs come from MediaStore, so their content URIs are shared directly with
 * a temporary read grant. A song counts as found only when its file can still be
 * opened; missing files are skipped instead of crashing the share sheet.
 */
object TrackSharer {
    fun prepare(context: Context, tracks: List<Track>): SharePrep {
        val uris = ArrayList<Uri>()
        for (track in tracks) {
            val uri = runCatching { Uri.parse(track.uri) }.getOrNull() ?: continue
            if (uri.scheme != "content") continue
            val readable = runCatching {
                context.contentResolver.openAssetFileDescriptor(uri, "r")?.use { true } ?: false
            }.getOrDefault(false)
            if (readable) uris.add(uri)
        }
        if (uris.isEmpty()) return SharePrep(null, tracks.size, 0)

        val resolver = context.contentResolver
        val intent = if (uris.size == 1) {
            Intent(Intent.ACTION_SEND).apply {
                type = runCatching { resolver.getType(uris[0]) }.getOrNull() ?: "audio/*"
                putExtra(Intent.EXTRA_STREAM, uris[0])
            }
        } else {
            Intent(Intent.ACTION_SEND_MULTIPLE).apply {
                type = "audio/*"
                putParcelableArrayListExtra(Intent.EXTRA_STREAM, uris)
            }
        }
        intent.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        // ClipData carries the read grant for every file to the receiving app.
        val clip = ClipData.newUri(resolver, "Moodwave songs", uris[0])
        for (i in 1 until uris.size) {
            clip.addItem(ClipData.Item(uris[i]))
        }
        intent.clipData = clip
        return SharePrep(intent, tracks.size, uris.size)
    }

    /** Opens the Android share sheet. Returns false when no app can take the files. */
    fun launch(context: Context, prep: SharePrep): Boolean {
        val intent = prep.intent ?: return false
        return runCatching {
            val title = if (prep.found == 1) "Share song" else "Share ${prep.found} songs"
            context.startActivity(Intent.createChooser(intent, title))
            true
        }.getOrDefault(false)
    }
}
