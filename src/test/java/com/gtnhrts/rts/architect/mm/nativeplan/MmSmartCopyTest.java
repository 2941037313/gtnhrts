package com.gtnhrts.rts.architect.mm.nativeplan;

import static org.junit.jupiter.api.Assertions.*;
import com.gtnhrts.rts.api.blueprint.GridPos;
import com.gtnhrts.rts.api.build.BlockIdentity;
import com.gtnhrts.rts.api.build.FormationState;
import com.gtnhrts.rts.architect.mm.guided.MmAcceptanceOutcome;
import com.gtnhrts.rts.architect.mm.guided.MmPlanMapper;
import java.util.*;
import org.junit.jupiter.api.Test;

class MmSmartCopyTest {
    static final MmNativePlanTest.Fixtures F=new MmNativePlanTest.Fixtures();
    static MmSmartCopyPolicy.Verdict one(MmSmartCopyPolicy.CellFacts facts){return MmSmartCopyPolicy.assess(MmNativePlanTest.ALL_FEATURES,List.of(facts));}
    static void unverified(MmSmartCopyPolicy.Verdict v,MmDegradeReason reason){assertFalse(v.allowed());assertTrue(v.requireReadback());assertTrue(v.reasons().contains(reason),()->"expected "+reason+" got "+v.reasons());for(MmDegradeReason r:v.reasons())assertEquals("RTS-BLD-031",r.code());}
    @Test void blockOnlyIdentityConfigOrientationArrayFactsAllowButStillRequireWorldReadback(){
        MmSmartCopyPolicy.Verdict v=one(MmNativePlanTest.Fixtures.goodFacts()); assertTrue(v.allowed()); assertTrue(v.requireReadback()); assertTrue(v.reasons().isEmpty()); assertTrue(v.unverifiedCells().isEmpty());
        assertTrue(MmSmartCopyPolicy.assess(Set.of(MmNativeFeature.NATIVE_PLAN),List.of(MmNativePlanTest.Fixtures.goodFacts())).allowed());
    }
    @Test void inventoryEnergyPrivateNetworkAeStorageAndPlayerDataAreForbidden031AndDegradeNotPromise(){
        for(MmSmartCopyPolicy.DataClass cls:new MmSmartCopyPolicy.DataClass[]{MmSmartCopyPolicy.DataClass.INVENTORY,MmSmartCopyPolicy.DataClass.ENERGY,MmSmartCopyPolicy.DataClass.PRIVATE_NETWORK,MmSmartCopyPolicy.DataClass.AE_STORAGE,MmSmartCopyPolicy.DataClass.PLAYER_DATA}){
            MmSmartCopyPolicy.CellFacts f=MmNativePlanTest.Fixtures.facts(MmNativePlanTest.ID,MmNativePlanTest.ID,cls,true,true,true,true,true);
            MmSmartCopyPolicy.Verdict v=one(f); unverified(v,MmDegradeReason.DATA_FORBIDDEN); assertEquals(List.of(MmNativePlanTest.A),v.unverifiedCells());
            MmNativePlanMapper.Result rts=MmNativePlanMapper.map(MmNativePlanTest.Fixtures.nativeRequest(MmNativePlanTest.Fixtures.mapRequest(),MmNativePlanTest.ALL_FEATURES,List.of(f),true),MmNativePlanTest.Fixtures.adapter());
            assertNull(rts.plan()); assertEquals(MmDegradeReason.DATA_FORBIDDEN,rts.degrade().reason()); assertEquals("RTS-BLD-031",rts.degrade().code()); assertEquals(MmFallback.RTS_NATIVE,rts.degrade().fallback()); assertNull(rts.manualGuide());
            MmNativePlanMapper.Result manual=MmNativePlanMapper.map(MmNativePlanTest.Fixtures.nativeRequest(MmNativePlanTest.Fixtures.mapRequest(),MmNativePlanTest.ALL_FEATURES,List.of(f),false),MmNativePlanTest.Fixtures.adapter());
            assertEquals(MmFallback.MANUAL_GUIDE,manual.degrade().fallback()); assertNotNull(manual.manualGuide()); assertFalse(manual.manualGuide().steps().isEmpty()); assertFalse(manual.manualGuide().confirmations().isEmpty()); assertTrue(manual.manualGuide().evidence().contains("RTS-BLD-031"));
        }
    }
    @Test void unknownDataUnreadableUnknownMachineTypeIdentityMismatchAndUnreadableConfigAreNotPromised(){
        unverified(one(MmNativePlanTest.Fixtures.facts(MmNativePlanTest.ID,MmNativePlanTest.ID,MmSmartCopyPolicy.DataClass.UNKNOWN,true,true,true,true,true)),MmDegradeReason.SMART_COPY_UNVERIFIED);
        MmSmartCopyPolicy.Verdict unreadable=one(MmNativePlanTest.Fixtures.facts(MmNativePlanTest.ID,MmNativePlanTest.ID,MmSmartCopyPolicy.DataClass.BLOCK_ONLY,false,true,true,true,true));
        unverified(unreadable,MmDegradeReason.SMART_COPY_UNVERIFIED); assertEquals(List.of(MmNativePlanTest.A),unreadable.unverifiedCells());
        unverified(one(MmNativePlanTest.Fixtures.facts(MmNativePlanTest.ID,MmNativePlanTest.ID,MmSmartCopyPolicy.DataClass.BLOCK_ONLY,true,false,true,true,true)),MmDegradeReason.UNKNOWN_MACHINE_TYPE);
        BlockIdentity otherMachine=new BlockIdentity(MmNativePlanTest.BLOCK,0,"gt:test_machine:modelB");
        unverified(one(MmNativePlanTest.Fixtures.facts(otherMachine,MmNativePlanTest.ID,MmSmartCopyPolicy.DataClass.BLOCK_ONLY,true,true,true,true,true)),MmDegradeReason.SOURCE_IDENTITY_MISMATCH);
        BlockIdentity otherMeta=new BlockIdentity(MmNativePlanTest.BLOCK,1,"gt:test_machine:modelA");
        unverified(one(MmNativePlanTest.Fixtures.facts(otherMeta,MmNativePlanTest.ID,MmSmartCopyPolicy.DataClass.BLOCK_ONLY,true,true,true,true,true)),MmDegradeReason.SOURCE_IDENTITY_MISMATCH);
        for(int unreadablePart=0;unreadablePart<3;unreadablePart++){
            MmSmartCopyPolicy.CellFacts f=MmNativePlanTest.Fixtures.facts(MmNativePlanTest.ID,MmNativePlanTest.ID,MmSmartCopyPolicy.DataClass.BLOCK_ONLY,true,true,unreadablePart!=0,unreadablePart!=1,unreadablePart!=2);
            MmSmartCopyPolicy.Verdict v=one(f); unverified(v,MmDegradeReason.CONFIG_OR_ORIENTATION_UNVERIFIED); assertTrue(v.unverifiedCells().contains(MmNativePlanTest.A));
        }
        MmSmartCopyPolicy.Verdict empty=MmSmartCopyPolicy.assess(MmNativePlanTest.ALL_FEATURES,List.of()); unverified(empty,MmDegradeReason.SMART_COPY_UNVERIFIED); assertTrue(empty.unverifiedCells().isEmpty());
    }
    @Test void unobservedFeatureNewVersionOrUnknownModeNeverGuessesNativePlan(){
        MmNativeAdapter onlyLink=MmNativeAdapter.observed(Set.of(MmNativeFeature.LINK),Set.of("COPY"),"fixture");
        MmNativePlanMapper.Result missing=MmNativePlanMapper.map(MmNativePlanTest.Fixtures.nativeRequest(),onlyLink);
        assertFalse(missing.nativeAvailable()); assertNull(missing.plan()); assertEquals(MmDegradeReason.FEATURE_NOT_OBSERVED,missing.degrade().reason()); assertEquals("RTS-BLD-031",missing.degrade().code()); assertEquals(MmFallback.RTS_NATIVE,missing.degrade().fallback());
        MmNativePlanMapper.Result empty=MmNativePlanMapper.map(MmNativePlanTest.Fixtures.nativeRequest(),MmNativeAdapter.observed(Set.of(),Set.of("COPY"),"fixture"));
        assertFalse(empty.nativeAvailable()); assertEquals(MmDegradeReason.ALIGNMENT_UNSUPPORTED,empty.degrade().reason()); assertEquals("RTS-BLD-028",empty.degrade().code());
        MmNativePlanMapper.Result mode=MmNativePlanMapper.map(MmNativePlanTest.Fixtures.nativeRequest(),MmNativeAdapter.observed(MmNativePlanTest.ALL_FEATURES,Set.of("PASTE"),"fixture"));
        assertFalse(mode.nativeAvailable()); assertEquals(MmDegradeReason.ALIGNMENT_UNSUPPORTED,mode.degrade().reason()); assertEquals("RTS-BLD-028",mode.degrade().code());
        MmPlanMapper.Request mapOld=MmNativePlanTest.Fixtures.mapRequest(MmNativePlanTest.Fixtures.plan(),MmNativePlanTest.Fixtures.mm("9.9.9","COPY",com.gtnhrts.rts.archcore.blueprint.transform.TransformMath.identity()),MmNativePlanTest.Fixtures.cap(),MmNativePlanTest.A,MmNativePlanTest.B,MmNativePlanTest.EYE,new MmNativePlanTest.Fixtures.World(MmNativePlanTest.REV));
        MmNativePlanMapper.Result version=MmNativePlanMapper.map(MmNativePlanTest.Fixtures.nativeRequest(mapOld,MmNativePlanTest.ALL_FEATURES,List.of(MmNativePlanTest.Fixtures.goodFacts()),false),MmNativePlanTest.Fixtures.adapter());
        assertFalse(version.nativeAvailable()); assertEquals(MmDegradeReason.VERSION_UNSUPPORTED,version.degrade().reason()); assertEquals("RTS-BLD-027",version.degrade().code()); assertEquals(MmFallback.MANUAL_GUIDE,version.degrade().fallback()); assertNotNull(version.manualGuide());
        assertTrue(version.evidence().modVersion().equals("9.9.9")); assertTrue(version.evidence().detail().contains("version"));
    }
    @Test void smartCopyReadbackConfigOrOrientationDifferenceIsUnverified031NeverCompleteEvenNativeClaimsDone(){
        MmNativePlan plan=MmNativePlanTest.Fixtures.nativePlan(); MmNativePlanTest.Fixtures.World w=MmNativePlanTest.Fixtures.fullWorld(); GridPos p=new GridPos(12,64,10);
        MmNativePlanTest.Fixtures.Formation formation=new MmNativePlanTest.Fixtures.Formation(FormationState.INCOMPLETE);
        MmNativeReadback rb=MmNativeReadback.capture(plan.mapping().plan(),w,plan.mapping().mmState(),60,pos->Optional.of(pos.equals(p)?Map.of("mode","B"):MmNativePlanTest.CONFIG),formation,MmNativePlanTest.Fixtures.spec(),MmNativePlanTest.Fixtures.site(),w);
        assertEquals(MmAcceptanceOutcome.PARTIAL,rb.outcome()); assertEquals("RTS-BLD-012",rb.code()); assertTrue(rb.contentMismatch()); assertFalse(rb.contentVerified()); assertTrue(rb.requiresDegrade());
        assertEquals(2,rb.matched().size()); assertEquals(List.of(p),rb.remaining()); assertTrue(rb.unknown().isEmpty());
        MmNativeResult result=MmNativeResult.from(plan,rb); assertFalse(result.complete()); assertEquals(MmNativePhase.UNVERIFIED,result.phase()); assertEquals(MmAcceptanceOutcome.PARTIAL,result.outcome()); assertEquals("RTS-BLD-031",result.code());
        assertEquals(2,result.matched().size()); assertEquals(List.of(p),result.remaining()); assertFalse(result.messageKey().isEmpty());
        MmDegradeDecision decision=MmDegradePolicy.decide(MmDegradeReason.CONFIG_OR_ORIENTATION_UNVERIFIED,true,MmNativePlanMapper.map(MmNativePlanTest.Fixtures.nativeRequest(),MmNativePlanTest.Fixtures.adapter()).evidence(),"configuration/orientation differs");
        MmNativeResult degraded=MmNativeResult.degraded(plan,decision); assertFalse(degraded.complete()); assertEquals(MmNativePhase.DEGRADED,degraded.phase()); assertEquals("RTS-BLD-031",degraded.code()); assertFalse(decision.automaticStart());
    }
}
