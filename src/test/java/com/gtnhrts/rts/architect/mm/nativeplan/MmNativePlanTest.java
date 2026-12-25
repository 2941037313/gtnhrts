package com.gtnhrts.rts.architect.mm.nativeplan;

import static org.junit.jupiter.api.Assertions.*;
import com.gtnhrts.rts.api.blueprint.*;
import com.gtnhrts.rts.api.build.*;
import com.gtnhrts.rts.api.resource.ItemKey;
import com.gtnhrts.rts.archcore.blueprint.transform.TransformMath;
import com.gtnhrts.rts.architect.mm.guided.*;
import java.util.*;
import org.junit.jupiter.api.Test;

class MmNativePlanTest {
    static final GridPos W=new GridPos(10,64,10), A=new GridPos(20,64,10), B=new GridPos(20,64,10), EYE=new GridPos(10,64,10);
    static final int REV=7; static final long TICK=55;
    static final String BLOCK="gt:test_machine", HASH="hash-p102";
    static final Map<String,String> CONFIG=Map.of("mode","A");
    static final ItemKey ITEM=new ItemKey("gt:test_item",0,"");
    static final BlockIdentity ID=new BlockIdentity(BLOCK,0,"gt:test_machine:modelA");
    static final Set<MmNativeFeature> ALL_FEATURES=Set.of(MmNativeFeature.SMART_COPY,MmNativeFeature.LINK,MmNativeFeature.TEMPLATE,MmNativeFeature.NATIVE_PLAN);
    static final class Fixtures {
        static PlacementCell cell(int copy,GridPos target){return new PlacementCell(target,new GridPos(0,0,0),copy,CellAction.PLACE,BLOCK,0,CONFIG,StructureRole.ANY,"main");}
        static BuildPlan plan(){
            List<BuildStep> steps=List.of(
                new BuildStep(0,BuildStepKind.PLACE,List.of(cell(0,W)),Set.of(),false,Map.of(ITEM,1)),
                new BuildStep(1,BuildStepKind.PLACE,List.of(cell(1,new GridPos(12,64,10))),Set.of(0),false,Map.of(ITEM,1)),
                new BuildStep(2,BuildStepKind.PLACE,List.of(cell(2,new GridPos(14,64,10))),Set.of(1),false,Map.of(ITEM,1)));
            return new BuildPlan("plan-p102","sha256:"+"f".repeat(64),0,W,new Pivot(new GridPos(0,0,0)),TransformMath.identity(),
                new ArraySpec(3,1,1,new GridPos(2,0,0),false),steps,Map.of(ITEM,3),List.of(),HASH,REV);
        }
        static MmState mm(){return mm("0.1.77","COPY",TransformMath.identity());}
        static MmState mm(String version,String mode,Transform t){return new MmState(true,version,ToolKind.MATTER_MANIPULATOR,3,mode,Optional.of(A),Optional.of(B),Optional.of(W),new GridPos(2,0,0),t,100L,Set.of(),List.of(),TICK,"fake-p100-p101-readonly");}
        static ToolCapability cap(){return new ToolCapability(ToolKind.MATTER_MANIPULATOR,false,true,3,64,100L,true,Set.of("COPY","MOVING"),List.of());}
        static ProtectionPolicy allow(){return (p,a,r)->new ProtectionVerdict(ProtectionDecision.ALLOW,ProtectionSource.PASSIVE,"fixture allow");}
        static class World implements BuildWorldView {
            final long rev; final Map<GridPos,BlockIdentity> blocks=new HashMap<>(); final Set<GridPos> unloaded=new HashSet<>();
            World(long rev){this.rev=rev;}
            public boolean chunkLoaded(GridPos p){return !unloaded.contains(p);}
            public BlockIdentity blockAt(GridPos p){return blocks.getOrDefault(p,new BlockIdentity("minecraft:air",0,null));}
            public boolean isReplaceable(GridPos p){return false;} public String cableIdAt(GridPos p){return "";}
            public int connectionsAt(GridPos p){return 0;} public long revision(){return rev;}
        }
        static MmPlanMapper.Request mapRequest(){return mapRequest(plan(),mm(),cap(),A,B,EYE,new World(REV));}
        static MmPlanMapper.Request mapRequest(BuildPlan p,MmState mm,ToolCapability cap,GridPos a,GridPos b,GridPos eye,BuildWorldView world){
            return new MmPlanMapper.Request(p,mm,cap,a,b,0,REV,world,allow(),eye);
        }
        static MmNativePlanMapper.Request nativeRequest(){return nativeRequest(mapRequest(),ALL_FEATURES,List.of(goodFacts()),true);}
        static MmNativePlanMapper.Request nativeRequest(MmPlanMapper.Request m,Set<MmNativeFeature> features,List<MmSmartCopyPolicy.CellFacts> facts,boolean rtsAvailable){
            return new MmNativePlanMapper.Request(m,features,facts,rtsAvailable);
        }
        static MmSmartCopyPolicy.CellFacts facts(BlockIdentity observed,BlockIdentity expected,MmSmartCopyPolicy.DataClass dataClass,boolean readable,boolean known,boolean cfg,boolean orient,boolean array){return new MmSmartCopyPolicy.CellFacts(A,observed,expected,dataClass,readable,known,cfg,orient,array);}
        static MmSmartCopyPolicy.CellFacts goodFacts(){return facts(ID,ID,MmSmartCopyPolicy.DataClass.BLOCK_ONLY,true,true,true,true,true);}
        static MmNativeAdapter adapter(){return MmNativeAdapter.observed(ALL_FEATURES,Set.of("COPY"),"p100-readonly-fixture");}
        static final class Formation implements FormationVerifier {
            final FormationState state; final List<Integer> called=new ArrayList<>();
            Formation(FormationState state){this.state=state;}
            @Override public FormationResult verify(StructureSpec spec,BuildSite site,int copyIndex,BuildWorldView view){called.add(copyIndex);return new FormationResult(state,site.anchorCell(),List.of(),"fake-structure-readback");}
        }
        static StructureSpec spec(){return new StructureSpec("p102-test","P102 native fixture",new GridPos(1,1,1),Map.of(),Optional.empty(),new Pivot(new GridPos(0,0,0)),false,Set.of());}
        static BuildSite site(){return new BuildSite("site-p102",0,W,new GridPos(10,64,10),new GridPos(14,64,10),REV,60,true);}
        static MmReadback.ConfigReader config(){return p->Optional.of(CONFIG);}
        static World fullWorld(){World w=new World(REV);for(GridPos p:List.of(W,new GridPos(12,64,10),new GridPos(14,64,10)))w.blocks.put(p,new BlockIdentity(BLOCK,0,null));return w;}
        static MmNativeReadback readback(World w,FormationState formation){return MmNativeReadback.capture(plan(),w,mm(),60,config(),new Formation(formation),spec(),site(),w);}
        static MmNativePlan nativePlan(){return MmNativePlanMapper.map(nativeRequest(),adapter()).plan();}
    }
    @Test void readableConfirmedNativeFeatureMapsP101GuideIntoNativePlanWithEvidenceAndReadbackRequired(){
        BuildPlan before=Fixtures.plan(); MmNativePlanMapper.Result r=MmNativePlanMapper.map(Fixtures.nativeRequest(),Fixtures.adapter());
        assertTrue(r.nativeAvailable()); assertNotNull(r.plan()); assertNull(r.degrade()); assertNull(r.manualGuide()); assertNotNull(r.smartCopy()); assertTrue(r.smartCopy().allowed()); assertTrue(r.smartCopy().requireReadback());
        MmNativePlan p=r.plan(); assertEquals("plan-p102",p.planId()); assertEquals(HASH,p.planHash()); assertEquals("COPY",p.placeMode()); assertEquals(ALL_FEATURES,p.features());
        assertEquals(before.planId(),p.planId()); assertEquals(A,p.coordA()); assertEquals(B,p.coordB()); assertEquals(W,p.coordC()); assertEquals(new GridPos(2,0,0),p.arraySpan()); assertEquals(before.transform(),p.transform());
        assertEquals(0,p.dimension()); assertEquals(REV,p.worldRevision()); assertTrue(p.requireReadback()); assertEquals(Arrays.asList(MmConfirmation.values()),p.confirmations());
        assertEquals(p.mapping().guide(),p.guide()); assertFalse(p.guide().steps().isEmpty()); assertFalse(p.guide().confirmations().isEmpty()); assertTrue(p.hasFeature(MmNativeFeature.SMART_COPY));
        MmNativeAdapter.Evidence ev=r.evidence(); assertEquals("plan-p102",ev.planId()); assertEquals(HASH,ev.planHash()); assertEquals("0.1.77",ev.modVersion()); assertEquals("COPY",ev.placeMode());
        assertEquals(ALL_FEATURES,ev.features()); assertEquals(REV,ev.worldRevision()); assertEquals(TICK,ev.observedAtTick()); assertEquals("p100-readonly-fixture",ev.source()); assertTrue(ev.detail().contains("readback"));
        assertEquals(before,Fixtures.plan()); assertEquals("hash-p102",before.planHash()); assertEquals(3,before.steps().size()); assertEquals(3,before.materialCost().get(ITEM));
        MmNativePlanMapper.Result subset=MmNativePlanMapper.map(new MmNativePlanMapper.Request(Fixtures.mapRequest(),Set.of(MmNativeFeature.SMART_COPY),List.of(Fixtures.goodFacts()),true),Fixtures.adapter());
        assertTrue(subset.nativeAvailable()); assertEquals(Set.of(MmNativeFeature.SMART_COPY),subset.plan().features());
    }
    @Test void readbackAndInjectedFormationAreTheOnlyReceiptAndNotAppliedIsNeverComplete(){
        MmNativePlan plan=Fixtures.nativePlan(); Fixtures.World full=Fixtures.fullWorld();
        MmNativeReadback rb=Fixtures.readback(full,FormationState.FORMED); assertEquals(MmAcceptanceOutcome.COMPLETE,rb.outcome()); assertTrue(rb.contentVerified()); assertFalse(rb.requiresDegrade());
        MmNativeResult result=MmNativeResult.from(plan,rb); assertTrue(result.complete()); assertEquals(MmNativePhase.COMPLETE,result.phase()); assertEquals(3,result.matched().size()); assertTrue(result.remaining().isEmpty()); assertTrue(result.unknown().isEmpty()); assertEquals("",result.code());
        assertTrue(result.evidence().contains("hash-p102")); assertTrue(result.evidence().contains("0.1.77")); assertTrue(result.evidence().contains("tick=60"));
        Fixtures.World air=new Fixtures.World(REV); MmNativeReadback none=Fixtures.readback(air,FormationState.INCOMPLETE);
        assertEquals(MmAcceptanceOutcome.NOT_APPLIED,none.outcome()); assertFalse(none.contentVerified()); assertTrue(none.requiresDegrade());
        MmNativeResult nr=MmNativeResult.from(plan,none); assertFalse(nr.complete()); assertTrue(nr.matched().isEmpty()); assertEquals(3,nr.remaining().size()); assertEquals(MmNativePhase.UNVERIFIED,nr.phase()); assertEquals(MmAcceptanceOutcome.NOT_APPLIED,nr.outcome()); assertEquals("RTS-BLD-031",nr.code());
    }
    @Test void dimensionUnloadedOutOfRangeProtectionAndStalePlanDegradeWithSpecificCodesNoPartialPlan(){
        Fixtures.World w=new Fixtures.World(REV); MmPlanMapper.Request base=Fixtures.mapRequest(Fixtures.plan(),Fixtures.mm(),Fixtures.cap(),A,B,EYE,w);
        assertDegraded(MmNativePlanMapper.map(Fixtures.nativeRequest(new MmPlanMapper.Request(base.plan(),base.mmState(),base.capability(),A,B,1,REV,base.world(),base.protection(),EYE),ALL_FEATURES,List.of(Fixtures.goodFacts()),true),Fixtures.adapter()),"RTS-BLD-015",MmDegradeReason.DIMENSION_MISMATCH,MmFallback.BLOCKED);
        Fixtures.World unloaded=new Fixtures.World(REV); unloaded.unloaded.add(W);
        assertDegraded(MmNativePlanMapper.map(Fixtures.nativeRequest(Fixtures.mapRequest(Fixtures.plan(),Fixtures.mm(),Fixtures.cap(),A,B,EYE,unloaded),ALL_FEATURES,List.of(Fixtures.goodFacts()),true),Fixtures.adapter()),"RTS-BLD-016",MmDegradeReason.CHUNK_UNLOADED,MmFallback.BLOCKED);
        assertDegraded(MmNativePlanMapper.map(Fixtures.nativeRequest(Fixtures.mapRequest(Fixtures.plan(),Fixtures.mm(),Fixtures.cap(),A,B,new GridPos(1000,64,10),new Fixtures.World(REV)),ALL_FEATURES,List.of(Fixtures.goodFacts()),true),Fixtures.adapter()),"RTS-BLD-029",MmDegradeReason.SCOPE_OR_RANGE,MmFallback.RTS_NATIVE);
        ProtectionPolicy deny=(p,a,r)->new ProtectionVerdict(ProtectionDecision.DENY,ProtectionSource.PASSIVE,"fixture deny");
        MmPlanMapper.Request denied=new MmPlanMapper.Request(base.plan(),base.mmState(),base.capability(),A,B,0,REV,w,deny,EYE);
        assertDegraded(MmNativePlanMapper.map(Fixtures.nativeRequest(denied,ALL_FEATURES,List.of(Fixtures.goodFacts()),true),Fixtures.adapter()),"RTS-BLD-017",MmDegradeReason.PROTECTION_DENIED,MmFallback.BLOCKED);
        ProtectionPolicy unknown=(p,a,r)->new ProtectionVerdict(ProtectionDecision.UNKNOWN,ProtectionSource.CLAIM,"fixture unknown");
        MmPlanMapper.Request unk=new MmPlanMapper.Request(base.plan(),base.mmState(),base.capability(),A,B,0,REV,w,unknown,EYE);
        assertDegraded(MmNativePlanMapper.map(Fixtures.nativeRequest(unk,ALL_FEATURES,List.of(Fixtures.goodFacts()),true),Fixtures.adapter()),"RTS-BLD-018",MmDegradeReason.PROTECTION_UNKNOWN,MmFallback.BLOCKED);
        Fixtures.World older=new Fixtures.World(REV-1); MmPlanMapper.Request stale=new MmPlanMapper.Request(base.plan(),base.mmState(),base.capability(),A,B,0,REV,older,base.protection(),EYE);
        assertDegraded(MmNativePlanMapper.map(Fixtures.nativeRequest(stale,ALL_FEATURES,List.of(Fixtures.goodFacts()),true),Fixtures.adapter()),"RTS-BLD-035",MmDegradeReason.PLAN_STALE,MmFallback.BLOCKED);
        MmPlanMapper.Request missingSource=new MmPlanMapper.Request(base.plan(),base.mmState(),base.capability(),null,B,0,REV,w,base.protection(),EYE);
        assertDegraded(MmNativePlanMapper.map(Fixtures.nativeRequest(missingSource,ALL_FEATURES,List.of(Fixtures.goodFacts()),true),Fixtures.adapter()),"RTS-BLD-029",MmDegradeReason.SCOPE_OR_RANGE,MmFallback.RTS_NATIVE);
    }
    static void assertDegraded(MmNativePlanMapper.Result r,String code,MmDegradeReason reason,MmFallback fallback){
        assertFalse(r.nativeAvailable()); assertNull(r.plan()); assertNotNull(r.degrade()); assertNotNull(r.evidence()); assertEquals(fallback,r.degrade().fallback()); assertEquals(code,r.degrade().code()); assertEquals(reason,r.degrade().reason());
        assertNotNull(r.degrade().detail()); assertFalse(r.degrade().automaticStart()); assertEquals(fallback==MmFallback.MANUAL_GUIDE,r.manualGuide()!=null);
    }
}
