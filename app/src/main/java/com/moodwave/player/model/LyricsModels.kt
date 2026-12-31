package com.moodwave.player.model

/** One line of lyrics. Times are milliseconds from the start of the song, or null for plain text. */
data class LyricLine(
    val startMs: Long? = null,
    val endMs: Long? = null,
    val text: String = ""
)

/**
 * Lyrics for one song as saved by the app (tag, LRC file, LRCLIB or Whisper).
 * Manual lyrics stay in the old lyricMap and are never replaced by this.
 */
data class LyricsDoc(
    val lines: List<LyricLine> = emptyList(),
    val synced: Boolean = false,
    val source: String = "",
    val language: String = "",
    val updatedAtMs: Long = 0L,
    val modelVersion: Int = 0
) {
    val isEmpty: Boolean get() = lines.none { it.text.isNotBlank() }
    val plainText: String get() = lines.joinToString("\n") { it.text }
}

object LyricsSource {
    const val MANUAL = "manual"
    const val WHISPER = "whisper"
    const val LRCLIB = "lrclib"
    const val TAG = "tag"
    const val LRC_FILE = "lrc"
}

data class ParsedLyrics(
    val lines: List<LyricLine> = emptyList(),
    val synced: Boolean = false
) {
    val isEmpty: Boolean get() = lines.none { it.text.isNotBlank() }
}

data class ResolvedLyrics(
    val lines: List<LyricLine> = emptyList(),
    val synced: Boolean = false,
    val source: String = "",
    val language: String = ""
) {
    val isEmpty: Boolean get() = lines.none { it.text.isNotBlank() }
}

/** Segment returned by whisper.cpp (start and end in milliseconds). */
data class WhisperSegment(
    val startMs: Long,
    val endMs: Long,
    val text: String
)

enum class LyricsAudioSource { VOCAL_STEM, ORIGINAL }

data class LyricActionStatus(
    val busy: Boolean = false,
    val message: String = ""
)

enum class ExtractionState { IDLE, PREPARING, TRANSCRIBING, DONE, ERROR, CANCELLED }

data class ExtractionStatus(
    val state: ExtractionState = ExtractionState.IDLE,
    val trackId: Long? = null,
    val progress: Float = 0f,
    val message: String = ""
) {
    val busy: Boolean get() = state == ExtractionState.PREPARING || state == ExtractionState.TRANSCRIBING
}

object ExtractionTransitions {
    fun beginPreparing(trackId: Long): ExtractionStatus =
        ExtractionStatus(ExtractionState.PREPARING, trackId, 0f)

    fun transcribing(trackId: Long, progress: Float = 0.05f): ExtractionStatus =
        ExtractionStatus(ExtractionState.TRANSCRIBING, trackId, clampProgress(progress))

    fun progress(current: ExtractionStatus, fraction: Float): ExtractionStatus =
        if (current.state != ExtractionState.TRANSCRIBING && current.state != ExtractionState.PREPARING) current
        else current.copy(state = ExtractionState.TRANSCRIBING, progress = clampProgress(fraction))

    fun done(trackId: Long): ExtractionStatus =
        ExtractionStatus(ExtractionState.DONE, trackId, 1f, "Lyrics saved")

    fun error(trackId: Long?, message: String): ExtractionStatus =
        ExtractionStatus(ExtractionState.ERROR, trackId, 0f, message.ifBlank { "Transcription failed" })

    fun cancelled(trackId: Long?): ExtractionStatus =
        ExtractionStatus(ExtractionState.CANCELLED, trackId, 0f, "Cancelled")

    private fun clampProgress(value: Float): Float =
        if (value.isFinite()) value.coerceIn(0f, 1f) else 0f
}
