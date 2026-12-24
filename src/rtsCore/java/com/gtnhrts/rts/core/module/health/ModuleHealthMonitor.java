package com.gtnhrts.rts.core.module.health;

import com.gtnhrts.rts.api.diag.Severity;
import com.gtnhrts.rts.api.module.ModuleId;
import com.gtnhrts.rts.api.module.ModuleState;
import com.gtnhrts.rts.core.module.registry.ModuleStatus;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

/** In-memory health evaluation: failure window, checks, degradation, quarantine and cooldown diagnostics. */
public final class ModuleHealthMonitor {
    private final ModuleHealthControl control;
    private final HealthPolicy policy;
    private final ModuleHealthDiagnostics diagnostics;
    private final ModuleHealthChangeSink changes;
    private final Map<ModuleId, Deque<Long>> failures = new LinkedHashMap<>();
    private final Map<ModuleId, String> lastReason = new LinkedHashMap<>();
    private final Map<ModuleId, String> lastMessage = new LinkedHashMap<>();
    private final Set<ModuleId> quarantined = new LinkedHashSet<>();
    private Map<ModuleId, ModuleHealth> current = new LinkedHashMap<>();
    private long viewRevision;

    public ModuleHealthMonitor(ModuleHealthControl control, HealthPolicy policy) {
        this(control, policy, null, null);
    }
    public ModuleHealthMonitor(ModuleHealthControl control, HealthPolicy policy, ModuleHealthDiagnostics diagnostics) {
        this(control, policy, diagnostics, null);
    }
    public ModuleHealthMonitor(ModuleHealthControl control, HealthPolicy policy, ModuleHealthDiagnostics diagnostics,
            ModuleHealthChangeSink changes) {
        this.control = Objects.requireNonNull(control, "control");
        this.policy = Objects.requireNonNull(policy, "policy");
        this.diagnostics = diagnostics;
        this.changes = changes;
    }

    public ModuleHealthView view() {
        return new ModuleHealthView(viewRevision, new ArrayList<>(current.values()));
    }

    public void reset(ModuleId id) {
        Objects.requireNonNull(id, "id");
        failures.remove(id);
        lastReason.remove(id);
        lastMessage.remove(id);
        quarantined.remove(id);
        if (current.remove(id) != null) viewRevision++;
    }

    private void recordFailure(ModuleId id, String reason, String message, long tick) {
        Deque<Long> window = failures.computeIfAbsent(id, ignored -> new ArrayDeque<>());
        window.addLast(tick);
        lastReason.put(id, reason == null || reason.isBlank() ? "RTS-MOD-007" : reason);
        lastMessage.put(id, message == null || message.isBlank() ? "rts.core.module.runtimeFailure" : message);
        expire(window, tick);
    }

    private void expire(Deque<Long> window, long tick) {
        while (!window.isEmpty() && tick - window.peekFirst() > policy.failureWindowTicks()) {
            window.removeFirst();
        }
    }

    public void reportFailure(ModuleId id, String reasonCode, String messageKey, long tick) {
        Objects.requireNonNull(id, "id");
        if (tick < 0) throw new IllegalArgumentException("negative tick");
        if (reasonCode == null || reasonCode.isBlank() || reasonCode.length() > 64) {
            throw new IllegalArgumentException("invalid reasonCode");
        }
        synchronized (this) {
            recordFailure(id, reasonCode, messageKey, tick);
            List<HealthCheck> noChecks = List.of();
            evaluate(control.statuses(), noChecks, tick);
        }
    }

    public synchronized List<ModuleHealth> evaluate(List<ModuleStatus> statuses, List<HealthCheck> checks, long tick) {
        Objects.requireNonNull(statuses, "statuses");
        Objects.requireNonNull(checks, "checks");
        if (tick < 0) throw new IllegalArgumentException("negative tick");
        Map<ModuleId, ModuleHealth> next = new LinkedHashMap<>();
        for (ModuleStatus status : statuses) {
            Objects.requireNonNull(status, "status");
            ModuleId id = status.id();
            Deque<Long> window = failures.computeIfAbsent(id, ignored -> new ArrayDeque<>());
            expire(window, tick);
            ModuleHealthLevel checkLevel = ModuleHealthLevel.HEALTHY;
            String checkReason = "";
            String checkMessage = "";
            List<String> degraded = new ArrayList<>();
            List<String> evidence = new ArrayList<>();
            if (status.state() == ModuleState.ENABLED) {
                for (HealthCheck check : checks) {
                    if (check == null) continue;
                    try {
                        if (!check.appliesTo(status)) continue;
                        HealthCheckResult result = check.check(status, tick);
                        if (result == null || result.evidence().size() > policy.maxEvidence()
                                || result.degradedCapabilities().size() > policy.maxEvidence()) {
                            recordFailure(id, "RTS-MOD-007", "rts.core.module.healthCheckFailed", tick);
                            evidence.add("check:" + check.id() + ":invalid-result");
                            continue;
                        }
                        if (rank(result.level()) > rank(checkLevel)) {
                            checkLevel = result.level();
                            checkReason = result.reasonCode();
                            checkMessage = result.messageKey();
                        }
                        for (String cap : result.degradedCapabilities()) if (!degraded.contains(cap)) degraded.add(cap);
                        for (String item : result.evidence()) if (!evidence.contains(item)) evidence.add(item);
                    } catch (Throwable failure) {
                        recordFailure(id, "RTS-MOD-007", "rts.core.module.healthCheckFailed", tick);
                        evidence.add("check:" + safeCheckId(check) + ":threw");
                    }
                }
            }
            int failureCount = window.size();
            ModuleHealthLevel failureLevel = ModuleHealthLevel.HEALTHY;
            String failureReason = "";
            String failureMessage = "";
            if (failureCount > 0) {
                if (failureCount >= policy.failureThreshold()) {
                    failureLevel = ModuleHealthLevel.FAILING;
                    failureReason = "RTS-MOD-007";
                    failureMessage = "rts.core.module.healthFailing";
                } else {
                    failureLevel = ModuleHealthLevel.DEGRADED;
                    failureReason = lastReason.getOrDefault(id, "RTS-MOD-007");
                    failureMessage = lastMessage.getOrDefault(id, "rts.core.module.runtimeFailure");
                }
                evidence.add(0, "failureCount=" + failureCount);
            }
            ModuleState effectiveState = status.state();
            ModuleHealthLevel level;
            String reason;
            String message;
            boolean newlyQuarantined = false;
            if (effectiveState != ModuleState.ENABLED) {
                level = switch (effectiveState) {
                    case ENABLED -> ModuleHealthLevel.HEALTHY;
                    case DISABLED, STOPPING -> ModuleHealthLevel.STOPPED;
                    case UNAVAILABLE -> ModuleHealthLevel.UNAVAILABLE;
                    case FAILED -> ModuleHealthLevel.FAILED;
                    case LOADING, DISCOVERED -> ModuleHealthLevel.UNKNOWN;
                };
                reason = status.reasonCode() == null ? "" : status.reasonCode();
                message = status.messageKey() == null ? "" : status.messageKey();
                degraded.clear();
                evidence.clear();
            } else if (failureCount >= policy.failureThreshold()) {
                if (policy.quarantineOnThreshold() && quarantined.add(id)) {
                    newlyQuarantined = true;
                    try {
                        control.quarantine(id, "RTS-MOD-007");
                    } catch (RuntimeException ignored) {
                    }
                    ModuleStatus updated = find(control.statuses(), id);
                    if (updated != null) {
                        status = updated;
                        effectiveState = updated.state();
                    }
                }
                if (effectiveState == ModuleState.FAILED) {
                    level = ModuleHealthLevel.FAILED;
                    reason = status.reasonCode() == null || status.reasonCode().isEmpty() ? "RTS-MOD-007" : status.reasonCode();
                    message = status.messageKey() == null || status.messageKey().isEmpty()
                            ? "rts.core.module.healthQuarantined" : status.messageKey();
                } else {
                    level = ModuleHealthLevel.FAILING;
                    reason = "RTS-MOD-007";
                    message = "rts.core.module.healthFailing";
                }
                if (diagnostics != null && newlyQuarantined) {
                    Map<String, String> fields = new LinkedHashMap<>();
                    fields.put("moduleId", id.value());
                    fields.put("state", effectiveState.name());
                    fields.put("level", level.name());
                    fields.put("reason", "RTS-MOD-007");
                    fields.put("failureCount", String.valueOf(failureCount));
                    diagnostics.emit(id.value(), "RTS-MOD-007", "rts.core.module.healthQuarantined", Severity.ERROR,
                            tick, fields);
                }
            } else {
                level = rank(failureLevel) >= rank(checkLevel) ? failureLevel : checkLevel;
                if (level == failureLevel && rank(failureLevel) > 0) {
                    reason = failureReason;
                    message = failureMessage;
                } else {
                    reason = checkReason;
                    message = checkMessage;
                }
                if (level == ModuleHealthLevel.HEALTHY) {
                    reason = "";
                    message = "";
                }
            }
            if (effectiveState != ModuleState.ENABLED) {
                degraded.clear();
                evidence.clear();
            }
            List<String> cappedDegraded = List.copyOf(degraded.subList(0, Math.min(degraded.size(), policy.maxEvidence())));
            List<String> cappedEvidence = List.copyOf(evidence.subList(0, Math.min(evidence.size(), policy.maxEvidence())));
            ModuleHealth previous = current.get(id);
            boolean same = previous != null && previous.version().equals(status.version())
                    && previous.state() == effectiveState && previous.level() == level
                    && previous.reasonCode().equals(reason) && previous.messageKey().equals(message)
                    && previous.missing().equals(status.missing())
                    && previous.degradedCapabilities().equals(cappedDegraded)
                    && previous.evidence().equals(cappedEvidence);
            long revision = same ? previous.revision() : (previous == null ? 1L : previous.revision() + 1L);
            long since = same ? previous.sinceTick() : tick;
            ModuleHealth health = new ModuleHealth(id, status.version(), effectiveState, level, reason, message,
                    status.missing(), cappedDegraded, cappedEvidence, since, tick, revision);
            next.put(id, health);
            if (!same) {
                if (previous != null && previous.level() != ModuleHealthLevel.HEALTHY
                        && level == ModuleHealthLevel.HEALTHY && diagnostics != null) {
                    diagnostics.emit(id.value(), "RTS-MOD-007", "rts.core.module.healthRecovered", Severity.INFO, tick,
                            Map.of("moduleId", id.value(), "state", effectiveState.name(), "level", level.name()));
                }
                if (changes != null) {
                    try {
                        changes.publish(new ModuleHealthChange(id, previous == null ? ModuleHealthLevel.UNKNOWN : previous.level(),
                                level, previous == null ? effectiveState : previous.state(), effectiveState, reason, tick, revision));
                    } catch (RuntimeException ignored) {
                    }
                }
            }
        }
        List<ModuleHealth> result = new ArrayList<>(next.values());
        if (!result.equals(new ArrayList<>(current.values()))) {
            viewRevision++;
            current = next;
        }
        return List.copyOf(result);
    }

    private static int rank(ModuleHealthLevel level) {
        return switch (level) {
            case HEALTHY -> 0;
            case DEGRADED -> 1;
            case FAILING -> 2;
            default -> 3;
        };
    }
    private static String safeCheckId(HealthCheck check) {
        try {
            String id = check.id();
            return id == null ? "unknown" : id.replaceAll("[^A-Za-z0-9_.-]", "_");
        } catch (RuntimeException failure) {
            return "unknown";
        }
    }
    private static ModuleStatus find(List<ModuleStatus> statuses, ModuleId id) {
        for (ModuleStatus status : statuses) if (status != null && id.equals(status.id())) return status;
        return null;
    }
}
