package com.wuming.tv.core.playback

import java.util.Locale
import org.junit.Assert.assertEquals
import org.junit.Test

class ReceiveRateTest {
    @Test fun independentIntervalsHandleCounterResetAndZeroElapsedTime() {
        val first = ReceiveRate()
        val second = ReceiveRate()
        assertEquals("    0 KB/s", first.sample(100, 0, Locale.US))
        assertEquals("    0 KB/s", second.sample(400, 500, Locale.US))
        assertEquals("  512 KB/s", first.sample(100 + 524288, 1000, Locale.US))
        assertEquals("  1,5 MB/s", second.sample(400 + 786432, 1000, Locale.GERMANY))
        assertEquals("    0 KB/s", first.sample(0, 1500, Locale.US))
        assertEquals("    0 KB/s", first.sample(4096, 1500, Locale.US))
    }
}
