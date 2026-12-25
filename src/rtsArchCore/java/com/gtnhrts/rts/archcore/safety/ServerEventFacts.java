package com.gtnhrts.rts.archcore.safety;

import com.gtnhrts.rts.api.blueprint.GridPos;
import com.gtnhrts.rts.api.build.ProtectionDecision;
import com.gtnhrts.rts.api.build.ProtectionSource;
import com.gtnhrts.rts.api.build.ProtectionVerdict;

/** No registered event is ALLOW; provider fault is UNKNOWN. */
public record ServerEventFacts(boolean healthy, boolean protectedAtTarget) implements ProtectionSourceProvider {
    public static ServerEventFacts none() { return new ServerEventFacts(true,false); }
    public static ServerEventFacts fault() { return new ServerEventFacts(false,false); }
    public static ServerEventFacts active() { return new ServerEventFacts(true,true); }
    @Override public ProtectionVerdict check(GridPos pos, SafetyAction action, long revision) {
        if (!healthy) return new ProtectionVerdict(ProtectionDecision.UNKNOWN, ProtectionSource.SERVER_EVENT, "server event provider fault");
        return new ProtectionVerdict(protectedAtTarget ? ProtectionDecision.DENY : ProtectionDecision.ALLOW, ProtectionSource.SERVER_EVENT,
                protectedAtTarget ? "server event protection" : "no server event");
    }
}
