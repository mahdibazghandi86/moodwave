package com.moodwave.player.audio.separation

import android.content.Context
import com.moodwave.player.Diagnostics
import com.moodwave.player.model.ModelState
import com.moodwave.player.model.VOCAL_MODEL_DOWNLOAD_URL
import com.moodwave.player.model.VOCAL_MODEL_FILE_NAME
import com.moodwave.player.model.VOCAL_MODEL_SIZE_BYTES
import com.moodwave.player.model.VocalModelStatus
import com.moodwave.player.model.VocalModelTransitions
import com.moodwave.player.model.verifyModelFile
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
 * Owns the on-device vocal separation model. The model is not in the APK; it is
 * downloaded once on request, checked by size and SHA-256, and then kept in
 * filesDir/models. Nothing is downloaded or processed while the switch is off.
 */
class VocalModelStore(context: Context) {
    private val appContext = context.applicationContext
    private val dir = File(appContext.filesDir, "models")
    private val modelFile = File(dir, VOCAL_MODEL_FILE_NAME)
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val _status = MutableStateFlow(VocalModelStatus())
    val status: StateFlow<VocalModelStatus> = _status
    private var downloadJob: Job? = null

    init {
        scope.launch { checkInstalled() }
    }

    fun modelFile(): File? = modelFile.takeIf { _status.value.installed && it.isFile }

    fun isInstalled(): Boolean = _status.value.installed

    fun refreshInstalled() {
        scope.launch { checkInstalled() }
    }

    private fun checkInstalled() {
        if (!modelFile.isFile) {
            _status.value = VocalModelStatus(ModelState.NOT_INSTALLED)
            return
        }
        val ok = runCatching {
            verifyModelFile(modelFile.length(), sha256(modelFile))
        }.getOrElse {
            Diagnostics.error(TAG, "Could not check vocal model", it)
            false
        }
        if (ok) {
            Diagnostics.info(TAG, "Vocal model verified at ${modelFile.absolutePath} (${modelFile.length()} bytes)")
            _status.value = VocalModelTransitions.verified(true)
        } else {
            Diagnostics.error(TAG, "Vocal model check failed (size=${modelFile.length()}, expected=${VOCAL_MODEL_SIZE_BYTES})")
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
                connection = (URL(VOCAL_MODEL_DOWNLOAD_URL).openConnection() as HttpURLConnection).apply {
                    instanceFollowRedirects = true
                    connectTimeout = 20_000
                    readTimeout = 30_000
                    requestMethod = "GET"
                }
                connection.connect()
                val code = connection.responseCode
                if (code !in 200..299) throw IOException("HTTP $code")
                val total = connection.contentLengthLong.takeIf { it > 0 } ?: VOCAL_MODEL_SIZE_BYTES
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
                val ok = verifyModelFile(read, hash)
                if (ok) {
                    if (modelFile.exists()) modelFile.delete()
                    if (!temp.renameTo(modelFile)) {
                        temp.copyTo(modelFile, overwrite = true)
                        temp.delete()
                    }
                }
                if (ok && modelFile.isFile && modelFile.length() == VOCAL_MODEL_SIZE_BYTES) {
                    Diagnostics.info(TAG, "Vocal model installed: ${modelFile.absolutePath} ($read bytes, sha256=$hash)")
                    _status.value = VocalModelTransitions.verified(true)
                } else {
                    Diagnostics.error(TAG, "Vocal model check failed after download: size=$read sha256=$hash")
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
                Diagnostics.error(TAG, "Vocal model download failed", e)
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
        const val TAG = "MoodwaveVocal"
    }
}
