package com.wuming.tv.core.design.update

import com.wuming.tv.core.base.Digests
import net.lingala.zip4j.ZipFile
import net.lingala.zip4j.model.enums.EncryptionMethod
import java.io.File
import java.io.IOException
import java.io.InterruptedIOException

/** Reads one bounded APK stream; archive paths are never used as filesystem destinations. */
object EncryptedUpdateArchive {
    fun extract(archive: File, destination: File, update: EncryptedPayload, password: CharArray) {
        require(password.isNotEmpty()) { "SDK update password is not configured" }
        require(archive.length() == update.archiveSize && archive.length() <= EncryptedSdkUpdates.MAX_ARCHIVE_BYTES) {
            "SDK archive size mismatch"
        }
        require(archive.inputStream().use { Digests.sha256Hex(it) } == update.archiveSha256) { "SDK archive checksum mismatch" }
        require(update.payloadSize in 1..EncryptedSdkUpdates.MAX_APK_BYTES)
        try {
            ZipFile(archive, password).use { zip ->
                val entries = zip.fileHeaders
                require(entries.size == 1) { "SDK archive must contain exactly one APK" }
                val entry = entries.single()
                require(entry.fileName == update.entryName && !entry.isDirectory &&
                    entry.isEncrypted && entry.encryptionMethod == EncryptionMethod.AES &&
                    entry.uncompressedSize == update.payloadSize) { "Unexpected SDK archive contents" }
                zip.getInputStream(entry).use { input ->
                    destination.outputStream().use { output ->
                        val buffer = ByteArray(64 * 1024)
                        var count = 0L
                        while (true) {
                            if (Thread.currentThread().isInterrupted) throw InterruptedIOException("SDK extraction cancelled")
                            val read = input.read(buffer)
                            if (read < 0) break
                            count += read
                            if (count > update.payloadSize) throw IOException("SDK APK exceeds its declared size")
                            output.write(buffer, 0, read)
                        }
                        require(count == update.payloadSize) { "SDK APK size mismatch" }
                    }
                }
            }
            verifyPayload(destination, update)
        } catch (failure: Exception) {
            destination.delete()
            throw failure
        }
    }
    internal fun verifyPayload(file: File, update: EncryptedPayload) {
        require(file.length() == update.payloadSize) { "SDK APK size mismatch" }
        require(file.inputStream().use { Digests.sha256Hex(it) } == update.payloadSha256) { "SDK APK checksum mismatch" }
    }
}
