package com.wuming.tv.core.playback

import org.junit.Assert.*
import org.junit.Test

class AnnexBAccessUnitTest {
    @Test fun expandsMixedPrefixesWithoutDroppingPayloadOrEmulationPreventionBytes() {
        val source = byteArrayOf(0,0,1,0x67,0,0,3,1,0x80.toByte(),0,0,0,1,0x68,0xce.toByte(),0x0f,0xc8.toByte())
        val expected = byteArrayOf(0,0,0,1,0x67,0,0,3,1,0x80.toByte(),0,0,0,1,0x68,0xce.toByte(),0x0f,0xc8.toByte())
        assertArrayEquals(expected, AnnexBAccessUnit.fourByteStartCodes(source))
        assertArrayEquals(expected, AnnexBAccessUnit.fourByteStartCodes(expected))
    }
    @Test fun rejectsMissingPrefixesEmptyUnitsAndTruncation() {
        for (bytes in listOf(byteArrayOf(),byteArrayOf(0,0,1),byteArrayOf(1,2,3),byteArrayOf(0,0,1,0,0,1,0x67))) {
            assertThrows(IllegalArgumentException::class.java) { AnnexBAccessUnit.fourByteStartCodes(bytes) }
        }
    }
}
