package com.gtnhrts.rts.core.module.health;

import com.gtnhrts.rts.api.core.TaskId;
import com.gtnhrts.rts.api.diag.DiagnosticSink;
import com.gtnhrts.rts.api.diag.Severity;
import com.gtnhrts.rts.api.module.ModuleId;
import com.gtnhrts.rts.api.module.ModuleState;
import com.gtnhrts.rts.core.module.registry.ModuleStatus;
import java.time.Clock;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

/** Sole management facade: health/tick, read-only view, enable/disable requests and retention refresh. */
public final class ModuleManagementService {
    private final ModuleHealthControl control;
    private final ModuleHealthDiagnostics diagnostics;
    private final ModuleHealthMonitor monitor;
    private final ModuleRetentionService retention;
    private final ModuleDisableCoordinator coordinator;
    private final List<HealthCheck> checks = new ArrayList<>();
    private final Map<ModuleId, ModuleRetentionStatus> retentionStatuses = new LinkedHashMap<>();
    private final Set<ModuleId> restartRequired = new LinkedHashSet<>();
    private long viewRevision;
    private long observedAtTick;

    public ModuleManagementService(ModuleHealthControl control, HealthPolicy policy, DiagnosticSink sink, Clock clock,
            PendingWorkProbe probe, PendingWorkQuiescer quiescer, ModuleDataInventory inventory) {
        this.control = Objects.requireNonNull(control, "control");
        Objects.requireNonNull(sink, "sink");
        Objects.requireNonNull(clock, "clock");
        this.diagnostics = new ModuleHealthDiagnostics(sink, clock, policy);
        this.monitor = new ModuleHealthMonitor(control, policy, diagnostics);
        this.retention = new ModuleRetentionService(inventory, diagnostics);
        this.coordinator = new ModuleDisableCoordinator(control, probe, quiescer, diagnostics);
    }

    public synchronized void registerCheck(HealthCheck check) {
        Objects.requireNonNull(check, "check");
        if (check.id() == null || check.id().isBlank()) throw new IllegalArgumentException("check id required");
        for (HealthCheck existing : checks) if (existing.id().equals(check.id())) throw new IllegalArgumentException("duplicate check id");
        checks.add(check);
    }

    public synchronized void onTick(long tick) {
        if (tick < 0) throw new IllegalArgumentException("negative tick");
        if (tick == observedAtTick && !monitor.view().modules().isEmpty()) {
            return;
        }
        ModuleManagementView before = view();
        monitor.evaluate(control.statuses(), checks, tick);
        observedAtTick = tick;
        refreshRevision(before);
    }

    public synchronized ModuleManagementView view() {
        return new ModuleManagementView(viewRevision, monitor.view().modules(),
                new ArrayList<>(retentionStatuses.values()), restartRequired, observedAtTick);
    }

    public synchronized ModuleDisableOutcome requestDisable(ModuleId id, long tick) {
        Objects.requireNonNull(id, "id");
        if (tick < 0) throw new IllegalArgumentException("negative tick");
        ModuleManagementView before = view();
        ModuleDisableOutcome outcome = coordinator.requestDisable(id, tick);
        if (outcome.accepted()) {
            restartRequired.remove(id);
            monitor.evaluate(control.statuses(), checks, tick);
            observedAtTick = Math.max(observedAtTick, tick);
            refreshRevision(before);
        }
        return outcome;
    }

    public synchronized ModuleDisableOutcome requestEnable(ModuleId id, long tick) {
        Objects.requireNonNull(id, "id");
        if (tick < 0) throw new IllegalArgumentException("negative tick");
        ModuleStatus status = null;
        for (ModuleStatus candidate : control.statuses()) if (candidate != null && id.equals(candidate.id())) status = candidate;
        if (status == null) {
            return new ModuleDisableOutcome(id, false, ModuleState.UNAVAILABLE, "RTS-MOD-010", "rts.core.module.unknownModule",
                    List.of(), true, false, tick);
        }
        ModuleState state = status.state();
        if ("core".equals(id.value())) {
            Map<String, String> fields = new LinkedHashMap<>();
            fields.put("moduleId", id.value());
            fields.put("state", state.name());
            fields.put("reason", "RTS-MOD-010");
            diagnostics.emit(id.value(), "RTS-MOD-010", "rts.core.module.coreUndeletable", Severity.WARN, tick, fields);
            return new ModuleDisableOutcome(id, false, state, "RTS-MOD-010", "rts.core.module.coreUndeletable",
                    List.of(), true, false, tick);
        }
        if (state == ModuleState.ENABLED || state == ModuleState.LOADING) {
            return new ModuleDisableOutcome(id, false, state, "RTS-MOD-010", "rts.core.module.alreadyEnabled",
                    List.of(), true, false, tick);
        }
        boolean alreadyRequested = restartRequired.contains(id);
        if (alreadyRequested) {
            return new ModuleDisableOutcome(id, true, state, null, null, List.of(), true, true, tick);
        }
        ModuleManagementView before = view();
        try {
            control.setEnabledConfig(id, true);
        } catch (RuntimeException failure) {
            Map<String, String> fields = new LinkedHashMap<>();
            fields.put("moduleId", id.value());
            fields.put("state", state.name());
            fields.put("reason", "RTS-MOD-006");
            diagnostics.emit(id.value(), "RTS-MOD-006", "rts.core.module.enableConfigFailed", Severity.WARN, tick, fields);
            return new ModuleDisableOutcome(id, false, state, "RTS-MOD-006", "rts.core.module.enableConfigFailed",
                    List.of(), true, false, tick);
        }
        restartRequired.add(id);
        observedAtTick = Math.max(observedAtTick, tick);
        refreshRevision(before);
        return new ModuleDisableOutcome(id, true, state, null, null, List.of(), true, true, tick);
    }

    public synchronized ModuleRetentionStatus refreshRetention(ModuleId id, long tick) {
        Objects.requireNonNull(id, "id");
        if (tick < 0) throw new IllegalArgumentException("negative tick");
        ModuleManagementView before = view();
        ModuleRetentionStatus status = retention.refresh(id, tick);
        retentionStatuses.put(id, status);
        observedAtTick = Math.max(observedAtTick, tick);
        refreshRevision(before);
        return status;
    }

    public synchronized void reportRuntimeFailure(ModuleId id, String code, long tick) {
        Objects.requireNonNull(id, "id");
        if (tick < 0) throw new IllegalArgumentException("negative tick");
        String safeCode = code == null || code.isBlank() ? "RTS-MOD-007" : code;
        ModuleManagementView before = view();
        monitor.reportFailure(id, safeCode, "rts.core.module.runtimeFailure", tick);
        observedAtTick = Math.max(observedAtTick, tick);
        refreshRevision(before);
    }

    /** Revision is derived only from externally visible projection changes. */
    private void refreshRevision(ModuleManagementView before) {
        ModuleManagementView after = view();
        if (!after.health().equals(before.health()) || !after.retention().equals(before.retention())
                || !after.restartRequired().equals(before.restartRequired())
                || after.observedAtTick() != before.observedAtTick()) {
            viewRevision++;
        }
    }

    public synchronized ModuleHealthView healthView() { return monitor.view(); }
}
