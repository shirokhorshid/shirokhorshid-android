package com.psiphon3;

import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.net.Uri;
import android.widget.Toast;

import androidx.core.content.FileProvider;
import androidx.lifecycle.LiveData;
import androidx.lifecycle.MediatorLiveData;
import androidx.work.WorkInfo;
import androidx.work.WorkManager;

import com.psiphon3.psiphonlibrary.EmbeddedValues;

import java.io.File;
import java.util.List;
import java.util.concurrent.TimeUnit;

import io.reactivex.android.schedulers.AndroidSchedulers;
import io.reactivex.disposables.Disposable;
import io.reactivex.schedulers.Schedulers;

/** Activity-scoped release check shared by the prompt and the Options tab. */
final class AppUpdates {
    enum Stage { CHECK, CHECKING, CURRENT, CHECK_FAILED, AVAILABLE, DOWNLOADING, READY }

    private static final boolean ENABLED = !EmbeddedValues.IS_PLAY_STORE_BUILD
            && AppRelease.supportsUpdates(BuildConfig.APPLICATION_ID, BuildConfig.VERSION_NAME);
    private static final long INTERVAL = TimeUnit.HOURS.toMillis(12);
    private static final long RETRY = TimeUnit.MINUTES.toMillis(15);
    private final Context app;
    private final SharedPreferences prefs;
    private final MediatorLiveData<Stage> stage = new MediatorLiveData<>();
    private LiveData<List<WorkInfo>> work;
    private AppRelease release;
    private Disposable check;
    private int port;

    AppUpdates(Context context) {
        app = context.getApplicationContext();
        prefs = context.getSharedPreferences("app_updates", Context.MODE_PRIVATE);
        if (!ENABLED) return;
        AppRelease cached = AppRelease.create(prefs.getString("tag", ""), prefs.getInt("version_code", 0),
                prefs.getString("digest", ""), prefs.getLong("size", 0));
        if (cached == null) {
            stage.setValue(Stage.CHECK);
        } else {
            bind(cached, false);
        }
    }

    LiveData<Stage> stage() {
        return stage;
    }

    String version() {
        return release.version;
    }

    private void bind(AppRelease apk, boolean manual) {
        if (work != null && release.digest.equals(apk.digest) && release.tag.equals(apk.tag)
                && release.versionCode == apk.versionCode) return;
        if (work != null) {
            stage.removeSource(work);
            work = null;
        }
        if (release != null && !apk.digest.equals(release.digest)) {
            UpdateDownload.verifiedFile(app, release).delete();
        }
        release = apk;
        if (!apk.newerThan(BuildConfig.VERSION_NAME, BuildConfig.VERSION_CODE)) {
            UpdateDownload.verifiedFile(app, apk).delete();
            stage.setValue(manual ? Stage.CURRENT : Stage.CHECK);
            return;
        }
        work = WorkManager.getInstance(app).getWorkInfosForUniqueWorkLiveData(UpdateDownload.workName(apk));
        stage.addSource(work, jobs -> {
            for (WorkInfo job : jobs) {
                if (!job.getState().isFinished()) {
                    stage.setValue(Stage.DOWNLOADING);
                    return;
                }
            }
            stage.setValue(UpdateDownload.verifiedFile(app, apk).length() == apk.size
                    ? Stage.READY : Stage.AVAILABLE);
        });
    }

    static boolean due(long now, long last, long interval) {
        return last == 0 || now < last || now - last >= interval;
    }

    static int connectedPort(TunnelState tunnel) {
        if (tunnel == null || !tunnel.isRunning()) return 0;
        TunnelState.ConnectionData data = tunnel.connectionData();
        if (data == null || !data.isConnected()) return 0;
        int port = data.httpPort();
        return port > 0 && port <= 65535 ? port : 0;
    }

    void refresh(TunnelState tunnel) {
        if (!ENABLED) return;
        int nextPort = connectedPort(tunnel);
        if (nextPort != port) {
            boolean manual = stage.getValue() == Stage.CHECKING;
            cancelCheck();
            port = nextPort;
            if (manual) {
                // A manual check can move onto a new tunnel, never silently off one.
                if (port > 0) startCheck(true);
                else stage.setValue(Stage.CHECK_FAILED);
                return;
            }
        }
        if (port == 0 || check != null) return;
        long now = System.currentTimeMillis();
        if (!due(now, prefs.getLong("checked", 0), INTERVAL)
                || !due(now, prefs.getLong("failed", 0), RETRY)) return;
        startCheck(false);
    }

    void checkNow() {
        if (!ENABLED) return;
        stage.setValue(Stage.CHECKING);
        // If an automatic lookup is already on the wire, show its result to the user.
        if (check == null) startCheck(true);
    }

    private void startCheck(boolean manual) {
        check = AppRelease.latest(port, manual)
                .subscribeOn(Schedulers.io())
                .observeOn(AndroidSchedulers.mainThread())
                .subscribe(apk -> {
                    check = null;
                    prefs.edit().remove("failed").putLong("checked", System.currentTimeMillis())
                            .putString("tag", apk.tag)
                            .putInt("version_code", apk.versionCode)
                            .putString("digest", apk.digest).putLong("size", apk.size).apply();
                    bind(apk, stage.getValue() == Stage.CHECKING);
                }, ignored -> {
                    check = null;
                    if (stage.getValue() == Stage.CHECKING) stage.setValue(Stage.CHECK_FAILED);
                    // A blocked manual attempt off the VPN must not delay a connected check.
                    if (port > 0) prefs.edit().putLong("failed", System.currentTimeMillis()).apply();
                });
    }

    boolean shouldPrompt() {
        Stage current = stage.getValue();
        return (current == Stage.AVAILABLE || current == Stage.READY)
                && !release.tag.equals(prefs.getString(promptKey(current), ""));
    }

    private static String promptKey(Stage stage) {
        return stage == Stage.READY ? "install_prompted" : "download_prompted";
    }

    void prompted() {
        prefs.edit().putString(promptKey(stage.getValue()), release.tag).apply();
    }

    void performAction(Context context) {
        Stage current = stage.getValue();
        if (current == Stage.READY) {
            install(context);
            return;
        }
        if (current != Stage.AVAILABLE) return;
        prefs.edit().putString(promptKey(Stage.AVAILABLE), release.tag)
                .remove(promptKey(Stage.READY)).apply();
        try {
            UpdateDownload.enqueue(context, release, port);
            Toast.makeText(context, R.string.update_downloading, Toast.LENGTH_SHORT).show();
        } catch (RuntimeException e) {
            Toast.makeText(context, R.string.update_failed, Toast.LENGTH_LONG).show();
        }
    }

    private void install(Context context) {
        File file = UpdateDownload.verifiedFile(app, release);
        if (file.length() != release.size) {
            stage.setValue(Stage.AVAILABLE);
            Toast.makeText(context, R.string.update_missing, Toast.LENGTH_LONG).show();
            return;
        }
        try {
            Uri uri = FileProvider.getUriForFile(app, app.getPackageName() + ".UpgradeFileProvider", file);
            context.startActivity(new Intent(Intent.ACTION_VIEW)
                    .setDataAndType(uri, UpdateDownload.MIME_TYPE)
                    .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION));
        } catch (RuntimeException e) {
            Toast.makeText(context, R.string.update_install_failed, Toast.LENGTH_LONG).show();
        }
    }

    void close() {
        port = 0;
        cancelCheck();
        // Pausing or rotating the activity isn't a failed network request.
        if (stage.getValue() == Stage.CHECKING) stage.setValue(Stage.CHECK);
    }

    private void cancelCheck() {
        if (check != null) {
            check.dispose();
            check = null;
        }
    }
}
