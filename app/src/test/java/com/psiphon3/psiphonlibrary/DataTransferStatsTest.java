package com.psiphon3.psiphonlibrary;

import org.junit.Test;

import static org.junit.Assert.assertEquals;

public class DataTransferStatsTest {
    private static final long DAY = 24 * 60 * 60 * 1000L;
    private long now = DAY;
    private final DataTransferStats.DataTransferStatsForService service =
            new DataTransferStats.DataTransferStatsForService(() -> now);
    private final DataTransferStats.DataTransferStatsForUI ui =
            new DataTransferStats.DataTransferStatsForUI(() -> now);

    @Test
    public void completedDurationDoesNotGrowWhileOffline() {
        service.startConnected();
        now += 64000;
        ui.setConnectionStart(service.m_connectedTime);
        now += DAY;
        assertEquals(64000, ui.getSampleDuration());
        ui.setConnectionStart(0);
        assertEquals(0, ui.getSampleDuration());
        service.startConnected();
        now += 3500;
        ui.setConnectionStart(service.m_connectedTime);
        assertEquals(3500, ui.getSampleDuration());
    }

    @Test
    public void elapsedTimeExcludesDeviceUptimeAndResetsOnStop() {
        assertEquals(0, ui.getElapsedTime());
        service.startConnected();
        ui.m_connectedTime = service.m_connectedTime;
        now += 42000;
        assertEquals(42000, ui.getElapsedTime());
        ui.stop();
        assertEquals(0, ui.getElapsedTime());
    }

    @Test
    public void fastWindowRetainsFiveMinutesAtOneSecondIntervals() {
        for (int i = 0; i < 300; i++) {
            service.addBytesSent(i + 1);
            service.addBytesReceived(2);
            now += 1000;
        }
        assertEquals(300, service.m_fastBuckets.size());
        assertEquals(1, service.m_fastBuckets.get(0).m_bytesSent);
        assertEquals(2, service.m_fastBuckets.get(0).m_bytesReceived);
        service.addBytesSent(301);
        assertEquals(2, service.m_fastBuckets.get(0).m_bytesSent);
        assertEquals(301, service.m_fastBuckets.get(299).m_bytesSent);
    }

    @Test
    public void slowWindowRetainsOneDayAtFiveMinuteIntervals() {
        for (int i = 0; i < 288; i++) {
            service.addBytesReceived(i + 1);
            now += 300000;
        }
        assertEquals(288, service.m_slowBuckets.size());
        assertEquals(1, service.m_slowBuckets.get(0).m_bytesReceived);
        service.addBytesReceived(289);
        assertEquals(2, service.m_slowBuckets.get(0).m_bytesReceived);
        assertEquals(289, service.m_slowBuckets.get(287).m_bytesReceived);
    }

    @Test
    public void idleTimeAdvancesBothGraphsWithoutDuplicatingIntervals() {
        ui.m_fastBuckets.get(299).m_bytesSent = 7;
        ui.m_slowBuckets.get(287).m_bytesReceived = 9;
        now += 2999;
        assertEquals(7L, (long) ui.getFastSentSeries().get(297));
        assertEquals(9L, (long) ui.getSlowReceivedSeries().get(287));
        now += 10 * DAY;
        assertEquals(300, ui.getFastSentSeries().size());
        assertEquals(288, ui.getSlowReceivedSeries().size());
        for (long count : ui.getFastSentSeries()) assertEquals(0, count);
        for (long count : ui.getSlowReceivedSeries()) assertEquals(0, count);
    }
}
