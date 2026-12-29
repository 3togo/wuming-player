package com.wuming.tv.core.playback

import java.net.URI
import org.junit.Assert.*
import org.junit.Test

class HlsRepeatedIntroTest {
    private val base = "https://media.example/path/"
    private val boundary = "#EXT-X-DISCONTINUITY\n"
    private val header = "#EXTM3U\n#EXT-X-VERSION:3\n#EXT-X-TARGETDURATION:6\n#EXT-X-PLAYLIST-TYPE:VOD\n#EXT-X-MEDIA-SEQUENCE:0\n"
    private val key = "#EXT-X-KEY:METHOD=AES-128,URI=\"/key\",IV=0x" + "1".repeat(32) + "\n"
    private val ad = "#EXT-X-KEY:METHOD=NONE\n" + segments(0, 9, "1.76")
    private val first = key + segments(9, 38, "3.84")
    private val second = key + segments(47, 128, "1.24")
    private fun segments(start: Int, count: Int, end: String) =
        (start until start + count).joinToString("") { "#EXTINF:${if (it == start + count - 1) end else "3"},\ns$it.ts\n" }
    private fun input(clip: String = ad, repeat: String = clip, left: String = first, right: String = second) =
        header + listOf(clip, left, repeat, right).joinToString(boundary) + "#EXT-X-ENDLIST\n"
    private fun prepare(text: String) = HlsAdFilterEngine.purify(base, base, text, emptyList(),
        { error("Mixed playlists must not require media probes") }) { b, r -> URI(b).resolve(r).toString() }

    @Test fun removesBothCopiesAndPreservesProgrammeOrderAndKeyDeclarations() {
        val result = prepare(input().replace("\n", "\r\n"))
        assertEquals(18, result.repeated?.removedSegments)
        assertEquals(2, result.repeated?.removedBlocks)
        val expected = (header + first + boundary + second + "#EXT-X-ENDLIST")
            .replace("\"/key\"", "\"https://media.example/key\"").replace("\ns", "\n${base}s")
        assertEquals(expected, result.replacement)
        assertNull(prepare(result.content).replacement)
    }

    @Test fun ambiguousOrUnsupportedPlaylistsAreUntouched() {
        for (text in listOf(input(repeat = ad.replace("s0.ts", "other.ts")),
                input(repeat = ad.replace("1.76", "1.77")), input(clip = ad.replace("1.76", "7")),
                input(left = key + segments(9, 3, "3")), input(right = first),
                input(right = second.replace("/key", "/other")), input().replace(key, key.substringBefore(",IV") + "\n"),
                input().replace("#EXT-X-ENDLIST", ""), input().replace("VOD", "EVENT"),
                input().replaceFirst(boundary, ""), input().replaceFirst("#EXTINF", "#EXT-X-GAP\n#EXTINF"),
                input().replace("1.76", "NaN"), input().replace("METHOD=NONE", "METHOD=SAMPLE-AES"))) {
            assertNull(prepare(text).replacement)
        }
    }
}
