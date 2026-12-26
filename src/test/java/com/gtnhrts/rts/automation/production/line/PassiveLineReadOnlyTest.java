package com.gtnhrts.rts.automation.production.line;

import static org.junit.jupiter.api.Assertions.*;

import com.gtnhrts.rts.api.plan.ExternalIoBinding;
import com.gtnhrts.rts.api.plan.IoRole;
import com.gtnhrts.rts.api.plan.LineBinding;
import com.gtnhrts.rts.api.plan.LineMode;
import com.gtnhrts.rts.api.plan.PassiveLine;
import com.gtnhrts.rts.api.plan.Receipt;
import com.gtnhrts.rts.api.plan.ReceiptKind;
import com.gtnhrts.rts.api.plan.ReceiptStatus;
import com.gtnhrts.rts.autocore.production.collect.ReleaseGate;
import com.gtnhrts.rts.autocore.production.line.LineCollectPlan;
import com.gtnhrts.rts.autocore.production.line.PassiveLineGuard;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;

/** P070 r2 passive-line read-only observation: never stock, supply, collected batch or completion. */
final class PassiveLineReadOnlyTest {
    private static final PassiveLine PASSIVE = new PassiveLine("line-passive", "recipe:passive",
            List.of(LineIoFixtures.KI), false);

    @Test
    void passiveObserverRecordsFilteredReadOnlyEvidenceWithoutSupplyOrCollect() {
        LineBinding line = LineIoFixtures.line("line-passive", LineMode.PASSIVE, true, 1);
        ExternalIoBinding binding = LineIoFixtures.binding("bind-passive", line.lineId(), IoRole.PASSIVE_OUTPUT,
                Map.of(LineIoFixtures.KI, 5), 20L);
        OutputProbe probe = new OutputProbe();
        probe.setCounts(Map.of(LineIoFixtures.KI, 7, LineIoFixtures.KD, 99), 4L);
        PassiveLineObserver observer = new PassiveLineObserver(new LineOutputReader(probe));
        PassiveLineObserver.Observation observation = observer.observe(PASSIVE, binding, 30L);
        assertTrue(observation.readable());
        assertEquals("", observation.blockerCode());
        assertFalse(observation.predictable());
        assertFalse(observation.supplyAllowed());
        assertTrue(observation.confirmedStock().isEmpty(), "passive observed output is never confirmed stock");
        assertEquals(Map.of(LineIoFixtures.KI, 7), observation.observed(),
                "only the passive line's declared output keys are shown; unrelated key is ignored");
        assertEquals(4L, observation.revision());
        assertEquals(1, probe.reads);
        Receipt receipt = observation.receipt();
        assertNotNull(receipt);
        assertEquals(ReceiptKind.DRAIN, receipt.kind(), "explicit read-only evidence marker, not a COLLECT action");
        assertEquals(ReceiptStatus.CONFIRMED, receipt.status());
        assertEquals(7, receipt.expected());
        assertEquals(7, receipt.observed());
        assertTrue(receipt.evidence().contains("readOnly=true"));
        assertTrue(receipt.evidence().contains("predictable=false"));
        assertTrue(receipt.evidence().contains("supply=false"));
        assertEquals(PassiveLineGuard.PASSIVE_LINE_EXPECTED,
                PassiveLineGuard.evaluate(PASSIVE, PassiveLineGuard.Use.SUPPLY, false).blockerCode());
        assertEquals(PassiveLineGuard.PASSIVE_LINE_EXPECTED,
                PassiveLineGuard.evaluate(PASSIVE, PassiveLineGuard.Use.COMPLETION_CONDITION, false).blockerCode());
        assertTrue(PassiveLineGuard.confirmedStock(PASSIVE, observation.observed()).isEmpty());
    }

    @Test
    void unknownPassiveReadOrNonPassiveBindingNeverBecomesObservedStock() {
        LineBinding line = LineIoFixtures.line("line-passive", LineMode.PASSIVE, true, 1);
        ExternalIoBinding passiveBinding = LineIoFixtures.binding("bind-passive", line.lineId(), IoRole.PASSIVE_OUTPUT,
                Map.of(), 20L);
        OutputProbe unknown = new OutputProbe();
        unknown.setConfirmed(false);
        PassiveLineObserver observer = new PassiveLineObserver(new LineOutputReader(unknown));
        PassiveLineObserver.Observation unavailable = observer.observe(PASSIVE, passiveBinding, 30L);
        assertFalse(unavailable.readable());
        assertFalse(unavailable.predictable());
        assertFalse(unavailable.supplyAllowed());
        assertEquals("RTS-EXEC-015", unavailable.blockerCode());
        assertTrue(unavailable.observed().isEmpty());
        assertNull(unavailable.receipt());
        assertTrue(unavailable.confirmedStock().isEmpty());
        assertEquals(1, unknown.reads, "unknown is read but never treated as zero or stock");

        ExternalIoBinding outputBinding = LineIoFixtures.binding("bind-output", line.lineId(), IoRole.OUTPUT,
                Map.of(), 20L);
        PassiveLineObserver.Observation wrongRole = observer.observe(PASSIVE, outputBinding, 31L);
        assertFalse(wrongRole.readable());
        assertEquals(PassiveLineGuard.PASSIVE_LINE_EXPECTED, wrongRole.blockerCode());
        assertTrue(wrongRole.observed().isEmpty());
        assertNull(wrongRole.receipt());
        assertEquals(1, unknown.reads, "wrong-role binding is rejected before reading output");

        ExternalIoBinding wrongLine = LineIoFixtures.binding("bind-other", "another-line", IoRole.PASSIVE_OUTPUT,
                Map.of(), 20L);
        PassiveLineObserver.Observation mismatch = observer.observe(PASSIVE, wrongLine, 32L);
        assertFalse(mismatch.readable());
        assertEquals(PassiveLineGuard.PASSIVE_LINE_EXPECTED, mismatch.blockerCode());
        assertEquals(1, unknown.reads);
    }

    @Test
    void passivePlanCannotEnterExternalIoCollectorOrPortAndDoesNotReadOutput() {
        LineBinding line = LineIoFixtures.line("line-passive", LineMode.PASSIVE, true, 1);
        ExternalIoBinding binding = LineIoFixtures.binding("bind-passive", line.lineId(), IoRole.PASSIVE_OUTPUT,
                Map.of(), 20L);
        LineCollectPlan plan = LineCollectPlan.bind(line, binding, List.of(), Map.of(), Map.of(), Map.of(),
                ReleaseGate.defaultPolicy(), false);
        assertTrue(plan.passive());
        assertFalse(plan.collectable());
        OutputProbe probe = new OutputProbe();
        probe.setCounts(Map.of(LineIoFixtures.KI, 7), 2L);
        AtomicInteger portCalls = new AtomicInteger();
        ExternalIoCollector collector = new ExternalIoCollector(new LineOutputReader(probe),
                (l, b, spec, expected, requested, tick) -> {
                    portCalls.incrementAndGet();
                    throw new AssertionError("passive must never call collect port");
                });
        ExternalIoCollector.Outcome outcome = collector.collect(plan, 50L);
        assertFalse(outcome.complete());
        assertEquals("RTS-EXEC-016", outcome.blockerCode());
        assertTrue(outcome.receipts().isEmpty());
        assertTrue(outcome.gate().orElseThrow().blockerCode().equals("RTS-EXEC-016"));
        assertEquals(0, portCalls.get());
        assertEquals(0, probe.reads, "passive collection is rejected before any output read/port action");
        assertEquals("rts.automation.production.line.blocker.016", ExternalIoCollector.messageKey("RTS-EXEC-016"));
        assertThrows(IllegalArgumentException.class,
                () -> new PassiveLine("line-passive", "recipe:passive", List.of(LineIoFixtures.KI), true));
    }
}
