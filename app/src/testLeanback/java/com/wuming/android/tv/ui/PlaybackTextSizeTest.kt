package com.wuming.android.tv.ui

import org.junit.Assert.assertEquals
import org.junit.Test

class PlaybackTextSizeTest {
    @Test fun screenHeightSetsTheDefaultSize() {
        for ((height, expected) in listOf(720 to 16f, 1080 to 24f, 1440 to 32f, 2160 to 48f)) {
            assertEquals(expected, PlaybackTextSize.pixels(height, 100), 0.001f)
        }
    }

    @Test fun preferenceScalesTheScreenBaselineOnce() {
        assertEquals(9.6f, PlaybackTextSize.pixels(1080, 40), 0.001f)
        assertEquals(19.2f, PlaybackTextSize.pixels(1080, 80), 0.001f)
        assertEquals(38.4f, PlaybackTextSize.pixels(1080, 160), 0.001f)
    }
}
