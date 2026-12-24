package com.moodwave.player

import com.moodwave.player.model.PlaybackSettings
import com.moodwave.player.model.loudnessBoostMb
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class VolumeBoostTest {
    @Test
    fun defaultVolumeIsFull() {
        assertEquals(1f, PlaybackSettings().volume, 0.0001f)
    }

    @Test
    fun noBoostAtOrBelowFullVolume() {
        assertEquals(0, loudnessBoostMb(0f))
        assertEquals(0, loudnessBoostMb(0.5f))
        assertEquals(0, loudnessBoostMb(1f))
    }

    @Test
    fun boostGrowsAboveFullVolume() {
        val at150 = loudnessBoostMb(1.5f)
        val at200 = loudnessBoostMb(2f)
        assertTrue(at150 in 3500..3550)
        assertTrue(at200 in 6000..6050)
        assertEquals(at200, loudnessBoostMb(3f))
    }
}
