package com.gtnhrts.rts.architect.mm.nativeplan;

import com.gtnhrts.rts.api.blueprint.GridPos;
import com.gtnhrts.rts.architect.mm.guided.MmAcceptanceOutcome;
import java.util.List;
import java.util.Objects;

/** Read-back-only result. Native "complete"/plan/link messages are not inputs and can never set COMPLETE. */
public record MmNativeResult(String planId, String planHash, MmNativePhase phase, MmAcceptanceOutcome outcome,
        List<GridPos> matched, List<GridPos> remaining, List<GridPos> unknown, String code, String messageKey, String evidence) {
    public MmNativeResult {
        Objects.requireNonNull(planId); Objects.requireNonNull(planHash); Objects.requireNonNull(phase); Objects.requireNonNull(outcome);
        matched=List.copyOf(matched); remaining=List.copyOf(remaining); unknown=List.copyOf(unknown);
        code=code==null?"":code; messageKey=messageKey==null?"":messageKey; evidence=evidence==null?"":evidence;
    }
    public boolean complete(){return phase==MmNativePhase.COMPLETE&&outcome==MmAcceptanceOutcome.COMPLETE&&remaining.isEmpty()&&unknown.isEmpty()&&!matched.isEmpty();}
    public static MmNativeResult from(MmNativePlan plan,MmNativeReadback readback){
        Objects.requireNonNull(plan);Objects.requireNonNull(readback);
        MmAcceptanceOutcome outcome=readback.outcome(); boolean mismatch=readback.contentMismatch(); MmNativePhase phase=switch(outcome){
            case COMPLETE -> MmNativePhase.COMPLETE;
            case PARTIAL -> mismatch?MmNativePhase.UNVERIFIED:MmNativePhase.PARTIAL;
            case INTERRUPTED -> readback.matched().isEmpty()?MmNativePhase.UNVERIFIED:MmNativePhase.PARTIAL;
            case NOT_APPLIED, UNVERIFIED -> MmNativePhase.UNVERIFIED;
        };
        String code=outcome==MmAcceptanceOutcome.COMPLETE?"":(mismatch&&outcome==MmAcceptanceOutcome.PARTIAL?"RTS-BLD-031":(readback.code().isEmpty()?"RTS-BLD-031":readback.code()));
        String messageKey=code.isEmpty()?"":(readback.messageKey().isEmpty()?MmDegradeReason.READBACK_UNVERIFIED.messageKey():readback.messageKey());
        String evidence=readback.acceptance().evidence().toString()+"|"+readback.evidence();
        return new MmNativeResult(plan.planId(),plan.planHash(),phase,outcome,readback.matched(),readback.remaining(),readback.unknown(),code,messageKey,evidence);
    }
    /** Decision/result only: phase DEGRADED or BLOCKED; never starts RTS/manual work or rolls back. */
    public static MmNativeResult degraded(MmNativePlan plan,MmDegradeDecision decision){
        Objects.requireNonNull(plan);Objects.requireNonNull(decision);
        MmNativePhase phase=decision.blocked()?MmNativePhase.BLOCKED:MmNativePhase.DEGRADED;
        return new MmNativeResult(plan.planId(),plan.planHash(),phase,MmAcceptanceOutcome.UNVERIFIED,List.of(),List.of(),List.of(),decision.code(),decision.messageKey(),decision.evidence().toString());
    }
}
