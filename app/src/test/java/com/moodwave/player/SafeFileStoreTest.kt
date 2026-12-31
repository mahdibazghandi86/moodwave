package com.moodwave.player

import com.moodwave.player.data.SafeFileStore
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.io.File
import java.nio.file.Files

/**
 * Tests the crash-safe store used for every saved value (features, mix,
 * settings, likes). A half-written or damaged file must be dropped and the
 * app must start clean, never crash and never stay broken.
 */
class SafeFileStoreTest {
    private lateinit var dir: File

    @Before
    fun setUp() {
        dir = Files.createTempDirectory("moodwave-store-test").toFile()
    }

    @After
    fun tearDown() {
        dir.deleteRecursively()
    }

    /** Same idea as the app validator: the text must be complete JSON, not cut off. */
    private fun looksCompleteJson(raw: String): Boolean {
        val text = raw.trim()
        if (text.isEmpty()) return false
        if (!text.startsWith("{") && !text.startsWith("[")) return false
        var depth = 0
        var inString = false
        var escaped = false
        for (c in raw) {
            if (inString) {
                if (escaped) escaped = false
                else if (c == '\\') escaped = true
                else if (c == '"') inString = false
                continue
            }
            when (c) {
                '"' -> inString = true
                '{', '[' -> depth++
                '}', ']' -> {
                    depth--
                    if (depth < 0) return false
                }
            }
        }
        return depth == 0 && !inString
    }

    private fun store(legacy: (String) -> String? = { null }) =
        SafeFileStore(dir, legacy = legacy, validate = ::looksCompleteJson)

    private fun file(name: String) = File(dir, name)

    @Test
    fun writesAndReadsBack() {
        val s = store()
        val text = """{"10":{"e":0.5,"es":71}}"""
        assertTrue(s.write("audio_features_v1", text))
        assertEquals(text, s.read("audio_features_v1"))
        assertTrue(file("audio_features_v1.json").exists())
    }

    @Test
    fun missingKeyReturnsNullAndCreatesNoFile() {
        val s = store()
        assertNull(s.read("playback_settings_v1"))
        assertFalse(file("playback_settings_v1.json").exists())
    }

    @Test
    fun corruptMainFileIsDiscardedAndNullIsReturned() {
        val s = store()
        s.write("daily_mix_v1", """{"date":"2026-12-31","entries":[{"id":1}]}""")
        // Simulate a write cut in half.
        file("daily_mix_v1.json").writeText("""{"date":"2026-12-""")
        assertNull(s.read("daily_mix_v1"))
        assertFalse("broken file must be deleted", file("daily_mix_v1.json").exists())

        // The app can rebuild the value and save it again.
        val rebuilt = """{"date":"2026-12-31","entries":[]}"""
        assertTrue(s.write("daily_mix_v1", rebuilt))
        assertEquals(rebuilt, s.read("daily_mix_v1"))
    }

    @Test
    fun corruptMainFallsBackToBackupAndRestoresIt() {
        val s = store()
        val first = """{"vol":1.0}"""
        val second = """{"vol":1.5}"""
        s.write("playback_settings_v1", first)
        s.write("playback_settings_v1", second)
        assertTrue("backup of the last good value exists", file("playback_settings_v1.json.bak").exists())

        file("playback_settings_v1.json").writeText("not json at all")
        assertEquals("the last good copy is restored", first, s.read("playback_settings_v1"))
        assertEquals("main file is repaired", first, file("playback_settings_v1.json").readText())
    }

    @Test
    fun corruptMainAndBackupAreBothDeleted() {
        val s = store()
        s.write("audio_features_v1", """{"1":{"e":0.4}}""")
        s.write("audio_features_v1", """{"1":{"e":0.6}}""")
        file("audio_features_v1.json").writeText("""{"1":{"e":""")
        file("audio_features_v1.json.bak").writeText("""{"1":""")
        assertNull(s.read("audio_features_v1"))
        assertFalse(file("audio_features_v1.json").exists())
        assertFalse(file("audio_features_v1.json.bak").exists())
        assertTrue(s.write("audio_features_v1", """{"1":{"e":0.7}}"""))
        assertEquals("""{"1":{"e":0.7}}""", s.read("audio_features_v1"))
    }

    @Test
    fun emptyMainFileIsTreatedAsCorrupt() {
        val s = store()
        s.write("temp_likes_v1", "[]")
        file("temp_likes_v1.json").writeText("")
        assertNull(s.read("temp_likes_v1"))
        assertFalse(file("temp_likes_v1.json").exists())
    }

    @Test
    fun leftoverTempFileFromACrashIsRemovedAndIgnored() {
        val s = store()
        val good = """{"folders":["Music"]}"""
        s.write("sets_v1", good)
        file("sets_v1.json.tmp").writeText("half written value")
        assertEquals(good, s.read("sets_v1"))
        assertFalse("leftover temp file must be cleaned", file("sets_v1.json.tmp").exists())
    }

    @Test
    fun newWriteReplacesLeftoverTempFile() {
        val s = store()
        file("track_tags_v1.json.tmp").writeText("{broken")
        assertTrue(s.write("track_tags_v1", """{"5":["Rap"]}"""))
        assertEquals("""{"5":["Rap"]}""", s.read("track_tags_v1"))
        assertFalse(file("track_tags_v1.json.tmp").exists())
    }

    @Test
    fun oldSharedPreferencesValueIsMovedToFileOnce() {
        var legacyCalls = 0
        val legacyText = """{"speed":1.25}"""
        val s = store(legacy = { key ->
            legacyCalls++
            if (key == "playback_settings_v1") legacyText else null
        })
        assertEquals(legacyText, s.read("playback_settings_v1"))
        assertEquals("value is now saved as a file", legacyText, file("playback_settings_v1.json").readText())
        assertEquals(legacyText, s.read("playback_settings_v1"))
        assertEquals("legacy store is only read when no file exists", 1, legacyCalls)
    }

    @Test
    fun brokenLegacyValueIsIgnored() {
        val s = store(legacy = { """{"cut off":""" })
        assertNull(s.read("playback_settings_v1"))
        assertFalse(file("playback_settings_v1.json").exists())
    }

    @Test
    fun legacyCallbackErrorDoesNotCrash() {
        val s = store(legacy = { throw IllegalStateException("SharedPreferences broken") })
        assertNull(s.read("playback_settings_v1"))
    }

    @Test
    fun twoKeysStayIndependentWhenOneIsCorrupt() {
        val s = store()
        val features = """{"1":{"e":0.8}}"""
        val likes = """[[1,2,3,1]]"""
        s.write("audio_features_v1", features)
        s.write("temp_likes_v1", likes)
        file("temp_likes_v1.json").writeText("[[")

        assertNull(s.read("temp_likes_v1"))
        assertEquals("a broken value does not touch other data", features, s.read("audio_features_v1"))
        assertEquals(features, file("audio_features_v1.json").readText())
    }
}
