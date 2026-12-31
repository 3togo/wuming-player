package com.wuming.android.tv.ui

import androidx.media3.common.C
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Test

class PlaybackProgressLineTest {
    @Test fun missingPreferenceDefaultsToTwoTenthsOfAPercent() {
        val step = PlaybackProgressLine.heightStep
        assertEquals("0.2%", PlaybackProgressLine.heightChoices("Off")[step])
        assertEquals(2, PlaybackProgressLine.pixels(1080, step))
    }

    @Test fun toggleRestoresEachHeightAndDefaultsForMissingOrInvalidHistory() {
        for (step in 1..5) {
            val off = PlaybackProgressLine.toggledHeight(step, 2)
            assertEquals(0, off)
            assertEquals(step, PlaybackProgressLine.toggledHeight(off, step))
        }
        for (invalid in listOf(-1, 0, 6)) assertEquals(2, PlaybackProgressLine.toggledHeight(0, invalid))
    }

    @Test fun offersOffAndTenthsOfAPercent() {
        assertEquals(listOf("Off", "0.1%", "0.2%", "0.3%", "0.4%", "0.5%"), PlaybackProgressLine.heightChoices("Off").toList())
    }

    @Test fun colorDefaultsToMatrixAndRejectsUnknownChoices() {
        assertEquals(8, PlaybackProgressLine.colorIndex)
        for (index in 0..8) assertEquals(index, PlaybackProgressLine.validColorIndex(index))
        assertEquals(8, PlaybackProgressLine.validColorIndex(-1))
        assertEquals(8, PlaybackProgressLine.validColorIndex(Int.MAX_VALUE))
    }

    @Test fun matrixRepeatsShiftedRgbRowsAtPixelResolution() {
        val (r, g, b) = listOf(1, 2, 3)
        val tile = PlaybackProgressLine.matrixTile(intArrayOf(r, g, b))
        assertArrayEquals(intArrayOf(r, g, b, g, b, r, b, r, g), tile)
    }

    @Test fun opacityDefaultsToFullAndMatchesEveryChoice() {
        assertEquals(1f, PlaybackProgressLine.alpha(PlaybackProgressLine.opacityIndex), 0f)
        val choices = PlaybackProgressLine.opacityChoices()
        assertEquals(10, choices.size)
        for ((index, percent) in (10..100 step 10).withIndex()) {
            assertEquals("$percent%", choices[index])
            assertEquals(percent / 100f, PlaybackProgressLine.alpha(index), 0f)
        }
    }

    @Test fun eachStepHasItsOwnPixelMinimum() {
        for (height in listOf(480, 720, 1000, 1080)) {
            assertEquals("height=$height", listOf(0, 1, 2, 3, 4, 5), (0..5).map { PlaybackProgressLine.pixels(height, it) })
        }
        assertEquals(0, PlaybackProgressLine.pixels(0, 5))
    }

    @Test fun largerScreensUseTheRoundedPercentageWithoutACap() {
        assertEquals(listOf(0, 2, 4, 6, 9, 11), (0..5).map { PlaybackProgressLine.pixels(2160, it) })
    }

    @Test fun fillsFromLeftToRightAndFollowsBackwardSeeks() {
        assertEquals(0, PlaybackProgressLine.level(0, 8000))
        assertEquals(7500, PlaybackProgressLine.level(6000, 8000))
        assertEquals(2500, PlaybackProgressLine.level(2000, 8000))
        assertEquals(10000, PlaybackProgressLine.level(8000, 8000))
    }

    @Test fun ignoresUnknownDurationAndClampsOutOfRangePositions() {
        assertEquals(0, PlaybackProgressLine.level(1000, C.TIME_UNSET))
        assertEquals(0, PlaybackProgressLine.level(1000, 0))
        assertEquals(0, PlaybackProgressLine.level(-1, 8000))
        assertEquals(10000, PlaybackProgressLine.level(8001, 8000))
    }
}
