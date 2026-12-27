package com.psiphon3;

import org.json.JSONException;
import org.junit.Test;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;

import static com.psiphon3.TunnelState.ConnectionData.NetworkConnectionState.CONNECTED;
import static com.psiphon3.TunnelState.ConnectionData.NetworkConnectionState.CONNECTING;
import static com.psiphon3.TunnelState.ConnectionData.NetworkConnectionState.WAITING_FOR_NETWORK;
import static org.junit.Assert.*;

public class AppReleaseTest {
    private static final String DIGEST = "sha256:ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad";
    private static final String TAG = "v2026.10.14-2c71930";
    private static final String APK = "ShirOKhorshid-2026.10.14.apk";
    private static final String URL = "https://github.com/shirokhorshid/shirokhorshid-android/releases/download/"
            + TAG + "/" + APK;
    private static final String JSON = "{\"tag_name\":\"" + TAG + "\",\"draft\":false,\"prerelease\":false,"
            + "\"assets\":[{\"name\":\"notes\"},{\"state\":\"uploaded\",\"size\":3,\"name\":\"" + APK
            + "\",\"digest\":\"" + DIGEST + "\",\"browser_download_url\":\"" + URL + "\"}]}";

    @Test public void acceptsOnlyNewerPublishedVersions() throws Exception {
        AppRelease apk = AppRelease.parse(JSON);
        assertEquals(URL, apk.url);
        assertTrue(apk.newerThan("2026.09.30", 2026093001));
        assertTrue(apk.newerThan("2025.12.31", 2025123101));
        assertFalse(apk.newerThan("2026.10.14", 2026101401));
        assertFalse(apk.newerThan("2026.10.15", 2026101501));
        assertFalse(apk.newerThan("1", 1));
        assertFalse(apk.newerThan("453", 453));
    }

    @Test public void distinguishesSameDayReleasesByAndroidVersionCode() throws Exception {
        String metadata = "\"body\":\"<!-- android-version-code=2026101426 -->\",";
        AppRelease apk = AppRelease.parse("{" + metadata + JSON.substring(1));
        assertEquals(2026101426, apk.versionCode);
        assertTrue(apk.newerThan("2026.10.14", 2026101425));
        assertFalse(apk.newerThan("2026.10.14", 2026101426));
        assertFalse(apk.newerThan("2026.10.14", 2026101427));
        assertFalse(apk.newerThan("2026.10.13", 2026101427));
        assertFalse(apk.newerThan("2026.10.15", 2026101425));
    }

    @Test public void skipsIncompatibleAppVariants() {
        assertTrue(AppRelease.supportsUpdates("com.shirokhorshid.vpn", "2026.01.01"));
        assertFalse(AppRelease.supportsUpdates("com.shirokhorshid.vpn.review", "2026.01.01"));
        assertFalse(AppRelease.supportsUpdates("com.shirokhorshid.vpn", "1"));
    }

    @Test public void rejectsDraftsWrongAssetsAndUntrustedUrls() {
        for (String json : new String[] {
                "{\"body\":\"<!-- android-version-code=9999999999 -->\"," + JSON.substring(1),
                "{\"body\":\"<!-- android-version-code=0 -->\"," + JSON.substring(1),
                JSON.replace("draft\":false", "draft\":true"),
                JSON.replace("prerelease\":false", "prerelease\":true"),
                JSON.replace("uploaded", "pending"),
                JSON.replace(URL, "https://example.org/" + APK),
                JSON.replace(APK, "other.apk"),
                JSON.replace(DIGEST, "sha256:bad"),
                JSON.replace("10.14", "02.30"),
                JSON.replace(TAG, TAG + "/.."),
                JSON.replace("size\":3", "size\":0"),
                JSON.replace("size\":3", "size\":999999999")
        }) {
            try {
                AppRelease.parse(json);
                fail(json);
            } catch (JSONException expected) {
                // No eligible release.
            }
        }
    }

    @Test public void checksSizeAndDigestBeforePublishing() throws Exception {
        AppRelease apk = AppRelease.parse(JSON);
        ByteArrayOutputStream output = new ByteArrayOutputStream();
        apk.copyVerified(new ByteArrayInputStream("abc".getBytes("UTF-8")), output);
        assertEquals("abc", output.toString("UTF-8"));
        for (String bad : new String[]{"ab", "abd", "abcd"}) {
            try {
                apk.copyVerified(new ByteArrayInputStream(bad.getBytes("UTF-8")), new ByteArrayOutputStream());
                fail(bad);
            } catch (IOException expected) {
                // Truncated, corrupt or oversized.
            }
        }
    }

    @Test public void throttlesRepeatedChecksAndRecoversFromClockChanges() {
        assertTrue(AppUpdates.due(100, 0, 200));
        assertFalse(AppUpdates.due(100, 99, 10));
        assertTrue(AppUpdates.due(100, 90, 10));
        assertTrue(AppUpdates.due(80, 90, 10));
    }

    @Test public void automaticChecksRequireAConnectedTunnelAndAValidPort() {
        assertEquals(0, AppUpdates.connectedPort(null));
        assertEquals(0, AppUpdates.connectedPort(TunnelState.unknown()));
        assertEquals(0, AppUpdates.connectedPort(TunnelState.stopped()));
        TunnelState.ConnectionData.Builder data = TunnelState.ConnectionData.builder().setHttpPort(8181);
        assertEquals(0, AppUpdates.connectedPort(TunnelState.running(data.setNetworkConnectionState(CONNECTING).build())));
        assertEquals(0, AppUpdates.connectedPort(TunnelState.running(data.setNetworkConnectionState(WAITING_FOR_NETWORK).build())));
        data.setNetworkConnectionState(CONNECTED);
        assertEquals(8181, AppUpdates.connectedPort(TunnelState.running(data.build())));
        for (int port : new int[]{0, -1, 65536}) {
            assertEquals(0, AppUpdates.connectedPort(TunnelState.running(data.setHttpPort(port).build())));
        }
        AppRelease.latest(0, false).test().assertError(IOException.class);
    }
}
