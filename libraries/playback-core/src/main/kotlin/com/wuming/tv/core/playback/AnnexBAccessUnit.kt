package com.wuming.tv.core.playback

import java.io.ByteArrayOutputStream

/** Expand Annex-B prefixes for muxers that require four bytes; preserve every NAL payload. */
object AnnexBAccessUnit {
    @JvmStatic fun fourByteStartCodes(bytes: ByteArray): ByteArray {
        require(bytes.isNotEmpty())
        fun prefix(at: Int): Int = when {
            at + 4 <= bytes.size && bytes[at] == 0.toByte() && bytes[at + 1] == 0.toByte() && bytes[at + 2] == 0.toByte() && bytes[at + 3] == 1.toByte() -> 4
            at + 3 <= bytes.size && bytes[at] == 0.toByte() && bytes[at + 1] == 0.toByte() && bytes[at + 2] == 1.toByte() -> 3
            else -> 0
        }
        require(prefix(0) != 0) { "Access unit is not Annex-B" }
        val output = ByteArrayOutputStream(bytes.size)
        var at = 0
        while (at < bytes.size) {
            val start = at + prefix(at)
            require(start > at && start < bytes.size) { "Empty NAL unit" }
            at = start
            while (at < bytes.size && prefix(at) == 0) at++
            require(at > start) { "Empty NAL unit" }
            output.write(byteArrayOf(0, 0, 0, 1))
            output.write(bytes, start, at - start)
        }
        return output.toByteArray()
    }
}
