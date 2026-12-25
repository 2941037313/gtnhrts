package com.gtnhrts.rts.automation.storage.transfer;

import com.gtnhrts.rts.api.interact.*;
import com.gtnhrts.rts.api.storage.StorageRef;
import com.gtnhrts.rts.automation.interact.window.WindowExecutor;
import java.util.Objects;

/** Owns one P041 external endpoint session; it never opens, closes or reads Minecraft directly. */
public final class StorageEndpointSession {
    private final WindowExecutor port;
    private final InteractionSession session;
    private final StorageRef containerRef;
    StorageEndpointSession(WindowExecutor port, StorageRef containerRef) {
        this.port = Objects.requireNonNull(port, "port"); this.containerRef = Objects.requireNonNull(containerRef, "containerRef");
        this.session = Objects.requireNonNull(port.openStorage(containerRef, OpenPolicy.standard()), "session");
    }
    public InteractionSession session() { return session; }
    public StorageRef containerRef() { return containerRef; }
    public SessionState state() { return session.state(); }
    public boolean ownsConfirmed() { return port.owns(session) && session.state() == SessionState.CONFIRMED && session.identity() != null && session.identity().windowId() > 0; }
    void poll(long tick) { port.poll(Math.max(0L, tick)); }
    WindowSnapshot read() { return port.read(session); }
    ClickReceipt click(ClickOp op) { return port.click(session, Objects.requireNonNull(op, "op")); }
    CloseReceipt close(CloseReason reason) { return port.close(session, Objects.requireNonNull(reason, "reason")); }
    void abort(String reason) { port.abortPending(session, reason); }
}
