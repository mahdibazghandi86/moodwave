package com.moodwave.player.audio.separation

import android.content.Context
import com.moodwave.player.model.STEM_CACHE_MAX_BYTES
import com.moodwave.player.model.Track
import com.moodwave.player.model.stemCacheFileName
import java.io.File

/**
 * Disk cache for separated stems. Files are named after the song id, file
 * date/size and model version, so a changed song or model never uses an old
 * cache. The oldest files are removed when the cache passes its size limit.
 */
class StemCache(
    private val dir: File,
    private val maxBytes: Long = STEM_CACHE_MAX_BYTES
) {
    constructor(context: Context) : this(File(context.cacheDir, "vocal_stems"))

    init {
        runCatching { dir.mkdirs() }
    }

    fun fileFor(track: Track): File =
        File(dir, stemCacheFileName(track.id, track.dateModifiedSec, track.fileSize))

    fun tempFile(track: Track): File {
        // The writer opens this file directly; the folder must exist first on a fresh install.
        runCatching { dir.mkdirs() }
        return File(dir, "tmp_${track.id}_${System.nanoTime()}.wav")
    }

    fun hasValid(track: Track): Boolean = StemWav.isValidStemFile(fileFor(track))

    fun touch(file: File) {
        runCatching { file.setLastModified(System.currentTimeMillis()) }
    }

    /** Moves a finished temp file into place. Returns true only when the target is ready. */
    fun commit(temp: File, target: File): Boolean = runCatching {
        if (!StemWav.isValidStemFile(temp)) return false
        dir.mkdirs()
        if (target.exists()) target.delete()
        if (temp.renameTo(target)) {
            touch(target)
            true
        } else {
            temp.copyTo(target, overwrite = true)
            temp.delete()
            touch(target)
            StemWav.isValidStemFile(target)
        }
    }.getOrDefault(false)

    /** Deletes the oldest files until the cache fits in [maxBytes], never deleting [keep]. */
    fun evictIfNeeded(keep: File? = null) {
        runCatching {
            val files = dir.listFiles()?.filter { it.isFile }?.sortedBy { it.lastModified() } ?: return
            var total = files.sumOf { it.length() }
            for (file in files) {
                if (total <= maxBytes) break
                if (keep != null && file.absolutePath == keep.absolutePath) continue
                val size = file.length()
                if (file.delete()) total -= size
            }
        }
    }

    fun clear() {
        runCatching { dir.listFiles()?.forEach { it.delete() } }
    }

    fun totalBytes(): Long =
        runCatching { dir.listFiles()?.filter { it.isFile }?.sumOf { it.length() } ?: 0L }.getOrDefault(0L)
}
