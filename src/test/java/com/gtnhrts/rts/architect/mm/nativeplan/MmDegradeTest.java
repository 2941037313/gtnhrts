package com.gtnhrts.rts.architect.mm.nativeplan;

import static org.junit.jupiter.api.Assertions.*;
import com.gtnhrts.rts.api.blueprint.GridPos;
import com.gtnhrts.rts.api.blueprint.*;
import com.gtnhrts.rts.api.build.*;
import com.gtnhrts.rts.archcore.blueprint.transform.TransformMath;
import com.gtnhrts.rts.architect.mm.guided.*;
import java.util.*;
import org.junit.jupiter.api.Test;

class MmDegradeTest {
    static MmNativePlanMapper.Result map(MmPlanMapper.Request mr,MmNativeAdapter adapter,boolean rts){
        return MmNativePlanMapper.map(new MmNativePlanMapper.Request(mr,MmNativePlanTest.ALL_FEATURES,List.of(MmNativePlanTest.Fixtures.goodFacts()),rts),adapter);
    }
    static MmPlanMapper.Request mr(MmState mm,ToolCapability cap){return MmNativePlanTest.Fixtures.mapRequest(MmNativePlanTest.Fixtures.plan(),mm,cap,MmNativePlanTest.A,MmNativePlanTest.B,MmNativePlanTest.EYE,new MmNativePlanTest.Fixtures.World(MmNativePlanTest.REV));}
    static void bad(MmNativePlanMapper.Result r,MmDegradeReason reason,String code){
        assertFalse(r.nativeAvailable());assertNull(r.plan());assertNotNull(r.degrade());assertEquals(reason,r.degrade().reason());assertEquals(code,r.degrade().code());assertFalse(r.degrade().automaticStart());
        assertTrue(r.evidence().planHash().equals(MmNativePlanTest.HASH));assertEquals(MmNativePlanTest.REV,r.evidence().worldRevision());
    }
    @Test void unavailableWrongVersionDeniedCapabilityUnknownModeOrUnreadableFactsDegradeByPolicyNotAutoStart(){
        MmState base=MmNativePlanTest.Fixtures.mm(); ToolCapability cap=MmNativePlanTest.Fixtures.cap(); MmNativeAdapter ok=MmNativePlanTest.Fixtures.adapter();
        MmState absent=new MmState(false,"0.1.77",ToolKind.MATTER_MANIPULATOR,3,"COPY",Optional.of(MmNativePlanTest.A),Optional.of(MmNativePlanTest.B),Optional.of(MmNativePlanTest.W),new GridPos(2,0,0),TransformMath.identity(),100,Set.of(),List.of(),55L,"fake");
        bad(map(mr(absent,cap),ok,true),MmDegradeReason.MM_UNAVAILABLE,"RTS-BLD-027");
        MmNativePlanMapper.Result unavailable=map(mr(absent,cap),ok,false);assertEquals(MmFallback.MANUAL_GUIDE,unavailable.degrade().fallback());assertNotNull(unavailable.manualGuide());assertTrue(unavailable.manualGuide().steps().get(0).contains("MANUAL"));assertTrue(unavailable.manualGuide().steps().stream().anyMatch(s->s.contains(MmNativePlanTest.BLOCK)));assertFalse(unavailable.manualGuide().confirmations().isEmpty());
        bad(map(mr(MmNativePlanTest.Fixtures.mm("9.9.9","COPY",TransformMath.identity()),cap),ok,true),MmDegradeReason.VERSION_UNSUPPORTED,"RTS-BLD-027");
        ToolCapability noExec=new ToolCapability(ToolKind.MATTER_MANIPULATOR,false,false,3,64,100,true,Set.of("COPY"),List.of("RTS-BLD-028:NO_CHARGE"));
        bad(map(mr(base,noExec),ok,true),MmDegradeReason.CAPABILITY_UNSUPPORTED,"RTS-BLD-028");
        MmNativeAdapter wrongMode=MmNativeAdapter.observed(MmNativePlanTest.ALL_FEATURES,Set.of("PASTE"),"fixture");
        MmNativePlanMapper.Result mode=map(mr(base,cap),wrongMode,true);bad(mode,MmDegradeReason.ALIGNMENT_UNSUPPORTED,"RTS-BLD-028");assertEquals(MmFallback.RTS_NATIVE,mode.degrade().fallback());assertNull(mode.manualGuide());
        bad(map(mr(base,cap),MmNativeAdapter.unreadable(),true),MmDegradeReason.MM_UNAVAILABLE,"RTS-BLD-027");
        MmNativeAdapter throwing=new MmNativeAdapter((s,c)->{throw new IllegalStateException("feature probe down");});
        bad(map(mr(base,cap),throwing,true),MmDegradeReason.MM_UNAVAILABLE,"RTS-BLD-027");
    }
    @Test void partialAndInterruptedReadbackReportCompletedAndRemainingNeverCompleteOrReplay(){
        MmNativePlan plan=MmNativePlanTest.Fixtures.nativePlan(); GridPos missing=new GridPos(14,64,10);
        MmNativePlanTest.Fixtures.World partialWorld=MmNativePlanTest.Fixtures.fullWorld(); partialWorld.blocks.put(missing,new BlockIdentity("minecraft:air",0,null));
        MmNativeReadback partial=MmNativePlanTest.Fixtures.readback(partialWorld,FormationState.INCOMPLETE);
        assertEquals(MmAcceptanceOutcome.PARTIAL,partial.outcome()); assertTrue(partial.contentMismatch()); assertTrue(partial.requiresDegrade());
        MmNativeResult partialResult=MmNativeResult.from(plan,partial); assertFalse(partialResult.complete()); assertEquals(MmNativePhase.UNVERIFIED,partialResult.phase()); assertEquals(MmAcceptanceOutcome.PARTIAL,partialResult.outcome()); assertEquals("RTS-BLD-031",partialResult.code()); assertEquals(2,partialResult.matched().size()); assertEquals(List.of(missing),partialResult.remaining());
        MmNativeBinding binding=new MmNativeBinding(); MmNativeSession s=new MmNativeSession(plan,binding,"native-1",MmNativeConfirmations.none());
        assertTrue(s.beginGuided(MmNativePlanTest.REV)); assertEquals(MmNativePhase.GUIDED,s.phase()); assertTrue(s.beginNative(MmNativePlanTest.REV,55,100,Set.of())); assertEquals(MmNativePhase.NATIVE_RUNNING,s.phase());
        assertTrue(s.checkBinding(MmNativePlanTest.REV,60)); assertTrue(s.beginReadback(MmNativePlanTest.REV)); assertTrue(s.completeReadback(partialResult)); assertEquals(MmNativePhase.UNVERIFIED,s.phase()); assertEquals("RTS-BLD-031",s.lastCode()); assertEquals(2,s.lastResult().matched().size()); assertEquals(List.of(missing),s.lastResult().remaining());
        assertFalse(s.beginNative(MmNativePlanTest.REV,60,100,Set.of())); assertFalse(s.beginReadback(MmNativePlanTest.REV));
        // Interrupted native attempt: readback remains evidence with 030, no success and no replay.
        MmReadback interruptedBase=MmReadback.capture(plan.mapping().plan(),partialWorld,plan.mapping().mmState(),61,MmNativePlanTest.Fixtures.config()).withInterrupted("energy lost");
        MmAcceptanceVerifier.Result interruptedAcceptance=MmAcceptanceVerifier.verify(plan.mapping().plan(),interruptedBase,new MmNativePlanTest.Fixtures.Formation(FormationState.INCOMPLETE),MmNativePlanTest.Fixtures.spec(),MmNativePlanTest.Fixtures.site(),partialWorld);
        MmNativeReadback interrupted=new MmNativeReadback(interruptedBase,interruptedAcceptance); assertTrue(interrupted.requiresDegrade()); assertEquals(MmAcceptanceOutcome.INTERRUPTED,interrupted.outcome());
        MmNativeResult ir=MmNativeResult.from(plan,interrupted); assertFalse(ir.complete()); assertEquals(MmNativePhase.PARTIAL,ir.phase()); assertEquals(MmAcceptanceOutcome.INTERRUPTED,ir.outcome()); assertEquals("RTS-BLD-030",ir.code()); assertEquals(2,ir.matched().size()); assertEquals(List.of(missing),ir.remaining());
        MmNativeBinding b2=new MmNativeBinding(); MmNativeSession s2=new MmNativeSession(plan,b2,"native-2",MmNativeConfirmations.none()); assertTrue(s2.beginNative(MmNativePlanTest.REV,55,100,Set.of())); assertTrue(s2.beginReadback(MmNativePlanTest.REV)); assertTrue(s2.completeReadback(ir)); assertEquals(MmNativePhase.PARTIAL,s2.phase()); assertEquals("RTS-BLD-030",s2.lastCode()); assertFalse(s2.beginNative(MmNativePlanTest.REV,60,100,Set.of())); assertFalse(s2.beginReadback(MmNativePlanTest.REV));
        MmNativeAdapter.Evidence ev=MmNativeAdapter.Evidence.of(plan.mapping().plan(),plan.mapping().mmState(),plan.features(),plan.worldRevision(),"p100-readonly-fixture","interrupted");
        MmDegradeDecision d=MmDegradePolicy.decide(MmDegradeReason.INTERRUPTED,true,ev,"energy lost"); assertEquals(MmFallback.RTS_NATIVE,d.fallback()); assertTrue(d.requiresNewPlanConfirmation()); assertFalse(d.automaticStart()); assertEquals("RTS-BLD-030",d.code());
        MmNativeResult degraded=MmNativeResult.degraded(plan,d); assertEquals(MmNativePhase.DEGRADED,degraded.phase()); assertFalse(degraded.complete());
        MmNativeBinding b3=new MmNativeBinding(); MmNativeSession s3=new MmNativeSession(plan,b3,"native-3",MmNativeConfirmations.none()); assertTrue(s3.beginNative(MmNativePlanTest.REV,55,100,Set.of())); assertTrue(s3.interrupt("released")); assertEquals(MmNativePhase.UNVERIFIED,s3.phase()); assertEquals("RTS-BLD-030",s3.lastCode()); assertFalse(s3.beginReadback(MmNativePlanTest.REV));
    }
    @Test void wireMaterialNotObservableInMmStateDegrades028ToRtsOrManualWithoutNativeGuide(){
        MmNativePlanTest.Fixtures.World world=new MmNativePlanTest.Fixtures.World(MmNativePlanTest.REV);
        BuildPlan base=MmNativePlanTest.Fixtures.plan();
        PlacementCell wireCell=new PlacementCell(MmNativePlanTest.W,new GridPos(0,0,0),0,CellAction.PLACE,MmNativePlanTest.BLOCK,0,MmNativePlanTest.CONFIG,StructureRole.ANY,"wire");
        BuildPlan wire=new BuildPlan("wire-p102","sha256:"+"a".repeat(64),0,MmNativePlanTest.W,base.pivot(),base.transform(),new ArraySpec(1,1,1,new GridPos(0,0,0),false),
                List.of(new BuildStep(0,BuildStepKind.WIRE,List.of(wireCell),Set.of(),false,Map.of(MmNativePlanTest.ITEM,1))),Map.of(MmNativePlanTest.ITEM,1),List.of(),"hash-wire",MmNativePlanTest.REV);
        MmState baseMm=MmNativePlanTest.Fixtures.mm();
        MmState zeroSpan=new MmState(baseMm.detected(),baseMm.modVersion(),baseMm.kind(),baseMm.tier(),baseMm.placeMode(),baseMm.coordA(),baseMm.coordB(),baseMm.coordC(),new GridPos(0,0,0),baseMm.transform(),baseMm.charge(),baseMm.upgrades(),baseMm.deniedReasons(),baseMm.observedAtTick(),baseMm.source());
        MmPlanMapper.Request r=new MmPlanMapper.Request(wire,zeroSpan,MmNativePlanTest.Fixtures.cap(),MmNativePlanTest.A,MmNativePlanTest.B,0,MmNativePlanTest.REV,world,MmNativePlanTest.Fixtures.allow(),MmNativePlanTest.EYE);
        MmNativePlanMapper.Result rts=MmNativePlanMapper.map(new MmNativePlanMapper.Request(r,MmNativePlanTest.ALL_FEATURES,List.of(MmNativePlanTest.Fixtures.goodFacts()),true),MmNativePlanTest.Fixtures.adapter());
        assertFalse(rts.nativeAvailable()); assertNull(rts.plan()); assertEquals(MmDegradeReason.ALIGNMENT_UNSUPPORTED,rts.degrade().reason()); assertEquals("RTS-BLD-028",rts.degrade().code()); assertEquals(MmFallback.RTS_NATIVE,rts.degrade().fallback()); assertTrue(rts.mapping().issues().stream().anyMatch(i->i.code().equals("RTS-BLD-028")&&i.detail().contains("wire material")));
        MmNativePlanMapper.Result manual=MmNativePlanMapper.map(new MmNativePlanMapper.Request(r,MmNativePlanTest.ALL_FEATURES,List.of(MmNativePlanTest.Fixtures.goodFacts()),false),MmNativePlanTest.Fixtures.adapter());
        assertEquals(MmFallback.MANUAL_GUIDE,manual.degrade().fallback()); assertNotNull(manual.manualGuide()); assertFalse(manual.manualGuide().steps().isEmpty());
    }
}
