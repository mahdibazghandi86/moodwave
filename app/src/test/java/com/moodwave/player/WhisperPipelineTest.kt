package com.moodwave.player

import com.moodwave.player.model.LyricLine
import com.moodwave.player.model.LyricsDoc
import com.moodwave.player.model.LyricsSource
import com.moodwave.player.model.WHISPER_VAD_MODEL_SHA256
import com.moodwave.player.model.WHISPER_VAD_MODEL_SIZE_BYTES
import com.moodwave.player.model.WhisperLanguage
import com.moodwave.player.model.WhisperModelSize
import com.moodwave.player.model.WhisperSegment
import com.moodwave.player.model.buildWhisperDoc
import com.moodwave.player.model.cleanWhisperText
import com.moodwave.player.model.collapseRepeatedPhrases
import com.moodwave.player.model.editedLyricsDoc
import com.moodwave.player.model.isWhisperNonSpeechLine
import com.moodwave.player.model.normalizeForWhisper
import com.moodwave.player.model.verifyWhisperModelFile
import com.moodwave.player.model.verifyWhisperVadModelFile
import com.moodwave.player.model.whisperChunkRanges
import com.moodwave.player.model.whisperLanguageByCode
import com.moodwave.player.model.whisperModelByKey
import com.moodwave.player.model.whisperSegmentsToLines
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Rules for better Whisper input, chunking, model choice and cleaned output. */
class WhisperPipelineTest {

    @Test
    fun normalizationRemovesDcOffsetAndUsesFullPeak() {
        val out = normalizeForWhisper(floatArrayOf(0.5f, 0.7f))
        assertEquals(-0.95f, out[0], 0.001f)
        assertEquals(0.95f, out[1], 0.001f)
        val quiet = normalizeForWhisper(floatArrayOf(-0.1f, 0.0f, 0.1f))
        assertEquals(0.95f, quiet.maxOrNull()!!, 0.001f)
        val silent = normalizeForWhisper(FloatArray(10) { 0.0001f })
        assertTrue(silent.all { it == 0f })
        assertTrue(normalizeForWhisper(FloatArray(0)).isEmpty())
    }

    @Test
    fun normalizationKeepsSamplesInRange() {
        val out = normalizeForWhisper(floatArrayOf(Float.NaN, 1f, -1f, Float.POSITIVE_INFINITY))
        assertTrue(out.all { it.isFinite() && it in -1f..1f })
    }

    @Test
    fun chunkRangesSplitLongSongsWithOverlap() {
        val ranges = whisperChunkRanges(totalSamples = 1000, chunkSamples = 300, overlapSamples = 50)
        assertEquals(listOf(0 until 300, 250 until 550, 500 until 800, 750 until 1000), ranges)
        val short = whisperChunkRanges(totalSamples = 200, chunkSamples = 300, overlapSamples = 50)
        assertEquals(listOf(0 until 200), short)
        assertTrue(whisperChunkRanges(0, 300, 50).isEmpty())
    }

    @Test
    fun cleaningRemovesEmptyNonSpeechAndRepeatedLines() {
        val segments = listOf(
            WhisperSegment(0L, 1_000L, "   "),
            WhisperSegment(1_000L, 2_000L, "[Music]"),
            WhisperSegment(2_000L, 3_000L, " سلام "),
            WhisperSegment(3_000L, 4_000L, "سلام"),
            WhisperSegment(4_000L, 5_000L, "Hello\nworld"),
            WhisperSegment(5_000L, 6_000L, "...")
        )
        val lines = whisperSegmentsToLines(segments)
        assertEquals(2, lines.size)
        assertEquals("سلام", lines[0].text)
        assertEquals(2_000L, lines[0].startMs)
        assertEquals(4_000L, lines[0].endMs)
        assertEquals("Hello world", lines[1].text)
        assertEquals(4_000L, lines[1].startMs)
        assertEquals(5_000L, lines[1].endMs)
    }

    @Test
    fun cleaningHelpersHandleSpacesAndAnnotations() {
        assertEquals("a b", cleanWhisperText(" a\n\tb "))
        assertEquals("سلام دنیا", collapseRepeatedPhrases("سلام دنیا سلام دنیا سلام دنیا"))
        assertEquals("this is a line", collapseRepeatedPhrases("this is a line this is a line"))
        assertEquals("لالا لالا", collapseRepeatedPhrases("لالا لالا"))
        assertEquals("a b c", collapseRepeatedPhrases("a b c"))
        assertTrue(isWhisperNonSpeechLine(""))
        assertTrue(isWhisperNonSpeechLine("[Applause]"))
        assertTrue(isWhisperNonSpeechLine("..."))
        assertFalse(isWhisperNonSpeechLine("سلام دنیا"))
        assertFalse(isWhisperNonSpeechLine("Hello world"))
    }

    @Test
    fun whisperDocKeepsExplicitLanguage() {
        val doc = buildWhisperDoc(
            listOf(WhisperSegment(0L, 1_000L, "Hello")),
            nowMs = 123L,
            modelVersion = 2,
            languageCode = "fa"
        )
        assertEquals("fa", doc.language)
        assertEquals(LyricsSource.WHISPER, doc.source)
        assertEquals(2, doc.modelVersion)
    }

    @Test
    fun editedDocUpdatesLinesAndKeepsSource() {
        val original = LyricsDoc(
            lines = listOf(LyricLine(0L, 1_000L, "old")),
            synced = true,
            source = LyricsSource.WHISPER,
            language = "fa",
            updatedAtMs = 1L,
            modelVersion = 2
        )
        val updated = editedLyricsDoc(original, "خط اول\nخط دوم", nowMs = 99L)!!
        assertEquals(listOf("خط اول", "خط دوم"), updated.lines.map { it.text })
        assertFalse(updated.synced)
        assertEquals(LyricsSource.WHISPER, updated.source)
        assertEquals("fa", updated.language)
        assertEquals(99L, updated.updatedAtMs)
        assertNull(editedLyricsDoc(original, "   ", nowMs = 99L))
    }

    @Test
    fun modelAndLanguageChoicesArePinned() {
        assertEquals("base", whisperModelByKey(null).key)
        assertEquals(WhisperModelSize.SMALL, whisperModelByKey("small"))
        assertEquals(WhisperModelSize.MEDIUM, whisperModelByKey("MEDIUM"))
        assertTrue(verifyWhisperModelFile(WhisperModelSize.SMALL, 190_085_487L, WhisperModelSize.SMALL.sha256))
        assertFalse(verifyWhisperModelFile(WhisperModelSize.SMALL, 190_085_487L, WhisperModelSize.BASE.sha256))
        assertTrue(verifyWhisperVadModelFile(WHISPER_VAD_MODEL_SIZE_BYTES, WHISPER_VAD_MODEL_SHA256))
        assertFalse(verifyWhisperVadModelFile(WHISPER_VAD_MODEL_SIZE_BYTES - 1, WHISPER_VAD_MODEL_SHA256))
        assertEquals(WhisperLanguage.PERSIAN, whisperLanguageByCode(null))
        assertEquals(WhisperLanguage.ENGLISH, whisperLanguageByCode("en"))
        assertEquals("fa", WhisperLanguage.PERSIAN.code)
    }
}
