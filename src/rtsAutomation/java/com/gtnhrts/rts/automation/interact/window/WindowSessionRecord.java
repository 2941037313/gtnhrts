package com.gtnhrts.rts.automation.interact.window;

import com.gtnhrts.rts.api.interact.*;
import java.util.*;

/** Executor-owned immutable-observation session handle. Mutators are package-private for WindowExecutor only. */
public final class WindowSessionRecord implements InteractionSession {
    private String sessionId; private final InteractionTarget target; private SessionState state = SessionState.OPENING;
    private WindowIdentity identity; private long openedAtTick = -1L; private int openAttempts;
    private WindowSnapshot lastSnapshot; private final LinkedHashMap<String, ClickReceipt> receiptByOpId = new LinkedHashMap<>();
    private final LinkedHashSet<String> provisionalOps = new LinkedHashSet<>();
    private boolean resyncRequired;
    WindowSessionRecord(String sessionId, InteractionTarget target, WindowIdentity placeholder) {
        this.sessionId = Objects.requireNonNull(sessionId); this.target = Objects.requireNonNull(target);
        this.identity = Objects.requireNonNull(placeholder); this.openedAtTick = -1L;
    }
    @Override public String sessionId() { return sessionId; }
    @Override public InteractionTarget target() { return target; }
    @Override public SessionState state() { return state; }
    @Override public WindowIdentity identity() { return identity; }
    @Override public long openedAtTick() { return openedAtTick; }
    public int openAttempts() { return openAttempts; }
    public WindowSnapshot lastSnapshot() { return lastSnapshot; }
    public Map<String, ClickReceipt> receiptByOpId() { return Collections.unmodifiableMap(new LinkedHashMap<>(receiptByOpId)); }
    /** True only for the single provisional UNKNOWN snapshot of an in-flight opId awaiting convergence. */
    public boolean isProvisional(String opId) { return opId != null && provisionalOps.contains(opId) && receiptByOpId.containsKey(opId); }
    public Set<String> provisionalOpIds() { return Collections.unmodifiableSet(new LinkedHashSet<>(provisionalOps)); }
    public boolean resyncRequired() { return resyncRequired; }
    void sessionId(String value) { sessionId = Objects.requireNonNull(value); }
    void state(SessionState value) { state = Objects.requireNonNull(value); }
    void identity(WindowIdentity value) { identity = Objects.requireNonNull(value); }
    void openedAtTick(long value) { openedAtTick = value; }
    void openAttempts(int value) { openAttempts = value; }
    void lastSnapshot(WindowSnapshot value) { lastSnapshot = value; }
    void receipt(ClickReceipt value) { receipt(value, false); }
    void receipt(ClickReceipt value, boolean provisional) {
        receiptByOpId.put(value.opId(), value);
        if (provisional) provisionalOps.add(value.opId()); else provisionalOps.remove(value.opId());
    }
    void resyncRequired(boolean value) { resyncRequired = value; }
}
