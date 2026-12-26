package com.gtnhrts.rts.automation.production.line;

import static org.junit.jupiter.api.Assertions.*;

import com.gtnhrts.rts.api.blueprint.GridPos;
import com.gtnhrts.rts.api.plan.ExternalIoBinding;
import com.gtnhrts.rts.api.plan.IoRole;
import com.gtnhrts.rts.api.plan.LineBinding;
import com.gtnhrts.rts.api.plan.LineMode;
import com.gtnhrts.rts.api.plan.OutputPolicy;
import com.gtnhrts.rts.api.plan.Receipt;
import com.gtnhrts.rts.api.plan.ReceiptKind;
import com.gtnhrts.rts.api.plan.ReceiptStatus;
import com.gtnhrts.rts.api.recipe.OutputRole;
import com.gtnhrts.rts.api.recipe.OutputSpec;
import com.gtnhrts.rts.api.resource.FluidKey;
import com.gtnhrts.rts.api.resource.ItemKey;
import com.gtnhrts.rts.autocore.production.collect.OutputClassifier;
import com.gtnhrts.rts.autocore.production.collect.ReleaseGate;
import com.gtnhrts.rts.autocore.production.line.ExternalIoDelta;
import com.gtnhrts.rts.autocore.production.line.LineBaseline;
import com.gtnhrts.rts.autocore.production.line.LineCollectPlan;
import com.gtnhrts.rts.autocore.production.line.OutputBoxGate;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

/** P070 r2 external IO tests through injected read/collect/deposit seams and P067 pure gate. */
final class ExternalIoTest {
    private static LineCollectPlan plan(LineBinding line, ExternalIoBinding binding, List<OutputSpec> outputs,
            Map<String, Integer> expected, Map<String, Integer> received, Map<String, Integer> extras,
            boolean creditExtras) {
        return LineCollectPlan.bind(line, binding, outputs, expected, received, extras, ReleaseGate.defaultPolicy(),
                creditExtras);
    }

    @Test
    void proxyAndBlackBoxCollectIncrementWithP067GateReadyAndNeverWriteRelease() {
        for (LineMode mode : List.of(LineMode.PROXY, LineMode.BLACK_BOX)) {
            LineBinding line = LineIoFixtures.line("line-" + mode, mode, true, 1);
            ExternalIoBinding binding = LineIoFixtures.binding("bind-" + mode, line.lineId(), IoRole.OUTPUT,
                    Map.of(), 20L);
            OutputProbe probe = new OutputProbe();
            probe.setCounts(Map.of(LineIoFixtures.KI, 2, LineIoFixtures.KS, 1, LineIoFixtures.KD, 1), 2L);
            CollectPortFake port = new CollectPortFake(probe);
            ExternalIoCollector collector = new ExternalIoCollector(new LineOutputReader(probe), port);
            LineCollectPlan plan = plan(line, binding,
                    List.of(LineIoFixtures.PRIMARY, LineIoFixtures.EXTRA, LineIoFixtures.CHANCED),
                    Map.of(LineIoFixtures.KI, 2, LineIoFixtures.KS, 1), Map.of(), Map.of(), true);
            ExternalIoCollector.Outcome outcome = collector.collect(plan, 50L);
            assertTrue(outcome.complete(), mode.name());
            assertEquals("", outcome.blockerCode(), mode.name());
            assertTrue(outcome.gate().orElseThrow().canRelease(), mode.name());
            assertEquals("RELEASE", outcome.gate().orElseThrow().recoveryAction());
            assertEquals(3, outcome.receipts().size());
            assertEquals(List.of(LineIoFixtures.KI + ":2", LineIoFixtures.KS + ":1", LineIoFixtures.KD + ":1"),
                    port.calls);
            assertTrue(outcome.receipts().stream().allMatch(r -> r.kind() == ReceiptKind.COLLECT
                    && r.status() == ReceiptStatus.CONFIRMED));
            assertTrue(outcome.receipts().stream().noneMatch(r -> r.kind() == ReceiptKind.RELEASE),
                    "external collector hands receipts/gate to P067; it never writes the machine RELEASE");
            assertTrue(probe.observation().empty(), mode.name());
            assertTrue(outcome.delta().orElseThrow().stable());
            assertEquals("rts.automation.production.line.complete", ExternalIoCollector.messageKey(""));
            assertEquals(3, port.calls.size());
        }
    }

    @Test
    void oldGoodsAtBaselineAreNeverCollectedCountedOrOverwrittenAndResidualBlocksEmptyGate() {
        LineBinding line = LineIoFixtures.line("line-old", LineMode.PROXY, true, 1);
        ExternalIoBinding binding = LineIoFixtures.binding("bind-old", line.lineId(), IoRole.OUTPUT,
                Map.of(LineIoFixtures.KI, 4), 20L);
        OutputProbe probe = new OutputProbe();
        probe.setCounts(Map.of(LineIoFixtures.KI, 6, LineIoFixtures.KS, 1), 2L);
        CollectPortFake port = new CollectPortFake(probe);
        ExternalIoCollector collector = new ExternalIoCollector(new LineOutputReader(probe), port);
        LineCollectPlan plan = plan(line, binding, List.of(LineIoFixtures.PRIMARY, LineIoFixtures.EXTRA),
                Map.of(LineIoFixtures.KI, 2, LineIoFixtures.KS, 1), Map.of(), Map.of(), true);
        ExternalIoCollector.Outcome outcome = collector.collect(plan, 50L);
        assertFalse(outcome.complete());
        assertEquals("RTS-EXEC-013", outcome.blockerCode(), "old goods remain at the output so it is not empty");
        assertEquals(List.of(LineIoFixtures.KI + ":2", LineIoFixtures.KS + ":1"), port.calls);
        assertEquals(Map.of(LineIoFixtures.KI, 4), probe.observation().counts(),
                "the four baseline units of old goods are untouched");
        assertEquals(2, outcome.receipts().size());
        assertTrue(outcome.receipts().stream().allMatch(r -> r.kind() == ReceiptKind.COLLECT));
        assertEquals(4, outcome.delta().orElseThrow().baseline().get(LineIoFixtures.KI));
        assertEquals(2, outcome.receipts().stream().filter(r -> r.key().equals(LineIoFixtures.KI))
                .mapToInt(Receipt::observed).sum(), "old goods are not part of the receipt sum");
        assertFalse(outcome.gate().orElseThrow().pendingKeys().contains(LineIoFixtures.KI),
                "target was met by the two-unit increment only");
    }

    @Test
    void creditedGuaranteedExtrasMustBeCollectedWhileUncreditedOnesAreNotPromised() {
        LineBinding line = LineIoFixtures.line("line-credit", LineMode.BLACK_BOX, true, 1);
        ExternalIoBinding binding = LineIoFixtures.binding("bind-credit", line.lineId(), IoRole.OUTPUT, Map.of(), 20L);
        OutputProbe probe = new OutputProbe();
        probe.setCounts(Map.of(LineIoFixtures.KI, 2), 2L);
        CollectPortFake port = new CollectPortFake(probe);
        ExternalIoCollector collector = new ExternalIoCollector(new LineOutputReader(probe), port);
        LineCollectPlan credited = plan(line, binding, List.of(LineIoFixtures.PRIMARY, LineIoFixtures.EXTRA),
                Map.of(LineIoFixtures.KI, 2, LineIoFixtures.KS, 1), Map.of(), Map.of(), true);
        ExternalIoCollector.Outcome missing = collector.collect(credited, 50L);
        assertFalse(missing.complete());
        assertEquals("RTS-EXEC-011", missing.blockerCode());
        assertTrue(missing.gate().orElseThrow().pendingKeys().contains(LineIoFixtures.KS));
        assertTrue(missing.receipts().stream().noneMatch(r -> r.kind() == ReceiptKind.RELEASE));
        assertEquals(List.of(LineIoFixtures.KI + ":2"), port.calls);

        OutputProbe uncreditedProbe = new OutputProbe();
        uncreditedProbe.setCounts(Map.of(LineIoFixtures.KI, 2, LineIoFixtures.KS, 1), 2L);
        CollectPortFake uncreditedPort = new CollectPortFake(uncreditedProbe);
        ExternalIoCollector uncreditedCollector = new ExternalIoCollector(new LineOutputReader(uncreditedProbe),
                uncreditedPort);
        LineCollectPlan uncredited = plan(line, binding, List.of(LineIoFixtures.PRIMARY, LineIoFixtures.EXTRA),
                Map.of(LineIoFixtures.KI, 2), Map.of(), Map.of(), false);
        ExternalIoCollector.Outcome unpromised = uncreditedCollector.collect(uncredited, 50L);
        assertEquals(List.of(LineIoFixtures.KI + ":2"), uncreditedPort.calls,
                "uncredited guaranteed extra is not promised/collected and cannot gate on its count");
        assertTrue(uncredited.gateOutputs().stream().noneMatch(s -> s.equals(LineIoFixtures.EXTRA)));
        assertEquals(1, unpromised.receipts().size());
        assertFalse(unpromised.complete(), "uncollected content leaves the external output non-empty");
        assertEquals("RTS-EXEC-013", unpromised.blockerCode());
    }

    @Test
    void unknownObservationNegativeDeltaStaleBaselineAndDisabledLineFailClosedBeforeCollection() {
        LineBinding line = LineIoFixtures.line("line-fail", LineMode.PROXY, true, 1);
        ExternalIoBinding binding = LineIoFixtures.binding("bind-fail", line.lineId(), IoRole.OUTPUT, Map.of(), 20L);
        OutputProbe unknownProbe = new OutputProbe();
        unknownProbe.setConfirmed(false);
        CollectPortFake unknownPort = new CollectPortFake(unknownProbe);
        ExternalIoCollector.Outcome unknown = new ExternalIoCollector(new LineOutputReader(unknownProbe),
                unknownPort).collect(plan(line, binding, List.of(LineIoFixtures.PRIMARY),
                Map.of(LineIoFixtures.KI, 1), Map.of(), Map.of(), true), 50L);
        assertFalse(unknown.complete());
        assertEquals("RTS-EXEC-015", unknown.blockerCode());
        assertTrue(unknownPort.calls.isEmpty());
        assertEquals(1, unknown.receipts().size());
        assertEquals(ReceiptStatus.UNCONFIRMED, unknown.receipts().get(0).status());

        ExternalIoBinding withBaseline = LineIoFixtures.binding("bind-fail", line.lineId(), IoRole.OUTPUT,
                Map.of(LineIoFixtures.KI, 4), 20L);
        OutputProbe lowProbe = new OutputProbe();
        lowProbe.setCounts(Map.of(LineIoFixtures.KI, 3), 2L);
        CollectPortFake lowPort = new CollectPortFake(lowProbe);
        ExternalIoCollector.Outcome negative = new ExternalIoCollector(new LineOutputReader(lowProbe), lowPort)
                .collect(plan(line, withBaseline, List.of(LineIoFixtures.PRIMARY),
                        Map.of(LineIoFixtures.KI, 1), Map.of(), Map.of(), true), 50L);
        assertFalse(negative.complete());
        assertEquals("RTS-EXEC-015", negative.blockerCode());
        assertTrue(lowPort.calls.isEmpty(), "negative delta never requests a debit or collection");
        assertEquals(ReceiptStatus.STALE, negative.receipts().get(0).status());
        assertFalse(negative.delta().orElseThrow().stable());
        assertEquals(4, negative.delta().orElseThrow().baseline().get(LineIoFixtures.KI));

        OutputProbe staleProbe = new OutputProbe();
        staleProbe.setCounts(Map.of(LineIoFixtures.KI, 8), 2L);
        CollectPortFake stalePort = new CollectPortFake(staleProbe);
        ExternalIoCollector staleCollector = new ExternalIoCollector(new LineOutputReader(staleProbe), stalePort);
        LineBaseline oldBaseline = new LineBaseline("bind-fail", Map.of(LineIoFixtures.KI, 4), 19L);
        ExternalIoCollector.Outcome stale = staleCollector.collect(plan(line, withBaseline,
                List.of(LineIoFixtures.PRIMARY), Map.of(LineIoFixtures.KI, 1), Map.of(), Map.of(), true),
                oldBaseline, 50L);
        assertFalse(stale.complete());
        assertEquals("RTS-EXEC-014", stale.blockerCode());
        assertTrue(stalePort.calls.isEmpty());
        assertTrue(stale.receipts().isEmpty());

        LineBinding disabled = LineIoFixtures.line("line-disabled", LineMode.PROXY, false, 2);
        ExternalIoBinding disabledBinding = LineIoFixtures.binding("bind-disabled", disabled.lineId(), IoRole.OUTPUT,
                Map.of(), 20L);
        OutputProbe disabledProbe = new OutputProbe();
        disabledProbe.setCounts(Map.of(LineIoFixtures.KI, 2), 2L);
        CollectPortFake disabledPort = new CollectPortFake(disabledProbe);
        ExternalIoCollector.Outcome disabledOutcome = new ExternalIoCollector(new LineOutputReader(disabledProbe),
                disabledPort).collect(plan(disabled, disabledBinding, List.of(LineIoFixtures.PRIMARY),
                Map.of(LineIoFixtures.KI, 1), Map.of(), Map.of(), true), 50L);
        assertFalse(disabledOutcome.complete());
        assertEquals("RTS-EXEC-014", disabledOutcome.blockerCode());
        assertTrue(disabledPort.calls.isEmpty());
    }

    @Test
    void partialUnconfirmedStaleFailedAndInvalidReceiptsNeverCountAsFullOrReplay() {
        LineBinding line = LineIoFixtures.line("line-receipt", LineMode.PROXY, true, 1);
        ExternalIoBinding binding = LineIoFixtures.binding("bind-receipt", line.lineId(), IoRole.OUTPUT, Map.of(), 20L);
        // PARTIAL records only observed=1 of requested=3; no hidden retry loop.
        OutputProbe partialProbe = new OutputProbe();
        partialProbe.setCounts(Map.of(LineIoFixtures.KI, 3), 2L);
        CollectPortFake partialPort = new CollectPortFake(partialProbe);
        partialPort.status = ReceiptStatus.PARTIAL;
        partialPort.observed = 1;
        ExternalIoCollector partialCollector = new ExternalIoCollector(new LineOutputReader(partialProbe),
                partialPort);
        ExternalIoCollector.Outcome partial = partialCollector.collect(plan(line, binding,
                List.of(LineIoFixtures.PRIMARY), Map.of(LineIoFixtures.KI, 3), Map.of(), Map.of(), true), 50L);
        assertFalse(partial.complete());
        assertEquals("RTS-EXEC-011", partial.blockerCode(), "only observed=1 counted; target 3 still short");
        assertEquals(List.of(LineIoFixtures.KI + ":3"), partialPort.calls);
        assertEquals(1, partial.receipts().size());
        assertEquals(ReceiptStatus.PARTIAL, partial.receipts().get(0).status());
        assertEquals(1, partial.receipts().get(0).observed());
        assertEquals(Map.of(LineIoFixtures.KI, 2), partialProbe.observation().counts(),
                "one observed unit left the box; no retry was performed");
        assertEquals(1, partialPort.calls.size());

        for (ReceiptStatus scripted : List.of(ReceiptStatus.UNCONFIRMED, ReceiptStatus.STALE,
                ReceiptStatus.FAILED)) {
            OutputProbe probe = new OutputProbe();
            probe.setCounts(Map.of(LineIoFixtures.KI, 2), 2L);
            CollectPortFake port = new CollectPortFake(probe);
            port.status = scripted;
            port.observed = 0;
            ExternalIoCollector.Outcome result = new ExternalIoCollector(new LineOutputReader(probe), port).collect(
                    plan(line, binding, List.of(LineIoFixtures.PRIMARY), Map.of(LineIoFixtures.KI, 2), Map.of(),
                            Map.of(), true), 50L);
            assertFalse(result.complete(), scripted.name());
            String expected = switch (scripted) {
                case UNCONFIRMED -> "RTS-EXEC-008";
                case STALE -> "RTS-EXEC-010";
                default -> "RTS-EXEC-011";
            };
            assertEquals(expected, result.blockerCode(), scripted.name());
            assertEquals(1, result.receipts().size());
            assertEquals(scripted, result.receipts().get(0).status());
            assertEquals(0, result.receipts().get(0).observed());
            assertEquals(Map.of(LineIoFixtures.KI, 2), probe.observation().counts(),
                    "unconfirmed/stale/failed never removes stock");
        }
        OutputProbe invalidProbe = new OutputProbe();
        invalidProbe.setCounts(Map.of(LineIoFixtures.KI, 2), 2L);
        LineOutputReader reader = new LineOutputReader(invalidProbe);
        ExternalIoCollector.Outcome invalid = new ExternalIoCollector(reader,
                (l, b, spec, expected, requested, tick) -> null)
                .collect(plan(line, binding, List.of(LineIoFixtures.PRIMARY), Map.of(LineIoFixtures.KI, 2),
                        Map.of(), Map.of(), true), 50L);
        assertFalse(invalid.complete());
        assertEquals("RTS-EXEC-008", invalid.blockerCode());
        assertEquals(ReceiptStatus.UNCONFIRMED, invalid.receipts().get(0).status());
        assertEquals(Map.of(LineIoFixtures.KI, 2), invalidProbe.observation().counts());
    }

    @Test
    void sharedOutputNotReadyBlocks012EvenWhenLocalIncrementWasCollected() {
        LineBinding line = LineIoFixtures.line("line-shared", LineMode.PROXY, true, 1);
        ExternalIoBinding binding = LineIoFixtures.binding("bind-shared", line.lineId(), IoRole.OUTPUT, Map.of(), 20L);
        OutputProbe probe = new OutputProbe();
        probe.setCounts(Map.of(LineIoFixtures.KI, 1), 2L);
        CollectPortFake port = new CollectPortFake(probe);
        ExternalIoCollector collector = new ExternalIoCollector(new LineOutputReader(probe), port);
        LineCollectPlan notReady = plan(line, binding, List.of(LineIoFixtures.PRIMARY),
                Map.of(LineIoFixtures.KI, 1), Map.of(), Map.of(), true).withSharedOutputReady(false);
        ExternalIoCollector.Outcome blocked = collector.collect(notReady, 50L);
        assertFalse(blocked.complete());
        assertEquals("RTS-EXEC-012", blocked.blockerCode());
        assertEquals("SHARED_OUTPUT", blocked.gate().orElseThrow().recoveryAction());
        assertEquals(List.of(LineIoFixtures.KI + ":1"), port.calls);
        assertTrue(blocked.receipts().stream().noneMatch(r -> r.kind() == ReceiptKind.RELEASE));
    }

    @Test
    void boxSinkAdmitsOnlyFreeCapacityAndHandlesUnknownOrUnconfirmedDeposit() {
        OutputProbe probe = new OutputProbe();
        probe.setBox(Map.of(LineIoFixtures.KI, 5), Map.of(LineIoFixtures.KI, 3), 2L);
        DepositPortFake port = new DepositPortFake(probe);
        LineBinding line = LineIoFixtures.line("line-box", LineMode.PROXY, true, 1);
        ExternalIoBinding binding = LineIoFixtures.binding("bind-box", line.lineId(), IoRole.OUTPUT, Map.of(), 20L);
        OutputBoxSink sink = new OutputBoxSink(new LineOutputReader(probe), port);
        OutputBoxSink.Outcome partial = sink.store(line, binding, Map.of(LineIoFixtures.KI, 4), 50L);
        assertFalse(partial.complete());
        assertEquals("RTS-EXEC-011", partial.blockerCode());
        assertFalse(partial.admission().acceptedAll());
        assertEquals(Map.of(LineIoFixtures.KI, 3), partial.admission().accepted());
        assertEquals(Map.of(LineIoFixtures.KI, 1), partial.admission().unplaced());
        assertEquals(List.of(LineIoFixtures.KI + ":3"), port.calls);
        assertEquals(Map.of(LineIoFixtures.KI, 3), partial.deposited());
        assertEquals(Map.of(LineIoFixtures.KI, 8), probe.observation().counts(),
                "existing five units are preserved; only the confirmed three were added");
        assertEquals(1, partial.receipts().size());
        assertEquals(ReceiptKind.DEPOSIT, partial.receipts().get(0).kind());
        assertEquals(ReceiptStatus.CONFIRMED, partial.receipts().get(0).status());

        OutputProbe noRoomProbe = new OutputProbe();
        noRoomProbe.setBox(Map.of(LineIoFixtures.KI, 64), Map.of(LineIoFixtures.KI, 0), 2L);
        DepositPortFake noRoomPort = new DepositPortFake(noRoomProbe);
        OutputBoxSink.Outcome full = new OutputBoxSink(new LineOutputReader(noRoomProbe), noRoomPort)
                .store(line, binding, Map.of(LineIoFixtures.KI, 1), 50L);
        assertFalse(full.complete());
        assertEquals("RTS-EXEC-011", full.blockerCode());
        assertTrue(noRoomPort.calls.isEmpty());
        assertTrue(full.receipts().isEmpty());
        assertEquals(Map.of(LineIoFixtures.KI, 64), noRoomProbe.observation().counts(), "full box is untouched");

        OutputProbe unknownProbe = new OutputProbe();
        unknownProbe.setConfirmed(false);
        DepositPortFake unknownPort = new DepositPortFake(unknownProbe);
        OutputBoxSink.Outcome unknown = new OutputBoxSink(new LineOutputReader(unknownProbe), unknownPort)
                .store(line, binding, Map.of(LineIoFixtures.KI, 1), 50L);
        assertFalse(unknown.complete());
        assertEquals("RTS-EXEC-015", unknown.blockerCode());
        assertTrue(unknown.admission().retryable());
        assertTrue(unknownPort.calls.isEmpty());

        OutputProbe rejectProbe = new OutputProbe();
        rejectProbe.setBox(Map.of(LineIoFixtures.KI, 5), Map.of(LineIoFixtures.KI, 3), 2L);
        DepositPortFake rejectPort = new DepositPortFake(rejectProbe);
        rejectPort.status = ReceiptStatus.UNCONFIRMED;
        rejectPort.observed = 0;
        OutputBoxSink.Outcome rejected = new OutputBoxSink(new LineOutputReader(rejectProbe), rejectPort)
                .store(line, binding, Map.of(LineIoFixtures.KI, 2), 50L);
        assertFalse(rejected.complete());
        assertEquals("RTS-EXEC-015", rejected.blockerCode());
        assertEquals(1, rejected.receipts().size());
        assertEquals(ReceiptStatus.UNCONFIRMED, rejected.receipts().get(0).status());
        assertEquals(Map.of(LineIoFixtures.KI, 5), rejectProbe.observation().counts(),
                "unconfirmed deposit never counts or overwrites old goods");
        assertTrue(rejected.deposited().isEmpty());
    }

    @Test
    void sameAsBaselineProducesZeroDeltaNoPortCallAndNoDebit() {
        LineBinding line = LineIoFixtures.line("line-flat", LineMode.PROXY, true, 1);
        ExternalIoBinding binding = LineIoFixtures.binding("bind-flat", line.lineId(), IoRole.OUTPUT,
                Map.of(LineIoFixtures.KI, 4), 20L);
        OutputProbe probe = new OutputProbe();
        probe.setCounts(Map.of(LineIoFixtures.KI, 4), 2L);
        CollectPortFake port = new CollectPortFake(probe);
        ExternalIoCollector.Outcome flat = new ExternalIoCollector(new LineOutputReader(probe), port).collect(
                plan(line, binding, List.of(LineIoFixtures.PRIMARY), Map.of(LineIoFixtures.KI, 4), Map.of(), Map.of(),
                        true), 50L);
        assertTrue(port.calls.isEmpty());
        assertFalse(flat.complete(), "existing baseline stock can never satisfy this run's expected output");
        assertEquals("RTS-EXEC-011", flat.blockerCode());
        assertTrue(flat.receipts().isEmpty());
        assertEquals(0L, flat.delta().orElseThrow().deltaFor(LineIoFixtures.KI));
        assertEquals(4, probe.observation().counts().get(LineIoFixtures.KI), "no stock is debited");
    }

    @Test
    void chancedExtraAbsentIsNoThresholdAndFluidPrimaryCollectsWithSolidGuaranteedExtra() {
        LineBinding line = LineIoFixtures.line("line-mixed", LineMode.PROXY, true, 1);
        ExternalIoBinding binding = LineIoFixtures.binding("bind-mixed", line.lineId(), IoRole.OUTPUT, Map.of(), 20L);
        OutputProbe absentProbe = new OutputProbe();
        absentProbe.setCounts(Map.of(LineIoFixtures.KI, 1), 2L);
        CollectPortFake absentPort = new CollectPortFake(absentProbe);
        ExternalIoCollector.Outcome absent = new ExternalIoCollector(new LineOutputReader(absentProbe), absentPort)
                .collect(plan(line, binding, List.of(LineIoFixtures.PRIMARY, LineIoFixtures.CHANCED),
                        Map.of(LineIoFixtures.KI, 1), Map.of(), Map.of(), true), 50L);
        assertTrue(absent.complete(), "absent probability extra neither blocks nor calls the port");
        assertEquals(List.of(LineIoFixtures.KI + ":1"), absentPort.calls);
        assertTrue(absent.receipts().stream().noneMatch(r -> r.key().equals(LineIoFixtures.KD)));

        OutputSpec fluidPrimary = new OutputSpec(null, LineIoFixtures.WATER, 1000, 10000, OutputRole.PRIMARY);
        String fluidKey = OutputClassifier.key(fluidPrimary);
        OutputPolicy noEmptyPort = new OutputPolicy(com.gtnhrts.rts.api.plan.OutputDisposition.COLLECT_AND_COUNT,
                com.gtnhrts.rts.api.plan.OutputDisposition.COLLECT_AND_COUNT,
                com.gtnhrts.rts.api.plan.OutputDisposition.COLLECT_OBSERVED,
                com.gtnhrts.rts.api.plan.TailingsDisposition.RETURN_TO_SOURCE, false, 8, 10);
        LineCollectPlan mixed = LineCollectPlan.bind(line, binding, List.of(fluidPrimary, LineIoFixtures.EXTRA),
                Map.of(fluidKey, 1000, LineIoFixtures.KS, 1), Map.of(), Map.of(), noEmptyPort, true);
        OutputProbe mixedProbe = new OutputProbe();
        mixedProbe.setCounts(Map.of(fluidKey, 1500, LineIoFixtures.KS, 2), 2L);
        CollectPortFake mixedPort = new CollectPortFake(mixedProbe);
        ExternalIoCollector.Outcome mixedOutcome = new ExternalIoCollector(new LineOutputReader(mixedProbe),
                mixedPort).collect(mixed, 50L);
        assertTrue(mixedOutcome.complete());
        assertEquals(List.of(fluidKey + ":1000", LineIoFixtures.KS + ":1"), mixedPort.calls,
                "fluid primary and solid extra each cap to this run's expected amount, not the raw box delta");
        assertEquals(2, mixedOutcome.receipts().size());
        assertEquals(Map.of(fluidKey, 500, LineIoFixtures.KS, 1), mixedProbe.observation().counts(),
                "excess 500mB and extra 1 are not taken as ours");
    }

    @Test
    void inventoryBlockedOutputStopsBeforePortAndUnstableReadDoesNotRelease() {
        LineBinding line = LineIoFixtures.line("line-blocked", LineMode.BLACK_BOX, true, 1);
        ExternalIoBinding binding = LineIoFixtures.binding("bind-blocked", line.lineId(), IoRole.OUTPUT,
                Map.of(), 20L);
        OutputProbe probe = new OutputProbe();
        probe.setBlockedInventory(Map.of(LineIoFixtures.KI, 1), 2L);
        CollectPortFake port = new CollectPortFake(probe);
        ExternalIoCollector.Outcome blocked = new ExternalIoCollector(new LineOutputReader(probe), port).collect(
                plan(line, binding, List.of(LineIoFixtures.PRIMARY), Map.of(LineIoFixtures.KI, 1), Map.of(),
                        Map.of(), true), 50L);
        assertFalse(blocked.complete());
        assertEquals("RTS-EXEC-011", blocked.blockerCode());
        assertTrue(port.calls.isEmpty(), "blocked output/destination is not touched or retried");
        assertTrue(blocked.receipts().isEmpty());
        assertTrue(probe.observation().counts().containsKey(LineIoFixtures.KI));
    }
}

final class LineIoFixtures {
    static final ItemKey IRON = ItemKey.of("minecraft:iron_ingot", 0, "");
    static final ItemKey SLAG = ItemKey.of("mod:slag", 0, "");
    static final ItemKey DUST = ItemKey.of("mod:dust", 0, "");
    static final FluidKey WATER = FluidKey.of("minecraft:water", "");
    static final OutputSpec PRIMARY = new OutputSpec(IRON, null, 1, 10000, OutputRole.PRIMARY);
    static final OutputSpec EXTRA = new OutputSpec(SLAG, null, 1, 10000, OutputRole.EXTRA);
    static final OutputSpec CHANCED = new OutputSpec(DUST, null, 1, 2500, OutputRole.EXTRA);
    static final String KI = OutputClassifier.key(PRIMARY);
    static final String KS = OutputClassifier.key(EXTRA);
    static final String KD = OutputClassifier.key(CHANCED);
    static final GridPos MACHINE = new GridPos(0, 64, 0);
    static final GridPos IN_PORT = new GridPos(1, 64, 0);
    static final GridPos OUT_PORT = new GridPos(2, 64, 0);

    private LineIoFixtures() {
    }

    static LineBinding line(String id, LineMode mode, boolean enabled, int version) {
        return new LineBinding(id, "name-" + id, mode, enabled, 0, MACHINE, IN_PORT, OUT_PORT, "recipe:line",
                mode == LineMode.PASSIVE ? List.of(KI) : List.of(), version);
    }

    static ExternalIoBinding binding(String id, String lineId, IoRole role, Map<String, Integer> baseline,
            long observedAt) {
        return new ExternalIoBinding(id, lineId, role, OUT_PORT, new LinkedHashMap<>(baseline), observedAt);
    }
}

final class OutputProbe implements LineOutputReader.Probe {
    private LineOutputReader.Observation observation = new LineOutputReader.Observation(true, 1L, Map.of(), Map.of(),
            false, "fake:line-output");
    int reads;

    LineOutputReader.Observation observation() {
        return observation;
    }

    @Override
    public LineOutputReader.Observation read(String lineId, String bindingId) {
        reads++;
        return observation;
    }

    void setCounts(Map<String, Integer> counts, long revision) {
        observation = new LineOutputReader.Observation(observation.confirmed(), revision, counts,
                observation.remainingCapacity(), observation.blockedByInventory(), observation.sourceRef());
    }

    void setBox(Map<String, Integer> counts, Map<String, Integer> remainingCapacity, long revision) {
        observation = new LineOutputReader.Observation(true, revision, counts, remainingCapacity, false,
                observation.sourceRef());
    }

    void setConfirmed(boolean confirmed) {
        observation = new LineOutputReader.Observation(confirmed, observation.revision(),
                confirmed ? observation.counts() : Map.of(), observation.remainingCapacity(), false,
                observation.sourceRef());
    }

    void setBlockedInventory(Map<String, Integer> counts, long revision) {
        observation = new LineOutputReader.Observation(true, revision, counts, Map.of(), true,
                observation.sourceRef());
    }

    void consume(String key, int amount) {
        LinkedHashMap<String, Integer> next = new LinkedHashMap<>(observation.counts());
        int left = Math.max(0, next.getOrDefault(key, 0) - amount);
        if (left == 0) next.remove(key); else next.put(key, left);
        observation = new LineOutputReader.Observation(observation.confirmed(), observation.revision() + 1, next,
                observation.remainingCapacity(), observation.blockedByInventory(), observation.sourceRef());
    }

    void deposit(String key, int amount) {
        LinkedHashMap<String, Integer> next = new LinkedHashMap<>(observation.counts());
        next.merge(key, amount, Integer::sum);
        LinkedHashMap<String, Integer> capacity = new LinkedHashMap<>(observation.remainingCapacity());
        int free = Math.max(0, capacity.getOrDefault(key, 0) - amount);
        if (free == 0) capacity.remove(key); else capacity.put(key, free);
        observation = new LineOutputReader.Observation(observation.confirmed(), observation.revision() + 1, next,
                capacity, observation.blockedByInventory(), observation.sourceRef());
    }
}

final class CollectPortFake implements ExternalIoCollector.CollectPort {
    final OutputProbe probe;
    final List<String> calls = new ArrayList<>();
    ReceiptStatus status = ReceiptStatus.CONFIRMED;
    int observed = -1;

    CollectPortFake(OutputProbe probe) {
        this.probe = probe;
    }

    @Override
    public Receipt collect(LineBinding line, ExternalIoBinding binding, OutputSpec spec, int expected, int requested,
            long tick) {
        String key = OutputClassifier.key(spec);
        calls.add(key + ":" + requested);
        int got = status == ReceiptStatus.CONFIRMED ? requested
                : status == ReceiptStatus.PARTIAL ? Math.min(requested, Math.max(0, observed < 0 ? requested - 1
                : observed)) : 0;
        if ((status == ReceiptStatus.CONFIRMED || status == ReceiptStatus.PARTIAL) && got > 0) {
            probe.consume(key, got);
        }
        return new Receipt(line.lineId() + ":COLLECT:" + key + ":" + tick + ":" + calls.size(), ReceiptKind.COLLECT,
                key, expected, got, status, "fake:collect:" + binding.bindingId(), tick, "fake=true");
    }
}

final class DepositPortFake implements OutputBoxSink.DepositPort {
    final OutputProbe probe;
    final List<String> calls = new ArrayList<>();
    ReceiptStatus status = ReceiptStatus.CONFIRMED;
    int observed = -1;

    DepositPortFake(OutputProbe probe) {
        this.probe = probe;
    }

    @Override
    public Receipt deposit(LineBinding line, ExternalIoBinding binding, String key, int amount, long tick) {
        calls.add(key + ":" + amount);
        int got = status == ReceiptStatus.CONFIRMED ? amount
                : status == ReceiptStatus.PARTIAL ? Math.min(amount, Math.max(0, observed < 0 ? amount - 1 : observed))
                : 0;
        if ((status == ReceiptStatus.CONFIRMED || status == ReceiptStatus.PARTIAL) && got > 0) {
            probe.deposit(key, got);
        }
        return new Receipt(line.lineId() + ":DEPOSIT:" + key + ":" + tick + ":" + calls.size(), ReceiptKind.DEPOSIT,
                key, amount, got, status, "fake:deposit:" + binding.bindingId(), tick, "fake=true");
    }
}
