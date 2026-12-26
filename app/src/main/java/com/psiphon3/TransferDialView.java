package com.psiphon3;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.RectF;
import android.util.AttributeSet;
import android.view.View;

import androidx.core.content.ContextCompat;
import androidx.core.view.ViewCompat;

/** The two arcs partition the transfer total, starting on the same side as Received. */
public final class TransferDialView extends View {
    private static final float START = 140;
    private static final float SWEEP = 260;
    private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final RectF bounds = new RectF();
    private final float dp = getResources().getDisplayMetrics().density;
    private final int receivedColor;
    private final int sentColor;
    private final int trackColor;
    private final int tickColor;
    private float fraction = -1;

    public TransferDialView(Context context, AttributeSet attrs) {
        super(context, attrs);
        receivedColor = ContextCompat.getColor(context, R.color.stats_received_line);
        sentColor = ContextCompat.getColor(context, R.color.stats_sent_line);
        trackColor = ContextCompat.getColor(context, R.color.home_line);
        tickColor = ContextCompat.getColor(context, R.color.home_text3);
        paint.setStyle(Paint.Style.STROKE);
        paint.setStrokeCap(Paint.Cap.ROUND);
    }

    void setTotals(long received, long sent) {
        float next = receivedFraction(received, sent);
        if (fraction != next) {
            fraction = next;
            invalidate();
        }
    }

    static float receivedFraction(long received, long sent) {
        double total = (double) received + sent;
        return total == 0 ? -1 : (float) (received / total);
    }

    @Override
    protected void onDraw(Canvas canvas) {
        float x = getWidth() / 2f;
        float y = getHeight() * 0.55f;
        float r = Math.min(x, y) - 21 * dp;
        if (r <= 0) return;
        bounds.set(x - r, y - r, x + r, y + r);
        if (ViewCompat.getLayoutDirection(this) == ViewCompat.LAYOUT_DIRECTION_RTL) {
            canvas.scale(-1, 1, x, y);
        }

        canvas.save();
        canvas.rotate(START, x, y);
        for (int i = 0; i <= 60; i++) {
            boolean major = i % 5 == 0;
            paint.setColor(major ? tickColor : trackColor);
            paint.setStrokeWidth((major ? 2 : 1.5f) * dp);
            canvas.drawLine(x + r + 11 * dp, y, x + r + (major ? 18 : 14) * dp, y, paint);
            canvas.rotate(SWEEP / 60, x, y);
        }
        canvas.restore();

        paint.setStrokeWidth(11 * dp);
        if (fraction <= 0 || fraction >= 1) {
            paint.setColor(fraction < 0 ? trackColor : fraction == 0 ? sentColor : receivedColor);
            canvas.drawArc(bounds, START, SWEEP, false, paint);
            return;
        }
        // Include the round caps in the gap, even for a very small non-zero share.
        float gap = (float) Math.toDegrees(16 * dp / r);
        float receivedSweep = (SWEEP - gap) * fraction;
        paint.setColor(receivedColor);
        canvas.drawArc(bounds, START, receivedSweep, false, paint);
        paint.setColor(sentColor);
        canvas.drawArc(bounds, START + receivedSweep + gap, SWEEP - gap - receivedSweep, false, paint);
    }
}
