package com.gtnhrts.rts.automation.machine;

import com.gtnhrts.rts.api.plan.PlanDiagnostic;
import com.gtnhrts.rts.api.plan.PlanSeverity;
import com.gtnhrts.rts.autocore.machine.MachineDiagnostics;
import java.util.Map;

/** Scan-level diagnostic helpers; all codes and message keys are shared with the pure model. */
public final class MachineStationDiagnostics {

    private MachineStationDiagnostics() {
    }

    public static PlanDiagnostic providerUnavailable(String group, String provider) {
        return MachineDiagnostics.diagnostic(MachineDiagnostics.UNAVAILABLE, PlanSeverity.WARN,
                MachineDiagnostics.PROVIDER_UNAVAILABLE, group,
                Map.of("group", group, "provider", provider));
    }

    public static PlanDiagnostic unknownMachine(String nodeKey, String machineId) {
        return MachineDiagnostics.diagnostic(MachineDiagnostics.UNAVAILABLE, PlanSeverity.WARN,
                MachineDiagnostics.UNKNOWN_MACHINE, nodeKey, Map.of("machineId", machineId));
    }

    public static PlanDiagnostic machineNotClassified(String nodeKey, String blockId) {
        return MachineDiagnostics.diagnostic(MachineDiagnostics.UNAVAILABLE, PlanSeverity.WARN,
                MachineDiagnostics.MACHINE_NOT_CLASSIFIED, nodeKey, Map.of("blockId", blockId));
    }

    public static PlanDiagnostic scopePartial(String scopeKey, int dimension, int radius) {
        return MachineDiagnostics.diagnostic(MachineDiagnostics.UNAVAILABLE, PlanSeverity.WARN,
                MachineDiagnostics.SCOPE_PARTIAL, scopeKey,
                Map.of("dimension", dimension, "radius", radius));
    }

    public static PlanDiagnostic probeFailed(String nodeKey, String failure) {
        return MachineDiagnostics.diagnostic(MachineDiagnostics.UNAVAILABLE, PlanSeverity.WARN,
                MachineDiagnostics.PROBE_FAILED, nodeKey, Map.of("failure", failure));
    }

    public static PlanDiagnostic probeMismatch(String nodeKey, String expected, String observed) {
        return MachineDiagnostics.diagnostic(MachineDiagnostics.UNAVAILABLE, PlanSeverity.WARN,
                MachineDiagnostics.PROBE_MISMATCH, nodeKey,
                Map.of("expected", expected, "observed", observed));
    }

    public static PlanDiagnostic limitExceeded(String nodeKey, int limit, int total) {
        return MachineDiagnostics.diagnostic(MachineDiagnostics.UNAVAILABLE, PlanSeverity.ERROR,
                MachineDiagnostics.LIMIT_EXCEEDED, nodeKey,
                Map.of("limit", limit, "total", total));
    }
}
