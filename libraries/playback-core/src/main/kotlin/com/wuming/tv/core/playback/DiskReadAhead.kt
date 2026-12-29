package com.wuming.tv.core.playback

import java.io.EOFException
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.io.InterruptedIOException
import java.io.RandomAccessFile
import java.util.concurrent.atomic.AtomicBoolean

/** One sequential producer per process. No second request, named media file or persistent index. */
class DiskReadAhead private constructor(
    private val source: InputStream,
    private val directory: File,
    private var remaining: Long,
    private val policy: DiskReadAheadPolicy,
    private val permitted: () -> Boolean,
) : InputStream() {
    @Suppress("PLATFORM_CLASS_MAPPED_TO_KOTLIN") // wait/notify guard one producer and one reader.
    private val lock = Object()
    private var worker: Thread? = null
    private lateinit var disk: RandomAccessFile
    private var capacity = 0L
    private var disabled = false
    private var readAt = 0L
    private var written = 0L
    @Volatile private var closed = false
    private var finished = false
    private var handedBack = false
    private var failure: IOException? = null
    // Serve a waiting reader directly. Only surplus data needs a disk round trip.
    private lateinit var head: ByteArray
    private var offset = 0
    private var end = 0
    private var waiting = false

    private fun produce() {
        val block = ByteArray(BLOCK)
        var untilCheck = 0L
        var retire = false
        try {
            while (remaining > 0) {
                val limit = synchronized(lock) {
                    while (!closed && written - readAt == capacity) lock.wait()
                    if (closed) return
                    if (disabled || !policy.shouldFill()) {
                        retire = true
                        return
                    }
                    val available = minOf(remaining, BLOCK.toLong(), capacity - (written - readAt), capacity - written % capacity)
                    policy.writeLimit(available.toInt())
                }
                if (untilCheck <= 0) {
                    disabled = try { directory.usableSpace <= RESERVE || !permitted() } catch (_: RuntimeException) { true }
                    if (disabled) {
                        retire = true
                        return
                    }
                    untilCheck = CHECK_INTERVAL
                }
                val started = policy.now()
                val n = readSource(block, 0, limit)
                val delay = policy.now() - started
                untilCheck -= n
                synchronized(lock) {
                    if (closed) return
                    policy.networkRead(delay)
                    if (policy.shouldFill() && (written != readAt || offset != end || !waiting)) {
                        try {
                            val before = System.nanoTime()
                            disk.seek(written % capacity)
                            disk.write(block, 0, n)
                            written += n
                            policy.diskWrite(n, System.nanoTime() - before)
                            lock.notifyAll()
                            return@synchronized
                        } catch (_: IOException) {
                            disabled = true
                        }
                    }
                    // Pressure may have cleared or a disk write failed during this read.
                    // Preserve the in-flight block behind all previously queued data.
                    while (!closed && (written != readAt || offset != end)) lock.wait()
                    if (closed) return
                    block.copyInto(head, endIndex = n)
                    offset = 0
                    end = n
                    lock.notifyAll()
                }
            }
        } catch (error: Exception) {
            synchronized(lock) {
                if (!closed) failure = error as? IOException ?: IOException("Media read failed", error)
            }
        } finally {
            val closeSource = synchronized(lock) {
                finished = true
                handedBack = retire && !closed
                lock.notifyAll()
                !handedBack
            }
            if (closeSource) try { source.close() } catch (_: IOException) { }
        }
    }

    override fun read(): Int {
        val byte = ByteArray(1)
        return if (read(byte, 0, 1) < 0) -1 else byte[0].toInt() and 255
    }

    override fun read(buffer: ByteArray, off: Int, len: Int): Int {
        if (len == 0) return 0
        if (closed) throw InterruptedIOException("Read-ahead closed")
        if (worker != null) {
            val queued = readQueued(buffer, off, len)
            if (queued != 0) return queued
        }
        if (remaining == 0L) return -1

        // Read directly until the policy grants a bounded burst or observes a disruption.
        val before = policy.now()
        val n = readSource(buffer, off, minOf(remaining, len.toLong()).toInt())
        if (!disabled && remaining >= CHECK_INTERVAL) {
            policy.networkRead(policy.now() - before)
            if (policy.shouldFill()) startWorker()
        }
        return n
    }

    // Only one thread owns source and remaining. A retiring producer hands both back under lock.
    private fun readSource(buffer: ByteArray, off: Int, len: Int): Int {
        val n = source.read(buffer, off, len)
        if (n < 0) throw EOFException("Incomplete media response")
        if (n == 0) throw IOException("Empty media read")
        remaining -= n
        return n
    }

    private fun readQueued(buffer: ByteArray, off: Int, len: Int): Int = synchronized(lock) {
        try {
            while (!closed && end == offset && written == readAt && !finished) {
                waiting = true
                lock.notifyAll()
                lock.wait()
            }
            if (closed) throw InterruptedIOException("Read-ahead closed")
            if (end > offset) {
                val n = minOf(len, end - offset)
                head.copyInto(buffer, off, offset, offset + n)
                offset += n
                return n
            }
            if (written == readAt) {
                failure?.let { throw it }
                if (!handedBack) return -1
                releaseDisk()
                return 0
            }
            val n = minOf(len.toLong(), written - readAt, capacity - readAt % capacity).toInt()
            try {
                val before = System.nanoTime()
                disk.seek(readAt % capacity)
                disk.readFully(buffer, off, n)
                policy.diskIo(n, System.nanoTime() - before)
            } catch (error: IOException) {
                throw StorageFailure(error)
            }
            policy.drained(written - readAt, written - readAt - n)
            readAt += n
            n
        } catch (error: InterruptedException) {
            Thread.currentThread().interrupt()
            throw InterruptedIOException("Read-ahead interrupted")
        } finally {
            waiting = false
            lock.notifyAll()
        }
    }

    override fun close() {
        synchronized(lock) {
            if (closed) return
            closed = true
            lock.notifyAll()
            if (worker != null) {
                if (!finished) worker?.interrupt()
                releaseDisk()
                if (!handedBack) return
            }
        }
        source.close()
    }

    private fun releaseDisk() {
        worker = null
        try { disk.close() } catch (_: IOException) { } finally { active.set(false) }
    }

    private fun startWorker(): Unit = synchronized(lock) {
        if (closed) return
        disabled = true
        if (!active.compareAndSet(false, true)) return
        try {
            capacity = capacityBytes(directory.usableSpace)
            if (capacity == 0L || !permitted()) return
            val file = File.createTempFile("playback-", ".tmp", directory)
            try {
                disk = RandomAccessFile(file, "rw")
            } finally {
                // Unlink before the first write so process death also releases the storage.
                if (!file.delete()) throw IOException("Cannot unlink temporary playback file")
            }
            disabled = false
            finished = false
            handedBack = false
            readAt = 0
            written = 0
            head = ByteArray(BLOCK)
            worker = Thread(::produce, "playback-read-ahead").apply {
                isDaemon = true
                start()
            }
        } catch (_: IOException) {
            // Continue reading the already open source directly.
        } catch (_: RuntimeException) {
            // A permission or filesystem failure must not interrupt playback.
        } finally {
            if (worker == null) {
                disabled = true
                active.set(false)
                if (::disk.isInitialized) try { disk.close() } catch (_: IOException) { }
            }
        }
    }

    class StorageFailure(cause: IOException) : IOException("Temporary playback file unavailable", cause)

    companion object {
        private const val BLOCK = 64 * 1024
        private const val MIB = 1024L * 1024
        private const val CHECK_INTERVAL = 4 * MIB
        private const val MAX_BYTES = 256 * MIB
        const val RESERVE = 384 * MIB
        private val active = AtomicBoolean()

        fun capacityBytes(usable: Long): Long =
            if (usable < RESERVE + 32 * MIB) 0L else minOf(MAX_BYTES, (usable - RESERVE) / 2)

        @JvmStatic fun eligible(plan: PlaybackTransportPlan): Boolean =
            plan.kind == PlaybackTransportPlan.Kind.PROGRESSIVE &&
                plan.cachePolicy == PlaybackTransportPlan.CachePolicy.WRITE_THROUGH &&
                !plan.explicitCookie && !plan.refreshable() && !plan.credentials

        @JvmStatic fun allowResponse(location: String?, headers: Map<String, List<String>>): Boolean {
            if (location == null || !eligible(PlaybackTransportPlan.parse(location, null, null))) return false
            if (java.net.URI.create(location).rawUserInfo != null) return false
            return headers.none { (key, values) ->
                key.equals("Set-Cookie", true) || key.equals("Cache-Control", true) &&
                    values.any { it.contains("no-store", true) || it.contains("private", true) }
            }
        }

        /** Returns the original stream on ineligibility or setup failure. Ownership follows the result. */
        @JvmOverloads
        fun open(source: InputStream, length: Long, directory: File,
                 policy: DiskReadAheadPolicy = DiskReadAheadPolicy(), permitted: () -> Boolean): InputStream {
            if (length < CHECK_INTERVAL || active.get()) return source
            try {
                if (!directory.isDirectory || capacityBytes(directory.usableSpace) == 0L || !permitted()) return source
            } catch (_: RuntimeException) {
                return source
            }
            return DiskReadAhead(source, directory, length, policy, permitted).also {
                if (policy.shouldFill()) it.startWorker()
            }
        }
    }
}
