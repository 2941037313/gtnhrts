package com.gtnhrts.rts.test.archcore.safety;

import static org.junit.jupiter.api.Assertions.*;
import com.gtnhrts.rts.api.blueprint.GridPos;
import com.gtnhrts.rts.api.build.ProtectionDecision;
import com.gtnhrts.rts.api.build.ProtectionSource;
import com.gtnhrts.rts.api.build.ProtectionVerdict;
import com.gtnhrts.rts.api.storage.Confidence;
import com.gtnhrts.rts.archcore.safety.*;
import java.util.Optional;
import org.junit.jupiter.api.Test;

class WorkInProgressTest {
    static final GridPos P=new GridPos(4,5,6);
    static WorkInProgressGuard guard(WorkFacts state,long revision){return new WorkInProgressGuard((p,r)->state==null?Optional.empty():Optional.of(state));}
    @Test void runningContentsEnergyAndActiveProcessDeny017WithInProgressSource(){
        for(WorkFacts.WorkState s:new WorkFacts.WorkState[]{WorkFacts.WorkState.RUNNING,WorkFacts.WorkState.HAS_CONTENTS,WorkFacts.WorkState.HAS_ENERGY,WorkFacts.WorkState.ACTIVE_PROCESS}){
            WorkInProgressGuard g=guard(new WorkFacts(P,s,5,"fixture"),5); ProtectionVerdict v=g.check(P,SafetyAction.REMOVE,5);
            assertEquals(ProtectionDecision.DENY,v.decision(),s.name()); assertEquals(ProtectionSource.IN_PROGRESS,v.source());
            SafetyVerdict ev=g.evaluate(P,SafetyAction.REMOVE,5); assertEquals(ProtectionDecision.DENY,ev.decision()); assertEquals("RTS-BLD-017",ev.code());
        }
    }
    @Test void unknownMissingStaleOrMismatchedFactsAre018NeverIdleOrEmpty(){
        for(WorkInProgressGuard g:new WorkInProgressGuard[]{
                guard(new WorkFacts(P,WorkFacts.WorkState.UNKNOWN,5,"fixture"),5),
                guard(new WorkFacts(P,WorkFacts.WorkState.IDLE_EMPTY,4,"fixture"),5),
                guard(null,5),
                guard(new WorkFacts(new GridPos(1,1,1),WorkFacts.WorkState.IDLE_EMPTY,5,"fixture"),5)}){
            ProtectionVerdict v=g.check(P,SafetyAction.PLACE,5); assertEquals(ProtectionDecision.UNKNOWN,v.decision());
            SafetyVerdict ev=g.evaluate(P,SafetyAction.PLACE,5); assertEquals("RTS-BLD-018",ev.code());
        }
        WorkFactsSource throwing=(p,r)->{throw new IllegalStateException("down");};
        assertEquals(ProtectionDecision.UNKNOWN,new WorkInProgressGuard(throwing).check(P,SafetyAction.PLACE,5).decision());
    }
    @Test void freshIdleEmptyAllowsAndAdjacentCellsAreNeverInferredFromAnotherMachinesFacts(){
        WorkFactsSource onlyOne=(p,r)->p.equals(P)?Optional.of(new WorkFacts(P,WorkFacts.WorkState.IDLE_EMPTY,r,"fixture")):Optional.empty();
        WorkInProgressGuard g=new WorkInProgressGuard(onlyOne);
        ProtectionVerdict fresh=g.check(P,SafetyAction.PLACE,5); assertEquals(ProtectionDecision.ALLOW,fresh.decision()); assertTrue(g.evaluate(P,SafetyAction.PLACE,5).allowed());
        ProtectionVerdict neighbor=g.check(new GridPos(P.x()+1,P.y(),P.z()),SafetyAction.PLACE,5); assertEquals(ProtectionDecision.UNKNOWN,neighbor.decision(),"neighbor machine/idle inference forbidden");
    }
    @Test void containerConfidenceAndRevisionFreshnessAreTrustedOnlyWhenConfirmedOrObserved(){
        ContainerFacts confirmed=new ContainerFacts(true,true,true,false,false,Confidence.CONFIRMED,8);
        assertTrue(confirmed.freshTrusted(8)); assertFalse(confirmed.freshTrusted(9));
        assertTrue(new ContainerFacts(true,true,true,false,false,Confidence.OBSERVED,8).freshTrusted(8));
        assertFalse(new ContainerFacts(true,true,true,false,false,Confidence.ESTIMATED,8).freshTrusted(8));
        assertFalse(new ContainerFacts(true,true,true,false,false,Confidence.UNKNOWN,8).freshTrusted(8));
        assertFalse(ContainerFacts.unknown(8).contentsKnown());
    }
}
