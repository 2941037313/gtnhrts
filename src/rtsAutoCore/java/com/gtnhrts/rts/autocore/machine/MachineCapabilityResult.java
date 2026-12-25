package com.gtnhrts.rts.autocore.machine;

import com.gtnhrts.rts.api.machine.Evidence;
import com.gtnhrts.rts.api.machine.MachineCapability;
import com.gtnhrts.rts.api.plan.PlanDiagnostic;
import java.util.List;
import java.util.Objects;

/** Resolved capability, its evidence level and deterministic diagnostics. */
public record MachineCapabilityResult(
        MachineCapability capability,
        Evidence evidence,
        List<PlanDiagnostic> issues) {

    public MachineCapabilityResult {
        Objects.requireNonNull(capability, "capability");
        Objects.requireNonNull(evidence, "evidence");
        if (capability.evidence() != evidence) {
            throw new IllegalArgumentException("capability and result evidence must agree");
        }
        issues = MachineDiagnostics.sorted(Objects.requireNonNull(issues, "issues"));
    }
}
