package com.moodwave.player.audio.lyrics

import android.content.Context
import android.net.Uri
import com.moodwave.player.model.LyricsDoc
import com.moodwave.player.model.LyricsSource
import com.moodwave.player.model.Track
import com.moodwave.player.model.detectLanguage
import com.moodwave.player.model.parseLyricsText
import java.io.ByteArrayOutputStream
import java.io.File

/**
 * Reads lyrics from the audio file tags (ID3v2/FLAC/MP4) and, when the file is
 * directly readable, from a sibling .lrc file. On Android 10+ a .lrc next to
 * the song may not be readable with audio permission alone, so that part is
 * best effort only.
 */
object LyricsTagReader {
    private const val MAX_TAG_BYTES = 2 * 1024 * 1024

    fun readLocal(context: Context, track: Track, nowMs: Long = System.currentTimeMillis()): LyricsDoc? {
        val embedded = runCatching { readEmbedded(context, track) }.getOrNull()
            ?.takeIf { it.isNotBlank() }
        if (embedded != null) return toDoc(embedded, LyricsSource.TAG, nowMs)
        val sidecar = runCatching { readSidecar(track.filePath) }.getOrNull()
            ?.takeIf { it.isNotBlank() }
        if (sidecar != null) return toDoc(sidecar, LyricsSource.LRC_FILE, nowMs)
        return null
    }

    fun readEmbedded(context: Context, track: Track): String? {
        val stream = context.contentResolver.openInputStream(Uri.parse(track.uri)) ?: return null
        val bytes = stream.use { input ->
            val out = ByteArrayOutputStream()
            val buf = ByteArray(16 * 1024)
            var total = 0
            while (total < MAX_TAG_BYTES) {
                val n = input.read(buf, 0, minOf(buf.size, MAX_TAG_BYTES - total))
                if (n < 0) break
                out.write(buf, 0, n)
                total += n
            }
            out.toByteArray()
        }
        return LyricsFormat.extractEmbeddedLyrics(bytes)
    }

    /** Looks for a sibling .lrc file next to a directly readable file path. */
    fun readSidecar(filePath: String): String? {
        if (filePath.isBlank()) return null
        val audio = File(filePath)
        val parent = audio.parentFile ?: return null
        val name = audio.nameWithoutExtension
        if (name.isBlank()) return null
        val lrc = File(parent, "$name.lrc")
        if (!lrc.isFile) return null
        return lrc.readText(Charsets.UTF_8)
    }

    fun toDoc(raw: String, source: String, nowMs: Long): LyricsDoc? {
        val parsed = parseLyricsText(raw)
        if (parsed.isEmpty) return null
        return LyricsDoc(
            lines = parsed.lines,
            synced = parsed.synced,
            source = source,
            language = detectLanguage(parsed.lines),
            updatedAtMs = nowMs
        )
    }
}
