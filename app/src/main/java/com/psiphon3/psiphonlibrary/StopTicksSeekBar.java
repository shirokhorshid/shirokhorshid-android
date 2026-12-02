package com.psiphon3.psiphonlibrary;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.drawable.Drawable;
import android.util.AttributeSet;
import android.util.TypedValue;

import androidx.appcompat.widget.AppCompatSeekBar;
import androidx.core.content.ContextCompat;

/**
 * A seekbar that draws small dots at evenly spaced stops along the track.
 * The stops are symmetric (0, 1/n, ..., 1), so they need no RTL mirroring.
 */
public class StopTicksSeekBar extends AppCompatSeekBar {
    private final Paint tickPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final float tickRadius;
    private int stopCount = 0;

    public StopTicksSeekBar(Context context) {
        this(context, null);
    }

    public StopTicksSeekBar(Context context, AttributeSet attrs) {
        this(context, attrs, androidx.appcompat.R.attr.seekBarStyle);
    }

    public StopTicksSeekBar(Context context, AttributeSet attrs, int defStyleAttr) {
        super(context, attrs, defStyleAttr);
        tickRadius = TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, 2f,
                context.getResources().getDisplayMetrics());
        TypedValue tv = new TypedValue();
        int color = 0x99FFFFFF;
        if (context.getTheme().resolveAttribute(android.R.attr.textColorSecondary, tv, true)) {
            if (tv.resourceId != 0) {
                color = ContextCompat.getColor(context, tv.resourceId);
            } else {
                color = tv.data;
            }
        }
        tickPaint.setColor(color);
    }

    /** Number of stops including both ends; 0 or 1 draws nothing. */
    public void setStopCount(int count) {
        stopCount = count;
        invalidate();
    }

    @Override
    protected synchronized void onDraw(Canvas canvas) {
        super.onDraw(canvas);
        if (stopCount < 2) {
            return;
        }
        int left = getPaddingLeft();
        int available = getWidth() - left - getPaddingRight();
        if (available <= 0) {
            return;
        }
        float cy = getPaddingTop() + (getHeight() - getPaddingTop() - getPaddingBottom()) / 2f;

        // Skip the dot under the thumb so it doesn't show through.
        float thumbCx = -1;
        float thumbHalf = 0;
        Drawable thumb = getThumb();
        if (thumb != null) {
            thumbCx = left - getThumbOffset() + thumb.getBounds().exactCenterX();
            thumbHalf = thumb.getBounds().width() / 2f;
        }
        for (int i = 0; i < stopCount; i++) {
            float x = left + available * (i / (float) (stopCount - 1));
            if (thumb != null && Math.abs(x - thumbCx) < thumbHalf) {
                continue;
            }
            canvas.drawCircle(x, cy, tickRadius, tickPaint);
        }
    }
}
