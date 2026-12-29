package com.wuming.android.tv.player.exo;

import static org.junit.Assert.assertEquals;

import org.junit.Test;

public class PlaybackHealthMonitorTest {

    @Test
    public void freshHealthCarriesMarginAndMonotonicRebufferEvidence() {
        PlaybackHealthMonitor monitor = new PlaybackHealthMonitor();
        monitor.record(1_000L, 1_250, 40L);
        monitor.record(1_100L, 1_300, 30L);

        PlaybackHealthMonitor.Snapshot snapshot =
                monitor.snapshot(1_200L);

        assertEquals(1_300, snapshot.marginPermille());
        assertEquals(40L, snapshot.rebufferId());
    }

    @Test
    public void staleHealthIsNotAppliedToAnotherTransfer() {
        PlaybackHealthMonitor monitor = new PlaybackHealthMonitor();
        monitor.record(1_000L, 1_250, 40L);

        PlaybackHealthMonitor.Snapshot snapshot = monitor.snapshot(
                1_000L + PlaybackHealthMonitor.FRESH_MILLIS + 1L);

        assertEquals(0, snapshot.marginPermille());
        assertEquals(0L, snapshot.rebufferId());
    }

    @Test
    public void extraRangesRequireFreshShortPlaybackAtTheByteLimit() {
        PlaybackHealthMonitor monitor = new PlaybackHealthMonitor();
        monitor.recordBufferLimit(100, 3000, false, true, 200);
        assertEquals(0, monitor.rangeReserveBytes(100, 100, 5, 160));
        monitor.recordBufferLimit(200, 3000, true, true, 40);
        assertEquals(180, monitor.rangeReserveBytes(201, 100, 5, 160));
        assertEquals(0, monitor.rangeReserveBytes(199, 100, 5, 160));
        assertEquals(0, monitor.rangeReserveBytes(201 + PlaybackHealthMonitor.FRESH_MILLIS, 100, 5, 160));
        monitor.recordBufferLimit(300, 3000, true, true, 200);
        assertEquals(240, monitor.rangeReserveBytes(300, 100, 5, 160));
        monitor.recordBufferLimit(310, 8000, true, true, 200);
        assertEquals(0, monitor.rangeReserveBytes(310, 100, 5, 160));
        monitor.recordBufferLimit(400, 3000, true, true, 200);
        monitor.recordBufferLimit(410, 3000, true, false, 200);
        assertEquals(0, monitor.rangeReserveBytes(410, 100, 5, 160));
    }

    @Test
    public void separatePlayersDoNotShareHealthOrClearEachOthersEvidence() {
        PlaybackHealthMonitor first = new PlaybackHealthMonitor();
        PlaybackHealthMonitor second = new PlaybackHealthMonitor();
        first.record(1_000L, 1_250, 40L);
        assertEquals(0, second.snapshot(1_000L).marginPermille());
        second.record(1_000L, 900, 20L);
        first.clear();
        assertEquals(900, second.snapshot(1_000L).marginPermille());
        assertEquals(20L, second.snapshot(1_000L).rebufferId());
    }
}
