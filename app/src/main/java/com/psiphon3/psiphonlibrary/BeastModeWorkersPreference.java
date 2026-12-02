package com.psiphon3.psiphonlibrary;

import android.content.Context;
import android.content.res.TypedArray;
import android.text.InputFilter;
import android.text.InputType;
import android.util.AttributeSet;
import android.view.ViewGroup;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.SeekBar;
import android.widget.TextView;

import androidx.appcompat.app.AlertDialog;
import androidx.preference.Preference;
import androidx.preference.PreferenceViewHolder;

import com.psiphon3.R;

import java.text.NumberFormat;
import java.util.Locale;

/**
 * Beast mode "Parallel attempts": how many connection attempts tunnel-core runs at once.
 *
 * A slider with evenly spaced stops at 10, 30, 100 and 250. Between stops the value moves
 * in steps of 1 (to 30), 5 (to 100) and 10 (to 250). Tapping the row opens a dialog for an
 * exact number. The value is persisted as a String, like the other More options values, so
 * it can be copied into the cross-process Tray preferences.
 */
public class BeastModeWorkersPreference extends Preference {
    public static final int MIN = 10;
    public static final int MAX = 250;
    public static final int DEFAULT = 30;
    private static final int HIGH = 100;
    private static final int VERY_HIGH = 200;

    private static final int[] STOPS = {10, 30, 100, 250};
    private static final int[] STEPS = {1, 5, 10};
    private static final int SEGMENT = 100; // seekbar units per segment
    private static final int SEEKBAR_MAX = SEGMENT * (STOPS.length - 1);

    private int value = DEFAULT;
    private TextView valueView;
    private TextView noteView;

    public BeastModeWorkersPreference(Context context, AttributeSet attrs) {
        super(context, attrs);
        setLayoutResource(R.layout.preference_beast_mode_workers);
    }

    /** Parses a stored value, falling back to the default and clamping to [MIN, MAX]. */
    public static int parse(String stored) {
        int v;
        try {
            v = Integer.parseInt(stored == null ? "" : stored.trim());
        } catch (NumberFormatException e) {
            v = DEFAULT;
        }
        return clamp(v);
    }

    private static int clamp(int v) {
        return Math.max(MIN, Math.min(MAX, v));
    }

    static int progressToValue(int progress) {
        int seg = Math.min(progress / SEGMENT, STOPS.length - 2);
        float f = (progress - seg * SEGMENT) / (float) SEGMENT;
        int lo = STOPS[seg];
        int hi = STOPS[seg + 1];
        int step = STEPS[seg];
        int raw = Math.round((lo + f * (hi - lo)) / step) * step;
        return clamp(Math.max(lo, Math.min(hi, raw)));
    }

    static int valueToProgress(int v) {
        v = clamp(v);
        for (int seg = 0; seg < STOPS.length - 1; seg++) {
            if (v <= STOPS[seg + 1]) {
                float f = (v - STOPS[seg]) / (float) (STOPS[seg + 1] - STOPS[seg]);
                return seg * SEGMENT + Math.round(f * SEGMENT);
            }
        }
        return SEEKBAR_MAX;
    }

    public int getValue() {
        return value;
    }

    public void setValue(int v) {
        v = clamp(v);
        boolean changed = v != value;
        value = v;
        persistString(String.valueOf(v));
        if (changed) {
            notifyChanged();
        }
    }

    @Override
    protected Object onGetDefaultValue(TypedArray a, int index) {
        return a.getString(index);
    }

    @Override
    protected void onSetInitialValue(Object defaultValue) {
        String fallback = defaultValue == null ? String.valueOf(DEFAULT) : defaultValue.toString();
        value = parse(getPersistedString(fallback));
    }

    @Override
    public void onBindViewHolder(PreferenceViewHolder holder) {
        super.onBindViewHolder(holder);
        valueView = (TextView) holder.findViewById(R.id.beast_workers_value);
        noteView = (TextView) holder.findViewById(R.id.beast_workers_note);
        StopTicksSeekBar seekBar = (StopTicksSeekBar) holder.findViewById(R.id.beast_workers_seekbar);
        seekBar.setStopCount(STOPS.length);
        seekBar.setMax(SEEKBAR_MAX);
        seekBar.setOnSeekBarChangeListener(null);
        seekBar.setProgress(valueToProgress(value));
        seekBar.setEnabled(isEnabled());
        updateLabels(value);
        seekBar.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            @Override
            public void onProgressChanged(SeekBar sb, int progress, boolean fromUser) {
                if (fromUser) {
                    updateLabels(progressToValue(progress));
                }
            }

            @Override
            public void onStartTrackingTouch(SeekBar sb) {
            }

            @Override
            public void onStopTrackingTouch(SeekBar sb) {
                // A touch that doesn't move the thumb keeps an exact (typed) value.
                if (sb.getProgress() == valueToProgress(value)) {
                    updateLabels(value);
                    return;
                }
                int v = progressToValue(sb.getProgress());
                if (v != value && callChangeListener(String.valueOf(v))) {
                    value = v;
                    persistString(String.valueOf(v));
                }
                // Snap the thumb to the stepped value.
                sb.setProgress(valueToProgress(value));
                updateLabels(value);
            }
        });
    }

    private void updateLabels(int v) {
        if (valueView != null) {
            valueView.setText(format(v));
        }
        if (noteView != null) {
            if (v >= VERY_HIGH) {
                noteView.setText(R.string.beastModeWorkersVeryHighNote);
                noteView.setVisibility(TextView.VISIBLE);
            } else if (v > HIGH) {
                noteView.setText(R.string.beastModeWorkersHighNote);
                noteView.setVisibility(TextView.VISIBLE);
            } else {
                noteView.setVisibility(TextView.GONE);
            }
        }
    }

    private String format(int v) {
        Locale locale = getContext().getResources().getConfiguration().locale;
        NumberFormat nf = NumberFormat.getIntegerInstance(locale != null ? locale : Locale.getDefault());
        nf.setGroupingUsed(false);
        return nf.format(v);
    }

    @Override
    protected void onClick() {
        Context context = getContext();
        final EditText input = new EditText(context);
        input.setInputType(InputType.TYPE_CLASS_NUMBER);
        input.setFilters(new InputFilter[]{new InputFilter.LengthFilter(3)});
        input.setSingleLine(true);
        input.setText(format(value));
        input.setSelection(input.getText().length());

        FrameLayout container = new FrameLayout(context);
        int pad = Math.round(20 * context.getResources().getDisplayMetrics().density);
        container.setPadding(pad, 0, pad, 0);
        container.addView(input, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        new AlertDialog.Builder(context)
                .setTitle(getTitle())
                .setMessage(context.getString(R.string.beastModeWorkersDialogMessage,
                        format(MIN), format(MAX)))
                .setView(container)
                .setNegativeButton(android.R.string.cancel, null)
                .setPositiveButton(android.R.string.ok, (dialog, which) -> {
                    int v = parse(input.getText().toString());
                    if (callChangeListener(String.valueOf(v))) {
                        setValue(v);
                    }
                })
                .show();
    }
}
