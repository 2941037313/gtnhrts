package com.gtnhrts.rts.architect.mm.guided;

import static org.junit.jupiter.api.Assertions.*;
import com.gtnhrts.rts.api.build.*;
import java.util.*;
import org.junit.jupiter.api.Test;

class MmInterruptTest {
    @Test void energyLossReleaseDisconnectAndOutOfRangeInterruptWith030NoReplayNeedsNewConfirmation(){
        for(MmInterruptPolicy.Trigger trigger:new MmInterruptPolicy.Trigger[]{MmInterruptPolicy.Trigger.ENERGY_LOST,MmInterruptPolicy.Trigger.RELEASED,MmInterruptPolicy.Trigger.DISCONNECTED,MmInterruptPolicy.Trigger.OUT_OF_RANGE}){
            MmInterruptPolicy.Decision d=MmInterruptPolicy.decide(trigger);
            assertEquals(MmGuideState.INTERRUPTED,d.state()); assertEquals("RTS-BLD-030",d.code()); assertFalse(d.messageKey().isEmpty()); assertTrue(d.detail().contains(trigger.name()));
            assertFalse(d.replayAllowed()); assertTrue(d.requiresNewPlanConfirmation());
        }
        MmInterruptPolicy.Decision c=MmInterruptPolicy.decide(MmInterruptPolicy.Trigger.CANCELLED);
        assertEquals(MmGuideState.CANCELLED,c.state()); assertEquals("",c.code()); assertFalse(c.replayAllowed()); assertTrue(c.requiresNewPlanConfirmation());
        MmInterruptPolicy.Decision u=MmInterruptPolicy.decide(MmInterruptPolicy.Trigger.UNKNOWN);
        assertEquals(MmGuideState.BLOCKED,u.state()); assertEquals("RTS-BLD-032",u.code()); assertFalse(u.replayAllowed());
        assertEquals(MmGuideState.BLOCKED,MmInterruptPolicy.decide(null).state());
    }
    @Test void interruptedAttemptReportsCompletedAndRemainingFromReadbackButNeverSuccessAndCannotAutoReplay(){
        MmGuidedCoordinator c=new MmGuidedCoordinator(new MmConflictGuard());
        MmGuidedCoordinator.Preparation p=c.prepare(MmGuideMappingTest.Fixtures.request(),"guide-interrupt",Set.of(MmConfirmation.APPLY_GUIDE),false,null);
        assertTrue(p.executable()); assertTrue(c.beginNative(p,Set.of(MmConfirmation.APPLY_GUIDE),MmGuideMappingTest.REV));
        MmGuideSession s=p.session(); assertEquals(MmGuideState.AWAITING_NATIVE,s.state());
        MmGuideMappingTest.Fixtures.World world=MmAcceptanceTest.fullWorld(); world.blocks.put(MmAcceptanceTest.P2,new BlockIdentity("minecraft:air",0,null));
        MmReadback rb=MmReadback.capture(p.mapping().plan(),world,p.mapping().mmState(),66,MmGuideMappingTest.Fixtures.config()).withInterrupted("energy lost / out_of_eu");
        MmAcceptanceVerifier.Result result=MmAcceptanceVerifier.verify(p.mapping().plan(),rb,new MmAcceptanceTest.Formation(FormationState.INCOMPLETE),MmAcceptanceTest.spec(),MmAcceptanceTest.site(),world);
        assertEquals(MmAcceptanceOutcome.INTERRUPTED,result.outcome()); assertEquals("RTS-BLD-030",result.code()); assertFalse(result.complete());
        assertEquals(2,result.acceptance().matched().size()); assertEquals(List.of(MmAcceptanceTest.P2),result.acceptance().remaining());
        assertTrue(s.beginReadback(MmGuideMappingTest.REV)); assertTrue(s.completeReadback(rb,result));
        assertEquals(MmGuideState.INTERRUPTED,s.state()); assertEquals("RTS-BLD-030",s.lastCode()); assertEquals(List.of(MmAcceptanceTest.P2),s.lastResult().acceptance().remaining());
        assertFalse(s.beginNative(Set.of(MmConfirmation.APPLY_GUIDE),MmGuideMappingTest.REV));
        assertTrue(s.beginReadback(MmGuideMappingTest.REV),"readback after interruption is evidence only, not replay");
        assertEquals(MmGuideState.READBACK,s.state(),"interrupted session can only be reread, never restarted");
        MmGuideSession fresh=new MmGuideSession(p.mapping(),"guide-interrupt");
        assertFalse(fresh.beginNative(Set.of(MmConfirmation.APPLY_GUIDE),MmGuideMappingTest.REV),"a new session still needs fresh confirmation");
    }
    @Test void coordinatorInterruptMarks030AndStillAllowsReadbackEvidenceAtSameRevision(){
        MmGuidedCoordinator c=new MmGuidedCoordinator(new MmConflictGuard());
        MmGuidedCoordinator.Preparation p=c.prepare(MmGuideMappingTest.Fixtures.request(),"guide-stop",Set.of(MmConfirmation.APPLY_GUIDE,MmConfirmation.CANCEL_EXISTING),false,null);
        assertTrue(c.beginNative(p,Set.of(MmConfirmation.APPLY_GUIDE),MmGuideMappingTest.REV));
        assertTrue(c.interrupt(p,MmInterruptPolicy.Trigger.RELEASED)); assertEquals(MmGuideState.INTERRUPTED,p.session().state()); assertEquals("RTS-BLD-030",p.session().lastCode());
        assertTrue(p.session().beginReadback(MmGuideMappingTest.REV),"readback is evidence after interruption, not replay");
        MmGuideMappingTest.Fixtures.World w=MmAcceptanceTest.fullWorld();
        MmReadback rb=MmReadback.capture(p.mapping().plan(),w,p.mapping().mmState(),77,MmGuideMappingTest.Fixtures.config()).withInterrupted("released");
        MmAcceptanceVerifier.Result r=MmAcceptanceVerifier.verify(p.mapping().plan(),rb,new MmAcceptanceTest.Formation(FormationState.FORMED),MmAcceptanceTest.spec(),MmAcceptanceTest.site(),w);
        assertEquals(MmAcceptanceOutcome.INTERRUPTED,r.outcome()); assertFalse(r.complete()); assertEquals(3,r.acceptance().matched().size());
        assertTrue(p.session().completeReadback(rb,r)); assertEquals(MmGuideState.INTERRUPTED,p.session().state());
        MmGuidedCoordinator c2=new MmGuidedCoordinator(new MmConflictGuard());
        MmGuidedCoordinator.Preparation cancel=c2.prepare(MmGuideMappingTest.Fixtures.request(),"guide-cancel",Set.of(MmConfirmation.APPLY_GUIDE,MmConfirmation.CANCEL_EXISTING),false,null);
        assertTrue(c2.beginNative(cancel,Set.of(MmConfirmation.APPLY_GUIDE),MmGuideMappingTest.REV));
        assertTrue(c2.interrupt(cancel,MmInterruptPolicy.Trigger.CANCELLED)); assertEquals(MmGuideState.CANCELLED,cancel.session().state()); assertFalse(cancel.session().beginReadback(MmGuideMappingTest.REV));
    }
    @Test void interruptionPolicyDoesNotGrantRollbackOrPauseResumeAndUnknownRevisionStopsFutureGuidance(){
        MmMapping m=MmPlanMapper.map(MmGuideMappingTest.Fixtures.request()); MmGuideSession s=new MmGuideSession(m,"guide-rev");
        s.confirm(MmConfirmation.APPLY_GUIDE); assertTrue(s.beginNative(Set.of(MmConfirmation.APPLY_GUIDE),MmGuideMappingTest.REV));
        assertFalse(s.observeRevision(MmGuideMappingTest.REV+1)); assertEquals(MmGuideState.BLOCKED,s.state()); assertEquals("RTS-BLD-035",s.lastCode());
        assertTrue(s.lastDetail().contains("recalculate"));
        MmInterruptPolicy.Decision d=MmInterruptPolicy.decide(MmInterruptPolicy.Trigger.OUT_OF_RANGE);
        assertFalse(d.replayAllowed()); assertTrue(d.requiresNewPlanConfirmation()); assertTrue(d.detail().contains("completed/remaining"));
    }
}
