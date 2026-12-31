package com.moodwave.player.data

import java.io.File
import java.io.FileOutputStream
import java.nio.file.Files
import java.nio.file.StandardCopyOption

/**
 * Crash-safe store for small text values. Each key is one file in [dir].
 *
 * - A write goes to a temp file, is flushed to disk, then renamed over the
 *   old file. A crash, a kill or a power loss never leaves a half-written file
 *   in place of a good one.
 * - The last good value is kept as a backup. If the main file is missing,
 *   empty, unreadable or fails [validate], the backup is restored.
 * - If no good copy is left, the broken files are deleted and read returns
 *   null, so the caller rebuilds that value from scratch instead of crashing.
 */
class SafeFileStore(
    private val dir: File,
    private val legacy: (String) -> String? = { null },
    private val validate: (String) -> Boolean = { it.isNotBlank() }
) {
    init {
        runCatching { if (!dir.exists()) dir.mkdirs() }
    }

    private fun mainFile(key: String) = File(dir, "$key.json")
    private fun backupFile(key: String) = File(dir, "$key.json.bak")
    private fun tempFile(key: String) = File(dir, "$key.json.tmp")

    /** Returns the saved text, or null when nothing usable is stored. */
    fun read(key: String): String? = synchronized(this) {
        // A temp file is only left behind by a crash during a write.
        runCatching { tempFile(key).delete() }
        val main = mainFile(key)
        val backup = backupFile(key)

        val fromMain = readValid(main)
        if (fromMain != null) return fromMain

        // Main file is missing or broken: never keep a broken file around.
        if (main.exists()) runCatching { main.delete() }

        val fromBackup = readValid(backup)
        if (fromBackup != null) {
            write(key, fromBackup)
            return fromBackup
        }
        if (backup.exists()) runCatching { backup.delete() }

        // First run after the update: move values saved in the old store.
        val old = runCatching { legacy(key) }.getOrNull()
        if (old != null && old.isNotBlank() && runCatching { validate(old) }.getOrDefault(false)) {
            write(key, old)
            return old
        }
        null
    }

    private fun readValid(file: File): String? {
        if (!file.isFile || !file.canRead() || file.length() == 0L) return null
        val text = runCatching { file.readText(Charsets.UTF_8) }.getOrNull() ?: return null
        if (text.isBlank()) return null
        return if (runCatching { validate(text) }.getOrDefault(false)) text else null
    }

    /** Saves text safely. Returns true when the new value is on disk. */
    fun write(key: String, text: String): Boolean = synchronized(this) {
        runCatching {
            if (!dir.exists()) dir.mkdirs()
            val main = mainFile(key)
            val backup = backupFile(key)
            val temp = tempFile(key)
            runCatching { if (temp.exists()) temp.delete() }
            FileOutputStream(temp).use { out ->
                out.write(text.toByteArray(Charsets.UTF_8))
                out.flush()
                runCatching { out.fd.sync() }
            }
            // Keep the last good value as a backup before replacing it.
            if (main.isFile && main.length() > 0L && readValid(main) != null) {
                runCatching {
                    Files.copy(main.toPath(), backup.toPath(), StandardCopyOption.REPLACE_EXISTING)
                }
            }
            try {
                Files.move(
                    temp.toPath(),
                    main.toPath(),
                    StandardCopyOption.REPLACE_EXISTING,
                    StandardCopyOption.ATOMIC_MOVE
                )
            } catch (_: Exception) {
                Files.move(temp.toPath(), main.toPath(), StandardCopyOption.REPLACE_EXISTING)
            }
            true
        }.getOrDefault(false)
    }

    /** Deletes every saved copy of one key, for example a value that cannot be parsed. */
    fun discard(key: String) {
        synchronized(this) {
            runCatching { mainFile(key).delete() }
            runCatching { backupFile(key).delete() }
            runCatching { tempFile(key).delete() }
        }
    }
}
