package com.gtnhrts.rts.autocore.policy;

public enum TargetMask {
    MACHINE,
    STORAGE,
    BOTH;

    public boolean covers(TargetMask target) {
        if (target == null || target == BOTH) return false;
        return target == this || this == BOTH;
    }
}
