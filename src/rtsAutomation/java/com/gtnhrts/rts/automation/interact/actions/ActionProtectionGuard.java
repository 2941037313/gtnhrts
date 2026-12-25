package com.gtnhrts.rts.automation.interact.actions;

import com.gtnhrts.rts.api.blueprint.GridPos;
import com.gtnhrts.rts.api.build.ProtectionDecision;
import com.gtnhrts.rts.api.build.ProtectionPolicy;
import com.gtnhrts.rts.api.build.ProtectionVerdict;
import com.gtnhrts.rts.api.world.BlockPos;
import java.util.Optional;

/** Sole protection check adapter; unknown/missing/denied never authorizes a side effect. */
public final class ActionProtectionGuard {
    public record Verdict(String code, String reason, ProtectionDecision decision) {
        public boolean allowed() { return code.isEmpty(); }
    }
    private ActionProtectionGuard() { }

    public static Verdict check(ActionContext context, BlockPos pos, String action, long revision,
            boolean policyRequired) {
        if (context == null || pos == null || action == null || action.isBlank() || revision < 0L) {
            return new Verdict(ActionCodes.PROTECTION_DENIED, "invalid-check", ProtectionDecision.UNKNOWN);
        }
        Optional<ProtectionPolicy> found = context.find(ProtectionPolicy.class);
        if (found.isEmpty()) {
            return policyRequired
                    ? new Verdict(ActionCodes.PROTECTION_DENIED, "policy-missing", ProtectionDecision.UNKNOWN)
                    : new Verdict("", "policy-absent-optional", ProtectionDecision.ALLOW);
        }
        try {
            ProtectionVerdict verdict = found.get().check(new GridPos(pos.x(), pos.y(), pos.z()), action, revision);
            if (verdict == null || verdict.decision() == null) {
                return new Verdict(ActionCodes.PROTECTION_DENIED, "verdict-missing", ProtectionDecision.UNKNOWN);
            }
            if (verdict.decision() != ProtectionDecision.ALLOW) {
                return new Verdict(ActionCodes.PROTECTION_DENIED,
                        verdict.decision() == ProtectionDecision.DENY ? "protection-deny" : "protection-unknown",
                        verdict.decision());
            }
            return new Verdict("", "allowed", ProtectionDecision.ALLOW);
        } catch (RuntimeException unavailable) {
            return new Verdict(ActionCodes.PROTECTION_DENIED, "policy-failed", ProtectionDecision.UNKNOWN);
        }
    }
}
