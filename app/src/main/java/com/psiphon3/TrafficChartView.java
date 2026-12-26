package com.psiphon3;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.LinearGradient;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.Shader;
import android.util.AttributeSet;
import android.view.View;

import androidx.core.content.ContextCompat;
import androidx.core.graphics.ColorUtils;

import com.psiphon3.psiphonlibrary.Utils;

import java.util.Collections;
import java.util.List;

/** Received above the zero line, sent below it. Both use the same byte scale. */
public final class TrafficChartView extends View {
    private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Path trace = new Path();
    private final float dp = getResources().getDisplayMetrics().density;
    private final int receivedColor;
    private final int sentColor;
    private final int gridColor;
    private Shader receivedFill;
    private Shader sentFill;
    private List<Long> received = Collections.emptyList();
    private List<Long> sent = Collections.emptyList();
    private long ceiling;
    private String receivedScale, sentScale;

    public TrafficChartView(Context context, AttributeSet attrs) {
        super(context, attrs);
        receivedColor = ContextCompat.getColor(context, R.color.stats_received_line);
        sentColor = ContextCompat.getColor(context, R.color.stats_sent_line);
        gridColor = ContextCompat.getColor(context, R.color.home_line);
        paint.setTextSize(12 * getResources().getDisplayMetrics().scaledDensity);
        paint.setStrokeJoin(Paint.Join.ROUND);
        paint.setStrokeCap(Paint.Cap.ROUND);
    }

    boolean setTraffic(List<Long> received, List<Long> sent) {
        this.received = received;
        this.sent = sent;
        long down = Collections.max(received);
        long up = Collections.max(sent);
        long peak = Math.max(down, up);
        ceiling = peak == 0 ? 0 : StatisticsTabFragment.chartCeilingBytes(peak);
        String scale = Utils.byteCountToDisplaySize(ceiling, false);
        receivedScale = "↓ " + scale;
        sentScale = "↑ " + scale;
        setContentDescription(peak == 0 ? null : getResources().getString(R.string.stats_peaks,
                Utils.byteCountToDisplaySize(down, false), Utils.byteCountToDisplaySize(up, false)));
        invalidate();
        return peak > 0;
    }

    @Override
    protected void onSizeChanged(int w, int h, int oldW, int oldH) {
        receivedFill = fill(receivedColor, 0, h / 2f);
        sentFill = fill(sentColor, h, h / 2f);
    }

    private Shader fill(int color, float edge, float middle) {
        return new LinearGradient(0, edge, 0, middle, ColorUtils.setAlphaComponent(color, 110),
                ColorUtils.setAlphaComponent(color, 12), Shader.TileMode.CLAMP);
    }

    @Override
    protected void onDraw(Canvas canvas) {
        float pad = 7 * dp;
        float mid = getHeight() / 2f;
        float half = mid - pad;
        float right = getWidth() - pad;
        paint.setColor(gridColor);
        paint.setStrokeWidth(dp);
        for (int i = -2; i <= 2; i++) {
            float y = mid + i * half / 2;
            canvas.drawLine(pad, y, right, y, paint);
        }
        if (ceiling == 0) return;

        drawSeries(canvas, received, receivedColor, receivedFill, -half);
        drawSeries(canvas, sent, sentColor, sentFill, half);
        paint.setColor(receivedColor);
        canvas.drawText(receivedScale, pad, pad - paint.ascent() + 3 * dp, paint);
        paint.setColor(sentColor);
        canvas.drawText(sentScale, pad, getHeight() - pad - paint.descent() - 3 * dp, paint);
    }

    private void drawSeries(Canvas canvas, List<Long> values, int color, Shader fill, float height) {
        float mid = getHeight() / 2f;
        float left = 7 * dp;
        float right = getWidth() - left;
        float step = (right - left) / Math.max(1, values.size() - 1);
        float y = mid;
        trace.rewind();
        for (int i = 0; i < values.size(); i++) {
            y = mid + height * values.get(i) / ceiling;
            if (i == 0) trace.moveTo(left, y);
            else trace.lineTo(left + step * i, y);
        }
        paint.setStyle(Paint.Style.STROKE);
        paint.setStrokeWidth(2 * dp);
        paint.setColor(color);
        // Clip each stroke to its own half so idle lines don't cover each other.
        canvas.save();
        if (height < 0) canvas.clipRect(0, 0, getWidth(), mid);
        else canvas.clipRect(0, mid, getWidth(), getHeight());
        canvas.drawPath(trace, paint);
        trace.lineTo(right, mid);
        trace.lineTo(left, mid);
        trace.close();
        paint.setStyle(Paint.Style.FILL);
        paint.setShader(fill);
        canvas.drawPath(trace, paint);
        paint.setShader(null);
        paint.setColor(ColorUtils.setAlphaComponent(color, 50));
        canvas.drawCircle(right, y, 7 * dp, paint);
        paint.setColor(color);
        canvas.drawCircle(right, y, 3.5f * dp, paint);
        canvas.restore();
    }
}
