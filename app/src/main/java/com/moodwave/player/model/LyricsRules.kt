package com.moodwave.player.model

import kotlin.math.abs

/** Pinned Whisper model: ggml-base-q5_1 (multilingual, includes Persian). MIT license. */
const val WHISPER_MODEL_FILE_NAME = "ggml-base-q5_1.bin"
const val WHISPER_MODEL_DOWNLOAD_URL =
    "https://huggingface.co/ggerganov/whisper.cpp/resolve/main/ggml-base-q5_1.bin"
const val WHISPER_MODEL_SIZE_BYTES = 59_707_625L
const val WHISPER_MODEL_SHA256 = "422f1ae452ade6f30a004d7e5c6a43195e4433bc370bf23fac9cc591f01a8898"
const val WHISPER_MODEL_VERSION = 2
const val WHISPER_SAMPLE_RATE = 16_000
const val WHISPER_THREADS = 2
const val WHISPER_MODEL_LABEL = "57 MB"

/** Long songs are transcribed in short chunks; a small overlap protects words at the cut. */
const val WHISPER_CHUNK_SECONDS = 30
const val WHISPER_CHUNK_OVERLAP_MS = 500L

/** Small Silero VAD model bundled in the full build; removes silence/music before Whisper. */
const val WHISPER_VAD_MODEL_FILE_NAME = "ggml-silero-v6.2.0.bin"
const val WHISPER_VAD_MODEL_SIZE_BYTES = 885_098L
const val WHISPER_VAD_MODEL_SHA256 = "2aa269b785eeb53a82983a20501ddf7c1d9c48e33ab63a41391ac6c9f7fb6987"

/** Whisper model choices. Sizes and hashes come from the pinned Hugging Face files. */
enum class WhisperModelSize(
    val key: String,
    val displayName: String,
    val fileName: String,
    val downloadUrl: String,
    val sizeBytes: Long,
    val sha256: String,
    val sizeLabel: String,
    val note: String
) {
    BASE(
        key = "base",
        displayName = "Base",
        fileName = WHISPER_MODEL_FILE_NAME,
        downloadUrl = WHISPER_MODEL_DOWNLOAD_URL,
        sizeBytes = WHISPER_MODEL_SIZE_BYTES,
        sha256 = WHISPER_MODEL_SHA256,
        sizeLabel = WHISPER_MODEL_LABEL,
        note = "Fastest · good for most songs"
    ),
    SMALL(
        key = "small",
        displayName = "Small",
        fileName = "ggml-small-q5_1.bin",
        downloadUrl = "https://huggingface.co/ggerganov/whisper.cpp/resolve/main/ggml-small-q5_1.bin",
        sizeBytes = 190_085_487L,
        sha256 = "ae85e4a935d7a567bd102fe55afc16bb595bdb618e11b2fc7591bc08120411bb",
        sizeLabel = "181 MB",
        note = "Better accuracy · recommended"
    ),
    MEDIUM(
        key = "medium",
        displayName = "Medium",
        fileName = "ggml-medium-q5_0.bin",
        downloadUrl = "https://huggingface.co/ggerganov/whisper.cpp/resolve/main/ggml-medium-q5_0.bin",
        sizeBytes = 539_212_467L,
        sha256 = "19fea4b380c3a618ec4723c3eef2eb785ffba0d0538cf43f8f235e7b3b34220f",
        sizeLabel = "514 MB",
        note = "Best accuracy · slower, needs a strong phone"
    )
}

fun whisperModelByKey(key: String?): WhisperModelSize =
    WhisperModelSize.entries.firstOrNull { it.key.equals(key, ignoreCase = true) }
        ?: WhisperModelSize.BASE

fun verifyWhisperModelFile(model: WhisperModelSize, actualSize: Long, sha256: String): Boolean =
    actualSize == model.sizeBytes && sha256.equals(model.sha256, ignoreCase = true)

fun verifyWhisperModelFile(actualSize: Long, sha256: String): Boolean =
    verifyWhisperModelFile(WhisperModelSize.BASE, actualSize, sha256)

fun verifyWhisperVadModelFile(actualSize: Long, sha256: String): Boolean =
    actualSize == WHISPER_VAD_MODEL_SIZE_BYTES &&
        sha256.equals(WHISPER_VAD_MODEL_SHA256, ignoreCase = true)

/** Explicit transcription language. No auto-detection on singing. */
enum class WhisperLanguage(
    val code: String,
    val displayName: String,
    val initialPrompt: String
) {
    PERSIAN(
        code = "fa",
        displayName = "Persian",
        initialPrompt = "این یک آهنگ فارسی است."
    ),
    ENGLISH(
        code = "en",
        displayName = "English",
        initialPrompt = "This is an English song."
    )
}

fun whisperLanguageByCode(code: String?): WhisperLanguage =
    WhisperLanguage.entries.firstOrNull { it.code.equals(code, ignoreCase = true) }
        ?: WhisperLanguage.PERSIAN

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

/**
 * Whisper expects clean, mono, 16 kHz audio around [-1, 1]. Remove DC offset
 * and bring the peak to 95% so quiet recordings are not lost; true silence
 * stays silent.
 */
fun normalizeForWhisper(samples: FloatArray, targetPeak: Float = 0.95f): FloatArray {
    if (samples.isEmpty()) return samples
    var sum = 0.0
    var count = 0
    for (s in samples) {
        if (s.isFinite()) {
            sum += s
            count++
        }
    }
    if (count == 0) return FloatArray(samples.size)
    val dc = (sum / count).toFloat()
    var peak = 0f
    for (s in samples) {
        val v = if (s.isFinite()) s - dc else 0f
        val a = abs(v)
        if (a > peak) peak = a
    }
    if (peak < 0.01f) return FloatArray(samples.size)
    val target = targetPeak.coerceIn(0.1f, 1f)
    val gain = target / peak
    return FloatArray(samples.size) { i ->
        val v = (if (samples[i].isFinite()) samples[i] - dc else 0f) * gain
        v.coerceIn(-1f, 1f)
    }
}

/** Splits long audio into overlapping chunks (in samples) for Whisper. */
fun whisperChunkRanges(
    totalSamples: Int,
    chunkSamples: Int,
    overlapSamples: Int
): List<IntRange> {
    if (totalSamples <= 0) return emptyList()
    val size = chunkSamples.coerceAtLeast(1)
    if (totalSamples <= size) return listOf(0 until totalSamples)
    val overlap = overlapSamples.coerceIn(0, size / 4)
    val step = (size - overlap).coerceAtLeast(1)
    val out = ArrayList<IntRange>()
    var start = 0
    while (start < totalSamples) {
        val end = (start + size).coerceAtMost(totalSamples)
        out.add(start until end)
        if (end >= totalSamples) break
        start += step
    }
    return out
}

private val WHISPER_SPACE_RUN = Regex("\\s+")
private val WHISPER_ZERO_WIDTH = Regex("[\\u200B\\uFEFF]")
private val WHISPER_ONLY_SYMBOLS = Regex("^[\\p{P}\\p{S}\\s]+$")
private val WHISPER_BRACKET_LINE = Regex("^[\\[\\(\\{].*[\\]\\)\\}]$")

/** Normalizes spaces and drops control marks from one Whisper segment. */
fun cleanWhisperText(raw: String): String {
    var text = raw.replace('\n', ' ').replace('\r', ' ').replace('\t', ' ')
    text = WHISPER_ZERO_WIDTH.replace(text, "")
    text = WHISPER_SPACE_RUN.replace(text, " ").trim()
    return text
}

/**
 * Collapses a phrase that Whisper repeated three or more times in one line,
 * for example "la la la la" loops. Normal song lines stay unchanged.
 */
fun collapseRepeatedPhrases(text: String): String {
    val words = text.split(' ').filter { it.isNotEmpty() }
    if (words.size < 3) return text
    val out = ArrayList<String>(words.size)
    var i = 0
    while (i < words.size) {
        var collapsed = false
        val maxPhrase = minOf(8, (words.size - i) / 2)
        for (len in maxPhrase downTo 1) {
            var reps = 1
            while (i + (reps + 1) * len <= words.size) {
                var same = true
                for (k in 0 until len) {
                    if (!words[i + k].equals(words[i + reps * len + k], ignoreCase = true)) {
                        same = false
                        break
                    }
                }
                if (!same) break
                reps++
            }
            if (reps >= 3 || (reps == 2 && len >= 3)) {
                for (k in 0 until len) out.add(words[i + k])
                i += reps * len
                collapsed = true
                break
            }
        }
        if (!collapsed) {
            out.add(words[i])
            i++
        }
    }
    return out.joinToString(" ")
}

/** True for empty lines, punctuation-only lines and annotations such as [Music]. */
fun isWhisperNonSpeechLine(text: String): Boolean {
    if (text.isBlank()) return true
    if (WHISPER_ONLY_SYMBOLS.matches(text)) return true
    return WHISPER_BRACKET_LINE.matches(text)
}

/**
 * Turns Whisper segments into sorted timed lines. Empty lines, non-speech
 * annotations and immediate repeated lines are removed; a repeated line keeps
 * the longer time range so scrolling does not jump back.
 */
fun whisperSegmentsToLines(segments: List<WhisperSegment>): List<LyricLine> {
    data class Clean(val start: Long, val end: Long, val text: String, val key: String)
    val cleaned = ArrayList<Clean>(segments.size)
    for (seg in segments) {
        val text = collapseRepeatedPhrases(cleanWhisperText(seg.text))
        if (isWhisperNonSpeechLine(text)) continue
        val start = seg.startMs.coerceAtLeast(0L)
        val end = seg.endMs.coerceAtLeast(start)
        cleaned.add(Clean(start, end, text, text.lowercase()))
    }
    cleaned.sortBy { it.start }
    val out = ArrayList<LyricLine>(cleaned.size)
    var lastKey = ""
    for (item in cleaned) {
        if (item.key == lastKey && out.isNotEmpty()) {
            val prev = out.removeAt(out.lastIndex)
            val prevStart = prev.startMs ?: 0L
            val prevEnd = prev.endMs ?: prevStart
            out.add(prev.copy(endMs = maxOf(prevEnd, item.end)))
            continue
        }
        out.add(LyricLine(startMs = item.start, endMs = item.end, text = item.text))
        lastKey = item.key
    }
    return out
}

fun buildWhisperDoc(
    segments: List<WhisperSegment>,
    nowMs: Long = System.currentTimeMillis(),
    modelVersion: Int = WHISPER_MODEL_VERSION,
    languageCode: String = ""
): LyricsDoc {
    val lines = whisperSegmentsToLines(segments)
    return LyricsDoc(
        lines = lines,
        synced = lines.isNotEmpty(),
        source = LyricsSource.WHISPER,
        language = languageCode.ifBlank { detectLanguage(lines) },
        updatedAtMs = nowMs,
        modelVersion = modelVersion
    )
}

/** Builds an edited saved doc from plain/LRC text; null means empty text. */
fun editedLyricsDoc(doc: LyricsDoc, text: String, nowMs: Long): LyricsDoc? {
    val parsed = parseLyricsText(text)
    if (parsed.isEmpty) return null
    return doc.copy(
        lines = parsed.lines,
        synced = parsed.synced,
        language = detectLanguage(parsed.lines).ifBlank { doc.language },
        updatedAtMs = nowMs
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
