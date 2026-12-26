package com.psiphon3;

import org.junit.Test;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;

public class ShareableStatsTest {
    @Test
    public void sharesOnlyWholeMinutesOfElapsedTime() {
        assertEquals(0, ShareableStats.create("FR", "OSSH", 10, 20, 59999).minutes);
        assertEquals(1, ShareableStats.create("FR", "OSSH", 10, 20, 60000).minutes);
        assertEquals(65, ShareableStats.create("FR", "OSSH", 10, 20, 3959999).minutes);
        assertNull(ShareableStats.create("FR", "OSSH", 10, 20, -1));
    }

    @Test
    public void onlyAllowsCountryAndKnownProtocol() {
        assertNotNull(ShareableStats.create("CA", "INPROXY-WEBRTC-SSH", 12000, 500, 0));
        assertNull(ShareableStats.create("ANY", "SSH", 1, 2, 0));
        assertNull(ShareableStats.create("ZZ", "SSH", 1, 2, 0));
        assertNull(ShareableStats.create("", "OSSH", 1, 2, 0));
        assertNull(ShareableStats.create("US", "192.0.2.1", 1, 2, 0));
        assertNull(ShareableStats.create("US", "SSH-ABC123", 1, 2, 0));
        assertNull(ShareableStats.create("US", null, 1, 2, 0));
        assertNull(ShareableStats.create("US", "SSH", -1, 2, 0));
    }

    @Test
    public void hidesPreciseCountsAcrossUnits() {
        assertEquals("0 B", ShareableStats.approximateSize(0));
        assertEquals("< 1 KiB", ShareableStats.approximateSize(452));
        assertEquals("≈ 1 KiB", ShareableStats.approximateSize(1024));
        assertEquals("≈ 60 KiB", ShareableStats.approximateSize(60511));
        assertEquals("≈ 300 MiB", ShareableStats.approximateSize(315L << 20));
        assertEquals("≈ 8 EiB", ShareableStats.approximateSize(Long.MAX_VALUE));
    }
}
