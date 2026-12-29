package com.wuming.android.tv;
import com.wuming.android.tv.setting.AppSettings;

import android.app.Activity;
import android.view.View;
import android.widget.TextView;

import androidx.appcompat.app.AlertDialog;
import androidx.lifecycle.DefaultLifecycleObserver;
import androidx.lifecycle.LifecycleOwner;
import androidx.lifecycle.Observer;

import com.wuming.android.tv.databinding.DialogUpdateBinding;
import com.wuming.android.tv.utils.AppLog;
import com.wuming.android.tv.utils.BackgroundPlayerUpdate;
import com.wuming.android.tv.utils.Download;
import com.wuming.android.tv.utils.DialogUtil;
import com.wuming.android.tv.utils.FileUtil;
import com.wuming.android.tv.utils.Github;
import com.wuming.android.tv.utils.Notify;
import com.wuming.android.tv.utils.ResUtil;
import com.wuming.android.tv.utils.Task;
import com.wuming.android.tv.utils.UpdateClient;
import com.wuming.android.tv.utils.UpdateDownload;
import com.github.catvod.utils.Path;

import com.wuming.tv.core.design.update.InstallerCache;
import com.wuming.tv.core.design.update.UpdateArtifact;
import com.wuming.tv.core.design.update.UpdateManifest;

import java.io.File;
import java.lang.ref.WeakReference;
import java.net.URI;
import java.util.Collections;
import java.util.Locale;
import java.util.concurrent.atomic.AtomicBoolean;

public abstract class BaseUpdater implements Download.Callback, DefaultLifecycleObserver {
    private static final int COMPLETION_DISPLAY_MS = 500;
    private static final String TAG = "BaseUpdater";
    private static final AtomicBoolean AUTO_CHECK_STARTED = new AtomicBoolean(false);

    private DialogUpdateBinding binding;
    private UpdateDownload download;
    private UpdateArtifact artifact;
    private volatile boolean destroyed;
    private AlertDialog dialog;
    private WeakReference<LifecycleOwner> lifecycleOwnerRef;
    private boolean forced;
    private final Observer<BackgroundPlayerUpdate.State> backgroundObserver = this::renderBackgroundState;

    private File getFile(UpdateArtifact selected) {
        // REGRESSION WARNING: do not simplify this to a fixed "update.apk" path.
        // Vivo can reuse stale installer metadata for the same FileProvider content URI:
        // the on-device 651 -> 652 update was rejected as "a newer version is installed"
        // despite the downloaded APK having the correct version and SHA-256. A unique
        // URI allowed the 652 -> 653 in-app update with the same displayed versionName.
        // Keep BOTH version and checksum in the filename so different APK bytes never
        // share an installer URI. See docs/android-updates.md for reproduction/results.
        return Path.cache(InstallerCache.fileName(selected.getCode(), selected.getSha256()));
    }

    public static BaseUpdater create() {
        throw new UnsupportedOperationException("Must be called from variant subclass");
    }

    public BaseUpdater force() {
        forced = true;
        return this;
    }

    public void start(Activity activity) {
        if (!forced) {
            if (!AppSettings.getUpdate()) return;
            // The optional companion owns independent SDK and data feeds.
            com.wuming.android.tv.ui.PrivateComponentUpdates.checkAutomatically(activity);
        }
        if (BuildConfig.BUILD_TYPE.equals("verification") && !BuildConfig.VERIFICATION_UPDATES) {
            if (forced) Notify.show(R.string.updates_verification_unavailable);
            return;
        }
        BackgroundPlayerUpdate.State background = BackgroundPlayerUpdate.observeState().getValue();
        if (background != null) {
            if (forced) show(activity, background.getArtifact());
            return;
        }
        if (forced) Notify.show(R.string.update_check);
        // Home activities may be recreated for configuration changes or task
        // navigation. Automatic update metadata only needs one fetch per app
        // process; explicit checks from Settings always remain available.
        if (!forced && !AUTO_CHECK_STARTED.compareAndSet(false, true)) return;
        observe(activity);
        WeakReference<Activity> activityRef = new WeakReference<>(activity);
        Task.execute(() -> doInBackground(activityRef));
    }

    private void doInBackground(WeakReference<Activity> activityRef) {
        try {
            UpdateArtifact selected = UpdateClient.check(Github.getUpdateFeeds(),
                    BuildConfig.UPDATE_REPOSITORY, BuildConfig.BUILD_TYPE, BuildConfig.FLAVOR_mode,
                    BuildConfig.FLAVOR_abi, BuildConfig.APPLICATION_ID, BuildConfig.VERSION_CODE);
            App.post(() -> {
                Activity activity = activityRef.get();
                if (destroyed || !isActive(activity)) return;
                if (selected == null) {
                    if (forced) Notify.show(R.string.update_latest);
                    removeObserver();
                    return;
                }
                show(activity, selected);
            });
        } catch (Exception e) {
            AUTO_CHECK_STARTED.set(false);
            AppLog.e(TAG, e);
            App.post(() -> {
                if (!destroyed && isActive(activityRef.get())) Notify.show(R.string.update_failed);
                removeObserver();
            });
        }
    }

    private void show(Activity activity, UpdateArtifact selected) {
        if (!isActive(activity)) return;
        dismiss();
        artifact = selected;
        binding = DialogUpdateBinding.inflate(DialogUtil.inflater(activity));
        createDialog(activity, ResUtil.getString(R.string.update_version, selected.getName()));
        AlertDialog created = dialog;
        if (created == null) return;
        created.setOnDismissListener(value -> clearDialog(created));
        observe(activity);
        dialog.show();
        binding.desc.setText(selected.getDescription());
        confirmButton().setOnClickListener(this::confirm);
        cancelButton().setOnClickListener(this::cancel);
        binding.backgroundDownload.setOnClickListener(view -> startDownload(true));
        binding.mirrorHost.setOnClickListener(view -> toggleMirrorHost());
        updateMirrorButton();
        BackgroundPlayerUpdate.observeState().observeForever(backgroundObserver);
        if (binding == null) return;
        if (confirmButton().isEnabled()) confirmButton().requestFocus();
        else cancelButton().requestFocus();
    }

    protected abstract void createDialog(Activity activity, String title);

    protected abstract TextView confirmButton();

    protected abstract TextView cancelButton();

    protected void setDialog(AlertDialog dialog) {
        this.dialog = dialog;
    }

    protected AlertDialog getDialog() {
        return dialog;
    }

    protected DialogUpdateBinding getBinding() {
        return binding;
    }

    private void cancel(View view) {
        BackgroundPlayerUpdate.State background = backgroundForArtifact();
        if (background != null && background.getApk() == null) BackgroundPlayerUpdate.cancel();
        destroyed = true;
        if (download != null) download.cancel();
        dismiss();
    }

    private void confirm(View view) {
        BackgroundPlayerUpdate.State background = BackgroundPlayerUpdate.observeState().getValue();
        if (background != null) {
            if (backgroundForArtifact() != null && background.getApk() != null) {
                File apk = background.getApk();
                if (apk.isFile()) success(apk);
                else {
                    BackgroundPlayerUpdate.cancel();
                    error(ResUtil.getString(R.string.update_failed));
                }
            }
            return;
        }
        startDownload(false);
    }

    private void startDownload(boolean inBackground) {
        if (download != null || BackgroundPlayerUpdate.observeState().getValue() != null) return;
        UpdateDownload request = new UpdateDownload(artifact, getFile(artifact));
        if (inBackground) {
            dismiss();
            BackgroundPlayerUpdate.start(artifact, request);
            return;
        }
        confirmButton().setEnabled(false);
        binding.backgroundDownload.setEnabled(false);
        binding.mirrorHost.setEnabled(false);
        download = request;
        download.start(this);
    }

    private String alternateMirrorHost() {
        String current = URI.create(artifact.getUrl()).getHost();
        String alternate = "gitee.com".equals(current) ? "github.com" : "gitee.com";
        for (String url : artifact.getUrls()) {
            if (alternate.equals(URI.create(url).getHost())) return alternate;
        }
        return null;
    }

    private void updateMirrorButton() {
        boolean available = BackgroundPlayerUpdate.observeState().getValue() == null && alternateMirrorHost() != null;
        binding.mirrorHost.setVisibility(available ? View.VISIBLE : View.GONE);
        if (available) {
            String name = "gitee.com".equals(URI.create(artifact.getUrl()).getHost()) ? "Gitee" : "GitHub";
            binding.mirrorHost.setText(ResUtil.getString(R.string.update_preferred_mirror, name));
        }
    }

    private void toggleMirrorHost() {
        if (download != null || BackgroundPlayerUpdate.observeState().getValue() != null) return;
        String alternate = alternateMirrorHost();
        if (alternate == null) return;
        artifact = UpdateManifest.newest(Collections.singletonList(artifact), alternate);
        updateMirrorButton();
    }

    private BackgroundPlayerUpdate.State backgroundForArtifact() {
        BackgroundPlayerUpdate.State background = BackgroundPlayerUpdate.observeState().getValue();
        if (background == null || artifact == null) return null;
        UpdateArtifact pending = background.getArtifact();
        return pending.getCode() == artifact.getCode() && pending.getSha256().equals(artifact.getSha256())
                ? background : null;
    }

    private void renderBackgroundState(BackgroundPlayerUpdate.State background) {
        if (binding == null || download != null) return;
        if (background != null && backgroundForArtifact() == null) {
            // A check may have been in flight when a different update started.
            dismiss();
            return;
        }
        binding.backgroundDownload.setVisibility(background == null ? View.VISIBLE : View.GONE);
        updateMirrorButton();
        boolean ready = background != null && background.getApk() != null;
        confirmButton().setEnabled(background == null || ready);
        if (background == null) confirmButton().setText(R.string.update_confirm);
        else if (ready) confirmButton().setText(R.string.update_install);
        else progress(background.getProgress());
        cancelButton().setText(background == null ? R.string.dialog_negative
                : ready ? R.string.dialog_close : R.string.update_background_cancel);
    }

    @Override
    public void progress(int progress) {
        if (binding != null) confirmButton().setText(String.format(Locale.getDefault(), "%1$d%%", progress));
    }

    private void dismiss() {
        BackgroundPlayerUpdate.observeState().removeObserver(backgroundObserver);
        AlertDialog current = dialog;
        dialog = null;
        binding = null;
        removeObserver();
        try {
            if (current != null) current.dismiss();
        } catch (Exception ignored) {
        }
    }

    private void clearDialog(AlertDialog dismissed) {
        if (dialog != dismissed) return;
        destroyed = true;
        if (download != null) download.cancel();
        dialog = null;
        dismiss();
    }

    private void observe(Activity activity) {
        if (!(activity instanceof LifecycleOwner)) return;
        LifecycleOwner owner = (LifecycleOwner) activity;
        lifecycleOwnerRef = new WeakReference<>(owner);
        owner.getLifecycle().addObserver(this);
    }

    private void removeObserver() {
        LifecycleOwner owner = lifecycleOwnerRef == null ? null : lifecycleOwnerRef.get();
        lifecycleOwnerRef = null;
        if (owner != null) owner.getLifecycle().removeObserver(this);
    }

    @Override
    public void onDestroy(LifecycleOwner owner) {
        LifecycleOwner observed = lifecycleOwnerRef == null ? null : lifecycleOwnerRef.get();
        if (observed != owner) return;
        destroyed = true;
        if (artifact == null) AUTO_CHECK_STARTED.set(false);
        if (download != null) download.cancel();
        dismiss();
    }

    private static boolean isActive(Activity activity) {
        return activity != null && !activity.isFinishing() && !activity.isDestroyed();
    }

    @Override
    public void error(String msg) {
        Notify.show(msg);
        dismiss();
    }

    @Override
    public void success(File file) {
        if (destroyed) return;
        if (download == null) {
            // A previously verified background download is already ready to install.
            install(file);
            return;
        }
        AlertDialog completed = dialog;
        if (completed == null || !completed.isShowing()) return;
        // Verification and success can arrive in the same UI frame.
        progress(100);
        confirmButton().postDelayed(() -> {
            if (!destroyed && dialog == completed && completed.isShowing()) install(file);
        }, COMPLETION_DISPLAY_MS);
    }

    private void install(File file) {
        try { FileUtil.installVerifiedUpdate(file); }
        catch (Exception e) { AppLog.e(TAG, e); Notify.show(R.string.update_failed); }
        dismiss();
    }
}
