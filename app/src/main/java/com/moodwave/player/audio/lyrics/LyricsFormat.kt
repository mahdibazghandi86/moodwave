package com.moodwave.player.audio.lyrics

import java.nio.charset.Charset
import java.nio.charset.StandardCharsets

/**
 * Pure parsers for lyrics embedded in audio files:
 * ID3v2 USLT/SYLT, FLAC Vorbis comments (LYRICS / UNSYNCEDLYRICS) and MP4 ©lyr.
 * No external tag library is used.
 */
object LyricsFormat {
    private const val ID3V2_3 = 3
    private const val ID3V2_4 = 4

    fun extractEmbeddedLyrics(bytes: ByteArray): String? {
        if (bytes.size >= 10 && ascii(bytes, 0, 3) == "ID3") return extractId3v2Lyrics(bytes)
        if (bytes.size >= 4 && ascii(bytes, 0, 4) == "fLaC") return extractFlacLyrics(bytes)
        if (looksLikeMp4(bytes)) return extractMp4Lyrics(bytes)
        return null
    }

    // ------------------------------------------------------------------ ID3v2

    fun extractId3v2Lyrics(bytes: ByteArray): String? {
        if (bytes.size < 10 || ascii(bytes, 0, 3) != "ID3") return null
        val version = bytes[3].toInt() and 0xFF
        if (version != ID3V2_3 && version != ID3V2_4) return null
        var tagSize = syncSafe(bytes, 6)
        if (tagSize <= 0) return null
        val bodyStart = 10
        val bodyEnd = minOf(bytes.size, bodyStart + tagSize)
        if (bodyEnd <= bodyStart) return null
        val payload = bytes.copyOfRange(bodyStart, bodyEnd)
        var pos = 0
        // Extended header: skip it.
        val flags = bytes[5].toInt() and 0xFF
        if (flags and 0x40 != 0) {
            if (payload.size < 4) return null
            val extSize = if (version == ID3V2_4) syncSafe(payload, 0) else bigEndianInt(payload, 0)
            if (extSize <= 0 || extSize > payload.size) return null
            pos = extSize
        }
        var synced: String? = null
        var plain: String? = null
        while (pos + 10 <= payload.size) {
            if (payload[pos].toInt() == 0) break
            val id = ascii(payload, pos, 4)
            val size = if (version == ID3V2_4) syncSafe(payload, pos + 4) else bigEndianInt(payload, pos + 4)
            if (size <= 0 || pos + 10 + size > payload.size) break
            val content = payload.copyOfRange(pos + 10, pos + 10 + size)
            if (id == "SYLT" && synced == null) {
                synced = parseSylt(content)
            } else if (id == "USLT" && plain == null) {
                plain = parseUslt(content)
            }
            pos += 10 + size
        }
        return synced?.takeIf { it.isNotBlank() } ?: plain?.takeIf { it.isNotBlank() }
    }

    private fun parseUslt(data: ByteArray): String? {
        if (data.size < 4) return null
        val encoding = data[0].toInt() and 0xFF
        var pos = 4 // encoding + 3-byte language
        pos = skipTerminated(data, pos, encoding) ?: return null
        if (pos >= data.size) return null
        return decodeText(data, pos, data.size - pos, encoding).trim('\u0000', '\n', '\r', ' ')
    }

    /** SYLT: encoding(1), language(3), timestamp format(1), content type(1), descriptor, entries. */
    private fun parseSylt(data: ByteArray): String? {
        if (data.size < 6) return null
        val encoding = data[0].toInt() and 0xFF
        val timestampFormat = data[4].toInt() and 0xFF
        var pos = skipTerminated(data, 6, encoding) ?: return null
        val lines = ArrayList<String>()
        while (pos < data.size) {
            val end = findTerminator(data, pos, encoding) ?: break
            val text = decodeText(data, pos, end - pos, encoding).trim()
            pos = end + terminatorLength(encoding)
            if (pos + 4 > data.size) break
            val rawTime = bigEndianInt(data, pos).toLong() and 0xFFFFFFFFL
            pos += 4
            val ms = if (timestampFormat == 2) rawTime else (rawTime * 26.122).toLong()
            if (text.isNotEmpty()) {
                lines.add("${formatTimestamp(ms)} $text")
            }
        }
        return if (lines.isEmpty()) null else lines.joinToString("\n")
    }

    // ------------------------------------------------------------------- FLAC

    fun extractFlacLyrics(bytes: ByteArray): String? {
        if (bytes.size < 8 || ascii(bytes, 0, 4) != "fLaC") return null
        var pos = 4
        while (pos + 4 <= bytes.size) {
            val header = bytes[pos].toInt() and 0xFF
            val last = header and 0x80 != 0
            val type = header and 0x7F
            val length = ((bytes[pos + 1].toInt() and 0xFF) shl 16) or
                ((bytes[pos + 2].toInt() and 0xFF) shl 8) or
                (bytes[pos + 3].toInt() and 0xFF)
            pos += 4
            if (length < 0 || pos + length > bytes.size) break
            if (type == 4) {
                val value = parseVorbisComment(bytes, pos, length)
                if (!value.isNullOrBlank()) return value
            }
            pos += length
            if (last) break
        }
        return null
    }

    private fun parseVorbisComment(bytes: ByteArray, start: Int, length: Int): String? {
        val end = start + length
        var pos = start
        if (pos + 4 > end) return null
        val vendorLen = littleEndianInt(bytes, pos)
        pos += 4
        if (vendorLen < 0 || pos + vendorLen > end) return null
        pos += vendorLen
        if (pos + 4 > end) return null
        val count = littleEndianInt(bytes, pos)
        pos += 4
        var unsynced: String? = null
        var synced: String? = null
        for (i in 0 until count) {
            if (pos + 4 > end) break
            val len = littleEndianInt(bytes, pos)
            pos += 4
            if (len < 0 || pos + len > end) break
            val entry = String(bytes, pos, len, StandardCharsets.UTF_8)
            pos += len
            val eq = entry.indexOf('=')
            if (eq <= 0) continue
            val key = entry.substring(0, eq).uppercase()
            val value = entry.substring(eq + 1)
            if (key == "LYRICS") synced = value else if (key == "UNSYNCEDLYRICS") unsynced = value
        }
        return synced?.takeIf { it.isNotBlank() } ?: unsynced?.takeIf { it.isNotBlank() }
    }

    // -------------------------------------------------------------------- MP4

    private fun looksLikeMp4(bytes: ByteArray): Boolean {
        if (bytes.size < 12) return false
        // ftyp box: size(4) + "ftyp"
        return ascii(bytes, 4, 4) == "ftyp"
    }

    fun extractMp4Lyrics(bytes: ByteArray): String? {
        val marker = byteArrayOf(0xA9.toByte(), 'l'.code.toByte(), 'y'.code.toByte(), 'r'.code.toByte())
        var from = 0
        while (from < bytes.size - 8) {
            val idx = indexOf(bytes, marker, from)
            if (idx < 0) return null
            from = idx + 4
            if (idx < 4) continue
            val boxStart = idx - 4
            val boxSize = bigEndianInt(bytes, boxStart)
            if (boxSize < 16 || boxStart + boxSize > bytes.size) continue
            val text = parseMp4LyricsBox(bytes, idx + 4, boxStart + boxSize)
            if (!text.isNullOrBlank()) return text
        }
        return null
    }

    private fun parseMp4LyricsBox(bytes: ByteArray, start: Int, end: Int): String? {
        var pos = start
        while (pos + 8 <= end) {
            val size = bigEndianInt(bytes, pos)
            val type = ascii(bytes, pos + 4, 4)
            if (size < 8 || pos + size > end) return null
            if (type == "data" && size >= 16) {
                val textStart = pos + 16 // size+type+flags+locale
                val textLen = size - 16
                if (textLen > 0) {
                    return String(bytes, textStart, textLen, StandardCharsets.UTF_8)
                        .trim('\u0000', '\n', '\r', ' ')
                }
            }
            pos += size
        }
        return null
    }

    // ----------------------------------------------------------------- helpers

    private fun parseTimestampMs(hours: Int, minutes: Int, seconds: Int, centis: Int): Long =
        ((hours * 60L + minutes) * 60L + seconds) * 1000L + centis * 10L

    private fun formatTimestamp(ms: Long): String = "[%02d:%02d.%02d]".format(
        ms.coerceAtLeast(0L) / 60_000L,
        (ms.coerceAtLeast(0L) % 60_000L) / 1_000L,
        (ms.coerceAtLeast(0L) % 1_000L) / 10L
    )

    private fun terminatorLength(encoding: Int): Int =
        if (encoding == 1 || encoding == 2) 2 else 1

    private fun findTerminator(data: ByteArray, start: Int, encoding: Int): Int? {
        val step = terminatorLength(encoding)
        var i = start
        if (step == 1) {
            while (i < data.size) {
                if (data[i].toInt() == 0) return i
                i++
            }
        } else {
            while (i + 1 < data.size) {
                if (data[i].toInt() == 0 && data[i + 1].toInt() == 0) return i
                i += 2
            }
        }
        return null
    }

    private fun skipTerminated(data: ByteArray, start: Int, encoding: Int): Int? {
        val end = findTerminator(data, start, encoding) ?: return null
        return end + terminatorLength(encoding)
    }

    private fun decodeText(data: ByteArray, start: Int, length: Int, encoding: Int): String {
        if (length <= 0) return ""
        val charset: Charset = when (encoding) {
            0 -> StandardCharsets.ISO_8859_1
            1 -> StandardCharsets.UTF_16
            2 -> StandardCharsets.UTF_16BE
            3 -> StandardCharsets.UTF_8
            else -> StandardCharsets.ISO_8859_1
        }
        return String(data, start, length, charset)
    }

    private fun ascii(bytes: ByteArray, start: Int, length: Int): String {
        if (start < 0 || start + length > bytes.size) return ""
        return String(bytes, start, length, StandardCharsets.ISO_8859_1)
    }

    private fun syncSafe(bytes: ByteArray, off: Int): Int {
        if (off + 4 > bytes.size) return 0
        return ((bytes[off].toInt() and 0x7F) shl 21) or
            ((bytes[off + 1].toInt() and 0x7F) shl 14) or
            ((bytes[off + 2].toInt() and 0x7F) shl 7) or
            (bytes[off + 3].toInt() and 0x7F)
    }

    private fun bigEndianInt(bytes: ByteArray, off: Int): Int {
        if (off < 0 || off + 4 > bytes.size) return 0
        return ((bytes[off].toInt() and 0xFF) shl 24) or
            ((bytes[off + 1].toInt() and 0xFF) shl 16) or
            ((bytes[off + 2].toInt() and 0xFF) shl 8) or
            (bytes[off + 3].toInt() and 0xFF)
    }

    private fun littleEndianInt(bytes: ByteArray, off: Int): Int {
        if (off < 0 || off + 4 > bytes.size) return 0
        return (bytes[off].toInt() and 0xFF) or
            ((bytes[off + 1].toInt() and 0xFF) shl 8) or
            ((bytes[off + 2].toInt() and 0xFF) shl 16) or
            ((bytes[off + 3].toInt() and 0xFF) shl 24)
    }

    private fun indexOf(bytes: ByteArray, needle: ByteArray, from: Int): Int {
        if (needle.isEmpty()) return from
        var i = from.coerceAtLeast(0)
        val last = bytes.size - needle.size
        while (i <= last) {
            var match = true
            for (j in needle.indices) {
                if (bytes[i + j] != needle[j]) {
                    match = false
                    break
                }
            }
            if (match) return i
            i++
        }
        return -1
    }
}
