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

package com.psiphon3.psiphonlibrary;

import static android.os.Build.VERSION_CODES.LOLLIPOP;

import android.Manifest;
import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageInfo;
import android.content.pm.PackageManager;
import android.content.pm.ServiceInfo;
import android.net.Uri;
import android.net.VpnService;
import android.net.VpnService.Builder;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.IBinder;
import android.os.Message;
import android.os.Messenger;
import android.os.RemoteException;
import android.text.TextUtils;
import android.util.Pair;

import androidx.annotation.NonNull;
import androidx.core.app.NotificationCompat;
import androidx.core.content.ContextCompat;
import androidx.core.content.PermissionChecker;

import com.jakewharton.rxrelay2.PublishRelay;
import com.psiphon3.BuildConfig;
import com.psiphon3.Location;
import com.psiphon3.PackageHelper;
import com.psiphon3.PsiphonCrashService;
import com.psiphon3.R;
import com.psiphon3.TunnelState;
import com.psiphon3.VpnManager;
import com.psiphon3.VpnRulesHelper;
import com.psiphon3.log.MyLog;

import net.grandcentrix.tray.AppPreferences;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.io.File;
import java.lang.ref.WeakReference;
import java.util.ArrayList;
import java.util.Date;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Iterator;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.atomic.AtomicBoolean;

import ca.psiphon.PsiphonTunnel;
import io.reactivex.Completable;
import io.reactivex.Observable;
import io.reactivex.Single;
import io.reactivex.android.schedulers.AndroidSchedulers;
import io.reactivex.disposables.CompositeDisposable;
import io.reactivex.disposables.Disposable;
import io.reactivex.functions.BiFunction;
import io.reactivex.schedulers.Schedulers;
import ru.ivanarh.jndcrash.NDCrash;

public class TunnelManager implements PsiphonTunnel.HostService, VpnManager.VpnServiceBuilderProvider {
    // Android IPC messages
    // Client -> Service
    enum ClientToServiceMessage {
        REGISTER,
        UNREGISTER,
        STOP_SERVICE,
        RESTART_TUNNEL,
        CHANGED_LOCALE,
        NFC_CONNECTION_INFO_EXCHANGE_IMPORT,
        NFC_CONNECTION_INFO_EXCHANGE_EXPORT,
        REFRESH_NOTIFICATIONS,
    }

    // Service -> Client
    enum ServiceToClientMessage {
        TUNNEL_CONNECTION_STATE,
        DATA_TRANSFER_STATS,
        PING,
        NFC_CONNECTION_INFO_EXCHANGE_EXPORT,
    }

    public static final String INTENT_ACTION_VIEW = "ACTION_VIEW";
    public static final String INTENT_ACTION_HANDSHAKE = "com.psiphon3.psiphonlibrary.TunnelManager.HANDSHAKE";
    public static final String INTENT_ACTION_SELECTED_REGION_NOT_AVAILABLE = "com.psiphon3.psiphonlibrary.TunnelManager.SELECTED_REGION_NOT_AVAILABLE";
    public static final String INTENT_ACTION_VPN_REVOKED = "com.psiphon3.psiphonlibrary.TunnelManager.INTENT_ACTION_VPN_REVOKED";
    public static final String INTENT_ACTION_STOP_TUNNEL = "com.psiphon3.psiphonlibrary.TunnelManager.ACTION_STOP_TUNNEL";
    public static final String IS_CLIENT_AN_ACTIVITY = "com.psiphon3.psiphonlibrary.TunnelManager.IS_CLIENT_AN_ACTIVITY";
    public static final String INTENT_ACTION_UNSAFE_TRAFFIC = "com.psiphon3.psiphonlibrary.TunnelManager.INTENT_ACTION_UNSAFE_TRAFFIC";
    public static final String INTENT_ACTION_UPSTREAM_PROXY_ERROR = "com.psiphon3.psiphonlibrary.TunnelManager.UPSTREAM_PROXY_ERROR";

    // Service -> Client bundle parameter names
    static final String DATA_TUNNEL_STATE_IS_RUNNING = "isRunning";
    static final String DATA_TUNNEL_STATE_NETWORK_CONNECTION_STATE = "networkConnectionState";
    static final String DATA_TUNNEL_STATE_LISTENING_LOCAL_SOCKS_PROXY_PORT = "listeningLocalSocksProxyPort";
    public static final String DATA_TUNNEL_STATE_LISTENING_LOCAL_HTTP_PROXY_PORT = "listeningLocalHttpProxyPort";
    static final String DATA_TUNNEL_STATE_CLIENT_REGION = "clientRegion";
    static final String DATA_TUNNEL_STATE_SPONSOR_ID = "sponsorId";
    public static final String DATA_TUNNEL_STATE_HOME_PAGES = "homePages";
    public static final String DATA_TUNNEL_STATE_VPN_MODE = "vpnMode";
    public static final String DATA_TUNNEL_STATE_VPN_APPS = "vpnApps";
    static final String DATA_TRANSFER_STATS_CONNECTED_TIME = "dataTransferStatsConnectedTime";
    static final String DATA_TRANSFER_STATS_TOTAL_BYTES_SENT = "dataTransferStatsTotalBytesSent";
    static final String DATA_TRANSFER_STATS_TOTAL_BYTES_RECEIVED = "dataTransferStatsTotalBytesReceived";
    static final String DATA_TRANSFER_STATS_SLOW_BUCKETS = "dataTransferStatsSlowBuckets";
    static final String DATA_TRANSFER_STATS_SLOW_BUCKETS_LAST_START_TIME = "dataTransferStatsSlowBucketsLastStartTime";
    static final String DATA_TRANSFER_STATS_FAST_BUCKETS = "dataTransferStatsFastBuckets";
    static final String DATA_TRANSFER_STATS_FAST_BUCKETS_LAST_START_TIME = "dataTransferStatsFastBucketsLastStartTime";
    public static final String DATA_UNSAFE_TRAFFIC_SUBJECTS_LIST = "dataUnsafeTrafficSubjects";
    public static final String DATA_UNSAFE_TRAFFIC_ACTION_URLS_LIST = "dataUnsafeTrafficActionUrls";
    public static final String DATA_NFC_CONNECTION_INFO_EXCHANGE = "dataNfcConnectionInfoExchange";
    static final String DATA_TUNNEL_STATE_SHARE_PROXY_ON_NETWORK = "shareProxyOnNetwork";

    void updateNotifications() {
        // Re-create the channels so a stealth toggle or disguise switch renames them
        // in system settings without restarting the service.
        ensureNotificationChannels();
        postServiceNotification(false, m_tunnelState.networkConnectionState);
    }

    // Tunnel config, received from the client.
    static class Config {
        String egressRegion = PsiphonConstants.REGION_CODE_ANY;
        boolean disableTimeouts = false;
        String protocolSelection = "auto"; // "auto", "conduit", "cdn_fronting", "direct" or "custom"
        List<String> customTunnelProtocols = new ArrayList<>(); // used when protocolSelection is "custom"
        String cdnFrontingCustomIpList = "";
        String cdnFrontingCustomSni = "";
        boolean beastMode = true; // aggressive establishment: try all protocols on all servers
        int beastModeWorkers = 30; // parallel connection attempts in beast mode
        String conduitMode = "auto"; // "auto", "shirokhorshid", or "public"
        int conduitTimeoutSeconds = 180; // fallback timeout for auto conduit mode
        boolean rejectCensoredCountryProxies = true; // block conduits in censored countries
        boolean conduitFallbackToPublic = false; // true when auto mode has fallen back
        String sponsorId = EmbeddedValues.SPONSOR_ID;
        String deviceLocation = "";
        boolean shareProxyOnNetwork = false;
        int shareProxyOnNetworkSocksPort = 0;
        int shareProxyOnNetworkHttpPort = 0;
        String shareProxyOnNetworkUsername = "";
        String shareProxyOnNetworkPassword = "";
        boolean serverPreferences = false; // pinned/avoided servers; main tunnel only
    }

    private Config m_tunnelConfig;

    // Conduit fallback state: when in "auto" conduit mode, tracks whether we've
    // fallen back from shirokhorshid to public conduits
    private volatile boolean m_conduitFallbackToPublic = false;
    private Runnable m_conduitFallbackRunnable = null;

    private void setTunnelConfig(Config config) {
        m_tunnelConfig = config;
        m_tunnelState.shareProxyOnNetwork = config.shareProxyOnNetwork;
    }

    // Shared tunnel state, sent to the client in the HANDSHAKE
    // intent and in the MSG_TUNNEL_CONNECTION_STATE service message.
    public static class State {
        boolean isRunning = false;
        TunnelState.ConnectionData.NetworkConnectionState networkConnectionState =
                TunnelState.ConnectionData.NetworkConnectionState.CONNECTING;
        int listeningLocalSocksProxyPort = 0;
        int listeningLocalHttpProxyPort = 0;
        String clientRegion = "";
        String sponsorId = "";
        ArrayList<String> homePages = new ArrayList<>();
        VpnAppsUtils.VpnAppsExclusionSetting vpnMode = VpnAppsUtils.VpnAppsExclusionSetting.ALL_APPS;
        ArrayList<String> vpnApps = new ArrayList<>();
        boolean shareProxyOnNetwork = false;

        boolean isConnected() {
            return networkConnectionState == TunnelState.ConnectionData.NetworkConnectionState.CONNECTED;
        }
    }

    private State m_tunnelState = new State();

    private NotificationManager mNotificationManager = null;
    private final static String NOTIFICATION_CHANNEL_ID = "psiphon_notification_channel";
    private final static String NOTIFICATION_SERVER_ALERT_CHANNEL_ID_OLD = "psiphon_server_alert_notification_channel";
    private final static String NOTIFICATION_SERVER_ALERT_CHANNEL_ID = "psiphon_server_alert_new_notification_channel";
    private Service m_parentService;

    private Context m_context;
    private boolean m_firstStart = true;
    private CountDownLatch m_tunnelThreadStopSignal;
    private Thread m_tunnelThread;
    private final AtomicBoolean m_isStopping;
    private PsiphonTunnel m_tunnel;
    private VpnManager m_vpnManager = VpnManager.getInstance();
    private String m_lastUpstreamProxyErrorMessage;
    private volatile String m_lastInproxyDiagMsg = "";
    private Handler m_Handler = new Handler();

    private PendingIntent m_notificationPendingIntent;

    private PublishRelay<TunnelState.ConnectionData.NetworkConnectionState> m_networkConnectionStatePublishRelay = PublishRelay.create();
    private final PublishRelay<Boolean> m_isRoutingThroughTunnelPublishRelay = PublishRelay.create();
    private PublishRelay<Object> m_newClientPublishRelay = PublishRelay.create();
    private CompositeDisposable m_compositeDisposable = new CompositeDisposable();
    private VpnAppsUtils.VpnAppsExclusionSetting vpnAppsExclusionSetting = VpnAppsUtils.VpnAppsExclusionSetting.ALL_APPS;
    private int vpnAppsExclusionCount = 0;
    private ArrayList<String> unsafeTrafficSubjects;


    TunnelManager(Service parentService) {
        m_parentService = parentService;
        m_context = parentService;
        m_isStopping = new AtomicBoolean(false);
        unsafeTrafficSubjects = new ArrayList<>();
    }

    void onCreate() {
        // Defer initialization of the PsiphonTunnel instance to onCreate(). Ensures a valid context
        // passed via hostService is available for potential Context-dependent operations that the
        // PsiphonTunnel may perform internally at any time.
        m_tunnel = PsiphonTunnel.newPsiphonTunnel(this);

        // Register self as a host service for the VPN manager
        m_vpnManager.registerHostService(this);

        m_notificationPendingIntent = getPendingIntent(m_parentService, INTENT_ACTION_VIEW);

        if (mNotificationManager == null) {
            mNotificationManager = (NotificationManager) getContext().getSystemService(Context.NOTIFICATION_SERVICE);

            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                // Remove old server alert notification channel if exist
                // since we changed server alert notification priority from DEFAULT to HIGH
                mNotificationManager.deleteNotificationChannel(NOTIFICATION_SERVER_ALERT_CHANNEL_ID_OLD);

                ensureNotificationChannels();
            }
        }

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
            m_parentService.startForeground(R.string.psiphon_service_notification_id,
                    createNotification(false, TunnelState.ConnectionData.NetworkConnectionState.CONNECTING),
                    ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE);
        } else {
            m_parentService.startForeground(R.string.psiphon_service_notification_id,
                    createNotification(false, TunnelState.ConnectionData.NetworkConnectionState.CONNECTING));
        }

        m_tunnelState.isRunning = true;
        // This service runs as a separate process, so it needs to initialize embedded values
        EmbeddedValues.initialize(getContext());

        // Load trusted signatures from storage
        PackageHelper.configureRuntimeTrustedSignatures(
                PackageHelper.readTrustedSignaturesFromFile(getContext().getApplicationContext())
        );

        // Load VPN exclusion rules from storage
        VpnRulesHelper.configureRuntimeVpnRules(
                VpnRulesHelper.readVpnRulesFromFile(getContext().getApplicationContext())
        );

        m_compositeDisposable.add(connectionStatusUpdaterDisposable());
    }

    // Implementation of android.app.Service.onStartCommand
    int onStartCommand(Intent intent, int flags, int startId) {
        if (intent != null && INTENT_ACTION_STOP_TUNNEL.equals(intent.getAction())) {
            if (m_tunnelThreadStopSignal == null || m_tunnelThreadStopSignal.getCount() == 0) {
                m_parentService.stopForeground(true);
                m_parentService.stopSelf();
            } else {
                signalStopService();
            }
            return Service.START_NOT_STICKY;
        }

        if (m_firstStart) {
            MyLog.i(R.string.client_version, MyLog.Sensitivity.NOT_SENSITIVE, EmbeddedValues.CLIENT_VERSION);
            m_firstStart = false;
            m_tunnelThreadStopSignal = new CountDownLatch(1);
            m_compositeDisposable.add(
                    getTunnelConfigSingle()
                            .doOnSuccess(config -> {
                                setTunnelConfig(config);
                                if (config.shareProxyOnNetwork) {
                                    MyLog.i(R.string.log_lan_sharing_enabled,
                                            MyLog.Sensitivity.NOT_SENSITIVE);
                                }
                                m_tunnelThread = new Thread(this::runTunnel);
                                m_tunnelThread.start();
                            })
                            .subscribe());

            // Set the persistent service running flag to true.
            // This flag is used to determine whether the service should be automatically restarted
            // after an app update, upon receiving a package replaced broadcast in the PsiphonUpdateReceiver.
            new AppPreferences(getContext()).put(getContext().getString(R.string.serviceRunningPreference), true);


        }
        return Service.START_REDELIVER_INTENT;
    }

    IBinder onBind(Intent intent) {
        return m_incomingMessenger.getBinder();
    }

    // Sends handshake intent and tunnel state updates to the client Activity,
    // also updates service notification.
    private Disposable connectionStatusUpdaterDisposable() {
        return connectionObservable()
                .switchMap(pair -> {
                    TunnelState.ConnectionData.NetworkConnectionState networkConnectionState = pair.first;
                    boolean isRoutingThroughTunnel = pair.second;

                    // The tunnel is connected but we are not routing traffic through the tunnel yet,
                    // check we need to send a landing page intent.
                    if (networkConnectionState == TunnelState.ConnectionData.NetworkConnectionState.CONNECTED && !isRoutingThroughTunnel) {
                        if (m_tunnelState.homePages != null && m_tunnelState.homePages.size() != 0) {
                            if (canSendIntentToActivity()) {
                                m_vpnManager.routeThroughTunnel(m_tunnel.getLocalSocksProxyPort());
                                sendHandshakeIntent();
                                m_isRoutingThroughTunnelPublishRelay.accept(Boolean.TRUE);
                                // Do not emit downstream if we are just started routing.
                                return Observable.empty();
                            }
                            // Emit CONNECTING and start waiting for an activity to bind
                            return waitSendIntentAndRouteThroughTunnelCompletable(this::sendHandshakeIntent)
                                    .<TunnelState.ConnectionData.NetworkConnectionState>toObservable()
                                    .startWith(TunnelState.ConnectionData.NetworkConnectionState.CONNECTING);
                        }
                        // No intents to send, just route through tunnel.
                        m_vpnManager.routeThroughTunnel(m_tunnel.getLocalSocksProxyPort());
                        m_isRoutingThroughTunnelPublishRelay.accept(Boolean.TRUE);
                        // Do not emit downstream if we are just started routing.
                        return Observable.empty();
                    }
                    return Observable.just(networkConnectionState);
                })
                .distinctUntilChanged()
                .doOnNext(networkConnectionState -> {
                    m_tunnelState.networkConnectionState = networkConnectionState;
                    sendClientMessage(ServiceToClientMessage.TUNNEL_CONNECTION_STATE.ordinal(), getTunnelStateBundle());
                    // Don't update notification to CONNECTING, etc., when a stop was commanded.
                    if (!m_isStopping.get()) {
                        postServiceNotification(true, networkConnectionState);
                    }
                })
                .subscribe();
    }

    private Completable waitSendIntentAndRouteThroughTunnelCompletable(Runnable runnable) {
        return m_newClientPublishRelay
                // Test the activity client(s) again by pinging, block until there's at least one live client
                .filter(__ -> pingForActivity())
                .take(1)
                .ignoreElements()
                .doOnSubscribe(__ -> showOpenAppToFinishConnectingNotification())
                .doOnComplete(() -> {
                    m_vpnManager.routeThroughTunnel(m_tunnel.getLocalSocksProxyPort());
                    runnable.run();
                    m_isRoutingThroughTunnelPublishRelay.accept(Boolean.TRUE);
                })
                // Cancel "Open Psiphon to keep connecting" when completed or disposed
                .doFinally(this::cancelOpenAppToFinishConnectingNotification);
    }

    private boolean canSendIntentToActivity() {
        return Build.VERSION.SDK_INT < 29 || pingForActivity();
    }

    private void cancelOpenAppToFinishConnectingNotification() {
        if (mNotificationManager != null) {
            mNotificationManager.cancel(R.id.notification_id_open_app_to_keep_connecting);
        }
    }

    private void showOpenAppToFinishConnectingNotification() {
        if (mNotificationManager == null) {
            return;
        }

        NotificationCompat.Builder notificationBuilder = new NotificationCompat.Builder(getContext(), NOTIFICATION_SERVER_ALERT_CHANNEL_ID);
        notificationBuilder
                .setSmallIcon(R.drawable.ic_psiphon_alert_notification)
                .setGroup(getContext().getString(R.string.alert_notification_group))
                .setContentTitle(getContext().getString(R.string.notification_title_action_required))
                .setContentText(getContext().getString(R.string.notification_text_open_psiphon_to_finish_connecting))
                .setStyle(new NotificationCompat.BigTextStyle()
                        .bigText(getContext().getString(R.string.notification_text_open_psiphon_to_finish_connecting)))
                .setPriority(NotificationCompat.PRIORITY_MAX)
                .setContentIntent(m_notificationPendingIntent);

        applyStealthToAlert(notificationBuilder);

        mNotificationManager.notify(R.id.notification_id_open_app_to_keep_connecting, notificationBuilder.build());
    }

    // Implementation of android.app.Service.onDestroy
    void onDestroy() {
        if (mNotificationManager != null) {
            // Cancel main service notification
            mNotificationManager.cancel(R.string.psiphon_service_notification_id);
            // Cancel upstream proxy error notification
            mNotificationManager.cancel(R.id.notification_id_upstream_proxy_error);
        }

        stopAndWaitForTunnel();
        new ServerHistoryStore(getContext()).clearCurrent();
        m_compositeDisposable.dispose();
        // Unregister host service for the VPN manager
        m_vpnManager.unregisterHostService();
    }

    void onRevoke() {
        MyLog.w(R.string.vpn_service_revoked, MyLog.Sensitivity.NOT_SENSITIVE);

        stopAndWaitForTunnel();
        PendingIntent vpnRevokedPendingIntent = getPendingIntent(m_parentService, INTENT_ACTION_VPN_REVOKED);
        // Try and foreground client activity with the vpnRevokedPendingIntent in order to notify user.
        // If Android < 10 or there is a live activity client then send the intent right away,
        // otherwise show a notification.
        if (Build.VERSION.SDK_INT < 29 || pingForActivity()) {
            try {
                vpnRevokedPendingIntent.send();
            } catch (PendingIntent.CanceledException e) {
                MyLog.w("vpnRevokedPendingIntent send failed: " + e);
            }
        } else {
            if (mNotificationManager == null) {
                return;
            }

            NotificationCompat.Builder notificationBuilder = new NotificationCompat.Builder(getContext(), NOTIFICATION_CHANNEL_ID);
            notificationBuilder
                    .setSmallIcon(R.drawable.ic_psiphon_alert_notification)
                    .setGroup(getContext().getString(R.string.alert_notification_group))
                    .setContentTitle(getContext().getString(R.string.notification_title_vpn_revoked))
                    .setContentText(getContext().getString(R.string.notification_text_vpn_revoked))
                    .setStyle(new NotificationCompat.BigTextStyle()
                            .bigText(getContext().getString(R.string.notification_text_vpn_revoked)))
                    .setPriority(NotificationCompat.PRIORITY_DEFAULT)
                    .setAutoCancel(true)
                    .setContentIntent(vpnRevokedPendingIntent);
            applyStealthToAlert(notificationBuilder);
            mNotificationManager.notify(R.id.notification_id_vpn_revoked, notificationBuilder.build());
        }
    }

    private void stopAndWaitForTunnel() {
        if (m_tunnelThread == null) {
            MyLog.i("TunnelManager: stopAndWaitForTunnel called but m_tunnelThread is null.");
            return;
        }

        // The `signalStopService`, which performs the latch countdown, may have already been called.
        // If it has not been called, then manually attempt to count down the latch here.
        // If the countdown hasn't been initiated, the `join` call may block the calling thread, potentially delaying execution.
        if (m_tunnelThreadStopSignal != null) {
            if (m_tunnelThreadStopSignal.getCount() > 1) {
                MyLog.e("TunnelManager: stopAndWaitForTunnel called but m_tunnelThreadStopSignal count is more than 1: " + m_tunnelThreadStopSignal.getCount());
            }

            MyLog.i("TunnelManager: counting down m_tunnelThreadStopSignal with count: " + m_tunnelThreadStopSignal.getCount());
            m_tunnelThreadStopSignal.countDown();
        }

        try {
            MyLog.i("TunnelManager: Waiting for tunnel thread to stop.");
            m_tunnelThread.join();
            MyLog.i("TunnelManager: Tunnel thread stopped.");
        } catch (InterruptedException e) {
            MyLog.w("TunnelManager: Interrupted while waiting for tunnel thread to stop.");
            Thread.currentThread().interrupt();
        }
        m_tunnelThreadStopSignal = null;
        m_tunnelThread = null;
    }

    // signalStopService signals the runTunnel thread to stop. The thread will
    // self-stop the service. This is the preferred method for stopping the
    // Psiphon tunnel service:
    // 1. VpnService doesn't respond to stopService calls
    // 2. The UI will not block while waiting for stopService to return
    public void signalStopService() {
        if (m_tunnelThreadStopSignal != null) {
            m_tunnelThreadStopSignal.countDown();
        }
        // Also set the persistent service running flag to false to prevent automatic restart upon app update.
        new AppPreferences(getContext()).put(getContext().getString(R.string.serviceRunningPreference), false);
    }

    private PendingIntent getPendingIntent(Context ctx, final String actionString) {
        return getPendingIntent(ctx, actionString, null);
    }

    private PendingIntent getPendingIntent(Context ctx, final String actionString, final Bundle extras) {
        // This comment is copied from MainActivity::HandleCurrentIntent
        //
        // MainActivity is exposed to other apps because it is declared as an entry point activity of the app in the manifest.
        // For the purpose of handling internal intents, such as handshake, etc., from the tunnel service we have declared a not
        // exported activity alias 'com.psiphon3.psiphonlibrary.TunnelIntentsHandler' that should act as a proxy for MainActivity.
        // We expect our own intents have a component set to 'com.psiphon3.psiphonlibrary.TunnelIntentsHandler', all other intents
        // should be ignored.
        Intent intent = new Intent();
        ComponentName intentComponentName = new ComponentName(m_parentService, "com.psiphon3.psiphonlibrary.TunnelIntentsHandler");
        intent.setComponent(intentComponentName);
        intent.setAction(actionString);
        intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);

        if (extras != null) {
            intent.putExtras(extras);
        }

        return PendingIntent.getActivity(
                ctx,
                0,
                intent,
                Build.VERSION.SDK_INT >= Build.VERSION_CODES.M ?
                        PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE :
                        PendingIntent.FLAG_UPDATE_CURRENT);
    }

    private Single<Config> getTunnelConfigSingle() {
        final AppPreferences multiProcessPreferences = new AppPreferences(getContext());

        Single<Config> configSingle = Single.fromCallable(() -> {
            Config tunnelConfig = new Config();
            tunnelConfig.egressRegion = multiProcessPreferences
                    .getString(getContext().getString(R.string.egressRegionPreference),
                            PsiphonConstants.REGION_CODE_ANY);
            tunnelConfig.disableTimeouts = multiProcessPreferences
                    .getBoolean(getContext().getString(R.string.disableTimeoutsPreference),
                            false);
            tunnelConfig.protocolSelection = multiProcessPreferences
                    .getString(getContext().getString(R.string.protocolSelectionPreference),
                            "auto");
            tunnelConfig.customTunnelProtocols = CustomTunnelProtocols.parse(multiProcessPreferences
                    .getString(getContext().getString(R.string.customTunnelProtocolsPreference),
                            ""));
            tunnelConfig.cdnFrontingCustomIpList = multiProcessPreferences
                    .getString(getContext().getString(R.string.cdnFrontingCustomIpListPreference),
                            "");
            tunnelConfig.cdnFrontingCustomSni = multiProcessPreferences
                    .getString(getContext().getString(R.string.cdnFrontingCustomSniPreference),
                            "");
            tunnelConfig.beastMode = multiProcessPreferences
                    .getBoolean(getContext().getString(R.string.beastModePreference),
                            true);
            tunnelConfig.beastModeWorkers = BeastModeWorkersPreference.parse(
                    multiProcessPreferences.getString(
                            getContext().getString(R.string.beastModeWorkersPreference),
                            String.valueOf(BeastModeWorkersPreference.DEFAULT)));
            tunnelConfig.conduitMode = multiProcessPreferences
                    .getString(getContext().getString(R.string.conduitModePreference),
                            "auto");
            try {
                tunnelConfig.conduitTimeoutSeconds = Integer.parseInt(
                        multiProcessPreferences.getString(
                                getContext().getString(R.string.conduitTimeoutPreference),
                                "180"));
            } catch (NumberFormatException e) {
                tunnelConfig.conduitTimeoutSeconds = 180;
            }
            tunnelConfig.rejectCensoredCountryProxies = multiProcessPreferences
                    .getBoolean(getContext().getString(R.string.rejectCensoredCountryProxiesPreference),
                            true);
            tunnelConfig.shareProxyOnNetwork = multiProcessPreferences
                    .getBoolean(getContext().getString(R.string.shareProxyOnNetworkPreference),
                            false);
            tunnelConfig.shareProxyOnNetworkSocksPort = parseOptionalProxyPort(
                    multiProcessPreferences.getString(
                            getContext().getString(R.string.shareProxyOnNetworkSocksPortPreference),
                            ""));
            tunnelConfig.shareProxyOnNetworkHttpPort = parseOptionalProxyPort(
                    multiProcessPreferences.getString(
                            getContext().getString(R.string.shareProxyOnNetworkHttpPortPreference),
                            ""));
            tunnelConfig.shareProxyOnNetworkUsername = normalizeProxyUsername(
                    multiProcessPreferences.getString(
                            getContext().getString(R.string.shareProxyOnNetworkUsernamePreference),
                            ""));
            tunnelConfig.shareProxyOnNetworkPassword = normalizeProxyPassword(
                    multiProcessPreferences.getString(
                            getContext().getString(R.string.shareProxyOnNetworkPasswordPreference),
                            ""));
            return tunnelConfig;
        });

        int deviceLocationPrecision = multiProcessPreferences
                .getInt(getContext().getString(R.string.deviceLocationPrecisionParameter),
                        0);

        Single<String> geoHashSingle =
                Location.getGeoHashSingle(getContext(), deviceLocationPrecision, 1000)
                        .onErrorReturnItem("");

        BiFunction<Config, String, Config> zipper =
                (config, deviceLocation) -> {
                    config.deviceLocation = deviceLocation;
                    return config;
                };

        return Single.zip(configSingle, geoHashSingle, zipper);
    }

    /**
     * Creates the service and alert channels, or renames them if they exist.
     * In stealth mode both get names that match the disguise.
     */
    private void ensureNotificationChannels() {
        if (mNotificationManager == null || Build.VERSION.SDK_INT < Build.VERSION_CODES.O) {
            return;
        }
        CharSequence channelName = DisguiseManager.getStealthChannelName(getContext());
        if (channelName == null) {
            channelName = getContext().getText(R.string.psiphon_service_notification_channel_name);
        }
        mNotificationManager.createNotificationChannel(new NotificationChannel(
                NOTIFICATION_CHANNEL_ID, channelName,
                NotificationManager.IMPORTANCE_LOW));

        CharSequence alertChannelName = DisguiseManager.getStealthAlertChannelName(getContext());
        if (alertChannelName == null) {
            alertChannelName = getContext().getText(R.string.psiphon_server_alert_notification_channel_name);
        }
        mNotificationManager.createNotificationChannel(new NotificationChannel(
                NOTIFICATION_SERVER_ALERT_CHANNEL_ID, alertChannelName,
                NotificationManager.IMPORTANCE_HIGH));
    }

    /**
     * With a disguise or the emblem icon selected, makes the notification icon and colour
     * match it and asks Android 17+ to show that icon instead of the app's main (flag)
     * launcher icon. Returns false for the default flag icon.
     */
    private boolean applyStealthIcon(NotificationCompat.Builder builder) {
        int glyph = DisguiseManager.getNotificationIcon(getContext(), false);
        if (glyph == 0) {
            return false;
        }
        // The small icon is a monochrome glyph on transparent so the status bar shows a
        // recognisable silhouette; setColor() tints the card's circle to match the disguise.
        // Do not call setLargeIcon(): that bitmap is drawn on the right, beside the text.
        builder.setSmallIcon(glyph);
        builder.setColor(DisguiseManager.getNotificationColor(getContext()));
        // Android 17 (API 37) draws the app's launcher icon on the notification card
        // instead of the small icon, which would reveal the real app. The public
        // Notification.EXTRA_PREFER_SMALL_ICON (API 37) opts out. We compile against
        // SDK 35, so use its constant value; older versions ignore the unknown extra.
        // Switch to the constant once compileSdk >= 37.
        Bundle preferSmallIconExtras = new Bundle();
        preferSmallIconExtras.putBoolean("android.app.preferSmallIcon", true);
        builder.addExtras(preferSmallIconExtras);
        builder.setBadgeIconType(NotificationCompat.BADGE_ICON_SMALL);
        return true;
    }

    /**
     * In stealth mode, replaces an alert's icon, title and text with the disguise's,
     * so "VPN stopped" and similar alerts don't name the real app. Tapping still
     * opens the app, which shows the real message.
     */
    private void applyStealthToAlert(NotificationCompat.Builder builder) {
        // The emblem icon gets its glyph here too, but keeps the real title and text
        boolean iconApplied = applyStealthIcon(builder);
        String title = DisguiseManager.getNotificationTitle(getContext());
        if (!iconApplied || title == null) {
            return;
        }
        String text = getContext().getString(R.string.disguise_notif_alert_text);
        builder.setContentTitle(title)
                .setContentText(text)
                .setStyle(new NotificationCompat.BigTextStyle().bigText(text));
    }

    private Notification createNotification(
            boolean alert,
            TunnelState.ConnectionData.NetworkConnectionState networkConnectionState) {
        int iconID;
        CharSequence contentText;
        CharSequence contentTitle;
        CharSequence ticker = null;
        int defaults = 0;

        // Determine connection state string for DisguiseManager
        String stateStr;
        if (networkConnectionState == TunnelState.ConnectionData.NetworkConnectionState.CONNECTED) {
            stateStr = "connected";
        } else if (networkConnectionState == TunnelState.ConnectionData.NetworkConnectionState.WAITING_FOR_NETWORK) {
            stateStr = "waiting";
        } else {
            stateStr = "connecting";
        }

        // Check if stealth notifications are enabled
        int stealthIcon = DisguiseManager.getNotificationIcon(getContext(),
                networkConnectionState == TunnelState.ConnectionData.NetworkConnectionState.CONNECTED);
        String stealthTitle = DisguiseManager.getNotificationTitle(getContext());
        String stealthText = DisguiseManager.getNotificationText(getContext(), stateStr);

        if (stealthIcon != 0 && stealthTitle != null && stealthText != null) {
            // Stealth mode: use disguise icon, title, and text
            iconID = stealthIcon;
            contentTitle = stealthTitle;
            contentText = stealthText;
        } else {
            // Normal mode: use default notification content
            contentTitle = getContext().getText(R.string.app_name);

            if (networkConnectionState == TunnelState.ConnectionData.NetworkConnectionState.CONNECTED) {
                iconID = R.drawable.notification_icon_connected;
                switch (vpnAppsExclusionSetting) {
                    case INCLUDE_APPS:
                        contentText = getContext().getResources()
                                .getQuantityString(R.plurals.psiphon_service_notification_message_vpn_include_apps,
                                        vpnAppsExclusionCount, vpnAppsExclusionCount);
                        break;
                    case EXCLUDE_APPS:
                        contentText = getContext().getResources()
                                .getQuantityString(R.plurals.psiphon_service_notification_message_vpn_exclude_apps,
                                        vpnAppsExclusionCount, vpnAppsExclusionCount);
                        break;
                    case ALL_APPS:
                    default:
                        contentText = getContext().getString(R.string.psiphon_service_notification_message_vpn_all_apps);
                        break;
                }
            } else if (networkConnectionState == TunnelState.ConnectionData.NetworkConnectionState.WAITING_FOR_NETWORK) {
                iconID = R.drawable.notification_icon_waiting;
                contentText = getContext().getString(R.string.waiting_for_network_connectivity);
                ticker = getContext().getText(R.string.waiting_for_network_connectivity);
            } else {
                iconID = R.drawable.notification_icon_connecting_animation;
                contentText = getContext().getString(R.string.psiphon_service_notification_message_connecting);
                ticker = getContext().getText(R.string.psiphon_service_notification_message_connecting);
            }
        }

        // Only add notification vibration and sound defaults from preferences
        // when user has access to Sound and Vibration in the app's settings.
        if (alert && Utils.supportsNotificationSound()) {
            final AppPreferences multiProcessPreferences = new AppPreferences(getContext());

            if (multiProcessPreferences.getBoolean(
                    getContext().getString(R.string.preferenceNotificationsWithSound), false)) {
                defaults |= Notification.DEFAULT_SOUND;
            }
            if (multiProcessPreferences.getBoolean(
                    getContext().getString(R.string.preferenceNotificationsWithVibrate), false)) {
                defaults |= Notification.DEFAULT_VIBRATE;
            }
        }

        Intent stopTunnelIntent = new Intent(getContext(), m_parentService.getClass());
        stopTunnelIntent.setAction(INTENT_ACTION_STOP_TUNNEL);
        PendingIntent stopTunnelPendingIntent = PendingIntent.getService(
                getContext(),
                0,
                stopTunnelIntent,
                Build.VERSION.SDK_INT >= Build.VERSION_CODES.M ?
                        PendingIntent.FLAG_IMMUTABLE : 0);
        NotificationCompat.Action notificationAction = new NotificationCompat.Action.Builder(
                R.drawable.ic_btn_stop,
                getContext().getString(R.string.stop),
                stopTunnelPendingIntent)
                .build();

        NotificationCompat.Builder notificationBuilder = new NotificationCompat.Builder(getContext(), NOTIFICATION_CHANNEL_ID);
        notificationBuilder
                .setSmallIcon(iconID)
                .setGroup(getContext().getString(R.string.status_notification_group))
                .setContentTitle(contentTitle)
                .setContentText(contentText)
                .setStyle(new NotificationCompat.BigTextStyle().bigText(contentText))
                .setTicker(ticker)
                .setDefaults(defaults)
                .setContentIntent(m_notificationPendingIntent)
                .setOngoing(true);

        applyStealthIcon(notificationBuilder);

        // In stealth mode, hide the Stop action button (it would look suspicious
        // on a "Calculator" or "Weather" notification)
        if (stealthIcon == 0) {
            notificationBuilder.addAction(notificationAction);
        }

        return notificationBuilder.build();
    }

    /**
     * Update the context used to get resources with the passed context
     *
     * @param context the new context to use for resources
     */
    void updateContext(Context context) {
        m_context = context;
    }

    private synchronized void postServiceNotification(
            boolean alert,
            TunnelState.ConnectionData.NetworkConnectionState networkConnectionState) {
        if (mNotificationManager != null) {
            m_Handler.post(new Runnable() {
                @Override
                public void run() {
                    Notification notification = createNotification(alert, networkConnectionState);
                    mNotificationManager.notify(
                            R.string.psiphon_service_notification_id,
                            notification);
                }
            });
        }
    }

    private boolean isSelectedEgressRegionAvailable(List<String> availableRegions) {
        String selectedEgressRegion = m_tunnelConfig.egressRegion;
        if (selectedEgressRegion == null || selectedEgressRegion.equals(PsiphonConstants.REGION_CODE_ANY)) {
            // User region is either not set or set to 'Best Performance', do nothing
            return true;
        }

        for (String regionCode : availableRegions) {
            if (selectedEgressRegion.equals(regionCode)) {
                return true;
            }
        }
        return false;
    }

    private static class MessengerWrapper {
        @NonNull
        Messenger messenger;
        boolean isActivity;

        MessengerWrapper(@NonNull Messenger messenger, Bundle data) {
            this.messenger = messenger;
            if (data != null) {
                isActivity = data.getBoolean(IS_CLIENT_AN_ACTIVITY, false);
            }
        }

        void send(Message message) throws RemoteException {
            messenger.send(message);
        }
    }

    private final Messenger m_incomingMessenger = new Messenger(
            new IncomingMessageHandler(this));
    private final HashMap<Integer, MessengerWrapper> mClients = new HashMap<>();


    private static class IncomingMessageHandler extends Handler {
        private final WeakReference<TunnelManager> mTunnelManager;
        private final ClientToServiceMessage[] csm = ClientToServiceMessage.values();

        IncomingMessageHandler(TunnelManager manager) {
            mTunnelManager = new WeakReference<>(manager);
        }

        @Override
        public void handleMessage(Message msg) {
            TunnelManager manager = mTunnelManager.get();
            switch (csm[msg.what]) {
                case REGISTER:
                    if (manager != null) {
                        if (msg.replyTo == null) {
                            MyLog.w("Error registering a client: client's messenger is null.");
                            return;
                        }
                        MessengerWrapper client = new MessengerWrapper(msg.replyTo, msg.getData());
                        // Respond immediately to the new client with current connection state and
                        // data stats. All following distinct tunnel connection updates will be provided
                        // by an Rx connectionStatusUpdaterDisposable() subscription to all clients.
                        List<Message> messageList = new ArrayList<>();
                        messageList.add(manager.composeClientMessage(ServiceToClientMessage.TUNNEL_CONNECTION_STATE.ordinal(),
                                manager.getTunnelStateBundle()));
                        messageList.add(manager.composeClientMessage(ServiceToClientMessage.DATA_TRANSFER_STATS.ordinal(),
                                manager.getDataTransferStatsBundle()));
                        for (Message message : messageList) {
                            try {
                                client.send(message);
                            } catch (RemoteException e) {
                                // Client is dead, do not add it to the clients list
                                return;
                            }
                        }
                        manager.mClients.put(msg.replyTo.hashCode(), client);
                        manager.m_newClientPublishRelay.accept(new Object());
                    }
                    break;

                case UNREGISTER:
                    if (manager != null) {
                        manager.mClients.remove(msg.replyTo.hashCode());
                    }
                    break;

                case STOP_SERVICE:
                    if (manager != null) {
                        // Ignore the message if the sender is not registered
                        if (manager.mClients.get(msg.replyTo.hashCode()) == null) {
                            return;
                        }
                        // Do not send any more messages after a stop was commanded.
                        // Client side will receive a ServiceConnection.onServiceDisconnected callback
                        // when the service finally stops.
                        manager.mClients.clear();
                        manager.signalStopService();
                    }
                    break;

                case RESTART_TUNNEL:
                    if (manager != null) {
                        // Ignore the message if the sender is not registered
                        if (manager.mClients.get(msg.replyTo.hashCode()) == null) {
                            return;
                        }

                        // TODO: notify client that the tunnel is going to restart
                        //  rather than reporting tunnel is not connected?
                        manager.m_networkConnectionStatePublishRelay.accept(TunnelState.ConnectionData.NetworkConnectionState.CONNECTING);
                        manager.m_compositeDisposable.add(
                                manager.getTunnelConfigSingle()
                                        .doOnSuccess(config -> {
                                            manager.m_vpnManager.stopRouteThroughTunnel();
                                            manager.m_isRoutingThroughTunnelPublishRelay.accept(Boolean.FALSE);
                                            manager.setTunnelConfig(config);
                                            manager.onRestartTunnel();
                                        })
                                        .subscribe());
                    }
                    break;

                case CHANGED_LOCALE:
                    if (manager != null) {
                        // Ignore the message if the sender is not registered
                        if (manager.mClients.get(msg.replyTo.hashCode()) == null) {
                            return;
                        }
                        setLocale(manager);
                    }
                    break;

                case NFC_CONNECTION_INFO_EXCHANGE_EXPORT:
                    if (manager != null) {
                        MessengerWrapper client = manager.mClients.get(msg.replyTo.hashCode());
                        if (client != null) {
                            String exportExchangePayload = manager.m_tunnel.exportExchangePayload();
                            Bundle bundle = new Bundle();
                            bundle.putString(DATA_NFC_CONNECTION_INFO_EXCHANGE, exportExchangePayload);
                            Message message = manager.composeClientMessage(
                                    ServiceToClientMessage.NFC_CONNECTION_INFO_EXCHANGE_EXPORT.ordinal(),
                                    bundle);
                            try {
                                client.send(message);
                            } catch (RemoteException ignored) {
                            }
                        }
                    }
                    break;

                    case NFC_CONNECTION_INFO_EXCHANGE_IMPORT:
                        if (manager != null) {
                            Bundle bundle = msg.getData();
                            String importExchangePayload = bundle.getString(DATA_NFC_CONNECTION_INFO_EXCHANGE);
                            manager.m_tunnel.importExchangePayload(importExchangePayload);
                        }
                        break;

                case REFRESH_NOTIFICATIONS:
                    if (manager != null) {
                        if (manager.mClients.get(msg.replyTo.hashCode()) == null) {
                            return;
                        }
                        manager.updateNotifications();
                    }
                    break;

                default:
                    super.handleMessage(msg);
            }
        }
    }

    private static void setLocale(TunnelManager manager) {
        LocaleManager localeManager = LocaleManager.getInstance(manager.m_parentService);
        String languageCode = localeManager.getLanguage();
        if (localeManager.isSystemLocale(languageCode)) {
            manager.m_context = localeManager.resetToSystemLocale(manager.m_parentService);
        } else {
            manager.m_context = localeManager.setNewLocale(manager.m_parentService, languageCode);
        }
        manager.updateNotifications();
        // Also update upgrade notifications
        UpgradeManager.UpgradeInstaller.updateNotification(manager.getContext());
    }

    private Message composeClientMessage(int what, Bundle data) {
        Message msg = Message.obtain(null, what);
        if (data != null) {
            msg.setData(data);
        }
        return msg;
    }

    private void sendClientMessage(int what, Bundle data) {
        Message msg = composeClientMessage(what, data);
        for (Iterator i = mClients.entrySet().iterator(); i.hasNext(); ) {
            Map.Entry pair = (Map.Entry) i.next();
            MessengerWrapper messenger = (MessengerWrapper) pair.getValue();
            try {
                messenger.send(msg);
            } catch (RemoteException e) {
                // The client is dead.  Remove it from the list;
                i.remove();
            }
        }
    }

    private boolean pingForActivity() {
        Message msg = composeClientMessage(ServiceToClientMessage.PING.ordinal(), null);
        for (Map.Entry<Integer, MessengerWrapper> entry : mClients.entrySet()) {
            MessengerWrapper messenger = entry.getValue();
            if (messenger.isActivity) {
                try {
                    messenger.send(msg);
                    return true;
                } catch (RemoteException ignore) {
                }
            }
        }
        return false;
    }

    private void sendHandshakeIntent() {
        PendingIntent handshakePendingIntent = getPendingIntent(m_parentService, INTENT_ACTION_HANDSHAKE, getTunnelStateBundle());
        try {
            handshakePendingIntent.send();
        } catch (PendingIntent.CanceledException e) {
            MyLog.w("handshakePendingIntent send failed: " + e);
        }
    }

    private Bundle getTunnelStateBundle() {
        // Update with the latest sponsorId from the tunnel config
        m_tunnelState.sponsorId = m_tunnelConfig != null ? m_tunnelConfig.sponsorId : "";

        Bundle data = new Bundle();
        data.putBoolean(DATA_TUNNEL_STATE_IS_RUNNING, m_tunnelState.isRunning);
        data.putInt(DATA_TUNNEL_STATE_LISTENING_LOCAL_SOCKS_PROXY_PORT, m_tunnelState.listeningLocalSocksProxyPort);
        data.putInt(DATA_TUNNEL_STATE_LISTENING_LOCAL_HTTP_PROXY_PORT, m_tunnelState.listeningLocalHttpProxyPort);
        data.putSerializable(DATA_TUNNEL_STATE_NETWORK_CONNECTION_STATE, m_tunnelState.networkConnectionState);
        data.putString(DATA_TUNNEL_STATE_CLIENT_REGION, m_tunnelState.clientRegion);
        data.putString(DATA_TUNNEL_STATE_SPONSOR_ID, m_tunnelState.sponsorId);
        data.putStringArrayList(DATA_TUNNEL_STATE_HOME_PAGES, m_tunnelState.homePages);
        data.putSerializable(DATA_TUNNEL_STATE_VPN_MODE, m_tunnelState.vpnMode);
        data.putStringArrayList(DATA_TUNNEL_STATE_VPN_APPS, m_tunnelState.vpnApps);
        data.putBoolean(DATA_TUNNEL_STATE_SHARE_PROXY_ON_NETWORK, m_tunnelState.shareProxyOnNetwork);
        return data;
    }

    private Bundle getDataTransferStatsBundle() {
        Bundle data = new Bundle();
        data.putLong(DATA_TRANSFER_STATS_CONNECTED_TIME, DataTransferStats.getDataTransferStatsForService().m_connectedTime);
        data.putLong(DATA_TRANSFER_STATS_TOTAL_BYTES_SENT, DataTransferStats.getDataTransferStatsForService().m_totalBytesSent);
        data.putLong(DATA_TRANSFER_STATS_TOTAL_BYTES_RECEIVED, DataTransferStats.getDataTransferStatsForService().m_totalBytesReceived);
        data.putParcelableArrayList(DATA_TRANSFER_STATS_SLOW_BUCKETS, DataTransferStats.getDataTransferStatsForService().m_slowBuckets);
        data.putLong(DATA_TRANSFER_STATS_SLOW_BUCKETS_LAST_START_TIME, DataTransferStats.getDataTransferStatsForService().m_slowBucketsLastStartTime);
        data.putParcelableArrayList(DATA_TRANSFER_STATS_FAST_BUCKETS, DataTransferStats.getDataTransferStatsForService().m_fastBuckets);
        data.putLong(DATA_TRANSFER_STATS_FAST_BUCKETS_LAST_START_TIME, DataTransferStats.getDataTransferStatsForService().m_fastBucketsLastStartTime);
        return data;
    }

    private final static String LEGACY_SERVER_ENTRY_FILENAME = "psiphon_server_entries.json";
    private final static String GEOIP_DATABASE_FILENAME = "GeoLite2-Country.mmdb";

    static String getServerEntries(Context context) {
        StringBuilder list = new StringBuilder();

        for (String encodedServerEntry : EmbeddedValues.EMBEDDED_SERVER_LIST) {
            list.append(encodedServerEntry);
            list.append("\n");
        }

        // Delete legacy server entries if they exist
        context.deleteFile(LEGACY_SERVER_ENTRY_FILENAME);

        return list.toString();
    }

    /**
     * Copy the GeoIP database from assets to the app's files directory if it doesn't exist
     * or is older than the APK. Returns the path to the database file, or null if copy failed.
     */
    private static String copyGeoIPDatabaseFromAssets(Context context) {
        File geoIPFile = new File(context.getFilesDir(), GEOIP_DATABASE_FILENAME);

        try {
            // Check if we need to update the database by comparing APK install time
            long apkLastModified = context.getPackageManager()
                    .getPackageInfo(context.getPackageName(), 0).lastUpdateTime;

            if (geoIPFile.exists() && geoIPFile.lastModified() >= apkLastModified) {
                // Database is up to date
                return geoIPFile.getAbsolutePath();
            }

            // Copy from assets
            java.io.InputStream in = context.getAssets().open(GEOIP_DATABASE_FILENAME);
            java.io.FileOutputStream out = new java.io.FileOutputStream(geoIPFile);
            byte[] buffer = new byte[8192];
            int read;
            while ((read = in.read(buffer)) != -1) {
                out.write(buffer, 0, read);
            }
            out.flush();
            out.close();
            in.close();

            // Set last modified to APK time so we know it's current
            geoIPFile.setLastModified(apkLastModified);

            MyLog.i("GeoIP", "copied", true, "path", geoIPFile.getAbsolutePath());
            return geoIPFile.getAbsolutePath();
        } catch (Exception e) {
            MyLog.w("GeoIP", "copyFailed", true, "error", e.getMessage());
            return null;
        }
    }

    // List of country codes for countries known to heavily censor internet access.
    // These proxies are rejected to prevent connecting through potentially malicious
    // or ineffective proxies located in censored countries.
    private static final String[] CENSORED_COUNTRY_CODES = {
            "IR",  // Iran
            "CN",  // China
            "RU",  // Russia
            "BY",  // Belarus
            "TM",  // Turkmenistan
            "KP",  // North Korea
    };

    // Preset protocol lists are shared with the protocol settings screen.
    private static final String[] CONDUIT_TUNNEL_PROTOCOLS = CustomTunnelProtocols.PRESET_CONDUIT;
    private static final String[] CDN_FRONTING_TUNNEL_PROTOCOLS = CustomTunnelProtocols.PRESET_CDN_FRONTING;
    private static final String[] DIRECT_TUNNEL_PROTOCOLS = CustomTunnelProtocols.PRESET_DIRECT;

    private Handler sendDataTransferStatsHandler = new Handler();
    private final long sendDataTransferStatsIntervalMs = 1000;
    private Runnable sendDataTransferStats = new Runnable() {
        @Override
        public void run() {
            sendClientMessage(ServiceToClientMessage.DATA_TRANSFER_STATS.ordinal(), getDataTransferStatsBundle());
            sendDataTransferStatsHandler.postDelayed(this, sendDataTransferStatsIntervalMs);
        }
    };

    private void runTunnel() {
        Utils.initializeSecureRandom();
        // Also set locale
        setLocale(this);

        final String stdErrRedirectPath = PsiphonCrashService.getStdRedirectPath(m_parentService);
        NDCrash.nativeInitializeStdErrRedirect(stdErrRedirectPath);

        m_isStopping.set(false);
        m_conduitFallbackToPublic = false; // Reset fallback state for fresh tunnel start
        m_networkConnectionStatePublishRelay.accept(TunnelState.ConnectionData.NetworkConnectionState.CONNECTING);
        m_isRoutingThroughTunnelPublishRelay.accept(Boolean.FALSE);

        // Notify if an upgrade has already been downloaded and is waiting for install
        UpgradeManager.UpgradeInstaller.notifyUpgrade(getContext(), PsiphonTunnel.getDefaultUpgradeDownloadFilePath(getContext()));

        MyLog.i(R.string.starting_tunnel, MyLog.Sensitivity.NOT_SENSITIVE);

        m_tunnelState.homePages.clear();

        DataTransferStats.getDataTransferStatsForService().startSession();
        sendDataTransferStatsHandler.postDelayed(sendDataTransferStats, sendDataTransferStatsIntervalMs);

        try {
            m_vpnManager.setShareProxyOnNetwork(m_tunnelConfig.shareProxyOnNetwork);
            m_vpnManager.vpnEstablish();
            MyLog.i(R.string.vpn_service_running, MyLog.Sensitivity.NOT_SENSITIVE);

            m_tunnel.setVpnMode(true);
            m_tunnel.startTunneling(getServerEntries(m_parentService));

            // Start conduit fallback timer immediately after tunneling begins.
            // We can't wait for onConnecting() because tunnel-core may never emit
            // a connecting notice when using INPROXY protocols with a personal
            // compartment ID that has no matching proxies.
            m_Handler.post(new Runnable() {
                @Override
                public void run() {
                    startConduitFallbackTimerIfNeeded();
                }
            });

            try {
                m_tunnelThreadStopSignal.await();
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
        } catch (IllegalStateException |
                 IllegalArgumentException |
                 SecurityException |
                 PsiphonTunnel.Exception e) {
            String errorMessage = e.getMessage();
            MyLog.e(R.string.start_tunnel_failed, MyLog.Sensitivity.NOT_SENSITIVE, errorMessage);
            if ((errorMessage.startsWith("get package uid:") || errorMessage.startsWith("getPackageUid:"))
                    && errorMessage.endsWith("android.permission.INTERACT_ACROSS_USERS.")) {
                MyLog.i(R.string.vpn_exclusions_conflict, MyLog.Sensitivity.NOT_SENSITIVE);
            }
        } finally {
            MyLog.i(R.string.stopping_tunnel, MyLog.Sensitivity.NOT_SENSITIVE);

            m_isStopping.set(true);
            cancelConduitFallbackTimer();
            m_networkConnectionStatePublishRelay.accept(TunnelState.ConnectionData.NetworkConnectionState.CONNECTING);
            m_isRoutingThroughTunnelPublishRelay.accept(false);
            m_vpnManager.vpnTeardown();
            m_tunnel.stop();

            sendDataTransferStatsHandler.removeCallbacks(sendDataTransferStats);
            DataTransferStats.getDataTransferStatsForService().stop();

            MyLog.i(R.string.stopped_tunnel, MyLog.Sensitivity.NOT_SENSITIVE);

            // Stop service
            m_parentService.stopForeground(true);
            m_parentService.stopSelf();
        }
    }

    private void onRestartTunnel() {
        m_Handler.post(new Runnable() {
            @Override
            public void run() {
                try {
                    m_tunnel.restartPsiphon();
                } catch (PsiphonTunnel.Exception e) {
                    MyLog.e(R.string.start_tunnel_failed, MyLog.Sensitivity.NOT_SENSITIVE, e.getMessage());
                }
            }
        });
    }

    @Override
    public Context getContext() {
        return m_context;
    }

    @Override
    public void bindToDevice(long fileDescriptor) {
        if (m_parentService instanceof VpnService) {
            if (!((VpnService) m_parentService).protect((int) fileDescriptor)) {
                throw new RuntimeException("VpnService.protect() failed");
            }
        }
    }

    @Override
    public Builder vpnServiceBuilder() {
        // Create a new VpnService.Builder instance and set the session name to the app name^M
        Builder vpnBuilder = ((VpnService) m_parentService)
                .new Builder()
                .setSession(getContext().getString(R.string.app_name));
        // only can control tunneling post lollipop
        if (Build.VERSION.SDK_INT < LOLLIPOP) {
            return vpnBuilder;
        }

//        Added on API 29:
//        Marks the VPN network as metered. A VPN network is classified as metered when the user is
//        sensitive to heavy data usage due to monetary costs and/or data limitations. In such cases,
//        you should set this to true so that apps on the system can avoid doing large data transfers.
//        Otherwise, set this to false. Doing so would cause VPN network to inherit its meteredness
//        from its underlying networks.
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            vpnBuilder.setMetered(false);
        }

        Context context = getContext();
        PackageManager pm = context.getPackageManager();

        // Reset VPN config state
        m_tunnelState.vpnApps.clear();

        VpnAppsUtils.VpnAppsExclusionSetting vpnMode = VpnAppsUtils.getVpnAppsExclusionMode(context);
        m_tunnelState.vpnMode = vpnMode;

        switch (vpnMode) {
            case ALL_APPS:
                vpnAppsExclusionSetting = VpnAppsUtils.VpnAppsExclusionSetting.ALL_APPS;
                vpnAppsExclusionCount = 0;
                break;

            case INCLUDE_APPS:
                Set<String> includedApps = VpnAppsUtils.getUserControllableAppsIncludedInVpn(context);
                int includedAppsCount = includedApps.size();
                // allow the selected apps
                for (Iterator<String> iterator = includedApps.iterator(); iterator.hasNext(); ) {
                    String packageId = iterator.next();
                    // VpnBuilder.addAllowedApplication() is supposed to throw NameNotFoundException
                    // in case the app is no longer available but we observed this is not the case.
                    // Therefore we will perform our own check first
                    if (!PackageHelper.isPackageInstalled(pm, packageId)) {
                        // If the app is no longer installed, remove it from the list
                        iterator.remove();
                        continue;
                    }

                    try {
                        vpnBuilder.addAllowedApplication(packageId);
                        m_tunnelState.vpnApps.add(packageId);
                        MyLog.i(R.string.individual_app_included, MyLog.Sensitivity.SENSITIVE_FORMAT_ARGS, packageId);
                    } catch (PackageManager.NameNotFoundException e) {
                        iterator.remove();
                        MyLog.w("TunnelManager: VpnBuilder: failed to add " + packageId + " to allowed VPN applications, package not found");
                    }
                }
                // If some packages are no longer installed, updated persisted set
                if (includedAppsCount != includedApps.size()) {
                    VpnAppsUtils.setUserAppsToIncludeInVpn(context, includedApps);
                    includedAppsCount = includedApps.size();
                }

                if (includedAppsCount > 0) {
                    // If there are included apps, set the exclusion mode to INCLUDE_APPS
                    // and add the default included apps to the list
                    vpnAppsExclusionSetting = VpnAppsUtils.VpnAppsExclusionSetting.INCLUDE_APPS;
                    Set<String> managedIncludedApps = VpnRulesHelper.getAllManagedInclusionApps();
                    for (String packageId : managedIncludedApps) {
                        if (shouldAlwaysIncludeInVpn(pm, packageId)) {
                            try {
                                vpnBuilder.addAllowedApplication(packageId);
                                m_tunnelState.vpnApps.add(packageId);
                                // Output the package name of the app that is included by default; do not update the count
                                MyLog.i(R.string.individual_app_included, MyLog.Sensitivity.SENSITIVE_FORMAT_ARGS,
                                        packageId);
                            } catch (PackageManager.NameNotFoundException e) {
                                MyLog.w("TunnelManager: VpnBuilder: failed to add " + packageId + " to allowed VPN applications, package not found");
                            }
                        } else {
                            MyLog.w("TunnelManager: VpnBuilder: failed to add " + packageId + " to allowed VPN applications, version rules or trust verification failed");
                        }
                    }

                    // Also always include the Psiphon app itself in this mode
                    // Note that we are not checking if the app is installed here, we trust that self is always installed
                    // and log a warning if it is not (should never happen)
                    try {
                        vpnBuilder.addAllowedApplication(context.getPackageName());
                        m_tunnelState.vpnApps.add(context.getPackageName());
                        MyLog.i(R.string.individual_app_included, MyLog.Sensitivity.SENSITIVE_FORMAT_ARGS,
                                context.getPackageName());
                    } catch (PackageManager.NameNotFoundException e) {
                        MyLog.w("TunnelManager: VpnBuilder: failed to add self to allowed VPN applications, package not found");
                    }
                } else {
                    // If there are no apps to include, set the exclusion mode to ALL_APPS
                    // Note that we will be excluding default excluded apps in this case later.
                    vpnAppsExclusionSetting = VpnAppsUtils.VpnAppsExclusionSetting.ALL_APPS;
                }

                vpnAppsExclusionCount = includedAppsCount;
                break;

            case EXCLUDE_APPS:
                Set<String> excludedApps = VpnAppsUtils.getUserControllableAppsExcludedFromVpn(context);
                int excludedAppsCount = excludedApps.size();
                // disallow the selected apps
                for (Iterator<String> iterator = excludedApps.iterator(); iterator.hasNext(); ) {
                    String packageId = iterator.next();
                    // VpnBuilder.addDisallowedApplication() is supposed to throw NameNotFoundException
                    // in case the app is no longer available but we observed this is not the case.
                    // Therefore we will perform our own check first.
                    if (!PackageHelper.isPackageInstalled(pm, packageId)) {
                        // If the app is no longer installed, remove it from the list
                        iterator.remove();
                        continue;
                    }

                    try {
                        vpnBuilder.addDisallowedApplication(packageId);
                        m_tunnelState.vpnApps.add(packageId);
                        MyLog.i(R.string.individual_app_excluded, MyLog.Sensitivity.SENSITIVE_FORMAT_ARGS,
                                packageId);
                    } catch (PackageManager.NameNotFoundException e) {
                        iterator.remove();
                        MyLog.w("TunnelManager: VpnBuilder: failed to add " + packageId + " to disallowed VPN applications, package not found");
                    }
                }
                // If some packages are no longer installed update persisted set
                if (excludedAppsCount != excludedApps.size()) {
                    VpnAppsUtils.setUserAppsToExcludeFromVpn(context, excludedApps);
                    excludedAppsCount = excludedApps.size();
                }

                if (excludedAppsCount > 0) {
                    // If there are excluded apps, set the exclusion mode to EXCLUDE_APPS
                    // and add the default excluded apps to the list
                    vpnAppsExclusionSetting = VpnAppsUtils.VpnAppsExclusionSetting.EXCLUDE_APPS;
                    Set<String> managedExcludedApps = VpnRulesHelper.getAllManagedExclusionApps();

                    for (String packageId : managedExcludedApps) {
                        if (shouldAlwaysExcludeFromVpn(pm, packageId)) {
                            try {
                                vpnBuilder.addDisallowedApplication(packageId);
                                m_tunnelState.vpnApps.add(packageId);
                                // Output the package name of the app that is excluded by default; do not update the count
                                MyLog.i(R.string.individual_app_excluded, MyLog.Sensitivity.SENSITIVE_FORMAT_ARGS,
                                        packageId);
                            } catch (PackageManager.NameNotFoundException e) {
                                MyLog.w("TunnelManager: VpnBuilder: failed to add " + packageId + " to disallowed VPN applications, package not found");
                            }
                        } else {
                            MyLog.w("TunnelManager: VpnBuilder: failed to add " + packageId + " to disallowed VPN applications, version rules or trust verification failed");
                        }
                    }
                } else {
                    // If there are no apps to exclude, set the exclusion mode to ALL_APPS
                    // Note that we will be excluding default excluded apps in this case later.
                    vpnAppsExclusionSetting = VpnAppsUtils.VpnAppsExclusionSetting.ALL_APPS;
                }

                vpnAppsExclusionCount = excludedAppsCount;
                break;
        }

        // If we are in ALL_APPS mode then disallow apps that should not be tunneled by default if the device supports
        // VPN exclusions.
        if (vpnAppsExclusionSetting == VpnAppsUtils.VpnAppsExclusionSetting.ALL_APPS) {
            if (Utils.supportsVpnExclusions()) {
                Set<String> managedExcludedApps = VpnRulesHelper.getAllManagedExclusionApps();
                // If there are no managed excluded apps, output no apps excluded message
                if (managedExcludedApps.isEmpty()) {
                    MyLog.i(R.string.no_apps_excluded, MyLog.Sensitivity.SENSITIVE_FORMAT_ARGS);
                } else {
                    // Update tunnel state mode for accurate IPC data (app tunneling decisions)
                    // but keep vpnAppsExclusionSetting as ALL_APPS for UI (notifications show "tunneling all apps")
                    m_tunnelState.vpnMode = VpnAppsUtils.VpnAppsExclusionSetting.EXCLUDE_APPS;

                    for (String packageId : managedExcludedApps) {
                        if (shouldAlwaysExcludeFromVpn(pm, packageId)) {
                            try {
                                vpnBuilder.addDisallowedApplication(packageId);
                                m_tunnelState.vpnApps.add(packageId);
                                // Output the package name of the app that is excluded
                                MyLog.i(R.string.individual_app_excluded, MyLog.Sensitivity.SENSITIVE_FORMAT_ARGS,
                                        packageId);
                            } catch (PackageManager.NameNotFoundException e) {
                                MyLog.w("TunnelManager: VpnBuilder: failed to add " + packageId + " to disallowed VPN applications, package not found");
                            }
                        } else {
                            MyLog.w("TunnelManager: VpnBuilder: failed to add " + packageId + " to disallowed VPN applications, version rules or trust verification failed");
                        }
                    }
                }
            } else {
                // If the device does not support VPN exclusions, output no apps excluded message
                MyLog.i(R.string.no_apps_excluded, MyLog.Sensitivity.SENSITIVE_FORMAT_ARGS);
            }
        }

        return vpnBuilder;
    }

    /**
     * Create a tunnel-core config suitable for different tasks (i.e., the main Psiphon app
     * tunnel, the UpgradeChecker temp tunnel and the FeedbackWorker upload operation).
     *
     * @param context
     * @param tunnelConfig     Config values to be set in the tunnel core config.
     * @param useUpstreamProxy If an upstream proxy has been configured, include it in the returned
     *                         config. Used to omit the proxy from the returned config when network
     *                         operations will already be tunneled over a connection which uses the
     *                         configured upstream proxy.
     * @param tempTunnelName   null if not a temporary tunnel. If set, must be a valid to use in file path.
     * @return JSON string of config. null on error.
     */
    private static JSONArray jsonArray(String... values) {
        JSONArray array = new JSONArray();
        for (String value : values) {
            array.put(value);
        }
        return array;
    }

    private static JSONObject makeCdnFrontingOverride(
            String overrideID,
            JSONArray matchFrontingProviderIDRegexes,
            JSONArray matchDialAddressRegexes,
            String dialAddress,
            String sniServerName,
            JSONArray verifyServerNames,
            JSONArray alpnProtocols) throws JSONException {
        JSONObject override = new JSONObject();
        override.put("OverrideID", overrideID);
        if (matchFrontingProviderIDRegexes != null) {
            override.put("MatchFrontingProviderIDRegexes", matchFrontingProviderIDRegexes);
        }
        if (matchDialAddressRegexes != null) {
            override.put("MatchDialAddressRegexes", matchDialAddressRegexes);
        }
        override.put("DialAddresses", jsonArray(dialAddress));
        override.put("SNIServerName", sniServerName);
        override.put("VerifyServerNames", verifyServerNames);
        override.put("ALPNProtocols", alpnProtocols);
        override.put("TLSProfile", "Chrome-83");
        return override;
    }

    private static JSONArray makeEdgeVerifyServerNames(String ipAddress, String sniServerName) {
        JSONArray verifyServerNames = new JSONArray();
        Set<String> addedNames = new HashSet<>();

        putUniqueString(verifyServerNames, addedNames, sniServerName);
        putUniqueString(verifyServerNames, addedNames, ipAddress);
        putUniqueString(verifyServerNames, addedNames, "a248.e.akamai.net");
        putUniqueString(verifyServerNames, addedNames, "a.akamaized.net");
        putUniqueString(verifyServerNames, addedNames, "a.akamaized-staging.net");
        putUniqueString(verifyServerNames, addedNames, "a.akamaihd.net");
        putUniqueString(verifyServerNames, addedNames, "a.akamaihd-staging.net");
        putUniqueString(verifyServerNames, addedNames, "www.akamai.com");

        return verifyServerNames;
    }

    private static void putUniqueString(JSONArray array, Set<String> values, String value) {
        if (!TextUtils.isEmpty(value) && values.add(value)) {
            array.put(value);
        }
    }

    private static JSONObject makeEdgeCdnFrontingOverride(
            String overrideID,
            String ipAddress,
            String customSni) throws JSONException {

        String sniServerName = TextUtils.isEmpty(customSni) ? ipAddress : customSni;

        return makeCdnFrontingOverride(
                overrideID,
                null,
                jsonArray(".*"),
                ipAddress,
                sniServerName,
                makeEdgeVerifyServerNames(ipAddress, sniServerName),
                jsonArray("http/1.1"));
    }

    private static void putEdgeCdnFrontingOverride(
            JSONArray overrides,
            Set<String> dialAddresses,
            String overrideID,
            String ipAddress,
            String customSni) throws JSONException {
        if (dialAddresses.add(ipAddress)) {
            overrides.put(makeEdgeCdnFrontingOverride(overrideID, ipAddress, customSni));
        }
    }

    private static List<String> parseCdnFrontingCustomIpCandidates(String customIpList) {
        ArrayList<String> ipCandidates = new ArrayList<>();
        if (TextUtils.isEmpty(customIpList)) {
            return ipCandidates;
        }

        Set<String> seen = new HashSet<>();
        for (String entry : customIpList.split("[\\s,;]+")) {
            String ipCandidate = entry.trim();
            if (ipCandidate.isEmpty() ||
                    (!isValidIPv4Address(ipCandidate) && !isValidIPv4Cidr(ipCandidate))) {
                continue;
            }
            if (seen.add(ipCandidate)) {
                ipCandidates.add(ipCandidate);
            }
        }

        return ipCandidates;
    }

    private static List<String> parseCdnFrontingCustomSniList(String customSni) {
        ArrayList<String> sniServerNames = new ArrayList<>();
        if (TextUtils.isEmpty(customSni)) {
            return sniServerNames;
        }

        Set<String> seen = new HashSet<>();
        for (String entry : customSni.split("[\\s,;]+")) {
            String sni = normalizeHostname(entry);
            if (TextUtils.isEmpty(sni)) {
                continue;
            }
            if (seen.add(sni)) {
                sniServerNames.add(sni);
            }
        }

        return sniServerNames;
    }

    private static String normalizeCdnFrontingCustomSni(String customSni) {
        List<String> sniServerNames = parseCdnFrontingCustomSniList(customSni);
        if (sniServerNames.isEmpty()) {
            return "";
        }
        return sniServerNames.get(0);
    }

    private static boolean isValidIPv4Address(String ipAddress) {
        String[] parts = ipAddress.split("\\.", -1);
        if (parts.length != 4) {
            return false;
        }

        for (String part : parts) {
            if (part.isEmpty() || part.length() > 3) {
                return false;
            }
            for (int i = 0; i < part.length(); i++) {
                if (!Character.isDigit(part.charAt(i))) {
                    return false;
                }
            }
            try {
                int value = Integer.parseInt(part);
                if (value < 0 || value > 255) {
                    return false;
                }
            } catch (NumberFormatException e) {
                return false;
            }
        }

        return true;
    }

    private static boolean isValidIPv4Cidr(String cidr) {
        if (TextUtils.isEmpty(cidr)) {
            return false;
        }
        String[] parts = cidr.split("/", -1);
        if (parts.length != 2 || !isValidIPv4Address(parts[0])) {
            return false;
        }
        try {
            int prefix = Integer.parseInt(parts[1]);
            return prefix >= 0 && prefix <= 32;
        } catch (NumberFormatException e) {
            return false;
        }
    }

    private static boolean isValidHostname(String hostname) {
        if (TextUtils.isEmpty(hostname) || hostname.length() > 253 ||
                isValidIPv4Address(hostname)) {
            return false;
        }

        String normalizedHostname = hostname;
        if (normalizedHostname.endsWith(".")) {
            normalizedHostname = normalizedHostname.substring(0, normalizedHostname.length() - 1);
        }
        if (normalizedHostname.isEmpty()) {
            return false;
        }

        String[] labels = normalizedHostname.split("\\.", -1);
        for (String label : labels) {
            if (label.isEmpty() || label.length() > 63 ||
                    label.startsWith("-") || label.endsWith("-")) {
                return false;
            }
            for (int i = 0; i < label.length(); i++) {
                char character = label.charAt(i);
                if (!Character.isLetterOrDigit(character) && character != '-') {
                    return false;
                }
            }
        }

        return true;
    }

    private static String normalizeHostname(String hostname) {
        if (TextUtils.isEmpty(hostname)) {
            return "";
        }
        String normalizedHostname = hostname.trim().toLowerCase(Locale.US);
        if (normalizedHostname.endsWith(".")) {
            normalizedHostname = normalizedHostname.substring(0, normalizedHostname.length() - 1);
        }
        if (!isValidHostname(normalizedHostname)) {
            return "";
        }
        return normalizedHostname;
    }

    private static JSONArray makeStringArray(List<String> values) {
        JSONArray array = new JSONArray();
        for (String value : values) {
            array.put(value);
        }
        return array;
    }

    private static JSONObject makeCdnFrontingScanSpec(
            String customIpList,
            String customSni) throws JSONException {
        List<String> ipCandidates = parseCdnFrontingCustomIpCandidates(customIpList);
        if (ipCandidates.isEmpty()) {
            return null;
        }

        JSONObject spec = new JSONObject();
        spec.put("IPCandidates", makeStringArray(ipCandidates));

        List<String> sniServerNames = parseCdnFrontingCustomSniList(customSni);
        if (!sniServerNames.isEmpty()) {
            spec.put("SNIServerNames", makeStringArray(sniServerNames));
        }

        return spec;
    }

    private static JSONArray makeCdnFrontingDialOverrides(String customSni) throws JSONException {
        JSONArray overrides = new JSONArray();
        Set<String> edgeDialAddresses = new HashSet<>();
        String edgeSni = normalizeCdnFrontingCustomSni(customSni);

        JSONArray fastlyVerifyServerNames = jsonArray(
                "www.python.org",
                "pypi.org",
                "fastly.com",
                "www.fastly.com",
                "developer.fastly.com",
                "githubassets.com",
                "github.com",
                "github.io",
                "githubusercontent.com");
        JSONArray fastlyALPNProtocols = jsonArray("h2", "http/1.1");

        overrides.put(makeCdnFrontingOverride(
                "fastly-provider",
                jsonArray("(?i)fastly"),
                null,
                "pypi.org",
                "pypi.org",
                fastlyVerifyServerNames,
                fastlyALPNProtocols));
        overrides.put(makeCdnFrontingOverride(
                "fastly-address",
                null,
                jsonArray("(?i)(fastly|pypi|python|github)"),
                "pypi.org",
                "pypi.org",
                fastlyVerifyServerNames,
                fastlyALPNProtocols));

        putEdgeCdnFrontingOverride(
                overrides, edgeDialAddresses, "edge-a-1", "23.215.0.206", edgeSni);
        putEdgeCdnFrontingOverride(
                overrides, edgeDialAddresses, "edge-a-2", "23.215.0.203", edgeSni);
        putEdgeCdnFrontingOverride(
                overrides, edgeDialAddresses, "edge-b-1", "23.212.250.91", edgeSni);
        putEdgeCdnFrontingOverride(
                overrides, edgeDialAddresses, "edge-b-2", "23.212.250.78", edgeSni);
        putEdgeCdnFrontingOverride(
                overrides, edgeDialAddresses, "edge-c-1", "23.12.147.13", edgeSni);
        putEdgeCdnFrontingOverride(
                overrides, edgeDialAddresses, "edge-c-2", "23.12.147.29", edgeSni);
        putEdgeCdnFrontingOverride(
                overrides, edgeDialAddresses, "edge-d-1", "23.73.207.8", edgeSni);
        putEdgeCdnFrontingOverride(
                overrides, edgeDialAddresses, "edge-d-2", "23.73.207.15", edgeSni);
        putEdgeCdnFrontingOverride(
                overrides, edgeDialAddresses, "edge-original", "92.123.102.43", edgeSni);

        return overrides;
    }

    private static void putCdnFrontingConfig(
            JSONObject json,
            Config tunnelConfig) throws JSONException {
        json.put("FrontedMeekDialOverrides", makeCdnFrontingDialOverrides(
                tunnelConfig.cdnFrontingCustomSni));
        json.put("FrontedMeekDialOverridesProbability", 1.0);
        json.put("FrontedMeekCDNScanUseBuiltInSpec", true);

        JSONObject scanSpec = makeCdnFrontingScanSpec(
                tunnelConfig.cdnFrontingCustomIpList,
                tunnelConfig.cdnFrontingCustomSni);
        if (scanSpec != null) {
            json.put("FrontedMeekCDNScanSpec", scanSpec);
        }
    }

    private static JSONArray makeJsonArray(String[] values) {
        JSONArray array = new JSONArray();
        for (String value : values) {
            array.put(value);
        }
        return array;
    }

    public static String buildTunnelCoreConfig(
            Context context,
            Config tunnelConfig,
            boolean useUpstreamProxy,
            String tempTunnelName) {
        boolean temporaryTunnel = tempTunnelName != null && !tempTunnelName.isEmpty();

        JSONObject json = new JSONObject();

        try {

            json.put("ClientVersion", EmbeddedValues.CLIENT_VERSION);

            if (UpgradeChecker.upgradeCheckNeeded(context)) {

                json.put("UpgradeDownloadURLs", new JSONArray(EmbeddedValues.UPGRADE_URLS_JSON));

                json.put("UpgradeDownloadClientVersionHeader", "x-amz-meta-psiphon-client-version");

                json.put("EnableUpgradeDownload", true);
            }

            json.put("MigrateUpgradeDownloadFilename",
                    new UpgradeManager.OldDownloadedUpgradeFile(context).getFullPath());

            json.put("PropagationChannelId", EmbeddedValues.PROPAGATION_CHANNEL_ID);

            json.put("SponsorId", tunnelConfig.sponsorId);

            json.put("RemoteServerListURLs", new JSONArray(EmbeddedValues.REMOTE_SERVER_LIST_URLS_JSON));

            json.put("ObfuscatedServerListRootURLs", new JSONArray(EmbeddedValues.OBFUSCATED_SERVER_LIST_ROOT_URLS_JSON));

            json.put("RemoteServerListSignaturePublicKey", EmbeddedValues.REMOTE_SERVER_LIST_SIGNATURE_PUBLIC_KEY);

            json.put("ServerEntrySignaturePublicKey", EmbeddedValues.SERVER_ENTRY_SIGNATURE_PUBLIC_KEY);

            json.put("ExchangeObfuscationKey", EmbeddedValues.SERVER_ENTRY_EXCHANGE_OBFUSCATION_KEY);

            if (useUpstreamProxy) {
                if (UpstreamProxySettings.getUseHTTPProxy(context)) {
                    if (UpstreamProxySettings.getProxySettings(context) != null) {
                        json.put("UpstreamProxyUrl", UpstreamProxySettings.getUpstreamProxyUrl(context));
                    }
                }
            }

            json.put("EmitDiagnosticNotices", true);

            json.put("EmitDiagnosticNetworkParameters", true);

            json.put("FeedbackUploadURLs", new JSONArray(EmbeddedValues.FEEDBACK_DIAGNOSTIC_INFO_UPLOAD_URLS_JSON));
            json.put("FeedbackEncryptionPublicKey", EmbeddedValues.FEEDBACK_ENCRYPTION_PUBLIC_KEY);
            json.put("EnableFeedbackUpload", true);

            json.put("AdditionalParameters", EmbeddedValues.ADDITIONAL_PARAMETERS);

            // If this is a temporary tunnel (like for UpgradeChecker) we need to override some of
            // the implicit config values.
            if (temporaryTunnel) {
                File tempTunnelDir = new File(context.getFilesDir(), tempTunnelName);
                if (!tempTunnelDir.exists()
                        && !tempTunnelDir.mkdirs()) {
                    // Failed to create DB directory
                    return null;
                }

                // On Android, these directories must be set to the app private storage area.
                // The Psiphon library won't be able to use its current working directory
                // and the standard temporary directories do not exist.
                json.put("DataRootDirectory", tempTunnelDir.getAbsolutePath());

                json.put("MigrateDataStoreDirectory", tempTunnelDir.getAbsolutePath());

                File remoteServerListDownload = new File(tempTunnelDir, "remote_server_list");
                json.put("MigrateRemoteServerListDownloadFilename", remoteServerListDownload.getAbsolutePath());

                File oslDownloadDir = new File(tempTunnelDir, "osl");
                if (oslDownloadDir.exists()) {
                    json.put("MigrateObfuscatedServerListDownloadDirectory", oslDownloadDir.getAbsolutePath());
                }

                // This number is an arbitrary guess at what might be the "best" balance between
                // wake-lock-battery-burning and successful upgrade downloading.
                // Note that the fall-back untunneled upgrade download doesn't start for 30 secs,
                // so we should be waiting longer than that.
                json.put("EstablishTunnelTimeoutSeconds", 300);

                json.put("TunnelWholeDevice", 0);
                json.put("EgressRegion", "");
            } else {
                String egressRegion = tunnelConfig.egressRegion;
                MyLog.i("EgressRegion", "regionCode", egressRegion);
                json.put("EgressRegion", egressRegion);
            }

            // Server pins and avoids (salted codes only, see ServerHistoryStore). Not logged.
            if (tunnelConfig.serverPreferences && !temporaryTunnel) {
                try {
                    new ServerHistoryStore(context).addToTunnelConfig(json);
                } catch (Exception e) {
                    // The feature is optional; never block the tunnel config on it.
                }
            }

            if (tunnelConfig.disableTimeouts) {
                //disable timeouts
                MyLog.i("DisableTimeouts", "disableTimeouts", true);
                json.put("NetworkLatencyMultiplierLambda", 0.1);
            }

            // Protocol selection: auto, conduit, CDN fronting, direct, or a custom list
            String protocolSelection = tunnelConfig.protocolSelection;
            List<String> customProtocols = tunnelConfig.customTunnelProtocols;
            if (CustomTunnelProtocols.SELECTION_CUSTOM.equals(protocolSelection)
                    && (customProtocols == null || customProtocols.isEmpty())) {
                // Nothing valid to limit to; behave like Auto rather than failing to connect.
                MyLog.w("ProtocolSelection", "custom", "empty list, using auto");
                protocolSelection = "auto";
            }
            boolean isCustom = CustomTunnelProtocols.SELECTION_CUSTOM.equals(protocolSelection);
            MyLog.i("ProtocolSelection", "mode", protocolSelection);
            if (isCustom) {
                MyLog.i("ProtocolSelection", "custom", customProtocols.toString());
            }

            boolean enableCdnFronting =
                    "auto".equals(protocolSelection) ||
                    "direct".equals(protocolSelection) ||
                    "cdn_fronting".equals(protocolSelection) ||
                    (isCustom && CustomTunnelProtocols.anyCdnFronting(customProtocols));
            if (enableCdnFronting) {
                putCdnFrontingConfig(json, tunnelConfig);
            }

            boolean useConduitConfig = "conduit".equals(protocolSelection) ||
                    (isCustom && CustomTunnelProtocols.anyInproxy(customProtocols));
            if (useConduitConfig) {
                if (isCustom) {
                    // Custom list with in-proxy protocols: limit to exactly the chosen
                    // protocols, but keep tactics and the conduit settings below, which
                    // in-proxy needs.
                    json.put("LimitTunnelProtocols", makeJsonArray(
                            customProtocols.toArray(new String[0])));
                } else {
                    // Conduit: only use inproxy protocols
                    json.put("LimitTunnelProtocols", makeJsonArray(CONDUIT_TUNNEL_PROTOCOLS));
                }
                
                // Determine whether to use personal compartment ID based on conduit mode
                String conduitMode = tunnelConfig.conduitMode;
                boolean useCompartmentId = false;
                if (isCustom && !CustomTunnelProtocols.allInproxy(customProtocols)) {
                    // A personal compartment ID makes tunnel-core drop every non-in-proxy
                    // protocol, which would silently ignore most of a mixed custom list.
                    // Use public conduits so all chosen protocols stay usable.
                    useCompartmentId = false;
                    MyLog.i(R.string.conduit_mode_status, MyLog.Sensitivity.NOT_SENSITIVE,
                            context.getString(R.string.conduit_mode_public));
                } else if ("shirokhorshid".equals(conduitMode)) {
                    // Only shirokhorshid conduits, always use compartment ID
                    useCompartmentId = true;
                    MyLog.i(R.string.conduit_mode_status, MyLog.Sensitivity.NOT_SENSITIVE,
                            context.getString(R.string.conduit_mode_shirokhorshid));
                } else if ("public".equals(conduitMode)) {
                    // Public conduits only, never use compartment ID
                    useCompartmentId = false;
                    MyLog.i(R.string.conduit_mode_status, MyLog.Sensitivity.NOT_SENSITIVE,
                            context.getString(R.string.conduit_mode_public));
                } else {
                    // Auto mode: use compartment ID unless we've fallen back
                    if (tunnelConfig.conduitFallbackToPublic) {
                        useCompartmentId = false;
                        MyLog.i(R.string.conduit_mode_status, MyLog.Sensitivity.NOT_SENSITIVE,
                                context.getString(R.string.conduit_mode_auto) + " → " + context.getString(R.string.conduit_mode_public));
                    } else {
                        useCompartmentId = true;
                        MyLog.i(R.string.conduit_mode_status, MyLog.Sensitivity.NOT_SENSITIVE,
                                context.getString(R.string.conduit_mode_auto));
                    }
                }
                
                if (useCompartmentId) {
                    // Personal compartment ID for private conduit pairing (from build config)
                    String compartmentId = EmbeddedValues.CONDUIT_COMPARTMENT_ID;
                    if (compartmentId != null && !compartmentId.isEmpty()) {
                        json.put("InproxyClientPersonalCompartmentID", compartmentId);
                    } else {
                        MyLog.w("ConduitMode", "compartmentId", "empty — PSIPHON_CONDUIT_COMPARTMENT_ID not set at build time");
                    }
                }
                
                // Load GeoIP database for proxy country display and rejection
                String geoIPPath = copyGeoIPDatabaseFromAssets(context);
                if (geoIPPath != null) {
                    json.put("GeoIPDatabasePath", geoIPPath);
                    
                    // Reject proxies from censored countries if enabled
                    if (tunnelConfig.rejectCensoredCountryProxies) {
                        JSONArray rejectCountryCodes = new JSONArray();
                        for (String countryCode : CENSORED_COUNTRY_CODES) {
                            rejectCountryCodes.put(countryCode);
                        }
                        json.put("InproxyRejectProxyCountryCodes", rejectCountryCodes);
                        MyLog.i("ConduitConfig", "rejectCountries", java.util.Arrays.toString(CENSORED_COUNTRY_CODES));
                    } else {
                        MyLog.i("ConduitConfig", "rejectCountries", "disabled");
                    }
                }
            } else if ("cdn_fronting".equals(protocolSelection)) {
                json.put("LimitTunnelProtocols", makeJsonArray(CDN_FRONTING_TUNNEL_PROTOCOLS));
                json.put("DisableTactics", true);
            } else if ("direct".equals(protocolSelection)) {
                // Direct: use non-inproxy direct protocols plus fronting fallbacks.
                json.put("LimitTunnelProtocols", makeJsonArray(DIRECT_TUNNEL_PROTOCOLS));
                json.put("DisableTactics", true);
            } else if (isCustom) {
                // Custom list without in-proxy protocols: limit to exactly the chosen
                // protocols, and disable tactics like Direct so they can't override it.
                json.put("LimitTunnelProtocols", makeJsonArray(
                        customProtocols.toArray(new String[0])));
                json.put("DisableTactics", true);
            }
            // For "auto" mode, don't set LimitTunnelProtocols - let Psiphon choose

            // Beast mode: aggressive establishment, try all protocols on all servers
            if (tunnelConfig.beastMode) {
                json.put("AggressiveEstablishment", true);
                // The user's worker count. MaxSize also lets values below tunnel-core's
                // aggressive-mode floor of 30 take effect.
                json.put("ConnectionWorkerPoolSize", tunnelConfig.beastModeWorkers);
                json.put("ConnectionWorkerPoolMaxSize", tunnelConfig.beastModeWorkers);
                MyLog.i("BeastMode", "workers", tunnelConfig.beastModeWorkers);
            }

            json.put("EmitServerAlerts", true);

            JSONArray clientFeaturesJsonArray = new JSONArray();

            AppPreferences mp = new AppPreferences(context);
            int deviceLocationPrecision = mp.getInt(context.getString(R.string.deviceLocationPrecisionParameter), 0);
            if (deviceLocationPrecision > 0) {
                if (ContextCompat.checkSelfPermission(context,
                        Manifest.permission.ACCESS_COARSE_LOCATION) == PermissionChecker.PERMISSION_GRANTED) {
                    clientFeaturesJsonArray.put("coarse-location");
                }
            }
            if (Utils.getUnsafeTrafficAlertsOptInState(context)) {
                clientFeaturesJsonArray.put("unsafe-traffic-alerts");
            }
            if (clientFeaturesJsonArray.length() > 0) {
                json.put("ClientFeatures", clientFeaturesJsonArray);
            }

            json.put("DNSResolverAlternateServers", new JSONArray("[\"1.1.1.1\", \"1.0.0.1\", \"8.8.8.8\", \"8.8.4.4\"]"));

            if (!TextUtils.isEmpty(tunnelConfig.deviceLocation)) {
                json.put("DeviceLocation", tunnelConfig.deviceLocation);
            }

            json.put("EmitBytesTransferred", true);

            // When LAN sharing is enabled, bind proxy listeners to all interfaces
            if (tunnelConfig.shareProxyOnNetwork) {
                json.put("ListenInterface", "any");
                if (tunnelConfig.shareProxyOnNetworkSocksPort > 0) {
                    json.put("LocalSocksProxyPort", tunnelConfig.shareProxyOnNetworkSocksPort);
                }
                if (tunnelConfig.shareProxyOnNetworkHttpPort > 0) {
                    json.put("LocalHttpProxyPort", tunnelConfig.shareProxyOnNetworkHttpPort);
                }
                if (!TextUtils.isEmpty(tunnelConfig.shareProxyOnNetworkUsername) &&
                        !TextUtils.isEmpty(tunnelConfig.shareProxyOnNetworkPassword)) {
                    json.put("LocalProxyUsername", tunnelConfig.shareProxyOnNetworkUsername);
                    json.put("LocalProxyPassword", tunnelConfig.shareProxyOnNetworkPassword);
                }
            }

            return json.toString();
        } catch (JSONException e) {
            return null;
        }
    }

    private static int parseOptionalProxyPort(String value) {
        if (TextUtils.isEmpty(value)) {
            return 0;
        }
        try {
            int port = Integer.parseInt(value.trim());
            return UpstreamProxySettings.isValidProxyPort(port) ? port : 0;
        } catch (NumberFormatException e) {
            return 0;
        }
    }

    private static String normalizeProxyUsername(String value) {
        return value == null ? "" : value.trim();
    }

    private static String normalizeProxyPassword(String value) {
        return value == null ? "" : value;
    }

    // This observable emits a pair consisting of the latest NetworkConnectionState state and a
    // Boolean representing whether we are routing the traffic via tunnel.
    // Emits a new pair every time when either of the sources emits a new value.
    private Observable<Pair<TunnelState.ConnectionData.NetworkConnectionState, Boolean>> connectionObservable() {
        return Observable.combineLatest(m_networkConnectionStatePublishRelay,
                        m_isRoutingThroughTunnelPublishRelay,
                        ((BiFunction<TunnelState.ConnectionData.NetworkConnectionState, Boolean,
                                Pair<TunnelState.ConnectionData.NetworkConnectionState, Boolean>>) Pair::new))
                .subscribeOn(Schedulers.io())
                .observeOn(AndroidSchedulers.mainThread())
                .distinctUntilChanged();
    }

    /**
     * Configure tunnel with appropriate client platform affixes (i.e., the main Psiphon app
     * tunnel and the UpgradeChecker temp tunnel).
     *
     * @param tunnel
     * @param clientPlatformPrefix null if not applicable (i.e., for main Psiphon app); should be provided
     *                             for temp tunnels. Will be prepended to standard client platform value.
     */
    static public void setPlatformAffixes(PsiphonTunnel tunnel, String clientPlatformPrefix) {
        String prefix = "";
        if (clientPlatformPrefix != null && !clientPlatformPrefix.isEmpty()) {
            prefix = clientPlatformPrefix;
        }

        String suffix = Utils.getClientPlatformSuffix();

        tunnel.setClientPlatformAffixes(prefix, suffix);
    }

    @Override
    public String getPsiphonConfig() {
        setPlatformAffixes(m_tunnel, null);
        // Sync instance fallback state into config for the static buildTunnelCoreConfig
        m_tunnelConfig.conduitFallbackToPublic = m_conduitFallbackToPublic;
        m_tunnelConfig.serverPreferences = true;
        String config = buildTunnelCoreConfig(getContext(), m_tunnelConfig, true, null);
        return config == null ? "" : config;
    }

    private static final String NOTICE_CONNECTED_SERVER_HASH = "ConnectedServerHash: ";
    private static final String NOTICE_SERVER_PREFERENCE_STATUS = "ServerPreferenceStatus: ";

    @Override
    public void onDiagnosticMessage(final String message) {
        // Get timestamp ASAP for improved accuracy.
        final Date now = new Date();
        m_Handler.post(new Runnable() {
            @Override
            public void run() {
                // Server pins/avoids: record the salted code of the connected server and the
                // availability of requested codes. Never logged.
                if (message.startsWith(NOTICE_CONNECTED_SERVER_HASH)) {
                    new ServerHistoryStore(getContext()).onConnectedServerHash(
                            message.substring(NOTICE_CONNECTED_SERVER_HASH.length()));
                    return;
                }
                if (message.startsWith(NOTICE_SERVER_PREFERENCE_STATUS)) {
                    new ServerHistoryStore(getContext()).onServerPreferenceStatus(
                            message.substring(NOTICE_SERVER_PREFERENCE_STATUS.length()));
                    return;
                }

                // Check for Conduit proxy messages and display in UI
                
                // Pattern for "trying Conduit relay (country: XX)"
                if (message.contains("trying Conduit relay (country:")) {
                    java.util.regex.Pattern pattern = java.util.regex.Pattern.compile("\\(country: ([A-Z]{2})\\)");
                    java.util.regex.Matcher matcher = pattern.matcher(message);
                    if (matcher.find()) {
                        String countryCode = matcher.group(1);
                        MyLog.i(R.string.conduit_proxy_trying, MyLog.Sensitivity.NOT_SENSITIVE, countryCode);
                    }
                }
                // Pattern for "tunnel connected via Conduit relay (protocol: XXX, country: XX)"
                else if (message.contains("tunnel connected via Conduit relay (protocol:") && message.contains("country:")) {
                    java.util.regex.Pattern pattern = java.util.regex.Pattern.compile("\\(protocol: ([^,]+), country: ([A-Z]{2})\\)");
                    java.util.regex.Matcher matcher = pattern.matcher(message);
                    if (matcher.find()) {
                        String protocol = matcher.group(1);
                        String countryCode = matcher.group(2);
                        MyLog.i(R.string.conduit_proxy_connected, MyLog.Sensitivity.NOT_SENSITIVE, protocol, countryCode);
                    }
                }
                // Pattern for "tunnel connected via Conduit relay (protocol: XXX)" - no country (replay)
                else if (message.contains("tunnel connected via Conduit relay (protocol:")) {
                    java.util.regex.Pattern pattern = java.util.regex.Pattern.compile("\\(protocol: ([^)]+)\\)");
                    java.util.regex.Matcher matcher = pattern.matcher(message);
                    if (matcher.find()) {
                        String protocol = matcher.group(1);
                        MyLog.i(R.string.conduit_proxy_connected_no_country, MyLog.Sensitivity.NOT_SENSITIVE, protocol);
                    }
                }
                // Pattern for "tunnel connected (protocol: XXX)" - non-Conduit
                else if (message.contains("tunnel connected (protocol:")) {
                    java.util.regex.Pattern pattern = java.util.regex.Pattern.compile("\\(protocol: ([^)]+)\\)");
                    java.util.regex.Matcher matcher = pattern.matcher(message);
                    if (matcher.find()) {
                        String protocol = matcher.group(1);
                        MyLog.i(R.string.tunnel_connected_protocol, MyLog.Sensitivity.NOT_SENSITIVE, protocol);
                    }
                }

                // Beast mode notices
                if (message.contains("beast mode active (workers:")) {
                    java.util.regex.Pattern pattern = java.util.regex.Pattern.compile("\\(workers: (\\d+)\\)");
                    java.util.regex.Matcher matcher = pattern.matcher(message);
                    if (matcher.find()) {
                        String workers = matcher.group(1);
                        MyLog.i(R.string.beast_mode_active, MyLog.Sensitivity.NOT_SENSITIVE, workers);
                    }
                }
                else if (message.contains("beast mode connected (attempts:")) {
                    java.util.regex.Pattern pattern = java.util.regex.Pattern.compile("\\(attempts: (\\d+), servers: (\\d+)\\)");
                    java.util.regex.Matcher matcher = pattern.matcher(message);
                    if (matcher.find()) {
                        String attempts = matcher.group(1);
                        String servers = matcher.group(2);
                        MyLog.i(R.string.beast_mode_connected, MyLog.Sensitivity.NOT_SENSITIVE, attempts, servers);
                    }
                }

                // CDN fronting scan notices
                if (message.contains("cdn fronting scan active (mode:")) {
                    java.util.regex.Pattern pattern = java.util.regex.Pattern.compile(
                            "\\(mode: ([^,]+), workers: (\\d+)(?:, candidates: \\d+, sni: \\d+)?\\)");
                    java.util.regex.Matcher matcher = pattern.matcher(message);
                    if (matcher.find()) {
                        MyLog.i(R.string.cdn_fronting_scan_active, MyLog.Sensitivity.NOT_SENSITIVE,
                                matcher.group(1), matcher.group(2));
                        return;
                    }
                }
                else if (message.contains("cdn fronting scan progress (attempts:") ||
                        message.contains("cdn fronting scan progress (tried:")) {
                    java.util.regex.Pattern pattern = java.util.regex.Pattern.compile(
                            "\\((?:attempts|tried): (\\d+)(?:, candidates: \\d+)?, working: (\\d+)\\)");
                    java.util.regex.Matcher matcher = pattern.matcher(message);
                    if (matcher.find()) {
                        MyLog.i(R.string.cdn_fronting_scan_progress, MyLog.Sensitivity.NOT_SENSITIVE,
                                matcher.group(1), matcher.group(2));
                        return;
                    }
                }
                else if (message.contains("cdn fronting scan exhausted (attempts:")) {
                    java.util.regex.Pattern pattern = java.util.regex.Pattern.compile(
                            "\\(attempts: (\\d+)(?:, candidates: \\d+)?, working: (\\d+)\\)");
                    java.util.regex.Matcher matcher = pattern.matcher(message);
                    if (matcher.find()) {
                        MyLog.i(R.string.cdn_fronting_scan_exhausted, MyLog.Sensitivity.NOT_SENSITIVE,
                                matcher.group(1), matcher.group(2));
                        return;
                    }
                }
                else if (message.contains("cdn fronting scan found")) {
                    java.util.regex.Pattern pattern = java.util.regex.Pattern.compile(
                            "\\(ip: ([^,]+), sni: ([^)]+)\\)");
                    java.util.regex.Matcher matcher = pattern.matcher(message);
                    if (matcher.find()) {
                        String ipAddress = unescapeRedactionSafeIPAddress(matcher.group(1));
                        String sniServerName = matcher.group(2);
                        if ("none".equals(sniServerName)) {
                            sniServerName = getContext().getString(R.string.cdn_fronting_scan_no_sni);
                        }
                        MyLog.i(R.string.cdn_fronting_scan_found_with_route, MyLog.Sensitivity.SENSITIVE_FORMAT_ARGS,
                                ipAddress, sniServerName);
                        return;
                    }
                    MyLog.i(R.string.cdn_fronting_scan_found, MyLog.Sensitivity.NOT_SENSITIVE);
                    return;
                }

                // Inproxy connection diagnostic messages
                // These show the phase-by-phase progress of each relay attempt.
                // Note: PsiphonTunnel.java dispatches diagnostic notices via two
                // code paths (PsiphonProviderNoticeHandler and handleNotice),
                // causing duplicate onDiagnosticMessage calls. We deduplicate
                // by tracking the last displayed message.
                if (message.contains("inproxy-dial:")) {
                    String diagMsg = parseInproxyDiagnostic(message);
                    if (diagMsg != null) {
                        // Deduplicate: suppress if identical to last message
                        if (!diagMsg.equals(m_lastInproxyDiagMsg)) {
                            m_lastInproxyDiagMsg = diagMsg;
                            MyLog.i(R.string.conduit_diag, MyLog.Sensitivity.NOT_SENSITIVE, diagMsg);
                        }
                    }
                    // Don't log the raw diagnostic JSON for inproxy-dial
                    return;
                }
                
                MyLog.i(now, message);
            }
        });
    }

    private static String unescapeRedactionSafeIPAddress(String escapedAddress) {
        return escapedAddress.replaceAll("\\\\+([.:])", "$1");
    }

    /**
     * Format a Go duration string (e.g. "98.381771ms", "1.702052239s",
     * "3m2.5s") into a human-friendly rounded form ("98ms", "1.7s", "3m2s").
     */
    private static String formatDuration(String goDuration) {
        if (goDuration == null) return null;
        try {
            // Handle seconds: "1.702052239s" -> "1.7s"
            if (goDuration.endsWith("s") && !goDuration.endsWith("ms")) {
                // Could be "3m2.5s" — find the last non-digit-dot prefix
                int sIdx = goDuration.lastIndexOf('s');
                // Find where the seconds number starts (after 'm' if present)
                int mIdx = goDuration.indexOf('m');
                String secPart;
                String prefix = "";
                if (mIdx >= 0 && mIdx < sIdx) {
                    prefix = goDuration.substring(0, mIdx + 1);
                    secPart = goDuration.substring(mIdx + 1, sIdx);
                } else {
                    secPart = goDuration.substring(0, sIdx);
                }
                double secs = Double.parseDouble(secPart);
                if (secs < 10) {
                    return prefix + String.format("%.1fs", secs);
                } else {
                    return prefix + String.format("%.0fs", secs);
                }
            }
            // Handle milliseconds: "98.381771ms" -> "98ms"
            if (goDuration.endsWith("ms")) {
                String numPart = goDuration.substring(0, goDuration.length() - 2);
                double ms = Double.parseDouble(numPart);
                return String.format("%.0fms", ms);
            }
            // Handle microseconds: "532.1µs" -> "<1ms"
            if (goDuration.contains("µs") || goDuration.contains("us")) {
                return "<1ms";
            }
        } catch (NumberFormatException e) {
            // Fall through to return original
        }
        return goDuration;
    }

    /**
     * Parse inproxy diagnostic messages from tunnel-core and return a
     * human-readable string for display in the logs tab.
     *
     * Messages arrive from PsiphonTunnel.java formatted as:
     *   "Info: {"message":"inproxy-dial: ICE gathering OK","duration":"320ms","trace":"..."}"
     *
     * i.e. noticeType + ": " + data.toString()
     *
     * We strip the noticeType prefix, parse the JSON data object, extract the
     * phase from "message", and append key diagnostic fields.
     */
    private static String parseInproxyDiagnostic(String diagnosticMessage) {
        try {
            // The message format is "NoticeType: {json data object}"
            // Strip the prefix to get the JSON data object
            String jsonStr = diagnosticMessage;
            int colonSpace = diagnosticMessage.indexOf(": {");
            if (colonSpace >= 0) {
                jsonStr = diagnosticMessage.substring(colonSpace + 2);
            }

            org.json.JSONObject data = new org.json.JSONObject(jsonStr);

            String msg = data.optString("message", "");
            if (!msg.startsWith("inproxy-dial:")) return null;

            // Extract the phase description after "inproxy-dial: "
            String phase = msg.substring("inproxy-dial: ".length());

            StringBuilder sb = new StringBuilder(phase);

            // Append diagnostic fields if present
            String duration = formatDuration(data.optString("duration", null));
            if (duration != null) {
                sb.append(" (").append(duration).append(")");
            }

            String timeout = formatDuration(data.optString("timeout", null));
            if (timeout != null) {
                sb.append(" [timeout=").append(timeout).append("]");
            }

            String natType = data.optString("natType", null);
            if (natType != null) {
                sb.append(" [NAT=").append(natType).append("]");
            }

            String attempt = data.optString("attempt", null);
            if (attempt != null) {
                sb.insert(0, "#" + attempt + " ");
            }

            String error = data.optString("error", null);
            if (error != null) {
                // Truncate long error messages for readability
                if (error.length() > 120) {
                    error = error.substring(0, 120) + "...";
                }
                sb.append(" | ").append(error);
            }

            return sb.toString();
        } catch (org.json.JSONException e) {
            // Fallback: extract just the phase text after "inproxy-dial: "
            // and before any JSON artifacts (comma or closing brace)
            if (diagnosticMessage.contains("inproxy-dial:")) {
                int idx = diagnosticMessage.indexOf("inproxy-dial: ");
                if (idx >= 0) {
                    String remainder = diagnosticMessage.substring(idx + "inproxy-dial: ".length());
                    // Stop at first JSON artifact
                    int end = remainder.indexOf("\",");
                    if (end < 0) end = remainder.indexOf("\"}");
                    if (end > 0) {
                        return remainder.substring(0, end);
                    }
                    return remainder;
                }
            }
            return null;
        }
    }

    @Override
    public void onAvailableEgressRegions(final List<String> regions) {
        m_Handler.post(new Runnable() {
            @Override
            public void run() {
                // regions are already sorted alphabetically by tunnel core
                AppPreferences mp = new AppPreferences(getContext());
                mp.put(RegionListPreference.KNOWN_REGIONS_PREFERENCE, TextUtils.join(",", regions));

                if (!isSelectedEgressRegionAvailable(regions)) {
                    // command service stop
                    signalStopService();

                    // Set region preference to PsiphonConstants.REGION_CODE_ANY
                    mp.put(m_parentService.getString(R.string.egressRegionPreference), PsiphonConstants.REGION_CODE_ANY);

                    // Send REGION_NOT_AVAILABLE intent,
                    // Activity intent handler will show "Region not available" toast and populate
                    // the region selector with new available regions
                    PendingIntent regionNotAvailablePendingIntent = getPendingIntent(m_parentService, INTENT_ACTION_SELECTED_REGION_NOT_AVAILABLE);

                    // If Android < 10 or there is a live activity client then send the intent right away,
                    // otherwise show a notification.
                    if (Build.VERSION.SDK_INT < 29 || pingForActivity()) {
                        try {
                            regionNotAvailablePendingIntent.send();
                        } catch (PendingIntent.CanceledException e) {
                            MyLog.w("regionNotAvailablePendingIntent send failed: " + e);
                        }
                    } else {
                        if (mNotificationManager == null) {
                            return;
                        }

                        NotificationCompat.Builder notificationBuilder = new NotificationCompat.Builder(getContext(), NOTIFICATION_CHANNEL_ID);
                        notificationBuilder
                                .setSmallIcon(R.drawable.ic_psiphon_alert_notification)
                                .setGroup(getContext().getString(R.string.alert_notification_group))
                                .setContentTitle(getContext().getString(R.string.notification_title_region_not_available))
                                .setContentText(getContext().getString(R.string.notification_text_region_not_available))
                                .setStyle(new NotificationCompat.BigTextStyle()
                                        .bigText(getContext().getString(R.string.notification_text_region_not_available)))
                                .setPriority(NotificationCompat.PRIORITY_DEFAULT)
                                .setAutoCancel(true)
                                .setContentIntent(regionNotAvailablePendingIntent);
                        applyStealthToAlert(notificationBuilder);
                        mNotificationManager.notify(R.id.notification_id_region_not_available, notificationBuilder.build());
                    }
                }
                // UPDATE:
                // The region list preference view is created with the stored known regions list every time
                // before presenting, there is no need to notify the activity of the data change anymore.
            }
        });
    }

    @Override
    public void onSocksProxyPortInUse(final int port) {
        m_Handler.post(new Runnable() {
            @Override
            public void run() {
                MyLog.e(R.string.socks_port_in_use, MyLog.Sensitivity.NOT_SENSITIVE, port);
                signalStopService();
            }
        });
    }

    @Override
    public void onHttpProxyPortInUse(final int port) {
        m_Handler.post(new Runnable() {
            @Override
            public void run() {
                MyLog.e(R.string.http_proxy_port_in_use, MyLog.Sensitivity.NOT_SENSITIVE, port);
                signalStopService();
            }
        });
    }

    @Override
    public void onListeningSocksProxyPort(final int port) {
        m_Handler.post(new Runnable() {
            @Override
            public void run() {
                MyLog.i(R.string.socks_running, MyLog.Sensitivity.NOT_SENSITIVE, port);
                m_tunnelState.listeningLocalSocksProxyPort = port;
            }
        });
    }

    @Override
    public void onListeningHttpProxyPort(final int port) {
        m_Handler.post(new Runnable() {
            @Override
            public void run() {
                MyLog.i(R.string.http_proxy_running, MyLog.Sensitivity.NOT_SENSITIVE, port);
                m_tunnelState.listeningLocalHttpProxyPort = port;

                final AppPreferences multiProcessPreferences = new AppPreferences(getContext());
                multiProcessPreferences.put(
                        m_parentService.getString(R.string.current_local_http_proxy_port),
                        port);
            }
        });
    }

    @Override
    public void onUpstreamProxyError(final String message) {
        m_Handler.post(new Runnable() {
            @Override
            public void run() {
                // Display the error message only once, and continue trying to connect in
                // case the issue is temporary.
                if (m_lastUpstreamProxyErrorMessage == null || !m_lastUpstreamProxyErrorMessage.equals(message)) {
                    MyLog.w(R.string.upstream_proxy_error, MyLog.Sensitivity.SENSITIVE_FORMAT_ARGS, message);
                    m_lastUpstreamProxyErrorMessage = message;

                    PendingIntent upstreamProxyErrorPendingIntent = getPendingIntent(m_parentService, INTENT_ACTION_UPSTREAM_PROXY_ERROR);

                    // If Android < 10 or there is a live activity client then send the intent right away,
                    // otherwise show a notification.
                    if (Build.VERSION.SDK_INT < 29 || pingForActivity()) {
                        try {
                            upstreamProxyErrorPendingIntent.send();
                        } catch (PendingIntent.CanceledException e) {
                            MyLog.w("upstreamProxyErrorPendingIntent send failed: " + e);
                        }
                    } else {
                        if (mNotificationManager == null) {
                            return;
                        }

                        NotificationCompat.Builder notificationBuilder = new NotificationCompat.Builder(getContext(), NOTIFICATION_CHANNEL_ID);
                        notificationBuilder
                                .setSmallIcon(R.drawable.ic_psiphon_alert_notification)
                                .setGroup(getContext().getString(R.string.alert_notification_group))
                                .setContentTitle(getContext().getString(R.string.notification_title_upstream_proxy_error))
                                .setContentText(getContext().getString(R.string.notification_text_upstream_proxy_error))
                                .setStyle(new NotificationCompat.BigTextStyle()
                                        .bigText(getContext().getString(R.string.notification_text_upstream_proxy_error)))
                                .setPriority(NotificationCompat.PRIORITY_DEFAULT)
                                .setAutoCancel(true)
                                .setContentIntent(upstreamProxyErrorPendingIntent);
                        applyStealthToAlert(notificationBuilder);
                        mNotificationManager.notify(R.id.notification_id_upstream_proxy_error, notificationBuilder.build());
                    }
                }
            }
        });
    }

    @Override
    public void onConnecting() {
        m_Handler.post(new Runnable() {
            @Override
            public void run() {
                m_networkConnectionStatePublishRelay.accept(TunnelState.ConnectionData.NetworkConnectionState.CONNECTING);
                new ServerHistoryStore(getContext()).clearCurrent();
                DataTransferStats.getDataTransferStatsForService().stop();
                m_tunnelState.homePages.clear();

                // Do not log "Connecting" if tunnel is stopping
                if (!m_isStopping.get()) {
                    MyLog.i(R.string.tunnel_connecting, MyLog.Sensitivity.NOT_SENSITIVE);
                }
            }
        });
    }

    @Override
    public void onConnected() {
        m_Handler.post(new Runnable() {
            @Override
            public void run() {
                // Cancel any showing upstream proxy error notifications in case the issue was
                // temporary and connection still succeeded.
                if (mNotificationManager != null) {
                    mNotificationManager.cancel(R.id.notification_id_upstream_proxy_error);
                }

                // Cancel conduit fallback timer - we connected successfully
                cancelConduitFallbackTimer();

                DataTransferStats.getDataTransferStatsForService().startConnected();

                MyLog.i(R.string.tunnel_connected, MyLog.Sensitivity.NOT_SENSITIVE);

                m_networkConnectionStatePublishRelay.accept(TunnelState.ConnectionData.NetworkConnectionState.CONNECTED);
            }
        });
    }

    /**
     * Start the conduit fallback timer if conditions are met:
     * - Protocol is "conduit"
     * - Conduit mode is "auto"
     * - We haven't already fallen back to public
     */
    private void startConduitFallbackTimerIfNeeded() {
        if (m_tunnelConfig == null) return;
        boolean conduitInUse = "conduit".equals(m_tunnelConfig.protocolSelection) ||
                (CustomTunnelProtocols.SELECTION_CUSTOM.equals(m_tunnelConfig.protocolSelection)
                        && CustomTunnelProtocols.allInproxy(m_tunnelConfig.customTunnelProtocols));
        if (!conduitInUse) return;
        if (!"auto".equals(m_tunnelConfig.conduitMode)) return;
        if (m_conduitFallbackToPublic) return;
        // Only start the timer once — don't restart on repeated onConnecting() calls
        if (m_conduitFallbackRunnable != null) return;

        int timeoutMs = m_tunnelConfig.conduitTimeoutSeconds * 1000;
        String timeoutLabel = getConduitTimeoutLabel(m_tunnelConfig.conduitTimeoutSeconds);

        m_conduitFallbackRunnable = new Runnable() {
            @Override
            public void run() {
                if (m_isStopping.get()) return;
                if (m_tunnelState.isConnected()) return;

                // Timeout reached without connection — fall back to public conduits
                m_conduitFallbackToPublic = true;
                MyLog.i(R.string.conduit_fallback_timeout, MyLog.Sensitivity.NOT_SENSITIVE, timeoutLabel);
                MyLog.i(R.string.conduit_fallback_trying_public, MyLog.Sensitivity.NOT_SENSITIVE);

                // Restart tunnel — getConfig will now omit the compartment ID
                try {
                    m_tunnel.restartPsiphon();
                } catch (PsiphonTunnel.Exception e) {
                    MyLog.e(R.string.start_tunnel_failed, MyLog.Sensitivity.NOT_SENSITIVE, e.getMessage());
                }
            }
        };

        m_Handler.postDelayed(m_conduitFallbackRunnable, timeoutMs);
    }

    /**
     * Cancel any pending conduit fallback timer.
     */
    private void cancelConduitFallbackTimer() {
        if (m_conduitFallbackRunnable != null) {
            m_Handler.removeCallbacks(m_conduitFallbackRunnable);
            m_conduitFallbackRunnable = null;
        }
    }

    /**
     * Get a human-readable label for timeout seconds.
     */
    private String getConduitTimeoutLabel(int seconds) {
        if (seconds <= 120) return getContext().getString(R.string.conduit_timeout_2min);
        if (seconds <= 180) return getContext().getString(R.string.conduit_timeout_3min);
        if (seconds <= 300) return getContext().getString(R.string.conduit_timeout_5min);
        return getContext().getString(R.string.conduit_timeout_10min);
    }

    private String getClientVersion() {
        // Prefer compile-time constant for robustness.
        String vn = BuildConfig.VERSION_NAME;
        if (vn != null && !vn.isEmpty()) return vn;

        try {
            PackageManager pm = m_parentService.getPackageManager();
            String pkg = m_parentService.getPackageName();
            PackageInfo pi;
            if (Build.VERSION.SDK_INT >= 33) {
                pi = pm.getPackageInfo(pkg, PackageManager.PackageInfoFlags.of(0));
            } else {
                pi = pm.getPackageInfo(pkg, 0);
            }
            return pi.versionName != null ? pi.versionName : EmbeddedValues.CLIENT_VERSION;
        } catch (Exception e) {
            return EmbeddedValues.CLIENT_VERSION;
        }
    }

    private String addClientVersionToUrl(String url) {
        try {
            Uri uri = Uri.parse(url);
            return uri.buildUpon()
                    .appendQueryParameter("client_version", getClientVersion())
                    .toString();
        } catch (Exception e) {
            MyLog.w("Failed to add client_version to URL: " + e.getMessage());
            return url;
        }
    }

    @Override
    public void onHomepage(final String url) {
        m_Handler.post(new Runnable() {
            @Override
            public void run() {
                String modifiedUrl = addClientVersionToUrl(url);
                for (String homePage : m_tunnelState.homePages) {
                    if (homePage.equals(modifiedUrl)) {
                        return;
                    }
                }
                m_tunnelState.homePages.add(modifiedUrl);
            }
        });
    }

    @Override
    public void onClientRegion(final String region) {
        m_Handler.post(new Runnable() {
            @Override
            public void run() {
                m_tunnelState.clientRegion = region;
            }
        });
    }

    @Override
    public void onClientUpgradeDownloaded(String filename) {
        m_Handler.post(new Runnable() {
            @Override
            public void run() {
                UpgradeManager.UpgradeInstaller.notifyUpgrade(getContext(), filename);
            }
        });
    }

    @Override
    public void onUntunneledAddress(final String address) {
        m_Handler.post(new Runnable() {
            @Override
            public void run() {
                MyLog.i(R.string.untunneled_address, MyLog.Sensitivity.SENSITIVE_FORMAT_ARGS, address);
            }
        });
    }

    @Override
    public void onBytesTransferred(final long sent, final long received) {
        m_Handler.post(new Runnable() {
            @Override
            public void run() {
                DataTransferStats.DataTransferStatsForService stats = DataTransferStats.getDataTransferStatsForService();
                stats.addBytesSent(sent);
                stats.addBytesReceived(received);
            }
        });
    }

    @Override
    public void onStartedWaitingForNetworkConnectivity() {
        m_Handler.post(new Runnable() {
            @Override
            public void run() {
                m_networkConnectionStatePublishRelay.accept(TunnelState.ConnectionData.NetworkConnectionState.WAITING_FOR_NETWORK);
                MyLog.i(R.string.waiting_for_network_connectivity, MyLog.Sensitivity.NOT_SENSITIVE);
            }
        });
    }

    @Override
    public void onStoppedWaitingForNetworkConnectivity() {
        m_Handler.post(new Runnable() {
            @Override
            public void run() {
                m_networkConnectionStatePublishRelay.accept(TunnelState.ConnectionData.NetworkConnectionState.CONNECTING);
                // Do not log "Connecting" if tunnel is stopping
                if (!m_isStopping.get()) {
                    MyLog.i(R.string.tunnel_connecting, MyLog.Sensitivity.NOT_SENSITIVE);
                }
            }
        });
    }

    @Override
    public void onServerAlert(String reason, String subject, List<String> actionURLs) {
        MyLog.i("Server alert", "reason", reason, "subject", subject);
        if ("disallowed-traffic".equals(reason)) {
            // Leave empty block for potentially easier merging
        } else if ("unsafe-traffic".equals(reason)) {
            final Context context = getContext();
            if (Utils.getUnsafeTrafficAlertsOptInState(context)) {
                // Display unsafe traffic alert notification
                m_Handler.post(() -> {
                    // Create a bundle with action urls to add to the notification's pending intent
                    final Bundle unsafeTrafficAlertExtras = new Bundle();
                    // Add the subject to the subjects list, but limit the size
                    if (!unsafeTrafficSubjects.contains(subject)) {
                        if (unsafeTrafficSubjects.size() >= 5) {
                            unsafeTrafficSubjects.remove(0);
                        }
                        unsafeTrafficSubjects.add(subject);
                    }
                    unsafeTrafficAlertExtras.putStringArrayList(DATA_UNSAFE_TRAFFIC_SUBJECTS_LIST, new ArrayList<>(unsafeTrafficSubjects));
                    unsafeTrafficAlertExtras.putStringArrayList(DATA_UNSAFE_TRAFFIC_ACTION_URLS_LIST, new ArrayList<>(actionURLs));

                    // TODO: use a different notification icon for unsafe traffic alerts?
                    String notificationMessage = context.getString(R.string.unsafe_traffic_alert_notification_message);
                    NotificationCompat.Builder notificationBuilder = new NotificationCompat.Builder(context, NOTIFICATION_SERVER_ALERT_CHANNEL_ID)
                            .setSmallIcon(R.drawable.ic_psiphon_alert_notification)
                            .setGroup(getContext().getString(R.string.alert_notification_group))
                            .setContentTitle(context.getString(R.string.unsafe_traffic_alert_notification_title))
                            .setContentText(notificationMessage)
                            .setStyle(new NotificationCompat.BigTextStyle().bigText(notificationMessage))
                            .setPriority(NotificationCompat.PRIORITY_MAX)
                            .setContentIntent(getPendingIntent(m_parentService, INTENT_ACTION_UNSAFE_TRAFFIC, unsafeTrafficAlertExtras))
                            .setAutoCancel(true);
                    applyStealthToAlert(notificationBuilder);
                    Notification notification = notificationBuilder.build();

                    if (mNotificationManager != null) {
                        mNotificationManager.notify(R.id.notification_id_unsafe_traffic_alert, notification);
                    }
                });
            }
        }
    }

    @Override
    public void onApplicationParameters(@NonNull Object o) {
        if (!(o instanceof JSONObject)) {
            MyLog.e("TunnelManager::onApplicationParameters: invalid parameter type. Expected JSONObject, got: " + o.getClass().getName());
            return;
        }
        JSONObject params = (JSONObject) o;

        // Process the application parameters
        processDeviceLocationPrecision(params);
        processTrustedApps(params);
        processVpnRules(params);
    }

    private void processDeviceLocationPrecision(JSONObject params) {
        // Parse the device location precision from the parameters json object
        // The expected format is:
        // {
        //     "DeviceLocationPrecision": 0
        // }
        try {
            int deviceLocationPrecision = params.optInt("DeviceLocationPrecision");
            final AppPreferences mp = new AppPreferences(getContext());
            mp.put(m_parentService.getString(R.string.deviceLocationPrecisionParameter), deviceLocationPrecision);
        } catch (Exception e) {
            MyLog.e("TunnelManager: failed to parse device location precision: " + e);
        }
    }

    private void processTrustedApps(JSONObject params) {
        // Parse the trusted apps configuration from the parameters json object
        // The expected format is:
        // {
        //     "AndroidTrustedApps": {
        //         "com.example.app1": ["signature1", "signature2"],
        //         "com.example.app2": ["signature3", "signature4", "signature5"]
        //     }
        try {
            JSONObject trustedApps = params.optJSONObject("AndroidTrustedApps");
            if (trustedApps == null) {
                return;
            }

            Map<String, Set<String>> trustedSignatures = new HashMap<>();
            Iterator<String> packageNames = trustedApps.keys();

            while (packageNames.hasNext()) {
                String packageName = packageNames.next();
                JSONArray signatures = trustedApps.getJSONArray(packageName);
                Set<String> signatureSet = new HashSet<>(signatures.length());

                for (int i = 0; i < signatures.length(); i++) {
                    signatureSet.add(signatures.getString(i));
                }
                trustedSignatures.put(packageName, signatureSet);
            }

            // Save the trusted signatures to file
            PackageHelper.saveTrustedSignaturesToFile(getContext().getApplicationContext(), trustedSignatures);
            // Make the runtime trusted signatures available to the PackageHelper ASAP
            PackageHelper.configureRuntimeTrustedSignatures(trustedSignatures);
        } catch (JSONException e) {
            MyLog.e("TunnelManager: failed to parse trusted apps signatures: " + e);
        }
    }

    private void processVpnRules(JSONObject params) {
        // Parse the VPN rules configuration from the parameters json object
        // The expected format is:
        // {
        //     "VpnExcludeRules": {
        //         "ca.psiphon.conduit": ["*"],
        //         "network.ryve.app": [">=100", "[200-300]"]
        //     },
        //     "VpnIncludeRules": {
        //         "some.app": ["*"]
        //     }
        // }
        // The match patterns are:
        // "*" - matches all versions
        // ">=100" - matches version codes greater than or equal to 100
        // ">100" - matches version codes greater than 100
        // "<=200" - matches version codes less than or equal to 200
        // "<200" - matches version codes less than 200
        // "[100-200]" - matches version codes in the range 100 to 200 (inclusive)
        // "150" - matches exact version code 150
        //
        // Multiple patterns are evaluated in array order until first match (OR logic).
        // Use care with ordering: ["*", ">=100"] will always match "*" first.
        try {
            Map<String, Map<String, List<String>>> vpnRules = new HashMap<>();

            // Process exclude rules
            JSONObject excludeRules = params.optJSONObject("VpnExcludeRules");
            if (excludeRules != null) {
                vpnRules.put("exclude", VpnRulesHelper.parseRulesCategory(excludeRules));
            } else {
                vpnRules.put("exclude", new HashMap<>());
            }

            // Process include rules
            JSONObject includeRules = params.optJSONObject("VpnIncludeRules");
            if (includeRules != null) {
                vpnRules.put("include", VpnRulesHelper.parseRulesCategory(includeRules));
            } else {
                vpnRules.put("include", new HashMap<>());
            }

            // Save the VPN rules to file and configure runtime rules
            VpnRulesHelper.saveVpnRulesToFile(getContext().getApplicationContext(), vpnRules);
            // Make the runtime VPN rules available to the VpnRulesHelper ASAP
            VpnRulesHelper.configureRuntimeVpnRules(vpnRules);

        } catch (JSONException e) {
            MyLog.e("TunnelManager: failed to parse VPN rules: " + e);
        }
    }

    // Helper method to check if an app should always be excluded from VPN (rules + signature verification)
    private boolean shouldAlwaysExcludeFromVpn(PackageManager pm, String packageId) {
        // First check if the app is installed
        if (!PackageHelper.isPackageInstalled(pm, packageId)) {
            return false;
        }

        // Get version code
        try {
            PackageInfo packageInfo;
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                packageInfo = pm.getPackageInfo(packageId, PackageManager.PackageInfoFlags.of(0));
            } else {
                packageInfo = pm.getPackageInfo(packageId, 0);
            }
            int versionCode = Build.VERSION.SDK_INT >= Build.VERSION_CODES.P ?
                    (int) packageInfo.getLongVersionCode() : packageInfo.versionCode;

            // Check if version matches always-exclude rules
            if (!VpnRulesHelper.matchesAlwaysExcludeRule(packageId, versionCode)) {
                return false; // Version doesn't match always-exclude rules
            }

            // Finally check signature verification
            return PackageHelper.verifyTrustedPackage(pm, packageId);

        } catch (PackageManager.NameNotFoundException e) {
            return false;
        }
    }

    // Helper method to check if an app should always be included in VPN (rules + signature verification)
    private boolean shouldAlwaysIncludeInVpn(PackageManager pm, String packageId) {
        // First check if the app is installed
        if (!PackageHelper.isPackageInstalled(pm, packageId)) {
            return false;
        }

        // Get version code
        try {
            PackageInfo packageInfo;
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                packageInfo = pm.getPackageInfo(packageId, PackageManager.PackageInfoFlags.of(0));
            } else {
                packageInfo = pm.getPackageInfo(packageId, 0);
            }
            int versionCode = Build.VERSION.SDK_INT >= Build.VERSION_CODES.P ?
                    (int) packageInfo.getLongVersionCode() : packageInfo.versionCode;

            // Check if version matches always-include rules
            if (!VpnRulesHelper.matchesAlwaysIncludeRule(packageId, versionCode)) {
                return false; // Version doesn't match always-include rules
            }

            // Finally check signature verification
            return PackageHelper.verifyTrustedPackage(pm, packageId);

        } catch (PackageManager.NameNotFoundException e) {
            return false;
        }
    }
}
