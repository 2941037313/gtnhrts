package com.gtnhrts.rts.test.archcore.safety;

import static org.junit.jupiter.api.Assertions.*;
import com.gtnhrts.rts.api.blueprint.GridPos;
import com.gtnhrts.rts.api.build.*;
import com.gtnhrts.rts.archcore.safety.*;
import java.util.*;
import org.junit.jupiter.api.Test;

class OccupancyLedgerTest {
    static final GridPos A=new GridPos(0,0,0), B=new GridPos(1,0,0);
    static Occupancy occ(GridPos p,OccupancyKind k,String owner,long rev){return new Occupancy(p,k,owner,rev);}
    @Test void explicitDeclarationIsIdempotentAndProjectionNeverBlocks(){
        OccupancyLedger l=new OccupancyLedger();
        assertTrue(l.declare(occ(A,OccupancyKind.BUILD_JOB,"player:a",5)).isEmpty());
        assertTrue(l.declare(occ(A,OccupancyKind.BUILD_JOB,"player:a",5)).isEmpty());
        assertEquals(1,l.at(A).size()); assertEquals(5,l.revision());
        assertTrue(l.declare(occ(A,OccupancyKind.PROJECTION,"viewer:x",5)).isEmpty());
        assertEquals(2,l.activeAt(A).size()); assertEquals(1,l.at(A).size(),"P081 OccupancyView must not see read-only PROJECTION as occupancy");
        assertTrue(l.conflicts(A,"player:b",OccupancyKind.BUILD_JOB,5).stream().anyMatch(c->!c.stale()));
        assertTrue(l.at(B).isEmpty()); assertTrue(l.conflicts(B,"player:b",OccupancyKind.BUILD_JOB,5).isEmpty(),"adjacent cells are never inferred occupied");
        assertTrue(l.declare(occ(B,OccupancyKind.DEMOLITION,"player:b",5)).isEmpty()); assertEquals(1,l.at(B).size());
    }
    @Test void differentOwnersBuildJobAndDemolitionAreMutuallyExclusiveWhileSameOwnerIsAllowed(){
        OccupancyLedger l=new OccupancyLedger(); assertTrue(l.declare(occ(A,OccupancyKind.BUILD_JOB,"owner:a",3)).isEmpty());
        List<OccupancyConflict> c=l.conflicts(A,"owner:b",OccupancyKind.DEMOLITION,3); assertEquals(1,c.size()); assertEquals("RTS-BLD-032",c.get(0).code()); assertFalse(c.get(0).stale());
        List<OccupancyConflict> refused=l.declare(occ(A,OccupancyKind.DEMOLITION,"owner:b",3)); assertFalse(refused.isEmpty()); assertEquals(1,l.at(A).size(),"conflicting declaration was not inserted");
        assertTrue(l.declare(occ(A,OccupancyKind.DEMOLITION,"owner:a",3)).isEmpty(),"same owner may hold another kind"); assertEquals(2,l.at(A).size());
        assertTrue(l.declare(occ(A,OccupancyKind.PLAYER_CLAIM,"player:p",3)).isEmpty()); assertTrue(l.conflicts(A,"owner:c",OccupancyKind.BUILD_JOB,3).stream().anyMatch(x->x.conflicting().get(0).kind()==OccupancyKind.BUILD_JOB));
    }
    @Test void staleDeclarationsAndSnapshotsReport032WhileFreshProtectiveKindsDeny017NotGrantPermission(){
        OccupancyLedger l=new OccupancyLedger(); assertTrue(l.declare(occ(A,OccupancyKind.BUILD_JOB,"owner:a",5)).isEmpty());
        assertTrue(l.snapshot(5).stale()==false); assertTrue(l.snapshot(6).stale()); assertEquals(1,l.snapshot(6).entries().size());
        List<OccupancyConflict> stale=l.conflicts(A,"owner:b",OccupancyKind.BUILD_JOB,6); assertFalse(stale.isEmpty()); assertTrue(stale.get(0).stale()); assertEquals("RTS-BLD-032",stale.get(0).code());
        List<OccupancyConflict> oldDecl=l.declare(occ(A,OccupancyKind.DEMOLITION,"owner:b",4)); assertFalse(oldDecl.isEmpty()); assertTrue(oldDecl.get(0).stale()); assertEquals(1,l.at(A).size());
        assertTrue(l.declare(occ(B,OccupancyKind.PLAYER_CLAIM,"player:p",5)).isEmpty());
        assertEquals(ProtectionDecision.DENY,l.check(B,SafetyAction.PLACE,5).decision()); assertEquals(ProtectionSource.CLAIM,l.check(B,SafetyAction.PLACE,5).source());
        assertTrue(l.declare(occ(new GridPos(2,0,0),OccupancyKind.PASSIVE_LINE,"line:x",5)).isEmpty());
        assertEquals(ProtectionDecision.DENY,l.check(new GridPos(2,0,0),SafetyAction.PLACE,5).decision()); assertEquals(ProtectionSource.PASSIVE_LINE,l.check(new GridPos(2,0,0),SafetyAction.PLACE,5).source());
        SafetyPolicy p=ProtectionPolicyTest.policy(List.of(ProtectionPolicyTest.passiveAllow()),ProtectionPolicyTest.idleWip(),l);
        SafetyVerdict viaPolicy=p.evaluate(new SafetyRequest(ProtectionPolicyTest.ACTOR,com.gtnhrts.rts.api.core.CommandOrigin.PLAYER_UI,ProtectionPolicyTest.SCOPE,0,5L,SafetyAction.PLACE,B,null));
        assertEquals(ProtectionDecision.DENY,viaPolicy.decision()); assertEquals(ProtectionSource.CLAIM,viaPolicy.source()); assertEquals("RTS-BLD-017",viaPolicy.code());
    }
    @Test void releaseIsOwnerScopedAndRecoverRequiresExplicitCalls(){
        OccupancyLedger l=new OccupancyLedger(); l.declare(occ(A,OccupancyKind.BUILD_JOB,"owner:a",2)); l.declare(occ(B,OccupancyKind.DEMOLITION,"owner:b",2));
        assertEquals(0,l.release("owner:x",List.of(A,B),2)); assertEquals(2,l.at(A).size()+l.at(B).size());
        assertEquals(1,l.release("owner:a",List.of(A),2)); assertTrue(l.at(A).isEmpty()); assertEquals(1,l.at(B).size());
        assertThrows(IllegalArgumentException.class,()->l.recover(List.of(occ(A,OccupancyKind.BUILD_JOB,"owner:a",3),occ(A,OccupancyKind.DEMOLITION,"owner:b",3))));
        OccupancyLedger r=new OccupancyLedger(); List<Occupancy> recovered=List.of(occ(A,OccupancyKind.BUILD_JOB,"owner:a",2));
        assertEquals(recovered,r.recover(recovered)); assertEquals(1,r.at(A).size()); assertEquals(2,r.revision());
    }
}
