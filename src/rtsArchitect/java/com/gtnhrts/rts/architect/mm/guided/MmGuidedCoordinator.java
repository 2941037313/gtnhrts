package com.gtnhrts.rts.architect.mm.guided;

import com.gtnhrts.rts.api.core.CancelToken;
import java.util.EnumSet;
import java.util.Objects;
import java.util.Set;

/**
 * Glue only: maps, acquires the MM_GUIDE owner, records explicit confirmations, then delegates to
 * the in-memory session. It never calls MM internals, writes NBT or injects input.
 */
public final class MmGuidedCoordinator {
    public record Preparation(MmMapping mapping,MmGuideSession session,MmConflictGuard.Decision ownership,Set<MmConfirmation> recordedConfirmations){
        public Preparation{Objects.requireNonNull(mapping,"mapping");if(ownership==null)ownership=new MmConflictGuard.Decision(true,"","","",null);recordedConfirmations=Set.copyOf(recordedConfirmations==null?Set.of():recordedConfirmations);}
        public boolean executable(){return mapping.executable()&&session!=null&&ownership.allowed();}
    }
    private final MmConflictGuard guard;
    public MmGuidedCoordinator(MmConflictGuard guard){this.guard=Objects.requireNonNull(guard,"guard");}
    public Preparation prepare(MmPlanMapper.Request request,String ownerRef,Set<MmConfirmation> confirmed,boolean replaceOwnerConfirmed,CancelToken token){
        Objects.requireNonNull(request,"request"); MmMapping mapping=MmPlanMapper.map(request,token);
        Set<MmConfirmation> given=confirmed==null?Set.of():Set.copyOf(confirmed);
        if(!mapping.executable())return new Preparation(mapping,null,null,given);
        MmConflictGuard.Decision owned=guard.acquire(mapping.planId(),mapping.planHash(),MmConflictGuard.Owner.MM_GUIDE,ownerRef,mapping.worldRevision(),replaceOwnerConfirmed||given.contains(MmConfirmation.REPLACE_OWNER));
        if(!owned.allowed())return new Preparation(mapping.withIssue("RTS-BLD-032","plan owner conflict: "+owned.detail()),null,owned,given);
        MmGuideSession session=new MmGuideSession(mapping,ownerRef);
        for(MmConfirmation c:given)session.confirm(c);
        return new Preparation(mapping,session,owned,given);
    }
    public boolean beginNative(Preparation preparation,Set<MmConfirmation> required,long currentRevision){
        Objects.requireNonNull(preparation); if(preparation.session()==null)return false;
        MmConflictGuard.Decision ownership=guard.check(preparation.mapping().planId(),preparation.mapping().planHash(),MmConflictGuard.Owner.MM_GUIDE,preparation.session().ownerId());
        if(!ownership.allowed()){preparation.session().block("RTS-BLD-032","owner conflict before native execution");return false;}
        return preparation.session().beginNative(required,currentRevision);
    }
    public boolean beginReadback(Preparation preparation,long currentRevision){
        Objects.requireNonNull(preparation); return preparation.session()!=null&&preparation.session().beginReadback(currentRevision);
    }
    public boolean interrupt(Preparation preparation,MmInterruptPolicy.Trigger trigger){
        Objects.requireNonNull(preparation); if(preparation.session()==null)return false; MmInterruptPolicy.Decision d=MmInterruptPolicy.decide(trigger);
        if(d.state()==MmGuideState.CANCELLED)return preparation.session().cancel();
        if(d.state()==MmGuideState.BLOCKED)return preparation.session().block(d.code(),d.detail());
        return preparation.session().interrupt(d.detail());
    }
    public boolean release(Preparation preparation){
        Objects.requireNonNull(preparation); if(preparation.session()==null)return false;
        return guard.release(preparation.mapping().planId(),preparation.mapping().planHash(),MmConflictGuard.Owner.MM_GUIDE,preparation.session().ownerId());
    }
}
