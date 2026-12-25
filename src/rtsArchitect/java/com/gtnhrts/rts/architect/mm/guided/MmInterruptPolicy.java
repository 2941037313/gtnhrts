package com.gtnhrts.rts.architect.mm.guided;

import java.util.Objects;

/** Interruption never grants a retry/replay; the player must explicitly confirm a new plan. */
public final class MmInterruptPolicy {
    public enum Trigger { ENERGY_LOST, RELEASED, DISCONNECTED, OUT_OF_RANGE, CANCELLED, UNKNOWN }
    public record Decision(MmGuideState state, String code, String messageKey, String detail,
            boolean replayAllowed, boolean requiresNewPlanConfirmation) {
        public Decision { Objects.requireNonNull(state); code=code==null?"":code; messageKey=messageKey==null?"":messageKey; detail=detail==null?"":detail;
            if(replayAllowed)throw new IllegalArgumentException("automatic replay is forbidden"); }
    }
    private MmInterruptPolicy(){}
    public static Decision decide(Trigger trigger){
        if(trigger==null)trigger=Trigger.UNKNOWN;
        return switch(trigger){
            case ENERGY_LOST, RELEASED, DISCONNECTED, OUT_OF_RANGE -> new Decision(MmGuideState.INTERRUPTED,"RTS-BLD-030",MmMappingIssue.key("RTS-BLD-030"),
                    "native guidance interrupted: "+trigger.name()+"; read back world for completed/remaining",false,true);
            case CANCELLED -> new Decision(MmGuideState.CANCELLED,"","","guidance cancelled; already occurred effects require read-back; no rollback",false,true);
            case UNKNOWN -> new Decision(MmGuideState.BLOCKED,"RTS-BLD-032",MmMappingIssue.key("RTS-BLD-032"),
                    "unknown interruption/conflict; stop issuing guidance",false,true);
        };
    }
}
