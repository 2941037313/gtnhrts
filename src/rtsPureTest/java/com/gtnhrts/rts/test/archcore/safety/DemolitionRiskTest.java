package com.gtnhrts.rts.test.archcore.safety;

import static org.junit.jupiter.api.Assertions.*;
import com.gtnhrts.rts.api.blueprint.GridPos;
import com.gtnhrts.rts.api.build.*;
import com.gtnhrts.rts.api.storage.Confidence;
import com.gtnhrts.rts.archcore.safety.*;
import java.util.*;
import org.junit.jupiter.api.Test;

class DemolitionRiskTest {
    static final GridPos T=new GridPos(2,0,0),OTHER=new GridPos(3,0,0);
    static final ProtectionPolicy ALLOW=(p,a,r)->new ProtectionVerdict(ProtectionDecision.ALLOW,ProtectionSource.PASSIVE,"ok");
    static DemolitionOrder order(boolean confirmed){return new DemolitionOrder("order-1",0,List.of(new DemolitionTarget(T,ToolGuardTest.EXPECTED,"remove")),confirmed);}
    static DemolitionRiskAssessor assessor(ProtectionPolicy p,OccupancyLedger l,WorkInProgressGuard w,ContainerFactsSource c){return new DemolitionRiskAssessor(p,l,w,c);}
    static Map<GridPos,ToolFacts> tools(ToolFacts f){return Map.of(T,f);}
    static Map<GridPos,ToolFacts> safeTools(){return tools(ToolGuardTest.safe(T,ToolGuardTest.EXPECTED));}
    static ContainerFactsSource noContainers(){return (p,r)->Optional.empty();}
    static DemolitionImpact base(ProtectionPolicy p,WorkInProgressGuard w,ContainerFactsSource c){return assessor(p,null,w,c).assess(order(true),safeTools(),Set.of(),Set.of(),1L,false);}
    @Test void confirmedCleanOrderHasNoRiskAndCanProceedWithoutTakingContentsOrRollingBack(){
        DemolitionImpact i=base(ALLOW,ProtectionPolicyTest.idleWip(),noContainers());
        assertTrue(i.executable()); assertTrue(i.complete()); assertFalse(i.stale()); assertFalse(i.truncated()); assertTrue(i.blockers().isEmpty()); assertTrue(i.risks().isEmpty()); assertFalse(i.repairRequired()); assertFalse(i.irreversible());
        assertEquals("order-1",i.orderId()); assertEquals(0,i.dimension()); assertEquals(1,i.targets().size());
    }
    @Test void unconfirmedIs020AndCannotExecute(){
        DemolitionImpact i=assessor(ALLOW,null,ProtectionPolicyTest.idleWip(),noContainers()).assess(order(false),safeTools(),Set.of(),Set.of(),1L,false);
        assertFalse(i.executable()); assertTrue(i.requiresConfirmation()); assertTrue(i.risks().contains(DemolitionRisk.UNCONFIRMED));
        assertTrue(i.blockers().stream().anyMatch(b->b.code().equals("RTS-BLD-020")));
    }
    @Test void identityMismatchIs019StaleAndDoesNotRemove(){
        ToolFacts wrong=ToolGuardTest.safe(T,new BlockIdentity("gt:machine",7,"gt:machine:modelB"));
        DemolitionImpact i=assessor(ALLOW,null,ProtectionPolicyTest.idleWip(),noContainers()).assess(order(true),tools(wrong),Set.of(),Set.of(),1L,false);
        assertTrue(i.stale()); assertFalse(i.executable()); assertTrue(i.risks().contains(DemolitionRisk.TARGET_STALE));
        assertTrue(i.blockers().stream().anyMatch(b->b.code().equals("RTS-BLD-019")));
    }
    @Test void containersListNonEmptyAndRequireConfirmationWhileUnknownOrInUseBlock(){
        ContainerFactsSource nonEmpty=(p,r)->Optional.of(new ContainerFacts(true,true,false,false,false,Confidence.CONFIRMED,r));
        DemolitionImpact contents=base(ALLOW,ProtectionPolicyTest.idleWip(),nonEmpty);
        assertFalse(contents.executable()); assertTrue(contents.requiresConfirmation()); assertTrue(contents.risks().contains(DemolitionRisk.CONTAINER_CONTENTS_PRESENT));
        assertEquals(List.of(T),contents.containers()); assertTrue(contents.blockers().isEmpty(),"confirmed order lists contents without silently extracting them");
        for(ContainerFacts cf:new ContainerFacts[]{ContainerFacts.unknown(1),new ContainerFacts(true,true,true,false,false,Confidence.ESTIMATED,1),new ContainerFacts(true,true,true,false,false,Confidence.CONFIRMED,0)}){
            DemolitionImpact u=base(ALLOW,ProtectionPolicyTest.idleWip(),(p,r)->Optional.of(cf));
            assertFalse(u.executable()); assertFalse(u.complete()); assertTrue(u.risks().contains(DemolitionRisk.CONTAINER_UNKNOWN)); assertTrue(u.blockers().stream().anyMatch(b->b.code().equals("RTS-BLD-032")));
        }
        ContainerFacts busy=new ContainerFacts(true,true,true,true,true,Confidence.CONFIRMED,1);
        DemolitionImpact inUse=base(ALLOW,ProtectionPolicyTest.idleWip(),(p,r)->Optional.of(busy));
        assertFalse(inUse.executable()); assertTrue(inUse.risks().contains(DemolitionRisk.IN_USE)); assertTrue(inUse.risks().contains(DemolitionRisk.ACTIVE_PROCESS));
        assertEquals(List.of(T),inUse.usages()); assertTrue(inUse.blockers().stream().anyMatch(b->b.code().equals("RTS-BLD-017")));
    }
    @Test void protectionWipAndExplicitOccupancyBlockWithStructuredRisks(){
        ProtectionPolicy deny=(p,a,r)->new ProtectionVerdict(ProtectionDecision.DENY,ProtectionSource.PASSIVE,"protected existing");
        DemolitionImpact pd=base(deny,ProtectionPolicyTest.idleWip(),noContainers());
        assertFalse(pd.executable()); assertTrue(pd.risks().contains(DemolitionRisk.PROTECTED)); assertTrue(pd.blockers().stream().anyMatch(b->b.code().equals("RTS-BLD-017")));
        ProtectionPolicy unknown=(p,a,r)->new ProtectionVerdict(ProtectionDecision.UNKNOWN,ProtectionSource.CLAIM,"claim unknown");
        DemolitionImpact pu=base(unknown,ProtectionPolicyTest.idleWip(),noContainers());
        assertFalse(pu.executable()); assertFalse(pu.complete()); assertTrue(pu.risks().contains(DemolitionRisk.PROTECTION_UNKNOWN)); assertTrue(pu.blockers().stream().anyMatch(b->b.code().equals("RTS-BLD-018")));
        WorkInProgressGuard running=new WorkInProgressGuard((p,r)->Optional.of(new WorkFacts(p,WorkFacts.WorkState.RUNNING,r,"machine")));
        DemolitionImpact pw=base(ALLOW,running,noContainers());
        assertFalse(pw.executable()); assertTrue(pw.risks().contains(DemolitionRisk.WORK_IN_PROGRESS)); assertTrue(pw.blockers().stream().anyMatch(b->b.code().equals("RTS-BLD-017")&&b.source()==ProtectionSource.IN_PROGRESS)); assertTrue(pw.sourceLines().contains("machine"));
        WorkInProgressGuard stale=new WorkInProgressGuard((p,r)->Optional.of(new WorkFacts(p,WorkFacts.WorkState.IDLE_EMPTY,r-1,"machine")));
        DemolitionImpact pst=base(ALLOW,stale,noContainers()); assertFalse(pst.executable()); assertFalse(pst.complete()); assertTrue(pst.risks().contains(DemolitionRisk.WORK_UNKNOWN));
        OccupancyLedger l=new OccupancyLedger(); assertEquals(List.of(),l.declare(new Occupancy(T,OccupancyKind.DEMOLITION,"other-owner",1)));
        DemolitionImpact po=assessor(ALLOW,l,ProtectionPolicyTest.idleWip(),noContainers()).assess(order(true),safeTools(),Set.of(),Set.of(),1L,false);
        assertFalse(po.executable()); assertTrue(po.risks().contains(DemolitionRisk.OCCUPIED)); assertTrue(po.blockers().stream().anyMatch(b->b.code().equals("RTS-BLD-032")));
    }
    @Test void unresolvedAttachmentsOrDependentsBlockAndAreListedDeterministically(){
        DemolitionImpact i=assessor(ALLOW,null,ProtectionPolicyTest.idleWip(),noContainers()).assess(order(true),safeTools(),Set.of(OTHER),Set.of(new GridPos(9,9,9)),1L,false);
        assertFalse(i.executable()); assertTrue(i.risks().contains(DemolitionRisk.DEPENDENCIES_UNRESOLVED));
        assertEquals(List.of(OTHER),i.attachments()); assertEquals(List.of(new GridPos(9,9,9)),i.dependents());
        assertTrue(i.blockers().stream().anyMatch(b->b.code().equals("RTS-BLD-032")));
    }
}
