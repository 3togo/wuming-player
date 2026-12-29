package com.wuming.tv.core.playback

import java.io.ByteArrayInputStream
import java.io.EOFException
import java.io.File
import java.io.InputStream
import java.io.InterruptedIOException
import java.net.SocketTimeoutException
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicLong
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class DiskReadAheadTest {
    @get:Rule val files = TemporaryFolder()
    private val mib = 1024L * 1024
    private fun pressured() = DiskReadAheadPolicy().apply { networkRead(8_000) }
    private val size = 35 * mib + 17

    private fun directory(space: Long = 416 * mib) = object : File(files.root.path) {
        override fun getUsableSpace(): Long = space
    }

    private open inner class Media : InputStream() {
        val position = AtomicLong()
        val full = CountDownLatch(1)
        val closed = CountDownLatch(1)
        override fun read(): Int = error("bulk reads only")
        override fun read(b: ByteArray, off: Int, len: Int): Int {
            val start = position.getAndAdd(len.toLong())
            for (i in 0 until len) b[off + i] = ((start + i) % 251).toByte()
            if (start + len == 16 * mib) full.countDown()
            return len
        }
        override fun close() = closed.countDown()
    }

    private fun verify(input: InputStream, start: Long = 0) {
        val buffer = ByteArray(31117)
        var delivered = start
        while (true) {
            val n = input.read(buffer, 7, buffer.size - 7)
            if (n == -1) break
            for (i in 0 until n) {
                if (buffer[i + 7] != ((delivered + i) % 251).toByte()) fail("Wrong byte at ${delivered + i}")
            }
            delivered += n
        }
        assertEquals(size, delivered)
    }

    @Test(timeout = 15000) fun boundedRingWrapsWithoutGapsOrNamedFiles() {
        val media = Media()
        DiskReadAhead.open(media, size, directory(), pressured()) { true }.use { input ->
            assertNotSame(media, input)
            assertTrue(media.full.await(5, TimeUnit.SECONDS))
            assertEquals(16 * mib, media.position.get())
            assertTrue(files.root.list()!!.isEmpty())
            val other = Media()
            assertSame(other, DiskReadAhead.open(other, size, directory()) { true })
            verify(input)
        }
        assertTrue(media.closed.await(2, TimeUnit.SECONDS))
    }

    @Test(timeout = 10000) fun revokedPermissionDrainsAndContinuesOnDemand() {
        val media = Media()
        val revoked = CountDownLatch(1)
        DiskReadAhead.open(media, size, directory(), pressured()) {
            (media.position.get() < 4 * mib).also { if (!it) revoked.countDown() }
        }.use { input ->
            assertTrue(revoked.await(3, TimeUnit.SECONDS))
            assertEquals(4 * mib, media.position.get())
            verify(input)
        }
    }

    @Test fun shortResponseAndNetworkFailureFollowAlreadyQueuedData() {
        for (failure in listOf(null, SocketTimeoutException())) {
            val media = object : Media() {
                override fun read(b: ByteArray, off: Int, len: Int): Int {
                    if (position.get() > 0) return if (failure == null) -1 else throw failure
                    return super.read(b, off, 19)
                }
            }
            DiskReadAhead.open(media, size, directory(), pressured()) { true }.use { stream ->
                assertEquals(19, stream.read(ByteArray(20)))
                if (failure == null) assertThrows(EOFException::class.java) { stream.read() }
                else assertSame(failure, assertThrows(SocketTimeoutException::class.java) { stream.read() })
            }
        }
    }

    @Test fun closeCancelsAWaitingProducerAndReleasesSlot() {
        val media = Media()
        val stream = DiskReadAhead.open(media, size, directory(), pressured()) { true }
        stream.use { assertTrue(media.full.await(5, TimeUnit.SECONDS)) }
        stream.close()
        assertTrue(media.closed.await(2, TimeUnit.SECONDS))
        assertThrows(InterruptedIOException::class.java) { stream.read() }
        val next = Media()
        DiskReadAhead.open(next, size, directory(), pressured()) { true }.use { assertNotSame(next, it) }
    }

    @Test fun aHealthyStreamStaysOnTheCallingThreadWithoutTakingTheDiskSlot() {
        val media = Media()
        val checks = AtomicLong()
        DiskReadAhead.open(media, size, directory(), DiskReadAheadPolicy({ 1000L })) {
            checks.incrementAndGet()
            true
        }.use { input ->
            val other = Media()
            DiskReadAhead.open(other, size, directory(), pressured()) { true }.use {
                assertTrue(other.full.await(5, TimeUnit.SECONDS))
            }
            assertEquals(0, media.position.get())
            verify(input)
            assertEquals(1L, checks.get())
        }
        assertTrue(media.closed.await(2, TimeUnit.SECONDS))
    }

    @Test(timeout = 10000) fun networkDelayActivatesAfterDirectBytesWithoutSkippingData() {
        val clock = AtomicLong(1000)
        val media = object : Media() {
            override fun read(b: ByteArray, off: Int, len: Int): Int {
                if (position.get() == 1L) clock.addAndGet(2000)
                return super.read(b, off, len)
            }
        }
        val activated = CountDownLatch(1)
        val policy = DiskReadAheadPolicy(clock::get)
        DiskReadAhead.open(media, size, directory(), policy) {
            if (media.position.get() > 4 * mib) activated.countDown()
            true
        }.use { input ->
            assertEquals(0, input.read())
            assertEquals(1, input.read())
            assertTrue(activated.await(3, TimeUnit.SECONDS))
            clock.addAndGet(61000)
            verify(input, 2)
        }
    }

    @Test fun onlyRecentSlowReadsOrNewStallsTriggerFilling() {
        var time = 2000L
        var stall = 1500L
        val policy = DiskReadAheadPolicy({ time }) { stall }
        assertFalse(policy.shouldFill())
        policy.networkRead(4000)
        assertFalse(policy.shouldFill())
        time += 16000
        policy.networkRead(800)
        assertFalse(policy.shouldFill())
        time += 1000
        policy.networkRead(500)
        assertTrue(policy.shouldFill())
        time += 60000
        assertFalse(policy.shouldFill())
        time += 500
        stall = time
        assertTrue(policy.shouldFill())
        time += 60000
        assertFalse(policy.shouldFill())
    }

    @Test fun bufferedRangeDelayWarnsOnceWithoutDoubleCountingShortReads() {
        var time = 1000L
        val policy = DiskReadAheadPolicy({ time })
        policy.networkRead(5)
        policy.recoveredRange(800)
        policy.networkRead(800)
        assertFalse(policy.shouldFill())
        policy.recoveredRange(2000)
        assertTrue(policy.shouldFill())
        time += 61000
        policy.recoveredRange(2000)
        assertFalse(policy.shouldFill())
    }

    @Test fun substantialDepletionExtendsProtectionOnlyDuringActiveReadAhead() {
        var time = 1000L
        val policy = DiskReadAheadPolicy({ time })
        policy.networkRead(0)
        policy.networkRead(2_000)
        time += 30000
        policy.drained(24 * mib, 20 * mib)
        policy.drained(21 * mib, 15 * mib)
        time += 30000
        assertTrue(policy.shouldFill())
        time += 30000
        policy.drained(15 * mib, 0)
        assertFalse(policy.shouldFill())
    }

    @Test fun singleSlowOperationOrSustainedSlowStorageStopsSpeculationForTheStream() {
        val policy = pressured()
        assertTrue(policy.shouldFill())
        assertFalse(policy.allowRangeReserve)
        repeat(8) { policy.diskIo(65536, 1_000_000L) }
        assertTrue(policy.shouldFill())
        repeat(8) { policy.diskIo(65536, 5_000_000L) }
        assertTrue(policy.slowStorage)
        assertTrue(policy.activated)
        assertTrue(policy.allowRangeReserve)
        policy.networkRead(10_000)
        assertFalse(policy.shouldFill())
        val blocked = pressured()
        blocked.diskIo(1024, 100_000_000L)
        assertFalse(blocked.shouldFill())
    }

    @Test(timeout = 10000) fun slowDiskDrainsInOrderThenReturnsTransportToConsumer() {
        val policy = pressured()
        val consumer = Thread.currentThread()
        val observed = CountDownLatch(1)
        val media = object : Media() {
            override fun read(b: ByteArray, off: Int, len: Int): Int {
                if (position.get() == mib) {
                    policy.diskIo(65536, 100_000_000L)
                    observed.countDown()
                }
                if (position.get() >= 2 * mib) assertSame(consumer, Thread.currentThread())
                return super.read(b, off, len)
            }
        }
        DiskReadAhead.open(media, size, directory(), policy) { true }.use { input ->
            assertTrue(observed.await(3, TimeUnit.SECONDS))
            verify(input)
            assertTrue(policy.slowStorage)
            assertTrue(policy.allowRangeReserve)
            assertFalse(policy.shouldFill())
            // The temporary file and its process-wide slot are already free before close.
            val next = Media()
            DiskReadAhead.open(next, size, directory(), pressured()) { true }.use { assertNotSame(next, it) }
        }
        assertTrue(media.closed.await(2, TimeUnit.SECONDS))
    }

    private fun DiskReadAheadPolicy.warnAfterFlow() {
        networkRead(5)
        recoveredRange(600)
    }

    @Test fun healthyPlaybackNeverSpendsCreditAndARecoveredDipCanStartEarly() {
        var now = 1000L
        val policy = DiskReadAheadPolicy({ now })
        val health = PlaybackHealthMonitor()
        fun observe(position: Long) {
            health.recordBufferLimit(now, 400, true, true, 0, PlaybackBufferBudget.MIN_BYTES, position)
            policy.offerProactive(health, 14 * mib)
        }
        policy.networkRead(700) // Initial server setup is not a degradation.
        policy.pendingRange(14 * mib, 2 * mib) // No full reserve yet.
        observe(1_000_000)
        policy.pendingRange(14 * mib, 7 * mib + 1)
        policy.pendingRange(12 * mib, 4 * mib) // Changed window size.
        policy.recoveredRange(499)
        now += 500
        observe(1_500_000)
        assertFalse(policy.shouldFill())
        policy.pendingRange(14 * mib, 7 * mib)
        assertFalse(policy.shouldFill()) // Still waiting for the queue to recover.
        now += 500
        observe(2_000_000)
        assertTrue(policy.shouldFill())
        assertFalse(policy.activated)
        assertEquals(64 * mib, policy.writeLimit(Int.MAX_VALUE).toLong())
    }

    @Test fun warningExpiresOnPauseOrStalenessAndDoesNotFollowASeek() {
        var now = 1000L
        val health = PlaybackHealthMonitor()
        fun sample(playing: Boolean = true) {
            health.recordBufferLimit(now, 400, true, playing, 0, PlaybackBufferBudget.MIN_BYTES, 90_000_000)
        }
        val policy = DiskReadAheadPolicy({ now })
        sample()
        policy.offerProactive(health, 14 * mib)
        assertFalse(policy.shouldFill())
        policy.warnAfterFlow()
        val reopened = DiskReadAheadPolicy({ now })
        reopened.offerProactive(health, 14 * mib)
        assertFalse(reopened.shouldFill())
        now++
        sample(false)
        now++
        sample()
        policy.offerProactive(health, 14 * mib)
        assertFalse(policy.shouldFill())
        policy.recoveredRange(600)
        repeat(3) {
            now += 4000
            sample()
        }
        policy.offerProactive(health, 14 * mib)
        assertFalse(policy.shouldFill())
        policy.recoveredRange(500)
        policy.offerProactive(health, 14 * mib)
        assertTrue(policy.shouldFill())
    }

    @Test fun proactiveBudgetCountsWritesAcrossDrainAndReopenUntilNewPlayback() {
        val monitor = PlaybackHealthMonitor()
        val policy = DiskReadAheadPolicy({ 1000L })
        monitor.recordBufferLimit(1000, 3000, true, true, 0, 24 * PlaybackBufferBudget.MIB, 16_000_000)
        policy.warnAfterFlow()
        // 8 MiB/s, with 24 MiB of samples and 24 MiB of ranges, leaves 16 MiB missing.
        policy.offerProactive(monitor, 24 * mib)
        assertTrue(policy.shouldFill())
        assertFalse(policy.activated)
        assertEquals(32 * mib, policy.writeLimit(Int.MAX_VALUE).toLong())
        policy.diskWrite((32 * mib - 1).toInt(), 1)
        policy.drained(32 * mib, 0)
        assertEquals(1, policy.writeLimit(65536))
        policy.diskWrite(1, 1)
        assertFalse(policy.shouldFill())
        val reopened = DiskReadAheadPolicy({ 1000L })
        reopened.warnAfterFlow()
        reopened.offerProactive(monitor, 24 * mib)
        assertFalse(reopened.shouldFill())
        policy.networkRead(5)
        policy.networkRead(2000)
        assertTrue(policy.shouldFill())
        assertTrue(policy.activated)
        assertEquals(65536, policy.writeLimit(65536))

        monitor.clear()
        monitor.recordBufferLimit(1000, 400, true, true, 0, PlaybackBufferBudget.MIN_BYTES, 19_000_000)
        reopened.offerProactive(monitor, 14 * mib)
        assertTrue(reopened.shouldFill())
        assertEquals(64 * mib, reopened.writeLimit(Int.MAX_VALUE).toLong())
        monitor.recordBufferLimit(1001, 400, true, false, 0)
        assertFalse(reopened.shouldFill())
    }

    @Test fun proactiveBurstNeedsRecentHighDemandAndInsufficientRamAfterStartup() {
        var now = 1000L
        val monitor = PlaybackHealthMonitor()
        val policy = DiskReadAheadPolicy({ now })
        fun sample(mb: Int, ms: Long, position: Long = 19_000_000) =
            monitor.recordBufferLimit(now, ms, true, true, 0, mb * PlaybackBufferBudget.MIB, position)
        fun checkOff() {
            policy.offerProactive(monitor, 24 * mib)
            assertFalse(policy.shouldFill())
        }
        sample(24, 2500, 0)
        policy.warnAfterFlow()
        checkOff()
        sample(24, 5000)
        checkOff()
        sample(4, 1300)
        checkOff()
        sample(48, 3000)
        checkOff()
        sample(24, 2500)
        now += PlaybackHealthMonitor.FRESH_MILLIS + 1
        checkOff()
        sample(24, 2500)
        policy.networkRead(500)
        policy.offerProactive(monitor, 24 * mib)
        assertTrue(policy.shouldFill())
        now += PlaybackHealthMonitor.FRESH_MILLIS + 1
        assertFalse(policy.shouldFill())
        monitor.clear()
        sample(24, 2500)
        assertFalse(policy.shouldFill())
    }

    @Test fun smallBufferCanSustainButCannotInitiatePressureBelowTheNormalThreshold() {
        val monitor = PlaybackHealthMonitor()
        var time = 1000L
        val policy = DiskReadAheadPolicy({ time })
        fun tick() {
            time += 100
            monitor.recordBufferLimit(time, 320, false, true, 0, 3 * PlaybackBufferBudget.MIB, time * 1000)
        }
        repeat(170) { tick() }
        policy.offerProactive(monitor, 14 * mib)
        assertFalse(policy.shouldFill())
        monitor.recordBufferLimit(time, 420, true, true, 0, PlaybackBufferBudget.MIN_BYTES, time * 1000)
        repeat(120) { tick() }
        policy.warnAfterFlow()
        policy.offerProactive(monitor, 14 * mib)
        assertTrue(policy.shouldFill())
        policy.diskWrite(65536, 100_000_000)
        assertFalse(policy.shouldFill())
        assertTrue(policy.slowStorage)
    }

    @Test(timeout = 15000) fun proactiveRingDrainsInOrderAndReturnsToDirectReads() {
        val health = PlaybackHealthMonitor()
        health.recordBufferLimit(1000, 3000, true, true, 0, 24 * PlaybackBufferBudget.MIB, 16_000_000)
        val policy = DiskReadAheadPolicy({ 1000L })
        val media = Media()
        DiskReadAhead.open(media, size, directory(), policy) { true }.use { stream ->
            policy.warnAfterFlow()
            policy.offerProactive(health, 32 * mib)
            assertEquals(0, stream.read())
            verify(stream, 1)
            assertFalse(policy.shouldFill())
            assertFalse(policy.activated)
            assertEquals(0, policy.writeLimit(1))
        }
    }

    @Test fun storageAndConsentAreRequired() {
        assertEquals(0, DiskReadAhead.capacityBytes(416 * mib - 1))
        assertEquals(16 * mib, DiskReadAhead.capacityBytes(416 * mib))
        assertEquals(256 * mib, DiskReadAhead.capacityBytes(Long.MAX_VALUE))
        val source = ByteArrayInputStream(byteArrayOf(12))
        assertSame(source, DiskReadAhead.open(source, size, directory(390 * mib)) { true })
        assertSame(source, DiskReadAhead.open(source, size, directory()) { false })
        assertSame(source, DiskReadAhead.open(source, -1, directory()) { true })
        assertSame(source, DiskReadAhead.open(source, size, files.newFile()) { true })
        assertEquals(12, source.read())
    }

    @Test fun excludesPrivateAndManifestResponses() {
        val url = "https://example.test/video.mp4"
        assertTrue(DiskReadAhead.allowResponse(url, emptyMap()))
        for (location in listOf(null, "$url?token=secret", "$url.m3u8", "$url.mpd", "http://localhost/file", "https://test@example.test/video")) {
            assertFalse(location, DiskReadAhead.allowResponse(location, emptyMap()))
        }
        assertFalse(DiskReadAhead.eligible(PlaybackTransportPlan.parse(url, null, mapOf("Cookie" to "test"))))
        assertFalse(DiskReadAhead.allowResponse(url, mapOf("cache-control" to listOf("max-age=1, no-store"))))
        assertFalse(DiskReadAhead.allowResponse(url, mapOf("Set-Cookie" to listOf("test"))))
    }
}
