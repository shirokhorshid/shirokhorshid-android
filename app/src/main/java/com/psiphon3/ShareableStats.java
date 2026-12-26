package com.psiphon3;

import android.content.Context;

import androidx.annotation.Nullable;

import com.psiphon3.psiphonlibrary.CustomTunnelProtocols;

import java.util.Arrays;
import java.util.Locale;
import java.util.concurrent.TimeUnit;

/** Only these five fields may reach the image renderer. No identifiers or timestamps. */
final class ShareableStats {
    final String country;
    final String protocol;
    final String received;
    final String sent;
    final long minutes;

    private ShareableStats(String country, String protocol, long received, long sent, long durationMillis) {
        this.country = country;
        this.protocol = protocol;
        this.received = approximateSize(received);
        this.sent = approximateSize(sent);
        this.minutes = TimeUnit.MILLISECONDS.toMinutes(durationMillis);
    }

    @Nullable
    static ShareableStats create(String country, String protocol, long received, long sent, long durationMillis) {
        // Never use a raw tunnel notice, client region or selected region as a fallback.
        if (!Arrays.asList(Locale.getISOCountries()).contains(country)
                || !CustomTunnelProtocols.isKnown(protocol) || received < 0 || sent < 0 || durationMillis < 0) {
            return null;
        }
        return new ShareableStats(country, protocol, received, sent, durationMillis);
    }

    String duration(Context context) {
        if (minutes == 0) return context.getString(R.string.stats_under_minute);
        if (minutes < 60) return context.getString(R.string.home_duration_min, minutes);
        return context.getString(R.string.home_duration_h_min, minutes / 60, minutes % 60);
    }

    /** One significant digit keeps the exact traffic counters out of the shared image. */
    static String approximateSize(long bytes) {
        if (bytes == 0) return "0 B";
        if (bytes < 1024) return "< 1 KiB";
        double size = bytes;
        int exponent = 0;
        while (size >= 1024) {
            size /= 1024;
            exponent++;
        }
        int step = size >= 100 ? 100 : size >= 10 ? 10 : 1;
        return "≈ " + Math.round(size / step) * step + " " + "KMGTPE".charAt(exponent - 1) + "iB";
    }
}
