package com.wuming.tv.core.design.update

import com.wuming.tv.core.base.Digests
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.DataOutputStream
import java.util.zip.GZIPOutputStream

class ApkDeltaTest {
    @get:Rule val folder = TemporaryFolder()

    @Test fun reconstructsExactBytesAndRejectsInvalidRangesAndCancellation() {
        val base = folder.newFile().apply { writeText("abcdef") }
        val patch = folder.newFile()
        val result = folder.newFile()
        fun make(offset: Int = 2, length: Int = 3): ApkDelta {
            DataOutputStream(GZIPOutputStream(patch.outputStream())).use {
                it.writeBytes("WMD1")
                it.writeInt(offset)
                it.writeInt(length)
                it.writeInt(-1)
                it.writeInt(2)
                it.writeBytes("XY")
            }
            return ApkDelta(Digests.sha256Hex(base.inputStream()), Digests.sha256Hex(patch.inputStream()),
                patch.length(), 5, emptyList())
        }
        val valid = make()
        val progress = mutableListOf<Int>()
        valid.reconstruct(base, patch, result, { progress.add(it) }) { true }
        assertEquals(listOf(95, 99), progress)
        assertEquals("cdeXY", result.readText())
        assertThrows(IllegalStateException::class.java) { valid.reconstruct(base, patch, result) { false } }
        for (delta in listOf(valid.copy(targetSize = 4), valid.copy(sha256 = "bad"), valid.copy(size = 1))) {
            assertThrows(IllegalArgumentException::class.java) { delta.reconstruct(base, patch, result) { true } }
        }
        for ((offset, length) in listOf(-2 to 3, 4 to 3, 0 to 0, 0 to Int.MAX_VALUE)) {
            assertThrows(IllegalArgumentException::class.java) { make(offset, length).reconstruct(base, patch, result) { true } }
        }
    }
}
