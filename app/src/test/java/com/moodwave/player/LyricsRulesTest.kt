package com.moodwave.player

import com.moodwave.player.model.ExtractionState
import com.moodwave.player.model.ExtractionTransitions
import com.moodwave.player.model.LyricLine
import com.moodwave.player.model.LyricsAudioSource
import com.moodwave.player.model.LyricsDoc
import com.moodwave.player.model.LyricsSource
import com.moodwave.player.model.WHISPER_MODEL_DOWNLOAD_URL
import com.moodwave.player.model.WHISPER_MODEL_FILE_NAME
import com.moodwave.player.model.WHISPER_MODEL_SHA256
import com.moodwave.player.model.WHISPER_MODEL_SIZE_BYTES
import com.moodwave.player.model.WHISPER_SAMPLE_RATE
import com.moodwave.player.model.WhisperSegment
import com.moodwave.player.model.activeLineIndex
import com.moodwave.player.model.buildWhisperDoc
import com.moodwave.player.model.chooseLyricsAudioSource
import com.moodwave.player.model.detectLanguage
import com.moodwave.player.model.formatLrc
import com.moodwave.player.model.isRtlText
import com.moodwave.player.model.lyricsSourceLabel
import com.moodwave.player.model.parseLyricsText
import com.moodwave.player.model.resolveLyrics
import com.moodwave.player.model.verifyWhisperModelFile
import com.moodwave.player.model.whisperErrorText
import com.moodwave.player.model.whisperSegmentsToLines
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class LyricsRulesTest {

    // ------------------------------------------------------------- LRC parser

    @Test
    fun parsesBasicLrcTimestamps() {
        val parsed = parseLyricsText("[00:12.34] First line\n[01:05.5] Second line\n[02:03.123] Third")
        assertTrue(parsed.synced)
        assertEquals(3, parsed.lines.size)
        assertEquals(12_340L, parsed.lines[0].startMs)
        assertEquals(65_500L, parsed.lines[1].startMs)
        assertEquals(123_123L, parsed.lines[2].startMs)
        assertEquals("First line", parsed.lines[0].text)
    }

    @Test
    fun parsesMultipleTimestampsOnOneLine() {
        val parsed = parseLyricsText("[00:10.00][00:30.00] Chorus")
        assertTrue(parsed.synced)
        assertEquals(2, parsed.lines.size)
        assertEquals(10_000L, parsed.lines[0].startMs)
        assertEquals(30_000L, parsed.lines[1].startMs)
        assertEquals("Chorus", parsed.lines[0].text)
        assertEquals("Chorus", parsed.lines[1].text)
    }

    @Test
    fun offsetShiftsAndClampsTimes() {
        val parsed = parseLyricsText("[offset:500]\n[00:01.00] One\n[00:02.00] Two")
        assertEquals(1_500L, parsed.lines[0].startMs)
        assertEquals(2_500L, parsed.lines[1].startMs)
        val negative = parseLyricsText("[offset:-2000]\n[00:01.00] One")
        assertEquals(0L, negative.lines[0].startMs)
    }

    @Test
    fun metadataTagsAndBlankLinesAreIgnored() {
        val parsed = parseLyricsText("[ar:Artist]\n[ti:Title]\n\n[00:03.00] Line")
        assertTrue(parsed.synced)
        assertEquals(1, parsed.lines.size)
        assertEquals("Line", parsed.lines[0].text)
    }

    @Test
    fun plainTextFallsBackToUnsyncedLines() {
        val parsed = parseLyricsText("Hello world\r\n\r\nSecond line\r\n")
        assertFalse(parsed.synced)
        assertEquals(2, parsed.lines.size)
        assertNull(parsed.lines[0].startMs)
        assertEquals("Second line", parsed.lines[1].text)
    }

    @Test
    fun malformedLrcFallsBackWithoutCrash() {
        val parsed = parseLyricsText("[00:abc] broken\n[00:10.00]\njust text")
        assertFalse(parsed.synced)
        assertEquals(listOf("just text"), parsed.lines.map { it.text })
        assertTrue(parseLyricsText("   \n ").lines.isEmpty())
    }

    @Test
    fun persianLyricsKeepText() {
        val parsed = parseLyricsText("[00:05.00] دلم گرفته\n[00:09.00] باران می‌بارد")
        assertTrue(parsed.synced)
        assertEquals("دلم گرفته", parsed.lines[0].text)
        assertEquals("باران می‌بارد", parsed.lines[1].text)
    }

    @Test
    fun formatLrcWritesTimestampsForTimedLinesAndPlainForUntimed() {
        val lrc = formatLrc(listOf(LyricLine(12_340L, null, "A"), LyricLine(65_500L, null, "B")))
        assertEquals("[00:12.34] A\n[01:05.50] B", lrc)
        assertEquals("A\nB", formatLrc(listOf(LyricLine(text = "A"), LyricLine(text = "B"))))
        assertEquals("", formatLrc(emptyList()))
    }

    // ---------------------------------------------------------- active line

    @Test
    fun activeLineTracksPositionAndBoundaries() {
        val lines = listOf(
            LyricLine(1_000L, null, "a"),
            LyricLine(2_000L, null, "b"),
            LyricLine(3_000L, null, "c")
        )
        assertEquals(-1, activeLineIndex(lines, 0L))
        assertEquals(-1, activeLineIndex(lines, 999L))
        assertEquals(0, activeLineIndex(lines, 1_000L))
        assertEquals(0, activeLineIndex(lines, 1_999L))
        assertEquals(1, activeLineIndex(lines, 2_000L))
        assertEquals(2, activeLineIndex(lines, 9_999L))
        assertEquals(-1, activeLineIndex(lines, -5L))
    }

    @Test
    fun activeLineIsMinusOneForPlainOrEmpty() {
        val plain = listOf(LyricLine(text = "no time"))
        assertEquals(-1, activeLineIndex(plain, 10_000L))
        assertEquals(-1, activeLineIndex(emptyList(), 10_000L))
    }

    // ------------------------------------------------------------------ RTL

    @Test
    fun detectsPersianAndArabicAsRtl() {
        assertTrue(isRtlText("سلام دنیا"))
        assertTrue(isRtlText("۱۲۳ سلام"))
        assertTrue(isRtlText("مرحبا"))
        assertFalse(isRtlText("Hello world"))
        assertFalse(isRtlText("12345 !!"))
        assertTrue(isRtlText("سلام hello"))
        assertFalse(isRtlText("hello سلام"))
    }

    @Test
    fun detectsLanguageFromFirstStrongText() {
        assertEquals("fa", detectLanguage(listOf(LyricLine(text = "سلام"))))
        assertEquals("en", detectLanguage(listOf(LyricLine(text = "Hello"))))
        assertEquals("", detectLanguage(emptyList()))
    }

    // ------------------------------------------------------------- resolver

    @Test
    fun manualLyricsWinOverSavedDoc() {
        val doc = LyricsDoc(lines = listOf(LyricLine(1_000L, null, "whisper")), synced = true, source = LyricsSource.WHISPER)
        val resolved = resolveLyrics("Manual line", doc)
        assertEquals(LyricsSource.MANUAL, resolved.source)
        assertEquals(listOf("Manual line"), resolved.lines.map { it.text })
        assertFalse(resolved.synced)
    }

    @Test
    fun manualLrcIsParsedAsSynced() {
        val resolved = resolveLyrics("[00:01.00] manual timed", null)
        assertEquals(LyricsSource.MANUAL, resolved.source)
        assertTrue(resolved.synced)
        assertEquals(1_000L, resolved.lines[0].startMs)
    }

    @Test
    fun blankManualFallsBackToSavedDoc() {
        val doc = LyricsDoc(
            lines = listOf(LyricLine(1_000L, 2_000L, "سلام")),
            synced = true,
            source = LyricsSource.WHISPER
        )
        val resolved = resolveLyrics("  ", doc)
        assertEquals(LyricsSource.WHISPER, resolved.source)
        assertTrue(resolved.synced)
        assertEquals("fa", resolved.language)
    }

    @Test
    fun savedPlainDocDisablesSync() {
        val doc = LyricsDoc(lines = listOf(LyricLine(text = "plain")), synced = false, source = LyricsSource.LRCLIB)
        val resolved = resolveLyrics(null, doc)
        assertFalse(resolved.synced)
        assertEquals(LyricsSource.LRCLIB, resolved.source)
    }

    @Test
    fun emptySourcesGiveEmptyResolution() {
        val resolved = resolveLyrics(null, null)
        assertTrue(resolved.isEmpty)
        assertFalse(resolved.synced)
        assertEquals("No lyrics yet", lyricsSourceLabel(""))
        assertEquals("Extracted (Whisper)", lyricsSourceLabel(LyricsSource.WHISPER))
        assertEquals("Online (LRCLIB)", lyricsSourceLabel(LyricsSource.LRCLIB))
        assertEquals("Manual", lyricsSourceLabel(LyricsSource.MANUAL))
    }

    // ------------------------------------------------------------- Whisper

    @Test
    fun whisperModelVerificationChecksSizeAndSha() {
        assertTrue(verifyWhisperModelFile(WHISPER_MODEL_SIZE_BYTES, WHISPER_MODEL_SHA256))
        assertTrue(verifyWhisperModelFile(WHISPER_MODEL_SIZE_BYTES, WHISPER_MODEL_SHA256.uppercase()))
        assertFalse(verifyWhisperModelFile(WHISPER_MODEL_SIZE_BYTES - 1, WHISPER_MODEL_SHA256))
        assertFalse(verifyWhisperModelFile(WHISPER_MODEL_SIZE_BYTES, "00"))
    }

    @Test
    fun whisperModelUsesThePinnedRealFileHashAndName() {
        assertEquals(
            "422f1ae452ade6f30a004d7e5c6a43195e4433bc370bf23fac9cc591f01a8898",
            WHISPER_MODEL_SHA256
        )
        assertTrue(
            verifyWhisperModelFile(
                WHISPER_MODEL_SIZE_BYTES,
                "422f1ae452ade6f30a004d7e5c6a43195e4433bc370bf23fac9cc591f01a8898"
            )
        )
        assertFalse(
            "the old wrong hash must be rejected",
            verifyWhisperModelFile(
                WHISPER_MODEL_SIZE_BYTES,
                "f7281981ea64b4a35ef015429ccde6a35b6f8a0b576898f78743859120c3e8a4"
            )
        )
        assertEquals("ggml-base-q5_1.bin", WHISPER_MODEL_FILE_NAME)
        assertTrue(WHISPER_MODEL_DOWNLOAD_URL.endsWith(WHISPER_MODEL_FILE_NAME))
        assertEquals(16_000, WHISPER_SAMPLE_RATE)
    }

    @Test
    fun whisperErrorsAreShortAndClassified() {
        assertTrue(whisperErrorText(UnsatisfiedLinkError("missing")).contains("unsupported device"))
        assertTrue(whisperErrorText(OutOfMemoryError()).contains("unsupported device"))
        assertTrue(whisperErrorText(IllegalStateException("boom")).startsWith("Whisper engine failed"))
        assertEquals("Whisper engine failed", whisperErrorText(null))
    }

    @Test
    fun cachedVocalStemIsUsedEvenWithoutSwitchFlag() {
        assertEquals(LyricsAudioSource.VOCAL_STEM, chooseLyricsAudioSource(true))
        assertEquals(LyricsAudioSource.ORIGINAL, chooseLyricsAudioSource(false))
    }

    @Test
    fun whisperSegmentsBecomeSortedClampedTimedLines() {
        val lines = whisperSegmentsToLines(
            listOf(
                WhisperSegment(5_000L, 4_000L, " second\nline "),
                WhisperSegment(-100L, 900L, "first"),
                WhisperSegment(1_000L, 2_000L, "   ")
            )
        )
        assertEquals(2, lines.size)
        assertEquals("first", lines[0].text)
        assertEquals(0L, lines[0].startMs)
        assertEquals(900L, lines[0].endMs)
        assertEquals("second line", lines[1].text)
        assertEquals(5_000L, lines[1].endMs) // end never before start
        assertEquals(5_000L, lines[1].startMs)
    }

    @Test
    fun buildWhisperDocSetsSourceLanguageAndVersion() {
        val doc = buildWhisperDoc(listOf(WhisperSegment(0L, 1_000L, "سلام")), nowMs = 123L, modelVersion = 7)
        assertEquals(LyricsSource.WHISPER, doc.source)
        assertEquals("fa", doc.language)
        assertEquals(123L, doc.updatedAtMs)
        assertEquals(7, doc.modelVersion)
        assertTrue(doc.synced)
        assertFalse(doc.isEmpty)
    }

    // ----------------------------------------------------------- extraction

    @Test
    fun extractionTransitionsCoverStartProgressDoneErrorCancel() {
        val prep = ExtractionTransitions.beginPreparing(5L)
        assertEquals(ExtractionState.PREPARING, prep.state)
        assertTrue(prep.busy)
        val trans = ExtractionTransitions.transcribing(5L, 0.2f)
        assertEquals(ExtractionState.TRANSCRIBING, trans.state)
        assertEquals(0.2f, trans.progress, 0.0001f)
        assertEquals(0.5f, ExtractionTransitions.progress(trans, 0.5f).progress, 0.0001f)
        assertEquals(1f, ExtractionTransitions.progress(trans, 5f).progress, 0.0001f)
        assertEquals(0f, ExtractionTransitions.progress(trans, Float.NaN).progress, 0.0001f)
        val done = ExtractionTransitions.done(5L)
        assertEquals(ExtractionState.DONE, done.state)
        assertFalse(done.busy)
        assertEquals(done, ExtractionTransitions.progress(done, 0.1f))
        val error = ExtractionTransitions.error(5L, "")
        assertEquals(ExtractionState.ERROR, error.state)
        assertEquals("Transcription failed", error.message)
        val cancelled = ExtractionTransitions.cancelled(5L)
        assertEquals(ExtractionState.CANCELLED, cancelled.state)
        assertEquals("Cancelled", cancelled.message)
    }
}
