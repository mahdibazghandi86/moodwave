package com.moodwave.player.audio.lyrics

import android.content.Context
import android.net.Uri
import android.os.Process
import com.moodwave.player.Diagnostics
import com.moodwave.player.audio.separation.StemCache
import com.moodwave.player.data.AppRepository
import com.moodwave.player.model.ExtractionState
import com.moodwave.player.model.ExtractionStatus
import com.moodwave.player.model.ExtractionTransitions
import com.moodwave.player.model.LyricsSource
import com.moodwave.player.model.Track
import com.moodwave.player.model.WHISPER_THREADS
import com.moodwave.player.model.WHISPER_MODEL_VERSION
import com.moodwave.player.model.buildWhisperDoc
import com.moodwave.player.model.chooseLyricsAudioSource
import com.moodwave.player.model.LyricsAudioSource
import com.moodwave.player.model.normalizeForWhisper
import com.moodwave.player.model.whisperErrorText
import com.moodwave.player.model.whisperLanguageByCode
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import java.io.File

/**
 * Extracts timed lyrics for one song with Whisper. It prefers the cached
 * vocal stem from vocal separation when the cache is valid; otherwise it
 * decodes the original song. One job runs at a time, on a background thread
 * with low priority. Cancel stops the native run; failed runs keep old lyrics.
 */
class LyricsExtractor(
    context: Context,
    private val modelStore: WhisperModelStore,
    private val cache: StemCache,
    private val repo: AppRepository,
    private val whisper: WhisperTranscriber = WhisperEngine(),
    private val decodeOriginal: (Context, Uri) -> FloatArray? = { ctx, uri ->
        LyricsPcmDecoder.decodeTrack(ctx, uri)
    },
    private val decodeStem: (File) -> FloatArray? = { file ->
        LyricsPcmDecoder.decodeVocalStem(file)
    }
) {
    private val appContext = context.applicationContext
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val _status = MutableStateFlow(ExtractionStatus())
    val status: StateFlow<ExtractionStatus> = _status
    private var job: Job? = null
    @Volatile
    private var cancelRequested = false

    fun extract(track: Track) {
        if (_status.value.busy || job?.isActive == true) return
        val model = modelStore.modelFile()
        if (model == null) {
            Diagnostics.error(TAG, "Cannot extract: Whisper model file is missing")
            _status.value = ExtractionTransitions.error(track.id, "Whisper model file missing")
            return
        }
        cancelRequested = false
        _status.value = ExtractionTransitions.beginPreparing(track.id)
        val started = scope.launch {
            val previousPriority = runCatching { Process.getThreadPriority(Process.myTid()) }.getOrDefault(0)
            runCatching { Process.setThreadPriority(Process.THREAD_PRIORITY_BACKGROUND) }
            try {
                val stemFile = cache.fileFor(track)
                val stemValid = cache.hasValid(track)
                val source = chooseLyricsAudioSource(stemValid)
                Diagnostics.info(TAG, "Extracting track ${track.id} from $source")
                val pcm = try {
                    when (source) {
                        LyricsAudioSource.VOCAL_STEM -> decodeStem(stemFile)
                            ?: decodeOriginal(appContext, Uri.parse(track.uri))
                        LyricsAudioSource.ORIGINAL -> decodeOriginal(appContext, Uri.parse(track.uri))
                    }
                } catch (e: Throwable) {
                    Diagnostics.error(TAG, "Audio decode failed for track ${track.id}", e)
                    _status.value = ExtractionTransitions.error(
                        track.id,
                        "Could not read audio (${whisperErrorText(e)})"
                    )
                    return@launch
                }
                if (pcm == null || pcm.isEmpty()) {
                    Diagnostics.error(TAG, "Audio decoder returned no PCM for track ${track.id}")
                    _status.value = ExtractionTransitions.error(track.id, "Could not read this audio file")
                    return@launch
                }
                if (!model.isFile) {
                    Diagnostics.error(TAG, "Whisper model file disappeared before transcription")
                    _status.value = ExtractionTransitions.error(track.id, "Whisper model file missing")
                    return@launch
                }
                val normalized = normalizeForWhisper(pcm)
                val language = whisperLanguageByCode(repo.settings.value.whisperLanguage)
                val vadPath = modelStore.vadModelPath()
                val options = WhisperOptions(
                    language = language.code,
                    initialPrompt = language.initialPrompt,
                    useVad = vadPath != null,
                    vadModelPath = vadPath
                )
                Diagnostics.info(
                    TAG,
                    "Whisper input for track ${track.id}: samples=${normalized.size}, " +
                        "language=${language.code}, vad=${vadPath != null}, source=$source"
                )
                _status.value = ExtractionTransitions.transcribing(track.id, 0.05f)
                val segments = try {
                    whisper.transcribe(model, normalized, WHISPER_THREADS, options) { progress ->
                        _status.value = ExtractionTransitions.progress(_status.value, 0.05f + 0.95f * progress)
                    }
                } catch (e: Throwable) {
                    Diagnostics.error(TAG, "Whisper transcription threw for track ${track.id}", e)
                    _status.value = ExtractionTransitions.error(track.id, whisperErrorText(e))
                    return@launch
                }
                if (cancelRequested) {
                    _status.value = ExtractionTransitions.cancelled(track.id)
                    return@launch
                }
                if (segments == null) {
                    val reason = whisper.lastError?.takeIf { it.isNotBlank() }
                        ?: "Whisper engine failed"
                    Diagnostics.error(TAG, "Transcription failed for track ${track.id}: $reason")
                    _status.value = ExtractionTransitions.error(track.id, reason)
                    return@launch
                }
                val doc = buildWhisperDoc(
                    segments,
                    System.currentTimeMillis(),
                    WHISPER_MODEL_VERSION,
                    language.code
                )
                if (doc.isEmpty) {
                    Diagnostics.warn(TAG, "Whisper found no lyrics for track ${track.id}")
                    _status.value = ExtractionTransitions.error(track.id, "No lyrics found in this song")
                    return@launch
                }
                val manualKept = !repo.lyricOf(track.id).isNullOrBlank()
                // Saved in lyrics_docs_v1 as its own doc; manual lyrics in lyrics_v1 stay untouched.
                repo.setLyricDoc(track.id, doc.copy(source = LyricsSource.WHISPER))
                Diagnostics.info(TAG, "Lyrics saved for track ${track.id}: ${doc.lines.size} lines")
                _status.value = ExtractionTransitions.done(track.id).copy(
                    message = if (manualKept) {
                        "Extracted lyrics saved separately. Your manual lyrics are kept."
                    } else {
                        "Lyrics saved"
                    }
                )
            } catch (e: CancellationException) {
                _status.value = ExtractionTransitions.cancelled(track.id)
                throw e
            } catch (e: Throwable) {
                Diagnostics.error(TAG, "Lyrics extraction failed for track ${track.id}", e)
                _status.value = if (cancelRequested) ExtractionTransitions.cancelled(track.id)
                else ExtractionTransitions.error(track.id, whisperErrorText(e))
            } finally {
                runCatching { Process.setThreadPriority(previousPriority) }
                job = null
            }
        }
        job = started
    }

    fun cancel() {
        cancelRequested = true
        // Ask the native decoder to stop; the worker finishes and clears its job.
        whisper.cancel()
        if (job?.isActive == true || _status.value.busy) {
            _status.value = ExtractionTransitions.cancelled(_status.value.trackId)
        }
    }

    fun clearFinishedMessage() {
        if (_status.value.state == ExtractionState.DONE || _status.value.state == ExtractionState.ERROR) {
            _status.value = ExtractionStatus()
        }
    }

    private companion object {
        const val TAG = "MoodwaveWhisper"
    }
}
