package com.wuming.tv.core.design.update

import com.google.gson.JsonObject
import com.wuming.tv.core.base.Digests
import okhttp3.Call
import okhttp3.Request
import java.io.DataInputStream
import java.io.File
import java.io.RandomAccessFile
import java.util.concurrent.TimeUnit
import java.util.zip.GZIPInputStream

/** Optional optimization. The caller must verify the complete staged APK before installing it. */
data class ApkDelta(
    val baseSha256: String, val sha256: String, val size: Long, val targetSize: Long, val urls: List<String>,
) {
    companion object {
        private const val DOWNLOAD_END = 90
        private const val REBUILD_END = 99 // Only the host can verify the finished APK.

        fun parse(asset: JsonObject, repository: String, channel: String): ApkDelta? {
            val patch = asset.get("delta") ?: return null
            // Bad optional metadata must never disable a valid full APK.
            return runCatching {
                val row = patch.asJsonObject
                require(row["format"].asBigDecimal.intValueExact() == 1)
                val base = row["baseSha256"].asString
                val digest = row["sha256"].asString
                require(Digests.isSha256Hex(base) && Digests.isSha256Hex(digest))
                val target = EncryptedUpdateMetadata.size(asset, "size", EncryptedSdkUpdates.MAX_APK_BYTES)
                val size = EncryptedUpdateMetadata.size(row, "size", 16L * 1024 * 1024)
                require(size < target)
                ApkDelta(base, digest, size, target, UpdateManifest.validatedUrls(row, repository, channel, ".wmd"))
            }.getOrNull()
        }
    }

    /** Stage beside the final APK. The host verifies identity and commits only a still-active run. */
    fun prepare(base: File, directory: File, calls: Call.Factory, active: () -> Boolean,
                started: (Call) -> Unit, progress: (Int) -> Unit, verifyAndCommit: (File) -> Unit) {
        check(active())
        require(Digests.sha256Hex(base.inputStream()) == baseSha256) { "Base APK differs" }
        check(active())
        val patch = File.createTempFile("player-", ".wmd", directory)
        try {
            fetch(calls, urls.first(), patch, started, progress)
            val output = File.createTempFile("player-", ".apk", directory)
            try {
                reconstruct(base, patch, output, progress, active)
                check(active())
                verifyAndCommit(output)
            } finally { output.delete() }
        } finally { patch.delete() }
    }

    private fun fetch(calls: Call.Factory, url: String, patch: File, started: (Call) -> Unit, progress: (Int) -> Unit) {
        val call = calls.newCall(Request.Builder().url(url).build())
        call.timeout().timeout(45, TimeUnit.SECONDS)
        started(call)
        call.execute().use { response ->
            require(response.isSuccessful)
            val body = response.body
            require(body.contentLength() == -1L || body.contentLength() == size)
            val input = body.byteStream()
            patch.outputStream().use { output ->
                val buffer = ByteArray(65536)
                var total = 0L
                var previous = -1
                while (total < size) {
                    val n = input.read(buffer, 0, minOf(buffer.size.toLong(), size - total).toInt())
                    require(n > 0)
                    output.write(buffer, 0, n)
                    total += n
                    val percent = (total * DOWNLOAD_END / size).toInt()
                    if (percent != previous) progress(percent)
                    previous = percent
                }
                require(input.read() == -1)
            }
        }
    }

    internal fun reconstruct(base: File, patch: File, output: File, progress: (Int) -> Unit = {}, active: () -> Boolean) {
        require(patch.length() == size && Digests.sha256Hex(patch.inputStream()) == sha256)
        RandomAccessFile(base, "r").use { source ->
            patch.inputStream().buffered().use { stream ->
                DataInputStream(GZIPInputStream(stream).buffered()).use { input ->
                    require(input.readInt() == 0x574d4431) // WMD1
                    output.outputStream().buffered().use { destination ->
                        val buffer = ByteArray(65536)
                        var remaining = targetSize
                        var previous = DOWNLOAD_END
                        var records = 0
                        while (remaining > 0) {
                            require(++records <= 65536)
                            val offset = input.readInt()
                            var count = input.readInt()
                            require(count > 0 && count <= remaining)
                            if (offset != -1) {
                                require(offset >= 0 && offset.toLong() + count <= source.length())
                                source.seek(offset.toLong())
                            }
                            while (count > 0) {
                                check(active())
                                val n = minOf(count, buffer.size)
                                if (offset == -1) input.readFully(buffer, 0, n) else source.readFully(buffer, 0, n)
                                destination.write(buffer, 0, n)
                                count -= n
                                remaining -= n
                                val percent = DOWNLOAD_END +
                                    ((targetSize - remaining) * (REBUILD_END - DOWNLOAD_END) / targetSize).toInt()
                                if (percent != previous) progress(percent)
                                previous = percent
                            }
                        }
                        require(input.read() == -1)
                    }
                }
            }
        }
    }
}
