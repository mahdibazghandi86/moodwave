package com.moodwave.player

import com.moodwave.player.audio.lyrics.LyricsPcmDecoder
import com.moodwave.player.audio.separation.StemWavWriter
import com.moodwave.player.model.ExtractionState
import com.moodwave.player.model.ExtractionStatus
import com.moodwave.player.model.ExtractionTransitions
import com.moodwave.player.model.LyricLine
import com.moodwave.player.model.LyricsDoc
import com.moodwave.player.model.LyricsSource
import com.moodwave.player.model.buildWhisperDoc
import com.moodwave.player.model.resolveLyrics
import com.moodwave.player.model.WhisperSegment
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

/** Audio prep and rules around the extraction flow. */
class LyricsExtractorTest {

    @get:Rule
    val temp = TemporaryFolder()

    private fun stemFile(frames: Int, vocalL: Float, vocalR: Float, music: Float): File {
        val file = File(temp.root, "stem.wav")
        StemWavWriter(file).use { writer ->
            for (i in 0 until frames) writer.writeFrame(vocalL, vocalR, music, -music)
        }
        return file
    }

    @Test
    fun vocalStemUsesOnlyVocalChannelsAndResamplesTo16k() {
        val frames = 4410 // 0.1 second at 44.1 kHz
        val file = stemFile(frames, 0.4f, 0.2f, 0.9f)
        val pcm = LyricsPcmDecoder.decodeVocalStem(file)
        assertTrue(pcm != null)
        assertEquals(1600, pcm!!.size) // 0.1s at 16 kHz
        // mono vocal = (0.4 + 0.2) / 2 = 0.3; music channels are ignored
        assertEquals(0.3f, pcm[10], 0.03f)
        assertTrue(pcm.all { it in -1f..1f })
    }

    @Test
    fun invalidStemReturnsNull() {
        val broken = File(temp.root, "broken.wav")
        broken.writeBytes(byteArrayOf(1, 2, 3, 4, 5))
        assertNull(LyricsPcmDecoder.decodeVocalStem(broken))
        assertNull(LyricsPcmDecoder.decodeVocalStem(File(temp.root, "missing.wav")))
    }

    @Test
    fun silentStemIsStillReadable() {
        val file = stemFile(1000, 0f, 0f, 0.8f)
        val pcm = LyricsPcmDecoder.decodeVocalStem(file)
        assertTrue(pcm != null && pcm.isNotEmpty())
        assertTrue(pcm!!.all { kotlin.math.abs(it) < 0.0001f })
    }

    @Test
    fun extractionStatusMarksBusyOnlyWhileRunning() {
        val preparing = ExtractionTransitions.beginPreparing(42L)
        assertTrue(preparing.busy)
        assertTrue(ExtractionTransitions.transcribing(42L).busy)
        assertFalse(ExtractionTransitions.done(42L).busy)
        assertFalse(ExtractionTransitions.error(42L, "boom").busy)
        assertFalse(ExtractionTransitions.cancelled(42L).busy)
        assertEquals(42L, preparing.trackId)
        assertEquals(ExtractionState.ERROR, ExtractionTransitions.error(42L, "boom").state)
    }

    @Test
    fun extractionProgressStaysValidAfterNativeCallback() {
        val running = ExtractionTransitions.transcribing(7L, 0.05f)
        assertEquals(0.5f, ExtractionTransitions.progress(running, 0.5f).progress, 0.001f)
        assertEquals(1f, ExtractionTransitions.progress(running, 2f).progress, 0.001f)
        val finished = ExtractionTransitions.done(7L)
        assertEquals(1f, finished.progress, 0.0001f)
    }

    @Test
    fun failedExtractionDocIsNotSavedByResolverRules() {
        // A new Whisper result replaces the doc only when lines exist; blank result is empty.
        val emptyDoc = buildWhisperDoc(listOf(WhisperSegment(0L, 1000L, "   ")))
        assertTrue(emptyDoc.isEmpty)
        val existing = LyricsDoc(listOf(LyricLine(text = "old")), source = LyricsSource.LRCLIB)
        val resolved = resolveLyrics(null, existing)
        assertEquals("old", resolved.lines.single().text)
    }

    @Test
    fun extractionStatusDefaultIsIdle() {
        val status = ExtractionStatus()
        assertEquals(ExtractionState.IDLE, status.state)
        assertFalse(status.busy)
    }

    @Test
    fun extractionErrorKeepsTheSpecificReason() {
        val status = ExtractionTransitions.error(7L, "Whisper model file missing")
        assertEquals(ExtractionState.ERROR, status.state)
        assertEquals(7L, status.trackId)
        assertEquals("Whisper model file missing", status.message)
        assertEquals("Transcription failed", ExtractionTransitions.error(7L, " ").message)
    }
}
