package com.moodwave.player.playback

import android.media.audiofx.BassBoost
import android.media.audiofx.DynamicsProcessing
import android.media.audiofx.Equalizer
import android.media.audiofx.LoudnessEnhancer
import android.media.audiofx.Virtualizer
import android.os.Build
import com.moodwave.player.model.PlaybackSettings
import com.moodwave.player.model.loudnessBoostMb
import kotlin.math.ln

/**
 * Applies the equalizer, bass boost and virtualizer from [PlaybackSettings] to
 * the ExoPlayer audio session.
 *
 * ExoPlayer only creates its audio session when it starts writing audio, so the
 * session id is usually not known when the player is built. [attach] is called
 * again whenever the session id changes and from the playback tick as a retry.
 * Every effect call is guarded because some devices do not support all effects.
 */
class AudioEffectsController {
    private var equalizer: Equalizer? = null
    private var bassBoost: BassBoost? = null
    private var virtualizer: Virtualizer? = null
    private var loudness: LoudnessEnhancer? = null
    private var limiter: DynamicsProcessing? = null
    private var bandCentersHz = FloatArray(0)
    private var minLevelMb = -1500
    private var maxLevelMb = 1500
    private var sessionId = 0
    private var desired: PlaybackSettings? = null
    private var lastAttachAttemptMs = 0L

    /**
     * Binds the effects to the given audio session and re-applies the last
     * settings. Safe to call often: it skips the work when the same session is
     * already bound, and retries a failed attach at most once per second.
     */
    @Synchronized
    fun attach(audioSessionId: Int, force: Boolean = false) {
        if (audioSessionId <= 0) return
        if (!force && audioSessionId == sessionId && equalizer != null) return
        val now = System.currentTimeMillis()
        if (!force && audioSessionId == sessionId && now - lastAttachAttemptMs < 1000L) return
        lastAttachAttemptMs = now
        releaseEffects()
        sessionId = audioSessionId
        runCatching {
            val eq = Equalizer(0, audioSessionId)
            val range = eq.bandLevelRange
            minLevelMb = range[0].toInt()
            maxLevelMb = range[1].toInt()
            val count = eq.numberOfBands.toInt()
            bandCentersHz = FloatArray(count) { i ->
                val center = eq.getCenterFreq(i.toShort())
                if (center > 0) center / 1000f else 1000f
            }
            equalizer = eq
        }
        runCatching {
            val bb = BassBoost(0, audioSessionId)
            if (bb.strengthSupported) bassBoost = bb else bb.release()
        }
        runCatching {
            val v = Virtualizer(0, audioSessionId)
            if (v.strengthSupported) virtualizer = v else v.release()
        }
        runCatching {
            loudness = LoudnessEnhancer(audioSessionId)
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            // Simple safety limiter: catches loud peaks after the boost so the
            // sound does not clip badly at 150% and 200%.
            runCatching {
                val limiterStage = DynamicsProcessing.Limiter(
                    true,  // in use
                    true,  // enabled
                    0,     // link group
                    1f,    // attack time in ms
                    100f,  // release time in ms
                    20f,   // ratio
                    -1.5f, // threshold in dB
                    0f     // post gain in dB
                )
                val cfg = DynamicsProcessing.Config.Builder(
                    DynamicsProcessing.VARIANT_FAVOR_TIME_RESOLUTION,
                    2, false, 0, false, 0, false, 0, true
                ).setLimiterAllChannelsTo(limiterStage).build()
                limiter = DynamicsProcessing(0, audioSessionId, cfg)
            }
        }
        desired?.let { applyInternal(it) }
    }

    /** Remembers the settings and applies them when the effects are bound. */
    @Synchronized
    fun apply(settings: PlaybackSettings) {
        desired = settings
        applyInternal(settings)
    }

    private fun applyInternal(settings: PlaybackSettings) {
        runCatching {
            equalizer?.let { eq ->
                // Set the band levels first, then turn the effect on.
                for (b in 0 until eq.numberOfBands) {
                    val hz = bandCentersHz.getOrElse(b) { 1000f }
                    val gainDb = interpolateGain(settings.eqGains, hz)
                    val millibels = (gainDb * 100f).toInt()
                        .coerceIn(minLevelMb, maxLevelMb)
                        .toShort()
                    runCatching { eq.setBandLevel(b.toShort(), millibels) }
                }
                runCatching { eq.setEnabled(settings.eqEnabled) }
            }
        }
        runCatching {
            bassBoost?.let { bb ->
                val strength = (settings.bassBoost.coerceIn(0f, 1f) * 1000f).toInt()
                if (strength > 0) runCatching { bb.setStrength(strength.toShort()) }
                runCatching { bb.setEnabled(strength > 0) }
            }
        }
        runCatching {
            virtualizer?.let { v ->
                val strength = (settings.virtualizer.coerceIn(0f, 1f) * 1000f).toInt()
                if (strength > 0) runCatching { v.setStrength(strength.toShort()) }
                runCatching { v.setEnabled(strength > 0) }
            }
        }
        val boostMb = loudnessBoostMb(settings.volume)
        runCatching {
            loudness?.let { le ->
                if (boostMb > 0) runCatching { le.setTargetGain(boostMb) }
                runCatching { le.setEnabled(boostMb > 0) }
            }
        }
        runCatching {
            limiter?.let { dp -> runCatching { dp.setEnabled(boostMb > 0) } }
        }
    }

    private fun interpolateGain(gains: List<Float>, hz: Float): Float {
        if (gains.isEmpty()) return 0f
        if (gains.size < 2) return gains[0]
        // UI bands are at 60, 230, 910, 3600 and 14000 Hz (log spaced).
        val freq = hz.coerceIn(60f, 14000f)
        val pos = (ln(freq / 60f) / ln(14000f / 60f)) * (gains.size - 1)
        val low = pos.toInt().coerceIn(0, gains.size - 2)
        val frac = (pos - low).coerceIn(0f, 1f)
        return gains[low] * (1f - frac) + gains[low + 1] * frac
    }

    private fun releaseEffects() {
        runCatching { equalizer?.release() }
        runCatching { bassBoost?.release() }
        runCatching { virtualizer?.release() }
        runCatching { loudness?.release() }
        runCatching { limiter?.release() }
        equalizer = null
        bassBoost = null
        virtualizer = null
        loudness = null
        limiter = null
    }

    @Synchronized
    fun release() {
        releaseEffects()
        sessionId = 0
    }
}
