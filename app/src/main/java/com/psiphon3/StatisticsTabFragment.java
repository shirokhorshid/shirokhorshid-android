package com.psiphon3;

import android.os.Bundle;
import android.os.SystemClock;
import android.view.View;
import android.widget.RadioGroup;
import android.widget.TextView;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.core.content.ContextCompat;
import androidx.fragment.app.Fragment;

import com.psiphon3.psiphonlibrary.DataTransferStats;
import com.psiphon3.psiphonlibrary.LocalizedActivities;
import com.psiphon3.psiphonlibrary.TunnelServiceInteractor;
import com.psiphon3.psiphonlibrary.Utils;

import java.util.Locale;
import java.util.concurrent.TimeUnit;

import io.reactivex.Flowable;
import io.reactivex.android.schedulers.AndroidSchedulers;
import io.reactivex.disposables.CompositeDisposable;

public class StatisticsTabFragment extends Fragment {
    private final CompositeDisposable subscriptions = new CompositeDisposable();
    private RadioGroup range;
    private TransferDialView dial;
    private TrafficChartView chart;
    private TextView transferred, received, sent, status, duration, interval, start, empty;
    private int state = R.string.home_state_off;

    public StatisticsTabFragment() {
        super(R.layout.statistics_tab_layout);
    }

    @Override
    public void onViewCreated(@NonNull View view, @Nullable Bundle savedInstanceState) {
        super.onViewCreated(view, savedInstanceState);
        dial = view.findViewById(R.id.transferDial);
        chart = view.findViewById(R.id.trafficChart);
        transferred = view.findViewById(R.id.totalTransferred);
        received = view.findViewById(R.id.totalReceived);
        sent = view.findViewById(R.id.totalSent);
        status = view.findViewById(R.id.statsConnectionStatus);
        duration = view.findViewById(R.id.elapsedConnectionTime);
        interval = view.findViewById(R.id.statsInterval);
        start = view.findViewById(R.id.statsStart);
        empty = view.findViewById(R.id.emptyTraffic);
        range = view.findViewById(R.id.statsRange);
        range.setOnCheckedChangeListener((group, id) -> updateRange());
        updateRange();
    }

    private void updateRange() {
        boolean day = range.getCheckedRadioButtonId() == R.id.statsDay;
        interval.setText(day ? R.string.stats_interval : R.string.stats_second);
        start.setText(day ? R.string.stats_start_day : R.string.stats_start_recent);
        if (isResumed()) updateChart();
    }

    private static int statusFor(TunnelState tunnel) {
        if (!tunnel.isRunning()) return R.string.home_state_off;
        if (tunnel.connectionData().isConnected()) return R.string.home_state_connected;
        return tunnel.connectionData().networkConnectionState() ==
                TunnelState.ConnectionData.NetworkConnectionState.WAITING_FOR_NETWORK
                ? R.string.home_state_waiting : R.string.home_state_connecting;
    }

    @Override
    public void onResume() {
        super.onResume();
        // ViewPager keeps the other tabs alive. Subscribe only while Stats is visible.
        TunnelServiceInteractor tunnel = ((LocalizedActivities.AppCompatActivity) requireActivity())
                .getTunnelServiceInteractor();
        subscriptions.add(tunnel.tunnelStateFlowable()
                .map(StatisticsTabFragment::statusFor)
                .distinctUntilChanged()
                .switchMap(s -> s == R.string.home_state_connected
                        ? tunnel.dataStatsFlowable().map(tick -> s).startWith(s)
                        : Flowable.just(s))
                .observeOn(AndroidSchedulers.mainThread())
                .subscribe(this::render));
    }

    private void render(int newState) {
        state = newState;
        DataTransferStats.DataTransferStatsForUI stats = DataTransferStats.getDataTransferStatsForUI();
        long down = stats.getTotalBytesReceived();
        long up = stats.getTotalBytesSent();
        dial.setTotals(down, up);
        transferred.setText(Utils.byteCountToDisplaySize(totalBytes(down, up), false));
        received.setText(Utils.byteCountToDisplaySize(down, false));
        sent.setText(Utils.byteCountToDisplaySize(up, false));

        boolean connected = state == R.string.home_state_connected;
        status.setTextColor(ContextCompat.getColor(requireContext(),
                connected ? R.color.home_green : R.color.home_text2));
        status.setText(state);
        long elapsed = connected ? stats.getElapsedTime() : stats.getSampleDuration();
        boolean showDuration = connected || (state == R.string.home_state_off && elapsed > 0);
        duration.setVisibility(showDuration ? View.VISIBLE : View.GONE);
        if (showDuration) {
            long seconds = TimeUnit.MILLISECONDS.toSeconds(elapsed);
            String timer = String.format(Locale.getDefault(), "%02d:%02d:%02d",
                    seconds / 3600, seconds / 60 % 60, seconds % 60);
            duration.setText(getString(R.string.stats_duration_value, timer));
            duration.setContentDescription(getString(R.string.stats_duration_value,
                    Utils.elapsedTimeToDisplay(elapsed)));
        }
        updateChart();
    }

    // No service ticks arrive after disconnect. Keep the last samples moving until
    // they leave the selected window, then stop refreshing the empty chart.
    private final Runnable advanceHistory = this::updateChart;

    private void updateChart() {
        chart.removeCallbacks(advanceHistory);
        DataTransferStats.DataTransferStatsForUI stats = DataTransferStats.getDataTransferStatsForUI();
        boolean day = range.getCheckedRadioButtonId() == R.id.statsDay;
        boolean hasTraffic = day
                ? chart.setTraffic(stats.getSlowReceivedSeries(), stats.getSlowSentSeries())
                : chart.setTraffic(stats.getFastReceivedSeries(), stats.getFastSentSeries());
        empty.setVisibility(hasTraffic ? View.GONE : View.VISIBLE);
        if (!hasTraffic) {
            empty.setText(state == R.string.home_state_off ? R.string.stats_offline : R.string.stats_empty);
        } else if (isResumed() && state != R.string.home_state_connected) {
            long period = day ? TimeUnit.MINUTES.toMillis(5) : TimeUnit.SECONDS.toMillis(1);
            chart.postDelayed(advanceHistory, period - SystemClock.elapsedRealtime() % period);
        }
    }

    @Override
    public void onPause() {
        subscriptions.clear();
        chart.removeCallbacks(advanceHistory);
        super.onPause();
    }

    @Override
    public void onDestroyView() {
        range.setOnCheckedChangeListener(null);
        range = null;
        chart = null;
        dial = null;
        transferred = received = sent = status = duration = interval = start = empty = null;
        super.onDestroyView();
    }

    static long totalBytes(long received, long sent) {
        return received > Long.MAX_VALUE - sent ? Long.MAX_VALUE : received + sent;
    }

    // Keep near-idle traffic close to the baseline and the scale labels in whole binary units.
    static long chartCeilingBytes(long peak) {
        long ceiling = 1024;
        while (ceiling < peak) {
            if (ceiling > Long.MAX_VALUE / 2) {
                return Long.MAX_VALUE;
            }
            ceiling *= 2;
        }
        return ceiling;
    }
}
