package com.gtnhrts.rts.test.archcore.safety;

import static org.junit.jupiter.api.Assertions.*;
import com.gtnhrts.rts.api.blueprint.GridPos;
import com.gtnhrts.rts.api.build.*;
import com.gtnhrts.rts.archcore.safety.*;
import java.util.*;
import org.junit.jupiter.api.Test;

class DemolitionRepairTest {
    static final GridPos T=new GridPos(2,0,0);
    static DemolitionRiskAssessor a(){return new DemolitionRiskAssessor(DemolitionRiskTest.ALLOW,null,ProtectionPolicyTest.idleWip(),DemolitionRiskTest.noContainers());}
    @Test void deliveredPartialOrCancelledDemolitionRequiresExplicitRepairAndNeverRollsBack(){
        for(boolean confirmed:new boolean[]{false,true}){
            DemolitionImpact i=a().assess(DemolitionRiskTest.order(confirmed),DemolitionRiskTest.safeTools(),Set.of(),Set.of(),1L,true);
            assertTrue(i.repairRequired()); assertTrue(i.irreversible()); assertTrue(i.risks().contains(DemolitionRisk.IRREVERSIBLE_REPAIR_REQUIRED));
            assertFalse(i.executable(),"already delivered damage requires a separate P092 repair task, not continued execution");
        }
    }
    @Test void repairFlagDoesNotEraseStaleIdentityOrProtectionBlockers(){
        ToolFacts wrong=ToolGuardTest.safe(T,new BlockIdentity("gt:machine",7,"gt:machine:modelB"));
        DemolitionImpact i=a().assess(DemolitionRiskTest.order(true),DemolitionRiskTest.tools(wrong),Set.of(),Set.of(),1L,true);
        assertTrue(i.stale()); assertTrue(i.repairRequired()); assertTrue(i.irreversible()); assertTrue(i.risks().contains(DemolitionRisk.TARGET_STALE));
        assertTrue(i.blockers().stream().anyMatch(b->b.code().equals("RTS-BLD-019"))); assertFalse(i.executable());
        DemolitionImpact stopped=a().assess(DemolitionRiskTest.order(true),DemolitionRiskTest.safeTools(),Set.of(),Set.of(),1L,false);
        assertFalse(stopped.repairRequired()); assertFalse(stopped.irreversible()); assertTrue(stopped.executable());
    }
}
