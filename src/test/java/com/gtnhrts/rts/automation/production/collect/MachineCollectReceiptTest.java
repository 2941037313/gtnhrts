package com.gtnhrts.rts.automation.production.collect;

import static org.junit.jupiter.api.Assertions.*;

import com.gtnhrts.rts.api.plan.ClaimKind;
import com.gtnhrts.rts.api.plan.ClaimState;
import com.gtnhrts.rts.api.plan.CollectionResult;
import com.gtnhrts.rts.api.plan.MachinePhase;
import com.gtnhrts.rts.api.plan.MachineRun;
import com.gtnhrts.rts.api.plan.OutputDisposition;
import com.gtnhrts.rts.api.plan.OutputOwner;
import com.gtnhrts.rts.api.plan.OutputPolicy;
import com.gtnhrts.rts.api.plan.PortClaim;
import com.gtnhrts.rts.api.plan.Receipt;
import com.gtnhrts.rts.api.plan.ReceiptKind;
import com.gtnhrts.rts.api.plan.ReceiptStatus;
import com.gtnhrts.rts.api.plan.SharedGroup;
import com.gtnhrts.rts.api.plan.SharedKind;
import com.gtnhrts.rts.api.plan.TailingsDisposition;
import com.gtnhrts.rts.api.recipe.OutputRole;
import com.gtnhrts.rts.api.recipe.OutputSpec;
import com.gtnhrts.rts.api.resource.ItemKey;
import com.gtnhrts.rts.autocore.production.collect.OutputClassifier;
import com.gtnhrts.rts.autocore.production.collect.ReleaseGate;
import com.gtnhrts.rts.autocore.production.collect.TailingsDecision;
import com.gtnhrts.rts.autocore.production.shared.PortClaimScheduler;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import org.junit.jupiter.api.Test;

/** P067 r2 receipt tests over injected output/collect/tailings/release seams; no game client or world. */
final class MachineCollectReceiptTest {
    private static final ItemKey IRON = ItemKey.of("minecraft:iron_ingot", 0, "");
    private static final ItemKey SLAG = ItemKey.of("mod:slag", 0, "");
    private static final ItemKey DUST = ItemKey.of("mod:dust", 0, "");
    private static final OutputSpec PRIMARY = new OutputSpec(IRON, null, 1, 10000, OutputRole.PRIMARY);
    private static final OutputSpec EXTRA = new OutputSpec(SLAG, null, 1, 10000, OutputRole.EXTRA);
    private static final OutputSpec CHANCED = new OutputSpec(DUST, null, 1, 2500, OutputRole.EXTRA);
    private static final String IK = OutputClassifier.key(PRIMARY);
    private static final String SK = OutputClassifier.key(EXTRA);
    private static final String DK = OutputClassifier.key(CHANCED);
    private static final OutputPolicy DEFAULTS = ReleaseGate.defaultPolicy();

    private static MachineRun run(String id, MachinePhase phase, Map<String, Integer> expected,
            Map<String, Integer> received, Map<String, Integer> extras) {
        return new MachineRun(id, "station-1", "recipe:collect", 1, phase, List.of(),
                new OutputOwner("order-1", 0, "claim-output"), new LinkedHashMap<>(expected),
                new LinkedHashMap<>(received), new LinkedHashMap<>(extras), 0L);
    }

    @Test
    void confirmedOutputsAreCollectedCountedAndReleasedOnceWithReceipts() {
        Harness h = new Harness();
        h.probe.setOutputs(Map.of(IK, 2, SK, 1, DK, 1));
        MachineRun run = run("run-ok", MachinePhase.DONE, Map.of(IK, 2, SK, 1), Map.of(), Map.of());
        MachineRunCollector collector = h.collector();
        CollectionResult result = collector.collect(run, DEFAULTS);
        assertTrue(result.complete());
        assertEquals("", result.blockerCode());
        assertEquals(List.of(IK + ":2", SK + ":1", DK + ":1"), h.port.calls);
        assertEquals(4, result.receipts().size());
        assertEquals(List.of(ReceiptKind.COLLECT, ReceiptKind.COLLECT, ReceiptKind.COLLECT, ReceiptKind.RELEASE),
                result.receipts().stream().map(Receipt::kind).toList());
        for (Receipt receipt : result.receipts()) {
            assertEquals(ReceiptStatus.CONFIRMED, receipt.status());
        }
        Receipt release = result.receipts().get(3);
        assertEquals(1, release.observed());
        assertTrue(h.probe.observation().empty());
        assertEquals(0, h.recovery.localTopUpsUsed());
        // Instance-scoped idempotency: repeating the completed run neither collects nor releases again.
        CollectionResult repeated = collector.collect(run, DEFAULTS);
        assertEquals(result, repeated);
        assertEquals(3, h.port.calls.size());
        assertEquals(4, repeated.receipts().size());
        assertEquals(5L, h.probe.observation().revision());
        assertEquals(MachineRunCollector.messageKey(""), "rts.automation.production.collect.complete");
        assertEquals("rts.automation.production.collect.blocker.011", MachineRunCollector.messageKey("RTS-EXEC-011"));
    }

    @Test
    void chancedExtrasAbsentAreNotAThresholdAndDoNotProduceAReceiptOrPortCall() {
        Harness h = new Harness();
        h.probe.setOutputs(Map.of(IK, 2, SK, 1));
        MachineRun run = run("run-no-chanced", MachinePhase.DONE, Map.of(IK, 2, SK, 1), Map.of(), Map.of());
        CollectionResult result = h.collector().collect(run, DEFAULTS);
        assertTrue(result.complete());
        assertEquals(List.of(IK + ":2", SK + ":1"), h.port.calls);
        assertTrue(result.receipts().stream().noneMatch(r -> r.key().equals(DK)));
        assertEquals(ReceiptKind.RELEASE, result.receipts().get(result.receipts().size() - 1).kind());
    }

    @Test
    void baselineOldGoodsArePreservedAndNegativeDeltaIsStaleWithZeroCollect() {
        Harness old = new Harness();
        old.outputs = List.of(PRIMARY);
        old.baseline = Map.of(IK, 4);
        old.probe.setOutputs(Map.of(IK, 6));
        MachineRun run = run("run-old-goods", MachinePhase.DONE, Map.of(IK, 2), Map.of(), Map.of());
        CollectionResult result = old.collector().collect(run, DEFAULTS);
        assertFalse(result.complete());
        assertEquals("RTS-EXEC-013", result.blockerCode(), "old goods left at the port are never released as empty");
        assertEquals(List.of(IK + ":2"), old.port.calls, "only the increment above baseline is requested");
        assertEquals(Map.of(IK, 4), old.probe.observation().outputs(), "old goods remain untouched in the port");
        assertEquals(1, result.receipts().size());
        assertEquals(ReceiptKind.COLLECT, result.receipts().get(0).kind());
        assertEquals(2, result.receipts().get(0).observed());
        assertTrue(result.receipts().stream().noneMatch(r -> r.kind() == ReceiptKind.RELEASE));

        Harness stale = new Harness();
        stale.outputs = List.of(PRIMARY);
        stale.baseline = Map.of(IK, 4);
        stale.probe.setOutputs(Map.of(IK, 3));
        CollectionResult staleResult = stale.collector().collect(
                run("run-negative-delta", MachinePhase.DONE, Map.of(IK, 2), Map.of(), Map.of()), DEFAULTS);
        assertFalse(staleResult.complete());
        assertEquals("RTS-EXEC-010", staleResult.blockerCode());
        assertTrue(stale.port.calls.isEmpty());
        assertEquals(1, staleResult.receipts().size());
        assertEquals(ReceiptStatus.STALE, staleResult.receipts().get(0).status());
        assertTrue(staleResult.receipts().stream().noneMatch(r -> r.kind() == ReceiptKind.RELEASE));
    }

    @Test
    void unconfirmedReadbackAndInventoryBlockedOutputFailClosedWithoutCollectOrRelease() {
        Harness unknown = new Harness();
        unknown.outputs = List.of(PRIMARY);
        MachineRun run = run("run-unknown", MachinePhase.DONE, Map.of(IK, 1), Map.of(), Map.of());
        unknown.probe.setOutputs(Map.of(IK, 1));
        unknown.probe.setConfirmed(false);
        CollectionResult noRead = unknown.collector().collect(run, DEFAULTS);
        assertFalse(noRead.complete());
        assertEquals("RTS-EXEC-008", noRead.blockerCode());
        assertTrue(unknown.port.calls.isEmpty());
        assertEquals(1, noRead.receipts().size());
        assertEquals(ReceiptStatus.UNCONFIRMED, noRead.receipts().get(0).status());
        assertTrue(noRead.receipts().stream().noneMatch(r -> r.kind() == ReceiptKind.RELEASE));

        Harness blocked = new Harness();
        blocked.outputs = List.of(PRIMARY);
        blocked.probe.setOutputs(Map.of(IK, 1));
        blocked.probe.setBlocked(true);
        CollectionResult inventory = blocked.collector().collect(
                run("run-blocked", MachinePhase.DONE, Map.of(IK, 1), Map.of(), Map.of()), DEFAULTS);
        assertFalse(inventory.complete());
        assertEquals("RTS-EXEC-011", inventory.blockerCode());
        assertTrue(blocked.port.calls.isEmpty(), "inventory-blocked output is not touched or retried");
        assertTrue(inventory.receipts().isEmpty());
    }

    @Test
    void partialReceiptCountsOnlyObservedAndNextFreshCallContinuesFromAppliedRunMap() {
        Harness h = new Harness();
        h.outputs = List.of(PRIMARY);
        h.probe.setOutputs(Map.of(IK, 3));
        h.port.statusByKey.put(IK, ReceiptStatus.PARTIAL);
        h.port.observedByKey.put(IK, 1);
        MachineRun first = run("run-partial", MachinePhase.DONE, Map.of(IK, 3), Map.of(), Map.of());
        MachineRunCollector collector = h.collector();
        CollectionResult partial = collector.collect(first, DEFAULTS);
        assertFalse(partial.complete());
        assertEquals("RTS-EXEC-011", partial.blockerCode());
        assertEquals(List.of(IK + ":3"), h.port.calls);
        assertEquals(1, partial.receipts().size());
        assertEquals(ReceiptStatus.PARTIAL, partial.receipts().get(0).status());
        assertEquals(1, partial.receipts().get(0).observed());
        assertEquals(Map.of(IK, 2), h.probe.observation().outputs(), "only observed=1 left the port");
        assertEquals(1, h.port.calls.size(), "one call = one attempt; there is no hidden retry loop");

        // The caller applies the partial receipt to the run map; a fresh collect is a new attempt, never a replay.
        h.port.statusByKey.clear();
        h.tick = 51L;
        MachineRun second = run("run-partial", MachinePhase.DONE, Map.of(IK, 3), Map.of(IK, 1), Map.of());
        CollectionResult finished = collector.collect(second, DEFAULTS);
        assertTrue(finished.complete());
        assertEquals("", finished.blockerCode());
        assertEquals(List.of(IK + ":3", IK + ":2"), h.port.calls);
        assertEquals(2, finished.receipts().size());
        assertEquals(2, finished.receipts().get(0).observed());
        assertEquals(ReceiptKind.RELEASE, finished.receipts().get(1).kind());
        assertEquals(1, finished.receipts().stream().filter(r -> r.kind() == ReceiptKind.RELEASE).count());
    }

    @Test
    void unconfirmedStaleFailedAndUnusableCollectReceiptsNeverCountOrRelease() {
        for (ReceiptStatus scripted : List.of(ReceiptStatus.UNCONFIRMED, ReceiptStatus.STALE, ReceiptStatus.FAILED)) {
            Harness h = new Harness();
            h.outputs = List.of(PRIMARY);
            h.probe.setOutputs(Map.of(IK, 1));
            h.port.statusByKey.put(IK, scripted);
            h.port.observedByKey.put(IK, 0);
            CollectionResult result = h.collector().collect(
                    run("run-" + scripted, MachinePhase.DONE, Map.of(IK, 1), Map.of(), Map.of()), DEFAULTS);
            assertFalse(result.complete(), scripted.name());
            String expectedCode = switch (scripted) {
                case UNCONFIRMED -> "RTS-EXEC-008";
                case STALE -> "RTS-EXEC-010";
                default -> "RTS-EXEC-011";
            };
            assertEquals(expectedCode, result.blockerCode(), scripted.name());
            assertEquals(1, result.receipts().size());
            assertEquals(scripted, result.receipts().get(0).status());
            assertEquals(0, result.receipts().get(0).observed());
            assertTrue(h.probe.observation().outputs().containsKey(IK), "unconfirmed/failed never removes stock");
        }
        Harness invalid = new Harness();
        invalid.outputs = List.of(PRIMARY);
        invalid.probe.setOutputs(Map.of(IK, 1));
        MachineOutputReader reader = new MachineOutputReader(invalid.probe);
        TailingsDrainer drainer = new TailingsDrainer(r -> TailingsDrainer.Observation.confirmedEmpty(), invalid.drainPort);
        ReleaseVerifier verifier = new ReleaseVerifier(reader);
        MachineRunCollector collector = new MachineRunCollector(reader, (r, spec, expected, requested, tick) -> null,
                r -> invalid.outputs, r -> invalid.baseline, () -> invalid.tick, drainer, verifier, r -> invalid.recovery);
        CollectionResult unusable = collector.collect(
                run("run-unusable", MachinePhase.DONE, Map.of(IK, 1), Map.of(), Map.of()), DEFAULTS);
        assertFalse(unusable.complete());
        assertEquals("RTS-EXEC-008", unusable.blockerCode());
        assertEquals(ReceiptStatus.UNCONFIRMED, unusable.receipts().get(0).status());
        assertEquals(Map.of(IK, 1), invalid.probe.observation().outputs());
    }

    @Test
    void machineStillRunningAndMissingGuaranteedExtraBlockReleaseDespiteCollectedOutput() {
        Harness running = new Harness();
        running.outputs = List.of(PRIMARY);
        running.probe.setOutputs(Map.of(IK, 1));
        CollectionResult wait = running.collector().collect(
                run("run-wait", MachinePhase.WAIT, Map.of(IK, 1), Map.of(), Map.of()), DEFAULTS);
        assertFalse(wait.complete());
        assertEquals("RTS-EXEC-011", wait.blockerCode());
        assertEquals(List.of(ReceiptKind.COLLECT), wait.receipts().stream().map(Receipt::kind).toList());
        assertTrue(wait.receipts().stream().noneMatch(r -> r.kind() == ReceiptKind.RELEASE));
        assertTrue(running.probe.observation().empty());

        Harness missing = new Harness();
        missing.outputs = List.of(PRIMARY, EXTRA);
        missing.probe.setOutputs(Map.of(IK, 1));
        CollectionResult extraMissing = missing.collector().collect(
                run("run-missing-extra", MachinePhase.DONE, Map.of(IK, 1, SK, 1), Map.of(), Map.of()), DEFAULTS);
        assertFalse(extraMissing.complete());
        assertEquals("RTS-EXEC-011", extraMissing.blockerCode());
        assertEquals(List.of(IK + ":1"), missing.port.calls);
        assertTrue(extraMissing.receipts().stream().noneMatch(r -> r.kind() == ReceiptKind.RELEASE));
    }

    @Test
    void tailingsAndCatalystsAreDrainedWithReceiptsAndUnresolvedDrainBlocksRelease() {
        Harness resolved = new Harness();
        resolved.outputs = List.of(PRIMARY);
        resolved.probe.setOutputs(Map.of(IK, 1));
        resolved.tailings = new TailingsDrainer.Observation(true, Map.of("slag", 2), Map.of("dust", 1), Set.of());
        CollectionResult clean = resolved.collector().collect(
                run("run-tailings-ok", MachinePhase.DONE, Map.of(IK, 1), Map.of(), Map.of()), DEFAULTS);
        assertTrue(clean.complete());
        assertEquals(List.of("dust", "slag"), resolved.drainPort.calls);
        assertEquals(List.of(ReceiptKind.COLLECT, ReceiptKind.RETURN, ReceiptKind.RETURN, ReceiptKind.RELEASE),
                clean.receipts().stream().map(Receipt::kind).toList());
        assertEquals(TailingsDecision.Action.RETURN_TO_SOURCE,
                resolved.drainPort.lastAction, "catalysts use explicit RETURN even with default tailings policy");

        for (ReceiptStatus status : List.of(ReceiptStatus.UNCONFIRMED, ReceiptStatus.STALE, ReceiptStatus.PARTIAL,
                ReceiptStatus.FAILED)) {
            Harness unresolved = new Harness();
            unresolved.outputs = List.of(PRIMARY);
            unresolved.probe.setOutputs(Map.of(IK, 1));
            unresolved.tailings = new TailingsDrainer.Observation(true, Map.of("slag", 2), Map.of(), Set.of());
            unresolved.drainPort.status = status;
            CollectionResult blocked = unresolved.collector().collect(
                    run("run-tailings-" + status, MachinePhase.DONE, Map.of(IK, 1), Map.of(), Map.of()), DEFAULTS);
            assertFalse(blocked.complete(), status.name());
            String expected = switch (status) {
                case UNCONFIRMED -> "RTS-EXEC-008";
                case STALE -> "RTS-EXEC-010";
                default -> "RTS-EXEC-013";
            };
            assertEquals(expected, blocked.blockerCode(), status.name());
            assertTrue(blocked.receipts().stream().noneMatch(r -> r.kind() == ReceiptKind.RELEASE), status.name());
        }
    }

    @Test
    void tailingsStoreAndConfirmedLeaveUseReceiptsWhileUnconfirmedLeaveBlocks() {
        Harness stored = new Harness();
        stored.outputs = List.of(PRIMARY);
        stored.probe.setOutputs(Map.of(IK, 1));
        stored.tailings = new TailingsDrainer.Observation(true, Map.of("slag", 2), Map.of(), Set.of());
        OutputPolicy storePolicy = new OutputPolicy(OutputDisposition.COLLECT_AND_COUNT,
                OutputDisposition.COLLECT_AND_COUNT, OutputDisposition.COLLECT_OBSERVED,
                TailingsDisposition.STORE_TO_OUTPUT, true, 8, 10);
        CollectionResult storedResult = stored.collector().collect(
                run("run-store-tailings", MachinePhase.DONE, Map.of(IK, 1), Map.of(), Map.of()), storePolicy);
        assertTrue(storedResult.complete());
        assertEquals(TailingsDecision.Action.STORE_TO_OUTPUT, stored.drainPort.lastAction);
        assertEquals(List.of(ReceiptKind.COLLECT, ReceiptKind.COLLECT, ReceiptKind.RELEASE),
                storedResult.receipts().stream().map(Receipt::kind).toList());

        Harness left = new Harness();
        left.outputs = List.of(PRIMARY);
        left.probe.setOutputs(Map.of(IK, 1));
        left.tailings = new TailingsDrainer.Observation(true, Map.of("slag", 2), Map.of(), Set.of("slag"));
        OutputPolicy leavePolicy = new OutputPolicy(OutputDisposition.COLLECT_AND_COUNT,
                OutputDisposition.COLLECT_AND_COUNT, OutputDisposition.COLLECT_OBSERVED,
                TailingsDisposition.LEAVE_CONFIRMED, true, 8, 10);
        CollectionResult leftResult = left.collector().collect(
                run("run-leave-tailings", MachinePhase.DONE, Map.of(IK, 1), Map.of(), Map.of()), leavePolicy);
        assertTrue(leftResult.complete());
        assertTrue(left.drainPort.calls.isEmpty(), "confirmed leave needs no drain action");
        assertEquals(List.of(ReceiptKind.COLLECT, ReceiptKind.DRAIN, ReceiptKind.RELEASE),
                leftResult.receipts().stream().map(Receipt::kind).toList());
        assertEquals(ReceiptStatus.CONFIRMED, leftResult.receipts().get(1).status());
        assertTrue(leftResult.receipts().get(1).evidence().contains("LEAVE_CONFIRMED"));

        Harness absentEvidence = new Harness();
        absentEvidence.outputs = List.of(PRIMARY);
        absentEvidence.probe.setOutputs(Map.of(IK, 1));
        absentEvidence.tailings = new TailingsDrainer.Observation(true, Map.of("slag", 2), Map.of(), Set.of());
        CollectionResult blocked = absentEvidence.collector().collect(
                run("run-leave-unproven", MachinePhase.DONE, Map.of(IK, 1), Map.of(), Map.of()), leavePolicy);
        assertFalse(blocked.complete(), "LEAVE_CONFIRMED without readback leave evidence is not resolved");
        assertEquals("RTS-EXEC-013", blocked.blockerCode());
        assertTrue(absentEvidence.drainPort.calls.isEmpty());
        assertTrue(blocked.receipts().stream().noneMatch(r -> r.kind() == ReceiptKind.RELEASE));
    }

    @Test
    void sharedOutputWaitsForAllMembersAndPerPortEmptyThenReleasesThroughP068() {
        SharedGroup group = new SharedGroup("out-group", SharedKind.OUTPUT_ITEM, Set.of("station-1", "station-2"),
                Set.of("out-port"), 1, null, "recipe:collect");
        PortClaimScheduler scheduler = PortClaimScheduler.from(List.of(group), 7L);
        Optional<PortClaim> acquired = scheduler.tryAcquire("order-1", 0, "out-group", Set.of("out-port"),
                ClaimKind.COLLECT);
        assertTrue(acquired.isPresent());
        PortClaim claim = acquired.get();
        OutputOwner owner = new OutputOwner("order-1", 0, claim.claimId());
        Harness h = new Harness();
        h.scheduler = scheduler;
        h.outputs = List.of(PRIMARY);
        h.probe.setOutputs(Map.of(IK, 1));
        MachineRun first = new MachineRun("run-shared", "station-1", "recipe:collect", 1, MachinePhase.DONE,
                List.of(claim), owner, Map.of(IK, 1), Map.of(), Map.of(), 0L);
        MachineRunCollector collector = h.collector();
        CollectionResult waiting = collector.collect(first, DEFAULTS);
        assertFalse(waiting.complete());
        assertEquals("RTS-EXEC-012", waiting.blockerCode());
        assertTrue(waiting.receipts().stream().noneMatch(r -> r.kind() == ReceiptKind.RELEASE));
        assertEquals(1, h.port.calls.size());
        assertEquals(1, scheduler.outputs().emptyCheckCount(claim.claimId()), "one member/port empty read recorded");
        assertFalse(scheduler.outputs().confirmPortEmpty(claim.claimId(), "out-port",
                h.probe.observation().revision()), "same port/revision is cached by P068");
        assertEquals(1, scheduler.outputs().emptyCheckCount(claim.claimId()));
        assertEquals(List.of("station-2"), scheduler.outputs().uncollectedMembers(claim.claimId()));
        assertEquals(ClaimState.HELD, scheduler.ledger().find(claim.claimId()).orElseThrow().state());
        assertTrue(h.probe.observation().empty());

        scheduler.outputs().recordMemberCollected(claim.claimId(), "station-2");
        MachineRun second = new MachineRun("run-shared", "station-1", "recipe:collect", 1, MachinePhase.DONE,
                List.of(claim), owner, Map.of(IK, 1), Map.of(IK, 1), Map.of(), 0L);
        CollectionResult released = collector.collect(second, DEFAULTS);
        assertTrue(released.complete());
        assertEquals("", released.blockerCode());
        assertEquals(1, released.receipts().size());
        assertEquals(ReceiptKind.RELEASE, released.receipts().get(0).kind());
        assertEquals(ReceiptStatus.CONFIRMED, released.receipts().get(0).status());
        assertEquals(1, h.port.calls.size(), "second pass must not recollect already empty output");
        assertEquals(ClaimState.RELEASED, scheduler.ledger().find(claim.claimId()).orElseThrow().state());
        assertTrue(scheduler.outputs().ownerOfClaim(claim.claimId()).isEmpty());
        assertEquals(released, collector.collect(second, DEFAULTS), "completed run is instance-idempotent");
        assertEquals(1, h.port.calls.size());
    }

    private static final class Harness {
        final OutputProbe probe = new OutputProbe();
        final FakeCollectPort port = new FakeCollectPort(probe);
        final FakeDrainPort drainPort = new FakeDrainPort();
        Map<String, Integer> baseline = Map.of();
        List<OutputSpec> outputs = new ArrayList<>(List.of(PRIMARY, EXTRA, CHANCED));
        TailingsDrainer.Observation tailings = TailingsDrainer.Observation.confirmedEmpty();
        MachineRunCollector.RecoveryState recovery = MachineRunCollector.RecoveryState.initial();
        long tick = 50L;
        PortClaimScheduler scheduler;

        MachineRunCollector collector() {
            MachineOutputReader reader = new MachineOutputReader(probe);
            TailingsDrainer drainer = new TailingsDrainer(run -> tailings, drainPort);
            ReleaseVerifier verifier = new ReleaseVerifier(reader, scheduler);
            return new MachineRunCollector(reader, port, run -> outputs, run -> baseline, () -> tick, drainer,
                    verifier, run -> recovery);
        }
    }

    private static final class OutputProbe implements MachineOutputReader.Probe {
        private MachineOutputReader.Observation observation = new MachineOutputReader.Observation(true, 1L, Map.of(),
                false, "fake:output");

        MachineOutputReader.Observation observation() {
            return observation;
        }

        @Override
        public MachineOutputReader.Observation read(String stationId, String runId) {
            return observation;
        }

        void setOutputs(Map<String, Integer> outputs) {
            observation = new MachineOutputReader.Observation(observation.confirmed(), observation.revision() + 1,
                    outputs, observation.blockedByInventory(), observation.sourceRef());
        }

        void setConfirmed(boolean confirmed) {
            observation = new MachineOutputReader.Observation(confirmed, observation.revision() + 1,
                    observation.outputs(), observation.blockedByInventory(), observation.sourceRef());
        }

        void setBlocked(boolean blocked) {
            observation = new MachineOutputReader.Observation(observation.confirmed(), observation.revision() + 1,
                    observation.outputs(), blocked, observation.sourceRef());
        }
    }

    private static final class FakeCollectPort implements MachineRunCollector.OutputCollectPort {
        final OutputProbe probe;
        final List<String> calls = new ArrayList<>();
        final Map<String, ReceiptStatus> statusByKey = new LinkedHashMap<>();
        final Map<String, Integer> observedByKey = new LinkedHashMap<>();

        FakeCollectPort(OutputProbe probe) {
            this.probe = probe;
        }

        @Override
        public Receipt collect(MachineRun run, OutputSpec spec, int expected, int requested, long tick) {
            String key = OutputClassifier.key(spec);
            calls.add(key + ":" + requested);
            ReceiptStatus status = statusByKey.getOrDefault(key, ReceiptStatus.CONFIRMED);
            int observed = switch (status) {
                case CONFIRMED -> requested;
                case PARTIAL -> Math.min(requested, Math.max(0, observedByKey.getOrDefault(key, requested - 1)));
                default -> Math.min(requested, Math.max(0, observedByKey.getOrDefault(key, 0)));
            };
            if ((status == ReceiptStatus.CONFIRMED || status == ReceiptStatus.PARTIAL) && observed > 0) {
                LinkedHashMap<String, Integer> next = new LinkedHashMap<>(probe.observation().outputs());
                int left = Math.max(0, next.getOrDefault(key, 0) - observed);
                if (left == 0) next.remove(key); else next.put(key, left);
                probe.setOutputs(next);
            }
            return new Receipt(run.runId() + ":COLLECT:" + key + ":" + tick + ":" + calls.size(), ReceiptKind.COLLECT,
                    key, expected, observed, status, "fake:collect:" + run.stationId(), tick, "fake=true");
        }
    }

    private static final class FakeDrainPort implements TailingsDrainer.DrainPort {
        final List<String> calls = new ArrayList<>();
        ReceiptStatus status = ReceiptStatus.CONFIRMED;
        TailingsDecision.Action lastAction;

        @Override
        public Receipt drain(MachineRun run, TailingsDecision.Item item, long tick) {
            calls.add(item.key());
            lastAction = item.action();
            int observed = status == ReceiptStatus.CONFIRMED ? item.amount()
                    : status == ReceiptStatus.PARTIAL ? Math.max(0, item.amount() - 1) : 0;
            ReceiptKind kind = item.action() == TailingsDecision.Action.STORE_TO_OUTPUT ? ReceiptKind.COLLECT
                    : ReceiptKind.RETURN;
            return new Receipt(run.runId() + ":TAILINGS:" + item.key() + ":" + tick, kind, item.key(), item.amount(),
                    observed, status, "fake:tailings:" + run.stationId(), tick, "fake=true;action=" + item.action());
        }
    }
}
