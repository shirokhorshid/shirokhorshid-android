package com.psiphon3;

import androidx.annotation.Nullable;

import com.jakewharton.rxrelay2.PublishRelay;

import io.reactivex.Observable;
import io.reactivex.Single;
import io.reactivex.disposables.Disposable;

/** Activity-scoped, in-memory exit address. All state changes happen on the UI thread. */
final class ExitIpCheck {
    enum State { IDLE, CHECKING, SHOWN, FAILED }

    interface Lookup {
        Single<String> request(int port, boolean sharing);
    }

    private final Lookup lookup;
    private final PublishRelay<State> changes = PublishRelay.create();
    private String server;
    private long connectedAt;
    private int port;
    private boolean sharing;
    private boolean attempted;
    private Disposable request;
    private State state = State.IDLE;
    private String address;

    ExitIpCheck(Lookup lookup) {
        this.lookup = lookup;
    }

    Observable<State> changes() {
        return changes.hide();
    }

    State state() {
        return state;
    }

    @Nullable
    String address() {
        return address;
    }

    void connected(String server, long connectedAt, int port, boolean sharing) {
        // A reconnect can select the same server. A redraw or a rebind can repeat the
        // same connection notice, including after an unsuccessful automatic attempt.
        if (!server.equals(this.server) || connectedAt != this.connectedAt) {
            reset();
            this.server = server;
            this.connectedAt = connectedAt;
        }
        this.port = port;
        this.sharing = sharing;
        if (port > 0 && !attempted) check(true);
    }

    void retry() {
        if (server == null || state == State.CHECKING || state == State.SHOWN) return;
        if (port <= 0) {
            setState(State.FAILED);
            return;
        }
        check(false);
    }

    private void check(boolean automatic) {
        attempted = true;
        setState(State.CHECKING);
        request = lookup.request(port, sharing).subscribe(ip -> {
            address = ip;
            setState(State.SHOWN);
        }, error -> setState(automatic ? State.IDLE : State.FAILED));
    }

    private void setState(State next) {
        state = next;
        changes.accept(next);
    }

    void reset() {
        if (request != null) {
            request.dispose();
            request = null;
        }
        server = null;
        port = 0;
        attempted = false;
        address = null;
        state = State.IDLE;
    }
}
