package com.moodwave.player.audio.lyrics

import android.content.Context
import com.moodwave.player.Diagnostics
import com.moodwave.player.model.ModelState
import com.moodwave.player.model.VocalModelStatus
import com.moodwave.player.model.VocalModelTransitions
import com.moodwave.player.model.WHISPER_MODEL_DOWNLOAD_URL
import com.moodwave.player.model.WHISPER_MODEL_FILE_NAME
import com.moodwave.player.model.WHISPER_MODEL_SIZE_BYTES
import com.moodwave.player.model.verifyWhisperModelFile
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
 * Owns the on-device Whisper model. The model is not in the APK; it is
 * downloaded once on request, checked by size and SHA-256, and kept in
 * filesDir/models/whisper. Works offline after the download.
 */
class WhisperModelStore(context: Context) {
    private val appContext = context.applicationContext
    private val dir = File(appContext.filesDir, "models/whisper")
    private val modelFile = File(dir, WHISPER_MODEL_FILE_NAME)
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val _status = MutableStateFlow(VocalModelStatus())
    val status: StateFlow<VocalModelStatus> = _status
    private var downloadJob: Job? = null

    init {
        scope.launch { checkInstalled() }
    }

    fun modelFile(): File? = modelFile.takeIf { _status.value.installed && it.isFile }

    fun isInstalled(): Boolean = _status.value.installed

    private fun checkInstalled() {
        if (!modelFile.isFile) {
            _status.value = VocalModelStatus(ModelState.NOT_INSTALLED)
            return
        }
        val ok = runCatching {
            verifyWhisperModelFile(modelFile.length(), sha256(modelFile))
        }.getOrElse {
            Diagnostics.error(TAG, "Could not check Whisper model", it)
            false
        }
        if (ok) {
            Diagnostics.info(TAG, "Whisper model verified at ${modelFile.absolutePath} (${modelFile.length()} bytes)")
            _status.value = VocalModelTransitions.verified(true)
        } else {
            Diagnostics.error(TAG, "Whisper model check failed (size=${modelFile.length()}, expected=${WHISPER_MODEL_SIZE_BYTES})")
            runCatching { modelFile.delete() }
            _status.value = VocalModelStatus(ModelState.ERROR, 0f, "Model check failed")
        }
    }

    fun download() {
        if (_status.value.busy || _status.value.installed) return
        _status.value = VocalModelTransitions.beginDownload(_status.value)
        val job = scope.launch {
            val temp = File(dir, "download_${System.nanoTime()}.tmp")
            var connection: HttpURLConnection? = null
            try {
                dir.mkdirs()
                connection = (URL(WHISPER_MODEL_DOWNLOAD_URL).openConnection() as HttpURLConnection).apply {
                    instanceFollowRedirects = true
                    connectTimeout = 20_000
                    readTimeout = 30_000
                    requestMethod = "GET"
                    setRequestProperty("User-Agent", "Moodwave/1.5.0")
                }
                connection.connect()
                val code = connection.responseCode
                if (code !in 200..299) throw IOException("HTTP $code")
                val total = connection.contentLengthLong.takeIf { it > 0 } ?: WHISPER_MODEL_SIZE_BYTES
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
                            if (read > WHISPER_MODEL_SIZE_BYTES + 1_000_000L) throw IOException("Model too large")
                            val now = System.currentTimeMillis()
                            if (now - lastUpdate >= 200L) {
                                lastUpdate = now
                                _status.value = VocalModelTransitions.progress(
                                    _status.value,
                                    read.toFloat() / total.coerceAtLeast(1L)
                                )
                            }
                        }
                        out.flush()
                        runCatching { out.fd.sync() }
                    }
                }
                _status.value = VocalModelTransitions.beginVerify(_status.value)
                val hash = digest.digest().joinToString("") { "%02x".format(it) }
                val ok = verifyWhisperModelFile(read, hash)
                if (ok) {
                    if (modelFile.exists()) modelFile.delete()
                    if (!temp.renameTo(modelFile)) {
                        temp.copyTo(modelFile, overwrite = true)
                        temp.delete()
                    }
                }
                if (ok && modelFile.isFile && modelFile.length() == WHISPER_MODEL_SIZE_BYTES) {
                    Diagnostics.info(TAG, "Whisper model installed: ${modelFile.absolutePath} ($read bytes, sha256=$hash)")
                    _status.value = VocalModelTransitions.verified(true)
                } else {
                    Diagnostics.error(TAG, "Whisper model check failed after download: size=$read sha256=$hash")
                    temp.delete()
                    runCatching { modelFile.delete() }
                    _status.value = VocalModelTransitions.verified(false, "Model check failed")
                }
            } catch (e: CancellationException) {
                runCatching { temp.delete() }
                _status.value = VocalModelTransitions.cancelled()
                throw e
            } catch (e: Throwable) {
                runCatching { temp.delete() }
                Diagnostics.error(TAG, "Whisper model download failed", e)
                val detail = e.message?.takeIf { it.isNotBlank() }?.take(60)
                val message = if (detail != null) "Download failed: $detail"
                else "Download failed (${e.javaClass.simpleName})"
                _status.value = VocalModelTransitions.failed(message)
            } finally {
                runCatching { connection?.disconnect() }
                downloadJob = null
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
