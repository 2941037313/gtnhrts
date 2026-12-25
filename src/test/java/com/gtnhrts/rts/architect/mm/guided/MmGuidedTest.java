package com.gtnhrts.rts.architect.mm.guided;

import static org.junit.jupiter.api.Assertions.*;
import com.gtnhrts.rts.api.blueprint.*;
import com.gtnhrts.rts.api.build.*;
import com.gtnhrts.rts.api.resource.ItemKey;
import com.gtnhrts.rts.archcore.blueprint.transform.TransformMath;
import java.util.*;
import org.junit.jupiter.api.Test;

class MmGuidedTest {
    static MmGuideMappingTest.Fixtures f(){return new MmGuideMappingTest.Fixtures();}
    static MmPlanMapper.Request req(Transform mmT,String mode,GridPos mmSpan,ArraySpec planArray){
        BuildPlan p=MmGuideMappingTest.Fixtures.plan();
        if(planArray!=null)p=new BuildPlan(p.planId(),p.sourceHash(),p.dimension(),p.anchorCell(),p.pivot(),p.transform(),planArray,p.steps(),p.materialCost(),p.issues(),p.planHash(),p.worldRevision());
        MmState mm=MmGuideMappingTest.Fixtures.mm(mode,mmT,mmSpan);
        return new MmPlanMapper.Request(p,mm,MmGuideMappingTest.Fixtures.cap(),MmGuideMappingTest.A,MmGuideMappingTest.B,0,MmGuideMappingTest.REV,new MmGuideMappingTest.Fixtures.World(MmGuideMappingTest.REV),MmGuideMappingTest.Fixtures.allow(),MmGuideMappingTest.EYE);
    }
    @Test void transformArraySpanModeAndWireMaterialMisalignmentRejects028WithoutGuessing(){
        Transform other=new Transform(Face.NORTH,Face.UP,0);
        MmMapping tm=MmPlanMapper.map(req(other,"COPY",new GridPos(2,0,0),null));
        assertFalse(tm.valid());assertNull(tm.guide());assertEquals("RTS-BLD-028",tm.issues().get(0).code());
        MmMapping span=MmPlanMapper.map(req(TransformMath.identity(),"COPY",new GridPos(3,0,0),null));
        assertFalse(span.valid());assertEquals("RTS-BLD-028",span.issues().get(0).code());
        MmMapping mode=MmPlanMapper.map(req(TransformMath.identity(),"ABSORB",new GridPos(2,0,0),null));
        assertFalse(mode.valid());assertEquals("RTS-BLD-028",mode.issues().get(0).code());
        BuildPlan p=MmGuideMappingTest.Fixtures.plan();
        PlacementCell cell=new PlacementCell(MmGuideMappingTest.W,new GridPos(0,0,0),0,CellAction.PLACE,MmGuideMappingTest.BLOCK,0,MmGuideMappingTest.CONFIG,StructureRole.ANY,"wire");
        BuildPlan wire=new BuildPlan("wire","sha256:"+"a".repeat(64),0,p.anchorCell(),p.pivot(),p.transform(),new ArraySpec(1,1,1,new GridPos(0,0,0),false),
                List.of(new BuildStep(0,BuildStepKind.WIRE,List.of(cell),Set.of(),false,Map.of(MmGuideMappingTest.ITEM,1))),Map.of(MmGuideMappingTest.ITEM,1),List.of(),"hash-wire",MmGuideMappingTest.REV);
        MmState mm=MmGuideMappingTest.Fixtures.mm("COPY",TransformMath.identity(),new GridPos(0,0,0));
        MmMapping w=MmPlanMapper.map(new MmPlanMapper.Request(wire,mm,MmGuideMappingTest.Fixtures.cap(),MmGuideMappingTest.A,MmGuideMappingTest.B,0,MmGuideMappingTest.REV,new MmGuideMappingTest.Fixtures.World(MmGuideMappingTest.REV),MmGuideMappingTest.Fixtures.allow(),MmGuideMappingTest.EYE));
        assertFalse(w.valid());assertEquals("RTS-BLD-028",w.issues().get(0).code());assertTrue(w.issues().get(0).detail().contains("wire material"));
    }
    @Test void movingModeIgnoresObservedTransformSemanticsButRecordsPlanTransform(){
        Transform other=new Transform(Face.NORTH,Face.UP,0);
        MmPlanMapper.Request r=req(other,"MOVING",new GridPos(2,0,0),null);
        MmMapping m=MmPlanMapper.map(r); assertTrue(m.valid(),m.issues().toString()); assertEquals("MOVING",m.guide().placeMode());
        assertEquals(MmGuideMappingTest.Fixtures.plan().transform(),m.guide().transform());
        assertTrue(m.guide().steps().stream().anyMatch(s->s.contains("MOVING ignores transform semantics")));
    }
    @Test void singleOwnerGateBlocksNativeAndGuideCoexistenceAndOwnerSwitchNeedsConfirmAndNewRevision(){
        MmConflictGuard g=new MmConflictGuard();
        assertTrue(g.acquire("p","h",MmConflictGuard.Owner.RTS_NATIVE,"native-1",7,false).allowed());
        MmConflictGuard.Decision conflict=g.acquire("p","h",MmConflictGuard.Owner.MM_GUIDE,"guide-1",7,false);
        assertFalse(conflict.allowed()); assertEquals("RTS-BLD-032",conflict.code()); assertEquals(MmConflictGuard.Owner.RTS_NATIVE,conflict.holder().owner());
        assertFalse(g.acquire("p","h",MmConflictGuard.Owner.MM_GUIDE,"guide-1",7,true).allowed(),"same revision is not a new plan revision");
        assertFalse(g.acquire("p","h",MmConflictGuard.Owner.MM_GUIDE,"guide-1",8,false).allowed(),"owner switch needs explicit confirmation");
        assertTrue(g.acquire("p","h",MmConflictGuard.Owner.MM_GUIDE,"guide-1",8,true).allowed());
        assertEquals(MmConflictGuard.Owner.MM_GUIDE,g.holder("p","h").orElseThrow().owner()); assertFalse(g.hasActiveNative("p","h"));
        assertFalse(g.release("p","h",MmConflictGuard.Owner.RTS_NATIVE,"native-1"));
        assertTrue(g.release("p","h",MmConflictGuard.Owner.MM_GUIDE,"guide-1"));
        assertTrue(g.holder("p","h").isEmpty());
        assertTrue(g.check("p","h",MmConflictGuard.Owner.MANUAL,"manual").allowed(),"no active owner is free");
    }
    @Test void coordinatorDoesNotProduceExecutableGuideSessionWhileNativeOwnerActiveAndHonoursOwnerReplacement(){
        MmConflictGuard g=new MmConflictGuard(); MmGuidedCoordinator c=new MmGuidedCoordinator(g);
        MmPlanMapper.Request r=MmGuideMappingTest.Fixtures.request(); BuildPlan p=r.plan();
        assertTrue(g.acquire(p.planId(),p.planHash(),MmConflictGuard.Owner.RTS_NATIVE,"native-driver",r.worldRevision(),false).allowed());
        MmGuidedCoordinator.Preparation blocked=c.prepare(r,"guide-1",Set.of(MmConfirmation.APPLY_GUIDE),false,null);
        assertFalse(blocked.mapping().valid()); assertNull(blocked.mapping().guide()); assertTrue(blocked.mapping().issues().stream().anyMatch(i->i.code().equals("RTS-BLD-032")));
        assertFalse(blocked.executable()); assertNull(blocked.session()); assertEquals("RTS-BLD-032",blocked.ownership().code());
        // Replacing a stale previous owner is allowed only with REPLACE_OWNER and a newer revision.
        MmConflictGuard old=new MmConflictGuard(); old.acquire(p.planId(),p.planHash(),MmConflictGuard.Owner.RTS_NATIVE,"old",r.worldRevision()-1,false);
        MmGuidedCoordinator c2=new MmGuidedCoordinator(old);
        MmGuidedCoordinator.Preparation unconfirmed=c2.prepare(r,"guide-2",Set.of(MmConfirmation.APPLY_GUIDE),false,null);
        assertFalse(unconfirmed.mapping().valid()); assertNull(unconfirmed.mapping().guide()); assertFalse(unconfirmed.executable()); assertNull(unconfirmed.session()); assertEquals("RTS-BLD-032",unconfirmed.ownership().code());
        MmGuidedCoordinator.Preparation confirmed=c2.prepare(r,"guide-2",Set.of(MmConfirmation.APPLY_GUIDE,MmConfirmation.REPLACE_OWNER),false,null);
        assertTrue(confirmed.executable(),confirmed.ownership().detail()); assertNotNull(confirmed.session()); assertEquals(MmGuideState.PREPARED,confirmed.session().state());
        assertTrue(c2.beginNative(confirmed,Set.of(MmConfirmation.APPLY_GUIDE),r.worldRevision())); assertEquals(MmGuideState.AWAITING_NATIVE,confirmed.session().state());
        assertTrue(c2.release(confirmed)); assertTrue(old.holder(p.planId(),p.planHash()).isEmpty());
    }
    @Test void applySourceModifyBulkDemolishAndCancelExistingRequireExplicitConfirmation(){
        MmMapping m=MmPlanMapper.map(MmGuideMappingTest.Fixtures.request());
        for(MmConfirmation required:new MmConfirmation[]{MmConfirmation.APPLY_GUIDE,MmConfirmation.MODIFY_SOURCE,MmConfirmation.BULK_DEMOLISH,MmConfirmation.CANCEL_EXISTING}){
            MmGuideSession s=new MmGuideSession(m,"guide-confirm");
            for(MmConfirmation c:MmConfirmation.values())if(c!=required)s.confirm(c);
            assertFalse(s.beginNative(EnumSet.of(required, MmConfirmation.APPLY_GUIDE),m.worldRevision()),required.name());
            assertEquals(MmGuideState.PREPARED,s.state()); assertEquals("RTS-BLD-032",s.lastCode());
            s.confirm(required); assertTrue(s.beginNative(EnumSet.of(MmConfirmation.APPLY_GUIDE,required),m.worldRevision()),required.name());
            assertEquals(MmGuideState.AWAITING_NATIVE,s.state());
            assertFalse(s.confirm(MmConfirmation.BULK_DEMOLISH),"confirmations cannot be added after native start");
        }
    }
    @Test void staleRevisionBeforeNativeBlocksSession035AndNoReplayAfterTerminal(){
        MmMapping m=MmPlanMapper.map(MmGuideMappingTest.Fixtures.request());
        MmGuideSession s=new MmGuideSession(m,"guide-stale"); s.confirm(MmConfirmation.APPLY_GUIDE);
        assertFalse(s.beginNative(Set.of(MmConfirmation.APPLY_GUIDE),m.worldRevision()+1)); assertEquals(MmGuideState.BLOCKED,s.state()); assertEquals("RTS-BLD-035",s.lastCode());
        assertFalse(s.beginNative(Set.of(MmConfirmation.APPLY_GUIDE),m.worldRevision()),"blocked/stale session cannot be reused");
        MmGuideSession t=new MmGuideSession(m,"guide-ok"); t.confirm(MmConfirmation.APPLY_GUIDE); assertTrue(t.beginNative(Set.of(MmConfirmation.APPLY_GUIDE),m.worldRevision()));
        assertTrue(t.cancel()); assertEquals(MmGuideState.CANCELLED,t.state()); assertFalse(t.cancel()); assertFalse(t.beginNative(Set.of(MmConfirmation.APPLY_GUIDE),m.worldRevision()));
        assertTrue(t.lastDetail().contains("no rollback"));
    }
    // helper to silence unused-import style when fixtures evolve
    private static final ItemKey UNUSED=new ItemKey("gt:test_item",0,"");
}
