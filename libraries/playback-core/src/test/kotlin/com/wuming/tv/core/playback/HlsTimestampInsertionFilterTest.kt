package com.wuming.tv.core.playback

import java.net.URI
import org.junit.Assert.*
import org.junit.Test

class HlsTimestampInsertionFilterTest {
    private val base = "https://media.example/"
    private val info = mutableMapOf<String, HlsResolutionAdFilter.VideoInfo>()

    private fun fixture(): String {
        info.clear()
        return buildString {
            append("#EXTM3U\n#EXT-X-TARGETDURATION:2\n")
            // The measured source has many short programme discontinuities.
            for (i in 0 until 735) {
                if (i % 10 == 0 || i == 734) append("#EXT-X-DISCONTINUITY\n")
                append("#EXTINF:2,\np$i.ts\n")
                info[base + "p$i.ts"] = HlsResolutionAdFilter.VideoInfo(1920, 1080, i * 2 + 1.48)
            }
            append("#EXT-X-DISCONTINUITY\n")
            for (i in 0 until 15) {
                append("#EXTINF:${if (i == 14) 1.28 else 2.0},\na$i.ts\n")
                info[base + "a$i.ts"] = HlsResolutionAdFilter.VideoInfo(1920, 1080, i * 2 + 1.48)
            }
            append("#EXT-X-DISCONTINUITY\n#EXT-X-DISCONTINUITY\n")
            for (i in 735 until 775) {
                if (i % 10 == 0) append("#EXT-X-DISCONTINUITY\n")
                append("#EXTINF:2,\np$i.ts\n")
                info[base + "p$i.ts"] = HlsResolutionAdFilter.VideoInfo(1920, 1080, i * 2 + 1.48)
            }
            append("#EXT-X-ENDLIST\n")
        }
    }

    private fun filter(p: String, probe: HlsResolutionAdFilter.Probe = HlsResolutionAdFilter.Probe { info[it] }) =
        HlsTimestampInsertionFilter.filter(base, p, probe) { b, r -> URI.create(b).resolve(r).toString() }

    @Test fun removesMeasuredSameResolutionInsertionDespiteShortProgrammeBlocks() {
        val p = fixture()
        assertEquals(0, HlsResolutionAdFilter.filter(base, p, { info[it] }) { b, r ->
            URI.create(b).resolve(r).toString()
        }.removedSegments)
        val calls = mutableListOf<String>()
        val result = filter(p) { calls.add(it); info[it] }
        assertEquals(1, result.removedBlocks)
        assertEquals(15, result.removedSegments)
        assertEquals(17, calls.size)
        assertEquals((0 until 775).map { base + "p$it.ts" },
            result.content.lines().filter { it.isNotBlank() && !it.startsWith("#") })
        assertEquals(0, filter(result.content).removedSegments)
    }

    @Test fun normalTimestampContinuityNeverConfirmsAnInsertion() {
        val p = fixture()
        for (i in 0 until 15) info[base + "a$i.ts"] =
            HlsResolutionAdFilter.VideoInfo(1920, 1080, 1471.48 + i * 2)
        assertEquals(p, filter(p).content)
    }

    @Test fun timestampResetWithoutProgrammeResumptionIsRetained() {
        val p = fixture()
        info[base + "p735.ts"] = HlsResolutionAdFilter.VideoInfo(1920, 1080, 1500.76)
        assertEquals(p, filter(p).content)
    }

    @Test fun everyCandidateSegmentMustConfirmFormatAndInternalTimeline() {
        for (failure in listOf(null,
            HlsResolutionAdFilter.VideoInfo(1280, 720, 15.48),
            HlsResolutionAdFilter.VideoInfo(1920, 1080, 99.0))) {
            val p = fixture()
            if (failure == null) info.remove(base + "a7.ts") else info[base + "a7.ts"] = failure
            assertEquals(p, filter(p).content)
        }
        val p = fixture()
        assertEquals(p, filter(p) { if (it.endsWith("a14.ts")) error("budget exhausted") else info[it] }.content)
    }

    @Test fun requiresTruncatedTailAndSupportedVodBeforeSpendingProbeBudget() {
        val p = fixture()
        for (input in listOf(p.replace("1.28", "2.0"), p.replace("#EXT-X-ENDLIST", ""),
            p.replace("#EXTM3U", "#EXTM3U\n#EXT-X-KEY:METHOD=AES-128,URI=\"key\""))) {
            var calls = 0
            assertEquals(input, filter(input) { calls++; info[it] }.content)
            assertEquals(0, calls)
        }
    }
    @Test fun laterShortInsertionIsConfirmedBeforeOrdinaryBlocksExhaustProbeBudget() {
        info.clear()
        val playlist = buildString {
            append("#EXTM3U\n#EXT-X-TARGETDURATION:8\n")
            for (block in 0 until 90) {
                append("#EXT-X-DISCONTINUITY\n")
                for (part in 0 until 5) {
                    val index = block * 5 + part
                    append("#EXTINF:4,\np$index.ts\n")
                    info[base + "p$index.ts"] = HlsResolutionAdFilter.VideoInfo(1920, 1080, 100.0 + index * 4)
                }
                if (block == 75) {
                    append("#EXT-X-DISCONTINUITY\n#EXTINF:3.233,\na0.ts\n#EXTINF:5.433,\na1.ts\n")
                    info[base + "a0.ts"] = HlsResolutionAdFilter.VideoInfo(1920, 1080, 1.4)
                    info[base + "a1.ts"] = HlsResolutionAdFilter.VideoInfo(1920, 1080, 4.633)
                }
            }
            append("#EXT-X-ENDLIST\n")
        }
        val calls = mutableListOf<String>()
        val result = filter(playlist) {
            calls.add(it)
            if (calls.size > 24) throw java.io.IOException("probe budget exhausted")
            info[it]
        }
        assertEquals(2, result.removedSegments)
        assertEquals(listOf("p379.ts", "a0.ts", "p380.ts", "a1.ts"),
            calls.take(4).map { it.removePrefix(base) })
        assertEquals((0 until 450).map { base + "p$it.ts" },
            result.content.lines().filter { it.isNotBlank() && !it.startsWith("#") })
    }

    @Test fun insertionWithInternalDiscontinuitiesRequiresEverySegmentAndExactFilmResumption() {
        val original = fixture()
        // Splitting the independently encoded insertion must not require the
        // programme to resume after its first discontinuity-bounded half.
        val split = original.replace("#EXTINF:2.0,\na7.ts", "#EXT-X-DISCONTINUITY\n#EXTINF:2.0,\na7.ts")
        val result = filter(split)
        assertEquals(15, result.removedSegments)
        assertEquals((0 until 775).map { base + "p$it.ts" },
            result.content.lines().filter { it.isNotBlank() && !it.startsWith("#") })
        info[base + "a8.ts"] = HlsResolutionAdFilter.VideoInfo(1920, 1080, 100.0)
        assertEquals(split, filter(split).content)
        fixture()
        info[base + "p735.ts"] = HlsResolutionAdFilter.VideoInfo(1920, 1080, 1500.76)
        assertEquals(split, filter(split).content)
    }

    private fun capturedFixture(name: String): String {
        val resource = "/hls/$name/"
        val playlist = javaClass.getResource(resource + "insertions.m3u8")!!.readText()
        val samples = com.google.gson.JsonParser.parseString(
            javaClass.getResource(resource + "probes.json")!!.readText()).asJsonArray
        info.clear()
        for (sample in samples) {
            val row = sample.asJsonObject
            info[base + "segment-${row["index"].asInt}.ts"] = HlsResolutionAdFilter.VideoInfo(
                row["width"].asInt, row["height"].asInt, row["pts"].asDouble)
        }
        return playlist
    }

    @Test fun capturedMovieRemovesAllThreeReportedInsertionsWithinSharedProbeBudget() {
        val playlist = capturedFixture("tokyo-taxi")
        val calls = mutableSetOf<String>()
        val result = HlsAdFilterEngine.purify(base, base, playlist, emptyList(), {
            calls.add(it)
            if (calls.size > 24) throw java.io.IOException("probe budget exhausted")
            info[it]
        }) { b, r -> URI.create(b).resolve(r).toString() }
        val removed = (74..78).toSet() + (379..382).toSet() + (923..927).toSet()
        assertEquals(14, result.insertion.removedSegments)
        assertEquals((0 until 1572).filter { it !in removed }.map { base + "segment-$it.ts" },
            result.content.lines().filter { it.isNotBlank() && !it.startsWith("#") })
    }

    @Test fun capturedEpisodeRemovesHigherResolutionInsertionBetweenShortProgrammeBlocks() {
        val playlist = capturedFixture("wind-breaker")
        val calls = mutableSetOf<String>()
        val result = HlsAdFilterEngine.purify(base, base, playlist, emptyList(), {
            calls.add(it)
            if (calls.size > 24) throw java.io.IOException("probe budget exhausted")
            info[it]
        }) { b, r -> URI.create(b).resolve(r).toString() }
        assertEquals(5, result.insertion.removedSegments)
        assertEquals((0 until 365).filter { it !in 74..78 }.map { base + "segment-$it.ts" },
            result.content.lines().filter { it.isNotBlank() && !it.startsWith('#') })
    }

    @Test fun shortDifferentResolutionInsertionStillRequiresUniformFormatResetAndProgrammeReturn() {
        for ((width, height) in listOf(1280 to 720, 2560 to 1440)) {
            val playlist = fixture()
            for (i in 0 until 15) info[base + "a$i.ts"] =
                HlsResolutionAdFilter.VideoInfo(width, height, 1.48 + i * 2)
            assertEquals(15, filter(playlist).removedSegments)
            val first = info.getValue(base + "a0.ts")
            info[base + "a0.ts"] = HlsResolutionAdFilter.VideoInfo(width, height, 1471.48)
            assertEquals(playlist, filter(playlist).content)
            info[base + "a0.ts"] = first
            info[base + "p735.ts"] = HlsResolutionAdFilter.VideoInfo(1920, 1080, 1500.76)
            assertEquals(playlist, filter(playlist).content)
        }
    }

    @Test fun adjacentGroupsKeepTheExistingDurationAndSegmentLimits() {
        val original = fixture()
        val tooMany = original.replace("#EXTINF:1.28,\na14.ts\n",
            "#EXTINF:1.28,\na14.ts\n#EXTINF:0.1,\na15.ts\n")
        info[base + "a15.ts"] = HlsResolutionAdFilter.VideoInfo(1920, 1080, 30.76)
        assertEquals(tooMany, filter(tooMany).content)
        val tooLong = fixture().replace("#EXTINF:2.0,", "#EXTINF:2.2,")
        for (i in 0 until 15) info[base + "a$i.ts"] =
            HlsResolutionAdFilter.VideoInfo(1920, 1080, 1.48 + i * 2.2)
        assertEquals(tooLong, filter(tooLong).content)
    }

}
