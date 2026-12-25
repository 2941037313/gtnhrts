package com.gtnhrts.rts.archcore.safety;

@FunctionalInterface
public interface BuildScopePort {
    ScopeVerdict check(ScopeRequest request);
}
