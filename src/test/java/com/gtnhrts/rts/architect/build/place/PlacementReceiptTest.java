package com.gtnhrts.rts.architect.build.place;

import static org.junit.jupiter.api.Assertions.*;

import com.gtnhrts.rts.api.blueprint.GridPos;
import com.gtnhrts.rts.api.build.*;
import com.gtnhrts.rts.api.core.CancelToken;
import com.gtnhrts.rts.architect.build.place.InteractionPlacementBridge.BatchDispatch;
import com.gtnhrts.rts.architect.build.place.InteractionPlacementBridge.CellDispatch;
import com.gtnhrts.rts.architect.build.place.InteractionPlacementBridge.Dispatch;
import com.gtnhrts.rts.architect.build.place.InteractionPlacementBridge.Readback;
import java.util.*;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;

final class PlacementReceiptTest {
    private static final Map<String,String> CFG = Map.of("machineId", "machineA");
    private static final class Bridge implements InteractionPlacementBridge {
        int submits, batches, readbacks; boolean supports = true; Dispatch dispatch = new Dispatch(true, "", Map.of());
        BatchDispatch batch = new BatchDispatch(false, List.of(), "", Map.of()); Readback readback = new Readback(true, PlacementRulesTest.AFTER, CFG);
        public boolean supports(CellAction a) { return supports; }
        public Dispatch submit(PlacementRequest r) { submits++; return dispatch; }
        public BatchDispatch submitBatch(List<PlacementRequest> rs) { batches++; return batch; }
        public Readback readback(PlacementRequest r) { readbacks++; return readback; }
    }
    private static PlacementReceipt run(PlacementRulesTest.Fixture f, Bridge b, List<PlacementReceipt> sink) {
        return new PlacementExecutor(b, List.of(), new PlaceRetryPolicy()).execute(f.plan, f.site, f.step, f.world, (pos,a,rev) -> new ProtectionVerdict(ProtectionDecision.ALLOW, ProtectionSource.PASSIVE, ""), Map.of(PlacementRulesTest.P, PlacementRulesTest.BEFORE), 12L, CancelToken.none(), sink::add).get(0);
    }
    @Test void appliedRequiresReadbackAndSuccessfulCellIsNeverDispatchedAgain() {
        PlacementRulesTest.Fixture f = new PlacementRulesTest.Fixture(CellAction.PLACE, false, CFG, PlacementRulesTest.cell(PlacementRulesTest.P, CellAction.PLACE, CFG)); Bridge b = new Bridge(); List<PlacementReceipt> out = new ArrayList<>();
        PlacementExecutor ex = new PlacementExecutor(b, List.of(), new PlaceRetryPolicy());
        PlacementReceipt r = ex.execute(f.plan, f.site, f.step, f.world, (p,a,v) -> new ProtectionVerdict(ProtectionDecision.ALLOW, ProtectionSource.PASSIVE, ""), Map.of(PlacementRulesTest.P, PlacementRulesTest.BEFORE), 12L, CancelToken.none(), out::add).get(0); assertEquals(PlacementOutcome.APPLIED, r.outcome()); assertEquals("", r.errorCode()); assertEquals(1, r.attempt()); assertEquals("plan-1", r.planId()); assertEquals("hash-1", r.planHash()); assertEquals(0, r.stepIndex()); assertEquals(PlacementRulesTest.P, r.target()); assertEquals(PlacementRulesTest.BEFORE, r.expectedBefore()); assertEquals(PlacementRulesTest.AFTER, r.expectedAfter()); assertEquals(CFG, r.expectedConfig()); assertEquals(7L, r.observedRevision()); assertEquals(12L, r.atTick()); assertEquals(1, b.submits); assertEquals(1, out.size());
        ex.execute(f.plan, f.site, f.step, f.world, (p,a,v) -> new ProtectionVerdict(ProtectionDecision.ALLOW, ProtectionSource.PASSIVE, ""), Map.of(), 12L, CancelToken.none(), out::add); ex.execute(f.plan, f.site, f.step, f.world, (p,a,v) -> new ProtectionVerdict(ProtectionDecision.ALLOW, ProtectionSource.PASSIVE, ""), Map.of(), 13L, CancelToken.none(), out::add);
        assertEquals(1, b.submits); assertEquals(1, out.size(), "APPLIED in same plan/step is idempotent, no duplicate sink receipt");
    }
    @Test void alreadyMatchedAndKeepUseZeroDispatchAndRequireReadbackForConfig() {
        PlacementRulesTest.Fixture f = new PlacementRulesTest.Fixture(CellAction.ALREADY_MATCHED, false, CFG, PlacementRulesTest.cell(PlacementRulesTest.P, CellAction.ALREADY_MATCHED, CFG)); f.world.block = PlacementRulesTest.AFTER; Bridge b = new Bridge(); List<PlacementReceipt> out = new ArrayList<>();
        assertEquals(PlacementOutcome.ALREADY_MATCHED, run(f, b, out).outcome()); assertEquals(0, b.submits); assertEquals(1, b.readbacks);
        PlacementRulesTest.Fixture keep = new PlacementRulesTest.Fixture(CellAction.KEEP, false, PlacementRulesTest.cell(PlacementRulesTest.P, CellAction.KEEP, Map.of())); keep.world.block = new BlockIdentity("gt.blockmachines", 2, null); Bridge kb = new Bridge(); kb.readback = new Readback(false, null, Map.of()); List<PlacementReceipt> ko = new ArrayList<>();
        assertEquals(PlacementOutcome.KEPT, run(keep, kb, ko).outcome()); assertEquals(0, kb.submits); assertEquals("", run(keep, kb, ko).errorCode());
        PlacementRulesTest.Fixture noRead = new PlacementRulesTest.Fixture(CellAction.PLACE, false, CFG, PlacementRulesTest.cell(PlacementRulesTest.P, CellAction.PLACE, CFG)); Bridge nb = new Bridge(); nb.readback = new Readback(false, null, Map.of()); List<PlacementReceipt> no = new ArrayList<>();
        PlacementReceipt fail = run(noRead, nb, no); assertEquals(PlacementOutcome.FAILED, fail.outcome()); assertEquals("RTS-BLD-032", fail.errorCode()); assertEquals(1, no.size()); assertFalse(fail.evidence().isEmpty());
    }
    @Test void absentBridgeOrUnsupportedCapabilityFailsClosedWithoutApplied() {
        PlacementRulesTest.Fixture f = new PlacementRulesTest.Fixture(CellAction.PLACE, false, CFG, PlacementRulesTest.cell(PlacementRulesTest.P, CellAction.PLACE, CFG)); List<PlacementReceipt> out = new ArrayList<>();
        PlacementReceipt r = new PlacementExecutor(null, List.of(), new PlaceRetryPolicy()).execute(f.plan, f.site, f.step, f.world, (p,a,v) -> new ProtectionVerdict(ProtectionDecision.ALLOW, ProtectionSource.PASSIVE, ""), Map.of(), 1L, CancelToken.none(), out::add).get(0);
        assertEquals(PlacementOutcome.BLOCKED, r.outcome()); assertEquals("RTS-BLD-032", r.errorCode()); assertTrue(out.size() == 1);
    }
    @Test void transientRetryStopsAtThirdFailureAndPermanentMaterialErrorNeverRetries() {
        PlacementRulesTest.Fixture f = new PlacementRulesTest.Fixture(CellAction.PLACE, false, CFG, PlacementRulesTest.cell(PlacementRulesTest.P, CellAction.PLACE, CFG)); Bridge b = new Bridge(); b.readback = new Readback(false, null, Map.of()); b.dispatch = new Dispatch(false, "RTS-BLD-034", Map.of("retryable", "true", "reason", "busy")); List<PlacementReceipt> out = new ArrayList<>();
        PlacementExecutor ex = new PlacementExecutor(b, List.of(), new PlaceRetryPolicy()); List<PlacementReceipt> seq = new ArrayList<>();
        for (int i = 0; i < 4; i++) seq.add(ex.execute(f.plan, f.site, f.step, f.world, (p,a,v) -> new ProtectionVerdict(ProtectionDecision.ALLOW, ProtectionSource.PASSIVE, ""), Map.of(), 1L + i, CancelToken.none(), out::add).get(0));
        assertEquals(List.of(1,2,3,3), seq.stream().map(PlacementReceipt::attempt).toList()); assertEquals("RTS-BLD-034", seq.get(2).errorCode()); assertEquals("true", seq.get(2).evidence().get("exhausted")); assertEquals(3, b.submits); assertEquals(3, out.size());
        PlacementRulesTest.Fixture mat = new PlacementRulesTest.Fixture(CellAction.PLACE, false, CFG, PlacementRulesTest.cell(PlacementRulesTest.P, CellAction.PLACE, CFG)); Bridge mb = new Bridge(); mb.readback = new Readback(false, null, Map.of()); mb.dispatch = new Dispatch(false, "RTS-BLD-033", Map.of("reason", "missing")); List<PlacementReceipt> mo = new ArrayList<>(); PlacementExecutor mex = new PlacementExecutor(mb, List.of(), new PlaceRetryPolicy());
        PlacementReceipt first = mex.execute(mat.plan, mat.site, mat.step, mat.world, (p,a,v) -> new ProtectionVerdict(ProtectionDecision.ALLOW, ProtectionSource.PASSIVE, ""), Map.of(), 1L, CancelToken.none(), mo::add).get(0); mex.execute(mat.plan, mat.site, mat.step, mat.world, (p,a,v) -> new ProtectionVerdict(ProtectionDecision.ALLOW, ProtectionSource.PASSIVE, ""), Map.of(), 2L, CancelToken.none(), mo::add);
        assertEquals("RTS-BLD-033", first.errorCode()); assertEquals(PlacementOutcome.FAILED, first.outcome()); assertEquals(1, mb.submits); assertEquals("NO_RETRY", first.evidence().get("retryDecision"));
    }
    @Test void atomicBatchSubmitsOnceAndMissingBatchCapabilityNeverFallsBackToSingleDispatch() {
        PlacementRulesTest.Fixture f = new PlacementRulesTest.Fixture(CellAction.PLACE, true, CFG, PlacementRulesTest.cell(PlacementRulesTest.P, CellAction.PLACE, CFG), PlacementRulesTest.cell(PlacementRulesTest.P2, CellAction.PLACE, CFG)); Bridge b = new Bridge(); b.dispatch = new Dispatch(true, "", Map.of());
        // Batch response indices refer to submitted request order.
        b.batch = new BatchDispatch(true, List.of(new CellDispatch(0, true, "", Map.of()), new CellDispatch(1, true, "", Map.of())), "", Map.of()); b.readback = new Readback(true, PlacementRulesTest.AFTER, CFG); List<PlacementReceipt> out = new ArrayList<>();
        List<PlacementReceipt> rs = new PlacementExecutor(b, List.of(), new PlaceRetryPolicy()).execute(f.plan, f.site, f.step, f.world, (p,a,v) -> new ProtectionVerdict(ProtectionDecision.ALLOW, ProtectionSource.PASSIVE, ""), Map.of(), 5L, CancelToken.none(), out::add);
        assertEquals(2, rs.size()); assertTrue(rs.stream().allMatch(r -> r.outcome() == PlacementOutcome.APPLIED)); assertEquals(1, b.batches); assertEquals(0, b.submits); assertEquals(2, out.size()); assertEquals(List.of(PlacementRulesTest.P, PlacementRulesTest.P2), rs.stream().map(PlacementReceipt::target).toList());
        PlacementRulesTest.Fixture unsupported = new PlacementRulesTest.Fixture(CellAction.PLACE, true, CFG, PlacementRulesTest.cell(PlacementRulesTest.P, CellAction.PLACE, CFG), PlacementRulesTest.cell(PlacementRulesTest.P2, CellAction.PLACE, CFG)); Bridge nb = new Bridge(); nb.batch = new BatchDispatch(false, List.of(), "RTS-BLD-032", Map.of("reason", "batchUnsupported")); List<PlacementReceipt> no = new ArrayList<>();
        List<PlacementReceipt> nr = new PlacementExecutor(nb, List.of(), new PlaceRetryPolicy()).execute(unsupported.plan, unsupported.site, unsupported.step, unsupported.world, (p,a,v) -> new ProtectionVerdict(ProtectionDecision.ALLOW, ProtectionSource.PASSIVE, ""), Map.of(), 5L, CancelToken.none(), no::add);
        assertTrue(nr.stream().allMatch(r -> r.outcome() == PlacementOutcome.BLOCKED && "RTS-BLD-032".equals(r.errorCode()))); assertEquals(0, nb.submits); assertEquals(1, nb.batches);
    }
}
