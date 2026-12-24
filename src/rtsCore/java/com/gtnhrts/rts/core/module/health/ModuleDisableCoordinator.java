package com.gtnhrts.rts.core.module.health;

import com.gtnhrts.rts.api.core.TaskId;
import com.gtnhrts.rts.api.diag.Severity;
import com.gtnhrts.rts.api.module.ModuleId;
import com.gtnhrts.rts.api.module.ModuleState;
import com.gtnhrts.rts.core.module.lifecycle.DisableReason;
import com.gtnhrts.rts.core.module.registry.ModuleStatus;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/** Coordinates pending-work probe/quiesce before delegating the actual lifecycle transition to P008. */
public final class ModuleDisableCoordinator {
    private final ModuleHealthControl control;
    private final PendingWorkProbe probe;
    private final PendingWorkQuiescer quiescer;
    private final ModuleHealthDiagnostics diagnostics;

    public ModuleDisableCoordinator(ModuleHealthControl control, PendingWorkProbe probe,
            PendingWorkQuiescer quiescer, ModuleHealthDiagnostics diagnostics) {
        this.control = Objects.requireNonNull(control, "control");
        this.probe = Objects.requireNonNull(probe, "probe");
        this.quiescer = Objects.requireNonNull(quiescer, "quiescer");
        this.diagnostics = diagnostics;
    }

    private static ModuleState stateOf(List<ModuleStatus> statuses, ModuleId id, ModuleState fallback) {
        if (statuses != null) for (ModuleStatus status : statuses) {
            if (status != null && id.equals(status.id())) return status.state();
        }
        return fallback;
    }

    private ModuleDisableOutcome reject(ModuleId id, ModuleState state, String code, String messageKey,
            String detail, List<TaskId> attention, long tick, boolean emit) {
        if (emit && diagnostics != null) {
            Map<String, String> fields = new LinkedHashMap<>();
            fields.put("moduleId", id.value());
            fields.put("state", state.name());
            fields.put("reason", code);
            fields.put("attentionCount", String.valueOf(attention.size()));
            diagnostics.emit(id.value(), code, messageKey, Severity.WARN, tick, fields);
        }
        return new ModuleDisableOutcome(id, false, state, code, messageKey, attention, true, false, tick);
    }

    public ModuleDisableOutcome requestDisable(ModuleId id, long tick) {
        Objects.requireNonNull(id, "id");
        if (tick < 0) throw new IllegalArgumentException("negative tick");
        ModuleState state = stateOf(control.statuses(), id, ModuleState.UNAVAILABLE);
        if ("core".equals(id.value())) {
            return reject(id, state, "RTS-MOD-010", "rts.core.module.coreUndeletable", "core", List.of(), tick, true);
        }
        if (state == ModuleState.DISABLED) {
            return new ModuleDisableOutcome(id, true, state, null, null, List.of(), true, false, tick);
        }
        if (state != ModuleState.ENABLED) {
            return reject(id, state, "RTS-MOD-010", "rts.core.module.disableNotAllowed", "not-enabled", List.of(), tick, true);
        }
        PendingWork observed;
        try {
            observed = probe.read(id, tick);
            if (observed == null) throw new NullPointerException("probe returned null");
        } catch (Throwable failure) {
            return reject(id, state, "RTS-MOD-009", "rts.core.module.pendingProbeFailed", "probe", List.of(), tick, true);
        }
        List<TaskId> attention = List.of();
        if (observed.hasAny()) {
            PendingWorkQuiescer.QuiesceResult result;
            try {
                result = quiescer.quiesce(id, observed, tick);
                if (result == null) throw new NullPointerException("quiescer returned null");
            } catch (Throwable failure) {
                return reject(id, state, "RTS-MOD-009", "rts.core.module.quiesceFailed", "quiesce", List.of(), tick, true);
            }
            attention = result.attentionTasks();
            PendingWork remaining = result.remaining();
            if (remaining.hasInFlight() || remaining.hasUnsafeUiState()
                    || (remaining.nonTerminalTasks() > 0 && attention.isEmpty())) {
                return reject(id, state, "RTS-MOD-009", "rts.core.module.pendingUnconfirmed", "remaining", attention, tick, true);
            }
        }
        try {
            control.disable(id, DisableReason.USER);
        } catch (RuntimeException failure) {
            return reject(id, state, "RTS-MOD-010", "rts.core.module.disableDenied", "control", attention, tick, true);
        }
        ModuleState after = stateOf(control.statuses(), id, state);
        boolean needsAttention = !attention.isEmpty();
        String code = needsAttention ? "RTS-MOD-009" : null;
        String messageKey = needsAttention ? "rts.core.module.disabledWithAttention" : null;
        if (needsAttention && diagnostics != null) {
            Map<String, String> fields = new LinkedHashMap<>();
            fields.put("moduleId", id.value());
            fields.put("state", after.name());
            fields.put("reason", code);
            fields.put("attentionCount", String.valueOf(attention.size()));
            diagnostics.emit(id.value(), code, messageKey, Severity.WARN, tick, fields);
        }
        return new ModuleDisableOutcome(id, true, after, code, messageKey, attention, true, false, tick);
    }
}
