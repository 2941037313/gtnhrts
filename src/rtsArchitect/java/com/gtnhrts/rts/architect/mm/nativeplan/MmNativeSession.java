package com.gtnhrts.rts.architect.mm.nativeplan;

import java.util.EnumSet;
import java.util.Objects;
import java.util.Set;

/**
 * In-memory native attempt phase machine. No persistence, pause/resume/undo, automatic replay,
 * rollback or task creation. A native completion message is never an input to this state machine.
 */
public final class MmNativeSession {
    private final MmNativePlan plan; private final MmNativeBinding binding; private final String ownerRef;
    private MmNativeConfirmations confirmations;
    private MmNativePhase phase=MmNativePhase.PREPARED;
    private String lastCode="",lastMessageKey="",lastDetail="";
    private MmNativeResult lastResult; private MmDegradeDecision lastDegradeDecision;
    public MmNativeSession(MmNativePlan plan,MmNativeBinding binding,String ownerRef,MmNativeConfirmations confirmations){
        this.plan=Objects.requireNonNull(plan,"plan");this.binding=Objects.requireNonNull(binding,"binding");
        if(ownerRef==null||ownerRef.isBlank())throw new IllegalArgumentException("ownerRef required");
        this.ownerRef=ownerRef;this.confirmations=confirmations==null?MmNativeConfirmations.none():confirmations;
    }
    public synchronized MmNativePlan plan(){return plan;} public synchronized MmNativePhase phase(){return phase;}
    public synchronized MmNativeConfirmations confirmations(){return confirmations;} public synchronized String ownerRef(){return ownerRef;}
    public synchronized String lastCode(){return lastCode;} public synchronized String lastMessageKey(){return lastMessageKey;} public synchronized String lastDetail(){return lastDetail;}
    public synchronized MmNativeResult lastResult(){return lastResult;} public synchronized MmDegradeDecision lastDegradeDecision(){return lastDegradeDecision;}
    public static boolean terminal(MmNativePhase p){return p==MmNativePhase.DEGRADED||p==MmNativePhase.COMPLETE||p==MmNativePhase.PARTIAL||p==MmNativePhase.UNVERIFIED||p==MmNativePhase.BLOCKED;}
    public synchronized boolean beginGuided(long currentRevision){
        if(phase!=MmNativePhase.PREPARED)return false; if(currentRevision!=plan.worldRevision())return block("RTS-BLD-035","world revision changed before guidance");
        phase=MmNativePhase.GUIDED; return clear();
    }
    /** Records an explicit user/UI confirmation for this plan's current revision before native start. */
    public synchronized boolean confirm(MmNativeConfirmations.Kind kind,long tick,String source){
        if(phase!=MmNativePhase.PREPARED&&phase!=MmNativePhase.GUIDED)return false;
        try{confirmations=confirmations.confirm(kind,tick,plan.worldRevision(),source);return true;}catch(IllegalArgumentException invalid){return false;}
    }
    /** required must name every mutating capability the caller intends to use; missing confirmation stays blocked at 032. */
    public synchronized boolean beginNative(long currentRevision,long tick,long validUntilTick,Set<MmNativeConfirmations.Kind> required){
        if(phase!=MmNativePhase.PREPARED&&phase!=MmNativePhase.GUIDED)return false;
        if(currentRevision!=plan.worldRevision())return block("RTS-BLD-035","world revision changed before native execution");
        Set<MmNativeConfirmations.Kind> req=EnumSet.noneOf(MmNativeConfirmations.Kind.class);if(required!=null)req.addAll(required);
        for(MmNativeConfirmations.Kind kind:req)if(!confirmations.isConfirmed(kind,currentRevision)){
            lastCode="RTS-BLD-032";lastMessageKey=MmDegradeReason.CONFIRMATION_REQUIRED.messageKey();lastDetail="confirmation required: "+kind.name();return false;
        }
        MmNativeBinding.Decision decision=binding.acquire(plan.planId(),plan.planHash(),MmNativeBinding.Owner.MM_NATIVE,ownerRef,currentRevision,tick,validUntilTick,confirmations);
        if(!decision.allowed())return block(decision.code(),decision.detail());
        for(MmNativeConfirmations.Kind kind:req)confirmations=confirmations.consume(kind,currentRevision);
        if(confirmations.isConfirmed(MmNativeConfirmations.Kind.REPLACE_OWNER,currentRevision))confirmations=confirmations.consume(MmNativeConfirmations.Kind.REPLACE_OWNER,currentRevision);
        phase=MmNativePhase.NATIVE_RUNNING;return clear();
    }
    public synchronized boolean beginReadback(long currentRevision){
        if(phase!=MmNativePhase.NATIVE_RUNNING)return false; if(currentRevision!=plan.worldRevision())return block("RTS-BLD-035","world revision changed before readback");
        phase=MmNativePhase.READBACK;return clear();
    }
    public synchronized boolean checkBinding(long currentRevision,long tick){
        MmNativeBinding.Owner owner=phase==MmNativePhase.GUIDED?MmNativeBinding.Owner.MM_GUIDED:(phase==MmNativePhase.NATIVE_RUNNING||phase==MmNativePhase.READBACK?MmNativeBinding.Owner.MM_NATIVE:null);
        if(owner==null)return true; MmNativeBinding.Decision decision=binding.check(plan.planId(),plan.planHash(),owner,ownerRef,currentRevision,tick);
        if(!decision.allowed())return block(decision.code(),decision.detail()); return true;
    }
    public synchronized boolean completeReadback(MmNativeResult result){
        if(phase!=MmNativePhase.READBACK||result==null)return false; if(!plan.planId().equals(result.planId())||!plan.planHash().equals(result.planHash()))return false;
        lastResult=result;phase=result.phase();lastCode=result.code();lastMessageKey=result.messageKey();lastDetail=result.evidence();return true;
    }
    /** Decision only; no RTS/manual task is started and no world action is rolled back/replayed. */
    public synchronized boolean degrade(MmDegradeDecision decision){
        Objects.requireNonNull(decision);if(phase==MmNativePhase.COMPLETE)return false;
        lastDegradeDecision=decision;phase=decision.blocked()?MmNativePhase.BLOCKED:MmNativePhase.DEGRADED;lastCode=decision.code();lastMessageKey=decision.messageKey();lastDetail=decision.detail();return true;
    }
    public synchronized boolean interrupt(String detail){
        if(terminal(phase))return false; lastResult=null;phase=MmNativePhase.UNVERIFIED;lastCode="RTS-BLD-030";lastMessageKey=MmDegradeReason.INTERRUPTED.messageKey();lastDetail=detail==null?"":detail;return true;
    }
    private boolean block(String code,String detail){phase=MmNativePhase.BLOCKED;lastCode=code==null?"RTS-BLD-032":code;lastMessageKey=listMessage(lastCode);lastDetail=detail==null?"":detail;return false;}
    private boolean clear(){lastCode="";lastMessageKey="";lastDetail="";return true;}
    private static String listMessage(String code){
        for(MmDegradeReason r:MmDegradeReason.values())if(r.code().equals(code))return r.messageKey();
        return MmDegradeReason.GUIDE_INVALID.messageKey();
    }
}
