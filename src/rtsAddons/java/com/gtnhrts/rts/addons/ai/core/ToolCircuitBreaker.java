package com.gtnhrts.rts.addons.ai.core;

import com.gtnhrts.rts.api.diag.DiagnosticEvent;
import com.gtnhrts.rts.api.diag.DiagnosticSink;
import com.gtnhrts.rts.api.diag.Severity;
import java.time.Clock;
import java.util.ArrayDeque;
import java.util.Deque;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

/** Per-tool deterministic breaker: 3 failures within 60s opens it for 60s; injected Clock only, no threads. */
public final class ToolCircuitBreaker {
    public static final int FAILURE_THRESHOLD = 3;
    public static final long WINDOW_MS = 60_000L;
    public static final long OPEN_MS = 60_000L;
    private final Clock clock;
    private final DiagnosticSink diagnostics;
    private final Map<String, Deque<Long>> failures = new LinkedHashMap<>();
    private final Map<String, Long> openUntil = new LinkedHashMap<>();
    private final Set<String> tools = new LinkedHashSet<>();
    public ToolCircuitBreaker(Clock clock, DiagnosticSink diagnostics) {
        this.clock = Objects.requireNonNull(clock, "clock"); this.diagnostics = Objects.requireNonNull(diagnostics, "diagnostics");
    }
    public synchronized boolean allow(String tool) { return !isOpen(tool); }
    public synchronized boolean isOpen(String tool) {
        Long until = openUntil.get(tool);
        if (until == null) return false;
        if (clock.millis() >= until) { openUntil.remove(tool); failures.remove(tool); return false; }
        return true;
    }
    public synchronized void recordSuccess(String tool) {
        if (isOpen(tool)) return;
        failures.remove(tool);
    }
    public synchronized void recordFailure(String tool) {
        Objects.requireNonNull(tool, "tool");
        if (isOpen(tool)) return;
        long now = clock.millis();
        Deque<Long> window = failures.computeIfAbsent(tool, ignored -> new ArrayDeque<>());
        while (!window.isEmpty() && now - window.peekFirst() > WINDOW_MS) window.removeFirst();
        window.addLast(now);
        if (window.size() >= FAILURE_THRESHOLD) {
            openUntil.put(tool, now + OPEN_MS);
            failures.remove(tool);
            if (tools.add(tool)) {
                Map<String, String> fields = new LinkedHashMap<>();
                fields.put("tool", tool); fields.put("messageKey", "rts.ai.core.circuit.open");
                diagnostics.emit(new DiagnosticEvent(0L, 0L, "ai", "RTS-AI-004", Severity.WARN, "circuit", "ai-core",
                        fields, null, null));
            }
        }
    }
    public synchronized int failuresInWindow(String tool) { return failures.getOrDefault(tool, new ArrayDeque<>()).size(); }
    public synchronized long opensUntil(String tool) { return openUntil.getOrDefault(tool, -1L); }
}
