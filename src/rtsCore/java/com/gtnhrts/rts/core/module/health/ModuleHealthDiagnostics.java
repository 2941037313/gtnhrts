package com.gtnhrts.rts.core.module.health;

import com.gtnhrts.rts.api.diag.DiagnosticEvent;
import com.gtnhrts.rts.api.diag.DiagnosticSink;
import com.gtnhrts.rts.api.diag.Severity;
import java.time.Clock;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

/** Assembles RTS-MOD-* diagnostics with per-(module,code,level) cooldown and no exception text. */
public final class ModuleHealthDiagnostics {
    private static final Set<String> ALLOWED = Set.of("moduleId", "state", "level", "reason", "check", "failureCount",
            "attentionCount", "dataRefs", "unreadable", "tooNew");
    private final DiagnosticSink sink;
    private final Clock clock;
    private final HealthPolicy policy;
    private final Map<String, Long> lastEmitted = new LinkedHashMap<>();

    public ModuleHealthDiagnostics(DiagnosticSink sink, Clock clock, HealthPolicy policy) {
        this.sink = Objects.requireNonNull(sink, "sink");
        this.clock = Objects.requireNonNull(clock, "clock");
        this.policy = Objects.requireNonNull(policy, "policy");
    }

    public synchronized boolean emit(String moduleId, String reasonCode, String messageKey, Severity severity,
            long tick, Map<String, String> rawFields) {
        Objects.requireNonNull(severity, "severity");
        if (moduleId == null || moduleId.isEmpty() || reasonCode == null || reasonCode.isEmpty() || tick < 0) {
            throw new IllegalArgumentException("invalid diagnostic identity");
        }
        String key = moduleId + "|" + reasonCode + "|" + (rawFields == null ? "" : rawFields.getOrDefault("level", ""));
        Long previous = lastEmitted.get(key);
        if (previous != null && tick >= previous && tick - previous < policy.diagnosticCooldownTicks()) {
            return false;
        }
        Map<String, String> fields = new LinkedHashMap<>();
        if (rawFields != null) {
            for (Map.Entry<String, String> entry : rawFields.entrySet()) {
                if (ALLOWED.contains(entry.getKey()) && entry.getValue() != null && entry.getValue().length() <= 512) {
                    fields.put(entry.getKey(), entry.getValue());
                }
            }
        }
        fields.put("messageKey", messageKey == null ? "" : messageKey);
        try {
            sink.emit(new DiagnosticEvent(0L, clock.millis(), moduleId, reasonCode, severity, null, "rts",
                    fields, null, null));
        } catch (RuntimeException ignored) {
            return false;
        }
        lastEmitted.put(key, tick);
        return true;
    }

    public synchronized void clearCooldowns() { lastEmitted.clear(); }
}
