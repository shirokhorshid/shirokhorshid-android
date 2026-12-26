package com.psiphon3;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.LinearGradient;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.RadialGradient;
import android.graphics.RectF;
import android.graphics.Shader;
import android.graphics.Typeface;
import android.graphics.drawable.Drawable;

import androidx.appcompat.content.res.AppCompatResources;
import androidx.core.content.ContextCompat;

import com.psiphon3.psiphonlibrary.RegionListPreference;

/** Draw from the allowlisted fields only. Never capture a screen or the user's chosen icon. */
final class StatsShareImage {
    private static final int WIDTH = 1440;
    private static final int HEIGHT = 840;
    private static final Typeface MEDIUM = Typeface.create("sans-serif-medium", Typeface.NORMAL);
    private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Context context;
    private final boolean rtl;
    private final int gold, primary, muted;

    StatsShareImage(Context context, boolean rtl) {
        this.context = context;
        this.rtl = rtl;
        gold = color(R.color.home_gold);
        primary = color(R.color.home_text);
        muted = color(R.color.home_text2);
    }

    Bitmap render(ShareableStats stats) {
        Bitmap image = Bitmap.createBitmap(WIDTH, HEIGHT, Bitmap.Config.ARGB_8888);
        Canvas canvas = new Canvas(image);
        canvas.drawColor(color(R.color.home_bg));
        emblem(canvas, x(1114), 300);

        int titleWidth = text(canvas, context.getString(R.string.app_name), 86, 137, 68, 480, gold, MEDIUM);
        text(canvas, "v" + BuildConfig.VERSION_NAME, 86 + titleWidth + 24, 137, 40, 240, muted, MEDIUM);
        label(canvas, R.string.share_stats_via, 86, 252, 42, 745, muted, Typeface.DEFAULT);
        country(canvas, stats.country);
        label(canvas, R.string.share_stats_protocol, 86, 464, 38, 740, muted, Typeface.DEFAULT);
        text(canvas, stats.protocol, 86, 531, 51, 742, primary, MEDIUM);

        paint.setShader(new LinearGradient(0, 600, 0, HEIGHT, color(R.color.home_s1),
                color(R.color.home_nav_bg), Shader.TileMode.CLAMP));
        canvas.drawRect(0, 600, WIDTH, HEIGHT, paint);
        paint.setShader(null);
        paint.setColor(color(R.color.home_hairline));
        canvas.drawRect(0, 600, WIDTH, 602, paint);
        for (int divider : new int[]{326, 600, 925}) {
            canvas.drawRect(x(divider) - 1, 666, x(divider) + 1, 773, paint);
        }
        metric(canvas, 64, R.string.label_received, stats.received, gold, "↓");
        metric(canvas, 365, R.string.label_sent, stats.sent, color(R.color.stats_sent_line), "↑");
        label(canvas, R.string.stats_duration, 639, 696, 39, 249, muted, Typeface.DEFAULT);
        text(canvas, stats.duration(context), 639, 777, 52, 249, primary, MEDIUM);
        label(canvas, R.string.share_stats_download, 964, 696, 39, 416, muted, Typeface.DEFAULT);
        text(canvas, StatsShare.HOST, 964, 777, 48, 416, gold, MEDIUM);
        return image;
    }

    private void country(Canvas canvas, String country) {
        int flagId = RegionListPreference.getFlagResourceId(country);
        Drawable flag = flagId == R.drawable.flag_any ? null : AppCompatResources.getDrawable(context, flagId);
        int left = 86;
        if (flag != null) {
            int start = rtl ? WIDTH - left - 112 : left;
            RectF bounds = new RectF(start, 292, start + 112, 372);
            Path clip = new Path();
            clip.addRoundRect(bounds, 12, 12, Path.Direction.CW);
            canvas.save();
            canvas.clipPath(clip);
            flag.setBounds(start, 292, start + 112, 372);
            flag.draw(canvas);
            canvas.restore();
            left += 144;
        }
        text(canvas, RegionListPreference.getRegionName(context, country),
                left, 365, 91, 836 - left, primary, Typeface.DEFAULT_BOLD);
    }

    // Mirror the placement in Persian while keeping the artwork facing the same way.
    private void emblem(Canvas canvas, int cx, int cy) {
        paint.setShader(new RadialGradient(cx, cy, 690, color(R.color.home_gold_bg),
                color(R.color.home_clear), Shader.TileMode.CLAMP));
        canvas.drawPaint(paint);
        paint.setShader(null);
        Drawable lion = ContextCompat.getDrawable(context, R.drawable.lion_and_sun);
        if (lion != null) {
            lion.setBounds(cx - 213, cy - 185, cx + 213, cy + 195);
            lion.draw(canvas);
        }
    }

    private void metric(Canvas canvas, int start, int label, String amount, int color, String arrow) {
        text(canvas, arrow + " " + context.getString(label).trim(), start, 696, 39, 215, color, MEDIUM);
        text(canvas, amount, start, 777, 52, 215, primary, MEDIUM);
    }

    private int x(int start) {
        return rtl ? WIDTH - start : start;
    }

    private int color(int resource) {
        return ContextCompat.getColor(context, resource);
    }

    private void label(Canvas canvas, int resource, int start, int baseline, int size, int maxWidth,
                       int color, Typeface typeface) {
        text(canvas, context.getString(resource), start, baseline, size, maxWidth, color, typeface);
    }

    private int text(Canvas canvas, String value, int start, int baseline, int size, int maxWidth,
                     int color, Typeface typeface) {
        paint.setTextAlign(rtl ? Paint.Align.RIGHT : Paint.Align.LEFT);
        paint.setTypeface(typeface);
        paint.setColor(color);
        paint.setTextSize(size);
        float width = paint.measureText(value);
        if (width > maxWidth) paint.setTextSize(size * maxWidth / width);
        canvas.drawText(value, x(start), baseline, paint);
        return Math.round(Math.min(width, maxWidth));
    }
}
