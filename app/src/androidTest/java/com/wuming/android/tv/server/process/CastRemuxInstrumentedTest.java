package com.wuming.android.tv.server.process;

import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.platform.app.InstrumentationRegistry;
import org.junit.Test;
import org.junit.runner.RunWith;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.nio.file.Files;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import fi.iki.elonen.NanoHTTPD;
import static org.junit.Assert.*;

/** Fixture-only native extraction/muxing; no cast renderer or provider is contacted. */
@RunWith(AndroidJUnit4.class)
public class CastRemuxInstrumentedTest {
    @Test(timeout = 60000)
    public void stagedSegmentsRemuxWithVideoAudioAndContinuousSamples() throws Exception {
        byte[][] segments = new byte[3][];
        long[] sizes = new long[3];
        ByteArrayOutputStream expected = new ByteArrayOutputStream();
        for (int i = 0; i < segments.length; i++) {
            try (var stream = InstrumentationRegistry.getInstrumentation().getContext()
                    .getAssets().open("cast-remux/segment-0" + i + ".ts")) {
                segments[i] = com.google.common.io.ByteStreams.toByteArray(stream);
            }
            sizes[i] = segments[i].length;
            expected.write(segments[i]);
        }
        AtomicInteger authenticated = new AtomicInteger();
        NanoHTTPD server = new NanoHTTPD("127.0.0.1", 0) {
            @Override public Response serve(IHTTPSession session) {
                if (!"fixture".equals(session.getHeaders().get("x-cast-fixture")))
                    return newFixedLengthResponse(Response.Status.FORBIDDEN, "text/plain", "missing header");
                int index = Integer.parseInt(session.getUri().substring(1));
                authenticated.incrementAndGet();
                if (index == 0) try { Thread.sleep(50); }
                catch (InterruptedException e) { Thread.currentThread().interrupt(); }
                return newFixedLengthResponse(Response.Status.OK, "video/mp2t",
                        new ByteArrayInputStream(segments[index]), segments[index].length);
            }
        };
        File directory = newDirectory();
        try {
            server.start(NanoHTTPD.SOCKET_READ_TIMEOUT, false);
            File staged = CastSegmentDownloader.download(directory, sizes, 32L * 1024 * 1024,
                    index -> RelayHttpClient.upstreamCall("http://127.0.0.1:" + server.getListeningPort()
                            + "/" + index, Map.of("X-Cast-Fixture", "fixture"), null, null));
            assertArrayEquals(expected.toByteArray(), Files.readAllBytes(staged.toPath()));
            assertEquals(3, authenticated.get());
            File output = new File(directory, "fixture.mp4");
            assertTrue("Platform remux rejected generated H.264/AAC", remux(staged, output));
            assertTrue(output.length() > 0);
            String run = InstrumentationRegistry.getArguments().getString("smoke_run_id", "");
            if (run.matches("[A-Za-z0-9._-]{1,160}")) {
                File artifact = new File(InstrumentationRegistry.getInstrumentation().getTargetContext().getCacheDir(), "smoke/remux-" + run + ".mp4");
                Files.createDirectories(artifact.getParentFile().toPath());
                Files.copy(output.toPath(), artifact.toPath(), java.nio.file.StandardCopyOption.REPLACE_EXISTING);
            }
            // Byte-pinned TS fixture independently counted with ffprobe: 30 AVC and 142 AAC packets.
            Map<String, Integer> sourceSamples = Map.of("video/avc", 30, "audio/mp4a-latm", 142);
            Map<String, Integer> outputSamples = CastRemuxFixtureInspector.inspect(output);
            assertEquals(sourceSamples, outputSamples);
            assertEquals(Integer.valueOf(30), outputSamples.get("video/avc"));
            assertTrue(outputSamples.get("audio/mp4a-latm") > 100);
            CastRemuxPlaybackFixture.verify(output);

        } finally {
            server.stop();
            deleteOwnedDirectory(directory);
        }
    }

    @Test(timeout = 30000)
    public void malformedTransportStreamFailsRemux() throws Exception {
        File directory = newDirectory();
        try {
            File input = new File(directory, "invalid.ts");
            Files.write(input.toPath(), new byte[188]);
            assertFalse(remux(input, new File(directory, "invalid.mp4")));
        } finally { deleteOwnedDirectory(directory); }
    }

    @Test(timeout = 30000) public void budgetRejectionPreservesInputAndDoesNotPublishSuccess() throws Exception {
        File directory = newDirectory();
        try {
            ByteArrayOutputStream bytes = new ByteArrayOutputStream();
            for (int i = 0; i < 3; i++) {
                try (var input = InstrumentationRegistry.getInstrumentation().getContext().getAssets().open("cast-remux/segment-0" + i + ".ts")) {
                    bytes.write(com.google.common.io.ByteStreams.toByteArray(input));
                }
            }
            byte[] original = bytes.toByteArray();
            File input = new File(directory, "source.ts");
            Files.write(input.toPath(), original);
            assertFalse(TsMedia3Remuxer.remux(input, new File(directory, "input-limit.mp4"), 1, 1000000));
            assertFalse(TsMedia3Remuxer.remux(input, new File(directory, "output-limit.mp4"), original.length, 1));
            assertArrayEquals(original, Files.readAllBytes(input.toPath()));
        } finally { deleteOwnedDirectory(directory); }
    }

    private static boolean remux(File input, File output) throws Exception {
        return TsToMp4Remuxer.remuxToMp4(input, output);
    }

    private static File newDirectory() throws Exception {
        return Files.createTempDirectory(InstrumentationRegistry.getInstrumentation()
                .getTargetContext().getCacheDir().toPath(), "cast-remux-test-").toFile();
    }

    private static void deleteOwnedDirectory(File directory) throws Exception {
        File[] files = directory.listFiles();
        if (files != null) for (File file : files) Files.deleteIfExists(file.toPath());
        Files.deleteIfExists(directory.toPath());
    }
}
