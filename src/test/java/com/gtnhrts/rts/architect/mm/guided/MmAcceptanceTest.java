package com.gtnhrts.rts.architect.mm.guided;

import static org.junit.jupiter.api.Assertions.*;
import com.gtnhrts.rts.api.blueprint.*;
import com.gtnhrts.rts.api.build.*;
import java.util.*;
import org.junit.jupiter.api.Test;
import java.util.concurrent.CancellationException;

class MmAcceptanceTest {
    static final GridPos P0=MmGuideMappingTest.W, P1=new GridPos(12,64,10), P2=new GridPos(14,64,10);
    static final class Formation implements FormationVerifier {
        final FormationState state; final Set<Integer> unknownCopies; final List<Integer> called=new ArrayList<>();
        Formation(FormationState state){this(state,Set.of());}
        Formation(FormationState state,Set<Integer> unknownCopies){this.state=state;this.unknownCopies=unknownCopies;}
        @Override public FormationResult verify(StructureSpec spec,BuildSite site,int copyIndex,BuildWorldView view){
            called.add(copyIndex); FormationState s=unknownCopies.contains(copyIndex)?FormationState.UNKNOWN:state;
            return new FormationResult(s,site.anchorCell(),List.of(),"fake-structure-lib-readback");
        }
    }
    static StructureSpec spec(){return new StructureSpec("p101-test","P101 acceptance fixture",new GridPos(1,1,1),Map.of(),Optional.empty(),new Pivot(new GridPos(0,0,0)),false,Set.of());}
    static BuildSite site(){return new BuildSite("site-p101",0,P0,new GridPos(10,64,10),new GridPos(14,64,10),MmGuideMappingTest.REV,55,true);}
    static MmGuideMappingTest.Fixtures.World fullWorld(){
        MmGuideMappingTest.Fixtures.World w=new MmGuideMappingTest.Fixtures.World(MmGuideMappingTest.REV);
        for(GridPos p:List.of(P0,P1,P2))w.blocks.put(p,new BlockIdentity(MmGuideMappingTest.BLOCK,0,null));
        return w;
    }
    static MmReadback readback(MmGuideMappingTest.Fixtures.World w){return MmReadback.capture(MmGuideMappingTest.Fixtures.plan(),w,MmGuideMappingTest.Fixtures.mm(),55,MmGuideMappingTest.Fixtures.config());}
    static MmReadback readback(MmGuideMappingTest.Fixtures.World w,MmReadback.ConfigReader reader){return MmReadback.capture(MmGuideMappingTest.Fixtures.plan(),w,MmGuideMappingTest.Fixtures.mm(),55,reader);}
    @Test void completeAcceptanceRequiresEveryReadbackMatchAndInjectedFormationFormedNotNativeCompletion(){
        MmGuideMappingTest.Fixtures.World w=fullWorld(); MmReadback rb=readback(w);
        assertEquals(3,rb.cells().size()); assertTrue(rb.cells().stream().allMatch(c->c.status()==MmReadback.Status.MATCHED)); assertFalse(rb.interrupted());
        Formation formation=new Formation(FormationState.FORMED);
        MmAcceptanceVerifier.Result r=MmAcceptanceVerifier.verify(MmGuideMappingTest.Fixtures.plan(),rb,formation,spec(),site(),w);
        assertEquals(MmAcceptanceOutcome.COMPLETE,r.outcome()); assertTrue(r.complete()); assertEquals("",r.code());
        assertTrue(r.code().isEmpty()); assertEquals(FormationState.FORMED,r.acceptance().state()); assertEquals(List.of(P0,P1,P2),r.acceptance().matched()); assertTrue(r.acceptance().remaining().isEmpty());
        assertEquals(List.of(0,1,2),formation.called,"each array copy must be formation-confirmed");
        String ev=r.acceptance().evidence(); assertTrue(ev.contains("0.1.77")); assertTrue(ev.contains("fake-p100-readonly")); assertTrue(ev.contains("hash-p101")); assertTrue(ev.contains("tick=55")); assertTrue(ev.contains("revision=7"));
        assertEquals(r.evidence(),MmGuidedEvidence.from(rb,r.evidence().detail())); assertEquals(rb.planId(),r.evidence().planId());
    }
    @Test void partialAndNotAppliedComeOnlyFromWorldReadbackWithRemainingListed(){
        MmGuideMappingTest.Fixtures.World partial=fullWorld(); partial.blocks.put(P1,new BlockIdentity("minecraft:dirt",0,null));
        MmReadback prb=readback(partial); assertEquals(MmReadback.Status.MISMATCHED,prb.cells().stream().filter(c->c.pos().equals(P1)).findFirst().orElseThrow().status());
        MmAcceptanceVerifier.Result pr=MmAcceptanceVerifier.verify(MmGuideMappingTest.Fixtures.plan(),prb,new Formation(FormationState.INCOMPLETE),spec(),site(),partial);
        assertEquals(MmAcceptanceOutcome.PARTIAL,pr.outcome()); assertEquals("RTS-BLD-012",pr.code()); assertEquals(FormationState.INCOMPLETE,pr.acceptance().state());
        assertEquals(List.of(P0,P2),pr.acceptance().matched()); assertEquals(List.of(P1),pr.acceptance().remaining()); assertFalse(pr.complete());
        MmGuideMappingTest.Fixtures.World none=new MmGuideMappingTest.Fixtures.World(MmGuideMappingTest.REV);
        MmAcceptanceVerifier.Result nr=MmAcceptanceVerifier.verify(MmGuideMappingTest.Fixtures.plan(),readback(none),new Formation(FormationState.INCOMPLETE),spec(),site(),none);
        assertEquals(MmAcceptanceOutcome.NOT_APPLIED,nr.outcome()); assertTrue(nr.acceptance().matched().isEmpty()); assertEquals(List.of(P0,P1,P2),nr.acceptance().remaining()); assertEquals("",nr.code()); assertFalse(nr.complete());
    }
    @Test void readbackComparesBlockIdMetaAndExpectedConfig(){
        MmGuideMappingTest.Fixtures.World meta=fullWorld(); meta.blocks.put(P1,new BlockIdentity(MmGuideMappingTest.BLOCK,1,null));
        assertEquals(MmReadback.Status.MISMATCHED,readback(meta).cells().stream().filter(c->c.pos().equals(P1)).findFirst().orElseThrow().status());
        MmReadback cfg=readback(fullWorld(),p->Optional.of(p.equals(P1)?Map.of("mode","B"):MmGuideMappingTest.CONFIG));
        assertEquals(MmReadback.Status.MISMATCHED,cfg.cells().stream().filter(c->c.pos().equals(P1)).findFirst().orElseThrow().status());
        MmAcceptanceVerifier.Result r=MmAcceptanceVerifier.verify(MmGuideMappingTest.Fixtures.plan(),cfg,new Formation(FormationState.INCOMPLETE),spec(),site(),fullWorld());
        assertEquals(MmAcceptanceOutcome.PARTIAL,r.outcome()); assertEquals(List.of(P1),r.acceptance().remaining());
    }
    @Test void unloadedUnreadableOrMissingConfigNeverCountsAsAirOrSuccessAndCachesNothing(){
        MmGuideMappingTest.Fixtures.World unloaded=fullWorld(); unloaded.unloaded.add(P1);
        MmReadback urb=readback(unloaded); assertEquals(MmReadback.Status.UNLOADED,urb.cells().stream().filter(c->c.pos().equals(P1)).findFirst().orElseThrow().status());
        MmAcceptanceVerifier.Result ur=MmAcceptanceVerifier.verify(MmGuideMappingTest.Fixtures.plan(),urb,new Formation(FormationState.FORMED),spec(),site(),unloaded);
        assertEquals(MmAcceptanceOutcome.UNVERIFIED,ur.outcome()); assertFalse(ur.complete()); assertEquals("RTS-BLD-031",ur.code()); assertTrue(ur.acceptance().remaining().contains(P1)); assertFalse(ur.acceptance().matched().contains(P1));
        MmGuideMappingTest.Fixtures.World unreadable=fullWorld(); unreadable.blocks.put(P1,null);
        MmReadback rbr=readback(unreadable); assertEquals(MmReadback.Status.UNREADABLE,rbr.cells().stream().filter(c->c.pos().equals(P1)).findFirst().orElseThrow().status());
        MmAcceptanceVerifier.Result rr=MmAcceptanceVerifier.verify(MmGuideMappingTest.Fixtures.plan(),rbr,new Formation(FormationState.FORMED),spec(),site(),unreadable);
        assertEquals(MmAcceptanceOutcome.UNVERIFIED,rr.outcome()); assertEquals("RTS-BLD-031",rr.code());
        MmReadback missingCfg=readback(fullWorld(),p->p.equals(P1)?Optional.empty():Optional.of(MmGuideMappingTest.CONFIG));
        assertEquals(MmReadback.Status.UNREADABLE,missingCfg.cells().stream().filter(c->c.pos().equals(P1)).findFirst().orElseThrow().status());
        assertEquals(MmAcceptanceOutcome.UNVERIFIED,MmAcceptanceVerifier.verify(MmGuideMappingTest.Fixtures.plan(),missingCfg,new Formation(FormationState.FORMED),spec(),site(),fullWorld()).outcome());
        MmReadback noReader=readback(fullWorld(),null); assertTrue(noReader.cells().stream().allMatch(c->c.status()==MmReadback.Status.UNREADABLE));
        // Re-read after the world becomes complete: no cached failure or cached success.
        MmAcceptanceVerifier.Result healed=MmAcceptanceVerifier.verify(MmGuideMappingTest.Fixtures.plan(),readback(fullWorld()),new Formation(FormationState.FORMED),spec(),site(),fullWorld());
        assertEquals(MmAcceptanceOutcome.COMPLETE,healed.outcome());
    }
    @Test void allCellsMatchedWithoutFormationFormedOrWithUnknownVerificationIs031Unverified(){
        MmGuideMappingTest.Fixtures.World w=fullWorld(); MmReadback rb=readback(w);
        MmAcceptanceVerifier.Result incomplete=MmAcceptanceVerifier.verify(MmGuideMappingTest.Fixtures.plan(),rb,new Formation(FormationState.INCOMPLETE),spec(),site(),w);
        assertEquals(MmAcceptanceOutcome.UNVERIFIED,incomplete.outcome()); assertEquals("RTS-BLD-031",incomplete.code()); assertEquals(FormationState.INCOMPLETE,incomplete.acceptance().state()); assertFalse(incomplete.complete());
        MmAcceptanceVerifier.Result unknownCopy=MmAcceptanceVerifier.verify(MmGuideMappingTest.Fixtures.plan(),rb,new Formation(FormationState.FORMED,Set.of(1)),spec(),site(),w);
        assertEquals(MmAcceptanceOutcome.UNVERIFIED,unknownCopy.outcome()); assertEquals(FormationState.UNKNOWN,unknownCopy.acceptance().state());
        MmAcceptanceVerifier.Result noVerifier=MmAcceptanceVerifier.verify(MmGuideMappingTest.Fixtures.plan(),rb,null,spec(),site(),w);
        assertEquals(MmAcceptanceOutcome.UNVERIFIED,noVerifier.outcome()); assertEquals(FormationState.UNKNOWN,noVerifier.acceptance().state());
        FormationVerifier throwing=(s,si,c,v)->{throw new IllegalStateException("structure read failed");};
        MmAcceptanceVerifier.Result thrown=MmAcceptanceVerifier.verify(MmGuideMappingTest.Fixtures.plan(),rb,throwing,spec(),site(),w);
        assertEquals(MmAcceptanceOutcome.UNVERIFIED,thrown.outcome()); assertEquals("RTS-BLD-031",thrown.code());
    }
    @Test void stalePlanRevisionOrReadbackHashIs035UnverifiedNotSuccess(){
        MmGuideMappingTest.Fixtures.World w=fullWorld(); MmReadback rb=readback(w);
        MmAcceptanceVerifier.Result staleView=MmAcceptanceVerifier.verify(MmGuideMappingTest.Fixtures.plan(),rb,new Formation(FormationState.FORMED),spec(),site(),new MmGuideMappingTest.Fixtures.World(MmGuideMappingTest.REV+1));
        assertEquals(MmAcceptanceOutcome.UNVERIFIED,staleView.outcome()); assertEquals("RTS-BLD-035",staleView.code()); assertEquals(FormationState.UNKNOWN,staleView.acceptance().state()); assertFalse(staleView.complete());
        MmReadback wrongHash=new MmReadback(rb.planId(),"wrong-hash",rb.worldRevision(),rb.observedAtTick(),rb.mmState(),rb.cells(),false,"",rb.evidence());
        MmAcceptanceVerifier.Result hash=MmAcceptanceVerifier.verify(MmGuideMappingTest.Fixtures.plan(),wrongHash,new Formation(FormationState.FORMED),spec(),site(),w);
        assertEquals(MmAcceptanceOutcome.UNVERIFIED,hash.outcome()); assertEquals("RTS-BLD-035",hash.code());
    }
    @Test void interruptedReadbackReportsMatchedAndRemainingButNeverSuccess(){
        MmGuideMappingTest.Fixtures.World w=fullWorld(); MmReadback rb=readback(w).withInterrupted("energy lost/native released");
        MmAcceptanceVerifier.Result r=MmAcceptanceVerifier.verify(MmGuideMappingTest.Fixtures.plan(),rb,new Formation(FormationState.FORMED),spec(),site(),w);
        assertEquals(MmAcceptanceOutcome.INTERRUPTED,r.outcome()); assertEquals("RTS-BLD-030",r.code()); assertFalse(r.complete());
        assertEquals(3,r.acceptance().matched().size()); assertTrue(r.acceptance().remaining().isEmpty()); assertTrue(r.evidence().detail().contains("energy lost"));
        MmGuideMappingTest.Fixtures.World partial=fullWorld(); partial.blocks.put(P1,new BlockIdentity("minecraft:dirt",0,null));
        MmAcceptanceVerifier.Result pr=MmAcceptanceVerifier.verify(MmGuideMappingTest.Fixtures.plan(),readback(partial).withInterrupted("out_of_eu"),new Formation(FormationState.INCOMPLETE),spec(),site(),partial);
        assertEquals(MmAcceptanceOutcome.INTERRUPTED,pr.outcome()); assertEquals(2,pr.acceptance().matched().size()); assertEquals(List.of(P1),pr.acceptance().remaining());
    }
    @Test void cancelledReadbackThrowsInsteadOfReturningPartialEvidence(){
        assertThrows(CancellationException.class,()->MmReadback.capture(MmGuideMappingTest.Fixtures.plan(),fullWorld(),MmGuideMappingTest.Fixtures.mm(),55,MmGuideMappingTest.Fixtures.config(),()->true));
        MmReadback ok=MmReadback.capture(MmGuideMappingTest.Fixtures.plan(),fullWorld(),MmGuideMappingTest.Fixtures.mm(),55,MmGuideMappingTest.Fixtures.config(),()->false);
        assertEquals(3,ok.cells().size());
    }
}
