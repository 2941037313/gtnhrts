package com.gtnhrts.rts.test.autocore.production.driver;

import static org.junit.jupiter.api.Assertions.*;
import static com.gtnhrts.rts.test.autocore.production.driver.ProductionDriverStateTest.*;
import com.gtnhrts.rts.api.plan.*;
import com.gtnhrts.rts.autocore.production.driver.*;
import java.util.*;
import org.junit.jupiter.api.Test;

final class StageBatchSequencerTest {
    @Test void stageTransitionsAreStrictLinearAndTerminalCannotRevive() {
        StageSequencer s = new StageSequencer(); StageRun pending = stage(0, StageState.PENDING);
        assertEquals(StageState.READY, s.next(StageState.PENDING)); assertTrue(s.canTransition(StageState.RELEASING, StageState.DONE));
        assertFalse(s.canTransition(StageState.PENDING, StageState.WAITING)); assertFalse(s.canTransition(StageState.DONE, StageState.READY));
        assertThrows(IllegalArgumentException.class, () -> s.move(pending, StageState.WAITING, 1L));
        StageRun done = s.move(stage(0, StageState.RELEASING), StageState.DONE, 1L); assertEquals(StageState.DONE, done.state());
    }
    @Test void batchAllocatorBoundsQuantumCapacityAndSharedInputSeriality() {
        BatchAllocator a = new BatchAllocator();
        PlanStage normal = planStage(Set.of(), 7);
        BatchAllocator.Allocation alloc = a.allocate(normal, 16, 40, 32, false);
        assertEquals(16, alloc.batchSize()); assertEquals(2, alloc.machineCapacity()); assertEquals(4, alloc.concurrency()); assertEquals(1, alloc.waves()); assertEquals("", alloc.code());
        assertTrue(alloc.concurrency() <= 32);
        BatchAllocator.Allocation shared = a.allocate(normal, 16, 40, 32, true);
        assertEquals(1, shared.concurrency()); assertTrue(shared.singleFeed()); assertEquals(4, shared.waves());
        PlanStage sharedPort = planStage(Set.of(StageFlag.SHARED_PORT), 3);
        assertEquals(1, a.allocate(sharedPort, 16, 64, 32, false).concurrency());
        assertEquals("RTS-RES-016", a.allocate(normal, 0, 64, 32, false).code());
        assertEquals(4, a.waves(normal, 16, 40, 32, true).size());
        assertEquals(7, a.waves(normal, 16, 40, 32, true).stream().mapToInt(BatchAllocator.Wave::batches).sum());
        List<BatchAllocator.MachineSlice> slices = a.slices(normal, 16, 40, 32, false);
        assertEquals(4, slices.size()); assertEquals(7, slices.stream().mapToInt(BatchAllocator.MachineSlice::batches).sum());
        assertEquals(16, slices.get(0).batchSize()); assertEquals(List.of(2, 2, 2, 1), slices.stream().map(BatchAllocator.MachineSlice::batches).toList());
    }
    @Test void dispatchUsesP078StationButHonoursWaitBackoffTimeoutAndConcurrencyCeiling() {
        MachineRunCoordinator c = new MachineRunCoordinator(); StageRun ready = stage(0, StageState.READY);
        DispatchDecision yes = new DispatchDecision(Optional.of("station-a"), false, "");
        assertTrue(c.consider(ready, yes, 0, 100L, 101L).dispatch());
        DispatchDecision wait = new DispatchDecision(Optional.empty(), true, "RTS-EXEC-005");
        MachineRunCoordinator.Decision waiting = c.consider(ready, wait, 0, 100L, 101L);
        assertFalse(waiting.dispatch()); assertTrue(waiting.waitRequired()); assertEquals("RTS-EXEC-005", waiting.code()); assertEquals(161L, waiting.nextTick());
        MachineRunCoordinator.Decision timedOut = c.consider(ready, wait, 0, 100L, 2500L);
        assertFalse(timedOut.dispatch()); assertFalse(timedOut.waitRequired()); assertEquals("RTS-EXEC-024", timedOut.code());
        DispatchDecision noStationNoWait = new DispatchDecision(Optional.empty(), false, "RTS-EXEC-004");
        MachineRunCoordinator.Decision noStation = c.consider(ready, noStationNoWait, 0, 100L, 101L);
        assertTrue(noStation.waitRequired()); assertTrue(noStation.retryable()); assertEquals("RTS-EXEC-004", noStation.code());
        assertEquals("RTS-EXEC-007", c.consider(ready, yes, 32, 100L, 101L).code());
        assertEquals("RTS-EXEC-030", c.consider(stage(0, StageState.CLAIMED), yes, 0, 100L, 101L).code(), "once claimed no other station is selected");
    }
    @Test void allocationNeverChangesPlanStageAndZeroMachineCapacityRejects() {
        PlanStage normal = planStage(Set.of(), 2);
        BatchAllocator.Allocation alloc = new BatchAllocator().allocate(normal, 16, 40, 1, false);
        assertEquals(2, normal.batches()); assertEquals(16, alloc.batchSize()); assertEquals(1, alloc.concurrency());
        assertFalse(alloc.code().matches("RTS-EXEC-030"));
        assertEquals("RTS-RES-016", new BatchAllocator().allocate(normal, 16, 0, 1, false).code());
    }
}
