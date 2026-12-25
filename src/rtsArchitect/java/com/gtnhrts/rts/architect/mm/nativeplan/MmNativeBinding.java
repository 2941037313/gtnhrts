package com.gtnhrts.rts.architect.mm.nativeplan;

import java.util.HashMap;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;

/**
 * In-memory single-owner bindings keyed by planHash. Not persistent and not shared automatically
 * with P089/P090/P101; the same instance must be injected into every execution gate.
 */
public final class MmNativeBinding {
    public enum Owner { RTS_NATIVE, MM_GUIDED, MM_NATIVE, MANUAL }
    public record Lease(String planId,String planHash,Owner owner,String ownerRef,long worldRevision,long tick,long validUntilTick){
        public Lease{Objects.requireNonNull(planId);Objects.requireNonNull(planHash);Objects.requireNonNull(owner);Objects.requireNonNull(ownerRef);
            if(planId.isEmpty()||planHash.isEmpty()||ownerRef.isBlank()||worldRevision<0||tick<0||validUntilTick<tick)throw new IllegalArgumentException("invalid native binding lease");}
        public boolean covers(long revision,long currentTick){return revision==worldRevision&&currentTick<=validUntilTick;}
    }
    public record Decision(boolean allowed,String code,String messageKey,String detail,Lease lease){
        public Decision{code=code==null?"":code;messageKey=messageKey==null?"":messageKey;detail=detail==null?"":detail;}
        public static Decision yes(Lease l){return new Decision(true,"","","",l);}
        public static Decision no(String code,Lease l,String detail){String key=code.equals("RTS-BLD-035")?MmDegradeReason.PLAN_STALE.messageKey():MmDegradeReason.CONFLICT.messageKey();return new Decision(false,code,key,detail,l);}
    }
    private final Map<String,Lease> byPlanHash=new HashMap<>();
    public synchronized Decision acquire(String planId,String planHash,Owner owner,String ownerRef,long worldRevision,long tick,long validUntilTick,MmNativeConfirmations confirmations){
        Lease fresh=new Lease(planId,planHash,owner,ownerRef,worldRevision,tick,validUntilTick);
        Lease old=byPlanHash.get(planHash);
        if(old==null){byPlanHash.put(planHash,fresh);return Decision.yes(fresh);}
        boolean identical=old.planId().equals(planId)&&old.owner()==owner&&old.ownerRef().equals(ownerRef);
        if(identical){
            if(worldRevision<old.worldRevision())return Decision.no("RTS-BLD-035",old,"binding is for a newer world revision");
            byPlanHash.put(planHash,fresh);return Decision.yes(fresh);
        }
        boolean replace=confirmations!=null&&confirmations.isConfirmed(MmNativeConfirmations.Kind.REPLACE_OWNER,worldRevision);
        if(!replace||worldRevision<=old.worldRevision())return Decision.no("RTS-BLD-032",old,"planHash is owned by "+old.owner()+"/"+old.ownerRef()+"; REPLACE_OWNER confirmation and a strictly newer revision are required");
        byPlanHash.put(planHash,fresh);return Decision.yes(fresh);
    }
    public synchronized Decision check(String planId,String planHash,Owner owner,String ownerRef,long worldRevision,long tick){
        Lease old=byPlanHash.get(planHash); if(old==null)return Decision.yes(null);
        if(!old.planId().equals(planId)||old.owner()!=owner||!old.ownerRef().equals(ownerRef))
            return Decision.no("RTS-BLD-032",old,"another owner is active for this planHash");
        if(tick>old.validUntilTick())return Decision.no("RTS-BLD-032",old,"owner binding expired");
        if(old.worldRevision()!=worldRevision)return Decision.no("RTS-BLD-035",old,"owner binding belongs to another world revision");
        return Decision.yes(old);
    }
    public synchronized boolean release(String planId,String planHash,Owner owner,String ownerRef){
        Lease old=byPlanHash.get(planHash);
        if(old==null||!old.planId().equals(planId)||old.owner()!=owner||!old.ownerRef().equals(ownerRef))return false;
        byPlanHash.remove(planHash);return true;
    }
    public synchronized Optional<Lease> lease(String planHash){return Optional.ofNullable(byPlanHash.get(Objects.requireNonNull(planHash)));}
    public synchronized boolean hasActiveOwner(String planHash){return byPlanHash.containsKey(planHash);}
}
