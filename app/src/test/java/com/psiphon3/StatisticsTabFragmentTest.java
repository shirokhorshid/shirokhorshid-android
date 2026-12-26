package com.psiphon3;

import org.junit.Test;

import static org.junit.Assert.assertEquals;

public class StatisticsTabFragmentTest {
    @Test
    public void dialDistinguishesIdleAndOneWayTraffic() {
        assertEquals(-1f, TransferDialView.receivedFraction(0, 0), 0);
        assertEquals(0f, TransferDialView.receivedFraction(0, 15), 0);
        assertEquals(1f, TransferDialView.receivedFraction(12, 0), 0);
        assertEquals(0.75f, TransferDialView.receivedFraction(30, 10), 0);
    }

    @Test
    public void totalAndFractionHandleLargeCounters() {
        assertEquals(40L, StatisticsTabFragment.totalBytes(30, 10));
        assertEquals(Long.MAX_VALUE, StatisticsTabFragment.totalBytes(Long.MAX_VALUE, 1));
        assertEquals(0.5f, TransferDialView.receivedFraction(Long.MAX_VALUE, Long.MAX_VALUE), 0);
    }

    @Test
    public void chartScaleHasOneKiBFloorAndRoundsUpOnlyWhenNeeded() {
        assertEquals(1024L, StatisticsTabFragment.chartCeilingBytes(0));
        assertEquals(1024L, StatisticsTabFragment.chartCeilingBytes(1));
        assertEquals(1024L, StatisticsTabFragment.chartCeilingBytes(1024));
        assertEquals(2048L, StatisticsTabFragment.chartCeilingBytes(1025));
        assertEquals(4096L, StatisticsTabFragment.chartCeilingBytes(4096));
    }

    @Test
    public void chartScaleHandlesLargeCountersWithoutOverflow() {
        assertEquals(1L << 33, StatisticsTabFragment.chartCeilingBytes((1L << 32) + 1));
        assertEquals(Long.MAX_VALUE, StatisticsTabFragment.chartCeilingBytes(Long.MAX_VALUE));
    }
}
