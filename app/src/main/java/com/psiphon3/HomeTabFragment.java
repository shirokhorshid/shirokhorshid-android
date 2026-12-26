/*
 * Copyright (c) 2022, Psiphon Inc.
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

import android.animation.ObjectAnimator;
import android.animation.ValueAnimator;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.content.Intent;
import android.content.res.ColorStateList;
import android.graphics.ColorMatrix;
import android.graphics.ColorMatrixColorFilter;
import android.graphics.Typeface;
import android.net.ConnectivityManager;
import android.net.LinkProperties;
import android.net.Network;
import android.net.NetworkCapabilities;
import android.net.wifi.WifiInfo;
import android.net.wifi.WifiManager;
import android.os.Build;
import android.os.Bundle;
import android.text.SpannableString;
import android.text.SpannableStringBuilder;
import android.text.Spanned;
import android.text.TextUtils;
import android.text.style.ForegroundColorSpan;
import android.text.style.TypefaceSpan;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.view.animation.AccelerateDecelerateInterpolator;
import android.view.animation.AnimationUtils;
import android.view.animation.LinearInterpolator;
import android.webkit.WebChromeClient;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import android.widget.ImageButton;
import android.widget.ImageView;
import android.widget.ProgressBar;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;
import android.widget.ViewFlipper;

import androidx.annotation.ColorRes;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.core.content.ContextCompat;
import androidx.core.graphics.Insets;
import androidx.core.view.ViewCompat;
import androidx.core.view.accessibility.AccessibilityNodeInfoCompat;
import androidx.core.view.WindowInsetsCompat;
import androidx.core.widget.ImageViewCompat;
import androidx.fragment.app.Fragment;
import androidx.lifecycle.ViewModelProvider;
import androidx.recyclerview.widget.LinearLayoutManager;
import androidx.recyclerview.widget.RecyclerView;

import com.google.android.material.bottomsheet.BottomSheetBehavior;
import com.google.android.material.bottomsheet.BottomSheetDialog;
import com.psiphon3.psiphonlibrary.DataTransferStats;
import com.psiphon3.psiphonlibrary.DisguiseManager;
import com.psiphon3.psiphonlibrary.ExitIpLookup;
import com.psiphon3.psiphonlibrary.LocalizedActivities;
import com.psiphon3.psiphonlibrary.PsiphonConstants;
import com.psiphon3.psiphonlibrary.RegionListPreference;
import com.psiphon3.psiphonlibrary.ServerHistoryStore;
import com.psiphon3.psiphonlibrary.ServerUi;
import com.psiphon3.psiphonlibrary.ServersActivity;
import com.psiphon3.psiphonlibrary.Utils;

import net.grandcentrix.tray.AppPreferences;
import net.grandcentrix.tray.core.OnTrayPreferenceChangeListener;

import java.net.Inet4Address;
import java.net.InetAddress;
import java.net.NetworkInterface;
import java.net.SocketException;
import java.util.Collections;
import java.util.Enumeration;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Timer;
import java.util.TimerTask;
import java.util.concurrent.TimeUnit;

import io.reactivex.Flowable;
import io.reactivex.Single;
import io.reactivex.android.schedulers.AndroidSchedulers;
import io.reactivex.disposables.CompositeDisposable;
import io.reactivex.disposables.Disposable;
import io.reactivex.schedulers.Schedulers;

public class HomeTabFragment extends Fragment {
    private static final Typeface MEDIUM = Typeface.create("sans-serif-medium", Typeface.NORMAL);

    /** What the Home screen shows; derived from TunnelState in {@link #uiStateOf}. */
    private enum UiState { UNKNOWN, OFF, CONNECTING, WAITING_FOR_NETWORK, CONNECTED }

    private MainActivityViewModel viewModel;
    private ViewFlipper sponsorViewFlipper;
    private ScrollView statusLayout;
    private ImageView statusViewImage;
    private View mainView;
    private SponsorHomePage sponsorHomePage;
    private boolean isWebViewLoaded = false;
    private final CompositeDisposable compositeDisposable = new CompositeDisposable();

    // State block
    private ImageView stateIcon;
    private TextView stateTitle;
    private TextView metaText;
    private View metaStats;
    private TextView statDuration;
    private TextView statSent;
    private TextView statReceived;
    @Nullable
    private ObjectAnimator spinAnimator;

    // Card
    private View serverCard;
    private TextView cardLabel;
    private View serverChip;
    private View serverBolt;
    private TextView serverRegion;
    private TextView serverName;
    // The server row doubles as the region picker while not connected.
    private View serverRow;
    private TextView regionChange;
    @Nullable
    private BottomSheetDialog regionSheet;
    private TextView serverMeta;
    private ImageButton serverPin;
    private ImageButton serverAvoid;
    private View avoidedRow;
    private TextView avoidedSwitch;
    private TextView avoidedUndo;
    private View sharingRow;
    private View progress;
    private View progressFill;
    @Nullable
    private ObjectAnimator progressAnimator;
    private TextView connectButton;

    private ServerHistoryStore serverStore;
    @Nullable
    private TunnelState lastTunnelState;
    private UiState uiState = UiState.UNKNOWN;
    private boolean tunnelConnected = false;
    // State of the current server before "Avoid" was tapped on the card, for Undo.
    private ServerHistoryStore.Entry avoidUndoSnapshot;
    // Tray keeps listeners in a WeakHashMap: hold a strong reference.
    private final OnTrayPreferenceChangeListener serverStoreListener = items -> renderCard();

    // Exit IP on the card: looked up only when tapped, kept in memory for the current server.
    private enum ExitIpState { IDLE, CHECKING, SHOWN, FAILED }
    private View exitIpRow;
    private TextView exitIpValue;
    private ExitIpState exitIpState = ExitIpState.IDLE;
    @Nullable
    private String exitIp;
    // The server code the exit IP state belongs to; a different server resets it.
    @Nullable
    private String exitIpCode;
    @Nullable
    private Disposable exitIpLookup;
    private int tunnelHttpProxyPort = 0;

    // LAN sharing: details live in a bottom sheet opened from the card's Sharing row.
    @Nullable
    private BottomSheetDialog lanProxySheet;
    // True while the latest raw tunnel state is UNKNOWN (starting, stopping or rebinding).
    private boolean tunnelBusy = true;

    @Nullable
    @Override
    public View onCreateView(@NonNull LayoutInflater inflater, @Nullable ViewGroup container, @Nullable Bundle savedInstanceState) {
        return inflater.inflate(R.layout.home_tab_layout, container, false);
    }

    @Override
    public void onViewCreated(@NonNull View view, @Nullable Bundle savedInstanceState) {
        super.onViewCreated(view, savedInstanceState);
        mainView = view;

        sponsorViewFlipper = view.findViewById(R.id.sponsorViewFlipper);
        sponsorViewFlipper.setInAnimation(AnimationUtils.loadAnimation(requireContext(), android.R.anim.slide_in_left));
        sponsorViewFlipper.setOutAnimation(AnimationUtils.loadAnimation(requireContext(), android.R.anim.slide_out_right));

        statusLayout = view.findViewById(R.id.statusLayout);
        statusViewImage = view.findViewById(R.id.statusViewImage);

        stateIcon = view.findViewById(R.id.homeStateIcon);
        stateTitle = view.findViewById(R.id.homeStateTitle);
        metaText = view.findViewById(R.id.homeMetaText);
        metaStats = view.findViewById(R.id.homeMetaStats);
        statDuration = view.findViewById(R.id.homeStatDuration);
        statSent = view.findViewById(R.id.homeStatSent);
        statReceived = view.findViewById(R.id.homeStatReceived);

        serverCard = view.findViewById(R.id.homeServerCard);
        cardLabel = view.findViewById(R.id.homeCardLabel);
        serverChip = view.findViewById(R.id.homeServerChip);
        serverBolt = view.findViewById(R.id.homeServerBolt);
        serverRegion = view.findViewById(R.id.homeServerRegion);
        serverName = view.findViewById(R.id.homeServerName);
        serverRow = view.findViewById(R.id.homeServerRow);
        regionChange = view.findViewById(R.id.homeRegionChange);
        serverMeta = view.findViewById(R.id.homeServerMeta);
        serverPin = view.findViewById(R.id.homeServerPin);
        serverAvoid = view.findViewById(R.id.homeServerAvoid);
        exitIpRow = view.findViewById(R.id.homeExitIpRow);
        exitIpValue = view.findViewById(R.id.homeExitIpValue);
        avoidedRow = view.findViewById(R.id.homeAvoidedRow);
        avoidedSwitch = view.findViewById(R.id.homeAvoidedSwitch);
        avoidedUndo = view.findViewById(R.id.homeAvoidedUndo);
        sharingRow = view.findViewById(R.id.homeSharingRow);
        progress = view.findViewById(R.id.homeProgress);
        progressFill = view.findViewById(R.id.homeProgressFill);
        connectButton = view.findViewById(R.id.homeConnectButton);

        exitIpRow.setOnClickListener(v -> onExitIpTapped());
        sharingRow.setOnClickListener(v -> showLanProxySheet());
        serverRow.setOnClickListener(v -> showRegionSheet());
        avoidedSwitch.setOnClickListener(v -> switchServerNow());
        view.findViewById(R.id.homeAllServers).setOnClickListener(v ->
                startActivity(new Intent(requireContext(), ServersActivity.class)));
        connectButton.setOnClickListener(v -> {
            if (getActivity() instanceof MainActivity) {
                ((MainActivity) getActivity()).toggleTunnel();
            }
        });
        serverStore = new ServerHistoryStore(requireContext());

        viewModel = new ViewModelProvider(requireActivity(),
                new ViewModelProvider.AndroidViewModelFactory(requireActivity().getApplication()))
                .get(MainActivityViewModel.class);
        render();
    }

    @Override
    public void onPause() {
        super.onPause();
        compositeDisposable.clear();
        serverStore.unregisterListener(serverStoreListener);
        stopAnimations();
    }

    @Override
    public void onResume() {
        super.onResume();
        serverStore.registerListener(serverStoreListener);
        applyEmblemArt();
        // Animations were stopped in onPause; redraw the kept state to restart them.
        render();

        LocalizedActivities.AppCompatActivity activity =
                (LocalizedActivities.AppCompatActivity) requireActivity();

        // Wait for a connected stats bundle. Tunnel state can arrive first, and
        // the UI singleton may still contain the previous session's counters.
        metaStats.setVisibility(uiState == UiState.CONNECTED ? View.INVISIBLE : View.GONE);
        compositeDisposable.add(activity.getTunnelServiceInteractor().dataStatsFlowable()
                .observeOn(AndroidSchedulers.mainThread())
                .doOnNext(isConnected -> {
                    if (isConnected && uiState == UiState.CONNECTED) {
                        updateStats();
                        metaStats.setVisibility(View.VISIBLE);
                    } else {
                        metaStats.setVisibility(View.GONE);
                    }
                })
                .subscribe());

        // Observes tunnel state changes and updates the status UI,
        // also loads sponsor home pages in the embedded web view if needed.
        compositeDisposable.add(activity.getTunnelServiceInteractor().tunnelStateFlowable()
                .observeOn(AndroidSchedulers.mainThread())
                .doOnNext(tunnelState -> {
                    // UNKNOWN can mean shutdown or a rebind. Never keep showing a
                    // connected tunnel or its actions after losing confirmation.
                    tunnelBusy = tunnelState.isUnknown();
                    if (tunnelBusy && uiState != UiState.CONNECTED && uiState != UiState.UNKNOWN) {
                        applyButtonEnabled();
                        return;
                    }
                    lastTunnelState = tunnelState;
                    tunnelConnected = tunnelState.isRunning() && tunnelState.connectionData().isConnected();
                    tunnelHttpProxyPort = tunnelConnected ? tunnelState.connectionData().httpPort() : 0;
                    render();
                })
                // Check for URLs to be opened in the embedded web view.
                .doOnNext(tunnelState -> {
                    // If the tunnel is either stopped or running but not connected
                    // then stop loading the sponsor page and flip to status view.
                    if (tunnelState.isStopped() ||
                            (tunnelState.isRunning() && !tunnelState.connectionData().isConnected())) {
                        if (sponsorHomePage != null) {
                            sponsorHomePage.stop();
                        }
                        boolean isShowingWebView = sponsorViewFlipper.getCurrentView() != statusLayout;
                        if (isShowingWebView) {
                            sponsorViewFlipper.showNext();
                        }
                        // Also reset isWebViewLoaded
                        isWebViewLoaded = false;
                    }
                })
                // Load the embedded web view if needed
                .switchMap(tunnelState -> {
                    // Check if tunnel is connected
                    // Sponsor home pages disabled in Shir o Khorshid — these are
                    // Psiphon Inc promotional pages (e.g. "Install Conduit" prompts)
                    // that are not appropriate for this community build.
                    return Flowable.<String>empty();
                })
                .doOnNext(this::loadEmbeddedWebView)
                .subscribe());
    }

    @Override
    public void onDestroy() {
        super.onDestroy();
        compositeDisposable.dispose();
        resetExitIp(null);
        stopAnimations();
        if (lanProxySheet != null) {
            lanProxySheet.dismiss();
        }
        if (regionSheet != null) {
            regionSheet.dismiss();
        }
        if (sponsorHomePage != null) {
            sponsorHomePage.stop();
        }
    }

    private static UiState uiStateOf(@Nullable TunnelState tunnelState) {
        if (tunnelState == null || tunnelState.isUnknown()) {
            return UiState.UNKNOWN;
        }
        if (!tunnelState.isRunning()) {
            return UiState.OFF;
        }
        TunnelState.ConnectionData data = tunnelState.connectionData();
        if (data.isConnected()) {
            return UiState.CONNECTED;
        }
        return data.networkConnectionState() ==
                TunnelState.ConnectionData.NetworkConnectionState.WAITING_FOR_NETWORK
                ? UiState.WAITING_FOR_NETWORK : UiState.CONNECTING;
    }

    /** Draws the whole screen for the last tunnel state. */
    private void render() {
        if (getContext() == null || stateTitle == null) {
            return;
        }
        uiState = uiStateOf(lastTunnelState);
        Map<String, ServerHistoryStore.Entry> all = serverStore.loadAll();
        renderStateBlock(all);
        renderEmblem();
        renderCard(all);
    }

    private void renderStateBlock(Map<String, ServerHistoryStore.Entry> all) {
        Context context = requireContext();
        int iconRes;
        @ColorRes int color;
        int titleRes;
        boolean spin = false;
        CharSequence meta = null;
        switch (uiState) {
            case CONNECTED:
                iconRes = R.drawable.ic_home_lock;
                color = R.color.home_green;
                titleRes = R.string.home_state_connected;
                break;
            case CONNECTING:
                iconRes = R.drawable.ic_home_progress;
                color = R.color.home_gold;
                titleRes = R.string.home_state_connecting;
                spin = true;
                meta = tryingServersLine(context);
                break;
            case WAITING_FOR_NETWORK:
                iconRes = R.drawable.ic_home_wifi_off;
                color = R.color.home_gold;
                titleRes = R.string.home_state_waiting;
                meta = getString(R.string.home_waiting_meta);
                break;
            case OFF:
                iconRes = R.drawable.ic_home_lock_open;
                color = R.color.home_text;
                titleRes = R.string.home_state_off;
                long last = lastConnectedAt(all);
                if (last > 0) {
                    meta = getString(R.string.home_last_connected, ServerUi.relativeTime(context, last));
                }
                break;
            default:
                iconRes = R.drawable.ic_home_lock_open;
                color = R.color.home_text2;
                titleRes = R.string.waiting;
                break;
        }
        stateIcon.setImageResource(iconRes);
        ImageViewCompat.setImageTintList(stateIcon,
                ColorStateList.valueOf(ContextCompat.getColor(context, color)));
        stateTitle.setText(titleRes);
        stateTitle.setTextColor(ContextCompat.getColor(context, color));
        metaText.setText(meta);
        metaText.setVisibility(meta != null ? View.VISIBLE : View.GONE);
        if (uiState != UiState.CONNECTED) {
            metaStats.setVisibility(View.GONE);
        } else if (metaStats.getVisibility() == View.GONE) {
            // Reserve the line while waiting for the first sample to avoid a layout jump.
            metaStats.setVisibility(View.INVISIBLE);
        }
        if (spin) {
            if (spinAnimator == null) {
                spinAnimator = ObjectAnimator.ofFloat(stateIcon, View.ROTATION, 0f, 360f);
                spinAnimator.setDuration(1000);
                spinAnimator.setInterpolator(new LinearInterpolator());
                spinAnimator.setRepeatCount(ValueAnimator.INFINITE);
                spinAnimator.start();
            }
        } else {
            if (spinAnimator != null) {
                spinAnimator.cancel();
                spinAnimator = null;
            }
            stateIcon.setRotation(0f);
        }
    }

    /** "Trying servers · 30 at once", or just "Trying servers" when beast mode is off. */
    private CharSequence tryingServersLine(Context context) {
        AppPreferences prefs = new AppPreferences(context);
        if (!prefs.getBoolean(getString(R.string.beastModePreference), true)) {
            return getString(R.string.home_trying_servers);
        }
        int workers;
        try {
            workers = Integer.parseInt(prefs.getString(getString(R.string.beastModeWorkersPreference), "30").trim());
        } catch (NumberFormatException e) {
            workers = 30;
        }
        if (workers <= 0) {
            return getString(R.string.home_trying_servers);
        }
        String n = String.format(Locale.getDefault(), "%d", workers);
        String line = getString(R.string.home_trying_servers_at_once, n);
        SpannableString sp = new SpannableString(line);
        int at = line.indexOf(n);
        if (at >= 0) {
            sp.setSpan(new ForegroundColorSpan(ContextCompat.getColor(context, R.color.home_text)),
                    at, at + n.length(), Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
        }
        return sp;
    }

    private static long lastConnectedAt(Map<String, ServerHistoryStore.Entry> all) {
        long last = 0;
        for (ServerHistoryStore.Entry e : all.values()) {
            last = Math.max(last, e.lastUsed);
        }
        return last;
    }

    /**
     * With the "1819" app icon chosen, Home shows the same ribbon behind the Lion and Sun.
     * The icon can change in Options while Home is paused, so this runs on every resume.
     */
    private void applyEmblemArt() {
        if (statusViewImage == null) {
            return;
        }
        boolean ribbon = DisguiseManager.IDENTITY_1819.equals(
                DisguiseManager.getCurrentIdentity(requireContext()));
        statusViewImage.setImageResource(ribbon ? R.drawable.home_emblem_1819 : R.drawable.lion_and_sun);
        ViewGroup.LayoutParams lp = statusViewImage.getLayoutParams();
        int width = Math.round((ribbon ? 240 : 184) * getResources().getDisplayMetrics().density);
        if (lp.width != width) {
            lp.width = width;
            statusViewImage.setLayoutParams(lp);
        }
    }

    /** Grey and faint when off, gold at 60% while connecting, full gold when connected. */
    private void renderEmblem() {
        if (uiState == UiState.CONNECTED) {
            statusViewImage.clearColorFilter();
            statusViewImage.setAlpha(1f);
        } else if (uiState == UiState.CONNECTING || uiState == UiState.WAITING_FOR_NETWORK) {
            statusViewImage.clearColorFilter();
            statusViewImage.setAlpha(0.6f);
        } else {
            ColorMatrix grey = new ColorMatrix();
            grey.setSaturation(0f);
            statusViewImage.setColorFilter(new ColorMatrixColorFilter(grey));
            statusViewImage.setAlpha(0.32f);
        }
    }

    /** Connected duration and bytes; cheap, runs on every stats tick. */
    private void updateStats() {
        if (statDuration == null || uiState != UiState.CONNECTED) {
            return;
        }
        DataTransferStats.DataTransferStatsForUI stats = DataTransferStats.getDataTransferStatsForUI();
        String duration = formatDuration(stats.getElapsedTime());
        String sent = Utils.byteCountToDisplaySize(stats.getTotalBytesSent(), false);
        String received = Utils.byteCountToDisplaySize(stats.getTotalBytesReceived(), false);
        statDuration.setText(duration);
        statSent.setText(sent);
        statReceived.setText(received);
        metaStats.setContentDescription(getString(R.string.home_stats_description, duration, sent, received));
    }

    /** "12 min", "1 h 5 min". */
    private String formatDuration(long millis) {
        long minutes = TimeUnit.MILLISECONDS.toMinutes(Math.max(0, millis));
        if (minutes < 60) {
            return getString(R.string.home_duration_min, (int) minutes);
        }
        return getString(R.string.home_duration_h_min, (int) (minutes / 60), (int) (minutes % 60));
    }

    private void renderCard() {
        if (serverCard == null || getContext() == null) {
            return;
        }
        renderCard(serverStore.loadAll());
    }

    private void renderCard(Map<String, ServerHistoryStore.Entry> all) {
        if (serverCard == null || getContext() == null) {
            return;
        }
        Context context = requireContext();

        switch (uiState) {
            case CONNECTED:
                cardLabel.setText(R.string.home_card_connected_through);
                break;
            case CONNECTING:
            case WAITING_FOR_NETWORK:
                cardLabel.setText(R.string.home_card_connecting_to);
                break;
            default:
                cardLabel.setText(R.string.home_card_connect_to);
                break;
        }

        ServerHistoryStore.Current current = tunnelConnected ? serverStore.getCurrent() : null;
        boolean avoided = false;
        if (current == null) {
            avoidUndoSnapshot = null;
            resetExitIp(null);
            bindTarget(context, all);
        } else {
            avoided = bindCurrentServer(context, current);
        }
        exitIpRow.setVisibility(current != null && !avoided ? View.VISIBLE : View.GONE);
        avoidedRow.setVisibility(current != null && avoided ? View.VISIBLE : View.GONE);
        boolean sharing = lanProxyAvailable() && getLanIpAddress(context) != null;
        sharingRow.setVisibility(sharing ? View.VISIBLE : View.GONE);
        if (lanProxySheet != null && lanProxySheet.isShowing() && !sharing) {
            lanProxySheet.dismiss();
        }

        boolean connecting = uiState == UiState.CONNECTING;
        progress.setVisibility(connecting ? View.VISIBLE : View.GONE);
        if (connecting) {
            startProgressAnimation();
        } else {
            stopProgressAnimation();
        }

        bindButton(context);
    }

    /** Not connected (or the server isn't known yet): what Connect will aim for. */
    private void bindTarget(Context context, Map<String, ServerHistoryStore.Entry> all) {
        serverPin.setVisibility(View.GONE);
        serverAvoid.setVisibility(View.GONE);
        serverName.setAlpha(1f);
        String egress = new AppPreferences(context).getString(
                getString(R.string.egressRegionPreference), PsiphonConstants.REGION_CODE_ANY);
        if (!TextUtils.isEmpty(egress) && !PsiphonConstants.REGION_CODE_ANY.equals(egress)) {
            showRegionChip(egress);
            serverName.setText(RegionListPreference.getRegionName(context, egress));
            serverMeta.setText(R.string.home_egress_detail);
            return;
        }
        serverChip.setBackgroundResource(R.drawable.bg_home_chip_gold);
        serverBolt.setVisibility(View.VISIBLE);
        serverRegion.setVisibility(View.GONE);
        serverName.setText(R.string.home_best_performance);
        int pinned = ServerHistoryStore.pinned(all).size();
        if (pinned > 0) {
            serverMeta.setText(getString(R.string.home_best_performance_pinned, pinned));
        } else {
            serverMeta.setText(R.string.home_best_performance_detail);
        }
    }

    private void showRegionChip(String region) {
        serverChip.setBackgroundResource(R.drawable.bg_home_chip);
        serverBolt.setVisibility(View.GONE);
        serverRegion.setVisibility(View.VISIBLE);
        serverRegion.setText(region.toUpperCase(Locale.US));
    }

    /** Connected through a known server. Returns true when that server is avoided. */
    private boolean bindCurrentServer(Context context, ServerHistoryStore.Current current) {
        if (!current.code.equals(exitIpCode)) {
            resetExitIp(current.code);
        }
        bindExitIp();
        ServerHistoryStore.Entry entry = serverStore.get(current.code);
        ServerHistoryStore.State state = entry != null ? entry.state : ServerHistoryStore.State.NONE;
        String region = entry != null && !TextUtils.isEmpty(entry.region) ? entry.region : current.region;
        String protocol = entry != null && !TextUtils.isEmpty(entry.protocol) ? entry.protocol : current.protocol;
        if (avoidUndoSnapshot != null && !avoidUndoSnapshot.code.equals(current.code)) {
            avoidUndoSnapshot = null;
        }

        if (TextUtils.isEmpty(region)) {
            serverChip.setBackgroundResource(R.drawable.bg_home_chip);
            serverBolt.setVisibility(View.GONE);
            serverRegion.setVisibility(View.GONE);
            serverName.setText(ServerUi.code(current.code));
        } else {
            showRegionChip(region);
            serverName.setText(RegionListPreference.getRegionName(context, region));
        }

        if (state == ServerHistoryStore.State.AVOIDED) {
            // Pin/avoid changes only reach tunnel-core when the tunnel is (re)configured. If
            // the avoid is newer than the running config, it hasn't been applied yet; only an
            // avoid the tunnel already knew about means nothing else answered.
            boolean avoidedNow = entry.stateChangedAt > serverStore.getConfigAt();
            serverMeta.setText(avoidedNow ? R.string.home_server_avoided_meta
                    : R.string.home_server_avoided_fallback);
            serverName.setAlpha(0.6f);
            serverPin.setVisibility(View.GONE);
            serverAvoid.setVisibility(View.GONE);

            boolean canUndo = avoidedNow && avoidUndoSnapshot != null;
            avoidedUndo.setText(canUndo ? R.string.servers_undo : R.string.home_server_stop_avoiding);
            avoidedUndo.setOnClickListener(v -> {
                ServerHistoryStore.Entry snapshot = avoidUndoSnapshot;
                avoidUndoSnapshot = null;
                if (snapshot != null && snapshot.code.equals(current.code)) {
                    serverStore.restore(snapshot);
                } else {
                    serverStore.setState(current.code, ServerHistoryStore.State.NONE);
                }
                renderCard();
            });
            return true;
        }

        serverMeta.setText(codeAndProtocol(context, current.code, protocol));
        serverName.setAlpha(1f);
        boolean pinned = state == ServerHistoryStore.State.PINNED;
        serverPin.setVisibility(View.VISIBLE);
        serverAvoid.setVisibility(View.VISIBLE);
        serverPin.setImageResource(pinned ? R.drawable.ic_server_pin : R.drawable.ic_server_pin_outline);
        ImageViewCompat.setImageTintList(serverPin, ColorStateList.valueOf(ContextCompat.getColor(context,
                pinned ? R.color.home_gold : R.color.home_text2)));
        serverPin.setContentDescription(getString(pinned ? R.string.home_server_pinned : R.string.home_server_pin));
        ViewCompat.setStateDescription(serverPin, null);
        serverPin.setOnClickListener(v -> {
            serverStore.setState(current.code, pinned
                    ? ServerHistoryStore.State.NONE : ServerHistoryStore.State.PINNED);
            renderCard();
        });
        serverAvoid.setOnClickListener(v -> {
            ServerHistoryStore.Entry before = serverStore.get(current.code);
            avoidUndoSnapshot = before != null ? before.copy() : null;
            serverStore.setState(current.code, ServerHistoryStore.State.AVOIDED);
            renderCard();
        });
        return false;
    }

    /** "EN0H-M9 · INPROXY-WEBRTC-OSSH": the code in mono and primary text, both left-to-right. */
    private static CharSequence codeAndProtocol(Context context, String code, String protocol) {
        SpannableStringBuilder sb = new SpannableStringBuilder();
        sb.append(ServerUi.code(code));
        sb.setSpan(new TypefaceSpan("monospace"), 0, sb.length(), Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
        sb.setSpan(new ForegroundColorSpan(ContextCompat.getColor(context, R.color.home_text)),
                0, sb.length(), Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
        if (!TextUtils.isEmpty(protocol)) {
            sb.append(" · ");
            sb.append(ServerUi.ltr(protocol));
        }
        return sb;
    }

    private void bindButton(Context context) {
        int textRes;
        boolean gold;
        switch (uiState) {
            case OFF:
                textRes = R.string.home_connect;
                gold = true;
                break;
            case CONNECTING:
            case WAITING_FOR_NETWORK:
                textRes = R.string.home_cancel;
                gold = false;
                break;
            case CONNECTED:
                textRes = R.string.home_disconnect;
                gold = false;
                break;
            default:
                textRes = R.string.waiting;
                gold = false;
                break;
        }
        connectButton.setText(textRes);
        connectButton.setBackgroundResource(gold ? R.drawable.bg_home_btn_gold : R.drawable.bg_home_btn_neutral);
        connectButton.setTextColor(ContextCompat.getColor(context, gold ? R.color.home_on_gold : R.color.home_text));
        applyButtonEnabled();
    }

    private void applyButtonEnabled() {
        if (connectButton == null) {
            return;
        }
        boolean enabled = uiState != UiState.UNKNOWN && !tunnelBusy;
        connectButton.setEnabled(enabled);
        connectButton.setAlpha(enabled ? 1f : 0.5f);
        applyRegionPickerEnabled();
    }

    /**
     * The region can be changed from Home only while the tunnel is stopped and settled.
     * Changing it while connecting or connected would need a reconnect: Options handles that.
     */
    private boolean regionPickable() {
        return uiState == UiState.OFF && !tunnelBusy && !tunnelConnected;
    }

    private void applyRegionPickerEnabled() {
        if (serverRow == null) {
            return;
        }
        boolean pickable = regionPickable();
        serverRow.setClickable(pickable);
        serverRow.setFocusable(pickable);
        // Only announce "change region" while the row can actually do it.
        ViewCompat.replaceAccessibilityAction(serverRow,
                AccessibilityNodeInfoCompat.AccessibilityActionCompat.ACTION_CLICK,
                pickable ? getString(R.string.home_region_change_action) : null, null);
        regionChange.setVisibility(pickable ? View.VISIBLE : View.GONE);
        if (!pickable && regionSheet != null && regionSheet.isShowing()) {
            regionSheet.dismiss();
        }
    }

    /** Bottom sheet listing the regions the Options picker offers; a tap saves and closes. */
    private void showRegionSheet() {
        Context context = getContext();
        if (context == null || !regionPickable()) {
            return;
        }
        AppPreferences preferences = new AppPreferences(context);
        List<String> codes = RegionListPreference.selectableRegionCodes(
                preferences.getString(RegionListPreference.KNOWN_REGIONS_PREFERENCE, ""));
        String egress = preferences.getString(getString(R.string.egressRegionPreference),
                PsiphonConstants.REGION_CODE_ANY);
        // As in Options: a saved region with no flag counts as "any". A flagged region that is
        // not currently offered stays selected, so no row shows the check (Options does the same).
        String selected = codes.contains(egress) || RegionListPreference.getFlagResourceId(egress) != R.drawable.flag_any
                ? egress : PsiphonConstants.REGION_CODE_ANY;

        View sheet = LayoutInflater.from(context).inflate(R.layout.home_region_sheet, null);
        RecyclerView list = sheet.findViewById(R.id.homeRegionList);
        list.setLayoutManager(new LinearLayoutManager(context));
        list.setAdapter(new RegionAdapter(codes, selected, this::onRegionPicked));
        // Cap the list so the sheet never covers the whole screen; it scrolls inside.
        float density = getResources().getDisplayMetrics().density;
        int maxListHeight = (int) (getResources().getDisplayMetrics().heightPixels * 0.7f);
        if (codes.size() * 56 * density > maxListHeight) {
            list.getLayoutParams().height = maxListHeight;
        }
        int selectedPosition = codes.indexOf(selected);
        if (selectedPosition > 0) {
            list.scrollToPosition(selectedPosition);
        }

        if (regionSheet != null) {
            regionSheet.dismiss();
        }
        // Keep the last row clear of the gesture/nav bar (edge-to-edge on Android 15).
        final int listPaddingBottom = list.getPaddingBottom();
        ViewCompat.setOnApplyWindowInsetsListener(sheet, (v, insets) -> {
            Insets bars = insets.getInsets(WindowInsetsCompat.Type.systemBars());
            list.setPadding(list.getPaddingLeft(), list.getPaddingTop(), list.getPaddingRight(),
                    listPaddingBottom + bars.bottom);
            return insets;
        });
        BottomSheetDialog dialog = new BottomSheetDialog(context);
        dialog.setContentView(sheet);
        // Let the sheet's own rounded background show instead of the default square container.
        View container = dialog.findViewById(com.google.android.material.R.id.design_bottom_sheet);
        if (container != null) {
            container.setBackgroundColor(android.graphics.Color.TRANSPARENT);
        }
        dialog.setOnShowListener(d -> {
            BottomSheetBehavior<?> behavior = dialog.getBehavior();
            behavior.setSkipCollapsed(true);
            behavior.setState(BottomSheetBehavior.STATE_EXPANDED);
        });
        dialog.setOnDismissListener(d -> {
            if (regionSheet == dialog) {
                regionSheet = null;
            }
        });
        regionSheet = dialog;
        ViewCompat.requestApplyInsets(sheet);
        dialog.show();
    }

    /**
     * Saves the region the same way OptionsTabFragment.onRegionSelected does: the
     * egressRegionPreference key in the multi-process (Tray) preferences, read by
     * TunnelManager on the next start.
     */
    private void onRegionPicked(String regionCode) {
        if (regionSheet != null) {
            regionSheet.dismiss();
        }
        // A delayed row click must not change the target after the tunnel starts.
        Context context = getContext();
        if (context == null || !isResumed() || !regionPickable()) {
            return;
        }
        AppPreferences preferences = new AppPreferences(context);
        String key = getString(R.string.egressRegionPreference);
        String current = preferences.getString(key, PsiphonConstants.REGION_CODE_ANY);
        if (!regionCode.equals(current)) {
            preferences.put(key, regionCode);
            // Refresh the Options row from the same saved preference.
            viewModel.signalAvailableRegionsUpdate();
        }
        renderCard();
    }

    private interface OnRegionPicked {
        void onPicked(String regionCode);
    }

    private static class RegionAdapter extends RecyclerView.Adapter<RegionAdapter.Holder> {
        private final List<String> codes;
        private final String selected;
        private final OnRegionPicked listener;

        RegionAdapter(List<String> codes, String selected, OnRegionPicked listener) {
            this.codes = codes;
            this.selected = selected;
            this.listener = listener;
        }

        @NonNull
        @Override
        public Holder onCreateViewHolder(@NonNull ViewGroup parent, int viewType) {
            return new Holder(LayoutInflater.from(parent.getContext())
                    .inflate(R.layout.home_region_row, parent, false));
        }

        @Override
        public void onBindViewHolder(@NonNull Holder holder, int position) {
            Context context = holder.itemView.getContext();
            String code = codes.get(position);
            boolean any = PsiphonConstants.REGION_CODE_ANY.equals(code);
            boolean isSelected = code.equals(selected);
            holder.boltChip.setVisibility(any ? View.VISIBLE : View.GONE);
            holder.flag.setVisibility(any ? View.GONE : View.VISIBLE);
            if (!any) {
                holder.flag.setImageResource(RegionListPreference.getFlagResourceId(code));
            }
            holder.name.setText(any ? context.getString(R.string.region_name_any)
                    : RegionListPreference.getRegionName(context, code));
            holder.name.setTypeface(isSelected ? MEDIUM : Typeface.DEFAULT);
            holder.summary.setVisibility(any ? View.VISIBLE : View.GONE);
            if (any) {
                holder.summary.setText(R.string.home_best_performance_detail);
            }
            holder.check.setVisibility(isSelected ? View.VISIBLE : View.INVISIBLE);
            // TalkBack reads "selected" for the current region.
            holder.itemView.setSelected(isSelected);
            holder.itemView.setOnClickListener(v -> listener.onPicked(code));
        }

        @Override
        public int getItemCount() {
            return codes.size();
        }

        static class Holder extends RecyclerView.ViewHolder {
            final View boltChip;
            final ImageView flag;
            final TextView name;
            final TextView summary;
            final ImageView check;

            Holder(View itemView) {
                super(itemView);
                boltChip = itemView.findViewById(R.id.homeRegionBoltChip);
                flag = itemView.findViewById(R.id.homeRegionFlag);
                name = itemView.findViewById(R.id.homeRegionName);
                summary = itemView.findViewById(R.id.homeRegionSummary);
                check = itemView.findViewById(R.id.homeRegionCheck);
            }
        }
    }

    /** Indeterminate gold bar: a short segment sweeping across the track. */
    private void startProgressAnimation() {
        if (progressAnimator != null) {
            return;
        }
        progress.post(() -> {
            if (!isResumed() || progressAnimator != null
                    || progress.getVisibility() != View.VISIBLE) {
                return;
            }
            float track = progress.getWidth();
            float fill = progressFill.getWidth();
            boolean rtl = ViewCompat.getLayoutDirection(progress) == ViewCompat.LAYOUT_DIRECTION_RTL;
            float from = rtl ? track : -fill;
            float to = rtl ? -fill : track;
            if (rtl) {
                // In RTL the fill is laid out at the right edge; translate relative to that.
                from -= track - fill;
                to -= track - fill;
            }
            progressAnimator = ObjectAnimator.ofFloat(progressFill, View.TRANSLATION_X, from, to);
            progressAnimator.setDuration(1400);
            progressAnimator.setInterpolator(new AccelerateDecelerateInterpolator());
            progressAnimator.setRepeatCount(ValueAnimator.INFINITE);
            progressAnimator.start();
        });
    }

    private void stopProgressAnimation() {
        if (progressAnimator != null) {
            progressAnimator.cancel();
            progressAnimator = null;
        }
    }

    private void stopAnimations() {
        stopProgressAnimation();
        if (spinAnimator != null) {
            spinAnimator.cancel();
            spinAnimator = null;
        }
        if (stateIcon != null) {
            stateIcon.setRotation(0f);
        }
    }

    private boolean lanProxyAvailable() {
        if (uiState != UiState.CONNECTED || lastTunnelState == null) {
            return false;
        }
        TunnelState.ConnectionData data = lastTunnelState.connectionData();
        return data.isLanSharingEnabled() && (data.httpPort() > 0 || data.socksPort() > 0);
    }

    /** Forgets the exit IP (and cancels a lookup), e.g. when the server changes. */
    private void resetExitIp(@Nullable String code) {
        if (exitIpLookup != null) {
            exitIpLookup.dispose();
            exitIpLookup = null;
        }
        exitIpState = ExitIpState.IDLE;
        exitIp = null;
        exitIpCode = code;
    }

    private void bindExitIp() {
        if (exitIpValue == null) {
            return;
        }
        Context context = exitIpValue.getContext();
        int color;
        switch (exitIpState) {
            case CHECKING:
                exitIpValue.setText(R.string.home_exit_ip_checking);
                color = R.color.home_text2;
                break;
            case SHOWN:
                exitIpValue.setText(ServerUi.ltr(exitIp));
                color = R.color.home_text;
                break;
            case FAILED:
                exitIpValue.setText(R.string.home_exit_ip_retry);
                color = R.color.home_warn;
                break;
            default:
                exitIpValue.setText(R.string.home_exit_ip_check_short);
                color = R.color.home_gold;
                break;
        }
        exitIpValue.setTextColor(ContextCompat.getColor(context, color));
        exitIpValue.setTypeface(exitIpState == ExitIpState.SHOWN
                ? android.graphics.Typeface.MONOSPACE : MEDIUM);
        exitIpRow.setEnabled(exitIpState != ExitIpState.CHECKING);
        exitIpRow.setContentDescription(getString(R.string.home_exit_ip_label) + ", "
                + exitIpValue.getText());
    }

    private void onExitIpTapped() {
        Context context = getContext();
        if (context == null || exitIpCode == null) {
            return;
        }
        if (exitIpState == ExitIpState.SHOWN && exitIp != null) {
            ClipboardManager clipboard = (ClipboardManager) context.getSystemService(Context.CLIPBOARD_SERVICE);
            if (clipboard != null) {
                clipboard.setPrimaryClip(ClipData.newPlainText(
                        getString(R.string.home_exit_ip_label), exitIp));
                // Android 13+ shows its own confirmation.
                if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) {
                    Toast.makeText(context, R.string.home_exit_ip_copied, Toast.LENGTH_SHORT).show();
                }
            }
            return;
        }
        if (exitIpState == ExitIpState.CHECKING) {
            return;
        }
        int port = tunnelHttpProxyPort;
        AppPreferences prefs = new AppPreferences(context);
        boolean sharing = prefs.getBoolean(getString(R.string.shareProxyOnNetworkPreference), false);
        String user = sharing ? prefs.getString(getString(R.string.shareProxyOnNetworkUsernamePreference), "").trim() : null;
        String password = sharing ? prefs.getString(getString(R.string.shareProxyOnNetworkPasswordPreference), "") : null;
        String code = exitIpCode;
        exitIpState = ExitIpState.CHECKING;
        bindExitIp();
        exitIpLookup = Single.fromCallable(() -> ExitIpLookup.lookup(port, user, password))
                .subscribeOn(Schedulers.io())
                .observeOn(AndroidSchedulers.mainThread())
                .subscribe(ip -> {
                    if (code.equals(exitIpCode)) {
                        exitIp = ip;
                        exitIpState = ExitIpState.SHOWN;
                        bindExitIp();
                    }
                }, e -> {
                    if (code.equals(exitIpCode)) {
                        exitIpState = ExitIpState.FAILED;
                        bindExitIp();
                    }
                });
    }

    /** Restarts the tunnel so it reconnects with the updated avoided list. */
    private void switchServerNow() {
        if (getActivity() instanceof LocalizedActivities.AppCompatActivity) {
            ((LocalizedActivities.AppCompatActivity) getActivity())
                    .getTunnelServiceInteractor().commandTunnelRestart();
        }
    }

    /** LAN proxy details, same fields as the old inline section, in a bottom sheet. */
    private void showLanProxySheet() {
        Context context = getContext();
        if (context == null || !lanProxyAvailable()) {
            return;
        }
        TunnelState.ConnectionData connectionData = lastTunnelState.connectionData();
        String lanIp = getLanIpAddress(context);
        if (lanIp == null) {
            Toast.makeText(context, R.string.lan_proxy_configure_hint, Toast.LENGTH_SHORT).show();
            return;
        }
        View sheet = LayoutInflater.from(context).inflate(R.layout.home_lan_proxy_sheet, null);
        TextView http = sheet.findViewById(R.id.lanProxyHttpText);
        TextView socks = sheet.findViewById(R.id.lanProxySocksText);
        TextView username = sheet.findViewById(R.id.lanProxyUsernameText);
        TextView password = sheet.findViewById(R.id.lanProxyPasswordText);

        int httpPort = connectionData.httpPort();
        int socksPort = connectionData.socksPort();
        if (httpPort > 0) {
            http.setText(getString(R.string.lan_proxy_http_address, lanIp, httpPort));
        } else {
            http.setVisibility(View.GONE);
        }
        if (socksPort > 0) {
            socks.setText(getString(R.string.lan_proxy_socks_address, lanIp, socksPort));
        } else {
            socks.setVisibility(View.GONE);
        }

        AppPreferences preferences = new AppPreferences(context);
        String user = preferences
                .getString(context.getString(R.string.shareProxyOnNetworkUsernamePreference), "")
                .trim();
        String pass = preferences
                .getString(context.getString(R.string.shareProxyOnNetworkPasswordPreference), "");
        if (!TextUtils.isEmpty(user) && !TextUtils.isEmpty(pass)) {
            username.setText(getString(R.string.lan_proxy_username, user));
            password.setText(getString(R.string.lan_proxy_password, pass));
            username.setVisibility(View.VISIBLE);
            password.setVisibility(View.VISIBLE);
        }

        if (lanProxySheet != null) {
            lanProxySheet.dismiss();
        }
        // Keep the last line clear of the gesture/nav bar (edge-to-edge on Android 15).
        final int sheetPaddingBottom = sheet.getPaddingBottom();
        ViewCompat.setOnApplyWindowInsetsListener(sheet, (v, insets) -> {
            Insets bars = insets.getInsets(WindowInsetsCompat.Type.systemBars());
            v.setPadding(v.getPaddingLeft(), v.getPaddingTop(), v.getPaddingRight(),
                    sheetPaddingBottom + bars.bottom);
            return insets;
        });
        lanProxySheet = new BottomSheetDialog(context);
        lanProxySheet.setContentView(sheet);
        ViewCompat.requestApplyInsets(sheet);
        lanProxySheet.show();
    }

    /**
     * Get the device's LAN IPv4 address using a multi-strategy approach.
     * This must work reliably even when our own VPN is active — the VPN
     * obscures the real Wi-Fi/Ethernet IP in several Android APIs.
     *
     * Strategy 1 (API 23+): ConnectivityManager — iterate ALL networks
     *   looking for TRANSPORT_WIFI or TRANSPORT_ETHERNET (skip VPN/cellular),
     *   then read LinkProperties for a site-local IPv4 address.
     *
     * Strategy 2 (all levels): NetworkInterface enumeration — walk every
     *   interface, skip known non-LAN names (tun, ppp, rmnet, lo, dummy,
     *   p2p, wigig), and return the first site-local IPv4 address.
     *
     * Strategy 3 (all levels, deprecated but functional through API 34+):
     *   WifiManager.getConnectionInfo().getIpAddress() — returns the raw
     *   Wi-Fi IPv4 even with VPN active because it reads from the Wi-Fi
     *   HAL directly, not from the routing table.
     *
     * Every strategy is tried in order; the first non-null result wins.
     */
    private static String getLanIpAddress(Context context) {
        // Strategy 1: ConnectivityManager + LinkProperties (most authoritative)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
            String ip = getLanIpFromConnectivityManager(context);
            if (ip != null) return ip;
        }

        // Strategy 2: NetworkInterface enumeration
        String ip = getLanIpFromNetworkInterfaces();
        if (ip != null) return ip;

        // Strategy 3: WifiManager — deprecated but still functional on all
        // API levels through at least API 34. This is our most reliable
        // fallback because it reads the Wi-Fi IP directly from the HAL,
        // bypassing any VPN routing interference.
        return getLanIpFromWifiManager(context);
    }

    /**
     * Strategy 1: Walk all networks via ConnectivityManager looking for a
     * Wi-Fi or Ethernet transport that is NOT a VPN. When our VPN is active,
     * getActiveNetwork() returns the VPN network, so we must iterate
     * getAllNetworks() to find the underlying physical network.
     */
    @android.annotation.TargetApi(Build.VERSION_CODES.M)
    private static String getLanIpFromConnectivityManager(Context context) {
        ConnectivityManager cm = (ConnectivityManager)
                context.getSystemService(Context.CONNECTIVITY_SERVICE);
        if (cm == null) return null;

        try {
            for (Network network : cm.getAllNetworks()) {
                NetworkCapabilities capabilities = cm.getNetworkCapabilities(network);
                if (capabilities == null) continue;

                // Skip VPN and cellular transports — we only want the
                // physical LAN network (Wi-Fi or Ethernet).
                if (capabilities.hasTransport(NetworkCapabilities.TRANSPORT_VPN)) continue;
                if (!capabilities.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) &&
                        !capabilities.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET)) {
                    continue;
                }

                LinkProperties linkProperties = cm.getLinkProperties(network);
                if (linkProperties == null) continue;
                for (android.net.LinkAddress linkAddress : linkProperties.getLinkAddresses()) {
                    InetAddress address = linkAddress.getAddress();
                    if (address instanceof Inet4Address &&
                            !address.isLoopbackAddress() &&
                            address.isSiteLocalAddress()) {
                        return address.getHostAddress();
                    }
                }
            }
        } catch (Exception ignored) {
            // SecurityException possible on some OEMs; fall through to next strategy
        }
        return null;
    }

    /**
     * Strategy 2: Enumerate all NetworkInterfaces and return the first
     * site-local IPv4 address on a physical-looking interface. We skip
     * known virtual/tunnel interface name prefixes.
     */
    private static String getLanIpFromNetworkInterfaces() {
        try {
            Enumeration<NetworkInterface> interfaces = NetworkInterface.getNetworkInterfaces();
            if (interfaces == null) return null;

            // Collect candidates — prefer wlan/eth over others
            String otherCandidate = null;

            for (NetworkInterface ni : Collections.list(interfaces)) {
                if (ni.isLoopback() || !ni.isUp()) continue;
                String name = ni.getName().toLowerCase();

                // Skip known non-LAN interfaces
                if (name.startsWith("tun") || name.startsWith("ppp") ||
                        name.startsWith("rmnet") || name.startsWith("lo") ||
                        name.startsWith("dummy") || name.startsWith("p2p") ||
                        name.startsWith("wigig") || name.startsWith("v4-") ||
                        name.startsWith("clat")) {
                    continue;
                }

                for (InetAddress addr : Collections.list(ni.getInetAddresses())) {
                    if (addr instanceof Inet4Address &&
                            !addr.isLoopbackAddress() &&
                            addr.isSiteLocalAddress()) {
                        String ip = addr.getHostAddress();
                        if (name.startsWith("wlan") || name.startsWith("eth") ||
                                name.startsWith("en")) {
                            // High-confidence LAN interface — return immediately
                            return ip;
                        }
                        if (otherCandidate == null) {
                            otherCandidate = ip;
                        }
                    }
                }
            }

            // Return best candidate found
            return otherCandidate;
        } catch (SocketException ignored) {}
        return null;
    }

    /**
     * Strategy 3: WifiManager.getConnectionInfo().getIpAddress() reads the
     * IPv4 address directly from the Wi-Fi HAL, so it works correctly even
     * when a VPN is the active network. The API is deprecated since API 31
     * but remains functional and returns correct values through at least
     * Android 14 (API 34). This is the most reliable single-call fallback.
     */
    @SuppressWarnings("deprecation")
    private static String getLanIpFromWifiManager(Context context) {
        try {
            WifiManager wm = (WifiManager)
                    context.getApplicationContext().getSystemService(Context.WIFI_SERVICE);
            if (wm == null) return null;
            WifiInfo info = wm.getConnectionInfo();
            if (info == null) return null;
            int ipInt = info.getIpAddress();
            if (ipInt == 0) return null;
            return String.format("%d.%d.%d.%d",
                    (ipInt & 0xff), (ipInt >> 8 & 0xff),
                    (ipInt >> 16 & 0xff), (ipInt >> 24 & 0xff));
        } catch (Exception ignored) {
            // SecurityException on some OEMs without ACCESS_WIFI_STATE
            return null;
        }
    }

    private void loadEmbeddedWebView(String url) {
        isWebViewLoaded = true;
        sponsorHomePage = new SponsorHomePage(mainView.findViewById(R.id.sponsorWebView),
                mainView.findViewById(R.id.sponsorWebViewProgressBar));
        sponsorHomePage.load(url);

        // Flip to the web view if it is not showing
        boolean isShowingWebView = sponsorViewFlipper.getCurrentView() != statusLayout;
        if (!isShowingWebView) {
            sponsorViewFlipper.showNext();
        }
    }

    protected class SponsorHomePage {
        private class SponsorWebChromeClient extends WebChromeClient {
            private final ProgressBar mProgressBar;

            public SponsorWebChromeClient(ProgressBar progressBar) {
                super();
                mProgressBar = progressBar;
            }

            private boolean mStopped = false;

            public void stop() {
                mStopped = true;
            }

            @Override
            public void onProgressChanged(WebView webView, int progress) {
                if (mStopped) {
                    return;
                }

                mProgressBar.setProgress(progress);
                mProgressBar.setVisibility(progress == 100 ? View.GONE : View.VISIBLE);
            }
        }

        private class SponsorWebViewClient extends WebViewClient {
            private Timer mTimer;
            private boolean mWebViewLoaded = false;
            private boolean mStopped = false;

            public void stop() {
                mStopped = true;
                if (mTimer != null) {
                    mTimer.cancel();
                    mTimer = null;
                }
            }

            @Override
            public boolean shouldOverrideUrlLoading(WebView webView, String url) {
                if (mStopped) {
                    return true;
                }

                if (mTimer != null) {
                    mTimer.cancel();
                    mTimer = null;
                }

                if (mWebViewLoaded) {
                    viewModel.signalExternalBrowserUrl(url);
                }
                return mWebViewLoaded;
            }

            @Override
            public void onPageFinished(WebView webView, String url) {
                if (mStopped) {
                    return;
                }

                if (!mWebViewLoaded) {
                    mTimer = new Timer();
                    mTimer.schedule(new TimerTask() {
                        @Override
                        public void run() {
                            if (mStopped) {
                                return;
                            }
                            mWebViewLoaded = true;
                        }
                    }, 2000);
                }
            }
        }

        private final WebView mWebView;
        private final SponsorWebViewClient mWebViewClient;
        private final SponsorWebChromeClient mWebChromeClient;
        private final ProgressBar mProgressBar;

        public SponsorHomePage(WebView webView, ProgressBar progressBar) {
            mWebView = webView;
            mProgressBar = progressBar;
            mWebChromeClient = new SponsorWebChromeClient(mProgressBar);
            mWebViewClient = new SponsorWebViewClient();

            mWebView.setWebChromeClient(mWebChromeClient);
            mWebView.setWebViewClient(mWebViewClient);

            WebSettings webSettings = mWebView.getSettings();
            webSettings.setJavaScriptEnabled(true);
            webSettings.setDomStorageEnabled(true);
            webSettings.setLoadWithOverviewMode(true);
            webSettings.setUseWideViewPort(true);
            // Disable all file:// URLs
            webSettings.setAllowFileAccess(false);
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.JELLY_BEAN) {
                webSettings.setAllowFileAccessFromFileURLs(false);
                webSettings.setAllowUniversalAccessFromFileURLs(false);
            }
            // Disable all content:// URLs
            webSettings.setAllowContentAccess(false);
        }

        public void stop() {
            mWebViewClient.stop();
            mWebChromeClient.stop();
        }

        public void load(String url) {
            mProgressBar.setVisibility(View.VISIBLE);
            mWebView.loadUrl(url);
        }
    }
}
