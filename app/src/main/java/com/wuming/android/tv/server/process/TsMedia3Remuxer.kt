package com.wuming.android.tv.server.process

import androidx.media3.common.C
import androidx.media3.common.DataReader
import androidx.media3.common.Format
import androidx.media3.common.util.ParsableByteArray
import androidx.media3.common.util.TimestampAdjuster
import androidx.media3.extractor.*
import androidx.media3.extractor.ts.DefaultTsPayloadReaderFactory
import androidx.media3.extractor.ts.TsExtractor
import androidx.media3.muxer.BufferInfo
import androidx.media3.muxer.FileOutputStreamSeekableMuxerOutput
import androidx.media3.muxer.Mp4Muxer
import com.wuming.android.tv.utils.AppLog
import com.wuming.tv.core.playback.RemuxTimestampSequence
import java.io.ByteArrayOutputStream
import java.io.EOFException
import java.io.File
import java.io.FileOutputStream
import java.io.RandomAccessFile
import java.nio.ByteBuffer

/** Media3 owns demuxing and MP4 writing to avoid vendor parser and timestamp quirks. */
internal object TsMedia3Remuxer {
    private const val SAMPLE_LIMIT = 2 * 1024 * 1024
    private const val TAG = "CastMediaRelay"

    @JvmStatic fun remux(source: File, target: File, inputLimit: Long, outputLimit: Long): Boolean {
        return try {
            require(source.length() in 1..inputLimit)
            val tracks = linkedMapOf<Int, Track>()
            val output = object : ExtractorOutput {
                override fun track(id: Int, type: Int): TrackOutput = tracks.getOrPut(id) { Track(type) }
                override fun endTracks() {}
                override fun seekMap(map: SeekMap) {}
            }
            // First pass discovers codec configuration without retaining programme bytes.
            extract(source, output)
            val selected = listOfNotNull(
                tracks.values.firstOrNull { it.type == C.TRACK_TYPE_VIDEO && it.format != null },
                tracks.values.firstOrNull { it.type == C.TRACK_TYPE_AUDIO && it.format != null },
            )
            require(selected.any { it.type == C.TRACK_TYPE_VIDEO }) { "TS has no video track" }
            FileOutputStream(target).use { stream ->
                Mp4Muxer.Builder(FileOutputStreamSeekableMuxerOutput(stream))
                    .setSampleBatchingEnabled(false).build().use { writer ->
                        selected.forEach { track ->
                            track.index = writer.addTrack(track.format!!)
                            track.writer = writer
                        }
                        // A fresh demuxer retains the first and last access units, including EOF flushing.
                        extract(source, output) { check(target.length() <= outputLimit) { "Remux output exceeds budget" } }
                        require(selected.all { it.samples > 0 }) { "Remux lost a selected track" }
                    }
            }
            AppLog.i(TAG, "Media3 remux samples=" + selected.map { it.samples } + " bytes=" + target.length())
            !Thread.currentThread().isInterrupted && target.length() in 1..outputLimit
        } catch (failure: Exception) {
            AppLog.e(TAG, "TS remux failed; retaining progressive TS fallback", failure)
            false
        }
    }

    @JvmStatic fun muxerFlags(flags: Int, encrypted: Boolean): Int {
        require(!encrypted && flags and C.BUFFER_FLAG_ENCRYPTED == 0) { "Encrypted TS is unsupported" }
        return if (flags and C.BUFFER_FLAG_KEY_FRAME != 0) C.BUFFER_FLAG_KEY_FRAME else 0
    }

    @JvmStatic fun newTimestampAdjuster(): TimestampAdjuster = TimestampAdjuster(TimestampAdjuster.MODE_NO_OFFSET)

    private fun extract(source: File, output: ExtractorOutput, budget: () -> Unit = {}) {
        // Keep the shared source clock: independently zeroing a negative leading audio
        // timestamp would erase its offset relative to video when enforcing monotonicity.
        val extractor = TsExtractor(TsExtractor.MODE_SINGLE_PMT, newTimestampAdjuster(), DefaultTsPayloadReaderFactory())
        try {
            extractor.init(output)
            RandomAccessFile(source, "r").use { file ->
                var input = DefaultExtractorInput(DataReader { bytes, offset, length -> file.read(bytes, offset, length) }, 0, file.length())
                val seek = PositionHolder()
                while (true) {
                    check(!Thread.currentThread().isInterrupted) { "Remux cancelled" }
                    budget()
                    when (extractor.read(input, seek)) {
                        Extractor.RESULT_END_OF_INPUT -> return
                        Extractor.RESULT_SEEK -> {
                            require(seek.position in 0..file.length())
                            file.seek(seek.position)
                            input = DefaultExtractorInput(DataReader { bytes, offset, length -> file.read(bytes, offset, length) }, seek.position, file.length())
                        }
                    }
                }
            }
        } finally { extractor.release() }
    }

    private class Track(val type: Int) : TrackOutput {
        var format: Format? = null
        var writer: Mp4Muxer? = null
        var index = -1
        var samples = 0
        private val discard = DiscardingTrackOutput()
        private val pending = ByteArrayOutputStream()
        private val timeline = RemuxTimestampSequence()
        override fun format(value: Format) {
            val before = format
            if (before != null) {
                require(before.sampleMimeType == value.sampleMimeType && before.width == value.width && before.height == value.height &&
                    before.sampleRate == value.sampleRate && before.channelCount == value.channelCount &&
                    before.initializationData.size == value.initializationData.size &&
                    before.initializationData.zip(value.initializationData).all { (a, b) -> a.contentEquals(b) }) { "TS codec configuration changed" }
            }
            format = value
        }
        override fun sampleData(input: DataReader, length: Int, allowEnd: Boolean, part: Int): Int {
            if (writer == null) return discard.sampleData(input, length, allowEnd, part)
            require(part == TrackOutput.SAMPLE_DATA_PART_MAIN)
            val bytes = ByteArray(minOf(length, 16 * 1024))
            val count = input.read(bytes, 0, bytes.size)
            if (count == -1) { if (allowEnd) return -1 else throw EOFException() }
            append(bytes, count)
            return count
        }
        override fun sampleData(input: ParsableByteArray, length: Int, part: Int) {
            if (writer == null) { discard.sampleData(input, length, part); return }
            require(part == TrackOutput.SAMPLE_DATA_PART_MAIN && length <= SAMPLE_LIMIT)
            val bytes = ByteArray(length)
            input.readBytes(bytes, 0, length)
            append(bytes, length)
        }
        private fun append(bytes: ByteArray, count: Int) {
            require(pending.size().toLong() + count <= SAMPLE_LIMIT * 2L) { "TS access unit exceeds budget" }
            pending.write(bytes, 0, count)
        }
        override fun sampleMetadata(timeUs: Long, flags: Int, size: Int, offset: Int, crypto: TrackOutput.CryptoData?) {
            val output = writer ?: return
            val bytes = pending.toByteArray()
            val start = bytes.size - offset - size
            require(size in 1..SAMPLE_LIMIT && offset >= 0 && start >= 0)
            val sample = bytes.copyOfRange(start, start + size)
            require(sample.size <= SAMPLE_LIMIT)
            val info = BufferInfo(timeline.next(timeUs), sample.size, muxerFlags(flags, crypto != null))
            output.writeSampleData(index, ByteBuffer.wrap(sample), info)
            samples++
            pending.reset()
            pending.write(bytes, bytes.size - offset, offset)
        }
    }
}
