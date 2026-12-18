package com.moodwave.player.playback

import android.media.audiofx.BassBoost
import android.media.audiofx.Equalizer
import android.media.audiofx.Virtualizer
import com.moodwave.player.model.PlaybackSettings
import kotlin.math.abs
import kotlin.math.ln

/**
 * Applies the equalizer, bass boost and virtualizer from [PlaybackSettings] to
 * the ExoPlayer audio session. Every effect call is guarded because some
 * devices do not support all effects.
 */
class AudioEffectsController {
    private var equalizer: Equalizer? = null
    private var bassBoost: BassBoost? = null
    private var virtualizer: Virtualizer? = null
    private var bandCentersHz = FloatArray(0)
    private var minLevelMb = -1500
    private var maxLevelMb = 1500

    @Synchronized
    fun attach(audioSessionId: Int) {
        if (audioSessionId <= 0 || equalizer != null) return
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
    }

    @Synchronized
    fun apply(settings: PlaybackSettings) {
        runCatching {
            equalizer?.let { eq ->
                // The equalizer stays off unless the user turns it on in settings.
                val enabled = settings.eqEnabled && settings.eqGains.any { abs(it) > 0.05f }
                eq.setEnabled(enabled)
                for (b in 0 until eq.numberOfBands) {
                    val hz = bandCentersHz.getOrElse(b) { 1000f }
                    val gainDb = interpolateGain(settings.eqGains, hz)
                    val millibels = (gainDb * 100f).toInt()
                        .coerceIn(minLevelMb, maxLevelMb)
                        .toShort()
                    runCatching { eq.setBandLevel(b.toShort(), millibels) }
                }
            }
        }
        runCatching {
            bassBoost?.let { bb ->
                val strength = (settings.bassBoost.coerceIn(0f, 1f) * 1000f).toInt()
                bb.setEnabled(strength > 0)
                if (strength > 0) bb.setStrength(strength.toShort())
            }
        }
        runCatching {
            virtualizer?.let { v ->
                val strength = (settings.virtualizer.coerceIn(0f, 1f) * 1000f).toInt()
                v.setEnabled(strength > 0)
                if (strength > 0) v.setStrength(strength.toShort())
            }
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

    @Synchronized
    fun release() {
        runCatching { equalizer?.release() }
        runCatching { bassBoost?.release() }
        runCatching { virtualizer?.release() }
        equalizer = null
        bassBoost = null
        virtualizer = null
    }
}
