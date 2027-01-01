package com.moodwave.player.audio.lyrics

import android.content.Context
import com.moodwave.player.Diagnostics
import com.moodwave.player.model.ModelState
import com.moodwave.player.model.VocalModelStatus
import com.moodwave.player.model.VocalModelTransitions
import com.moodwave.player.model.WHISPER_VAD_MODEL_FILE_NAME
import com.moodwave.player.model.WHISPER_VAD_MODEL_SIZE_BYTES
import com.moodwave.player.model.WhisperModelSize
import com.moodwave.player.model.verifyWhisperModelFile
import com.moodwave.player.model.verifyWhisperVadModelFile
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest

/**
 * Owns the on-device Whisper models and the small bundled VAD model.
 * Models are not in the APK; the selected one is downloaded once on request,
 * checked by size and SHA-256, and kept in filesDir/models/whisper.
 * The VAD model (full build only) is copied from assets on first use.
 */
class WhisperModelStore(
    context: Context,
    initialModel: WhisperModelSize = WhisperModelSize.BASE
) {
    private val appContext = context.applicationContext
    private val dir = File(appContext.filesDir, "models/whisper")
    private val vadFile = File(dir, WHISPER_VAD_MODEL_FILE_NAME)
    private val vadLock = Any()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val _status = MutableStateFlow(VocalModelStatus())
    val status: StateFlow<VocalModelStatus> = _status
    private var downloadJob: Job? = null

    @Volatile
    private var selected: WhisperModelSize = initialModel

    init {
        val startModel = initialModel
        scope.launch {
            ensureVadModel()
            checkInstalled(startModel)
        }
    }

    fun currentModel(): WhisperModelSize = selected

    /** Switches the model shown and used for the next download/extraction. */
    fun selectModel(model: WhisperModelSize) {
        if (selected == model) return
        selected = model
        downloadJob?.cancel()
        downloadJob = null
        val file = File(dir, model.fileName)
        _status.value = if (file.isFile) {
            VocalModelStatus(ModelState.VERIFYING, 1f)
        } else {
            VocalModelStatus()
        }
        scope.launch { checkInstalled(model) }
    }

    fun modelFile(): File? {
        val file = File(dir, selected.fileName)
        return file.takeIf { _status.value.installed && it.isFile }
    }

    fun isInstalled(): Boolean = _status.value.installed

    /** Path of the bundled VAD model, or null when it is not available. */
    fun vadModelPath(): String? {
        if (isVadFileValid(vadFile)) return vadFile.absolutePath
        ensureVadModel()
        return vadFile.takeIf { isVadFileValid(it) }?.absolutePath
    }

    private fun isVadFileValid(file: File): Boolean =
        file.isFile && file.length() == WHISPER_VAD_MODEL_SIZE_BYTES

    private fun ensureVadModel() {
        if (isVadFileValid(vadFile)) return
        synchronized(vadLock) {
            if (isVadFileValid(vadFile)) return
            runCatching {
                dir.mkdirs()
                val temp = File(dir, "vad_${System.nanoTime()}.tmp")
                try {
                    appContext.assets.open("models/$WHISPER_VAD_MODEL_FILE_NAME").use { input ->
                        FileOutputStream(temp).use { out -> input.copyTo(out) }
                    }
                    val ok = verifyWhisperVadModelFile(temp.length(), sha256(temp))
                    if (ok && temp.length() == WHISPER_VAD_MODEL_SIZE_BYTES) {
                        if (vadFile.exists()) vadFile.delete()
                        if (!temp.renameTo(vadFile)) {
                            temp.copyTo(vadFile, overwrite = true)
                            temp.delete()
                        }
                        Diagnostics.info(TAG, "VAD model ready: ${vadFile.absolutePath}")
                    } else {
                        temp.delete()
                        Diagnostics.warn(TAG, "VAD model check failed")
                    }
                } finally {
                    if (temp.exists()) runCatching { temp.delete() }
                }
            }.onFailure {
                Diagnostics.warn(TAG, "VAD model not available: ${it.message}")
            }
        }
    }

    private fun checkInstalled(model: WhisperModelSize) {
        if (selected != model) return
        val file = File(dir, model.fileName)
        if (!file.isFile) {
            _status.value = VocalModelStatus(ModelState.NOT_INSTALLED)
            return
        }
        val ok = runCatching {
            verifyWhisperModelFile(model, file.length(), sha256(file))
        }.getOrElse {
            Diagnostics.error(TAG, "Could not check Whisper model", it)
            false
        }
        if (selected != model) return
        if (ok) {
            Diagnostics.info(
                TAG,
                "Whisper model verified: ${model.displayName} at ${file.absolutePath} (${file.length()} bytes)"
            )
            _status.value = VocalModelTransitions.verified(true)
        } else {
            Diagnostics.error(
                TAG,
                "Whisper model check failed (model=${model.key}, size=${file.length()}, expected=${model.sizeBytes})"
            )
            runCatching { file.delete() }
            _status.value = VocalModelStatus(ModelState.ERROR, 0f, "Model check failed")
        }
    }

    fun download() {
        if (_status.value.busy || _status.value.installed) return
        val model = selected
        _status.value = VocalModelTransitions.beginDownload(_status.value)
        val job = scope.launch {
            val target = File(dir, model.fileName)
            val temp = File(dir, "download_${model.key}_${System.nanoTime()}.tmp")
            var connection: HttpURLConnection? = null
            try {
                dir.mkdirs()
                connection = (URL(model.downloadUrl).openConnection() as HttpURLConnection).apply {
                    instanceFollowRedirects = true
                    connectTimeout = 20_000
                    readTimeout = 30_000
                    requestMethod = "GET"
                    setRequestProperty("User-Agent", "Moodwave/1.5.2")
                }
                connection.connect()
                val code = connection.responseCode
                if (code !in 200..299) throw IOException("HTTP $code")
                val total = connection.contentLengthLong.takeIf { it > 0 } ?: model.sizeBytes
                val digest = MessageDigest.getInstance("SHA-256")
                var read = 0L
                var lastUpdate = 0L
                connection.inputStream.use { input ->
                    FileOutputStream(temp).use { out ->
                        val buffer = ByteArray(64 * 1024)
                        while (true) {
                            val n = input.read(buffer)
                            if (n < 0) break
                            out.write(buffer, 0, n)
                            digest.update(buffer, 0, n)
                            read += n
                            if (read > model.sizeBytes + 1_000_000L) throw IOException("Model too large")
                            val now = System.currentTimeMillis()
                            if (now - lastUpdate >= 200L) {
                                lastUpdate = now
                                if (selected == model) {
                                    _status.value = VocalModelTransitions.progress(
                                        _status.value,
                                        read.toFloat() / total.coerceAtLeast(1L)
                                    )
                                }
                            }
                        }
                        out.flush()
                        runCatching { out.fd.sync() }
                    }
                }
                if (selected != model) {
                    temp.delete()
                    return@launch
                }
                _status.value = VocalModelTransitions.beginVerify(_status.value)
                val hash = digest.digest().joinToString("") { "%02x".format(it) }
                val ok = verifyWhisperModelFile(model, read, hash)
                if (ok) {
                    if (target.exists()) target.delete()
                    if (!temp.renameTo(target)) {
                        temp.copyTo(target, overwrite = true)
                        temp.delete()
                    }
                }
                if (ok && target.isFile && target.length() == model.sizeBytes) {
                    Diagnostics.info(
                        TAG,
                        "Whisper model installed: ${model.displayName} at ${target.absolutePath} ($read bytes, sha256=$hash)"
                    )
                    if (selected == model) _status.value = VocalModelTransitions.verified(true)
                } else {
                    Diagnostics.error(
                        TAG,
                        "Whisper model check failed after download (model=${model.key}): size=$read sha256=$hash"
                    )
                    temp.delete()
                    runCatching { target.delete() }
                    if (selected == model) {
                        _status.value = VocalModelTransitions.verified(false, "Model check failed")
                    }
                }
            } catch (e: CancellationException) {
                runCatching { temp.delete() }
                if (selected == model) _status.value = VocalModelTransitions.cancelled()
                throw e
            } catch (e: Throwable) {
                runCatching { temp.delete() }
                Diagnostics.error(TAG, "Whisper model download failed", e)
                val detail = e.message?.takeIf { it.isNotBlank() }?.take(60)
                val message = if (detail != null) "Download failed: $detail"
                else "Download failed (${e.javaClass.simpleName})"
                if (selected == model) _status.value = VocalModelTransitions.failed(message)
            } finally {
                runCatching { connection?.disconnect() }
                if (downloadJob === coroutineContext[Job]) downloadJob = null
            }
        }
        downloadJob = job
    }

    fun cancelDownload() {
        val job = downloadJob
        downloadJob = null
        if (job != null) {
            job.cancel()
            _status.value = VocalModelTransitions.cancelled()
        } else if (_status.value.state == ModelState.DOWNLOADING || _status.value.state == ModelState.VERIFYING) {
            _status.value = VocalModelTransitions.cancelled()
        }
    }

    private fun sha256(file: File): String {
        val digest = MessageDigest.getInstance("SHA-256")
        file.inputStream().use { input ->
            val buffer = ByteArray(64 * 1024)
            while (true) {
                val n = input.read(buffer)
                if (n < 0) break
                digest.update(buffer, 0, n)
            }
        }
        return digest.digest().joinToString("") { "%02x".format(it) }
    }

    private companion object {
        const val TAG = "MoodwaveWhisper"
    }
}
