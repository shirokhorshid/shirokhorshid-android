/*
 * Copyright (c) 2020, Psiphon Inc.
 * All rights reserved.
 *
 * This program is free software: you can redistribute it and/or modify
 * it under the terms of the GNU General Public License as published by
 * the Free Software Foundation, either version 3 of the License, or
 * (at your option) any later version.
 *
 * This program is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
 * GNU General Public License for more details.
 *
 * You should have received a copy of the GNU General Public License
 * along with this program.  If not, see <http://www.gnu.org/licenses/>.
 *
 */

package com.psiphon3.psiphonlibrary;

import android.annotation.SuppressLint;
import android.content.Context;
import android.content.SharedPreferences;
import android.content.res.ColorStateList;
import android.graphics.Canvas;
import android.graphics.Outline;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.Rect;
import android.graphics.RectF;
import android.os.Build;
import android.os.Bundle;
import android.view.View;
import android.view.ViewOutlineProvider;
import android.widget.ImageView;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.annotation.RequiresApi;
import androidx.core.content.ContextCompat;
import androidx.core.widget.ImageViewCompat;
import androidx.preference.Preference;
import androidx.preference.PreferenceCategory;
import androidx.preference.PreferenceFragmentCompat;
import androidx.preference.PreferenceGroupAdapter;
import androidx.preference.PreferenceManager;
import androidx.recyclerview.widget.RecyclerView;

import com.psiphon3.R;

import net.grandcentrix.tray.AppPreferences;

public abstract class PsiphonPreferenceFragmentCompat extends PreferenceFragmentCompat {
    private PreferenceGetter preferenceGetter;

    @Override
    public void onCreatePreferences(Bundle savedInstanceState, String rootKey) {
        // Store temporary preferences used in this activity in its own file
        PreferenceManager prefMgr = getPreferenceManager();
        prefMgr.setSharedPreferencesName(getString(R.string.moreOptionsPreferencesName));

        // Initialize with current shared preferences if restoring from configuration change,
        // otherwise initialize with tray preferences values.
        if (savedInstanceState != null && savedInstanceState.getBoolean("onSaveInstanceState", false)) {
            preferenceGetter = new SharedPreferencesWrapper(prefMgr.getSharedPreferences());
        } else {
            preferenceGetter = new AppPreferencesWrapper(new AppPreferences(getContext()));
        }
    }

    @Override
    public void onViewCreated(@NonNull View view, @Nullable Bundle savedInstanceState) {
        super.onViewCreated(view, savedInstanceState);
        applySettingsStyle(this);
    }

    /**
     * Groups the rows of each section into a rounded card (see SettingsCardDecoration).
     * Safe to call once per created view.
     */
    public static void applySettingsStyle(@NonNull PreferenceFragmentCompat fragment) {
        RecyclerView list = fragment.getListView();
        if (list == null) {
            return;
        }
        list.addItemDecoration(new SettingsCardDecoration(list.getContext()));
    }

    /**
     * Draws the H settings cards behind preference rows: consecutive rows between two
     * categories sit on one home_s1 card with 24dp outer corners, inset 12dp from the
     * screen edges, with 1dp home_line dividers inset 16dp. Category labels sit between
     * the cards. Row ripples are clipped to the card's corners, and row icons are tinted
     * home_text2 so the white icon set matches the H type colours.
     */
    public static class SettingsCardDecoration extends RecyclerView.ItemDecoration {
        private static final int FIRST = 1;
        private static final int LAST = 2;

        private final float radius;
        private final int inset;
        private final int dividerInset;
        private final int dividerHeight;
        private final int listTop;
        private final int listBottom;
        private final Paint cardPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint dividerPaint = new Paint();
        private final ColorStateList iconTint;
        private final float[] radii = new float[8];
        private final Path path = new Path();
        private final RectF rect = new RectF();

        public SettingsCardDecoration(Context context) {
            float density = context.getResources().getDisplayMetrics().density;
            radius = 24 * density;
            inset = Math.round(12 * density);
            dividerInset = Math.round(16 * density);
            dividerHeight = Math.max(1, Math.round(density));
            listTop = Math.round(8 * density);
            listBottom = Math.round(24 * density);
            cardPaint.setColor(ContextCompat.getColor(context, R.color.home_s1));
            dividerPaint.setColor(ContextCompat.getColor(context, R.color.home_line));
            iconTint = ColorStateList.valueOf(ContextCompat.getColor(context, R.color.home_text2));
        }

        @SuppressLint("RestrictedApi")
        @Nullable
        private static Preference itemAt(RecyclerView parent, int position) {
            RecyclerView.Adapter<?> adapter = parent.getAdapter();
            if (!(adapter instanceof PreferenceGroupAdapter)
                    || position < 0 || position >= adapter.getItemCount()) {
                return null;
            }
            return ((PreferenceGroupAdapter) adapter).getItem(position);
        }

        private static boolean isCategory(RecyclerView parent, int position) {
            return itemAt(parent, position) instanceof PreferenceCategory;
        }

        private int flagsFor(RecyclerView parent, int position) {
            RecyclerView.Adapter<?> adapter = parent.getAdapter();
            int count = adapter == null ? 0 : adapter.getItemCount();
            int flags = 0;
            if (position == 0 || isCategory(parent, position - 1)) {
                flags |= FIRST;
            }
            if (position == count - 1 || isCategory(parent, position + 1)) {
                flags |= LAST;
            }
            return flags;
        }

        @Override
        public void getItemOffsets(@NonNull Rect outRect, @NonNull View view,
                                   @NonNull RecyclerView parent, @NonNull RecyclerView.State state) {
            // Side inset first, so rows animating out keep their place in the card.
            outRect.left = inset;
            outRect.right = inset;
            int position = parent.getChildAdapterPosition(view);
            if (position == RecyclerView.NO_POSITION) {
                return;
            }
            RecyclerView.Adapter<?> adapter = parent.getAdapter();
            if (position == 0 && !isCategory(parent, 0)) {
                outRect.top = listTop;
            }
            if (adapter != null && position == adapter.getItemCount() - 1) {
                outRect.bottom = listBottom;
            }
            if (isCategory(parent, position)) {
                return;
            }
            ImageView icon = view.findViewById(android.R.id.icon);
            if (icon != null) {
                ImageViewCompat.setImageTintList(icon, iconTint);
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.LOLLIPOP) {
                clipToCard(view, flagsFor(parent, position));
            }
        }

        @RequiresApi(Build.VERSION_CODES.LOLLIPOP)
        private void clipToCard(View view, int flags) {
            CardOutline outline;
            if (view.getOutlineProvider() instanceof CardOutline) {
                outline = (CardOutline) view.getOutlineProvider();
                if (outline.flags == flags) {
                    return;
                }
            } else {
                outline = new CardOutline(radius);
                view.setOutlineProvider(outline);
                view.setClipToOutline(true);
            }
            outline.flags = flags;
            view.invalidateOutline();
        }

        @Override
        public void onDraw(@NonNull Canvas canvas, @NonNull RecyclerView parent,
                           @NonNull RecyclerView.State state) {
            for (int i = 0; i < parent.getChildCount(); i++) {
                View child = parent.getChildAt(i);
                int position = parent.getChildAdapterPosition(child);
                if (position == RecyclerView.NO_POSITION || isCategory(parent, position)) {
                    continue;
                }
                int flags = flagsFor(parent, position);
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.LOLLIPOP) {
                    // Rows can move between first/middle/last when others are shown or
                    // hidden without a re-measure; keep the ripple clip in step.
                    clipToCard(child, flags);
                }
                float left = child.getLeft() + child.getTranslationX();
                float right = child.getRight() + child.getTranslationX();
                float top = child.getTop() + child.getTranslationY();
                float bottom = child.getBottom() + child.getTranslationY();
                float tl = (flags & FIRST) != 0 ? radius : 0;
                float bl = (flags & LAST) != 0 ? radius : 0;
                rect.set(left, top, right, bottom);
                path.reset();
                radii[0] = radii[1] = radii[2] = radii[3] = tl;
                radii[4] = radii[5] = radii[6] = radii[7] = bl;
                path.addRoundRect(rect, radii, Path.Direction.CW);
                canvas.drawPath(path, cardPaint);
                if ((flags & LAST) == 0) {
                    canvas.drawRect(left + dividerInset, bottom - dividerHeight,
                            right - dividerInset, bottom, dividerPaint);
                }
            }
        }
    }

    // Rounds only the outer corners of a card's first and last rows.
    @RequiresApi(Build.VERSION_CODES.LOLLIPOP)
    private static final class CardOutline extends ViewOutlineProvider {
        private final float radius;
        int flags = -1;

        CardOutline(float radius) {
            this.radius = radius;
        }

        @Override
        public void getOutline(View view, Outline outline) {
            int r = Math.round(radius);
            int top = (flags & SettingsCardDecoration.FIRST) != 0 ? 0 : -r;
            int bottom = (flags & SettingsCardDecoration.LAST) != 0
                    ? view.getHeight() : view.getHeight() + r;
            outline.setRoundRect(0, top, view.getWidth(), bottom, radius);
        }
    }

    @Override
    public void onSaveInstanceState(Bundle savedInstanceState) {
        savedInstanceState.putBoolean("onSaveInstanceState", true);
        super.onSaveInstanceState(savedInstanceState);
    }

    public PreferenceGetter getPreferenceGetter() {
        return preferenceGetter;
    }

    protected interface PreferenceGetter {
        boolean getBoolean(@NonNull final String key, final boolean defaultValue);

        String getString(@NonNull final String key, final String defaultValue);
    }

    protected class AppPreferencesWrapper implements PreferenceGetter {
        AppPreferences prefs;

        public AppPreferencesWrapper(AppPreferences prefs) {
            this.prefs = prefs;
        }

        @Override
        public boolean getBoolean(@NonNull String key, boolean defaultValue) {
            return prefs.getBoolean(key, defaultValue);
        }

        @Override
        public String getString(@NonNull String key, String defaultValue) {
            return prefs.getString(key, defaultValue);
        }
    }

    protected class SharedPreferencesWrapper implements PreferenceGetter {
        SharedPreferences prefs;

        public SharedPreferencesWrapper(SharedPreferences prefs) {
            this.prefs = prefs;
        }

        @Override
        public boolean getBoolean(@NonNull String key, boolean defaultValue) {
            return prefs.getBoolean(key, defaultValue);
        }

        @Override
        public String getString(@NonNull String key, String defaultValue) {
            return prefs.getString(key, defaultValue);
        }
    }
}
