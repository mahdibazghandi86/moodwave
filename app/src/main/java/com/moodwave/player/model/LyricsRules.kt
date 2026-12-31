package com.moodwave.player.model

/** Pinned Whisper model: ggml-base-q5_1 (multilingual, includes Persian). MIT license. */
const val WHISPER_MODEL_FILE_NAME = "ggml-base-q5_1.bin"
const val WHISPER_MODEL_DOWNLOAD_URL =
    "https://huggingface.co/ggerganov/whisper.cpp/resolve/main/ggml-base-q5_1.bin"
const val WHISPER_MODEL_SIZE_BYTES = 59_707_625L
const val WHISPER_MODEL_SHA256 = "422f1ae452ade6f30a004d7e5c6a43195e4433bc370bf23fac9cc591f01a8898"
const val WHISPER_MODEL_VERSION = 1
const val WHISPER_SAMPLE_RATE = 16_000
const val WHISPER_THREADS = 2
const val WHISPER_MODEL_LABEL = "57 MB"

fun verifyWhisperModelFile(actualSize: Long, sha256: String): Boolean =
    actualSize == WHISPER_MODEL_SIZE_BYTES &&
        sha256.equals(WHISPER_MODEL_SHA256, ignoreCase = true)

/** Short user-facing text for a Whisper engine failure. */
fun whisperErrorText(error: Throwable?): String = when (error) {
    null -> "Whisper engine failed"
    is OutOfMemoryError -> "out of memory (unsupported device)"
    is UnsatisfiedLinkError, is NoClassDefFoundError, is ExceptionInInitializerError ->
        "Whisper engine failed to load (unsupported device)"
    else -> "Whisper engine failed (${error.javaClass.simpleName.ifBlank { "error" }})"
}

/** Whisper input uses the cached vocal stem when it is valid; separation switch is not needed. */
fun chooseLyricsAudioSource(stemCacheValid: Boolean): LyricsAudioSource =
    if (stemCacheValid) LyricsAudioSource.VOCAL_STEM else LyricsAudioSource.ORIGINAL

private val LRC_TIME = Regex("\\[(\\d{1,3}):(\\d{1,2})(?:[.:](\\d{1,3}))?\\]")
private val LRC_OFFSET = Regex("^\\[offset:([+-]?\\d+)\\]$", RegexOption.IGNORE_CASE)

/**
 * Parses LRC or plain text. Supported: [mm:ss], [mm:ss.xx], [mm:ss.xxx],
 * several timestamps on one line, [offset:ms], metadata tags, Persian text.
 * If no timestamp exists, every non-blank line becomes a plain line.
 */
fun parseLyricsText(raw: String): ParsedLyrics {
    val text = raw.replace("\r\n", "\n").replace('\r', '\n').trim()
    if (text.isEmpty()) return ParsedLyrics()
    var offsetMs = 0L
    val timed = ArrayList<Pair<Long, String>>()
    val plain = ArrayList<String>()
    var anyTimestamp = false
    for (rawLine in text.lines()) {
        val line = rawLine.trim()
        if (line.isEmpty()) continue
        val offsetMatch = LRC_OFFSET.matchEntire(line)
        if (offsetMatch != null) {
            offsetMs = offsetMatch.groupValues[1].toLongOrNull() ?: 0L
            continue
        }
        // Collect timestamps that appear at the start of the line, allowing spaces between them.
        val times = ArrayList<Long>()
        var cursor = 0
        while (cursor < line.length) {
            while (cursor < line.length && line[cursor] == ' ') cursor++
            val m = LRC_TIME.find(line.substring(cursor)) ?: break
            if (m.range.first != 0) break
            val minutes = m.groupValues[1].toLongOrNull() ?: 0L
            val seconds = m.groupValues[2].toLongOrNull() ?: 0L
            val frac = m.groupValues[3]
            val millis = when (frac.length) {
                0 -> 0L
                1 -> (frac.toLongOrNull() ?: 0L) * 100L
                2 -> (frac.toLongOrNull() ?: 0L) * 10L
                3 -> frac.toLongOrNull() ?: 0L
                else -> frac.take(3).toLongOrNull() ?: 0L
            }
            times.add(minutes * 60_000L + seconds * 1_000L + millis)
            cursor += m.range.last + 1
        }
        if (times.isNotEmpty()) {
            anyTimestamp = true
            val body = line.substring(cursor).trim()
            if (body.isNotEmpty()) {
                for (t in times) timed.add(t to body)
            }
        } else if (!line.startsWith("[") || !line.endsWith("]")) {
            plain.add(line)
        }
        // Lines like [ar:...] or [ti:...] are metadata and are ignored.
    }
    if (anyTimestamp && timed.isNotEmpty()) {
        val sorted = timed.sortedWith(compareBy<Pair<Long, String>> { it.first }.thenBy { it.second })
        val lines = sorted.map { (t, body) ->
            LyricLine(startMs = (t + offsetMs).coerceAtLeast(0L), endMs = null, text = body)
        }
        return ParsedLyrics(lines, synced = true)
    }
    val fallback = if (anyTimestamp) {
        // Timestamped file with only empty times: ignore malformed timestamp-like lines.
        plain.filterNot { it.startsWith("[") && it.length > 1 && it[1].isDigit() }
    } else plain
    if (fallback.isEmpty()) return ParsedLyrics()
    return ParsedLyrics(fallback.map { LyricLine(text = it) }, synced = false)
}

fun formatLrcTimestamp(ms: Long): String {
    val safe = ms.coerceAtLeast(0L)
    val minutes = safe / 60_000L
    val seconds = (safe % 60_000L) / 1_000L
    val centis = (safe % 1_000L) / 10L
    return "[%02d:%02d.%02d]".format(minutes, seconds, centis)
}

/** Formats timed lines as LRC. Plain lines are returned as plain text. */
fun formatLrc(lines: List<LyricLine>): String {
    if (lines.isEmpty()) return ""
    val hasTime = lines.any { it.startMs != null }
    if (!hasTime) return lines.joinToString("\n") { it.text }
    return lines.joinToString("\n") { line ->
        val start = line.startMs
        if (start != null) "${formatLrcTimestamp(start)} ${line.text}" else line.text
    }
}

/** Index of the active timed line at [positionMs]; -1 before the first line or when untimed. */
fun activeLineIndex(lines: List<LyricLine>, positionMs: Long): Int {
    if (lines.isEmpty() || positionMs < 0L) return -1
    var active = -1
    for (i in lines.indices) {
        val start = lines[i].startMs ?: continue
        if (start <= positionMs) active = i else break
    }
    return active
}

/**
 * True when the first strong letter is Arabic/Persian/Hebrew (RTL).
 * Neutral characters (digits, punctuation, spaces, emoji) are skipped.
 */
fun isRtlText(text: String): Boolean {
    for (ch in text) {
        val code = ch.code
        if (isRtlCode(code)) return true
        if (isLatinLetter(code)) return false
    }
    return false
}

private fun isRtlCode(code: Int): Boolean =
    code in 0x0590..0x05FF ||
        code in 0x0600..0x06FF ||
        code in 0x0750..0x077F ||
        code in 0x08A0..0x08FF ||
        code in 0xFB1D..0xFDFF ||
        code in 0xFE70..0xFEFF ||
        code == 0x200F

private fun isLatinLetter(code: Int): Boolean =
    code in 'A'.code..'Z'.code || code in 'a'.code..'z'.code ||
        code in 0x00C0..0x024F

fun detectLanguage(lines: List<LyricLine>): String {
    for (line in lines) {
        val text = line.text
        for (ch in text) {
            val code = ch.code
            if (isRtlCode(code)) return "fa"
            if (isLatinLetter(code)) return "en"
        }
    }
    return ""
}

/**
 * Resolves what the lyric sheet shows. Manual text always wins; next comes the
 * saved doc (extracted/online/tag/LRC); otherwise empty.
 */
fun resolveLyrics(manualText: String?, doc: LyricsDoc?): ResolvedLyrics {
    if (!manualText.isNullOrBlank()) {
        val parsed = parseLyricsText(manualText)
        if (!parsed.isEmpty) {
            return ResolvedLyrics(
                lines = parsed.lines,
                synced = parsed.synced,
                source = LyricsSource.MANUAL,
                language = detectLanguage(parsed.lines)
            )
        }
    }
    if (doc != null && !doc.isEmpty) {
        return ResolvedLyrics(
            lines = doc.lines,
            synced = doc.synced && doc.lines.any { it.startMs != null },
            source = doc.source,
            language = doc.language.ifBlank { detectLanguage(doc.lines) }
        )
    }
    return ResolvedLyrics()
}

fun whisperSegmentsToLines(segments: List<WhisperSegment>): List<LyricLine> {
    val out = ArrayList<LyricLine>()
    for (seg in segments) {
        val text = seg.text.replace('\n', ' ').replace('\r', ' ').trim()
        if (text.isEmpty()) continue
        val start = seg.startMs.coerceAtLeast(0L)
        val end = seg.endMs.coerceAtLeast(start)
        out.add(LyricLine(startMs = start, endMs = end, text = text))
    }
    return out.sortedBy { it.startMs ?: 0L }
}

fun buildWhisperDoc(
    segments: List<WhisperSegment>,
    nowMs: Long = System.currentTimeMillis(),
    modelVersion: Int = WHISPER_MODEL_VERSION
): LyricsDoc {
    val lines = whisperSegmentsToLines(segments)
    return LyricsDoc(
        lines = lines,
        synced = lines.isNotEmpty(),
        source = LyricsSource.WHISPER,
        language = detectLanguage(lines),
        updatedAtMs = nowMs,
        modelVersion = modelVersion
    )
}

fun lyricsSourceLabel(source: String): String = when (source) {
    LyricsSource.MANUAL -> "Manual"
    LyricsSource.WHISPER -> "Extracted (Whisper)"
    LyricsSource.LRCLIB -> "Online (LRCLIB)"
    LyricsSource.TAG -> "Audio tag"
    LyricsSource.LRC_FILE -> "LRC file"
    else -> "No lyrics yet"
}
