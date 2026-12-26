package com.psiphon3.psiphonlibrary;

import android.content.Context;
import android.graphics.drawable.Drawable;
import android.text.SpannableStringBuilder;
import android.text.Spanned;
import android.text.TextUtils;
import android.text.format.DateUtils;
import android.text.style.ForegroundColorSpan;
import android.util.TypedValue;

import androidx.annotation.ColorRes;
import androidx.annotation.DrawableRes;
import androidx.annotation.Nullable;
import androidx.appcompat.content.res.AppCompatResources;
import androidx.core.content.ContextCompat;
import androidx.core.graphics.drawable.DrawableCompat;
import androidx.core.text.BidiFormatter;
import androidx.core.text.TextDirectionHeuristicsCompat;

import com.psiphon3.R;

import net.grandcentrix.tray.AppPreferences;

import java.text.NumberFormat;
import java.util.Calendar;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/** Formatting shared by the Servers screen and the home "This server" card. */
public final class ServerUi {
    private ServerUi() {
    }

    /** Forces left-to-right for codes and protocol names inside right-to-left text. */
    public static String ltr(String s) {
        if (TextUtils.isEmpty(s)) {
            return "";
        }
        return BidiFormatter.getInstance().unicodeWrap(s, TextDirectionHeuristicsCompat.LTR, true);
    }

    /** "K7MQ2X" -> "K7MQ-2X", always left-to-right. */
    public static String code(String code) {
        return ltr(ServerHistoryStore.displayCode(code));
    }

    /**
     * The protocols the user's "Connection protocol" setting allows, or null when it
     * doesn't limit them (Auto, or an empty custom list, which the tunnel treats as Auto).
     */
    @Nullable
    public static Set<String> allowedProtocols(Context context) {
        AppPreferences prefs = new AppPreferences(context);
        String selection = prefs.getString(
                context.getString(R.string.protocolSelectionPreference), "auto");
        List<String> custom = CustomTunnelProtocols.parse(prefs.getString(
                context.getString(R.string.customTunnelProtocolsPreference), ""));
        // Only the values TunnelManager turns into LimitTunnelProtocols count as a limit;
        // anything else (Auto, an empty custom list, an unknown or stale value) is no limit.
        boolean limited = "direct".equals(selection) || "cdn_fronting".equals(selection)
                || "conduit".equals(selection)
                || (CustomTunnelProtocols.SELECTION_CUSTOM.equals(selection) && !custom.isEmpty());
        if (!limited) {
            return null;
        }
        return new HashSet<>(CustomTunnelProtocols.protocolsFor(selection, custom));
    }

    /**
     * True when we know which protocols the server supports and none of them is allowed,
     * so the tunnel won't try this server at all. This errs towards "allowed": a server can
     * still go untried for other reasons (an upstream proxy rules out QUIC, port limits),
     * but it is never marked excluded when the tunnel would try it.
     */
    public static boolean isExcludedByProtocols(ServerHistoryStore.Entry e,
                                                @Nullable Set<String> allowed) {
        if (allowed == null || e.supportedProtocols == null) {
            return false;
        }
        for (String p : e.supportedProtocols) {
            if (allowed.contains(p)) {
                return false;
            }
        }
        return true;
    }

    /** Localized digits. */
    public static String number(long n) {
        return NumberFormat.getInstance().format(n);
    }

    /**
     * "Germany · OSSH". The protocol is forced left-to-right and, when {@code highlight},
     * shown in the primary text colour as in the mock-ups.
     */
    public static CharSequence regionAndProtocol(Context context, String region, String protocol,
                                                 boolean highlight) {
        SpannableStringBuilder sb = new SpannableStringBuilder();
        String name = RegionListPreference.getRegionName(context, region);
        if (!TextUtils.isEmpty(name)) {
            sb.append(name);
        }
        if (!TextUtils.isEmpty(protocol)) {
            if (sb.length() > 0) {
                sb.append(" · ");
            }
            int start = sb.length();
            sb.append(ltr(protocol));
            if (highlight) {
                sb.setSpan(new ForegroundColorSpan(ContextCompat.getColor(context, R.color.servers_text)),
                        start, sb.length(), Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
            }
        }
        return sb;
    }

    /**
     * The region's flag. flag_any means "Best performance" elsewhere, so a
     * server in a region without a flag gets a neutral placeholder instead.
     */
    public static int flag(String region) {
        int id = RegionListPreference.getFlagResourceId(region);
        return id == R.drawable.flag_any ? R.drawable.flag_unknown : id;
    }

    /** "just now", "5 min ago", "2 hours ago", "Yesterday", "Mon", "2 weeks ago". */
    public static String relativeTime(Context context, long time) {
        if (time <= 0) {
            return "";
        }
        long now = System.currentTimeMillis();
        long diff = now - time;
        if (diff < DateUtils.MINUTE_IN_MILLIS) {
            return context.getString(R.string.servers_just_now);
        }
        if (diff < DateUtils.DAY_IN_MILLIS) {
            return DateUtils.getRelativeTimeSpanString(time, now, DateUtils.MINUTE_IN_MILLIS,
                    DateUtils.FORMAT_ABBREV_RELATIVE).toString();
        }
        if (isYesterday(time, now)) {
            return DateUtils.getRelativeTimeSpanString(time, now, DateUtils.DAY_IN_MILLIS).toString();
        }
        if (diff < 6 * DateUtils.DAY_IN_MILLIS) {
            return DateUtils.formatDateTime(context, time,
                    DateUtils.FORMAT_SHOW_WEEKDAY | DateUtils.FORMAT_ABBREV_WEEKDAY);
        }
        if (diff < DateUtils.WEEK_IN_MILLIS) {
            return DateUtils.getRelativeTimeSpanString(time, now, DateUtils.DAY_IN_MILLIS,
                    DateUtils.FORMAT_ABBREV_RELATIVE).toString();
        }
        return DateUtils.getRelativeTimeSpanString(time, now, DateUtils.WEEK_IN_MILLIS,
                DateUtils.FORMAT_ABBREV_RELATIVE).toString();
    }

    private static boolean isYesterday(long time, long now) {
        Calendar c = Calendar.getInstance();
        c.setTimeInMillis(now);
        c.add(Calendar.DAY_OF_YEAR, -1);
        int y = c.get(Calendar.YEAR);
        int d = c.get(Calendar.DAY_OF_YEAR);
        c.setTimeInMillis(time);
        return c.get(Calendar.YEAR) == y && c.get(Calendar.DAY_OF_YEAR) == d;
    }

    /** A tinted vector icon sized for use as a compound drawable. */
    @Nullable
    public static Drawable icon(Context context, @DrawableRes int res, @ColorRes int color, int sizeDp) {
        Drawable d = AppCompatResources.getDrawable(context, res);
        if (d == null) {
            return null;
        }
        d = DrawableCompat.wrap(d.mutate());
        DrawableCompat.setTint(d, ContextCompat.getColor(context, color));
        int px = dp(context, sizeDp);
        d.setBounds(0, 0, px, px);
        return d;
    }

    public static int dp(Context context, float dp) {
        return Math.round(TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, dp,
                context.getResources().getDisplayMetrics()));
    }
}
