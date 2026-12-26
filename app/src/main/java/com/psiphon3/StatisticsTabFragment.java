package com.psiphon3;

import android.content.Context;
import android.graphics.Color;
import android.graphics.Paint;
import android.os.Bundle;
import android.util.DisplayMetrics;
import android.util.TypedValue;
import android.view.LayoutInflater;
import android.view.View;
import android.view.ViewGroup;
import android.widget.LinearLayout;
import android.widget.TextView;

import androidx.annotation.ColorRes;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.core.content.ContextCompat;
import androidx.fragment.app.Fragment;

import com.psiphon3.psiphonlibrary.DataTransferStats;
import com.psiphon3.psiphonlibrary.LocalizedActivities;
import com.psiphon3.psiphonlibrary.TunnelServiceInteractor;
import com.psiphon3.psiphonlibrary.Utils;

import org.achartengine.ChartFactory;
import org.achartengine.GraphicalView;
import org.achartengine.model.XYMultipleSeriesDataset;
import org.achartengine.model.XYSeries;
import org.achartengine.renderer.XYMultipleSeriesRenderer;
import org.achartengine.renderer.XYSeriesRenderer;

import java.util.ArrayList;

import io.reactivex.Flowable;
import io.reactivex.android.schedulers.AndroidSchedulers;
import io.reactivex.disposables.CompositeDisposable;

public class StatisticsTabFragment extends Fragment {
    private final CompositeDisposable compositeDisposable = new CompositeDisposable();

    private TextView elapsedConnectionTimeView;
    private TextView totalSentView;
    private TextView totalReceivedView;
    private DataTransferGraph slowSentGraph;
    private DataTransferGraph slowReceivedGraph;
    private DataTransferGraph fastSentGraph;
    private DataTransferGraph fastReceivedGraph;

    private void updateStatisticsUICallback(boolean isConnected) {
        DataTransferStats.DataTransferStatsForUI dataTransferStats = DataTransferStats.getDataTransferStatsForUI();
        elapsedConnectionTimeView.setText(isConnected ? getString(R.string.connected_elapsed_time,
                Utils.elapsedTimeToDisplay(dataTransferStats.getElapsedTime())) : getString(R.string.disconnected));
        totalSentView.setText(Utils.byteCountToDisplaySize(dataTransferStats.getTotalBytesSent(), false));
        totalReceivedView.setText(Utils.byteCountToDisplaySize(dataTransferStats.getTotalBytesReceived(), false));
        slowSentGraph.update(dataTransferStats.getSlowSentSeries());
        slowReceivedGraph.update(dataTransferStats.getSlowReceivedSeries());
        fastSentGraph.update(dataTransferStats.getFastSentSeries());
        fastReceivedGraph.update(dataTransferStats.getFastReceivedSeries());
    }

    @Override
    public void onPause() {
        compositeDisposable.clear();
        super.onPause();
    }

    @Override
    public void onDestroyView() {
        slowSentGraph = slowReceivedGraph = fastSentGraph = fastReceivedGraph = null;
        elapsedConnectionTimeView = totalSentView = totalReceivedView = null;
        super.onDestroyView();
    }

    @Override
    public void onViewCreated(@NonNull View fragmentView, @Nullable Bundle savedInstanceState) {
        super.onViewCreated(fragmentView, savedInstanceState);

        elapsedConnectionTimeView = fragmentView.findViewById(R.id.elapsedConnectionTime);
        totalSentView = fragmentView.findViewById(R.id.totalSent);
        totalReceivedView = fragmentView.findViewById(R.id.totalReceived);

        slowSentGraph = new DataTransferGraph(fragmentView, R.id.slowSentGraph,
                R.color.stats_sent_line, R.color.stats_sent_fill);
        slowReceivedGraph = new DataTransferGraph(fragmentView, R.id.slowReceivedGraph,
                R.color.stats_received_line, R.color.stats_received_fill);
        fastSentGraph = new DataTransferGraph(fragmentView, R.id.fastSentGraph,
                R.color.stats_sent_line, R.color.stats_sent_fill);
        fastReceivedGraph = new DataTransferGraph(fragmentView, R.id.fastReceivedGraph,
                R.color.stats_received_line, R.color.stats_received_fill);
    }

    @Override
    public void onResume() {
        super.onResume();
        // ViewPager keeps all four tabs alive. Only plot samples while Stats is visible.
        TunnelServiceInteractor tunnelServiceInteractor =
                ((LocalizedActivities.AppCompatActivity) requireActivity())
                        .getTunnelServiceInteractor();

        // The state stream replays immediately. A fresh stats tick may be up to a second away.
        compositeDisposable.add(tunnelServiceInteractor.tunnelStateFlowable()
                .map(state -> state.isRunning() && state.connectionData().isConnected())
                .distinctUntilChanged()
                .switchMap(connected -> connected
                        ? tunnelServiceInteractor.dataStatsFlowable().startWith(Boolean.TRUE)
                        : Flowable.just(Boolean.FALSE))
                .observeOn(AndroidSchedulers.mainThread())
                .doOnNext(this::updateStatisticsUICallback)
                .subscribe());
    }

    @Nullable
    @Override
    public View onCreateView(@NonNull LayoutInflater inflater, @Nullable ViewGroup container, @Nullable Bundle savedInstanceState) {
        return inflater.inflate(R.layout.statistics_tab_layout, container, false);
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

    private class DataTransferGraph {
        private final LinearLayout m_graphLayout;
        private GraphicalView m_chart;
        private final XYMultipleSeriesDataset m_chartDataset;
        private final XYMultipleSeriesRenderer m_chartRenderer;
        private final XYSeries m_chartCurrentSeries;

        DataTransferGraph(View containerView, int layoutId, @ColorRes int lineColorRes, @ColorRes int fillColorRes) {
            m_graphLayout = containerView.findViewById(layoutId);
            Context context = containerView.getContext();
            DisplayMetrics metrics = context.getResources().getDisplayMetrics();
            float labelTextPx = TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_SP, 10, metrics);

            m_chartDataset = new XYMultipleSeriesDataset();
            m_chartRenderer = new XYMultipleSeriesRenderer();

            // Transparent everywhere so the card surface shows through.
            // Note that this value is a bit magical: achartengine treats
            // Color.TRANSPARENT (0) as "no colour", so use a zero-alpha white.
            m_chartRenderer.setMarginsColor(0x00FFFFFF);
            m_chartRenderer.setApplyBackgroundColor(false);
            m_chartRenderer.setAntialiasing(true);

            // Only a few faint horizontal lines, placed through custom
            // y text labels; no automatic grid, axes, x labels or legend.
            m_chartRenderer.setShowGrid(false);
            m_chartRenderer.setShowCustomTextGrid(true);
            m_chartRenderer.setGridColor(ContextCompat.getColor(context, R.color.home_line));
            m_chartRenderer.setShowAxes(false);
            m_chartRenderer.setShowLegend(false);
            m_chartRenderer.setShowLabels(true);
            m_chartRenderer.setXLabels(0);
            m_chartRenderer.setYLabels(0);
            m_chartRenderer.setLabelsTextSize(labelTextPx);
            int labelColor = ContextCompat.getColor(context, R.color.home_text3);
            m_chartRenderer.setLabelsColor(labelColor);
            m_chartRenderer.setXLabelsColor(labelColor);
            m_chartRenderer.setYLabelsColor(0, labelColor);
            // Labels sit inside the plot, just above their grid line, at the
            // left edge. Time runs left to right in every locale.
            m_chartRenderer.setYAxisAlign(Paint.Align.LEFT, 0);
            m_chartRenderer.setYLabelsAlign(Paint.Align.LEFT);

            // Margins are in px: top leaves room for the top label, the
            // others only keep the 2dp line from being clipped.
            // With labels on and the legend off, achartengine reserves
            // labelsTextSize * 4/3 + axisTitleTextSize below the plot for a
            // legend; drop the axis title size and give that space back
            // through the bottom margin so the plot fills the card width.
            m_chartRenderer.setAxisTitleTextSize(0);
            int edgePx = dpToPx(metrics, 2);
            int reservedLegendPx = (int) (labelTextPx * 4 / 3);
            m_chartRenderer.setMargins(new int[]{
                    Math.round(labelTextPx) + dpToPx(metrics, 4), 0, edgePx - reservedLegendPx, edgePx});

            // Display only: no zoom, pan or taps, and let the ScrollView scroll.
            m_chartRenderer.setPanEnabled(false, false);
            m_chartRenderer.setZoomEnabled(false, false);
            m_chartRenderer.setZoomButtonsVisible(false);
            m_chartRenderer.setClickEnabled(false);
            m_chartRenderer.setInScroll(true);

            // Values are plotted as a fraction of a rounded ceiling, so the
            // y range is fixed at 0..1 and the grid lines stay at 1/2 and 1.
            m_chartRenderer.setXAxisMin(0);
            m_chartRenderer.setYAxisMin(0);
            m_chartRenderer.setYAxisMax(1);
            m_chartRenderer.addYTextLabel(0.5, "");
            m_chartRenderer.addYTextLabel(1, "");

            m_chartCurrentSeries = new XYSeries("");
            m_chartDataset.addSeries(m_chartCurrentSeries);
            XYSeriesRenderer m_chartCurrentRenderer = new XYSeriesRenderer();
            m_chartCurrentRenderer.setColor(ContextCompat.getColor(context, lineColorRes));
            m_chartCurrentRenderer.setLineWidth(dpToPx(metrics, 2));
            m_chartCurrentRenderer.setFillPoints(false);
            m_chartCurrentRenderer.setFillBelowLine(true);
            m_chartCurrentRenderer.setFillBelowLineColor(ContextCompat.getColor(context, fillColorRes));
            m_chartCurrentRenderer.setDisplayChartValues(false);
            m_chartRenderer.addSeriesRenderer(m_chartCurrentRenderer);
        }

        public void update(ArrayList<Long> data) {
            long max = 0;
            for (int i = 0; i < data.size(); i++) {
                max = Math.max(max, data.get(i));
            }

            long ceiling = chartCeilingBytes(max);
            m_chartCurrentSeries.clear();
            for (int i = 0; i < data.size(); i++) {
                m_chartCurrentSeries.add(i, data.get(i) / (double) ceiling);
            }
            m_chartRenderer.setXAxisMax(Math.max(1, data.size() - 1));

            // Faint grid lines at half and full scale. With no traffic the
            // scale text is left empty, so an idle or disconnected chart
            // reads as a calm flat line with no numbers. Note: achartengine
            // 1.0.0 must not have its y text labels cleared (the per-scale
            // map is dropped and the next add throws), so the same two keys
            // are overwritten instead.
            boolean hasTraffic = max > 0;
            m_chartRenderer.addYTextLabel(0.5, hasTraffic ? Utils.byteCountToDisplaySize(ceiling / 2, false) : "");
            m_chartRenderer.addYTextLabel(1, hasTraffic ? Utils.byteCountToDisplaySize(ceiling, false) : "");

            if (m_chart == null) {
                m_chart = ChartFactory.getLineChartView(StatisticsTabFragment.this.requireActivity(), m_chartDataset, m_chartRenderer);
                m_chart.setBackgroundColor(Color.TRANSPARENT);
                m_graphLayout.addView(m_chart, new LinearLayout.LayoutParams(
                        LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.MATCH_PARENT));
            } else {
                m_chart.repaint();
            }
        }
    }

    private static int dpToPx(DisplayMetrics metrics, float dp) {
        return Math.round(TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, dp, metrics));
    }
}
