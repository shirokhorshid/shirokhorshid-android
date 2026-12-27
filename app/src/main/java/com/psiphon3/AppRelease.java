package com.psiphon3;

import androidx.annotation.Nullable;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.net.Proxy;
import java.net.URL;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.GregorianCalendar;
import java.util.TimeZone;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import javax.net.ssl.HttpsURLConnection;

import io.reactivex.Single;

/** The GitHub release format produced by .github/workflows/build.yml. */
final class AppRelease {
    private static final String REPO = "shirokhorshid/shirokhorshid-android";
    private static final String LATEST = "https://api.github.com/repos/" + REPO + "/releases/latest";
    private static final Pattern VERSION_CODE = Pattern.compile("<!-- android-version-code=([0-9]+) -->");
    private static final Pattern TAG = Pattern.compile("v(20[0-9]{2}\\.[0-9]{2}\\.[0-9]{2})-[a-f0-9]{7}");
    private static final long MAX_APK_BYTES = 256L * 1024 * 1024;

    final String tag;
    final String version;
    final int versionCode;
    final String filename;
    final String url;
    final String digest;
    final long size;

    private AppRelease(String tag, String version, int versionCode, String digest, long size) {
        this.tag = tag;
        this.version = version;
        this.versionCode = versionCode;
        this.digest = digest;
        this.size = size;
        filename = "ShirOKhorshid-" + version + ".apk";
        url = "https://github.com/" + REPO + "/releases/download/" + tag + "/" + filename;
    }

    @Nullable
    static AppRelease create(@Nullable String tag, int versionCode, @Nullable String digest, long size) {
        if (tag == null || digest == null || versionCode < 0) return null;
        Matcher match = TAG.matcher(tag);
        if (!match.matches() || !digest.matches("sha256:[0-9a-f]{64}")
                || size <= 0 || size > MAX_APK_BYTES) return null;
        String version = match.group(1);
        GregorianCalendar date = new GregorianCalendar(TimeZone.getTimeZone("UTC"));
        date.setLenient(false);
        date.clear();
        date.set(Integer.parseInt(version.substring(0, 4)),
                Integer.parseInt(version.substring(5, 7)) - 1, Integer.parseInt(version.substring(8)));
        try {
            date.getTimeInMillis();
        } catch (IllegalArgumentException invalidDate) {
            return null;
        }
        return new AppRelease(tag, version, versionCode, digest, size);
    }

    // The published APK cannot upgrade a separately packaged variant or a local counter build.
    static boolean supportsUpdates(String packageName, String installed) {
        return "com.shirokhorshid.vpn".equals(packageName)
                && installed.matches("20[0-9]{2}\\.[0-9]{2}\\.[0-9]{2}");
    }

    boolean newerThan(String installed, int installedCode) {
        if (!supportsUpdates(BuildConfig.APPLICATION_ID, installed)) return false;
        int byDate = version.compareTo(installed);
        // Older GitHub releases only provide a date. Never guess the order of their SHA suffixes.
        return versionCode == 0 ? byDate > 0 : byDate >= 0 && versionCode > installedCode;
    }

    static AppRelease parse(String json) throws JSONException {
        JSONObject release = new JSONObject(json);
        if (release.getBoolean("draft") || release.getBoolean("prerelease")) {
            throw new JSONException("Not a stable release");
        }
        String tag = release.getString("tag_name");
        int code = 0;
        Matcher metadata = VERSION_CODE.matcher(release.optString("body"));
        if (metadata.find()) {
            try {
                code = Integer.parseInt(metadata.group(1));
            } catch (NumberFormatException e) {
                throw new JSONException("Invalid Android version code");
            }
            if (code == 0) throw new JSONException("Invalid Android version code");
        }
        JSONArray assets = release.getJSONArray("assets");
        for (int i = 0; i < assets.length(); i++) {
            JSONObject asset = assets.getJSONObject(i);
            AppRelease apk = create(tag, code, asset.optString("digest"), asset.optLong("size"));
            if (apk != null && apk.filename.equals(asset.optString("name"))
                    && "uploaded".equals(asset.optString("state"))
                    && apk.url.equals(asset.optString("browser_download_url"))) return apk;
        }
        throw new JSONException("No matching release APK");
    }

    static Single<AppRelease> latest(int proxyPort, boolean manual) {
        if (!manual && proxyPort == 0) {
            return Single.error(new IOException("Automatic checks require a connected tunnel"));
        }
        return Single.create(emitter -> {
            HttpsURLConnection connection = open(new URL(LATEST), proxyPort);
            emitter.setCancellable(connection::disconnect);
            if (emitter.isDisposed()) return;
            connection.setRequestProperty("Accept", "application/vnd.github+json");
            try {
                emitter.onSuccess(readRelease(connection));
            } catch (IOException | JSONException error) {
                emitter.tryOnError(error);
            }
        });
    }

    private static AppRelease readRelease(HttpsURLConnection connection) throws IOException, JSONException {
        if (connection.getResponseCode() != 200) throw new IOException("Release unavailable");
        try (InputStream input = connection.getInputStream()) {
            ByteArrayOutputStream result = new ByteArrayOutputStream();
            byte[] buffer = new byte[8192];
            int count;
            while ((count = input.read(buffer)) != -1) {
                if (result.size() + count > 512 * 1024) throw new IOException("Release too large");
                result.write(buffer, 0, count);
            }
            return parse(result.toString("UTF-8"));
        }
    }

    private static HttpsURLConnection open(URL url, int proxyPort) throws IOException {
        // Zero is an explicit user action while disconnected. Never fall back to a
        // direct request if the selected tunnel fails, including on APK redirects.
        if (proxyPort < 0 || proxyPort > 65535) throw new IOException("Invalid tunnel port");
        HttpsURLConnection connection = (HttpsURLConnection) (proxyPort == 0
                ? url.openConnection()
                : url.openConnection(new Proxy(Proxy.Type.HTTP, new InetSocketAddress("127.0.0.1", proxyPort))));
        connection.setInstanceFollowRedirects(false);
        connection.setConnectTimeout(15000);
        connection.setReadTimeout(30000);
        connection.setRequestProperty("User-Agent", "ShirOKhorshid-Android");
        return connection;
    }

    void download(OutputStream output, int proxyPort) throws IOException {
        HttpsURLConnection connection = open(new URL(url), proxyPort);
        try {
            int status = connection.getResponseCode();
            if (status == 302) {
                String location = connection.getHeaderField("Location");
                if (location == null || !location.startsWith("https://release-assets.githubusercontent.com/")) {
                    throw new IOException("Unexpected APK redirect");
                }
                connection.disconnect();
                connection = open(new URL(location), proxyPort);
                status = connection.getResponseCode();
            }
            if (status != 200) throw new IOException("APK unavailable");
            try (InputStream input = connection.getInputStream()) {
                copyVerified(input, output);
            }
        } finally {
            connection.disconnect();
        }
    }

    void copyVerified(InputStream input, OutputStream output) throws IOException {
        MessageDigest sha;
        try {
            sha = MessageDigest.getInstance("SHA-256");
        } catch (NoSuchAlgorithmException e) {
            throw new IOException(e);
        }
        byte[] buffer = new byte[32768];
        long total = 0;
        int count;
        while ((count = input.read(buffer)) != -1) {
            total += count;
            if (total > size || Thread.currentThread().isInterrupted()) throw new IOException("Invalid transfer");
            sha.update(buffer, 0, count);
            output.write(buffer, 0, count);
        }
        StringBuilder actual = new StringBuilder("sha256:");
        for (byte b : sha.digest()) {
            actual.append(Character.forDigit((b & 255) >>> 4, 16)).append(Character.forDigit(b & 15, 16));
        }
        if (total != size || !digest.contentEquals(actual)) throw new IOException("Invalid release APK");
    }
}
