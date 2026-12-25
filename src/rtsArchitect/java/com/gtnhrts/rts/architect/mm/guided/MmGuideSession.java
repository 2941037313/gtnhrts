package com.gtnhrts.rts.architect.mm.guided;

import com.gtnhrts.rts.api.build.MmGuide;
import java.util.EnumSet;
import java.util.Objects;
import java.util.Set;

/**
 * One in-memory guided attempt. No pause/resume/undo or automatic replay: every native attempt
 * needs explicit APPLY_GUIDE and a fresh read-back. Terminal states require a new session/plan.
 */
public final class MmGuideSession {
    private final MmMapping mapping; private final String ownerId;
    private final EnumSet<MmConfirmation> confirmations=EnumSet.noneOf(MmConfirmation.class);
    private MmGuideState state=MmGuideState.PREPARED;
    private String lastCode="", lastMessageKey="", lastDetail="";
    private MmReadback lastReadback; private MmAcceptanceVerifier.Result lastResult;
    public MmGuideSession(MmMapping mapping,String ownerId) {
        this.mapping=Objects.requireNonNull(mapping,"mapping"); if(!mapping.executable()) throw new IllegalArgumentException("mapping is not executable");
        if(ownerId==null||ownerId.isBlank())throw new IllegalArgumentException("ownerId required"); this.ownerId=ownerId;
    }
    public synchronized MmMapping mapping(){return mapping;} public synchronized String ownerId(){return ownerId;}
    public synchronized MmGuideState state(){return state;} public synchronized MmGuide guide(){return mapping.guide();}
    public synchronized String lastCode(){return lastCode;} public synchronized String lastMessageKey(){return lastMessageKey;}
    public synchronized String lastDetail(){return lastDetail;}
    public synchronized MmReadback lastReadback(){return lastReadback;}
    public synchronized MmAcceptanceVerifier.Result lastResult(){return lastResult;}
    public synchronized Set<MmConfirmation> confirmations(){return Set.copyOf(confirmations);}
    public synchronized boolean isConfirmed(MmConfirmation c){return c!=null&&confirmations.contains(c);}
    public static boolean terminal(MmGuideState s){return s==MmGuideState.ACCEPTED||s==MmGuideState.PARTIAL||s==MmGuideState.INTERRUPTED||s==MmGuideState.UNVERIFIED||s==MmGuideState.BLOCKED||s==MmGuideState.CANCELLED;}
    public synchronized boolean confirm(MmConfirmation c){
        Objects.requireNonNull(c,"confirmation"); if(state!=MmGuideState.PREPARED)return false; confirmations.add(c); return true;
    }
    /** Confirmation is evidence only: required operations must be explicitly listed and confirmed. */
    public synchronized boolean beginNative(Set<MmConfirmation> required,long currentRevision){
        if(state!=MmGuideState.PREPARED)return false;
        if(currentRevision!=mapping.worldRevision()){ blockLocked("RTS-BLD-035","world revision changed before native execution"); return false; }
        if(!confirmations.contains(MmConfirmation.APPLY_GUIDE)){ lastCode="RTS-BLD-032"; lastMessageKey=MmMappingIssue.key(lastCode); lastDetail="APPLY_GUIDE confirmation required"; return false; }
        if(required!=null) for(MmConfirmation c:required) if(c!=null&&!confirmations.contains(c)){ lastCode="RTS-BLD-032"; lastMessageKey=MmMappingIssue.key(lastCode); lastDetail="confirmation required: "+c.name(); return false; }
        state=MmGuideState.AWAITING_NATIVE; lastCode=""; lastMessageKey=""; lastDetail=""; return true;
    }
    public synchronized boolean observeRevision(long currentRevision){
        if(state==MmGuideState.BLOCKED)return false; if(currentRevision!=mapping.worldRevision()){
            if(!terminal(state))blockLocked("RTS-BLD-035","world revision changed; recalculate guide from new revision"); return false;
        } if(lastCode.equals("RTS-BLD-035"))return false; return true;
    }
    public synchronized boolean beginReadback(long currentRevision){
        if(state!=MmGuideState.AWAITING_NATIVE && state!=MmGuideState.INTERRUPTED)return false; if(!observeRevision(currentRevision))return false;
        state=MmGuideState.READBACK; lastDetail=""; return true;
    }
    public synchronized boolean completeReadback(MmReadback readback,MmAcceptanceVerifier.Result result){
        if(state!=MmGuideState.READBACK||readback==null||result==null)return false;
        lastReadback=readback; lastResult=result; lastCode=result.code(); lastMessageKey=result.messageKey(); lastDetail=result.evidence().detail();
        state=switch(result.outcome()){
            case COMPLETE -> MmGuideState.ACCEPTED; case PARTIAL -> MmGuideState.PARTIAL; case NOT_APPLIED -> MmGuideState.PREPARED;
            case INTERRUPTED -> MmGuideState.INTERRUPTED; case UNVERIFIED -> MmGuideState.UNVERIFIED;
        };
        return true;
    }
    public synchronized boolean interrupt(String detail){
        if(terminal(state))return false; state=MmGuideState.INTERRUPTED; lastCode="RTS-BLD-030"; lastMessageKey=MmMappingIssue.key(lastCode);
        lastDetail=detail==null?"":detail; return true;
    }
    public synchronized boolean cancel(){
        if(terminal(state))return false; state=MmGuideState.CANCELLED; lastCode=""; lastMessageKey=""; lastDetail="cancelled; future actions stopped, no rollback"; return true;
    }
    public synchronized boolean block(String code,String detail){
        if(terminal(state))return false; state=MmGuideState.BLOCKED; lastCode=code==null?"RTS-BLD-032":code;
        lastMessageKey=lastCode.isEmpty()?"":MmMappingIssue.key(lastCode); lastDetail=detail==null?"":detail; return true;
    }
    private void blockLocked(String code,String detail){ state=MmGuideState.BLOCKED; lastCode=code; lastMessageKey=MmMappingIssue.key(code); lastDetail=detail; }
}
