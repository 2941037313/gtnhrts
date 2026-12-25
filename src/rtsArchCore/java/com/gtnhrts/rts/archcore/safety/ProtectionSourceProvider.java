package com.gtnhrts.rts.archcore.safety;

import com.gtnhrts.rts.api.blueprint.GridPos;
import com.gtnhrts.rts.api.build.ProtectionVerdict;

/** Read-only one-source protection adapter (P047 passive/claim/line rules, server facts, spawn). */
@FunctionalInterface
public interface ProtectionSourceProvider {
    ProtectionVerdict check(GridPos pos, SafetyAction action, long revision);
}
