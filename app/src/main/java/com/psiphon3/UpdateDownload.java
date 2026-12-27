package com.psiphon3;

import android.content.ContentResolver;
import android.content.ContentValues;
import android.content.Context;
import android.content.pm.PackageInfo;
import android.content.pm.PackageManager;
import android.content.pm.Signature;
import android.net.Uri;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.provider.MediaStore;
import android.widget.Toast;

import androidx.annotation.NonNull;
import androidx.annotation.RequiresApi;
import androidx.work.Data;
import androidx.work.ExistingWorkPolicy;
import androidx.work.OneTimeWorkRequest;
import androidx.work.WorkManager;
import androidx.work.Worker;
import androidx.work.WorkerParameters;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.util.Arrays;
import java.util.HashSet;

/** Only an explicit download tap enqueues work. Installation always requires a separate tap. */
public final class UpdateDownload extends Worker {
    static final String MIME_TYPE = "application/vnd.android.package-archive";

    // The installer only receives the verified private copy, never a mutable public download.
    static File verifiedFile(Context context, AppRelease apk) {
        return new File(new File(context.getCacheDir(), "app-updates"), apk.digest.substring(7) + ".apk");
    }

    static String workName(AppRelease apk) {
        return "download-" + apk.tag;
    }

    static void enqueue(Context context, AppRelease apk, int proxyPort) {
        Data data = new Data.Builder()
                .putString("tag", apk.tag)
                .putInt("version_code", apk.versionCode)
                .putString("digest", apk.digest)
                .putLong("size", apk.size)
                .putInt("port", proxyPort)
                .build();
        OneTimeWorkRequest request = new OneTimeWorkRequest.Builder(UpdateDownload.class)
                .setInputData(data).build();
        WorkManager.getInstance(context).enqueueUniqueWork(workName(apk), ExistingWorkPolicy.KEEP, request);
    }

    public UpdateDownload(@NonNull Context context, @NonNull WorkerParameters params) {
        super(context, params);
    }

    @NonNull
    @Override
    public Result doWork() {
        Data data = getInputData();
        AppRelease apk = AppRelease.create(data.getString("tag"), data.getInt("version_code", 0),
                data.getString("digest"), data.getLong("size", 0));
        if (apk == null || !apk.newerThan(BuildConfig.VERSION_NAME, BuildConfig.VERSION_CODE)) {
            return Result.failure();
        }
        try {
            return save(apk, data.getInt("port", -1));
        } catch (IOException | RuntimeException e) {
            return failed(R.string.update_failed);
        }
    }

    private Result failed(int message) {
        new Handler(Looper.getMainLooper()).post(() ->
                Toast.makeText(getApplicationContext(), message, Toast.LENGTH_LONG).show());
        return Result.failure();
    }

    private Result save(AppRelease apk, int port) throws IOException {
        Context context = getApplicationContext();
        File target = verifiedFile(context, apk);
        File directory = target.getParentFile();
        if (directory == null || (!directory.isDirectory() && !directory.mkdirs())) {
            throw new IOException("Cache unavailable");
        }
        File temp = File.createTempFile("download", ".apk", directory);
        try {
            try (FileOutputStream out = new FileOutputStream(temp)) {
                apk.download(out, port);
            }
            if (!isCompatible(context, apk, temp)) return failed(R.string.update_incompatible);
            if (isStopped()) throw new IOException("Download cancelled");
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) publishDownload(apk, temp);
            if (!temp.renameTo(target)) throw new IOException("Could not finalize update");
            return Result.success();
        } finally {
            if (temp.exists()) temp.delete();
        }
    }

    // The checksum and the APK come from the same repository. Also check the installed
    // app's signing identity before exposing either copy of the download.
    @SuppressWarnings("deprecation")
    private static boolean isCompatible(Context context, AppRelease apk, File file) {
        PackageManager pm = context.getPackageManager();
        int flags = Build.VERSION.SDK_INT >= Build.VERSION_CODES.P
                ? PackageManager.GET_SIGNING_CERTIFICATES : PackageManager.GET_SIGNATURES;
        PackageInfo candidate = pm.getPackageArchiveInfo(file.getPath(), flags);
        if (candidate == null || !context.getPackageName().equals(candidate.packageName)
                || !apk.version.equals(candidate.versionName)) return false;
        PackageInfo installed;
        try {
            installed = pm.getPackageInfo(context.getPackageName(), flags);
        } catch (PackageManager.NameNotFoundException e) {
            return false;
        }
        long code = Build.VERSION.SDK_INT >= Build.VERSION_CODES.P
                ? candidate.getLongVersionCode() : candidate.versionCode;
        if (code <= BuildConfig.VERSION_CODE || (apk.versionCode != 0 && code != apk.versionCode)) return false;
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            if (installed.signingInfo == null || candidate.signingInfo == null) return false;
            Signature[] current = installed.signingInfo.getApkContentsSigners();
            if (installed.signingInfo.hasMultipleSigners() || candidate.signingInfo.hasMultipleSigners()) {
                return sameSigners(current, candidate.signingInfo.getApkContentsSigners());
            }
            // For a rotated key, the candidate must prove descent from the installed signer.
            Signature[] history = candidate.signingInfo.getSigningCertificateHistory();
            return current != null && current.length == 1 && history != null
                    && Arrays.asList(history).contains(current[0]);
        }
        return sameSigners(installed.signatures, candidate.signatures);
    }

    private static boolean sameSigners(Signature[] installed, Signature[] candidate) {
        return installed != null && installed.length > 0 && candidate != null
                && new HashSet<>(Arrays.asList(installed)).equals(new HashSet<>(Arrays.asList(candidate)));
    }

    @RequiresApi(Build.VERSION_CODES.Q)
    private void publishDownload(AppRelease apk, File file) throws IOException {
        ContentResolver resolver = getApplicationContext().getContentResolver();
        ContentValues values = new ContentValues();
        values.put(MediaStore.Downloads.DISPLAY_NAME, apk.filename);
        values.put(MediaStore.Downloads.MIME_TYPE, MIME_TYPE);
        values.put(MediaStore.Downloads.IS_PENDING, 1);
        Uri uri = resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values);
        if (uri == null) throw new IOException("Could not create download");
        try {
            try (FileInputStream in = new FileInputStream(file);
                 OutputStream out = resolver.openOutputStream(uri)) {
                if (out == null) throw new IOException("Could not write download");
                byte[] buffer = new byte[32768];
                int count;
                while ((count = in.read(buffer)) != -1) out.write(buffer, 0, count);
            }
            values.clear();
            values.put(MediaStore.Downloads.IS_PENDING, 0);
            if (isStopped() || resolver.update(uri, values, null, null) != 1) {
                throw new IOException("Download not published");
            }
        } catch (IOException | RuntimeException e) {
            resolver.delete(uri, null, null);
            throw e;
        }
    }
}
