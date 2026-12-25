package com.gtnhrts.rts.automation.interact.diag;

import java.util.*;

/** Instance-local bounded idempotent recorder; no static state, wall clock, file, thread or retry. */
public final class InteractionDiagRecorder {
    private final InteractionDiagEmitter emitter;
    private final InteractionDiagPolicy policy;
    private final LinkedHashMap<String, InteractionDiagReport> remembered = new LinkedHashMap<>();
    public InteractionDiagRecorder(InteractionDiagEmitter emitter, InteractionDiagPolicy policy) {
        this.emitter = Objects.requireNonNull(emitter, "emitter");
        this.policy = Objects.requireNonNull(policy, "policy");
    }
    public InteractionDiagReport record(InteractionDiagFacts facts) {
        Objects.requireNonNull(facts, "facts");
        InteractionDiagReport report = InteractionDiagFactory.report(facts, policy);
        String key = facts.sessionId().length() + ":" + facts.sessionId() + "|" + facts.operationId().length() + ":"
                + facts.operationId() + "|" + report.entry().reasonCode() + "|" + facts.observedAtTick();
        InteractionDiagReport existing = remembered.get(key);
        if (existing != null) return existing;
        remembered.put(key, report);
        while (remembered.size() > policy.maxRememberedEntries()) {
            Iterator<String> it = remembered.keySet().iterator();
            if (it.hasNext()) { it.next(); it.remove(); }
        }
        try { emitter.emit(report.event()); }
        catch (RuntimeException isolated) { /* report is retained; caller/P010 owns emission failure */ }
        return report;
    }
    public int pendingSize() { return remembered.size(); }
    public void clear() { remembered.clear(); }
}
