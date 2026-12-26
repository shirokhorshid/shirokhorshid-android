package com.psiphon3;

import org.junit.Test;

import static org.junit.Assert.assertEquals;

public class StatisticsTabFragmentTest {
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
