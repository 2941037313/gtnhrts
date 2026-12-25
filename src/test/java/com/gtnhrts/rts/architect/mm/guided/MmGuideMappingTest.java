package com.gtnhrts.rts.architect.mm.guided;

import static org.junit.jupiter.api.Assertions.*;
import com.gtnhrts.rts.api.blueprint.*;
import com.gtnhrts.rts.api.build.*;
import com.gtnhrts.rts.api.resource.ItemKey;
import com.gtnhrts.rts.archcore.blueprint.transform.TransformMath;
import com.gtnhrts.rts.archcore.blueprint.diff.OccupancyView;
import java.util.*;
import java.util.function.Function;
import org.junit.jupiter.api.Test;
import java.util.concurrent.CancellationException;

class MmGuideMappingTest {
    static final GridPos W=new GridPos(10,64,10), A=new GridPos(20,64,10), B=new GridPos(20,64,10), EYE=new GridPos(10,64,10);
    static final int REV=7;
    static final String BLOCK="gt:test_machine";
    static final Map<String,String> CONFIG=Map.of("mode","A");
    static final ItemKey ITEM=new ItemKey("gt:test_item",0,"");
    static final class Fixtures {
        static PlacementCell cell(int copy,GridPos target){return new PlacementCell(target,new GridPos(0,0,0),copy,CellAction.PLACE,BLOCK,0,CONFIG,StructureRole.ANY,"main");}
        static BuildPlan plan(){
            List<BuildStep> steps=List.of(
                new BuildStep(0,BuildStepKind.PLACE,List.of(cell(0,W)),Set.of(),false,Map.of(ITEM,1)),
                new BuildStep(1,BuildStepKind.PLACE,List.of(cell(1,new GridPos(12,64,10))),Set.of(0),false,Map.of(ITEM,1)),
                new BuildStep(2,BuildStepKind.PLACE,List.of(cell(2,new GridPos(14,64,10))),Set.of(1),false,Map.of(ITEM,1)));
            return new BuildPlan("plan-p101","sha256:"+"d".repeat(64),0,W,new Pivot(new GridPos(0,0,0)),TransformMath.identity(),
                new ArraySpec(3,1,1,new GridPos(2,0,0),false),steps,Map.of(ITEM,3),List.of(),"hash-p101",REV);
        }
        static MmState mm(){return mm("COPY",TransformMath.identity(),new GridPos(2,0,0));}
        static MmState mm(String mode,Transform transform,GridPos span){
            return new MmState(true,"0.1.77",ToolKind.MATTER_MANIPULATOR,3,mode,Optional.of(A),Optional.of(B),Optional.of(W),span,transform,100L,Set.of(),List.of(),55L,"fake-p100-readonly");
        }
        static ToolCapability cap(){return new ToolCapability(ToolKind.MATTER_MANIPULATOR,false,true,3,64,100L,true,Set.of("COPY","MOVING"),List.of());}
        static ProtectionPolicy allow(){return (p,a,r)->new ProtectionVerdict(ProtectionDecision.ALLOW,ProtectionSource.PASSIVE,"fixture allow");}
        static MmPlanMapper.Request request(){return request(plan(),mm(),cap(),A,B);}
        static MmPlanMapper.Request request(BuildPlan p,MmState mm,ToolCapability cap,GridPos a,GridPos b){
            return new MmPlanMapper.Request(p,mm,cap,a,b,0,REV,new World(REV),allow(),EYE);
        }
        static class World implements BuildWorldView {
            final long rev; final Map<GridPos,BlockIdentity> blocks=new HashMap<>(); final Set<GridPos> unloaded=new HashSet<>();
            World(long rev){this.rev=rev;}
            public boolean chunkLoaded(GridPos p){return !unloaded.contains(p);}
            public BlockIdentity blockAt(GridPos p){return blocks.getOrDefault(p,new BlockIdentity("minecraft:air",0,null));}
            public boolean isReplaceable(GridPos p){return false;} public String cableIdAt(GridPos p){return "";}
            public int connectionsAt(GridPos p){return 0;} public long revision(){return rev;}
        }
        static MmReadback.ConfigReader config(){return p->Optional.of(CONFIG);}
        static MmAcceptanceTest.Formation formed(){return new MmAcceptanceTest.Formation(FormationState.FORMED);}
    }
    @Test void normalMappingBuildsNonEmptyGuideFromExactPlanCornersTransformAndSignedArraySpan(){
        BuildPlan plan=Fixtures.plan(); MmState mm=Fixtures.mm(); MmMapping m=MmPlanMapper.map(new MmPlanMapper.Request(plan,mm,Fixtures.cap(),A,B,0,REV,new Fixtures.World(REV),Fixtures.allow(),EYE));
        assertTrue(m.valid()); assertTrue(m.executable()); assertTrue(m.issues().isEmpty()); assertNotNull(m.guide());
        assertEquals(plan.planId(),m.planId()); assertEquals(plan.planHash(),m.planHash()); assertEquals(0,m.sourceDimension()); assertEquals(0,m.targetDimension());
        MmGuide g=m.guide(); assertEquals("COPY",g.placeMode()); assertEquals(A,g.coordA()); assertEquals(B,g.coordB()); assertEquals(W,g.coordC());
        assertEquals(new GridPos(2,0,0),g.arraySpan()); assertEquals(plan.transform(),g.transform()); assertFalse(g.steps().isEmpty()); assertFalse(g.confirmations().isEmpty());
        assertEquals(List.of("APPLY_GUIDE","MODIFY_SOURCE","BULK_DEMOLISH","CANCEL_EXISTING","REPLACE_OWNER"),g.confirmations());
        assertTrue(g.steps().stream().anyMatch(s->s.contains(BLOCK))); assertTrue(g.steps().stream().anyMatch(s->s.contains("Required materials")));
        assertTrue(g.steps().stream().anyMatch(s->s.contains("does not click"))); assertTrue(g.steps().stream().anyMatch(s->s.contains("read back")));
        assertEquals(Arrays.asList(MmConfirmation.values()),m.confirmations()); assertEquals(plan,m.plan()); assertEquals("hash-p101",m.plan().planHash());
        assertEquals(3,m.plan().steps().size()); assertTrue(m.plan().steps().equals(plan.steps()));
    }
    @Test void arraySpanIsCountMinusOneAndPreservesNegativeStepSign(){
        assertEquals(new GridPos(2,0,0),MmPlanMapper.expectedArraySpan(new ArraySpec(3,1,1,new GridPos(2,0,0),false)));
        assertEquals(new GridPos(-2,-3,0),MmPlanMapper.expectedArraySpan(new ArraySpec(3,4,1,new GridPos(-2,-3,0),false)));
        assertEquals(new GridPos(0,0,0),MmPlanMapper.expectedArraySpan(new ArraySpec(1,1,1,new GridPos(-2,0,0),false)));
        ArraySpec arr=new ArraySpec(3,1,1,new GridPos(-2,0,0),false);
        BuildPlan plan=new BuildPlan("neg","sha256:"+"e".repeat(64),0,W,new Pivot(new GridPos(0,0,0)),TransformMath.identity(),arr,
                List.of(new BuildStep(0,BuildStepKind.PLACE,List.of(Fixtures.cell(0,W)),Set.of(),false,Map.of(ITEM,1))),Map.of(ITEM,1),List.of(),"hash-neg",REV);
        MmState mm=Fixtures.mm("COPY",TransformMath.identity(),new GridPos(-2,0,0));
        MmMapping m=MmPlanMapper.map(new MmPlanMapper.Request(plan,mm,Fixtures.cap(),A,B,0,REV,new Fixtures.World(REV),Fixtures.allow(),EYE));
        assertTrue(m.valid(),m.issues().toString()); assertEquals(new GridPos(-2,0,0),m.guide().arraySpan());
    }
    @Test void staleRevisionPlanHashOrMalformedPlanProduces035AndNoGuide(){
        BuildPlan p=Fixtures.plan(); Fixtures.World w=new Fixtures.World(REV+1);
        MmMapping changedRevision=MmPlanMapper.map(new MmPlanMapper.Request(p,Fixtures.mm(),Fixtures.cap(),A,B,0,REV,w,Fixtures.allow(),EYE));
        assertInvalid(changedRevision,"RTS-BLD-035");
        Fixtures.World worldNew=new Fixtures.World(REV); 
        MmMapping requestStale=MmPlanMapper.map(new MmPlanMapper.Request(p,Fixtures.mm(),Fixtures.cap(),A,B,0,REV+1,worldNew,Fixtures.allow(),EYE));
        assertInvalid(requestStale,"RTS-BLD-035");
        BuildPlan emptyHash=new BuildPlan(p.planId(),p.sourceHash(),p.dimension(),p.anchorCell(),p.pivot(),p.transform(),p.array(),p.steps(),p.materialCost(),p.issues(),"",p.worldRevision());
        assertInvalid(MmPlanMapper.map(new MmPlanMapper.Request(emptyHash,Fixtures.mm(),Fixtures.cap(),A,B,0,REV,new Fixtures.World(REV),Fixtures.allow(),EYE)),"RTS-BLD-035");
        BuildPlan blocking=new BuildPlan(p.planId(),p.sourceHash(),p.dimension(),p.anchorCell(),p.pivot(),p.transform(),p.array(),p.steps(),p.materialCost(),List.of(new BlueprintIssue("RTS-BLD-007",Optional.empty(),Severity.BLOCKER,"stale plan")),p.planHash(),p.worldRevision());
        assertInvalid(MmPlanMapper.map(new MmPlanMapper.Request(blocking,Fixtures.mm(),Fixtures.cap(),A,B,0,REV,new Fixtures.World(REV),Fixtures.allow(),EYE)),"RTS-BLD-035");
        assertFalse(requestStale.planHash().equals("changed"));
    }
    @Test void dimensionMismatchExplicitSourceRangeAndUnloadedCellsRejectWithSpecificCodes(){
        MmPlanMapper.Request base=Fixtures.request();
        assertInvalid(MmPlanMapper.map(new MmPlanMapper.Request(base.plan(),base.mmState(),base.capability(),A,B,1,REV,base.world(),base.protection(),EYE)),"RTS-BLD-015");
        assertInvalid(MmPlanMapper.map(new MmPlanMapper.Request(base.plan(),base.mmState(),base.capability(),null,B,0,REV,base.world(),base.protection(),EYE)),"RTS-BLD-029");
        assertInvalid(MmPlanMapper.map(new MmPlanMapper.Request(base.plan(),base.mmState(),base.capability(),new GridPos(21,64,10),B,0,REV,base.world(),base.protection(),EYE)),"RTS-BLD-029");
        PlacementCell outside=new PlacementCell(W,new GridPos(1,0,0),0,CellAction.PLACE,BLOCK,0,CONFIG,StructureRole.ANY,"main");
        BuildPlan badSource=new BuildPlan(base.plan().planId(),base.plan().sourceHash(),0,W,base.plan().pivot(),base.plan().transform(),base.plan().array(),
                List.of(new BuildStep(0,BuildStepKind.PLACE,List.of(outside),Set.of(),false,Map.of(ITEM,1))),Map.of(ITEM,1),List.of(),"hash-p101",REV);
        assertInvalid(MmPlanMapper.map(new MmPlanMapper.Request(badSource,base.mmState(),base.capability(),A,B,0,REV,base.world(),base.protection(),EYE)),"RTS-BLD-029");
        Fixtures.World unloadedTarget=new Fixtures.World(REV); unloadedTarget.unloaded.add(W);
        assertInvalid(MmPlanMapper.map(new MmPlanMapper.Request(base.plan(),base.mmState(),base.capability(),A,B,0,REV,unloadedTarget,base.protection(),EYE)),"RTS-BLD-016");
        Fixtures.World unloadedSource=new Fixtures.World(REV); unloadedSource.unloaded.add(A);
        assertInvalid(MmPlanMapper.map(new MmPlanMapper.Request(base.plan(),base.mmState(),base.capability(),A,B,0,REV,unloadedSource,base.protection(),EYE)),"RTS-BLD-016");
    }
    @Test void outOfRangeAndProtectionUnknownOrDeniedReject017018029WithoutGuideOrMaterialCharge(){
        MmPlanMapper.Request base=Fixtures.request();
        MmMapping far=MmPlanMapper.map(new MmPlanMapper.Request(base.plan(),base.mmState(),base.capability(),A,B,0,REV,base.world(),base.protection(),new GridPos(100,64,10)));
        assertInvalid(far,"RTS-BLD-029");
        ProtectionPolicy deny=(p,a,r)->new ProtectionVerdict(ProtectionDecision.DENY,ProtectionSource.PASSIVE,"fixture protected");
        ProtectionPolicy unknown=(p,a,r)->new ProtectionVerdict(ProtectionDecision.UNKNOWN,ProtectionSource.CLAIM,"fixture unreadable");
        assertInvalid(MmPlanMapper.map(new MmPlanMapper.Request(base.plan(),base.mmState(),base.capability(),A,B,0,REV,base.world(),deny,EYE)),"RTS-BLD-017");
        assertInvalid(MmPlanMapper.map(new MmPlanMapper.Request(base.plan(),base.mmState(),base.capability(),A,B,0,REV,base.world(),unknown,EYE)),"RTS-BLD-018");
        assertInvalid(MmPlanMapper.map(new MmPlanMapper.Request(base.plan(),base.mmState(),base.capability(),A,B,0,REV,base.world(),null,EYE)),"RTS-BLD-018");
        assertInvalid(MmPlanMapper.map(new MmPlanMapper.Request(base.plan(),base.mmState(),base.capability(),A,B,0,REV,base.world(),(p,a,r)->{throw new IllegalStateException("protect down");},EYE)),"RTS-BLD-018");
        assertEquals(3,base.plan().materialCost().get(ITEM)); assertEquals(100L,base.mmState().charge());
    }
    @Test void undetectedUnavailableOrNonExecutableMmStateRejects027028(){
        MmPlanMapper.Request base=Fixtures.request();
        MmState absent=new MmState(false,"0.1.77",ToolKind.MATTER_MANIPULATOR,3,"COPY",Optional.of(A),Optional.of(B),Optional.of(W),new GridPos(2,0,0),TransformMath.identity(),100,Set.of(),List.of(),55L,"fake");
        assertInvalid(MmPlanMapper.map(new MmPlanMapper.Request(base.plan(),absent,base.capability(),A,B,0,REV,base.world(),base.protection(),EYE)),"RTS-BLD-027");
        ToolCapability noExec=new ToolCapability(ToolKind.MATTER_MANIPULATOR,false,false,3,64,100,true,Set.of("COPY"),List.of("RTS-BLD-028:NO_CHARGE"));
        MmState denied=Fixtures.mm(); denied=new MmState(true,"0.1.77",ToolKind.MATTER_MANIPULATOR,3,"COPY",denied.coordA(),denied.coordB(),denied.coordC(),denied.arraySpan(),denied.transform(),100,Set.of(),List.of("RTS-BLD-028:NO_CHARGE"),55L,"fake");
        assertInvalid(MmPlanMapper.map(new MmPlanMapper.Request(base.plan(),denied,noExec,A,B,0,REV,base.world(),base.protection(),EYE)),"RTS-BLD-028");
        assertInvalid(MmPlanMapper.map(new MmPlanMapper.Request(base.plan(),base.mmState(),null,A,B,0,REV,base.world(),base.protection(),EYE)),"RTS-BLD-028");
        MmState emptyVersion=new MmState(true,"",ToolKind.MATTER_MANIPULATOR,3,"COPY",Optional.of(A),Optional.of(B),Optional.of(W),new GridPos(2,0,0),TransformMath.identity(),100,Set.of(),List.of(),55L,"fake");
        assertInvalid(MmPlanMapper.map(new MmPlanMapper.Request(base.plan(),emptyVersion,base.capability(),A,B,0,REV,base.world(),base.protection(),EYE)),"RTS-BLD-027");
    }
    @Test void explicitOccupancyOnTargetBlocksWith032WhileProjectionLikeEmptyViewDoesNot(){
        MmPlanMapper.Request base=Fixtures.request();
        OccupancyView occupied=pos->pos.equals(W)?List.of(new Occupancy(W,OccupancyKind.BUILD_JOB,"other-owner",REV)):List.of();
        MmMapping blocked=MmPlanMapper.map(new MmPlanMapper.Request(base.plan(),base.mmState(),base.capability(),A,B,0,REV,base.world(),base.protection(),EYE,occupied));
        assertInvalid(blocked,"RTS-BLD-032"); assertEquals(W,blocked.issues().get(0).pos());
        MmMapping free=MmPlanMapper.map(new MmPlanMapper.Request(base.plan(),base.mmState(),base.capability(),A,B,0,REV,base.world(),base.protection(),EYE,OccupancyView.none()));
        assertTrue(free.valid()); assertTrue(free.executable());
    }
    @Test void cancelledMappingDoesNotReturnPartialExecutableGuide(){
        assertThrows(CancellationException.class,()->MmPlanMapper.map(Fixtures.request(),()->true));
        MmMapping good=MmPlanMapper.map(Fixtures.request(),()->false); assertTrue(good.valid());
    }
    private static void assertInvalid(MmMapping m,String code){assertFalse(m.valid());assertFalse(m.executable());assertNull(m.guide());assertTrue(m.issues().stream().anyMatch(i->i.code().equals(code)),()->"expected "+code+" got "+m.issues());assertFalse(m.issues().isEmpty());assertFalse(m.issues().get(0).messageKey().isEmpty());}
}
