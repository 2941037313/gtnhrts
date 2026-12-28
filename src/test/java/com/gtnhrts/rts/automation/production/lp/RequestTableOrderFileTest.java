package com.gtnhrts.rts.automation.production.lp;

import static org.junit.jupiter.api.Assertions.*;
import com.gtnhrts.rts.api.blueprint.GridPos;
import com.gtnhrts.rts.api.plan.*;
import com.gtnhrts.rts.api.resource.ItemKey;
import com.gtnhrts.rts.autocore.production.lp.*;
import com.gtnhrts.rts.automation.storage.lp.LpRequestTableGateway;
import com.gtnhrts.rts.automation.storage.lp.LpRequestTableRef;
import com.gtnhrts.rts.api.world.*;
import com.gtnhrts.rts.api.interact.WindowIdentity;
import java.util.*;
import org.junit.jupiter.api.Test;

final class LpHarness {
    static final ItemKey STONE = ItemKey.of("minecraft:stone", 0, "");
    final Map<String,String> files = new LinkedHashMap<>();
    boolean envOk = true, transportOk = true, writeOk = true, tableOk = true;
    int transportCalls, reserveCalls, confirmCalls;
    final long[] clock = {10L};
    final List<String> callOrder = new ArrayList<>();
    final ArrayDeque<LpArrivalVerifier.Observation> arrivals = new ArrayDeque<>();
    final LpOrderFileStore.AtomicFiles atomic = new LpOrderFileStore.AtomicFiles() {
        public String read(String ref) { return files.get(ref); }
        public boolean writeReadBack(String ref, String content) { callOrder.add("file"); if (!writeOk) return false; files.put(ref, content); return true; }
    };
    final LpRequestTableRef tableRef = LpRequestTableRef.of(new WorldPos(0, new BlockPos(1, 2, 3)), "item");
    final LpRequestTableGateway.LpTableObservation tableObservation = new LpRequestTableGateway.LpTableObservation(
            tableRef, true, new WindowIdentity(tableRef.pos(), "lp.request_table", 7, 1, 27, "layout27"), 27, List.of(), "");
    final LpRequestTableGateway gateway = (ref, tick) -> tableOk ? Optional.of(tableObservation) : Optional.empty();
    final LpTableReader tables = new LpTableReader(gateway, order -> Optional.of(new com.gtnhrts.rts.api.storage.StorageRef(tableRef.storageId(), "lp.request_table")));
    final LpOrderFileStore store = new LpOrderFileStore(atomic);
    final LpRequestPort.Environment environment = draft -> new LpEnvGate.EnvFacts(envOk, envOk, envOk, envOk, envOk, envOk);
    final LpRequestPort.Transport transport = order -> { transportCalls++; callOrder.add("transport"); return transportOk; };
    final LpRequestPort.ArrivalSource arrivalSource = (order, tick) -> Optional.ofNullable(arrivals.poll());
    final LpRequestPort.Supplies supplies = new LpRequestPort.Supplies() {
        public boolean reserve(String orderId, int amount, long tick) { reserveCalls++; return true; }
        public boolean confirm(String orderId, long amount, long tick) { confirmCalls++; return true; }
    };
    final LpRequestPort port = new LpRequestPort(new LpEnvGate(), tables, store, environment, transport, arrivalSource, supplies, () -> clock[0]);
    static LpOrder draft(String id, int count, String ref) {
        return new LpOrder(id, "world-1", "player-1", STONE.canonical(), count, new GridPos(1, 2, 3), LpOrderState.RECORDED, 10L, 10L, ref);
    }
}

final class RequestTableOrderFileTest {
    @Test void environmentGateFailureWritesNothingSendsNothingAndRetainsNoOrder() {
        LpHarness h = new LpHarness(); h.envOk = false;
        LpOrder result = h.port.submit(LpHarness.draft("lp_env", 10, "order/env.order"));
        assertEquals(LpOrderState.STALE, result.state()); assertEquals(LpOrderState.RECORDED, LpHarness.draft("lp_env", 10, "order/x").state());
        assertEquals("RTS-EXEC-021", h.port.lastCode()); assertTrue(h.files.isEmpty()); assertEquals(0, h.transportCalls); assertEquals(0, h.reserveCalls); assertTrue(h.callOrder.isEmpty());
        assertTrue(h.port.find("lp_env").isEmpty());
    }
    @Test void firstWriteReadbackAndOnlyThenTransportWithSingleActiveOrder() {
        LpHarness h = new LpHarness();
        LpOrder submitted = h.port.submit(LpHarness.draft("lp_ok", 10, "order/ok.order"));
        assertEquals(LpOrderState.SUBMITTED, submitted.state()); assertEquals(10, submitted.remaining()); assertTrue(h.files.containsKey("order/ok.order"));
        assertEquals("lp_ok", LpOrderFile.parse(h.files.get("order/ok.order")).orderId()); assertEquals(List.of("file", "transport"), h.callOrder);
        assertEquals(1, h.transportCalls); assertEquals(1, h.reserveCalls); assertTrue(h.port.find("lp_ok").isPresent()); assertEquals("", h.port.lastCode());
        LpOrder second = h.port.submit(LpHarness.draft("lp_second", 5, "order/second.order"));
        assertEquals(LpOrderState.RECORDED, second.state()); assertEquals("RTS-EXEC-023", h.port.lastCode()); assertFalse(h.files.containsKey("order/second.order"));
        assertEquals(1, h.transportCalls); assertEquals(1, h.reserveCalls); assertTrue(h.port.find("lp_second").isEmpty());
        assertEquals(LpOrderState.SUBMITTED, h.port.find("lp_ok").orElseThrow().state());
    }
    @Test void fileWriteOrReadbackFailureNeverSendsOrReserves() {
        LpHarness h = new LpHarness(); h.writeOk = false;
        LpOrder failed = h.port.submit(LpHarness.draft("lp_badfile", 10, "order/bad.order"));
        assertEquals(LpOrderState.STALE, failed.state()); assertEquals("RTS-EXEC-021", h.port.lastCode()); assertEquals(0, h.transportCalls); assertEquals(0, h.reserveCalls);
        assertTrue(h.files.isEmpty()); assertTrue(h.port.find("lp_badfile").isEmpty());
        assertThrows(NullPointerException.class, () -> h.port.submit(null));
        LpOrder notRecorded = new LpOrder("lp_wrong", "world-1", "player-1", LpHarness.STONE.canonical(), 10, new GridPos(1,2,3), LpOrderState.AWAITING, 10,10,"order/w");
        assertEquals(notRecorded, h.port.submit(notRecorded)); assertEquals("RTS-EXEC-030", h.port.lastCode()); assertEquals(0, h.transportCalls);
    }
    @Test void orderFileStoreNeverOverwritesDifferentOrderOrExposesDelete() {
        LpHarness h = new LpHarness(); LpOrderFile first = LpOrderFile.from(LpHarness.draft("lp_a", 10, "order/a"));
        assertTrue(h.store.write(first, "order/a").ok());
        LpOrderFile other = new LpOrderFile("lp_b", first.worldKey(), first.playerKey(), first.itemKey(), 10, first.tablePos(), first.createdAtTick());
        assertFalse(h.store.write(other, "order/a").ok()); assertEquals("lp_a", LpOrderFile.parse(h.files.get("order/a")).orderId());
        for (var method : LpOrderFileStore.class.getDeclaredMethods()) assertFalse(method.getName().matches("delete|remove|cancel|resend|replay"));
    }
    @Test void readsPlanGoalDirectlyForDraftWithoutRecomputingChangingPlan() {
        PlanId id = new PlanId("plan-1");
        Plan plan = new Plan(id, 1L, 1L, PlanStatus.READY, new Goal(LpHarness.STONE, 10), "ih", "ph", "plan-hash", null,
                List.of(), List.of(), Map.of(), List.of(), List.of(), 0L, 0L);
        Optional<LpOrder> draft = LpRequestPort.draftFromPlan(plan, "lp_plan", "world-1", "player-1", new GridPos(1,2,3), "order/plan", 10L);
        assertTrue(draft.isPresent()); assertEquals(10, draft.get().remaining()); assertEquals(LpHarness.STONE.canonical(), draft.get().itemKey());
        assertEquals(LpOrderState.RECORDED, draft.get().state()); assertEquals(plan.goal().amount(), draft.get().remaining()); assertEquals(id, plan.id());
        Plan notReady = new Plan(id, 1L, 1L, PlanStatus.NO_SOLUTION, new Goal(LpHarness.STONE, 10), "ih", "ph", "plan-hash", null,
                List.of(), List.of(), Map.of(), List.of(), List.of(), 0L, 0L);
        assertTrue(LpRequestPort.draftFromPlan(notReady, "lp_plan", "world-1", "player-1", new GridPos(1,2,3), "order/plan", 10L).isEmpty());
    }
}
