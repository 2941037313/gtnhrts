package com.gtnhrts.rts.autocore.production.lp;

/** Pure environment gate. Unknown/missing facts never enable order creation. */
public final class LpEnvGate {
    public static final String TABLE_UNAVAILABLE = "RTS-EXEC-021";
    public record EnvFacts(boolean lpLoaded, boolean sourceDrawer, boolean ordinarySolid,
            boolean workspaceAllowed, boolean connectedSupplyPipe, boolean requestTableLoaded) {
        public boolean allTrue() {
            return lpLoaded && sourceDrawer && ordinarySolid && workspaceAllowed && connectedSupplyPipe && requestTableLoaded;
        }
    }
    public record Decision(boolean allowed, String code) { }
    public Decision evaluate(EnvFacts facts) {
        return facts != null && facts.allTrue() ? new Decision(true, null) : new Decision(false, TABLE_UNAVAILABLE);
    }
}
