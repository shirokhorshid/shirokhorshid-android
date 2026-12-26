package com.psiphon3;

import android.content.ClipData;
import android.content.ContentResolver;
import android.content.ContentValues;
import android.content.Context;
import android.content.Intent;
import android.graphics.Bitmap;
import android.net.Uri;
import android.os.Build;
import android.os.Environment;
import android.provider.MediaStore;
import android.view.View;
import android.view.Window;
import android.widget.Toast;

import androidx.annotation.Nullable;
import androidx.annotation.RequiresApi;
import androidx.appcompat.app.AppCompatDialog;
import androidx.core.content.FileProvider;
import androidx.core.view.ViewCompat;

import com.google.android.material.imageview.ShapeableImageView;
import com.psiphon3.psiphonlibrary.DataTransferStats;
import com.psiphon3.psiphonlibrary.RegionListPreference;
import com.psiphon3.psiphonlibrary.ServerHistoryStore;

import net.grandcentrix.tray.core.OnTrayPreferenceChangeListener;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.util.UUID;
import java.util.concurrent.TimeUnit;

import io.reactivex.Completable;
import io.reactivex.Single;
import io.reactivex.android.schedulers.AndroidSchedulers;
import io.reactivex.disposables.SerialDisposable;
import io.reactivex.schedulers.Schedulers;

/** Activity-scoped sharing. An image is written only after the user approves the preview. */
final class StatsShare {
    static final String HOST = "shirokhorshid.app";
    private static final String FILE_NAME = "Shir-o-Khorshid.png";
    private static final long TTL = TimeUnit.HOURS.toMillis(1);
    private final SerialDisposable work = new SerialDisposable();
    private AppCompatDialog dialog;
    private boolean busy;
    private ServerHistoryStore activeStore;
    private final OnTrayPreferenceChangeListener routeListener = items -> readRoute();
    private String country;
    private String protocol;
    private ShareableStats completed;

    void cleanCache(Context context) {
        File cache = new File(context.getCacheDir(), "shared-stats");
        Schedulers.io().scheduleDirect(() -> cleanExpired(cache));
    }

    // The connected state and server notice arrive independently. Keep just the two
    // public route fields, including when the notice follows the connected state.
    void onTunnelState(Context context, TunnelState state) {
        if (state.isRunning()) completed = null;
        if (state.isRunning() && state.connectionData().isConnected()) {
            if (activeStore == null) {
                activeStore = new ServerHistoryStore(context);
                activeStore.registerListener(routeListener);
            }
            readRoute();
        } else if (activeStore != null) {
            // Stop first emits UNKNOWN, then STOPPED. Freeze the route and counters together
            // on the first transition, before the service clears its current server.
            if (!state.isRunning()) completed = snapshot(false);
            stopObserving();
        }
    }

    private boolean readRoute() {
        if (activeStore == null) return false;
        ServerHistoryStore.Current current = activeStore.getCurrent();
        if (current == null) return false;
        country = current.region;
        protocol = current.protocol;
        return true;
    }

    private void stopObserving() {
        if (activeStore != null) {
            activeStore.unregisterListener(routeListener);
            activeStore = null;
            country = protocol = null;
        }
    }

    @Nullable
    private ShareableStats snapshot(boolean live) {
        DataTransferStats.DataTransferStatsForUI transfer = DataTransferStats.getDataTransferStatsForUI();
        return ShareableStats.create(country, protocol,
                transfer.getTotalBytesReceived(), transfer.getTotalBytesSent(),
                live ? transfer.getElapsedTime() : transfer.getSampleDuration());
    }

    void preview(MainActivity activity) {
        if (busy || dialog != null) return;
        ShareableStats stats = readRoute() ? snapshot(true) : completed;
        if (stats == null) {
            Toast.makeText(activity, R.string.share_stats_unavailable, Toast.LENGTH_SHORT).show();
            return;
        }
        boolean rtl = ViewCompat.getLayoutDirection(activity.getWindow().getDecorView())
                == ViewCompat.LAYOUT_DIRECTION_RTL;
        busy = true;
        work.set(Single.fromCallable(() -> new StatsShareImage(activity, rtl).render(stats))
                .subscribeOn(Schedulers.computation())
                .observeOn(AndroidSchedulers.mainThread())
                .subscribe(bitmap -> {
                    busy = false;
                    if (activity.isFinishing()) return;
                    showPreview(activity, stats, bitmap);
                }, error -> failed(activity)));
    }

    private void showPreview(MainActivity activity, ShareableStats stats, Bitmap bitmap) {
        AppCompatDialog previewDialog = new AppCompatDialog(activity, R.style.ThemeOverlay_Psiphon_Dialog);
        previewDialog.supportRequestWindowFeature(Window.FEATURE_NO_TITLE);
        previewDialog.setContentView(R.layout.stats_share_preview);
        previewDialog.setCanceledOnTouchOutside(true);
        previewDialog.setOnDismissListener(d -> dialog = null);
        ShapeableImageView preview = previewDialog.findViewById(R.id.stats_preview_image);
        float radius = 24 * activity.getResources().getDisplayMetrics().density;
        preview.setShapeAppearanceModel(preview.getShapeAppearanceModel().toBuilder()
                .setTopLeftCornerSize(radius).setTopRightCornerSize(radius).build());
        preview.setImageBitmap(bitmap);
        preview.setContentDescription(activity.getString(R.string.share_stats_description,
                activity.getString(R.string.app_name) + " "
                        + activity.getString(R.string.client_version, BuildConfig.VERSION_NAME),
                RegionListPreference.getRegionName(activity, stats.country),
                stats.protocol, stats.received, stats.sent, stats.duration(activity)) + ". " + HOST);

        previewDialog.findViewById(R.id.stats_preview_share).setOnClickListener(v -> {
            previewDialog.dismiss();
            share(activity, bitmap);
        });
        View saveButton = previewDialog.findViewById(R.id.stats_preview_save);
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.KITKAT) {
            saveButton.setVisibility(View.GONE);
        } else {
            saveButton.setOnClickListener(v -> {
                previewDialog.dismiss();
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    save(activity, bitmap, null);
                } else {
                    activity.chooseStatsImageDestination(bitmap, FILE_NAME);
                }
            });
        }
        dialog = previewDialog;
        dialog.show();
    }

    // Android 10+ lets us add to Pictures without any storage permission. On Android
    // 4.4–9 the system document picker grants write access to a single destination.
    void save(Context context, Bitmap image, @Nullable Uri destination) {
        busy = true;
        Context app = context.getApplicationContext();
        work.set(Completable.fromAction(() -> {
            ContentResolver resolver = app.getContentResolver();
            if (destination != null) {
                writePng(image, resolver.openOutputStream(destination));
            } else if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                saveToPictures(resolver, image);
            } else {
                throw new IOException("Missing image destination");
            }
        }).subscribeOn(Schedulers.io())
                .observeOn(AndroidSchedulers.mainThread())
                .subscribe(() -> {
                    busy = false;
                    Toast.makeText(context, destination == null
                            ? R.string.stats_image_in_pictures : R.string.stats_image_saved,
                            Toast.LENGTH_SHORT).show();
                }, error -> {
                    busy = false;
                    Toast.makeText(context, R.string.stats_image_save_failed, Toast.LENGTH_SHORT).show();
                }));
    }

    @RequiresApi(Build.VERSION_CODES.Q)
    private static void saveToPictures(ContentResolver resolver, Bitmap image) throws IOException {
        ContentValues values = new ContentValues();
        values.put(MediaStore.Images.Media.DISPLAY_NAME, FILE_NAME);
        values.put(MediaStore.Images.Media.MIME_TYPE, "image/png");
        values.put(MediaStore.Images.Media.RELATIVE_PATH, Environment.DIRECTORY_PICTURES + "/Shir o Khorshid");
        values.put(MediaStore.Images.Media.IS_PENDING, 1);
        Uri uri = resolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values);
        if (uri == null) throw new IOException("Cannot create image");
        boolean published = false;
        try {
            writePng(image, resolver.openOutputStream(uri));
            values.clear();
            values.put(MediaStore.Images.Media.IS_PENDING, 0);
            if (resolver.update(uri, values, null, null) != 1) throw new IOException("Cannot publish image");
            published = true;
        } finally {
            if (!published) resolver.delete(uri, null, null);
        }
    }

    private static void writePng(Bitmap image, @Nullable OutputStream stream) throws IOException {
        if (stream == null) throw new IOException("Cannot open image");
        try (OutputStream output = stream) {
            if (!image.compress(Bitmap.CompressFormat.PNG, 100, output)) {
                throw new IOException("Cannot encode image");
            }
        }
    }

    private void share(MainActivity activity, Bitmap image) {
        busy = true;
        Context app = activity.getApplicationContext();
        work.set(Single.fromCallable(() -> writeImage(app, image))
                .subscribeOn(Schedulers.io())
                .observeOn(AndroidSchedulers.mainThread())
                .subscribe(uri -> {
                    busy = false;
                    if (activity.isFinishing()) return;
                    Intent send = new Intent(Intent.ACTION_SEND)
                            .setType("image/png")
                            .putExtra(Intent.EXTRA_STREAM, uri)
                            .putExtra(Intent.EXTRA_TEXT, "https://" + HOST)
                            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.JELLY_BEAN) {
                        send.setClipData(ClipData.newUri(activity.getContentResolver(), FILE_NAME, uri));
                    }
                    try {
                        activity.startActivity(Intent.createChooser(send, activity.getString(R.string.share_stats)));
                    } catch (android.content.ActivityNotFoundException | SecurityException e) {
                        failed(activity);
                    }
                }, error -> failed(activity)));
    }

    private static Uri writeImage(Context context, Bitmap image) throws IOException {
        File cache = new File(context.getCacheDir(), "shared-stats");
        // A grant for an older share must never grant access to a newer image.
        File directory = new File(cache, UUID.randomUUID().toString());
        if (!directory.mkdirs()) throw new IOException("Cannot create image cache");
        File file = new File(directory, FILE_NAME);
        try {
            writePng(image, new FileOutputStream(file));
            Uri uri = FileProvider.getUriForFile(context, context.getPackageName() + ".UpgradeFileProvider", file);
            Schedulers.io().scheduleDirect(() -> removeImage(directory), TTL, TimeUnit.MILLISECONDS);
            return uri;
        } catch (IOException | RuntimeException e) {
            removeImage(directory);
            throw e;
        }
    }

    // Also clean up after a process restart, when the delayed task did not run.
    private static void cleanExpired(File cache) {
        File[] directories = cache.listFiles();
        if (directories == null) return;
        long cutoff = System.currentTimeMillis() - TTL;
        for (File directory : directories) {
            if (directory.lastModified() < cutoff) removeImage(directory);
        }
    }

    private static void removeImage(File directory) {
        File image = new File(directory, FILE_NAME);
        if (!image.exists() || image.delete()) directory.delete();
    }

    private void failed(Context context) {
        busy = false;
        Toast.makeText(context, R.string.share_stats_failed, Toast.LENGTH_SHORT).show();
    }

    void close() {
        stopObserving();
        work.dispose();
        if (dialog != null) dialog.dismiss();
    }
}
