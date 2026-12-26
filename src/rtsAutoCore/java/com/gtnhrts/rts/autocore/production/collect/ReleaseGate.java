package com.gtnhrts.rts.autocore.production.collect;

import com.gtnhrts.rts.api.plan.OutputDisposition;
import com.gtnhrts.rts.api.plan.OutputPolicy;
import com.gtnhrts.rts.api.plan.TailingsDisposition;
import com.gtnhrts.rts.api.recipe.OutputRole;
import com.gtnhrts.rts.api.recipe.OutputSpec;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.Set;

/** Pure P067 release gate: no release until outputs, tailings, ports and ownership are settled. */
public final class ReleaseGate {
    public static final String UNCONFIRMED = "RTS-EXEC-008";
    public static final String PARTIAL = "RTS-EXEC-009";
    public static final String STALE = "RTS-EXEC-010";
    public static final String OUTPUT_INCOMPLETE = "RTS-EXEC-011";
    public static final String OWNERSHIP_AMBIGUOUS = "RTS-EXEC-012";
    public static final String TAILINGS_UNRESOLVED = "RTS-EXEC-013";
    public static final String PORT_BUSY = "RTS-EXEC-006";

    public record Input(CollectionPlan plan, OutputPolicy policy, boolean machineStopped, boolean tailingsResolved,
            boolean catalystReturned, boolean outputReadbackConfirmed, boolean outputPortsEmpty,
            boolean outputBlockedByInventory, boolean sharedGroupReady, Set<String> explicitLeaveConfirmed,
            int localTopUpsUsed, int orderReplansUsed) {
        public Input {
            Objects.requireNonNull(plan, "plan");
            Objects.requireNonNull(policy, "policy");
            explicitLeaveConfirmed = Set.copyOf(Objects.requireNonNull(explicitLeaveConfirmed,
                    "explicitLeaveConfirmed"));
            for (String key : explicitLeaveConfirmed) {
                if (key == null || key.isBlank()) throw new IllegalArgumentException("explicit leave key");
            }
            if (localTopUpsUsed < 0 || orderReplansUsed < 0) {
                throw new IllegalArgumentException("recovery counters must be >= 0");
            }
        }
    }

    public record Decision(boolean canRelease, String blockerCode, String recoveryAction, int localTopUpsRemaining,
            int orderReplansRemaining, List<String> pendingKeys) {
        public Decision {
            Objects.requireNonNull(blockerCode, "blockerCode");
            Objects.requireNonNull(recoveryAction, "recoveryAction");
            pendingKeys = List.copyOf(Objects.requireNonNull(pendingKeys, "pendingKeys"));
            if (canRelease && (!blockerCode.isEmpty() || !pendingKeys.isEmpty())) {
                throw new IllegalArgumentException("released decision cannot carry blocker or pending keys");
            }
            if (localTopUpsRemaining < 0 || orderReplansRemaining < 0) {
                throw new IllegalArgumentException("remaining counters must be >= 0");
            }
        }
    }

    private ReleaseGate() {
    }

    /** Explicit standard default; C05 record deliberately has no default factory. */
    public static OutputPolicy defaultPolicy() {
        return new OutputPolicy(OutputDisposition.COLLECT_AND_COUNT, OutputDisposition.COLLECT_AND_COUNT,
                OutputDisposition.COLLECT_OBSERVED, TailingsDisposition.RETURN_TO_SOURCE, true, 8, 10);
    }

    public static Decision evaluate(Input input) {
        Objects.requireNonNull(input, "input");
        CollectionPlan plan = input.plan();
        OutputPolicy policy = input.policy();
        int localRemaining = Math.max(0, policy.maxLocalTopUps() - input.localTopUpsUsed());
        int orderRemaining = Math.max(0, policy.maxOrderReplans() - input.orderReplansUsed());
        List<String> pending = new ArrayList<>();
        boolean missingPrimaryChance = false;
        boolean missingOther = false;
        boolean stale = false;
        OutputClassifier.Classification classification = plan.classification();
        for (OutputSpec spec : plan.outputs()) {
            String key = OutputClassifier.key(spec);
            if (classification.chancedExtras().contains(spec)) {
                if (policy.chancedExtras() == OutputDisposition.LEAVE_EXPLICIT
                        && !input.explicitLeaveConfirmed().contains(key)) {
                    pending.add(key);
                    missingOther = true;
                }
                continue;
            }
            int expected = plan.expectedFor(key);
            int received = plan.receivedFor(key);
            if (received > expected) {
                stale = true;
                continue;
            }
            if (received >= expected) continue;
            OutputDisposition disposition = spec.role() == OutputRole.PRIMARY ? policy.main()
                    : policy.guaranteedExtras();
            if (disposition == OutputDisposition.LEAVE_EXPLICIT && input.explicitLeaveConfirmed().contains(key)) {
                continue;
            }
            pending.add(key);
            if (spec.role() == OutputRole.PRIMARY && !spec.guaranteed()) missingPrimaryChance = true;
            else missingOther = true;
        }
        if (stale) {
            return new Decision(false, STALE, "STALE", localRemaining, orderRemaining, pending);
        }
        if (!pending.isEmpty()) {
            String action;
            if (localRemaining > 0) action = "LOCAL_TOPUP";
            else if (orderRemaining > 0) action = "ORDER_REPLAN";
            else action = "BLOCKED";
            String code = missingPrimaryChance && !missingOther && localRemaining > 0 ? PARTIAL
                    : OUTPUT_INCOMPLETE;
            return new Decision(false, code, action, localRemaining, orderRemaining, pending);
        }
        if (!input.machineStopped()) {
            return new Decision(false, OUTPUT_INCOMPLETE, "WAIT_STOP", localRemaining, orderRemaining, List.of());
        }
        if (!input.tailingsResolved() || !input.catalystReturned()) {
            return new Decision(false, TAILINGS_UNRESOLVED, "TAILINGS", localRemaining, orderRemaining, List.of());
        }
        if (!input.outputReadbackConfirmed()) {
            return new Decision(false, UNCONFIRMED, "READBACK", localRemaining, orderRemaining, List.of());
        }
        if (input.outputBlockedByInventory()) {
            return new Decision(false, OUTPUT_INCOMPLETE, "INVENTORY", localRemaining, orderRemaining, List.of());
        }
        if (policy.releaseRequiresEmptyPorts() && !input.outputPortsEmpty()) {
            return new Decision(false, TAILINGS_UNRESOLVED, "DRAIN_PORTS", localRemaining, orderRemaining, List.of());
        }
        if (!input.sharedGroupReady()) {
            return new Decision(false, OWNERSHIP_AMBIGUOUS, "SHARED_OUTPUT", localRemaining, orderRemaining,
                    List.of());
        }
        return new Decision(true, "", "RELEASE", localRemaining, orderRemaining, List.of());
    }
}
