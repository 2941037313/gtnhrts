package com.gtnhrts.rts.architect.mm.guided;

import java.util.HashMap;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;

/** Single owner per (planId,planHash). Switching owner needs REPLACE_OWNER and a strictly newer revision. */
public final class MmConflictGuard {
    public enum Owner { RTS_NATIVE, MM_GUIDE, MANUAL }
    public record Key(String planId,String planHash){public Key{Objects.requireNonNull(planId);Objects.requireNonNull(planHash);}}
    public record Holder(String planId,String planHash,Owner owner,String ownerRef,long revision){
        public Holder{Objects.requireNonNull(owner);Objects.requireNonNull(ownerRef);if(revision<0)throw new IllegalArgumentException("revision");}
    }
    public record Decision(boolean allowed,String code,String messageKey,String detail,Holder holder){
        public Decision{code=code==null?"":code;messageKey=messageKey==null?"":messageKey;detail=detail==null?"":detail;}
        public static Decision yes(Holder h){return new Decision(true,"","","",h);}
        public static Decision no(Holder h,String detail){return new Decision(false,"RTS-BLD-032",MmMappingIssue.key("RTS-BLD-032"),detail,h);}
    }
    private final Map<Key,Holder> holders=new HashMap<>();
    public synchronized Decision acquire(String planId,String planHash,Owner owner,String ownerRef,long revision,boolean replaceOwnerConfirmed){
        Objects.requireNonNull(owner); Requirement.owner(ownerRef); if(revision<0)throw new IllegalArgumentException("revision must be >= 0");
        Key key=new Key(planId,planHash); Holder old=holders.get(key);
        if(old==null){Holder fresh=new Holder(planId,planHash,owner,ownerRef,revision);holders.put(key,fresh);return Decision.yes(fresh);}
        if(old.owner()==owner&&old.ownerRef().equals(ownerRef)){Holder same=new Holder(planId,planHash,owner,ownerRef,Math.max(revision,old.revision()));holders.put(key,same);return Decision.yes(same);}
        if(!replaceOwnerConfirmed||revision<=old.revision())return Decision.no(old,"plan already owned by "+old.owner()+"/"+old.ownerRef()+"; REPLACE_OWNER and a new revision required");
        Holder replaced=new Holder(planId,planHash,owner,ownerRef,revision);holders.put(key,replaced);return Decision.yes(replaced);
    }
    public synchronized Decision check(String planId,String planHash,Owner owner,String ownerRef){
        Holder old=holders.get(new Key(planId,planHash));
        if(old==null||old.owner()==owner&&old.ownerRef().equals(ownerRef))return Decision.yes(old);
        return Decision.no(old,"another owner is active for this plan");
    }
    public synchronized boolean release(String planId,String planHash,Owner owner,String ownerRef){
        Key key=new Key(planId,planHash); Holder old=holders.get(key);
        if(old==null||old.owner()!=owner||!old.ownerRef().equals(ownerRef))return false;
        holders.remove(key);return true;
    }
    public synchronized Optional<Holder> holder(String planId,String planHash){return Optional.ofNullable(holders.get(new Key(planId,planHash)));}
    public synchronized boolean hasActiveNative(String planId,String planHash){return holder(planId,planHash).map(h->h.owner()==Owner.RTS_NATIVE).orElse(false);}
    private static final class Requirement{private static void owner(String s){if(s==null||s.isBlank())throw new IllegalArgumentException("ownerRef required");}}
}
