package com.wuming.android.tv.server.process

import androidx.media3.common.DataReader
import androidx.media3.common.Format
import androidx.media3.common.util.ParsableByteArray
import androidx.media3.extractor.*
import androidx.media3.extractor.mp4.Mp4Extractor
import org.junit.Assert.*
import java.io.EOFException
import java.io.File
import java.io.RandomAccessFile

/** Independent MP4 parser verifies output; the device's vendor extractor drops its final TS frame. */
object CastRemuxFixtureInspector {
    @JvmStatic fun inspect(source: File): Map<String, Int> {
        val counts = linkedMapOf<String, Int>()
        val timelines = mutableListOf<() -> Unit>()
        val firstTimestamps = linkedMapOf<String, Long>()
        val extractor = Mp4Extractor()
        extractor.init(object : ExtractorOutput {
            override fun endTracks() {}
            override fun seekMap(map: SeekMap) {}
            override fun track(id: Int, type: Int): TrackOutput = object : TrackOutput {
                private var mime = ""
                private var first = -1L
                private var last = -1L
                private val header = mutableListOf<Int>()
                override fun format(format: Format) {
                    mime = format.sampleMimeType!!
                    if (mime == "video/avc") {
                        assertEquals(160, format.width); assertEquals(96, format.height)
                        assertEquals("MP4 must retain SPS and PPS", 2, format.initializationData.size)
                        fun hex(value: String) = value.chunked(2).map { it.toInt(16).toByte() }.toByteArray()
                        assertArrayEquals(hex("000000016742c00ada0a36c044000003000400000300503c489a80"), format.initializationData[0])
                        assertArrayEquals(hex("0000000168ce0fc8"), format.initializationData[1])
                    }
                    else { assertEquals("audio/mp4a-latm", mime); assertEquals(48000, format.sampleRate); assertEquals(1, format.channelCount) }
                    counts[mime] = 0
                    timelines += { assertTrue("Collapsed $mime timeline", last - first > 2_800_000 && last - first < 3_200_000) }
                }
                override fun sampleData(input: DataReader, length: Int, allowEnd: Boolean, part: Int): Int {
                    val bytes = ByteArray(minOf(length, 16384))
                    val n = input.read(bytes, 0, bytes.size)
                    if (n == -1) { if (allowEnd) return -1 else throw EOFException() }
                    for (i in 0 until minOf(n, 2 - header.size)) header += bytes[i].toInt() and 255
                    return n
                }
                override fun sampleData(input: ParsableByteArray, length: Int, part: Int) {
                    repeat(length) { val byte = input.readUnsignedByte(); if (header.size < 2) header += byte }
                }
                override fun sampleMetadata(timeUs: Long, flags: Int, size: Int, offset: Int, crypto: TrackOutput.CryptoData?) {
                    assertEquals(0, offset)
                    assertNull(crypto)
                    assertTrue("Non-increasing $mime timestamp", timeUs > last)
                    if (first < 0) { first = timeUs; firstTimestamps[mime] = timeUs }
                    last = timeUs
                    if (mime == "audio/mp4a-latm" && header.size >= 2) assertFalse("ADTS remains inside MP4", header[0] == 255 && header[1] and 0xf6 == 0xf0)
                    header.clear()
                    counts[mime] = counts.getValue(mime) + 1
                    assertTrue(timeUs - first < 3_200_000)
                }
            }
        })
        try {
            RandomAccessFile(source, "r").use { file ->
                var input = DefaultExtractorInput(DataReader { bytes, offset, length -> file.read(bytes, offset, length) }, 0, file.length())
                val seek = PositionHolder()
                while (true) {
                    when (extractor.read(input, seek)) {
                        Extractor.RESULT_END_OF_INPUT -> break
                        Extractor.RESULT_SEEK -> {
                            file.seek(seek.position)
                            input = DefaultExtractorInput(DataReader { bytes, offset, length -> file.read(bytes, offset, length) }, seek.position, file.length())
                        }
                    }
                }
            }
        } finally { extractor.release() }
        timelines.forEach { it() }
        assertTrue("Preserve the source's 21.333ms audio/video offset: $firstTimestamps",
            kotlin.math.abs(firstTimestamps.getValue("video/avc") - firstTimestamps.getValue("audio/mp4a-latm") - 21333L) <= 1000)
        assertEquals(setOf("video/avc", "audio/mp4a-latm"), counts.keys)
        return counts
    }
}
