package com.gtnhrts.rts.api.build;

/** Protection verdict; priority when combining sources is {@code DENY > UNKNOWN > ALLOW}. */
public enum ProtectionDecision {
    ALLOW,
    DENY,
    UNKNOWN
}
