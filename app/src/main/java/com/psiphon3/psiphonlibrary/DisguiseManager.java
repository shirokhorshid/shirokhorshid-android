/*
 * Copyright (c) 2026, Shir o Khorshid contributors
 *
 * This program is free software: you can redistribute it and/or modify
 * it under the terms of the GNU General Public License as published by
 * the Free Software Foundation, either version 3 of the License, or
 * (at your option) any later version.
 */

package com.psiphon3.psiphonlibrary;

import android.content.ComponentName;
import android.content.Context;
import android.content.pm.PackageManager;
import android.content.res.Configuration;
import android.content.res.Resources;

import net.grandcentrix.tray.AppPreferences;

import com.psiphon3.R;

/**
 * Manages the app icon choice and disguises. Switches the launcher icon and name
 * by enabling/disabling activity-alias components, and provides the matching
 * notification icon and text resources for each disguise identity.
 *
 * Disguise identities:
 *   "default"    — Shir o Khorshid (real identity, flag icon)
 *   "emblem"     — Shir o Khorshid (real identity, emblem-only icon that follows dark mode;
 *                  not a disguise)
 *   "1819"       — Shir o Khorshid (real identity, tricolour ribbon with the emblem; follows
 *                  dark mode; not a disguise)
 *   "calculator" — Calculator
 *   "weather"    — Weather
 *   "notes"      — Notes
 *   "clock"      — Clock
 *
 * The Calculator, Weather, Notes, and Clock launcher icons are adapted from the
 * Papirus icon theme by Alexey Varfolomeev and Sergei Eremenko
 * (https://github.com/PapirusDevelopmentTeam/papirus_icons), Apache License 2.0.
 * This application is not affiliated with the Papirus Development Team.
 *
 * The emblem icon is the Lion and Sun from Wikimedia Commons
 * (https://commons.wikimedia.org/wiki/File:Lion_and_Sun.svg), public domain. The 1819
 * icon's ribbon is an original drawing for this app.
 */
public class DisguiseManager {

    public static final String PREF_DISGUISE_IDENTITY = "disguiseIdentity";

    public static final String IDENTITY_DEFAULT = "default";
    public static final String IDENTITY_EMBLEM = "emblem";
    public static final String IDENTITY_1819 = "1819";
    public static final String IDENTITY_CALCULATOR = "calculator";
    public static final String IDENTITY_WEATHER = "weather";
    public static final String IDENTITY_NOTES = "notes";
    public static final String IDENTITY_CLOCK = "clock";

    // Activity-alias names (must match AndroidManifest.xml)
    private static final String ALIAS_DEFAULT = "com.psiphon3.LauncherDefault";
    private static final String ALIAS_EMBLEM = "com.psiphon3.LauncherEmblem";
    private static final String ALIAS_1819 = "com.psiphon3.Launcher1819";
    private static final String ALIAS_CALCULATOR = "com.psiphon3.LauncherCalculator";
    private static final String ALIAS_WEATHER = "com.psiphon3.LauncherWeather";
    private static final String ALIAS_NOTES = "com.psiphon3.LauncherNotes";
    private static final String ALIAS_CLOCK = "com.psiphon3.LauncherClock";

    // Hidden alias (no launcher entry) that is flipped to make the launcher reload our icons
    private static final String ALIAS_ICON_REFRESH = "com.psiphon3.LauncherIconRefresh";

    // Whether the system was in dark mode when the launcher last loaded the emblem or 1819 icon
    private static final String PREF_ICON_NIGHT_MODE = "launcherIconNightMode";

    private static final String[] ALL_ALIASES = {
            ALIAS_DEFAULT, ALIAS_EMBLEM, ALIAS_1819, ALIAS_CALCULATOR, ALIAS_WEATHER, ALIAS_NOTES, ALIAS_CLOCK
    };

    private static final String[] ALL_IDENTITIES = {
            IDENTITY_DEFAULT, IDENTITY_EMBLEM, IDENTITY_1819, IDENTITY_CALCULATOR, IDENTITY_WEATHER, IDENTITY_NOTES, IDENTITY_CLOCK
    };

    /**
     * Returns the currently active disguise identity.
     */
    public static String getCurrentIdentity(Context context) {
        AppPreferences prefs = new AppPreferences(context);
        String identity = prefs.getString(PREF_DISGUISE_IDENTITY, IDENTITY_DEFAULT);
        return identity != null ? identity : IDENTITY_DEFAULT;
    }

    /**
     * Returns whether the identity disguises the app as another app (rather than one of
     * the real Shir o Khorshid icons).
     */
    public static boolean isDisguise(String identity) {
        return !IDENTITY_DEFAULT.equals(identity) && !IDENTITY_EMBLEM.equals(identity)
                && !IDENTITY_1819.equals(identity);
    }

    /**
     * Returns whether the identity's launcher icon has light and dark versions.
     */
    private static boolean followsDarkMode(String identity) {
        return IDENTITY_EMBLEM.equals(identity) || IDENTITY_1819.equals(identity);
    }

    /**
     * Returns whether notifications should be disguised. They always are while a disguise
     * icon is selected; there is no separate setting.
     */
    public static boolean isStealthNotificationsEnabled(Context context) {
        return isDisguise(getCurrentIdentity(context));
    }

    /**
     * Switches the app's launcher identity. Enables the chosen activity-alias
     * and disables all others. The change takes effect after the launcher
     * refreshes (may take a few seconds).
     *
     * @param identity One of IDENTITY_* constants
     */
    public static void switchIdentity(Context context, String identity) {
        PackageManager pm = context.getPackageManager();
        String targetAlias = getAliasForIdentity(identity);

        for (String alias : ALL_ALIASES) {
            ComponentName cn = new ComponentName(context, alias);
            int newState = alias.equals(targetAlias)
                    ? PackageManager.COMPONENT_ENABLED_STATE_ENABLED
                    : PackageManager.COMPONENT_ENABLED_STATE_DISABLED;
            pm.setComponentEnabledSetting(cn, newState, PackageManager.DONT_KILL_APP);
        }

        // Persist the choice using cross-process preferences
        AppPreferences prefs = new AppPreferences(context);
        prefs.put(PREF_DISGUISE_IDENTITY, identity);
        // Switching aliases already makes the launcher load the icon for the current mode
        prefs.put(PREF_ICON_NIGHT_MODE, nightModeKey(context));
    }

    /**
     * The emblem and 1819 icons have light and dark versions, but launchers such as the Pixel
     * launcher cache icons and don't reload them when the system switches between
     * light and dark mode. If the mode changed since the launcher last loaded the
     * icon, flip a hidden component: the launcher sees a package change and reloads
     * our icons. The launcher alias itself is left alone, so home screen shortcuts stay.
     *
     * Call when the app comes to the foreground and on configuration changes.
     */
    public static void refreshLauncherIconIfThemeChanged(Context context) {
        if (!followsDarkMode(getCurrentIdentity(context))) {
            return;
        }
        String mode = nightModeKey(context);
        AppPreferences prefs = new AppPreferences(context);
        // Unset (e.g. right after an app update) counts as changed: one extra reload is harmless
        if (mode.equals(prefs.getString(PREF_ICON_NIGHT_MODE, null))) {
            return;
        }
        prefs.put(PREF_ICON_NIGHT_MODE, mode);

        PackageManager pm = context.getPackageManager();
        ComponentName cn = new ComponentName(context, ALIAS_ICON_REFRESH);
        int newState = pm.getComponentEnabledSetting(cn) == PackageManager.COMPONENT_ENABLED_STATE_DISABLED
                ? PackageManager.COMPONENT_ENABLED_STATE_DEFAULT
                : PackageManager.COMPONENT_ENABLED_STATE_DISABLED;
        pm.setComponentEnabledSetting(cn, newState, PackageManager.DONT_KILL_APP);
    }

    private static String nightModeKey(Context context) {
        // System resources, not the app's: with an in-app language the app context holds a
        // copy of the configuration from process start, so its uiMode never changes
        int uiMode = Resources.getSystem().getConfiguration().uiMode;
        return (uiMode & Configuration.UI_MODE_NIGHT_MASK) == Configuration.UI_MODE_NIGHT_YES
                ? "dark" : "light";
    }

    /**
     * Returns the notification icon drawable resource for the current identity:
     * a disguise-appropriate icon in stealth mode, or the emblem glyph for the emblem and
     * 1819 icons.
     * Returns 0 for the default flag icon.
     */
    public static int getNotificationIcon(Context context, boolean isConnected) {
        String identity = getCurrentIdentity(context);
        switch (identity) {
            case IDENTITY_EMBLEM:
            case IDENTITY_1819:
                // Not a disguise, but Android 17+ would otherwise show the flag launcher
                // icon on the notification card
                return R.drawable.ic_notif_emblem;
            case IDENTITY_CALCULATOR:
                return R.drawable.ic_notif_calculator;
            case IDENTITY_WEATHER:
                return R.drawable.ic_notif_weather;
            case IDENTITY_NOTES:
                return R.drawable.ic_notif_notes;
            case IDENTITY_CLOCK:
                return R.drawable.ic_notif_clock;
            default:
                return 0; // Use default notification icon
        }
    }

    /**
     * Returns the notification title for the current disguise identity.
     * In stealth mode, returns a mundane title matching the disguise.
     * Returns null to signal "use default title".
     */
    public static String getNotificationTitle(Context context) {
        if (!isStealthNotificationsEnabled(context)) {
            return null;
        }

        String identity = getCurrentIdentity(context);
        switch (identity) {
            case IDENTITY_CALCULATOR:
                return context.getString(R.string.disguise_name_calculator);
            case IDENTITY_WEATHER:
                return context.getString(R.string.disguise_name_weather);
            case IDENTITY_NOTES:
                return context.getString(R.string.disguise_name_notes);
            case IDENTITY_CLOCK:
                return context.getString(R.string.disguise_name_clock);
            default:
                return null;
        }
    }

    /**
     * Returns the notification content text for the current disguise identity.
     * In stealth mode, returns mundane text matching the disguise and state.
     * Returns null to signal "use default text".
     *
     * @param state "connected", "connecting", or "waiting"
     */
    public static String getNotificationText(Context context, String state) {
        if (!isStealthNotificationsEnabled(context)) {
            return null;
        }

        String identity = getCurrentIdentity(context);
        switch (identity) {
            case IDENTITY_CALCULATOR:
                return "connected".equals(state)
                        ? context.getString(R.string.disguise_notif_calculator_connected)
                        : context.getString(R.string.disguise_notif_calculator_connecting);
            case IDENTITY_WEATHER:
                return "connected".equals(state)
                        ? context.getString(R.string.disguise_notif_weather_connected)
                        : context.getString(R.string.disguise_notif_weather_connecting);
            case IDENTITY_NOTES:
                return "connected".equals(state)
                        ? context.getString(R.string.disguise_notif_notes_connected)
                        : context.getString(R.string.disguise_notif_notes_connecting);
            case IDENTITY_CLOCK:
                return "connected".equals(state)
                        ? context.getString(R.string.disguise_notif_clock_connected)
                        : context.getString(R.string.disguise_notif_clock_connecting);
            default:
                return null;
        }
    }

    /**
     * Returns the alert notification channel name for stealth mode.
     * Returns null if not in stealth mode.
     */
    public static String getStealthAlertChannelName(Context context) {
        if (getStealthChannelName(context) == null) {
            return null;
        }
        return context.getString(R.string.disguise_alert_channel_name);
    }

    /**
     * Returns the notification channel name for stealth mode.
     * Returns null if not in stealth mode.
     */
    public static String getStealthChannelName(Context context) {
        if (!isStealthNotificationsEnabled(context)) {
            return null;
        }

        String identity = getCurrentIdentity(context);
        switch (identity) {
            case IDENTITY_CALCULATOR:
                return context.getString(R.string.disguise_name_calculator);
            case IDENTITY_WEATHER:
                return context.getString(R.string.disguise_name_weather);
            case IDENTITY_NOTES:
                return context.getString(R.string.disguise_name_notes);
            case IDENTITY_CLOCK:
                return context.getString(R.string.disguise_name_clock);
            default:
                return null;
        }
    }

    /**
     * Accent colour for the notification's icon circle (0 for the default flag icon).
     * Each colour is taken from the matching disguise launcher icon.
     */
    public static int getNotificationColor(Context context) {
        switch (getCurrentIdentity(context)) {
            case IDENTITY_CALCULATOR:
                return 0xFF1CC88A; // green "=" key
            case IDENTITY_WEATHER:
                return 0xFF0288D1; // sky blue
            case IDENTITY_NOTES:
                return 0xFF795548; // clipboard brown
            case IDENTITY_CLOCK:
                return 0xFFFF9800; // orange rim
            case IDENTITY_EMBLEM:
            case IDENTITY_1819:
                return 0xFFE8A200; // emblem gold (light icon variant)
            default:
                return 0;
        }
    }

    /**
     * Returns all available identity keys.
     */
    public static String[] getAllIdentities() {
        return ALL_IDENTITIES;
    }

    /**
     * Returns the human-readable name for a given identity.
     */
    public static String getIdentityDisplayName(Context context, String identity) {
        switch (identity) {
            case IDENTITY_EMBLEM:
                return context.getString(R.string.disguise_identity_emblem);
            case IDENTITY_1819:
                return context.getString(R.string.disguise_identity_1819);
            case IDENTITY_CALCULATOR:
                return context.getString(R.string.disguise_name_calculator);
            case IDENTITY_WEATHER:
                return context.getString(R.string.disguise_name_weather);
            case IDENTITY_NOTES:
                return context.getString(R.string.disguise_name_notes);
            case IDENTITY_CLOCK:
                return context.getString(R.string.disguise_name_clock);
            default:
                return context.getString(R.string.disguise_identity_default);
        }
    }

    private static String getAliasForIdentity(String identity) {
        switch (identity) {
            case IDENTITY_EMBLEM:
                return ALIAS_EMBLEM;
            case IDENTITY_1819:
                return ALIAS_1819;
            case IDENTITY_CALCULATOR:
                return ALIAS_CALCULATOR;
            case IDENTITY_WEATHER:
                return ALIAS_WEATHER;
            case IDENTITY_NOTES:
                return ALIAS_NOTES;
            case IDENTITY_CLOCK:
                return ALIAS_CLOCK;
            default:
                return ALIAS_DEFAULT;
        }
    }
}
