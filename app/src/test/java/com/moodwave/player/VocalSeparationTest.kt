package com.moodwave.player

import androidx.media3.common.C
import androidx.media3.common.audio.AudioProcessor
import com.moodwave.player.audio.separation.StemCache
import com.moodwave.player.audio.separation.StemMixAudioProcessor
import com.moodwave.player.audio.separation.StemWav
import com.moodwave.player.audio.separation.StemWavWriter
import com.moodwave.player.model.MDX_CHUNK_FRAMES
import com.moodwave.player.model.MDX_COMPENSATE
import com.moodwave.player.model.MDX_DIM_F
import com.moodwave.player.model.MDX_HOP
import com.moodwave.player.model.MDX_N_FFT
import com.moodwave.player.model.ModelState
import com.moodwave.player.model.PlaybackSettings
import com.moodwave.player.model.STEM_CHANNELS
import com.moodwave.player.model.STEM_SAMPLE_RATE
import com.moodwave.player.model.Track
import com.moodwave.player.model.VOCAL_MODEL_DOWNLOAD_URL
import com.moodwave.player.model.VOCAL_MODEL_FILE_NAME
import com.moodwave.player.model.VOCAL_MODEL_SHA256
import com.moodwave.player.model.VOCAL_MODEL_SIZE_BYTES
import com.moodwave.player.model.VOCAL_MODEL_VERSION
import com.moodwave.player.model.VocalModelStatus
import com.moodwave.player.model.VocalModelTransitions
import com.moodwave.player.model.clampVocalGain
import com.moodwave.player.model.mixGainSample
import com.moodwave.player.model.separationErrorText
import com.moodwave.player.model.separationTargets
import com.moodwave.player.model.shouldQueuePreparation
import com.moodwave.player.model.shouldUseStem
import com.moodwave.player.model.stemCacheFileName
import com.moodwave.player.model.stemCacheKey
import com.moodwave.player.model.verifyModelFile
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder

/** Vocal separation: settings, mix math, cache files, model checks and download states. */
class VocalSeparationTest {

    @get:Rule
    val temp = TemporaryFolder()

    private fun track(
        id: Long = 1L,
        modified: Long = 1_700_000_000L,
        size: Long = 4_000_000L
    ) = Track(
        id = id,
        title = "Song $id",
        artist = "Artist",
        album = "Album",
        albumId = 1L,
        durationMs = 180_000L,
        genre = "Pop",
        year = 2024,
        trackNumber = 1,
        dateAddedSec = 1_700_000_000L,
        dateModifiedSec = modified,
        uri = "content://media/external/audio/media/$id",
        albumArtUri = "",
        mimeType = "audio/mpeg",
        folder = "Music",
        filePath = "/Music/song$id.mp3",
        fileSize = size
    )

    private fun writeStem(file: File, frames: Int = 64) {
        StemWavWriter(file).use { writer ->
            for (i in 0 until frames) {
                writer.writeFrame(0.1f, -0.1f, 0.5f, -0.5f)
            }
        }
    }

    // ------------------------------------------------------------ settings

    @Test
    fun separationIsOffByDefaultWithBothSlidersAt100() {
        val s = PlaybackSettings()
        assertFalse(s.vocalSeparationEnabled)
        assertEquals(1f, s.vocalGain, 0.0001f)
        assertEquals(1f, s.musicGain, 0.0001f)
    }

    @Test
    fun resetReturnsSeparationToDefaults() {
        val changed = PlaybackSettings(accent = "blue").copy(
            vocalSeparationEnabled = true,
            vocalGain = 0.2f,
            musicGain = 0.4f
        )
        val reset = PlaybackSettings(accent = changed.accent)
        assertFalse(reset.vocalSeparationEnabled)
        assertEquals(1f, reset.vocalGain, 0.0001f)
        assertEquals(1f, reset.musicGain, 0.0001f)
        assertEquals("blue", reset.accent)
    }

    @Test
    fun gainsAreClampedToZeroOneAndBadValuesBecomeOne() {
        assertEquals(0f, clampVocalGain(-0.5f), 0.0001f)
        assertEquals(0f, clampVocalGain(0f), 0.0001f)
        assertEquals(0.35f, clampVocalGain(0.35f), 0.0001f)
        assertEquals(1f, clampVocalGain(2.5f), 0.0001f)
        assertEquals(1f, clampVocalGain(Float.NaN), 0.0001f)
        assertEquals(1f, clampVocalGain(Float.POSITIVE_INFINITY), 0.0001f)
    }

    // ------------------------------------------------------------ mix math

    @Test
    fun musicOnlyWhenVocalGainIsZero() {
        assertEquals(0.4f, mixGainSample(vocal = 0.9f, music = 0.4f, vocalGain = 0f, musicGain = 1f), 0.0001f)
    }

    @Test
    fun vocalOnlyWhenMusicGainIsZero() {
        assertEquals(0.9f, mixGainSample(vocal = 0.9f, music = 0.4f, vocalGain = 1f, musicGain = 0f), 0.0001f)
    }

    @Test
    fun bothAtHundredSumTheTwoStems() {
        assertEquals(0.65f, mixGainSample(0.25f, 0.4f, 1f, 1f), 0.0001f)
        assertEquals(-0.65f, mixGainSample(-0.25f, -0.4f, 1f, 1f), 0.0001f)
    }

    @Test
    fun halfGainsReduceBothStems() {
        assertEquals(0.2f, mixGainSample(0.2f, 0.4f, 0.5f, 0.25f), 0.0001f)
    }

    @Test
    fun stemProcessorConvertsFourChannelsToStereoAndReportsIt() {
        val processor = StemMixAudioProcessor()
        val stemFormat = AudioProcessor.AudioFormat(
            STEM_SAMPLE_RATE,
            STEM_CHANNELS,
            C.ENCODING_PCM_16BIT
        )
        val outFormat = processor.configure(stemFormat)
        assertTrue("four-channel stem activates the mixer", processor.isActive())
        assertEquals(2, outFormat.channelCount)
        assertEquals(STEM_SAMPLE_RATE, outFormat.sampleRate)
        assertEquals(C.ENCODING_PCM_16BIT, outFormat.encoding)

        processor.flush()
        processor.vocalGain = 1f
        processor.musicGain = 1f
        val input = ByteBuffer.allocateDirect(3 * 8).order(ByteOrder.LITTLE_ENDIAN)
        repeat(3) {
            input.putShort(1000)
            input.putShort((-1000).toShort())
            input.putShort(2000)
            input.putShort((-2000).toShort())
        }
        input.flip()
        processor.queueInput(input)
        val out = processor.output.order(ByteOrder.LITTLE_ENDIAN)
        assertEquals(3 * 4, out.remaining())
        val expectedL = (mixGainSample(1000f / 32768f, 2000f / 32768f, 1f, 1f) * 32767f).toInt()
        val expectedR = (mixGainSample(-1000f / 32768f, -2000f / 32768f, 1f, 1f) * 32767f).toInt()
        repeat(3) {
            assertEquals(expectedL, out.short.toInt())
            assertEquals(expectedR, out.short.toInt())
        }

        processor.flush()
        processor.vocalGain = 0f
        processor.musicGain = 1f
        input.rewind()
        processor.queueInput(input)
        val musicOnly = processor.output.order(ByteOrder.LITTLE_ENDIAN)
        repeat(3) {
            assertEquals((2000f / 32768f * 32767f).toInt(), musicOnly.short.toInt())
            assertEquals((-2000f / 32768f * 32767f).toInt(), musicOnly.short.toInt())
        }
    }

    @Test
    fun stemProcessorBypassesNormalStereoAudio() {
        val processor = StemMixAudioProcessor()
        val stereo = AudioProcessor.AudioFormat(44100, 2, C.ENCODING_PCM_16BIT)
        val outFormat = processor.configure(stereo)
        assertFalse("two-channel songs must pass through unchanged", processor.isActive())
        assertEquals(AudioProcessor.AudioFormat.NOT_SET, outFormat)
    }

    @Test
    fun mixNeverClipsAndDropsBrokenSamples() {
        assertEquals(1f, mixGainSample(1f, 1f, 1f, 1f), 0.0001f)
        assertEquals(-1f, mixGainSample(-1f, -1f, 1f, 1f), 0.0001f)
        assertEquals(0.0f, mixGainSample(Float.NaN, 0f, 1f, 1f), 0.0001f)
        assertEquals(0.5f, mixGainSample(Float.NaN, 0.5f, 1f, 1f), 0.0001f)
    }

    // ------------------------------------------------------------ cache

    @Test
    fun cacheKeyIncludesTrackFileAndModelVersion() {
        val key = stemCacheKey(7L, 1234L, 5678L, VOCAL_MODEL_VERSION)
        assertEquals("7_1234_5678_$VOCAL_MODEL_VERSION", key)
        assertNotEquals(key, stemCacheKey(7L, 1235L, 5678L, VOCAL_MODEL_VERSION))
        assertNotEquals(key, stemCacheKey(7L, 1234L, 5679L, VOCAL_MODEL_VERSION))
        assertNotEquals(key, stemCacheKey(7L, 1234L, 5678L, VOCAL_MODEL_VERSION + 1))
        assertTrue(stemCacheFileName(1L, 2L, 3L).endsWith(".wav"))
    }

    @Test
    fun sourceIsChosenBySwitchModelAndCacheState() {
        assertFalse("off always uses the original", shouldUseStem(false, true, true))
        assertFalse("missing model uses the original", shouldUseStem(true, false, true))
        assertFalse("missing cache uses the original", shouldUseStem(true, true, false))
        assertTrue(shouldUseStem(true, true, true))
        assertFalse("off never queues work", shouldQueuePreparation(false, true, false))
        assertFalse("missing model never queues work", shouldQueuePreparation(true, false, false))
        assertFalse("valid cache is not processed again", shouldQueuePreparation(true, true, true))
        assertTrue(shouldQueuePreparation(true, true, false))
    }

    @Test
    fun fourChannelWavHeaderRoundTrips() {
        val file = File(temp.root, "stem.wav")
        writeStem(file, frames = 100)
        val info = StemWav.readHeader(file)
        assertEquals(STEM_SAMPLE_RATE, info?.sampleRate)
        assertEquals(4, info?.channels)
        assertEquals(16, info?.bitsPerSample)
        assertEquals(100L * 4 * 2, info?.dataBytes)
        assertEquals(44 + 100 * 8L, file.length())
    }

    @Test
    fun brokenOrTruncatedStemFilesAreRejected() {
        val good = File(temp.root, "good.wav")
        writeStem(good)
        assertTrue(StemWav.isValidStemFile(good))
        val empty = File(temp.root, "empty.wav").apply { writeBytes(ByteArray(0)) }
        assertFalse(StemWav.isValidStemFile(empty))
        val bad = File(temp.root, "bad.wav").apply { writeText("not a wav file at all, just text padding here") }
        assertFalse(StemWav.isValidStemFile(bad))
        val truncated = File(temp.root, "truncated.wav").apply {
            val bytes = good.readBytes()
            writeBytes(bytes.copyOf(44 + 8))
        }
        assertFalse("truncated data is rejected", StemWav.isValidStemFile(truncated))
        assertNull(StemWav.parseHeader(ByteArray(12)))
    }

    @Test
    fun cacheFindsValidStemAndRejectsChangedFile() {
        val dir = temp.newFolder("stems")
        val cache = StemCache(dir)
        val t = track(id = 4L)
        val file = cache.fileFor(t)
        assertFalse(cache.hasValid(t))
        writeStem(file)
        assertTrue(cache.hasValid(t))
        // A different file date or size gives a different cache entry.
        val changed = t.copy(dateModifiedSec = t.dateModifiedSec + 1)
        assertFalse(cache.hasValid(changed))
        assertNotEquals(cache.fileFor(t).name, cache.fileFor(changed).name)
    }

    @Test
    fun commitPutsStemInPlaceAndRejectsBrokenTemp() {
        val dir = temp.newFolder("commit")
        val cache = StemCache(dir)
        val t = track()
        val goodTemp = cache.tempFile(t)
        writeStem(goodTemp)
        assertTrue(cache.commit(goodTemp, cache.fileFor(t)))
        assertTrue(cache.hasValid(t))
        assertFalse("temp file is gone", goodTemp.exists())

        val badTemp = cache.tempFile(track(id = 9L))
        badTemp.writeText("broken")
        assertFalse(cache.commit(badTemp, cache.fileFor(track(id = 9L))))
        assertFalse(cache.hasValid(track(id = 9L)))
    }

    @Test
    fun cacheEvictsOldestFilesOverLimit() {
        val dir = temp.newFolder("lru")
        val t1 = track(id = 1L)
        val t2 = track(id = 2L)
        val t3 = track(id = 3L)
        val cache = StemCache(dir, maxBytes = 1800L)
        val f1 = cache.fileFor(t1)
        val f2 = cache.fileFor(t2)
        val f3 = cache.fileFor(t3)
        writeStem(f1, frames = 100) // 844 bytes
        writeStem(f2, frames = 100)
        writeStem(f3, frames = 100)
        f1.setLastModified(1_000_000L)
        f2.setLastModified(2_000_000L)
        f3.setLastModified(3_000_000L)
        cache.evictIfNeeded(keep = f3)
        assertFalse("oldest is deleted", f1.exists())
        assertTrue("newest kept", f3.exists())
        assertTrue("cache fits the limit", cache.totalBytes() <= 1800L)
    }

    // ------------------------------------------------------------ model

    @Test
    fun modelCheckRequiresExactSizeAndHash() {
        assertTrue(verifyModelFile(VOCAL_MODEL_SIZE_BYTES, VOCAL_MODEL_SHA256))
        assertTrue(verifyModelFile(VOCAL_MODEL_SIZE_BYTES, VOCAL_MODEL_SHA256.uppercase()))
        assertFalse(verifyModelFile(VOCAL_MODEL_SIZE_BYTES - 1, VOCAL_MODEL_SHA256))
        assertFalse(verifyModelFile(VOCAL_MODEL_SIZE_BYTES, "0".repeat(64)))
        assertTrue(VOCAL_MODEL_FILE_NAME.endsWith(".onnx"))
    }

    @Test
    fun downloadStatusFollowsTheExpectedStates() {
        val idle = VocalModelStatus()
        assertEquals(ModelState.NOT_INSTALLED, idle.state)
        assertFalse(idle.busy)
        val downloading = VocalModelTransitions.beginDownload(idle)
        assertEquals(ModelState.DOWNLOADING, downloading.state)
        assertTrue(downloading.busy)
        val half = VocalModelTransitions.progress(downloading, 0.5f)
        assertEquals(0.5f, half.progress, 0.0001f)
        assertEquals("progress stays in 0..1", 1f, VocalModelTransitions.progress(downloading, 9f).progress, 0.0001f)
        val verifying = VocalModelTransitions.beginVerify(half)
        assertEquals(ModelState.VERIFYING, verifying.state)
        val installed = VocalModelTransitions.verified(true)
        assertEquals(ModelState.INSTALLED, installed.state)
        assertTrue(installed.installed)
        assertFalse("installed model cannot start another download", VocalModelTransitions.beginDownload(installed).state == ModelState.DOWNLOADING)
        val failed = VocalModelTransitions.verified(false, "Model check failed")
        assertEquals(ModelState.ERROR, failed.state)
        assertEquals("Model check failed", failed.message)
        assertTrue(VocalModelTransitions.beginDownload(failed).state == ModelState.DOWNLOADING)
        assertEquals(ModelState.NOT_INSTALLED, VocalModelTransitions.cancelled().state)
        assertEquals(ModelState.ERROR, VocalModelTransitions.failed("Download failed").state)
    }

    @Test
    fun freshCacheCreatesFolderBeforeWritingTempFile() {
        val dir = File(temp.root, "fresh/vocal_stems")
        assertFalse("folder starts missing", dir.exists())
        val cache = StemCache(dir)
        val t = track()
        val tmp = cache.tempFile(t)
        assertTrue("temp folder exists before the separator opens the file", tmp.parentFile?.isDirectory == true)
        writeStem(tmp)
        assertTrue(cache.commit(tmp, cache.fileFor(t)))
        assertTrue(cache.hasValid(t))
    }

    @Test
    fun separationTargetsPrepareCurrentThenNextAndSkipCached() {
        assertEquals(listOf(1L, 2L), separationTargets(true, true, 1L, false, 2L, false))
        assertEquals(listOf(2L), separationTargets(true, true, 1L, true, 2L, false))
        assertEquals(listOf(1L), separationTargets(true, true, 1L, false, 1L, false))
        assertEquals(emptyList<Long>(), separationTargets(true, true, 1L, true, 2L, true))
        assertEquals(emptyList<Long>(), separationTargets(false, true, 1L, false, 2L, false))
        assertEquals(emptyList<Long>(), separationTargets(true, false, 1L, false, 2L, false))
        assertEquals(listOf(2L), separationTargets(true, true, null, true, 2L, false))
    }

    @Test
    fun separationErrorsAreShortAndClassified() {
        assertTrue(separationErrorText(UnsatisfiedLinkError("missing")).contains("unsupported device"))
        assertTrue(separationErrorText(OutOfMemoryError()).contains("unsupported device"))
        assertEquals("cache write failed", separationErrorText(java.io.FileNotFoundException("missing")))
        assertTrue(separationErrorText(IllegalStateException("boom")).startsWith("engine failed"))
        assertEquals("engine failed", separationErrorText(null))
    }

    @Test
    fun modelNameAndMdxInputParametersMatchPinnedFiles() {
        assertEquals("UVR-MDX-NET-Voc_FT.onnx", VOCAL_MODEL_FILE_NAME)
        assertTrue(VOCAL_MODEL_DOWNLOAD_URL.endsWith(VOCAL_MODEL_FILE_NAME))
        assertEquals(44_100, STEM_SAMPLE_RATE)
        assertEquals(4, STEM_CHANNELS)
        assertEquals(7680, MDX_N_FFT)
        assertEquals(1024, MDX_HOP)
        assertEquals(3072, MDX_DIM_F)
        assertEquals(256, MDX_CHUNK_FRAMES)
        assertEquals(1.021f, MDX_COMPENSATE, 0.0001f)
    }
}
