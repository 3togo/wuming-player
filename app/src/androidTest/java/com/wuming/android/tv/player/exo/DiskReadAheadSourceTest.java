package com.wuming.android.tv.player.exo;

import static org.junit.Assert.*;

import android.net.Uri;
import android.os.SystemClock;
import androidx.media3.common.C;
import androidx.media3.datasource.DataSource;
import androidx.media3.datasource.DataSpec;
import androidx.media3.datasource.TransferListener;
import com.wuming.tv.core.playback.OpenDrivePlaybackHints;
import java.io.File;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

public class DiskReadAheadSourceTest {
    @Rule public final TemporaryFolder directory = new TemporaryFolder();
    private static final int MIB = 1024 * 1024;
    private final CountDownLatch firstBatch = new CountDownLatch(5);
    private CountDownLatch nextBatch = new CountDownLatch(5);
    private static final int SIZE = 28 * 1024 * 1024 + 17;
    private final DataSpec request = new DataSpec(Uri.parse("https://example.test/video.mp4"));
    private final CountDownLatch reachedTail = new CountDownLatch(1);
    private final AtomicInteger checks = new AtomicInteger();
    private final PlaybackHealthMonitor health = new PlaybackHealthMonitor();
    private boolean noStore;
    private boolean delaySecondPart;

    private DiskReadAheadSource reader() {
        File storage = new File(directory.getRoot().getPath()) {
            @Override public long getUsableSpace() { return 512L * 1024 * 1024; }
        };
        return new DiskReadAheadSource(new ParallelRangeDataSource.Factory(
                Part::new, 0, OpenDrivePlaybackHints.PROFILE_GENERIC_HTTP, health), storage,
                () -> { checks.incrementAndGet(); return true; }, health);
    }

    @Test(timeout = 20000)
    public void stallActivatesReadAheadAndSeekStartsFresh() throws Exception {
        DiskReadAheadSource source = reader();
        try {
            assertEquals(SIZE, source.open(request));
            assertEquals(1, checks.get());
            long now = SystemClock.elapsedRealtime();
            health.record(now, 0, now);
            byte[] initial = new byte[65536];
            assertTrue(source.read(initial, 0, initial.length) > 0);
            assertTrue(reachedTail.await(8, TimeUnit.SECONDS));
            assertTrue(checks.get() > 1);
            assertEquals(request.uri, source.getUri());
            int beforeSeek = checks.get();
            health.clear();
            int start = 1234567;
            assertEquals(SIZE - start, source.open(request.buildUpon().setPosition(start).build()));
            byte[] block = new byte[32761];
            int position = start;
            for (int n; (n = source.read(block, 0, block.length)) != C.RESULT_END_OF_INPUT;) {
                for (int i = 0; i < n; i++) {
                    if (block[i] != (byte) (position % 251)) fail("Wrong byte at " + position);
                    position++;
                }
            }
            assertEquals(SIZE, position);
            assertEquals(beforeSeek + 1, checks.get());
        } finally {
            source.close();
        }
        assertNull(source.getUri());
    }

    @Test(timeout = 15000)
    public void shortFullBufferRefillsBeforeTheOrdinaryHalfWindow() throws Exception {
        DiskReadAheadSource source = reader();
        try {
            assertEquals(SIZE, source.open(request));
            byte[] block = new byte[65536];
            int position = 0;
            while (position < 6 * MIB) {
                if (position == 4 * MIB) {
                    assertTrue(firstBatch.await(4, TimeUnit.SECONDS));
                    assertEquals(5, nextBatch.getCount());
                    health.recordBufferLimit(SystemClock.elapsedRealtime(), 2500, true, true, 12L * MIB);
                }
                int n = source.read(block, 0, Math.min(block.length, 6 * MIB - position));
                assertTrue(n > 0);
                position += n;
            }
            // Four fully downloaded parts remain. Normal refill waits until just two remain.
            assertTrue(nextBatch.await(4, TimeUnit.SECONDS));
            assertEquals(1, reachedTail.getCount());
            health.clear();
            while (position < SIZE) {
                int n = source.read(block, 0, block.length);
                assertTrue(n > 0);
                for (int i = 0; i < n; i++) {
                    if (block[i] != (byte) (position % 251)) fail("Wrong byte at " + position);
                    position++;
                }
            }
            assertEquals(SIZE, position);
            assertEquals(C.RESULT_END_OF_INPUT, source.read(block, 0, 1));
        } finally {
            source.close();
        }
    }

    @Test(timeout = 15000)
    public void delayedRangeCanStartABurstBeforeAStall() throws Exception {
        delaySecondPart = true;
        nextBatch = new CountDownLatch(3); // 8 MiB pending leaves three 2 MiB slots under pressure.
        DiskReadAheadSource source = reader();
        try {
            assertEquals(SIZE, source.open(request));
            byte[] block = new byte[65536];
            for (int position = 0; position < 8 * MIB;) {
                if (position == 4 * MIB) {
                    assertTrue(firstBatch.await(4, TimeUnit.SECONDS));
                    health.recordBufferLimit(SystemClock.elapsedRealtime(), 400, true, true, 0,
                            4 * MIB, 2_000_000);
                }
                if (position == 6 * MIB) assertTrue(nextBatch.await(4, TimeUnit.SECONDS));
                int n = source.read(block, 0, Math.min(block.length, 8 * MIB - position));
                assertTrue(n > 0);
                position += n;
            }
            assertTrue(reachedTail.await(5, TimeUnit.SECONDS));
            assertEquals(0, health.getLastRebufferMs());
        } finally {
            source.close();
        }
    }

    @Test(timeout = 10000)
    public void noStoreProbeKeepsOrdinaryTransport() throws Exception {
        noStore = true;
        DiskReadAheadSource source = reader();
        try {
            assertEquals(SIZE, source.open(request));
            assertEquals(1, source.read(new byte[1], 0, 1));
            assertEquals(0, checks.get());
        } finally {
            source.close();
        }
    }

    private final class Part implements DataSource {
        private DataSpec spec;
        private int offset;
        @Override public void addTransferListener(TransferListener listener) {}
        @Override public long open(DataSpec spec) {
            this.spec = spec;
            offset = (int) spec.position;
            return spec.length;
        }
        @Override public Map<String, List<String>> getResponseHeaders() {
            return Map.of("Content-Range", List.of("bytes " + spec.position + "-" +
                    (spec.position + spec.length - 1) + "/" + SIZE),
                    "Cache-Control", List.of(noStore ? "no-store" : "public"));
        }
        @Override public int read(byte[] data, int start, int length) {
            // Model a worker delay hidden by the preceding buffered range.
            if (delaySecondPart && spec.position == 6L * MIB && offset == spec.position) {
                try {
                    TimeUnit.MILLISECONDS.sleep(600);
                } catch (InterruptedException interrupted) {
                    Thread.currentThread().interrupt();
                    return C.RESULT_END_OF_INPUT;
                }
            }
            int n = (int) Math.min(length, spec.position + spec.length - offset);
            if (n <= 0) return C.RESULT_END_OF_INPUT;
            for (int i = 0; i < n; i++) data[start + i] = (byte) (offset++ % 251);
            if (offset == SIZE) reachedTail.countDown();
            return n;
        }
        @Override public Uri getUri() { return request.uri; }
        @Override public void close() {
            if (spec.position >= 4L * MIB && spec.position < 14L * MIB) firstBatch.countDown();
            if (spec.position >= 14L * MIB && spec.position < 24L * MIB) nextBatch.countDown();
        }
    }
}
