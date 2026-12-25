package com.gtnhrts.rts.architect.mm.nativeplan;

import static org.junit.jupiter.api.Assertions.*;
import com.gtnhrts.rts.api.build.*;
import java.util.*;
import org.junit.jupiter.api.Test;

class MmBoundaryTest {
    static final String PLAN="plan-p102", HASH="hash-p102";
    @Test void confirmationsCarryExplicitTickAndSourceExpireWithWorldAndAreConsumedOnlyOnce(){
        MmNativeConfirmations base=MmNativeConfirmations.none();
        for(MmNativeConfirmations.Kind kind:MmNativeConfirmations.Kind.values()){
            MmNativeConfirmations c=base.confirm(kind,55,7,"player-ui");
            assertTrue(c.isConfirmed(kind,7)); assertFalse(c.isConfirmed(kind,8)); assertFalse(base.isConfirmed(kind,7));
            MmNativeConfirmations.Entry e=c.entry(kind).orElseThrow(); assertEquals(55L,e.tick()); assertEquals(7L,e.worldRevision()); assertEquals("player-ui",e.source());
            MmNativeConfirmations changed=c.confirm(kind,60,8,"player-ui"); assertTrue(changed.isConfirmed(kind,8)); assertFalse(changed.isConfirmed(kind,7));
            MmNativeConfirmations used=c.consume(kind,7); assertFalse(used.isConfirmed(kind,7)); assertTrue(c.isConfirmed(kind,7),"original immutable evidence retained");
            assertTrue(used.consume(kind,7).entries().isEmpty());
        }
        assertThrows(IllegalArgumentException.class,()->base.confirm(MmNativeConfirmations.Kind.MODIFY_SOURCE,-1,7,"ui"));
        assertThrows(IllegalArgumentException.class,()->base.confirm(MmNativeConfirmations.Kind.MODIFY_SOURCE,55,7," "));
    }
    @Test void nativeStartRequiresExplicitRequiredConfirmationsAndCannotProceedAfterRevisionChanges(){
        MmNativePlan plan=MmNativePlanTest.Fixtures.nativePlan(); MmNativeBinding binding=new MmNativeBinding();
        MmNativeSession s=new MmNativeSession(plan,binding,"native-gate",MmNativeConfirmations.none());
        assertTrue(s.beginGuided(7)); assertFalse(s.beginNative(7,55,100,Set.of(MmNativeConfirmations.Kind.MODIFY_SOURCE)));
        assertEquals(MmNativePhase.GUIDED,s.phase()); assertEquals("RTS-BLD-032",s.lastCode()); assertFalse(binding.hasActiveOwner(HASH));
        assertTrue(s.confirm(MmNativeConfirmations.Kind.MODIFY_SOURCE,55,"player-ui"));
        assertTrue(s.beginNative(7,55,100,Set.of(MmNativeConfirmations.Kind.MODIFY_SOURCE))); assertEquals(MmNativePhase.NATIVE_RUNNING,s.phase());
        assertFalse(s.confirmations().isConfirmed(MmNativeConfirmations.Kind.MODIFY_SOURCE,7),"confirmation is single-use for this operation");
        assertEquals(MmNativeBinding.Owner.MM_NATIVE,binding.lease(HASH).orElseThrow().owner());
        MmNativeSession stale=new MmNativeSession(plan,new MmNativeBinding(),"native-stale",MmNativeConfirmations.none().confirm(MmNativeConfirmations.Kind.MODIFY_SOURCE,60,8,"ui"));
        assertFalse(stale.beginNative(8,60,100,Set.of(MmNativeConfirmations.Kind.MODIFY_SOURCE))); assertEquals(MmNativePhase.BLOCKED,stale.phase()); assertEquals("RTS-BLD-035",stale.lastCode());
        assertFalse(stale.beginNative(7,60,100,Set.of()),"older confirmed revision cannot revive a blocked plan");
        MmNativeSession bulk=new MmNativeSession(plan,new MmNativeBinding(),"native-bulk",MmNativeConfirmations.none());
        assertFalse(bulk.beginNative(7,55,100,Set.of(MmNativeConfirmations.Kind.BULK_DEMOLISH))); assertEquals("RTS-BLD-032",bulk.lastCode()); assertTrue(bulk.confirm(MmNativeConfirmations.Kind.BULK_DEMOLISH,55,"ui")); assertTrue(bulk.beginNative(7,55,100,Set.of(MmNativeConfirmations.Kind.BULK_DEMOLISH)));
    }
    @Test void singleOwnerBlocksRtsGuideNativeAndManualCoexistenceAndSwitchNeedsReplaceOwnerPlusNewRevision(){
        MmNativePlan plan=MmNativePlanTest.Fixtures.nativePlan(); MmNativeBinding b=new MmNativeBinding();
        MmNativeBinding.Decision first=b.acquire(PLAN,HASH,MmNativeBinding.Owner.RTS_NATIVE,"rts-driver",7,55,100,MmNativeConfirmations.none());
        assertTrue(first.allowed()); assertTrue(b.hasActiveOwner(HASH));
        for(MmNativeBinding.Owner owner:new MmNativeBinding.Owner[]{MmNativeBinding.Owner.MM_GUIDED,MmNativeBinding.Owner.MM_NATIVE,MmNativeBinding.Owner.MANUAL}){
            MmNativeBinding.Decision conflict=b.acquire(PLAN,HASH,owner,owner.name().toLowerCase(Locale.ROOT),7,55,100,MmNativeConfirmations.none());
            assertFalse(conflict.allowed()); assertEquals("RTS-BLD-032",conflict.code()); assertEquals(MmNativeBinding.Owner.RTS_NATIVE,conflict.lease().owner());
        }
        MmNativeConfirmations confirmAt7=MmNativeConfirmations.none().confirm(MmNativeConfirmations.Kind.REPLACE_OWNER,55,7,"ui");
        assertFalse(b.acquire(PLAN,HASH,MmNativeBinding.Owner.MM_NATIVE,"native-x",7,55,100,confirmAt7).allowed(),"same world revision cannot switch owner");
        MmNativeSession blocked=new MmNativeSession(plan,b,"native-blocked",MmNativeConfirmations.none());
        assertFalse(blocked.beginNative(7,55,100,Set.of())); assertEquals(MmNativePhase.BLOCKED,blocked.phase()); assertEquals("RTS-BLD-032",blocked.lastCode());
        // A strictly newer revision + REPLACE_OWNER confirmation allows a switch.
        MmNativeBinding old=new MmNativeBinding(); assertTrue(old.acquire(PLAN,HASH,MmNativeBinding.Owner.MM_GUIDED,"guide-old",6,50,200,MmNativeConfirmations.none()).allowed());
        MmNativeConfirmations replace=MmNativeConfirmations.none().confirm(MmNativeConfirmations.Kind.REPLACE_OWNER,55,7,"ui");
        MmNativeBinding newBinding=new MmNativeBinding();
        // Seed same old lease into the binding that will be driven by the session.
        assertTrue(newBinding.acquire(PLAN,HASH,MmNativeBinding.Owner.MM_GUIDED,"guide-old",6,50,200,MmNativeConfirmations.none()).allowed());
        MmNativeSession allowed=new MmNativeSession(plan,newBinding,"native-new",replace);
        assertTrue(allowed.beginNative(7,55,100,Set.of())); assertEquals(MmNativeBinding.Owner.MM_NATIVE,newBinding.lease(HASH).orElseThrow().owner());
        assertFalse(allowed.confirmations().isConfirmed(MmNativeConfirmations.Kind.REPLACE_OWNER,7),"owner replacement confirmation consumed by this switch");
    }
    @Test void bindingCheckRejectsOtherOwnerExpiredLeaseOrWrongRevisionAndReleaseRequiresExactOwner(){
        MmNativeBinding b=new MmNativeBinding();
        assertTrue(b.check(PLAN,HASH,MmNativeBinding.Owner.MM_NATIVE,"native-a",7,55).allowed(),"no active binding is free");
        assertTrue(b.acquire(PLAN,HASH,MmNativeBinding.Owner.MM_NATIVE,"native-a",7,55,100,MmNativeConfirmations.none()).allowed());
        assertTrue(b.check(PLAN,HASH,MmNativeBinding.Owner.MM_NATIVE,"native-a",7,60).allowed());
        assertTrue(b.check(PLAN,HASH,MmNativeBinding.Owner.MM_NATIVE,"native-a",7,100).allowed());
        MmNativeBinding.Decision expired=b.check(PLAN,HASH,MmNativeBinding.Owner.MM_NATIVE,"native-a",7,101); assertFalse(expired.allowed()); assertEquals("RTS-BLD-032",expired.code());
        MmNativeBinding.Decision revision=b.check(PLAN,HASH,MmNativeBinding.Owner.MM_NATIVE,"native-a",8,60); assertFalse(revision.allowed()); assertEquals("RTS-BLD-035",revision.code());
        MmNativeBinding.Decision other=b.check(PLAN,HASH,MmNativeBinding.Owner.MM_GUIDED,"native-a",7,60); assertFalse(other.allowed()); assertEquals("RTS-BLD-032",other.code());
        assertFalse(b.release(PLAN,HASH,MmNativeBinding.Owner.MM_GUIDED,"native-a")); assertFalse(b.release(PLAN,HASH,MmNativeBinding.Owner.MM_NATIVE,"other-ref"));
        assertTrue(b.hasActiveOwner(HASH)); assertTrue(b.release(PLAN,HASH,MmNativeBinding.Owner.MM_NATIVE,"native-a")); assertTrue(b.lease(HASH).isEmpty());
        assertTrue(b.acquire(PLAN,HASH,MmNativeBinding.Owner.MANUAL,"manual-player",8,101,200,MmNativeConfirmations.none()).allowed(),"free after release");
    }
    @Test void nativePlanAlwaysRequiresReadbackAndDegradedResultIsNeverCompleteOrAutomatic(){
        MmNativePlan p=MmNativePlanTest.Fixtures.nativePlan(); assertTrue(p.requireReadback());
        assertThrows(IllegalArgumentException.class,()->new MmNativePlan(p.planId(),p.planHash(),p.placeMode(),p.features(),p.coordA(),p.coordB(),p.coordC(),p.arraySpan(),p.transform(),p.dimension(),p.worldRevision(),false,p.confirmations(),p.mapping()));
        MmNativeAdapter.Evidence ev=MmNativeAdapter.Evidence.of(p.mapping().plan(),p.mapping().mmState(),p.features(),p.worldRevision(),"fixture","unavailable");
        MmDegradeDecision rts=MmDegradePolicy.decide(MmDegradeReason.CAPABILITY_UNSUPPORTED,true,ev,"no capability");
        MmDegradeDecision manual=MmDegradePolicy.decide(MmDegradeReason.CAPABILITY_UNSUPPORTED,false,ev,"no capability");
        MmDegradeDecision blocked=MmDegradePolicy.decide(MmDegradeReason.CONFLICT,true,ev,"owner conflict");
        assertEquals(MmFallback.RTS_NATIVE,rts.fallback());assertEquals(MmFallback.MANUAL_GUIDE,manual.fallback());assertEquals(MmFallback.BLOCKED,blocked.fallback());
        for(MmDegradeDecision d:List.of(rts,manual,blocked)){
            MmNativeResult r=MmNativeResult.degraded(p,d); assertFalse(r.complete()); assertEquals(d.blocked()?MmNativePhase.BLOCKED:MmNativePhase.DEGRADED,r.phase()); assertEquals(d.code(),r.code()); assertTrue(r.matched().isEmpty()); assertFalse(d.automaticStart());
        }
    }
}
