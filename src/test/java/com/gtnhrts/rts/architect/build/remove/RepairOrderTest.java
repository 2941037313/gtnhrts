package com.gtnhrts.rts.architect.build.remove;

import static org.junit.jupiter.api.Assertions.*;

import com.gtnhrts.rts.api.build.*;
import com.gtnhrts.rts.api.blueprint.GridPos;
import java.util.*;
import org.junit.jupiter.api.Test;

final class RepairOrderTest {
    private static DemolitionReceipt delivered(GridPos pos, BlockIdentity expected) {
        return new DemolitionReceipt("ord-1",0,pos,expected,null,DemolitionOutcome.REMOVED,"",1,3L,Map.of("delivered","true"),7L);
    }
    @Test void repairFactoryOnlyUsesDeliveredCellsAndCurrentWorldDiffInOriginalOrder() {
        DemolitionOrder order = new DemolitionOrder("ord-1",0,List.of(new DemolitionTarget(DemolitionRulesTest.P0,DemolitionRulesTest.STONE,"a"),new DemolitionTarget(DemolitionRulesTest.P1,DemolitionRulesTest.STONE,"b")),true);
        DemolitionRulesTest.World world = new DemolitionRulesTest.World(DemolitionRulesTest.DIRT,DemolitionRulesTest.P0,DemolitionRulesTest.P1);
        Optional<RepairOrder> r = RepairOrderFactory.from(order,List.of(delivered(DemolitionRulesTest.P0,DemolitionRulesTest.STONE),new DemolitionReceipt("ord-1",0,DemolitionRulesTest.P1,DemolitionRulesTest.STONE,DemolitionRulesTest.STONE,DemolitionOutcome.FAILED,"RTS-BLD-019",1,3L,Map.of(),7L)),world,"partial");
        assertTrue(r.isPresent()); assertEquals("ord-1",r.get().sourceOrderId()); assertEquals("repair:ord-1:partial",r.get().repairId()); assertEquals(1,r.get().cells().size());
        RepairCell c=r.get().cells().get(0); assertEquals(DemolitionRulesTest.P0,c.pos()); assertEquals(DemolitionRulesTest.DIRT,c.expectedNow()); assertEquals(DemolitionRulesTest.STONE,c.desiredAfter()); assertEquals("partial",r.get().reason());
    }
    @Test void noDiffOrUnobservableOrNoDeliveredCellsGivesNoRepairOrder() {
        DemolitionOrder order = new DemolitionOrder("ord-1",0,List.of(new DemolitionTarget(DemolitionRulesTest.P0,DemolitionRulesTest.STONE,"a")),true);
        DemolitionRulesTest.World same = new DemolitionRulesTest.World(DemolitionRulesTest.STONE,DemolitionRulesTest.P0); List<DemolitionReceipt> receipts = List.of(delivered(DemolitionRulesTest.P0,DemolitionRulesTest.STONE));
        assertTrue(RepairOrderFactory.from(order,receipts,same,"cancel").isEmpty()); assertTrue(RepairOrderFactory.from(order,List.of(),same,"cancel").isEmpty());
        DemolitionRulesTest.World empty = new DemolitionRulesTest.World(DemolitionRulesTest.STONE); assertTrue(RepairOrderFactory.from(order,receipts,empty,"cancel").isEmpty());
        assertTrue(RepairOrderFactory.from(order,receipts,same,"").isEmpty()); assertTrue(RepairOrderFactory.from(order,List.of(new DemolitionReceipt("other",0,DemolitionRulesTest.P0,DemolitionRulesTest.STONE,null,DemolitionOutcome.REMOVED,"",1,3L,Map.of("delivered","true"),1L)),same,"x").isEmpty());
    }
    @Test void cancelledPartialRunDoesNotAutoRestoreAndOnlyReadsDiff() {
        DemolitionOrder order = new DemolitionOrder("ord-1",0,List.of(new DemolitionTarget(DemolitionRulesTest.P0,DemolitionRulesTest.STONE,"a"),new DemolitionTarget(DemolitionRulesTest.P1,DemolitionRulesTest.STONE,"b")),true);
        DemolitionRulesTest.World world = new DemolitionRulesTest.World(DemolitionRulesTest.STONE,DemolitionRulesTest.P0,DemolitionRulesTest.P1);
        List<DemolitionReceipt> receipts = new ArrayList<>(); int[] submits={0};
        InteractionDemolitionBridge bridge = new InteractionDemolitionBridge() {
            public boolean supports(){return true;} public Dispatch submit(DemolitionRequest r){submits[0]++; return new Dispatch(true,"",Map.of());}
            public Readback readback(DemolitionRequest r){ world.blocks.remove(r.target().pos()); return new Readback(true,null);}
        };
        new DemolitionExecutor(bridge,List.of()).execute(order,order.targets(),world,DemolitionRulesTest.allow(),DemolitionImpactList.from(DemolitionRulesTest.impact()),DemolitionRulesTest.tool(),true,true,true,false,false,false,false,true,0,3L,1L,()->submits[0]>=1,receipts::add);
        assertEquals(2,receipts.size()); assertEquals(DemolitionOutcome.REMOVED,receipts.get(0).outcome()); assertEquals(DemolitionOutcome.SKIPPED,receipts.get(1).outcome()); assertEquals("RTS-BLD-032",receipts.get(1).errorCode());
        world.blocks.put(DemolitionRulesTest.P0,DemolitionRulesTest.DIRT);
        Optional<RepairOrder> repair=RepairOrderFactory.from(order,receipts,world,"cancel");
        assertTrue(repair.isPresent()); assertEquals(1,repair.get().cells().size()); assertEquals(DemolitionRulesTest.P0,repair.get().cells().get(0).pos());
        assertEquals(1,submits[0]); assertEquals(DemolitionOutcome.SKIPPED,receipts.get(1).outcome(), "factory never modifies receipts or executes");
    }
}
