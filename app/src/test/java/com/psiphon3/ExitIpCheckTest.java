package com.psiphon3;

import org.junit.Test;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;

import io.reactivex.subjects.SingleSubject;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

public class ExitIpCheckTest {
    private final List<SingleSubject<String>> requests = new ArrayList<>();
    private final ExitIpCheck check = new ExitIpCheck((port, sharing) -> {
        assertTrue(port > 0);
        SingleSubject<String> request = SingleSubject.create();
        requests.add(request);
        return request;
    });

    @Test
    public void waitsForProxyAndChecksOnceDespiteRepeatedNotices() {
        check.connected("server", 1, 0, false);
        check.retry();
        assertTrue(requests.isEmpty());
        check.connected("server", 1, 8080, false);
        check.connected("server", 1, 8080, false);
        check.retry();
        assertEquals(ExitIpCheck.State.CHECKING, check.state());
        requests.get(0).onSuccess("192.0.2.1");
        check.connected("server", 1, 8080, false);
        assertEquals(1, requests.size());
        assertEquals("192.0.2.1", check.address());
    }

    @Test
    public void autoFailureLeavesCheckAvailableAndOnlyManualFailureShowsRetry() {
        check.connected("server", 1, 8080, false);
        requests.get(0).onError(new IOException());
        check.connected("server", 1, 8080, false);
        assertEquals(ExitIpCheck.State.IDLE, check.state());
        assertEquals(1, requests.size());
        check.retry();
        requests.get(1).onError(new IOException());
        assertEquals(ExitIpCheck.State.FAILED, check.state());
        check.retry();
        requests.get(2).onSuccess("192.0.2.2");
        assertEquals(ExitIpCheck.State.SHOWN, check.state());
    }

    @Test
    public void reconnectAndServerChangeInvalidateOldResults() {
        check.connected("first", 1, 8080, false);
        requests.get(0).onSuccess("192.0.2.3");
        check.connected("first", 2, 8080, false);
        assertNull(check.address());
        check.connected("second", 2, 8080, false);
        assertFalse(requests.get(1).hasObservers());
        requests.get(1).onSuccess("192.0.2.4");
        assertNull(check.address());
        check.reset();
        assertFalse(requests.get(2).hasObservers());
        assertEquals(ExitIpCheck.State.IDLE, check.state());
    }
}
