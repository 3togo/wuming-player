package com.wuming.tv.core.design.update

import okhttp3.Call
import okhttp3.Request
import java.io.File
import java.io.IOException
import java.io.InterruptedIOException
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean

/** One cancellable update attempt. UI, passwords and APK identity verification are host ports. */
class EncryptedUpdateTransfer(private val http: Call.Factory) : AutoCloseable {
    private val closed = AtomicBoolean()
    private val calls = ConcurrentHashMap.newKeySet<Call>()

    private fun checkActive() {
        if (closed.get() || Thread.currentThread().isInterrupted) throw InterruptedIOException("SDK update cancelled")
    }

    private fun <T> request(url: String, seconds: Long = 300, action: (okhttp3.Response) -> T): T {
        checkActive()
        val call = http.newCall(Request.Builder().url(url).build())
        call.timeout().timeout(seconds, java.util.concurrent.TimeUnit.SECONDS)
        calls.add(call)
        try {
            checkActive()
            return call.execute().use { response ->
                if (!response.isSuccessful) throw IOException("SDK update HTTP ${response.code}")
                action(response)
            }
        } finally { calls.remove(call) }
    }

    fun check(channel: String, abi: String, packageName: String, installedCode: Long,
              keyId: String): EncryptedSdkUpdate? {
        return readFeeds(EncryptedSdkUpdates.feeds(channel), {
            EncryptedSdkUpdates.select(it, channel, abi, packageName, installedCode, keyId)
        }, EncryptedSdkUpdates::newest)
    }

    fun checkCatalog(channel: String, installedCode: Long, keyId: String, maximumBytes: Long): EncryptedCatalogUpdate? =
        readFeeds(EncryptedCatalogUpdates.feeds(channel), {
            EncryptedCatalogUpdates.select(it, channel, installedCode, keyId, maximumBytes)
        }, EncryptedCatalogUpdates::newest)

    fun downloadCatalogZip(channel: String, maximumBytes: Long): Pair<Long, ByteArray> {
        val update = requireNotNull(readFeeds(EncryptedCatalogUpdates.feeds(channel), {
            EncryptedCatalogUpdates.archive(it, channel, maximumBytes)
        }, EncryptedCatalogUpdates::newest))
        require(update.archiveSize <= 1024 * 1024)
        var last: Exception? = null
        for (url in update.urls) {
            try {
                val bytes = request(url, 45) { response ->
                    val source = response.body.source()
                    require(!source.request(update.archiveSize + 1))
                    require(source.buffer.size == update.archiveSize)
                    source.readByteArray()
                }
                require(com.wuming.tv.core.base.Digests.sha256Hex(bytes) == update.archiveSha256)
                return update.code to bytes
            } catch (failure: Exception) { checkActive(); last = failure }
        }
        throw IOException("Catalog ZIP download failed", last)
    }

    private fun <T> readFeeds(feeds: List<String>, select: (String) -> T?, newest: (List<T>) -> T?): T? {
        val updates = mutableListOf<T>()
        var valid = 0
        for (url in feeds) {
            checkActive()
            try {
                val selected = request(url, 8) { response ->
                    val source = response.body.source()
                    source.request(1024 * 1024 + 1L)
                    require(source.buffer.size <= 1024 * 1024) { "Update metadata is too large" }
                    select(response.body.string())
                }
                valid++
                if (selected != null) updates.add(selected)
            } catch (_: Exception) { checkActive() }
        }
        if (valid == 0) throw IOException("Update feeds are unavailable")
        return newest(updates)
    }

    fun prepare(update: EncryptedSdkUpdate, directory: File, password: CharArray,
                verify: (File, UpdateArtifact) -> Unit, progress: (Int) -> Unit): File {
        return preparePayload(update, directory, password, { verify(it, update.apk) }, progress)
    }

    fun prepareCatalog(update: EncryptedCatalogUpdate, directory: File, password: CharArray,
                       verify: (File) -> Unit): File = preparePayload(update, directory, password, verify, {})

    private fun preparePayload(update: EncryptedPayload, directory: File, password: CharArray,
                               verify: (File) -> Unit, progress: (Int) -> Unit): File {
        checkActive()
        require(directory.isDirectory || directory.mkdirs()) { "SDK update directory is unavailable" }
        val target = File(directory, update.cacheName)
        if (target.isFile) {
            try { EncryptedUpdateArchive.verifyPayload(target, update); verify(target); return target }
            catch (_: Exception) { checkActive() }
        }
        var last: Exception? = null
        for (url in update.urls) {
            checkActive()
            val archive = File.createTempFile("sdk-download-", ".zip", directory)
            val apk = File.createTempFile("sdk-verified-", ".part", directory)
            try {
                request(url, if (update is EncryptedCatalogUpdate) 45 else 300) { response ->
                    val declared = response.body.contentLength()
                    require(declared == -1L || declared == update.archiveSize) { "SDK archive size mismatch" }
                    response.body.byteStream().use { input ->
                        archive.outputStream().use { output ->
                            val buffer = ByteArray(64 * 1024)
                            var total = 0L
                            while (true) {
                                checkActive()
                                val count = input.read(buffer)
                                if (count < 0) break
                                total += count
                                require(total <= update.archiveSize) { "SDK archive exceeds its declared size" }
                                output.write(buffer, 0, count)
                                progress((total * 100 / update.archiveSize).toInt())
                            }
                            require(total == update.archiveSize) { "SDK archive size mismatch" }
                        }
                    }
                }
                EncryptedUpdateArchive.extract(archive, apk, update, password)
                checkActive()
                verify(apk)
                checkActive()
                Files.move(apk.toPath(), target.toPath(), StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE)
                return target
            } catch (failure: Exception) { checkActive(); last = failure }
            finally { archive.delete(); apk.delete() }
        }
        throw IOException("SDK update could not be downloaded or verified", last)
    }

    override fun close() {
        closed.set(true)
        calls.forEach { it.cancel() }
    }
}
