package com.moodwave.player

import com.moodwave.player.audio.lyrics.LyricsFormat
import com.moodwave.player.audio.lyrics.parseLrcLibResponse
import com.moodwave.player.model.LyricsSource
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.nio.charset.StandardCharsets

class LyricsFormatTest {

    // ---------------------------------------------------------------- ID3v2

    private fun id3v2(frames: ByteArray, version: Int = 3): ByteArray {
        val out = ByteArrayOutputStream()
        out.write("ID3".toByteArray(StandardCharsets.ISO_8859_1))
        out.write(version)
        out.write(0)
        out.write(0)
        val size = frames.size
        out.write((size shr 21) and 0x7F)
        out.write((size shr 14) and 0x7F)
        out.write((size shr 7) and 0x7F)
        out.write(size and 0x7F)
        out.write(frames)
        return out.toByteArray()
    }

    private fun frame(id: String, payload: ByteArray, version: Int = 3): ByteArray {
        val out = ByteArrayOutputStream()
        out.write(id.toByteArray(StandardCharsets.ISO_8859_1))
        val size = payload.size
        if (version == 4) {
            out.write((size shr 21) and 0x7F)
            out.write((size shr 14) and 0x7F)
            out.write((size shr 7) and 0x7F)
            out.write(size and 0x7F)
        } else {
            out.write((size shr 24) and 0xFF)
            out.write((size shr 16) and 0xFF)
            out.write((size shr 8) and 0xFF)
            out.write(size and 0xFF)
        }
        out.write(0)
        out.write(0)
        out.write(payload)
        return out.toByteArray()
    }

    private fun uslt(text: String, encoding: Int = 3, description: String = ""): ByteArray {
        val out = ByteArrayOutputStream()
        out.write(encoding)
        out.write("eng".toByteArray(StandardCharsets.ISO_8859_1))
        when (encoding) {
            3 -> {
                out.write(description.toByteArray(StandardCharsets.UTF_8))
                out.write(0)
                out.write(text.toByteArray(StandardCharsets.UTF_8))
            }
            1 -> {
                out.write(0xFF)
                out.write(0xFE)
                out.write(description.toByteArray(StandardCharsets.UTF_16LE))
                out.write(0); out.write(0)
                out.write(0xFF); out.write(0xFE)
                out.write(text.toByteArray(StandardCharsets.UTF_16LE))
            }
            else -> {
                out.write(description.toByteArray(StandardCharsets.ISO_8859_1))
                out.write(0)
                out.write(text.toByteArray(StandardCharsets.ISO_8859_1))
            }
        }
        return out.toByteArray()
    }

    private fun sylt(entries: List<Pair<Long, String>>, encoding: Int = 3): ByteArray {
        val out = ByteArrayOutputStream()
        out.write(encoding)
        out.write("eng".toByteArray(StandardCharsets.ISO_8859_1))
        out.write(2) // timestamp format: milliseconds
        out.write(1) // lyrics
        out.write(0) // empty descriptor
        for ((time, text) in entries) {
            out.write(text.toByteArray(StandardCharsets.UTF_8))
            out.write(0)
            out.write((time shr 24).toInt() and 0xFF)
            out.write((time shr 16).toInt() and 0xFF)
            out.write((time shr 8).toInt() and 0xFF)
            out.write(time.toInt() and 0xFF)
        }
        return out.toByteArray()
    }

    @Test
    fun readsId3v2UsltUtf8() {
        val bytes = id3v2(frame("USLT", uslt("Hello\nسلام")))
        assertEquals("Hello\nسلام", LyricsFormat.extractEmbeddedLyrics(bytes))
    }

    @Test
    fun readsId3v2UsltUtf16WithDescriptor() {
        val bytes = id3v2(frame("USLT", uslt("آواز", encoding = 1, description = "desc")))
        assertEquals("آواز", LyricsFormat.extractEmbeddedLyrics(bytes))
    }

    @Test
    fun readsId3v2SyltAndPrefersItOverUslt() {
        val frames = frame("USLT", uslt("plain only")) +
            frame("SYLT", sylt(listOf(1_500L to "first", 65_000L to "second")))
        val out = LyricsFormat.extractEmbeddedLyrics(id3v2(frames))
        assertNotNull(out)
        assertTrue(out!!.contains("[00:01.50] first"))
        assertTrue(out.contains("[01:05.00] second"))
        val parsed = com.moodwave.player.model.parseLyricsText(out)
        assertTrue(parsed.synced)
        assertEquals(1_500L, parsed.lines[0].startMs)
    }

    @Test
    fun readsId3v2v4SyncSafeFrame() {
        val bytes = id3v2(frame("USLT", uslt("v4 text"), version = 4), version = 4)
        assertEquals("v4 text", LyricsFormat.extractEmbeddedLyrics(bytes))
    }

    @Test
    fun brokenId3ReturnsNullWithoutCrash() {
        assertNull(LyricsFormat.extractId3v2Lyrics(byteArrayOf(1, 2, 3)))
        assertNull(LyricsFormat.extractId3v2Lyrics("ID3".toByteArray() + byteArrayOf(3, 0, 0, 0, 0, 0, 100, 0)))
        val truncated = byteArrayOf('I'.code.toByte(), 'D'.code.toByte(), '3'.code.toByte(), 3, 0, 0, 0, 0, 1, 0)
        assertNull(LyricsFormat.extractId3v2Lyrics(truncated))
    }

    // ----------------------------------------------------------------- FLAC

    private fun le32(value: Int): ByteArray = byteArrayOf(
        (value and 0xFF).toByte(),
        ((value shr 8) and 0xFF).toByte(),
        ((value shr 16) and 0xFF).toByte(),
        ((value shr 24) and 0xFF).toByte()
    )

    private fun flacWithComments(comments: List<String>): ByteArray {
        val body = ByteArrayOutputStream()
        val vendor = "test".toByteArray(StandardCharsets.UTF_8)
        body.write(le32(vendor.size))
        body.write(vendor)
        body.write(le32(comments.size))
        for (c in comments) {
            val b = c.toByteArray(StandardCharsets.UTF_8)
            body.write(le32(b.size))
            body.write(b)
        }
        val payload = body.toByteArray()
        val out = ByteArrayOutputStream()
        out.write("fLaC".toByteArray(StandardCharsets.ISO_8859_1))
        val len = payload.size
        out.write(0x84) // last block + type 4 (vorbis comment)
        out.write((len shr 16) and 0xFF)
        out.write((len shr 8) and 0xFF)
        out.write(len and 0xFF)
        out.write(payload)
        return out.toByteArray()
    }

    @Test
    fun readsFlacVorbisLyrics() {
        assertEquals("[00:01.00] hello", LyricsFormat.extractFlacLyrics(flacWithComments(listOf("ARTIST=Someone", "LYRICS=[00:01.00] hello"))))
        assertEquals("plain", LyricsFormat.extractFlacLyrics(flacWithComments(listOf("UNSYNCEDLYRICS=plain"))))
        assertEquals("سلام", LyricsFormat.extractFlacLyrics(flacWithComments(listOf("lyrics=سلام"))))
    }

    @Test
    fun ignoresFlacWithoutLyricsAndBrokenData() {
        assertNull(LyricsFormat.extractFlacLyrics(flacWithComments(listOf("TITLE=Song"))))
        assertNull(LyricsFormat.extractFlacLyrics(byteArrayOf(1, 2)))
        assertNull(LyricsFormat.extractFlacLyrics("fLaC".toByteArray() + byteArrayOf(0x84.toByte(), 0, 0, 10, 1, 2)))
    }

    // ------------------------------------------------------------------ MP4

    private fun box(type: String, payload: ByteArray): ByteArray {
        val out = ByteArrayOutputStream()
        val size = 8 + payload.size
        out.write((size shr 24) and 0xFF)
        out.write((size shr 16) and 0xFF)
        out.write((size shr 8) and 0xFF)
        out.write(size and 0xFF)
        out.write(type.toByteArray(StandardCharsets.ISO_8859_1))
        out.write(payload)
        return out.toByteArray()
    }

    private fun mp4WithLyrics(text: String): ByteArray {
        val dataPayload = byteArrayOf(0, 0, 0, 1, 0, 0, 0, 0) + text.toByteArray(StandardCharsets.UTF_8)
        val lyr = box("\u00A9lyr", box("data", dataPayload))
        val ilst = box("ilst", lyr)
        val meta = box("meta", byteArrayOf(0, 0, 0, 0) + ilst)
        val udta = box("udta", meta)
        val moov = box("moov", udta)
        val ftyp = box("ftyp", "M4A ".toByteArray(StandardCharsets.ISO_8859_1) + byteArrayOf(0, 0, 0, 0))
        return ftyp + moov
    }

    @Test
    fun readsMp4CopyrightLyrics() {
        assertEquals("line one\nسلام", LyricsFormat.extractEmbeddedLyrics(mp4WithLyrics("line one\nسلام")))
    }

    @Test
    fun brokenMp4ReturnsNull() {
        val bad = box("ftyp", byteArrayOf(0, 0, 0, 0)) + byteArrayOf(0xA9.toByte(), 'l'.code.toByte(), 'y'.code.toByte(), 'r'.code.toByte())
        assertNull(LyricsFormat.extractMp4Lyrics(bad))
        assertNull(LyricsFormat.extractEmbeddedLyrics(byteArrayOf(1, 2, 3, 4)))
    }

    // --------------------------------------------------------------- LRCLIB

    @Test
    fun parsesSyncedLrclibResponse() {
        val body = """{"id":1,"instrumental":false,"plainLyrics":"plain","syncedLyrics":"[00:01.00] Hello\n[00:02.00] سلام"}"""
        val result = parseLrcLibResponse(body, nowMs = 999L)
        assertTrue(result.ok)
        assertNotNull(result.doc)
        assertEquals(LyricsSource.LRCLIB, result.doc!!.source)
        assertTrue(result.doc!!.synced)
        assertEquals(2, result.doc!!.lines.size)
        assertEquals(1_000L, result.doc!!.lines[0].startMs)
        assertEquals("سلام", result.doc!!.lines[1].text)
        assertEquals(999L, result.doc!!.updatedAtMs)
    }

    @Test
    fun parsesPlainLrclibResponseWhenNoSynced() {
        val body = """{"instrumental":false,"plainLyrics":"Line A\nLine B","syncedLyrics":null}"""
        val result = parseLrcLibResponse(body)
        assertTrue(result.ok)
        assertFalse(result.doc!!.synced)
        assertEquals(listOf("Line A", "Line B"), result.doc!!.lines.map { it.text })
    }

    @Test
    fun instrumentalLrclibResponseIsMarked() {
        val result = parseLrcLibResponse("""{"instrumental":true,"plainLyrics":null,"syncedLyrics":null}""")
        assertTrue(result.ok)
        assertTrue(result.instrumental)
        assertEquals("Instrumental", result.doc!!.lines.single().text)
    }

    @Test
    fun emptyOrBrokenLrclibResponseGivesMessage() {
        val empty = parseLrcLibResponse("""{"instrumental":false,"plainLyrics":null,"syncedLyrics":null}""")
        assertFalse(empty.ok)
        assertTrue(empty.message.contains("No lyrics"))
        val broken = parseLrcLibResponse("not json {")
        assertFalse(broken.ok)
        assertTrue(broken.message.contains("Bad response"))
    }
}
