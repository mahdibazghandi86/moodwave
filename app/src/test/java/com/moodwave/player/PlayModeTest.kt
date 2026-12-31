package com.moodwave.player

import com.moodwave.player.model.PlayMode
import com.moodwave.player.model.PlayModeRules
import com.moodwave.player.model.PlaybackSettings
import com.moodwave.player.model.playModeFromName
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.random.Random

/**
 * Tests for the player play mode button: the three-state cycle, the shuffle
 * order, the next / previous song choice in each mode, and the saved value.
 */
class PlayModeTest {

    // -------------------------------------------------------------- cycle

    @Test
    fun buttonCyclesOffShuffleRepeatOneOff() {
        assertEquals(PlayMode.SHUFFLE, PlayMode.OFF.next())
        assertEquals(PlayMode.REPEAT_ONE, PlayMode.SHUFFLE.next())
        assertEquals(PlayMode.OFF, PlayMode.REPEAT_ONE.next())
    }

    @Test
    fun fourTapsReturnToTheStart() {
        var mode = PlayMode.OFF
        repeat(3) { mode = mode.next() }
        assertEquals(PlayMode.OFF, mode)
        repeat(3) { mode = mode.next() }
        assertEquals(PlayMode.OFF, mode)
    }

    @Test
    fun activeModesAreShuffleAndRepeatOne() {
        assertFalse(PlayMode.OFF.isActive)
        assertTrue(PlayMode.SHUFFLE.isActive)
        assertTrue(PlayMode.REPEAT_ONE.isActive)
    }

    // -------------------------------------------------------------- shuffle order

    @Test
    fun shuffleOrderContainsEverySongOnceAndStartsWithCurrent() {
        val order = PlayModeRules.shuffleOrder(10, currentIndex = 4, random = Random(7))
        assertEquals(10, order.size)
        assertEquals("current song stays first", 4, order[0])
        assertEquals("every song appears exactly once", (0 until 10).toSet(), order.toSet())
    }

    @Test
    fun shuffleOrderDoesNotRepeatTheCurrentSongNext() {
        for (seed in 1..20) {
            val order = PlayModeRules.shuffleOrder(5, currentIndex = 2, random = Random(seed))
            assertEquals(2, order[0])
            val next = PlayModeRules.nextIndex(PlayMode.SHUFFLE, 2, 5, order)
            assertTrue("next must be another song", next != null && next != 2)
        }
    }

    @Test
    fun shuffleOrderIsRandomWithTheSeed() {
        val a = PlayModeRules.shuffleOrder(12, 0, Random(42))
        val b = PlayModeRules.shuffleOrder(12, 0, Random(42))
        assertEquals("same seed gives the same order", a, b)
        val c = PlayModeRules.shuffleOrder(12, 0, Random(43))
        assertTrue("different seeds can give a different order", a != c)
    }

    @Test
    fun shuffleOrderHandlesSmallAndBrokenSizes() {
        assertTrue(PlayModeRules.shuffleOrder(0, 0).isEmpty())
        assertTrue(PlayModeRules.shuffleOrder(-3, 0).isEmpty())
        assertEquals(listOf(0), PlayModeRules.shuffleOrder(1, 0, Random(1)))
        // An out of range current index falls back to a valid song.
        val order = PlayModeRules.shuffleOrder(3, currentIndex = 99, random = Random(1))
        assertEquals(3, order.size)
        assertTrue(order[0] in 0..2)
    }

    // -------------------------------------------------------------- next / previous

    @Test
    fun shuffleNextFollowsTheShuffleOrderAndEndsAfterTheLastSong() {
        val order = listOf(2, 0, 3, 1)
        assertEquals(0, PlayModeRules.nextIndex(PlayMode.SHUFFLE, 2, 4, order))
        assertEquals(3, PlayModeRules.nextIndex(PlayMode.SHUFFLE, 0, 4, order))
        assertEquals(1, PlayModeRules.nextIndex(PlayMode.SHUFFLE, 3, 4, order))
        assertNull("last song in shuffle order has no next", PlayModeRules.nextIndex(PlayMode.SHUFFLE, 1, 4, order))
    }

    @Test
    fun shufflePreviousGoesBackInTheShuffleOrder() {
        val order = listOf(2, 0, 3, 1)
        assertEquals(0, PlayModeRules.previousIndex(PlayMode.SHUFFLE, 3, 4, order))
        assertEquals(3, PlayModeRules.previousIndex(PlayMode.SHUFFLE, 1, 4, order))
        assertEquals(2, PlayModeRules.previousIndex(PlayMode.SHUFFLE, 0, 4, order))
        assertNull("first song in shuffle order has no previous", PlayModeRules.previousIndex(PlayMode.SHUFFLE, 2, 4, order))
    }

    @Test
    fun shufflePlaysEverySongOnceThenStops() {
        val size = 8
        val order = PlayModeRules.shuffleOrder(size, 0, Random(11))
        val played = ArrayList<Int>()
        var current: Int? = order[0]
        while (current != null) {
            played.add(current)
            current = PlayModeRules.nextIndex(PlayMode.SHUFFLE, current, size, order)
        }
        assertEquals("every song plays once in shuffle", (0 until size).toList(), played.sorted())
        assertEquals(size, played.size)
        // Going back from the end returns the same songs in reverse.
        var back: Int? = played.last()
        val reversed = ArrayList<Int>()
        while (back != null) {
            reversed.add(back)
            back = PlayModeRules.previousIndex(PlayMode.SHUFFLE, back, size, order)
        }
        assertEquals(played.reversed(), reversed)
    }

    @Test
    fun repeatOneAlwaysReturnsTheSameSong() {
        for (current in 0..4) {
            assertEquals(current, PlayModeRules.nextIndex(PlayMode.REPEAT_ONE, current, 5, emptyList()))
            assertEquals(current, PlayModeRules.previousIndex(PlayMode.REPEAT_ONE, current, 5, emptyList()))
        }
        // Even the last song and the first song stay on the same song.
        assertEquals(4, PlayModeRules.nextIndex(PlayMode.REPEAT_ONE, 4, 5, emptyList()))
        assertEquals(0, PlayModeRules.previousIndex(PlayMode.REPEAT_ONE, 0, 5, emptyList()))
    }

    @Test
    fun modeOffKeepsTheNormalListOrder() {
        val size = 4
        assertEquals(1, PlayModeRules.nextIndex(PlayMode.OFF, 0, size, emptyList()))
        assertEquals(2, PlayModeRules.nextIndex(PlayMode.OFF, 1, size, emptyList()))
        assertEquals(3, PlayModeRules.nextIndex(PlayMode.OFF, 2, size, emptyList()))
        assertNull("end of list has no next song", PlayModeRules.nextIndex(PlayMode.OFF, 3, size, emptyList()))

        assertNull("start of list has no previous song", PlayModeRules.previousIndex(PlayMode.OFF, 0, size, emptyList()))
        assertEquals(0, PlayModeRules.previousIndex(PlayMode.OFF, 1, size, emptyList()))
        assertEquals(1, PlayModeRules.previousIndex(PlayMode.OFF, 2, size, emptyList()))
    }

    @Test
    fun emptyQueueHasNoNextOrPreviousSongInAnyMode() {
        for (mode in PlayMode.entries) {
            assertNull(PlayModeRules.nextIndex(mode, 0, 0, emptyList()))
            assertNull(PlayModeRules.previousIndex(mode, 0, 0, emptyList()))
        }
    }

    @Test
    fun outOfRangeIndexIsClamped() {
        val order = listOf(1, 2, 0)
        // Too large: clamps to the last song, which has no next.
        assertNull(PlayModeRules.nextIndex(PlayMode.OFF, 99, 3, emptyList()))
        assertEquals(1, PlayModeRules.previousIndex(PlayMode.OFF, 99, 3, emptyList()))
        // Too small: clamps to the first song, which has no previous.
        assertEquals(1, PlayModeRules.nextIndex(PlayMode.OFF, -5, 3, emptyList()))
        assertNull(PlayModeRules.previousIndex(PlayMode.OFF, -5, 3, emptyList()))
        assertEquals(2, PlayModeRules.nextIndex(PlayMode.SHUFFLE, 1, 3, order))
    }

    // -------------------------------------------------------------- saved value

    @Test
    fun playModeIsSavedByNameAndReadBack() {
        for (mode in PlayMode.entries) {
            assertEquals(mode, playModeFromName(mode.name))
        }
    }

    @Test
    fun missingOrBrokenSavedModeFallsBackToOff() {
        assertEquals(PlayMode.OFF, playModeFromName(null))
        assertEquals(PlayMode.OFF, playModeFromName(""))
        assertEquals(PlayMode.OFF, playModeFromName("shuffle"))
        assertEquals(PlayMode.OFF, playModeFromName("REPEAT_ALL"))
    }

    @Test
    fun playModeLivesInTheSharedPlaybackSettings() {
        assertEquals(PlayMode.OFF, PlaybackSettings().playMode)
        val shuffled = PlaybackSettings().copy(playMode = PlayMode.SHUFFLE)
        assertEquals(PlayMode.SHUFFLE, shuffled.playMode)
        val repeated = shuffled.copy(playMode = PlayMode.REPEAT_ONE)
        assertEquals(PlayMode.REPEAT_ONE, repeated.playMode)
        // Other settings are untouched when the play mode changes.
        assertEquals(shuffled.volume, repeated.volume, 0.0001f)
        assertEquals(shuffled.speed, repeated.speed, 0.0001f)
    }
}
