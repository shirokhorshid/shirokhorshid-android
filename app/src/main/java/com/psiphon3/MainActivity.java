/*
 * Copyright (c) 2023, Psiphon Inc.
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

package com.psiphon3;

import android.Manifest;
import android.content.ActivityNotFoundException;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.net.Uri;
import android.nfc.NfcAdapter;
import android.nfc.cardemulation.CardEmulation;
import android.os.Build;
import android.os.Bundle;
import android.provider.Settings;
import android.text.SpannableString;
import android.text.SpannableStringBuilder;
import android.text.Spanned;
import android.text.TextUtils;
import android.text.style.BulletSpan;
import android.text.util.Linkify;
import android.view.Gravity;
import android.view.LayoutInflater;
import android.view.Menu;
import android.view.MenuItem;
import android.view.View;
import android.view.ViewGroup;
import android.widget.ImageView;
import android.widget.TextView;
import android.widget.Toast;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.appcompat.app.AlertDialog;
import androidx.appcompat.widget.Toolbar;
import androidx.core.app.ActivityCompat;
import androidx.core.content.ContextCompat;
import androidx.core.content.PermissionChecker;
import androidx.core.view.ViewCompat;
import androidx.core.view.WindowInsetsCompat;
import androidx.fragment.app.Fragment;
import androidx.fragment.app.FragmentManager;
import androidx.fragment.app.FragmentPagerAdapter;
import androidx.lifecycle.ViewModelProvider;
import androidx.viewpager.widget.ViewPager;

import com.google.android.material.floatingactionbutton.FloatingActionButton;
import com.psiphon3.VpnRulesHelper;
import com.psiphon3.log.LogsMaintenanceWorker;
import com.psiphon3.psiphonlibrary.DisguiseManager;
import com.psiphon3.psiphonlibrary.EmbeddedValues;
import com.psiphon3.psiphonlibrary.LocalizedActivities;
import com.psiphon3.psiphonlibrary.TunnelManager;
import com.psiphon3.psiphonlibrary.Utils;
import com.psiphon3.psiphonlibrary.VpnAppsUtils;

import net.grandcentrix.tray.AppPreferences;
import net.grandcentrix.tray.core.ItemNotFoundException;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

import io.reactivex.Completable;
import io.reactivex.android.schedulers.AndroidSchedulers;
import io.reactivex.disposables.CompositeDisposable;

public class MainActivity extends LocalizedActivities.AppCompatActivity {

    public MainActivity() {
        Utils.initializeSecureRandom();
    }

    static final int REQUEST_CODE_PERMISSIONS = 103;
    static final int REQUEST_CODE_NOTIFICATION_RATIONALE = 104;
    static final int REQUEST_CODE_LOCATION_RATIONALE = 105;

    private static final String CURRENT_TAB = "currentTab";
    private final CompositeDisposable compositeDisposable = new CompositeDisposable();
    private MainActivityViewModel viewModel;
    private Toast invalidProxySettingsToast;
    private AppPreferences multiProcessPreferences;
    private ViewPager viewPager;
    // Bottom bar items, in pager order. Tags match selectTabByTag().
    private static final String[] TAB_TAGS = {"home", "statistics", "settings", "logs"};
    private View[] navItems;
    private View mainWash;
    private MenuItem openBrowserItem;
    // Last state seen, so the menu can be rebuilt with the right browser item state.
    @Nullable
    private TunnelState lastTunnelState;
    private AlertDialog upstreamProxyErrorAlertDialog;
    private MenuItem psiphonBumpHelpItem;
    private FloatingActionButton helpConnectFab;
    // Keeps track of the Psiphon Bump help state
    private PsiphonBumpHelpState psiphonBumpHelpState = PsiphonBumpHelpState.DISABLED;

    enum PsiphonBumpHelpState {
        DISABLED,
        NEED_SYSTEM_NFC,
        ENABLED
    }

    @Override
    public boolean onCreateOptionsMenu(Menu menu) {
        super.onCreateOptionsMenu(menu);
        getMenuInflater().inflate(R.menu.activity_main, menu);
        openBrowserItem = menu.findItem(R.id.menu_open_browser);
        openBrowserItem.setOnMenuItemClickListener(item -> {
            openBrowser();
            return true;
        });
        updateOpenBrowserItem();
        // Psiphon Bump
        psiphonBumpHelpItem = menu.findItem(R.id.menu_psiphon_bump);
        // Set up "Can Help" item state in the action bar
        updatePsiphonBumpHelpMenuItem(psiphonBumpHelpState);
        return true;
    }

    private void updatePsiphonBumpHelpMenuItem(PsiphonBumpHelpState psiphonBumpHelpState) {
        if (psiphonBumpHelpItem == null) {
            return;
        }
        switch (psiphonBumpHelpState) {
            case DISABLED:
                // Hide
                psiphonBumpHelpItem.setVisible(false);
                break;
            case NEED_SYSTEM_NFC:
                // Show "NFC disabled" icon
                psiphonBumpHelpItem.setIcon(R.drawable.ic_contactless_nfc_disabled);
                psiphonBumpHelpItem.setVisible(true);
                // Make clickable
                psiphonBumpHelpItem.setEnabled(true);
                // Show "Enable NFC" dialog when clicked
                psiphonBumpHelpItem.setOnMenuItemClickListener(item -> {
                    new AlertDialog.Builder(this)
                            .setTitle(R.string.psiphon_bump_need_system_nfc_title)
                            .setMessage(R.string.psiphon_bump_need_system_nfc_message)
                            .setPositiveButton(R.string.psiphon_bump_need_system_nfc_open_btn, (dialog, which) -> {
                                // Open system NFC settings screen
                                if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.JELLY_BEAN) {
                                    Intent intent = new Intent(Settings.ACTION_NFC_SETTINGS);
                                    startActivity(intent);
                                }
                            })
                            .setNegativeButton(R.string.close_btn_label, null)
                            .show();
                    return true;
                });
                break;
            case ENABLED:
                // Show "Can Help" icon
                psiphonBumpHelpItem.setIcon(R.drawable.ic_contactless);
                psiphonBumpHelpItem.setVisible(true);
                // Make not clickable
                psiphonBumpHelpItem.setEnabled(false);
                psiphonBumpHelpItem.setOnMenuItemClickListener(null);
                break;
        }
    }

    @Override
    protected void onCreate(@Nullable Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);

        setContentView(R.layout.main_activity);

        helpConnectFab = findViewById(R.id.help_connect_fab);
        // Follow the Home card wherever layout or scrolling puts it. setTranslationY doesn't
        // request a layout, so this doesn't loop. The window's observer lives as long as we do.
        android.view.ViewTreeObserver fabObserver = getWindow().getDecorView().getViewTreeObserver();
        fabObserver.addOnGlobalLayoutListener(this::positionHelpConnectFab);
        fabObserver.addOnScrollChangedListener(this::positionHelpConnectFab);

        EmbeddedValues.initialize(getApplicationContext());

        // Load VPN exclusion rules from storage for main app process
        VpnRulesHelper.configureRuntimeVpnRules(
                VpnRulesHelper.readVpnRulesFromFile(getApplicationContext())
        );

        multiProcessPreferences = new AppPreferences(this);

        viewModel = new ViewModelProvider(this,
                new ViewModelProvider.AndroidViewModelFactory(getApplication()))
                .get(MainActivityViewModel.class);
        getLifecycle().addObserver(viewModel);

        // Schedule db maintenance
        LogsMaintenanceWorker.schedule(getApplicationContext());

        // Set up custom Toolbar as ActionBar
        Toolbar toolbar = findViewById(R.id.main_toolbar);
        setSupportActionBar(toolbar);
        if (getSupportActionBar() != null) {
            getSupportActionBar().setDisplayShowTitleEnabled(false);
        }
        TextView toolbarVersion = findViewById(R.id.toolbarVersion);
        toolbarVersion.setText("v" + EmbeddedValues.CLIENT_VERSION);
        toolbarVersion.setContentDescription(
                getString(R.string.client_version, EmbeddedValues.CLIENT_VERSION));

        mainWash = findViewById(R.id.main_wash);
        styleSystemBars();

        navItems = new View[]{
                findViewById(R.id.nav_home),
                findViewById(R.id.nav_stats),
                findViewById(R.id.nav_options),
                findViewById(R.id.nav_logs)};
        PageAdapter pageAdapter = new PageAdapter(getSupportFragmentManager(), navItems.length);

        viewPager = findViewById(R.id.tabs_view_pager);
        // Try and keep all pages of the view pager loaded. For 4 tabs in total the off screen pages
        // max is 3.
        viewPager.setOffscreenPageLimit(3);
        viewPager.setAdapter(pageAdapter);
        for (int i = 0; i < navItems.length; i++) {
            final int position = i;
            navItems[i].setOnClickListener(v -> viewPager.setCurrentItem(position, false));
        }
        // Swipes and taps both land here: keep the bar and the remembered tab in step.
        viewPager.addOnPageChangeListener(new ViewPager.SimpleOnPageChangeListener() {
            @Override
            public void onPageSelected(int position) {
                selectNavItem(position);
                multiProcessPreferences.put(CURRENT_TAB, position);
                positionHelpConnectFab();
                updateWash();
            }
        });
        selectNavItem(0);

        // Switch to last tab when view pager is ready
        viewPager.post(() ->
                viewPager.setCurrentItem(multiProcessPreferences.getInt(CURRENT_TAB, 0), false));

        // Handle current intent only if we are not recreating from saved state
        if (savedInstanceState == null) {
            // Schedule handling current intent when the main view is fully inflated
            getWindow().getDecorView().post(() -> HandleCurrentIntent(getIntent()));

            // Also run permissions check once per app creation and request them if needed.
            // Check suggested workflow for details:
            // https://developer.android.com/training/permissions/requesting#workflow_for_requesting_permissions
            checkPermissions();

            // If we are on Android pre-M or already have coarse location permission, start location
            // update.
            if (Build.VERSION.SDK_INT < Build.VERSION_CODES.M ||
                    ContextCompat.checkSelfPermission(this,
                            Manifest.permission.ACCESS_COARSE_LOCATION) == PermissionChecker.PERMISSION_GRANTED) {
                Location.runCurrentLocationUpdate(this);
            }
        }
    }

    @Override
    public void onDestroy() {
        compositeDisposable.dispose();
        super.onDestroy();
    }

    @Override
    protected void onPause() {
        super.onPause();
        cancelInvalidProxySettingsToast();
        compositeDisposable.clear();
    }

    @Override
    protected void onActivityResult(int requestCode, int resultCode, @Nullable Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (requestCode == REQUEST_CODE_NOTIFICATION_RATIONALE ||
                requestCode == REQUEST_CODE_LOCATION_RATIONALE) {
            // If we are returning from a permission rationale activity, run permissions check
            // when we resume again since the previous check may have been interrupted.
            checkPermissions();
        }
    }

    @Override
    public void onRequestPermissionsResult(int requestCode, @NonNull String[] permissions, @NonNull int[] grantResults) {
        if (requestCode == REQUEST_CODE_PERMISSIONS) {
            // There could be multiple permissions requested, check if we were granted a location
            // one and start location update if so.
            for (int i = 0; i < permissions.length; i++) {
                if (permissions[i].equals(Manifest.permission.ACCESS_COARSE_LOCATION) &&
                        grantResults[i] == PermissionChecker.PERMISSION_GRANTED) {
                    Location.runCurrentLocationUpdate(this);
                }
            }
        }
    }

    @Override
    protected void onResume() {
        super.onResume();
        // Catch a light/dark mode change that happened while the app wasn't running
        DisguiseManager.refreshLauncherIconIfThemeChanged(this);
        // Observe tunnel state changes to update UI
        compositeDisposable.add(getTunnelServiceInteractor().tunnelStateFlowable()
                .observeOn(AndroidSchedulers.mainThread())
                .doOnNext(this::updateServiceStateUI)
                .subscribe());

        // If device supports Psiphon Bump observe tunnel state and update NFC UI and HCE state accordingly
        if (Utils.supportsPsiphonBump(this)) {
            compositeDisposable.add(getTunnelServiceInteractor().tunnelStateFlowable()
                    .observeOn(AndroidSchedulers.mainThread())
                    .doOnNext(this::updatePsiphonBumpState)
                    // disable Psiphon Bump HCE and hide help connect FAB when this subscription is
                    // disposed.
                    .doOnCancel(() -> {
                        updatePsiphonBumpHceState(false);
                        helpConnectFab.setVisibility(View.GONE);
                    })
                    .subscribe());
        }

        // Observe custom proxy validation results to show a toast for invalid ones
        compositeDisposable.add(viewModel.customProxyValidationResultFlowable()
                .observeOn(AndroidSchedulers.mainThread())
                .doOnNext(isValidResult -> {
                    if (!isValidResult) {
                        cancelInvalidProxySettingsToast();
                        invalidProxySettingsToast = Toast.makeText(this,
                                R.string.network_proxy_connect_invalid_values, Toast.LENGTH_SHORT);
                        invalidProxySettingsToast.show();
                    }
                })
                .subscribe());

        // Observe link clicks in the embedded web view to open in the external browser
        compositeDisposable.add(viewModel.externalBrowserUrlFlowable()
                .observeOn(AndroidSchedulers.mainThread())
                .doOnNext(url -> {
                    // Get current tunnel state to create the VPN checker
                    compositeDisposable.add(getTunnelServiceInteractor().tunnelStateFlowable()
                            .take(1)
                            .subscribe(tunnelState -> {
                                VpnAppsUtils.AppTunneledChecker isAppTunneled =
                                        VpnAppsUtils.createAppTunneledCheckerFromTunnelState(
                                        tunnelState);
                                displayBrowser(this, url, isAppTunneled);
                            }));
                })
                .subscribe());

        // Show VPN data collection disclosure and unsafe traffic alerts if needed on resume
        compositeDisposable.add(
                vpnServiceDataCollectionDisclosureCompletable()
                        .andThen(unsafeTrafficAlertsCompletable())
                        .subscribe());
    }

    // Check runtime permissions and show rationales if needed.
    // When we are done with the rationales return granted permissions.
    private  void checkPermissions() {
        // Runtime permissions are only needed on Android M+ (API 23+)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
            List<String> permissionsToRequest = new ArrayList<>();

            // Check if notification permission is granted on Android 13+ (API 33+)
            if (Build.VERSION.SDK_INT >= 33) {
                if (ContextCompat.checkSelfPermission(this,
                        Manifest.permission.POST_NOTIFICATIONS) != PermissionChecker.PERMISSION_GRANTED) {
                    permissionsToRequest.add(Manifest.permission.POST_NOTIFICATIONS);
                    // Check if we should show a rationale for notification permission
                    if (ActivityCompat.shouldShowRequestPermissionRationale(this, Manifest.permission.POST_NOTIFICATIONS)) {
                        // Start notification rationale activity and abort further permission checks and requests.
                        // We will run permission check again when the rationale activity is finished.
                        startActivityForResult(
                                new Intent(this, NotificationPermissionRationaleActivity.class),
                                REQUEST_CODE_NOTIFICATION_RATIONALE);
                        return;
                    }
                }
            }

            // Check if we need coarse location permission
            final AppPreferences mp = new AppPreferences(getApplicationContext());
            int deviceLocationPrecision =  mp.getInt(getString(R.string.deviceLocationPrecisionParameter), 0);

            if (deviceLocationPrecision > 0 && deviceLocationPrecision <= 12 &&
                    ContextCompat.checkSelfPermission(this,
                            Manifest.permission.ACCESS_COARSE_LOCATION) != PermissionChecker.PERMISSION_GRANTED) {
                permissionsToRequest.add(Manifest.permission.ACCESS_COARSE_LOCATION);
                // Check if we should show a rationale for location permission
                if (ActivityCompat.shouldShowRequestPermissionRationale(this, Manifest.permission.ACCESS_COARSE_LOCATION)) {
                    // Start location rationale activity and abort further permission checks and requests.
                    // We will run permissions check again the rationale activity is finished.
                    startActivityForResult(
                            new Intent(this, LocationPermissionRationaleActivity.class),
                            REQUEST_CODE_LOCATION_RATIONALE);
                    return;
                }
            }

            // Request permissions if needed
            if (permissionsToRequest.size() > 0) {
                requestPermissions(permissionsToRequest.toArray(new String[0]), REQUEST_CODE_PERMISSIONS);
            }
        }
    }

    // Completes right away if unsafe traffic alerts preference exists, otherwise displays an alert
    // and waits until the user picks an answer and preference is stored, then completes.
    Completable unsafeTrafficAlertsCompletable() {
        return Completable.create(emitter -> {
            try {
                multiProcessPreferences.getBoolean(getString(R.string.unsafeTrafficAlertsPreference));
                if (!emitter.isDisposed()) {
                    emitter.onComplete();
                }
            } catch (ItemNotFoundException e) {
                LayoutInflater inflater = this.getLayoutInflater();
                View dialogView = inflater.inflate(R.layout.unsafe_traffic_alert_prompt_layout, null);
                TextView tv = dialogView.findViewById(R.id.textViewMore);
                tv.append(String.format(Locale.US, "\n%s", getString(R.string.AboutMalAwareLink)));
                Linkify.addLinks(tv, Linkify.WEB_URLS);

                final AlertDialog alertDialog = new AlertDialog.Builder(this)
                        .setCancelable(false)
                        .setTitle(R.string.unsafe_traffic_alert_prompt_title)
                        .setView(dialogView)
                        // Only emit a completion event if we have a positive or negative response
                        .setPositiveButton(R.string.lbl_yes,
                                (dialog, whichButton) -> {
                                    multiProcessPreferences.put(getString(R.string.unsafeTrafficAlertsPreference), true);
                                    if (!emitter.isDisposed()) {
                                        emitter.onComplete();
                                    }
                                })
                        .setNegativeButton(R.string.lbl_no,
                                (dialog, whichButton) -> {
                                    multiProcessPreferences.put(getString(R.string.unsafeTrafficAlertsPreference), false);
                                    if (!emitter.isDisposed()) {
                                        emitter.onComplete();
                                    }
                                })
                        .show();
                // Also dismiss the alert when subscription is disposed, for example, on orientation
                // change or when the app is backgrounded.
                emitter.setCancellable(() -> {
                    if (alertDialog != null && alertDialog.isShowing()) {
                        alertDialog.dismiss();
                    }
                });
            }
        })
                .subscribeOn(AndroidSchedulers.mainThread());
    }

    // Completes right away if VPN service data collection disclosure has been accepted, otherwise
    // displays a prompt and waits until the user accepts and preference is stored, then completes.
    Completable vpnServiceDataCollectionDisclosureCompletable() {
        return Completable.create(emitter -> {
            if (multiProcessPreferences.getBoolean(getString(R.string.vpnServiceDataCollectionDisclosureAccepted), false) &&
                    !emitter.isDisposed()) {
                emitter.onComplete();
            }
            View dialogView = getLayoutInflater().inflate(R.layout.vpn_data_collection_disclosure_prompt_layout, null);

            String topMessage = String.format(getString(R.string.vpn_data_collection_disclosure_top), getString(R.string.app_name));

            SpannableStringBuilder spannableStringBuilder = new SpannableStringBuilder();
            spannableStringBuilder.append(topMessage);
            spannableStringBuilder.append("\n\n");
            SpannableString bp = new SpannableString(getString(R.string.vpn_data_collection_disclosure_bp1));
            bp.setSpan(new BulletSpan(15), 0, bp.length(), Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
            spannableStringBuilder.append(bp);
            spannableStringBuilder.append("\n\n");
            bp = new SpannableString(getString(R.string.vpn_data_collection_disclosure_bp2));
            bp.setSpan(new BulletSpan(15), 0, bp.length(), Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
            spannableStringBuilder.append(bp);
            ((TextView)dialogView.findViewById(R.id.textView)).setText(spannableStringBuilder);

            final AlertDialog alertDialog = new AlertDialog.Builder(this)
                    .setCancelable(false)
                    .setTitle(R.string.vpn_data_collection_disclosure_prompt_title)
                    .setView(dialogView)
                    // Only emit a completion event if we have a positive response
                    .setPositiveButton(R.string.vpn_data_collection_disclosure_accept_btn_text,
                            (dialog, whichButton) -> {
                                multiProcessPreferences.put(getString(R.string.vpnServiceDataCollectionDisclosureAccepted), true);
                                if (!emitter.isDisposed()) {
                                    emitter.onComplete();
                                }
                            })
                    .show();
            // Also dismiss the alert when subscription is disposed, for example, on orientation
            // change or when the app is backgrounded.
            emitter.setCancellable(() -> {
                if (alertDialog != null && alertDialog.isShowing()) {
                    alertDialog.dismiss();
                }
            });
        })
                .subscribeOn(AndroidSchedulers.mainThread());
    }

    @Override
    protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        HandleCurrentIntent(intent);
    }

    private void updateServiceStateUI(final TunnelState tunnelState) {
        lastTunnelState = tunnelState;
        // Top wash: green when connected, gold while connecting, none otherwise.
        updateWash();
        updateOpenBrowserItem();
    }

    private boolean isConnected(@Nullable TunnelState tunnelState) {
        return tunnelState != null && tunnelState.isRunning()
                && tunnelState.connectionData().isConnected();
    }

    private void updateOpenBrowserItem() {
        if (openBrowserItem != null) {
            openBrowserItem.setEnabled(isConnected(lastTunnelState));
        }
    }

    /** Opens the home page (or just a tunneled browser) while connected. */
    public void openBrowser() {
        TunnelState tunnelState = lastTunnelState;
        if (!isConnected(tunnelState)) {
            return;
        }
        ArrayList<String> homePages = tunnelState.connectionData().homePages();
        String url = homePages != null && homePages.size() > 0 ? homePages.get(0) : null;
        VpnAppsUtils.AppTunneledChecker isAppTunneled =
                VpnAppsUtils.createAppTunneledCheckerFromTunnelState(tunnelState);
        displayBrowser(this, url, isAppTunneled);
    }

    /** Starts the tunnel when it is stopped, stops it otherwise (also cancels connecting). */
    public void toggleTunnel() {
        // While the service is starting or stopping it reports UNKNOWN; ignore taps until
        // the next known state so a quick second tap can't undo the first.
        if (lastTunnelState == null || lastTunnelState.isUnknown()) {
            return;
        }
        compositeDisposable.add(getTunnelServiceInteractor().tunnelStateFlowable()
                .filter(state -> !state.isUnknown())
                .take(1)
                .doOnNext(state -> {
                    if (state.isRunning()) {
                        getTunnelServiceInteractor().stopTunnelService();
                    } else {
                        startTunnel();
                    }
                })
                .subscribe());
    }

    private void selectNavItem(int position) {
        for (int i = 0; i < navItems.length; i++) {
            boolean selected = i == position;
            navItems[i].setSelected(selected);
        }
        ((ImageView) findViewById(R.id.nav_home_icon)).setImageResource(position == 0
                ? R.drawable.ic_home_nav_home_filled : R.drawable.ic_home_nav_home);
    }

    /** The green/gold state wash belongs to Home only; other tabs keep the plain background. */
    private void updateWash() {
        if (mainWash == null) {
            return;
        }
        TunnelState state = lastTunnelState;
        boolean onHome = viewPager == null || viewPager.getCurrentItem() == 0;
        if (onHome && state != null && state.isRunning()) {
            mainWash.setBackgroundResource(state.connectionData().isConnected()
                    ? R.drawable.bg_home_wash_green : R.drawable.bg_home_wash_gold);
            mainWash.setVisibility(View.VISIBLE);
        } else {
            mainWash.setVisibility(View.GONE);
        }
    }

    /** Status bar matches the screen; the system nav bar matches the bottom bar. */
    private void styleSystemBars() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.LOLLIPOP) {
            // Draw behind a transparent status bar so the state wash runs up to the top edge
            // (Android 15 does this anyway); the insets listener below keeps the
            // toolbar below it.
            getWindow().setStatusBarColor(android.graphics.Color.TRANSPARENT);
            getWindow().getDecorView().setSystemUiVisibility(
                    View.SYSTEM_UI_FLAG_LAYOUT_STABLE | View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN);
            // Pre-15 only: with targetSdk 35, Android 15 ignores this and draws edge to edge,
            // so the insets listener below extends the bottom bar under the gesture bar.
            getWindow().setNavigationBarColor(ContextCompat.getColor(this, R.color.home_nav_bg));
        }
        // Handle system-bar insets ourselves instead of fitsSystemWindows: the content
        // keeps the top/side insets, and the bottom bar grows by the bottom inset so the
        // strip behind the gesture bar is home_nav_bg too.
        View mainContent = findViewById(R.id.main_content);
        View bottomBar = findViewById(R.id.main_bottom_bar);
        final int barHeight = bottomBar.getLayoutParams().height;
        ViewCompat.setOnApplyWindowInsetsListener(mainContent, (v, insets) -> {
            androidx.core.graphics.Insets bars = insets.getInsets(
                    WindowInsetsCompat.Type.systemBars() | WindowInsetsCompat.Type.displayCutout());
            v.setPadding(bars.left, bars.top, bars.right, 0);
            bottomBar.setPadding(0, 0, 0, bars.bottom);
            android.view.ViewGroup.LayoutParams lp = bottomBar.getLayoutParams();
            if (lp.height != barHeight + bars.bottom) {
                lp.height = barHeight + bars.bottom;
                bottomBar.setLayoutParams(lp);
            }
            return WindowInsetsCompat.CONSUMED;
        });
        ViewCompat.requestApplyInsets(mainContent);
    }

    /**
     * On Home the help FAB floats just above the server card's real on-screen top, so it
     * never covers the Connect/Cancel button or the "All servers" link, even when Home
     * scrolls (large fonts, small screens). Re-run on every layout pass and scroll.
     * On other tabs, or when the card is scrolled below the fold, it sits in the corner.
     */
    private void positionHelpConnectFab() {
        if (helpConnectFab == null || viewPager == null
                || helpConnectFab.getVisibility() == View.GONE) {
            return;
        }
        float lift = 0;
        View card = viewPager.getCurrentItem() == 0 ? findViewById(R.id.homeServerCard) : null;
        View parent = (View) helpConnectFab.getParent();
        if (card != null && card.isShown() && card.getHeight() > 0 && parent != null) {
            int[] loc = new int[2];
            card.getLocationInWindow(loc);
            int cardTop = loc[1];
            parent.getLocationInWindow(loc);
            int fabBottom = loc[1] + helpConnectFab.getBottom();
            int gap = com.psiphon3.psiphonlibrary.ServerUi.dp(this, 12);
            if (fabBottom + gap > cardTop) {
                // Never push the FAB above the top of its container.
                lift = Math.min(fabBottom + gap - cardTop, helpConnectFab.getTop());
            }
        }
        if (helpConnectFab.getTranslationY() != -lift) {
            helpConnectFab.setTranslationY(-lift);
        }
    }

    // update NFC UI
    private void updatePsiphonBumpState(final TunnelState tunnelState) {
            switch (tunnelState.status()) {
                case RUNNING:
                    TunnelState.ConnectionData connectionData = tunnelState.connectionData();
                    updatePsiphonBumpHceState(connectionData.isConnected());
                    if (connectionData.isConnected()) {
                        helpConnectFab.setVisibility(View.GONE);
                        helpConnectFab.setOnClickListener(null);
                    } else {
                        boolean waitingForNetwork =
                                tunnelState.connectionData().networkConnectionState() ==
                                        TunnelState.ConnectionData.NetworkConnectionState.WAITING_FOR_NETWORK;
                        helpConnectFab.setVisibility(waitingForNetwork ? View.INVISIBLE : View.VISIBLE);
                        helpConnectFab.post(this::positionHelpConnectFab);
                        helpConnectFab.setOnClickListener(waitingForNetwork ? null : view -> {
                            if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.LOLLIPOP) {
                                Intent intent = new Intent(this, PsiphonBumpNfcReaderActivity.class);
                                startActivity(intent);
                            }
                        });
                    }
                    break;
                case STOPPED:
                case UNKNOWN:
                    updatePsiphonBumpHceState(false);
                    helpConnectFab.setVisibility(View.GONE);
                    helpConnectFab.setOnClickListener(null);
                    break;
            }
    }

    // Dynamically register and unregister "Psiphon Nfc" AID for NFC emulation
    // and update Psiphon Bump help UI
    private void updatePsiphonBumpHceState(boolean isConnected) {
        NfcAdapter nfcAdapter = NfcAdapter.getDefaultAdapter(this);
        PackageManager pm = getPackageManager();

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.LOLLIPOP &&
                nfcAdapter != null &&
                pm.hasSystemFeature(PackageManager.FEATURE_NFC_HOST_CARD_EMULATION)) {
            CardEmulation cardEmulation = CardEmulation.getInstance(nfcAdapter);
            if (isConnected) {
                cardEmulation.registerAidsForService(new ComponentName(this, PsiphonHostApduService.class),
                        CardEmulation.CATEGORY_OTHER,
                        Collections.singletonList("50736970686f6e4e6663")); // "PsiphonNfc" hex-encoded
                if (nfcAdapter.isEnabled()) {
                    psiphonBumpHelpState = PsiphonBumpHelpState.ENABLED;
                } else {
                    psiphonBumpHelpState = PsiphonBumpHelpState.NEED_SYSTEM_NFC;
                }
            } else {
                cardEmulation.removeAidsForService(new ComponentName(this, PsiphonHostApduService.class),
                        CardEmulation.CATEGORY_OTHER);
                psiphonBumpHelpState = PsiphonBumpHelpState.DISABLED;
            }
        } else {
            psiphonBumpHelpState = PsiphonBumpHelpState.DISABLED;
        }

        // Update the UI
        updatePsiphonBumpHelpMenuItem(psiphonBumpHelpState);
    }

    private void displayBrowser(Context context, String urlString, VpnAppsUtils.AppTunneledChecker isAppTunneled) {
        // TODO: support multiple home pages in whole device mode. This is
        // disabled due to the case where users haven't set a default browser
        // and will get the prompt once per home page.

        // Prepare browser starting intent.
        Intent browserIntent = new Intent();
        browserIntent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);

        // Try and start a browser that is not excluded from VPN tunneling with an explicit intent
        // first.

        if (TextUtils.isEmpty(urlString)) {
            // If URL is empty, just start the app.
            browserIntent.setAction(Intent.ACTION_MAIN);
        } else {
            // If URL is not empty, start the app and load the URL
            browserIntent.setAction(Intent.ACTION_VIEW);
            browserIntent.setData(Uri.parse(urlString));
        }

        // LinkedHashSet maintains FIFO order and does not allow duplicates.
        Set<String> browserIdsSet = new LinkedHashSet<>();

        // Put Brave first in the ordered set.
        browserIdsSet.add("com.brave.browser");

        // Add all resolved browsers to the set preserving the order.
        browserIdsSet.addAll(VpnAppsUtils.getInstalledWebBrowserPackageIds(getPackageManager()));

        // Put Chrome at the end if it is not already in the set.
        browserIdsSet.add("com.android.chrome");

        // If we have a candidate then set the app package ID for the browser intent and try to
        // start the app with the intent right away.
        for (String id : browserIdsSet) {
            // Check if this browser app is tunneled
            if (isAppTunneled.isAppTunneled(id)) {
                browserIntent.setPackage(id);
                try {
                    context.startActivity(browserIntent);
                    // Return immediately if success.
                    return;
                } catch (ActivityNotFoundException | SecurityException ignored) {
                    // Continue looping if error.
                }
            }
        }

        // We don't have an explicit package ID for the browser intent at this point - let the
        // system handle it with an implicit intent.
        // Note that the browser picked by the system will be most likely not tunneled.

        // Remove the package ID and set intent's action to ACTION_VIEW.
        browserIntent.setPackage(null);
        browserIntent.setAction(Intent.ACTION_VIEW);

        // Specify the URL to load.
        // Since there is no explicit package ID the URL cannot be empty. In this case try loading
        // a special URL 'about:blank'.
        if (!TextUtils.isEmpty(urlString)) {
            browserIntent.setData(Uri.parse(urlString));
        } else {
            browserIntent.setData(Uri.parse("about:blank"));
        }

        try {
            context.startActivity(browserIntent);
        } catch (ActivityNotFoundException | SecurityException ignored) {
            // Fail silently.
        }
    }

    private boolean shouldAutoOpenHomepage() {
        return multiProcessPreferences.getBoolean(getString(R.string.autoOpenHomepagePreference), true);
    }

    private void HandleCurrentIntent(Intent intent) {
        if (intent == null || intent.getAction() == null) {
            return;
        }
        // Handle external deep links first
        // Examples:
        // shirokhorshid://settings
        // shirokhorshid://settings/vpn
        if (handleDeepLinkIntent(intent)) {
            return;
        }

        // MainActivity is exposed to other apps because it is declared as an entry point activity of the app in the manifest.
        // For the purpose of handling internal intents, such as handshake, etc., from the tunnel service we have declared a not
        // exported activity alias 'com.psiphon3.psiphonlibrary.TunnelIntentsHandler' that should act as a proxy for MainActivity.
        // We expect our own intents have a component set to 'com.psiphon3.psiphonlibrary.TunnelIntentsHandler', all other intents
        // should be ignored.
        ComponentName tunnelIntentsActivityComponentName =
                new ComponentName(this, "com.psiphon3.psiphonlibrary.TunnelIntentsHandler");
        if (!tunnelIntentsActivityComponentName.equals(intent.getComponent())) {
            return;
        }

        if (0 == intent.getAction().compareTo(TunnelManager.INTENT_ACTION_HANDSHAKE)) {
            Bundle data = intent.getExtras();
            if (data != null) {
                ArrayList<String> homePages = data.getStringArrayList(TunnelManager.DATA_TUNNEL_STATE_HOME_PAGES);
                if (homePages != null && homePages.size() > 0) {
                    String url = homePages.get(0);
                    // If the URL should not be open in the embedded web view then try and open it
                    // in an external browser. The home tab fragment will make a decision to open
                    // the URL in an embedded web view independently, if needed.
                    if (!shouldLoadInEmbeddedWebView(url)) {
                        // Extract VPN data from bundle
                        VpnAppsUtils.VpnAppsExclusionSetting vpnMode = (VpnAppsUtils.VpnAppsExclusionSetting) data.getSerializable(TunnelManager.DATA_TUNNEL_STATE_VPN_MODE);
                        ArrayList<String> vpnApps = data.getStringArrayList(TunnelManager.DATA_TUNNEL_STATE_VPN_APPS);
                        if (vpnMode == null) {
                            vpnMode = VpnAppsUtils.VpnAppsExclusionSetting.ALL_APPS;
                        }
                        VpnAppsUtils.AppTunneledChecker isAppTunneled = VpnAppsUtils.createAppTunneledChecker(vpnMode, vpnApps);
                        if (shouldAutoOpenHomepage()) {
                            displayBrowser(this, url, isAppTunneled);
                        }
                    } else {
                        selectTabByTag("home");
                    }
                }
            }
        } else if (0 == intent.getAction().compareTo(TunnelManager.INTENT_ACTION_SELECTED_REGION_NOT_AVAILABLE)) {
            // At this point the service should be stopped and the persisted region selection set
            // to PsiphonConstants.REGION_CODE_ANY by TunnelManager, so we only need to update the
            // region selection UI.

            // Switch to settings tab
            selectTabByTag("settings");
            // Signal Rx subscription in the options tab to update available regions list
            viewModel.signalAvailableRegionsUpdate();

            // Show "Selected region unavailable" toast
            Toast toast = Toast.makeText(this, R.string.selected_region_currently_not_available, Toast.LENGTH_LONG);
            toast.setGravity(Gravity.CENTER, 0, 0);
            toast.show();
        } else if (0 == intent.getAction().compareTo(TunnelManager.INTENT_ACTION_VPN_REVOKED)) {
            showVpnAlertDialog(R.string.StatusActivity_VpnRevokedTitle, R.string.StatusActivity_VpnRevokedMessage);
        } else if (0 == intent.getAction().compareTo(TunnelManager.INTENT_ACTION_UNSAFE_TRAFFIC)) {
            // Unsafe traffic intent from service notification
            if (!isFinishing()) {
                // Get subject and action URLs from the intent
                Bundle extras = intent.getExtras();
                ArrayList<String> unsafeTrafficSubjects = null;
                ArrayList<String> unsafeTrafficActionUrls = null;
                if (extras != null) {
                    unsafeTrafficSubjects = extras.getStringArrayList(TunnelManager.DATA_UNSAFE_TRAFFIC_SUBJECTS_LIST);
                    unsafeTrafficActionUrls = extras.getStringArrayList(TunnelManager.DATA_UNSAFE_TRAFFIC_ACTION_URLS_LIST);
                }

                LayoutInflater inflater = this.getLayoutInflater();
                View dialogView = inflater.inflate(R.layout.unsafe_traffic_alert_layout, null);
                TextView tv = dialogView.findViewById(R.id.textView);
                if (unsafeTrafficSubjects != null) {
                    tv.append(String.format(Locale.US, "\n"));
                    for (String unsafeTrafficSubject : unsafeTrafficSubjects) {
                        tv.append(String.format(Locale.US, "%s\n", unsafeTrafficSubject));
                    }
                }
                if (unsafeTrafficActionUrls != null) {
                    for (String unsafeTrafficActionUrl : unsafeTrafficActionUrls) {
                        tv.append(String.format(Locale.US, "\n%s", unsafeTrafficActionUrl));
                    }
                }
                Linkify.addLinks(tv, Linkify.WEB_URLS);

                new AlertDialog.Builder(this)
                        .setCancelable(true)
                        .setIcon(R.drawable.ic_psiphon_alert_notification)
                        .setTitle(R.string.unsafe_traffic_alert_dialog_title)
                        .setView(dialogView)
                        .setPositiveButton(android.R.string.ok, null)
                        .show();
            }
        } else if (0 == intent.getAction().compareTo(TunnelManager.INTENT_ACTION_UPSTREAM_PROXY_ERROR)) {
            // Switch to Logs tab where upstream proxy error(s) will be posted and show a generic
            // upstream proxy alert dialog once.
            selectTabByTag("logs");
            if ((upstreamProxyErrorAlertDialog == null || !upstreamProxyErrorAlertDialog.isShowing()) && !isFinishing()) {
                upstreamProxyErrorAlertDialog = new AlertDialog.Builder(this)
                        .setCancelable(true)
                        .setIcon(R.drawable.ic_psiphon_alert_notification)
                        .setTitle(R.string.upstream_proxy_error_alert_title)
                        .setMessage(R.string.upstream_proxy_error_alert_message)
                        .setPositiveButton(android.R.string.ok, null)
                        .create();
                upstreamProxyErrorAlertDialog.show();
            }
        }
    }

    private boolean handleDeepLinkIntent(@NonNull Intent intent) {
        final String FWD_SLASH = "/";

        final String PSIPHON_SCHEME = "psiphon";

        final String SETTINGS_HOST = "settings";
        final String SETTINGS_PATH_VPN = "/vpn";
        final String SETTINGS_PATH_PROXY = "/proxy";
        final String SETTINGS_PATH_MORE_OPTIONS = "/more-options";

        Uri intentUri = intent.getData();
        // Check if this is a deep link intent we can handle
        if (!Intent.ACTION_VIEW.equals(intent.getAction()) ||
                intentUri == null ||
                !PSIPHON_SCHEME.equals(intentUri.getScheme())) {
            // Intent not handled
            return false;
        }

        String path = intentUri.getPath();

        switch (intentUri.getHost()) {
            case SETTINGS_HOST:
                selectTabByTag("settings");
                if (path != null) {
                    // If uri path is "/vpn" or "/vpn/.*" then signal to navigate to VPN settings screen.
                    // If the path is "/proxy" or "/proxy/.*" then signal to navigate to Proxy settings screen.
                    // If the path is "/more-options" or "/more-options/.*" then signal to navigate to More Options screen.
                    if (path.equals(SETTINGS_PATH_VPN) || path.startsWith(SETTINGS_PATH_VPN + FWD_SLASH)) {
                        viewModel.signalOpenVpnSettings();
                    } else if (path.equals(SETTINGS_PATH_PROXY) || path.startsWith(SETTINGS_PATH_PROXY + FWD_SLASH)) {
                        viewModel.signalOpenProxySettings();
                    } else if (path.equals(SETTINGS_PATH_MORE_OPTIONS) || path.startsWith(SETTINGS_PATH_MORE_OPTIONS)) {
                        viewModel.signalOpenMoreOptions();
                    }
                }
                // intent handled
                return true;
        }
        // intent not handled
        return false;
    }

    @Override
    public void startTunnel() {
        // Don't start if custom proxy settings is selected and values are invalid
        if (!viewModel.validateCustomProxySettings()) {
            return;
        }
        super.startTunnel();
    }

    private void cancelInvalidProxySettingsToast() {
        if (invalidProxySettingsToast != null) {
            View toastView = invalidProxySettingsToast.getView();
            if (toastView != null) {
                if (toastView.isShown()) {
                    invalidProxySettingsToast.cancel();
                }
            }
        }
    }

    public static boolean shouldLoadInEmbeddedWebView(String url) {
        for (String homeTabUrlExclusion : EmbeddedValues.HOME_TAB_URL_EXCLUSIONS) {
            if (url.contains(homeTabUrlExclusion)) {
                return false;
            }
        }
        return true;
    }

    public void selectTabByTag(@NonNull Object tag) {
        viewPager.post(() -> {
            for (int i = 0; i < TAB_TAGS.length; i++) {
                if (tag.equals(TAB_TAGS[i])) {
                    viewPager.setCurrentItem(i, true);
                }
            }
        });
    }


    static class PageAdapter extends FragmentPagerAdapter {
        private int numOfTabs;

        PageAdapter(FragmentManager fm, int numOfTabs) {
            super(fm, BEHAVIOR_RESUME_ONLY_CURRENT_FRAGMENT);
            this.numOfTabs = numOfTabs;
        }

        @Override
        public Fragment getItem(int position) {
            switch (position) {
                case 0:
                    return new HomeTabFragment();
                case 1:
                    return new StatisticsTabFragment();
                case 2:
                    return new OptionsTabFragment();
                case 3:
                    return new LogsTabFragment();
                default:
                    return null;
            }
        }

        @Override
        public int getCount() {
            return numOfTabs;
        }
    }
}
