package com.wuming.android.tv.player.exo;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

import android.net.Uri;

import androidx.media3.common.C;
import androidx.media3.datasource.DataSource;
import androidx.media3.datasource.DataSpec;
import androidx.media3.datasource.TransferListener;

import org.junit.Test;

import java.io.IOException;
import java.io.InterruptedIOException;
import java.net.SocketTimeoutException;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

/** Four one-byte parts per window make the exact rolling handoff observable. */
public class StreamingStabilityTest {
    private final CountDownLatch opened = new CountDownLatch(1);
    private final CountDownLatch release = new CountDownLatch(1);
    private final CountDownLatch cancelled = new CountDownLatch(1);
    private boolean timeout;
    private final AtomicInteger fallbackAt = new AtomicInteger(-1);
    private final byte[] content = {0, 1, 2, 3, 4, 5, 6, 7, 8, 9, 10, 11};
    private final byte[] result = new byte[content.length];
    private final DataSpec request = new DataSpec(Uri.parse("https://example.test/file.mp4"));
    private final ParallelRangeDataSource reader = new ParallelRangeDataSource(
            Part::new, content.length, "rolling-test", ParallelRangeDataSource.RangePolicy.buffered(4, 4));

    @Test(timeout = 10000)
    public void slowFutureOpenDoesNotBlockCurrentOrFollowingBytes() throws Exception {
        reader.open(request);
        try {
            readAhead();
            release.countDown();
            finish(7);
            assertEquals(-1, fallbackAt.get());
        } finally {
            release.countDown();
            reader.close();
        }
    }

    @Test(timeout = 10000)
    public void socketTimeoutFallsBackOnlyAtMissingByte() throws Exception {
        timeout = true;
        reader.open(request);
        try {
            finish(0);
            assertEquals(7, fallbackAt.get());
        } finally {
            reader.close();
        }
    }

    @Test(timeout = 10000)
    public void seekCancelsOutstandingOpenWithoutFallbackOrLeakingBytes() throws Exception {
        reader.open(request);
        try {
            readAhead();
            reader.close();
            assertTrue(cancelled.await(2, TimeUnit.SECONDS));
            reader.open(request.buildUpon().setPosition(9).build());
            byte[] tail = new byte[3];
            for (int i = 0; i < tail.length; i++) assertEquals(1, reader.read(tail, i, 1));
            assertArrayEquals(new byte[]{9, 10, 11}, tail);
            assertEquals(-1, fallbackAt.get());
        } finally {
            release.countDown();
            reader.close();
        }
    }

    private void readAhead() throws Exception {
        var executor = Executors.newSingleThreadExecutor();
        try {
            var earlier = executor.submit(() -> {
                for (int i = 0; i < 7; i++) assertEquals(1, reader.read(result, i, 1));
                return true;
            });
            assertTrue(opened.await(2, TimeUnit.SECONDS));
            assertTrue(earlier.get(2, TimeUnit.SECONDS));
        } finally {
            executor.shutdownNow();
            assertTrue(executor.awaitTermination(2, TimeUnit.SECONDS));
        }
    }

    private void finish(int offset) throws IOException {
        for (int i = offset; i < content.length; i++) assertEquals(1, reader.read(result, i, 1));
        assertEquals(C.RESULT_END_OF_INPUT, reader.read(result, 0, 1));
        assertArrayEquals(content, result);
    }

    private final class Part implements DataSource {
        private DataSpec spec;
        private int index;

        @Override public long open(DataSpec data) throws IOException {
            spec = data;
            index = (int) data.position;
            if (data.length > 1) {
                assertTrue(fallbackAt.compareAndSet(-1, index));
            } else if (index == 7) {
                opened.countDown();
                if (timeout) throw new IOException(new SocketTimeoutException());
                try {
                    if (!release.await(5, TimeUnit.SECONDS)) throw new IOException("Gate expired");
                } catch (InterruptedException interrupted) {
                    cancelled.countDown();
                    Thread.currentThread().interrupt();
                    throw new InterruptedIOException();
                }
            }
            return data.length;
        }

        @Override public Map<String, List<String>> getResponseHeaders() {
            return Map.of("Content-Range", List.of("bytes " + spec.position + "-" +
                    (spec.position + spec.length - 1) + "/" + content.length));
        }

        @Override public int read(byte[] buffer, int offset, int length) {
            if (index >= spec.position + spec.length) return C.RESULT_END_OF_INPUT;
            buffer[offset] = content[index++];
            return 1;
        }

        @Override public void close() {}
        @Override public Uri getUri() { return request.uri; }
        @Override public void addTransferListener(TransferListener listener) {}
    }
}
