package com.moodwave.player.model

/** Pinned model: UVR-MDX-NET-Voc_FT (ONNX, FP32), trained by Anjok07 and aufr33. */
const val VOCAL_MODEL_FILE_NAME = "UVR-MDX-NET-Voc_FT.onnx"
const val VOCAL_MODEL_DOWNLOAD_URL =
    "https://huggingface.co/aaatmy/uvr-mdx-net-onnx/resolve/main/UVR-MDX-NET-Voc_FT.onnx"
const val VOCAL_MODEL_SIZE_BYTES = 66_762_490L
const val VOCAL_MODEL_SHA256 = "534b2070fcc7df514b13ef660dc8cbb328679c2374d04354a5c42bb14ecce111"
/** Cache format/algorithm version; bump when stem writing or mixing changes. */
const val VOCAL_MODEL_VERSION = 2

/** Stem cache format: stereo vocal (L, R) then stereo music (L, R), 16-bit PCM. */
const val STEM_SAMPLE_RATE = 44_100
const val STEM_CHANNELS = 4
const val STEM_CACHE_MAX_BYTES = 1024L * 1024L * 1024L

/** MDX-Net UVR host parameters for UVR-MDX-NET-Voc_FT. */
const val MDX_N_FFT = 7680
const val MDX_HOP = 1024
const val MDX_DIM_F = 3072
const val MDX_CHUNK_FRAMES = 256
const val MDX_COMPENSATE = 1.021f

/** Keeps a slider gain between 0 and 1. Broken values fall back to 1 (100%). */
fun clampVocalGain(value: Float): Float =
    if (value.isFinite()) value.coerceIn(0f, 1f) else 1f

/** Mixes one vocal sample and one music sample with their gains; never clips past [-1, 1]. */
fun mixGainSample(vocal: Float, music: Float, vocalGain: Float, musicGain: Float): Float {
    val v = if (vocal.isFinite()) vocal else 0f
    val m = if (music.isFinite()) music else 0f
    val sum = v * clampVocalGain(vocalGain) + m * clampVocalGain(musicGain)
    return if (sum.isFinite()) sum.coerceIn(-1f, 1f) else 0f
}

/** Cache key changes when the file changes or the model version changes. */
fun stemCacheKey(
    trackId: Long,
    dateModifiedSec: Long,
    fileSize: Long,
    modelVersion: Int = VOCAL_MODEL_VERSION
): String = "${trackId}_${dateModifiedSec}_${fileSize}_$modelVersion"

fun stemCacheFileName(
    trackId: Long,
    dateModifiedSec: Long,
    fileSize: Long,
    modelVersion: Int = VOCAL_MODEL_VERSION
): String = "stem_${stemCacheKey(trackId, dateModifiedSec, fileSize, modelVersion)}.wav"

fun verifyModelFile(actualSize: Long, sha256: String): Boolean =
    actualSize == VOCAL_MODEL_SIZE_BYTES && sha256.equals(VOCAL_MODEL_SHA256, ignoreCase = true)

/** The stem file is used only when the switch is on, the model is ready and the cache is valid. */
fun shouldUseStem(enabled: Boolean, installed: Boolean, cacheValid: Boolean): Boolean =
    enabled && installed && cacheValid

/** A song needs background separation only when the switch is on, the model is ready and no cache exists. */
fun shouldQueuePreparation(enabled: Boolean, installed: Boolean, cacheValid: Boolean): Boolean =
    enabled && installed && !cacheValid

/** IDs to prepare now, current song first, then the next song; duplicates and cached songs are skipped. */
fun separationTargets(
    enabled: Boolean,
    installed: Boolean,
    currentId: Long?,
    currentCacheValid: Boolean,
    nextId: Long?,
    nextCacheValid: Boolean
): List<Long> {
    if (!enabled || !installed) return emptyList()
    val out = ArrayList<Long>(2)
    if (currentId != null && !currentCacheValid) out.add(currentId)
    if (nextId != null && nextId != currentId && !nextCacheValid) out.add(nextId)
    return out
}

/** Short user-facing text for a separation failure on this device. */
fun separationErrorText(error: Throwable?): String = when (error) {
    null -> "engine failed"
    is OutOfMemoryError -> "out of memory (unsupported device)"
    is UnsatisfiedLinkError, is NoClassDefFoundError, is ExceptionInInitializerError ->
        "unsupported device: engine library missing"
    is java.io.FileNotFoundException, is java.io.IOException -> "cache write failed"
    else -> "engine failed (${error.javaClass.simpleName.ifBlank { "error" }})"
}

/** Download button is offered when the model is missing, failed, or already installed. */
enum class ModelState { NOT_INSTALLED, DOWNLOADING, VERIFYING, INSTALLED, ERROR }

data class VocalModelStatus(
    val state: ModelState = ModelState.NOT_INSTALLED,
    val progress: Float = 0f,
    val message: String = ""
) {
    val installed: Boolean get() = state == ModelState.INSTALLED
    val busy: Boolean get() = state == ModelState.DOWNLOADING || state == ModelState.VERIFYING
}

/** Pure state moves for the model download; the store uses these so tests cover the same path. */
object VocalModelTransitions {
    fun beginDownload(current: VocalModelStatus): VocalModelStatus =
        if (current.busy || current.installed) current else VocalModelStatus(ModelState.DOWNLOADING, 0f)

    fun progress(current: VocalModelStatus, fraction: Float): VocalModelStatus =
        if (current.state != ModelState.DOWNLOADING) current
        else current.copy(progress = if (fraction.isFinite()) fraction.coerceIn(0f, 1f) else 0f)

    fun beginVerify(current: VocalModelStatus): VocalModelStatus =
        if (current.state != ModelState.DOWNLOADING) current
        else current.copy(state = ModelState.VERIFYING, progress = 1f)

    fun verified(ok: Boolean, message: String = ""): VocalModelStatus =
        if (ok) VocalModelStatus(ModelState.INSTALLED, 1f)
        else VocalModelStatus(ModelState.ERROR, 0f, message.ifBlank { "Model check failed" })

    fun failed(message: String): VocalModelStatus = VocalModelStatus(ModelState.ERROR, 0f, message)

    fun cancelled(): VocalModelStatus = VocalModelStatus(ModelState.NOT_INSTALLED, 0f)
}
