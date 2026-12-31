package com.moodwave.player.ui.components

/**
 * Keeps cover bitmaps small. A phone photo used as a cover can be 100 megapixels;
 * decoding it at full size takes hundreds of megabytes and kills the app.
 */
object ImageSizing {
    /** Longest side of a decoded cover image in pixels. */
    const val MAX_ART_PX = 512
    private const val MAX_SAMPLE = 256

    /**
     * Power-of-two sample size so both sides of the decoded image stay at or
     * below [maxPx]. Unknown sizes (0 or less) return 1.
     */
    fun inSampleSize(width: Int, height: Int, maxPx: Int = MAX_ART_PX): Int {
        if (width <= 0 || height <= 0 || maxPx <= 0) return 1
        var sample = 1
        var w = width
        var h = height
        while ((w > maxPx || h > maxPx) && sample < MAX_SAMPLE) {
            sample *= 2
            w /= 2
            h /= 2
        }
        return sample
    }
}
