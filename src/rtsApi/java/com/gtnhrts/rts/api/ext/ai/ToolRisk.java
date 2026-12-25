package com.gtnhrts.rts.api.ext.ai;
public enum ToolRisk {
    READ_ONLY, CONTROL, MUTATING, DESTRUCTIVE;
    public boolean requiresApproval() { return this == MUTATING || this == DESTRUCTIVE; }
}
