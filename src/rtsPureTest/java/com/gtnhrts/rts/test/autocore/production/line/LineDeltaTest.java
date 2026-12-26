package com.gtnhrts.rts.test.autocore.production.line;

import static org.junit.jupiter.api.Assertions.*;

import com.gtnhrts.rts.api.blueprint.GridPos;
import com.gtnhrts.rts.api.plan.ExternalIoBinding;
import com.gtnhrts.rts.api.plan.IoRole;
import com.gtnhrts.rts.api.plan.LineBinding;
import com.gtnhrts.rts.api.plan.LineMode;
import com.gtnhrts.rts.api.plan.OutputPolicy;
import com.gtnhrts.rts.api.recipe.OutputRole;
import com.gtnhrts.rts.api.recipe.OutputSpec;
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

/** P070 pure external IO baseline delta, receipt reconciliation, box gate and plan projection tests. */
final class LineDeltaTest {
    @Test
    void baselineDeltaUsesPositiveIncrementOnlyAndOldGoodsArePreservedImmutable() {
        ExternalIoBinding binding = LineTestSupport.binding("bind-out", "line-proxy", IoRole.OUTPUT,
                Map.of(LineTestSupport.KI, 4, LineTestSupport.KS, 1), 20L);
        LineBaseline baseline = LineBaseline.from(binding);
        assertEquals(new LineBaseline("bind-out", Map.of(LineTestSupport.KI, 4, LineTestSupport.KS, 1), 20L), baseline);
        assertTrue(baseline.matches(binding));
        ExternalIoDelta delta = ExternalIoDelta.compute(baseline, binding,
                Map.of(LineTestSupport.KI, 6, LineTestSupport.KS, 1, LineTestSupport.KD, 2), true);
        assertTrue(delta.stable());
        assertEquals("", delta.blockerCode());
        assertEquals(2L, delta.deltaFor(LineTestSupport.KI));
        assertEquals(0L, delta.deltaFor(LineTestSupport.KS));
        assertEquals(2L, delta.deltaFor(LineTestSupport.KD));
        assertEquals(2L, delta.delta().get(LineTestSupport.KI));
        assertEquals(4, delta.baseline().get(LineTestSupport.KI));
        assertEquals(4, baseline.baselineFor(LineTestSupport.KI), "collection never decrements the frozen baseline");
        assertEquals(new ArrayList<>(delta.delta().keySet()),
                delta.delta().keySet().stream().sorted().toList(), "canonical keys are stably sorted");
        assertEquals(new ArrayList<>(delta.baseline().keySet()),
                delta.baseline().keySet().stream().sorted().toList());
        assertThrows(UnsupportedOperationException.class, () -> delta.delta().put("x", 1L));
        assertThrows(UnsupportedOperationException.class, () -> baseline.counts().put("x", 1));
    }

    @Test
    void currentAtOrBelowBaselineYieldsZeroOr015NeverNegativeOrDebited() {
        ExternalIoBinding binding = LineTestSupport.binding("bind-out", "line-proxy", IoRole.OUTPUT,
                Map.of(LineTestSupport.KI, 5), 20L);
        LineBaseline baseline = LineBaseline.from(binding);
        ExternalIoDelta same = ExternalIoDelta.compute(baseline, binding, Map.of(LineTestSupport.KI, 5), true);
        assertTrue(same.stable());
        assertEquals(0L, same.deltaFor(LineTestSupport.KI));
        assertEquals(0L, same.deltaFor(LineTestSupport.KD));
        ExternalIoDelta lower = ExternalIoDelta.compute(baseline, binding, Map.of(LineTestSupport.KI, 3), true);
        assertFalse(lower.stable());
        assertEquals(ExternalIoDelta.UNSTABLE, lower.blockerCode());
        assertTrue(lower.delta().isEmpty(), "one negative key rejects the whole unstable read");
        assertEquals(5, lower.baseline().get(LineTestSupport.KI));
        ExternalIoDelta missingKey = ExternalIoDelta.compute(baseline, binding, Map.of(), true);
        assertEquals(ExternalIoDelta.UNSTABLE, missingKey.blockerCode());
        assertTrue(missingKey.delta().isEmpty());
        ExternalIoDelta unknown = ExternalIoDelta.compute(baseline, binding, Map.of(), false);
        assertEquals(ExternalIoDelta.UNSTABLE, unknown.blockerCode());
        assertTrue(unknown.delta().isEmpty());
    }

    @Test
    void baselineMustMatchBindingIdAndObservedAtOrReports014() {
        ExternalIoBinding binding = LineTestSupport.binding("bind-new", "line-proxy", IoRole.OUTPUT,
                Map.of(LineTestSupport.KI, 2), 30L);
        LineBaseline oldId = new LineBaseline("bind-old", Map.of(LineTestSupport.KI, 2), 30L);
        ExternalIoDelta rebound = ExternalIoDelta.compute(oldId, binding, Map.of(LineTestSupport.KI, 8), true);
        assertFalse(rebound.stable());
        assertEquals(ExternalIoDelta.BINDING_INVALID, rebound.blockerCode());
        assertTrue(rebound.delta().isEmpty());
        LineBaseline oldClock = new LineBaseline("bind-new", Map.of(LineTestSupport.KI, 2), 29L);
        ExternalIoDelta stale = ExternalIoDelta.compute(oldClock, binding, Map.of(LineTestSupport.KI, 8), true);
        assertEquals(ExternalIoDelta.BINDING_INVALID, stale.blockerCode());
        assertFalse(oldClock.matches(binding));
        assertTrue(oldClock.withBinding("bind-new", 30L, Map.of(LineTestSupport.KI, 2)).matches(binding),
                "an explicit P069 binding/rebuild observation is required to refresh");
        assertThrows(IllegalArgumentException.class, () -> new LineBaseline("", Map.of(), 0L));
        assertThrows(IllegalArgumentException.class, () -> new LineBaseline("b", Map.of("k", -1), 0L));
        assertThrows(IllegalArgumentException.class, () -> new LineBaseline("b", Map.of(" ", 1), 0L));
        assertThrows(IllegalArgumentException.class, () -> new LineBaseline("b", Map.of(), -1L));
    }

    @Test
    void receiptSumIsAuthoritativeAndMismatchWithObservedDeltaReports015() {
        ExternalIoBinding binding = LineTestSupport.binding("bind-out", "line-proxy", IoRole.OUTPUT,
                Map.of(LineTestSupport.KI, 4), 20L);
        ExternalIoDelta delta = ExternalIoDelta.compute(LineBaseline.from(binding), binding,
                Map.of(LineTestSupport.KI, 14, LineTestSupport.KS, 2), true);
        assertEquals(10L, delta.deltaFor(LineTestSupport.KI));
        assertEquals(2L, delta.deltaFor(LineTestSupport.KS));
        ExternalIoDelta.ReceiptsCheck mismatch = delta.checkReceipts(Map.of(LineTestSupport.KI, 8,
                LineTestSupport.KS, 2));
        assertFalse(mismatch.consistent());
        assertEquals(ExternalIoDelta.UNSTABLE, mismatch.blockerCode());
        assertEquals(Map.of(LineTestSupport.KI, 8, LineTestSupport.KS, 2), mismatch.authoritative(),
                "receipts win over observed-only ending delta");
        assertEquals(Map.of(LineTestSupport.KI, 8), mismatch.differingKeys());
        ExternalIoDelta.ReceiptsCheck exact = delta.checkReceipts(Map.of(LineTestSupport.KI, 10,
                LineTestSupport.KS, 2));
        assertTrue(exact.consistent());
        assertEquals("", exact.blockerCode());
        assertTrue(exact.differingKeys().isEmpty());
        ExternalIoDelta.ReceiptsCheck missing = delta.checkReceipts(Map.of());
        assertFalse(missing.consistent());
        assertEquals(Map.of(), missing.authoritative());
        assertEquals(Map.of(LineTestSupport.KI, 0, LineTestSupport.KS, 0), missing.differingKeys());
        assertThrows(IllegalArgumentException.class, () -> delta.checkReceipts(Map.of("k", -1)));
    }

    @Test
    void outputBoxGateAdmitsOnlyFreeCapacityAndMarksFullOrUnknown() {
        OutputBoxGate gate = new OutputBoxGate(true, 5L, Map.of(LineTestSupport.KI, 5),
                Map.of(LineTestSupport.KI, 3, LineTestSupport.KS, 2));
        OutputBoxGate.Admission partial = gate.admit(Map.of(LineTestSupport.KI, 4, LineTestSupport.KS, 1));
        assertFalse(partial.acceptedAll());
        assertEquals(Map.of(LineTestSupport.KI, 3, LineTestSupport.KS, 1), partial.accepted());
        assertEquals(Map.of(LineTestSupport.KI, 1), partial.unplaced());
        assertEquals(OutputBoxGate.BOX_FULL, partial.blockerCode());
        assertTrue(partial.retryable());
        assertEquals(5, gate.counts().get(LineTestSupport.KI), "old goods/counts are untouched by admission");
        OutputBoxGate.Admission full = gate.admit(Map.of(LineTestSupport.KI, 4));
        assertEquals(Map.of(LineTestSupport.KI, 3), full.accepted());
        assertEquals(Map.of(LineTestSupport.KI, 1), full.unplaced());
        OutputBoxGate.Admission enough = gate.admit(Map.of(LineTestSupport.KI, 3, LineTestSupport.KS, 2));
        assertTrue(enough.acceptedAll());
        assertEquals("", enough.blockerCode());
        assertFalse(enough.retryable());
        assertEquals(Map.of(LineTestSupport.KI, 3, LineTestSupport.KS, 2), enough.accepted());

        OutputBoxGate.Admission none = gate.admit(Map.of(LineTestSupport.KD, 1));
        assertFalse(none.acceptedAll());
        assertTrue(none.accepted().isEmpty());
        assertEquals(Map.of(LineTestSupport.KD, 1), none.unplaced());
        assertEquals(OutputBoxGate.BOX_FULL, none.blockerCode());
        OutputBoxGate.Admission unknown = OutputBoxGate.unknown().admit(Map.of(LineTestSupport.KI, 1));
        assertFalse(unknown.acceptedAll());
        assertTrue(unknown.accepted().isEmpty());
        assertEquals(OutputBoxGate.UNSTABLE, unknown.blockerCode());
        assertTrue(unknown.retryable());
        assertThrows(IllegalArgumentException.class, () -> gate.admit(Map.of(LineTestSupport.KI, -1)));
        assertThrows(IllegalArgumentException.class, () -> new OutputBoxGate(true, -1L, Map.of(), Map.of()));
    }

    @Test
    void lineCollectPlanSeparatesCreditedAndUncreditedExtrasAndRejectsUnsafeShapes() {
        LineBinding line = LineTestSupport.line("line-proxy", LineMode.PROXY, true, 2, "recipe:line");
        ExternalIoBinding binding = LineTestSupport.binding("bind-out", "line-proxy", IoRole.OUTPUT, Map.of(), 20L);
        OutputPolicy policy = ReleaseGate.defaultPolicy();
        List<OutputSpec> outputs = List.of(LineTestSupport.PRIMARY, LineTestSupport.EXTRA, LineTestSupport.CHANCED);
        Map<String, Integer> expectedCredited = Map.of(LineTestSupport.KI, 2, LineTestSupport.KS, 1);
        LineCollectPlan credited = LineCollectPlan.bind(line, binding, outputs, expectedCredited, Map.of(), Map.of(),
                policy, true);
        assertTrue(credited.collectable());
        assertEquals(3, credited.gateOutputs().size());
        assertEquals(expectedCredited, credited.gateExpectedOutputs());
        assertEquals(2, credited.expectedFor(LineTestSupport.KI));
        LineCollectPlan uncredited = LineCollectPlan.bind(line, binding, outputs, Map.of(LineTestSupport.KI, 2),
                Map.of(), Map.of(), policy, false);
        assertEquals(2, uncredited.gateOutputs().size(),
                "uncredited guaranteed extra is not part of the completion gate");
        assertFalse(uncredited.gateOutputs().contains(LineTestSupport.EXTRA));
        assertEquals(Map.of(LineTestSupport.KI, 2), uncredited.gateExpectedOutputs());
        assertThrows(IllegalArgumentException.class, () -> LineCollectPlan.bind(line, binding, outputs,
                Map.of(LineTestSupport.KI, 2), Map.of(), Map.of(), policy, true),
                "credited guaranteed extra needs expected count");
        assertThrows(IllegalArgumentException.class, () -> LineCollectPlan.bind(line,
                LineTestSupport.binding("bind-disabled", "other-line", IoRole.OUTPUT, Map.of(), 20L),
                outputs, expectedCredited, Map.of(), Map.of(), policy, true),
                "binding lineId must match line");
        assertThrows(IllegalArgumentException.class, () -> LineCollectPlan.bind(line,
                LineTestSupport.binding("bind-out", "line-proxy", IoRole.INPUT, Map.of(), 20L),
                outputs, expectedCredited, Map.of(), Map.of(), policy, true));
    }
}

final class LineTestSupport {
    static final ItemKey IRON = ItemKey.of("minecraft:iron_ingot", 0, "");
    static final ItemKey SLAG = ItemKey.of("mod:slag", 0, "");
    static final ItemKey DUST = ItemKey.of("mod:dust", 0, "");
    static final OutputSpec PRIMARY = new OutputSpec(IRON, null, 1, 10000, OutputRole.PRIMARY);
    static final OutputSpec EXTRA = new OutputSpec(SLAG, null, 1, 10000, OutputRole.EXTRA);
    static final OutputSpec CHANCED = new OutputSpec(DUST, null, 1, 3000, OutputRole.EXTRA);
    static final String KI = OutputClassifier.key(PRIMARY);
    static final String KS = OutputClassifier.key(EXTRA);
    static final String KD = OutputClassifier.key(CHANCED);
    static final GridPos MACHINE = new GridPos(0, 64, 0);
    static final GridPos IN_PORT = new GridPos(1, 64, 0);
    static final GridPos OUT_PORT = new GridPos(2, 64, 0);

    private LineTestSupport() {
    }

    static LineBinding line(String lineId, LineMode mode, boolean enabled, int version, String recipeRef) {
        return new LineBinding(lineId, "name-" + lineId, mode, enabled, 0, MACHINE, IN_PORT, OUT_PORT, recipeRef,
                mode == LineMode.PASSIVE ? List.of(KI) : List.of(), version);
    }

    static ExternalIoBinding binding(String bindingId, String lineId, IoRole role, Map<String, Integer> baseline,
            long observedAt) {
        return new ExternalIoBinding(bindingId, lineId, role, OUT_PORT, new LinkedHashMap<>(baseline), observedAt);
    }
}
