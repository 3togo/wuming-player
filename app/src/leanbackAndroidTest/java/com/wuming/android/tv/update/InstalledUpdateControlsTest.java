package com.wuming.android.tv.update;

import static org.junit.Assert.*;

import android.app.Activity;
import android.app.Instrumentation;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.PackageInfo;
import android.content.pm.PackageManager;
import android.os.ParcelFileDescriptor;
import android.os.SystemClock;
import android.view.View;
import android.widget.TextView;
import androidx.appcompat.app.AlertDialog;
import androidx.test.core.app.ActivityScenario;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.platform.app.InstrumentationRegistry;
import com.github.catvod.utils.Prefers;
import com.wuming.android.tv.BaseUpdater;
import com.wuming.android.tv.R;
import com.wuming.android.tv.Updater;
import com.wuming.android.tv.ui.activity.MemoryTestActivity;
import com.wuming.android.tv.utils.BackgroundPlayerUpdate;
import com.wuming.android.tv.utils.Download;
import com.wuming.android.tv.utils.UpdateApkVerifier;
import com.wuming.android.tv.utils.UpdateClient;
import com.wuming.android.tv.utils.UpdateDownload;
import com.wuming.tv.core.base.Digests;
import com.wuming.tv.core.design.update.UpdateArtifact;
import java.io.BufferedReader;
import java.io.File;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.InterruptedIOException;
import java.io.OutputStream;
import java.lang.reflect.Method;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;
import okhttp3.MediaType;
import okhttp3.OkHttpClient;
import okhttp3.Protocol;
import okhttp3.Response;
import okhttp3.ResponseBody;
import okio.Buffer;
import okio.BufferedSource;
import okio.Okio;
import okio.Source;
import okio.Timeout;
import org.junit.Test;
import org.junit.runner.RunWith;

/** Exercises the installed TV updater with a signed, newer APK staged by the smoke test operator. */
@RunWith(AndroidJUnit4.class)
@SuppressWarnings("deprecation")
public class InstalledUpdateControlsTest {
    private static final String GITHUB = "https://github.com/3togo/wuming-player/releases/download/fixture/player.apk";
    private static final String GITHUB_MIRROR = "https://github.com/3togo/TV-updates/releases/download/fixture/player.apk";
    private static final String GITEE = "https://gitee.com/freetogo/TV-updates/releases/download/fixture/player.apk";
    private static final String HOST_KEY = "update_mirror_host";
    private final Instrumentation instrument = InstrumentationRegistry.getInstrumentation();

    private PackageInfo installedPackage() throws PackageManager.NameNotFoundException {
        return instrument.getTargetContext().getPackageManager().getPackageInfo(
                instrument.getTargetContext().getPackageName(), PackageManager.GET_SIGNATURES);
    }

    private File fixtureFile() {
        return new File(instrument.getTargetContext().getCacheDir(), "update-controls-fixture.apk");
    }

    private UpdateArtifact fixtureArtifact(File file, String url, List<String> urls) throws Exception {
        assertTrue("Stage a signed update fixture in the target app cache", file.isFile());
        String checksum = InstrumentationRegistry.getArguments().getString("fixture_sha");
        assertTrue("Pass the fixture SHA-256 as fixture_sha", Digests.isSha256Hex(checksum));
        PackageInfo archive = instrument.getTargetContext().getPackageManager().getPackageArchiveInfo(file.getPath(), 0);
        assertNotNull("The fixture must be a readable APK", archive);
        PackageInfo installed = installedPackage();
        UpdateArtifact artifact = new UpdateArtifact(archive.versionCode, "Update controls test", "Signed test fixture",
                url, checksum, Digests.sha256Hex(installed.signatures[0].toByteArray()), installed.packageName, urls);
        UpdateApkVerifier.verify(file, artifact);
        return artifact;
    }

    private void restoreMirrorPreference(SharedPreferences preferences, String previous) {
        SharedPreferences.Editor restore = preferences.edit();
        if (previous == null) restore.remove(HOST_KEY);
        else restore.putString(HOST_KEY, previous);
        assertTrue(restore.commit());
    }

    private static class InspectableUpdater extends Updater {
        AlertDialog dialog() { return getDialog(); }
    }

    private InspectableUpdater show(Activity activity, UpdateArtifact artifact) {
        InspectableUpdater updater = new InspectableUpdater();
        try {
            Method method = BaseUpdater.class.getDeclaredMethod("show", Activity.class, UpdateArtifact.class);
            method.setAccessible(true);
            method.invoke(updater, activity, artifact);
            assertTrue(updater.dialog().isShowing());
            return updater;
        } catch (ReflectiveOperationException error) {
            throw new AssertionError(error);
        }
    }

    private void pressCenter(InspectableUpdater updater, int buttonId) throws Exception {
        instrument.waitForIdleSync();
        // Window Manager can deliver focus after the main looper first goes idle.
        AtomicBoolean focused = new AtomicBoolean();
        long deadline = SystemClock.elapsedRealtime() + 5000;
        do {
            instrument.runOnMainSync(() -> focused.set(updater.dialog().getWindow().getDecorView().hasWindowFocus()));
            if (focused.get()) break;
            Thread.sleep(100);
        } while (SystemClock.elapsedRealtime() < deadline);
        assertTrue("Dialog must own the focused window", focused.get());
        instrument.runOnMainSync(() -> {
            View button = updater.dialog().findViewById(buttonId);
            assertTrue("Button can take D-pad focus", button.requestFocus());
            assertTrue("Button received focus", button.isFocused());
        });
        ParcelFileDescriptor result = instrument.getUiAutomation().executeShellCommand("input keyevent KEYCODE_DPAD_CENTER");
        try (ParcelFileDescriptor.AutoCloseInputStream stream = new ParcelFileDescriptor.AutoCloseInputStream(result)) {
            byte[] buffer = new byte[1024];
            while (stream.read(buffer) != -1) { }
        }
        instrument.waitForIdleSync();
    }

    @Test public void tvRemoteTogglesBothMirrorsWithoutStartingTransfer() throws Exception {
        PackageInfo installed = installedPackage();
        UpdateArtifact fixture = new UpdateArtifact(installed.versionCode + 1, "Mirror test", "Temporary UI test",
                GITEE, Digests.sha256Hex("mirror fixture"), Digests.sha256Hex(installed.signatures[0].toByteArray()), installed.packageName,
                Arrays.asList(GITEE, GITHUB, GITHUB_MIRROR));
        AtomicReference<InspectableUpdater> updater = new AtomicReference<>();
        try (ActivityScenario<MemoryTestActivity> scenario = ActivityScenario.launch(MemoryTestActivity.class)) {
            scenario.onActivity(activity -> {
                updater.set(show(activity, fixture));
                TextView button = updater.get().dialog().findViewById(R.id.mirrorHost);
                assertEquals(View.VISIBLE, button.getVisibility());
                assertTrue(button.getText().toString().contains("Gitee"));
            });
            pressCenter(updater.get(), R.id.mirrorHost);
            scenario.onActivity(activity -> {
                TextView button = updater.get().dialog().findViewById(R.id.mirrorHost);
                assertTrue(button.getText().toString().contains("GitHub"));
                assertNull(BackgroundPlayerUpdate.observeState().getValue());
                assertTrue(updater.get().dialog().isShowing());
            });
            pressCenter(updater.get(), R.id.mirrorHost);
            scenario.onActivity(activity -> {
                TextView button = updater.get().dialog().findViewById(R.id.mirrorHost);
                assertTrue(button.getText().toString().contains("Gitee"));
                updater.get().dialog().dismiss();
            });
        }
    }

    @Test public void slowGitHubAutomaticallySwitchesToGitee() throws Exception {
        File fixture = fixtureFile();
        File result = new File(fixture.getParentFile(), "update-controls-slow-result.apk");
        assertFalse(result.exists());
        UpdateArtifact artifact = fixtureArtifact(fixture, GITHUB, Arrays.asList(GITHUB, GITHUB_MIRROR, GITEE));
        byte[] bytes = Files.readAllBytes(fixture.toPath());
        SharedPreferences preferences = Prefers.getPrefers();
        String oldHost = preferences.getString(HOST_KEY, null);
        List<String> attempts = Collections.synchronizedList(new ArrayList<>());
        AtomicLong githubStarted = new AtomicLong();
        AtomicLong giteeStarted = new AtomicLong();
        CountDownLatch githubCancelled = new CountDownLatch(1);
        OkHttpClient calls = UpdateClient.apkHttp.newBuilder().addInterceptor(chain -> {
            String url = chain.request().url().toString();
            attempts.add(url);
            BufferedSource body;
            if (url.equals(GITHUB)) {
                githubStarted.set(SystemClock.elapsedRealtime());
                body = Okio.buffer(new Source() {
                    private int sent;
                    @Override public long read(Buffer sink, long max) throws IOException {
                        if (sent > 0) try { Thread.sleep(7000); }
                        catch (InterruptedException error) {
                            githubCancelled.countDown();
                            throw new InterruptedIOException("GitHub transfer cancelled by the updater");
                        }
                        if (chain.call().isCanceled()) {
                            githubCancelled.countDown();
                            throw new InterruptedIOException("GitHub transfer cancelled by the updater");
                        }
                        if (sent==bytes.length) return -1;
                        int count=(int)Math.min(max, Math.min(bytes.length/100+1, bytes.length-sent));
                        sink.write(bytes, sent, count);
                        sent+=count;
                        return count;
                    }
                    @Override public Timeout timeout() { return Timeout.NONE; }
                    @Override public void close() { if (chain.call().isCanceled()) githubCancelled.countDown(); }
                });
            } else if (url.equals(GITEE)) {
                giteeStarted.set(SystemClock.elapsedRealtime());
                body = Okio.buffer(Okio.source(fixture));
            } else {
                throw new IOException("The second GitHub path should not precede Gitee after a slow transfer");
            }
            return new Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1).code(200).message("OK")
                    .body(new ResponseBody() {
                        @Override public MediaType contentType() { return MediaType.parse("application/vnd.android.package-archive"); }
                        @Override public long contentLength() { return bytes.length; }
                        @Override public BufferedSource source() { return body; }
                    }).build();
        }).build();
        CountDownLatch done = new CountDownLatch(1);
        AtomicReference<File> verified = new AtomicReference<>();
        AtomicReference<String> errorMessage = new AtomicReference<>();
        List<Integer> githubProgress = Collections.synchronizedList(new ArrayList<>());
        UpdateDownload download = new UpdateDownload(artifact, result, calls);
        try {
            instrument.runOnMainSync(() -> download.start(new Download.Callback() {
                @Override public void progress(int value) { if (attempts.size()==1) githubProgress.add(value); }
                @Override public void error(String message) { errorMessage.set(message); done.countDown(); }
                @Override public void success(File apk) { verified.set(apk); done.countDown(); }
            }));
            assertTrue("Expected a verified fallback before the ordinary call timeout", done.await(75, TimeUnit.SECONDS));
            assertNull(errorMessage.get());
            assertEquals(result, verified.get());
            assertArrayEquals(bytes, Files.readAllBytes(result.toPath()));
            assertEquals(Arrays.asList(GITHUB, GITEE), attempts);
            assertTrue("GitHub was delivering some bytes", githubProgress.stream().anyMatch(value -> value > 0));
            assertTrue("GitHub transfer was cancelled", githubCancelled.await(5, TimeUnit.SECONDS));
            long elapsed = giteeStarted.get()-githubStarted.get();
            assertTrue("Expected switch at the 45-second speed check, observed "+elapsed, elapsed >= 42000 && elapsed <= 65000);
            assertEquals("gitee.com", preferences.getString(HOST_KEY, null));
            android.util.Log.i("UpdateFallbackSmoke", "Verified Gitee after "+elapsed+" ms of simulated slow GitHub progress "+githubProgress);
        } finally {
            instrument.runOnMainSync(download::cancel);
            restoreMirrorPreference(preferences, oldHost);
            Files.deleteIfExists(result.toPath());
        }
    }

    private Activity launchPlayerScreen() {
        Activity activity = instrument.startActivitySync(new Intent(instrument.getTargetContext(), MemoryTestActivity.class)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_MULTIPLE_TASK));
        instrument.waitForIdleSync();
        return activity;
    }

    @Test public void oneClickContinuesAfterClosingScreenAndOffersInstallWhenVerified() throws Exception {
        File data = fixtureFile();
        SharedPreferences preferences = Prefers.getPrefers();
        String oldHost = preferences.getString(HOST_KEY, null);
        CountDownLatch connected = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        AtomicReference<File> staged = new AtomicReference<>();
        try (ServerSocket server = new ServerSocket(0,1, InetAddress.getByName("127.0.0.1"))) {
            server.setSoTimeout(30000);
            String url = "http://127.0.0.1:" + server.getLocalPort() + "/player.apk";
            UpdateArtifact fixture = fixtureArtifact(data, url, Collections.singletonList(url));
            File result = new File(data.getParentFile(), "update-" + fixture.getCode() + "-" + fixture.getSha256() + ".apk");
            assertFalse("Fixture may not replace an existing cached APK", result.exists());
            staged.set(result);
            FutureTask<Void> send = new FutureTask<>(() -> {
                try (Socket socket = server.accept()) {
                    socket.setSoTimeout(10000);
                    BufferedReader reader = new BufferedReader(new InputStreamReader(socket.getInputStream(), StandardCharsets.US_ASCII));
                    assertTrue(reader.readLine().startsWith("GET /player.apk "));
                    for (String header; (header = reader.readLine()) != null&&!header.isEmpty();) { }
                    connected.countDown();
                    assertTrue(release.await(20, TimeUnit.SECONDS));
                    OutputStream output = socket.getOutputStream();
                    output.write(("HTTP/1.1 200 OK\r\nContent-Length: "+data.length()+"\r\nConnection: close\r\n\r\n").getBytes(StandardCharsets.US_ASCII));
                    Files.copy(data.toPath(), output);
                    output.flush();
                }
                return null;
            });
            Thread serverThread = new Thread(send, "loopback-update-fixture");
            serverThread.setDaemon(true);
            serverThread.start();
            AtomicReference<InspectableUpdater> updater = new AtomicReference<>();
            Activity initial = launchPlayerScreen();
            instrument.runOnMainSync(() -> {
                updater.set(show(initial, fixture));
                assertEquals(View.VISIBLE, updater.get().dialog().findViewById(R.id.backgroundDownload).getVisibility());
            });
            pressCenter(updater.get(), R.id.backgroundDownload);
            instrument.runOnMainSync(() -> {
                assertNull(updater.get().dialog());
                assertNotNull(BackgroundPlayerUpdate.observeState().getValue());
                assertNull(BackgroundPlayerUpdate.observeState().getValue().getApk());
            });
            assertTrue("One click started the HTTP request", connected.await(8, TimeUnit.SECONDS));
            Activity next = launchPlayerScreen();
            instrument.runOnMainSync(initial::finish);
            instrument.waitForIdleSync();
            assertTrue(initial.isFinishing() || initial.isDestroyed());
            release.countDown();
            send.get(30, TimeUnit.SECONDS);
            AtomicReference<BackgroundPlayerUpdate.State> completed = new AtomicReference<>();
            long deadline = SystemClock.elapsedRealtime()+35000;
            do {
                instrument.runOnMainSync(() -> completed.set(BackgroundPlayerUpdate.observeState().getValue()));
                if (completed.get() != null && completed.get().getApk() != null) break;
                Thread.sleep(100);
            } while (SystemClock.elapsedRealtime()<deadline);
            assertNotNull(completed.get());
            assertEquals(result, completed.get().getApk());
            assertEquals(data.length(), result.length());
            instrument.runOnMainSync(() -> {
                InspectableUpdater reopened = new InspectableUpdater();
                reopened.force().start(next);
                AlertDialog dialog = reopened.dialog();
                assertTrue(dialog.isShowing());
                TextView install = dialog.findViewById(R.id.confirm);
                assertEquals(next.getString(R.string.update_install), install.getText().toString());
                assertTrue(install.isEnabled());
                dialog.dismiss();
            });
        } finally {
            release.countDown();
            if (staged.get() != null) {
                instrument.runOnMainSync(BackgroundPlayerUpdate::cancel);
                restoreMirrorPreference(preferences, oldHost);
                Files.deleteIfExists(staged.get().toPath());
            }
        }
    }
}
