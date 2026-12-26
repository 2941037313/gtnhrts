package com.gtnhrts.rts.test.autocore.production.collect;

import static org.junit.jupiter.api.Assertions.*;

import com.gtnhrts.rts.api.plan.CollectionResult;
import com.gtnhrts.rts.api.plan.MachinePhase;
import com.gtnhrts.rts.api.plan.MachineRun;
import com.gtnhrts.rts.api.plan.OutputDisposition;
import com.gtnhrts.rts.api.plan.OutputOwner;
import com.gtnhrts.rts.api.plan.OutputPolicy;
import com.gtnhrts.rts.api.plan.TailingsDisposition;
import com.gtnhrts.rts.api.recipe.OutputRole;
import com.gtnhrts.rts.api.recipe.OutputSpec;
import com.gtnhrts.rts.api.resource.FluidKey;
import com.gtnhrts.rts.api.resource.ItemKey;
import com.gtnhrts.rts.autocore.production.collect.CollectionPlan;
import com.gtnhrts.rts.autocore.production.collect.OutputClassifier;
import com.gtnhrts.rts.autocore.production.collect.OutputDelta;
import com.gtnhrts.rts.autocore.production.collect.ReleaseGate;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

/** P067 pure OutputSpec classification, explicit projection, default policy and baseline delta. */
final class OutputPolicyTest {
    @Test
    void explicitStandardPolicyMatchesFrozenC05Defaults() {
        OutputPolicy defaults = ReleaseGate.defaultPolicy();
        assertEquals(new OutputPolicy(OutputDisposition.COLLECT_AND_COUNT, OutputDisposition.COLLECT_AND_COUNT,
                OutputDisposition.COLLECT_OBSERVED, TailingsDisposition.RETURN_TO_SOURCE, true, 8, 10), defaults);
        assertEquals(OutputDisposition.COLLECT_AND_COUNT, defaults.main());
        assertEquals(OutputDisposition.COLLECT_AND_COUNT, defaults.guaranteedExtras());
        assertEquals(OutputDisposition.COLLECT_OBSERVED, defaults.chancedExtras());
        assertEquals(TailingsDisposition.RETURN_TO_SOURCE, defaults.tailings());
        assertTrue(defaults.releaseRequiresEmptyPorts());
        assertEquals(8, defaults.maxLocalTopUps());
        assertEquals(10, defaults.maxOrderReplans());
        assertThrows(IllegalArgumentException.class, () -> new OutputPolicy(defaults.main(), defaults.guaranteedExtras(),
                defaults.chancedExtras(), defaults.tailings(), true, -1, 10));
    }

    @Test
    void classifierSeparatesPrimaryGuaranteedChanceAndChancedExtrasByRoleAndBasisPoints() {
        OutputSpec primary = CollectTestSupport.itemSpec(CollectTestSupport.IRON, 1, 10000, OutputRole.PRIMARY);
        OutputSpec chancedPrimary = CollectTestSupport.itemSpec(CollectTestSupport.DUST, 1, 8000, OutputRole.PRIMARY);
        OutputSpec guaranteedExtra = CollectTestSupport.itemSpec(CollectTestSupport.SLAG, 1, 10000, OutputRole.EXTRA);
        OutputSpec chancedExtra = CollectTestSupport.itemSpec(CollectTestSupport.DUST, 1, 2500, OutputRole.EXTRA);
        OutputSpec fluidExtra = CollectTestSupport.fluidSpec(CollectTestSupport.WATER, 1000, 0, OutputRole.EXTRA);
        OutputClassifier.Classification classification = OutputClassifier.classify(List.of(primary, guaranteedExtra,
                chancedExtra, fluidExtra));
        assertEquals(List.of(primary), classification.primaryGuaranteed());
        assertEquals(List.of(guaranteedExtra), classification.guaranteedExtras());
        assertEquals(List.of(chancedExtra, fluidExtra), classification.chancedExtras());
        assertTrue(classification.primaryChanced().isEmpty());
        assertEquals(OutputClassifier.Category.PRIMARY_GUARANTEED, OutputClassifier.category(primary));
        assertEquals(OutputClassifier.Category.PRIMARY_CHANCED, OutputClassifier.category(chancedPrimary));
        assertEquals(OutputClassifier.Category.EXTRA_GUARANTEED, OutputClassifier.category(guaranteedExtra));
        assertEquals(OutputClassifier.Category.EXTRA_CHANCED, OutputClassifier.category(chancedExtra));
        assertTrue(OutputClassifier.requiresCountedTarget(primary));
        assertTrue(OutputClassifier.requiresCountedTarget(chancedPrimary));
        assertTrue(OutputClassifier.requiresCountedTarget(guaranteedExtra));
        assertFalse(OutputClassifier.requiresCountedTarget(chancedExtra));
        assertFalse(chancedPrimary.guaranteed(), "chanceBp 8000 is not guaranteed");
        assertEquals(0, fluidExtra.chanceBp());
        assertEquals(CollectTestSupport.WATER.canonical(), OutputClassifier.key(fluidExtra));
        assertThrows(IllegalArgumentException.class, () -> OutputClassifier.classify(List.of(primary, chancedPrimary)),
                "two PRIMARY outputs are ambiguous");
        assertThrows(IllegalArgumentException.class, () -> OutputClassifier.classify(List.of(primary, primary)),
                "duplicate canonical key is ambiguous");
        assertThrows(NullPointerException.class, () -> OutputClassifier.classify(null));
    }

    @Test
    void policyDispositionFollowsRoleAndGuaranteeRatherThanChanceExtraCounting() {
        OutputPolicy custom = new OutputPolicy(OutputDisposition.LEAVE_EXPLICIT, OutputDisposition.COLLECT_OBSERVED,
                OutputDisposition.LEAVE_EXPLICIT, TailingsDisposition.STORE_TO_OUTPUT, false, 0, 0);
        OutputSpec primary = CollectTestSupport.itemSpec(CollectTestSupport.IRON, 1, 10000, OutputRole.PRIMARY);
        OutputSpec guaranteedExtra = CollectTestSupport.itemSpec(CollectTestSupport.SLAG, 1, 10000, OutputRole.EXTRA);
        OutputSpec chancedExtra = CollectTestSupport.itemSpec(CollectTestSupport.DUST, 1, 2500, OutputRole.EXTRA);
        assertEquals(OutputDisposition.LEAVE_EXPLICIT, OutputClassifier.disposition(custom, primary));
        assertEquals(OutputDisposition.COLLECT_OBSERVED, OutputClassifier.disposition(custom, guaranteedExtra));
        assertEquals(OutputDisposition.LEAVE_EXPLICIT, OutputClassifier.disposition(custom, chancedExtra));
        assertTrue(OutputClassifier.isGuaranteedExtra(guaranteedExtra));
        assertTrue(OutputClassifier.isChancedExtra(chancedExtra));
        assertFalse(OutputClassifier.isGuaranteedExtra(primary));
    }

    @Test
    void collectionPlanNeedsExplicitProjectionForEveryCountedOutputAndRejectsUnknownOrWrongMaps() {
        OutputSpec primary = CollectTestSupport.itemSpec(CollectTestSupport.IRON, 1, 10000, OutputRole.PRIMARY);
        OutputSpec extra = CollectTestSupport.itemSpec(CollectTestSupport.SLAG, 1, 10000, OutputRole.EXTRA);
        OutputSpec chanced = CollectTestSupport.itemSpec(CollectTestSupport.DUST, 1, 2500, OutputRole.EXTRA);
        String iron = OutputClassifier.key(primary);
        String slag = OutputClassifier.key(extra);
        String dust = OutputClassifier.key(chanced);
        MachineRun run = CollectTestSupport.run(MachinePhase.DONE, Map.of(iron, 2, slag, 1), Map.of(iron, 1),
                Map.of(dust, 3));
        CollectionPlan plan = CollectionPlan.from(run, List.of(primary, extra, chanced));
        assertEquals(2, plan.expectedFor(iron));
        assertEquals(1, plan.receivedFor(iron));
        assertEquals(2, plan.classification().guaranteedExtras().size() + plan.classification().primaryGuaranteed().size());
        assertThrows(IllegalArgumentException.class, () -> CollectionPlan.from(run, List.of(primary, chanced)),
                "guaranteed extra is missing from explicit projection");
        assertThrows(IllegalArgumentException.class, () -> new CollectionPlan("r", "ref", 1, List.of(primary),
                Map.of(iron, 1, "unknown", 1), Map.of(), Map.of()));
        assertThrows(IllegalArgumentException.class, () -> new CollectionPlan("r", "ref", 1, List.of(primary),
                Map.of(iron, 1), Map.of(iron, 1), Map.of(iron, 1)), "receivedExtras cannot hold primary");
        assertThrows(IllegalArgumentException.class, () -> new CollectionPlan("r", "ref", 1, List.of(primary),
                Map.of(iron, 1), Map.of(slag, 1), Map.of()));
        assertThrows(IllegalArgumentException.class, () -> new CollectionPlan("r", "ref", 1, List.of(chanced),
                Map.of(), Map.of(), Map.of(iron, 1)));
        assertThrows(IllegalArgumentException.class, () -> new CollectionPlan("r", "ref", 1, List.of(primary),
                Map.of(iron, -1), Map.of(), Map.of()));
        assertThrows(IllegalArgumentException.class, () -> new CollectionPlan(" ", "ref", 1, List.of(primary),
                Map.of(iron, 1), Map.of(), Map.of()));
    }

    @Test
    void outputDeltaCountsOnlyThisOrdersIncrementAndPreservesOldGoodsAndExcess() {
        OutputSpec primary = CollectTestSupport.itemSpec(CollectTestSupport.IRON, 1, 10000, OutputRole.PRIMARY);
        OutputSpec guaranteed = CollectTestSupport.itemSpec(CollectTestSupport.SLAG, 1, 10000, OutputRole.EXTRA);
        OutputSpec chanced = CollectTestSupport.itemSpec(CollectTestSupport.DUST, 1, 2500, OutputRole.EXTRA);
        String iron = OutputClassifier.key(primary);
        String slag = OutputClassifier.key(guaranteed);
        String dust = OutputClassifier.key(chanced);
        MachineRun run = CollectTestSupport.run(MachinePhase.DONE, Map.of(iron, 3, slag, 2), Map.of(), Map.of());
        CollectionPlan plan = CollectionPlan.from(run, List.of(primary, guaranteed, chanced));
        Map<String, Integer> observed = Map.of(iron, 5, slag, 1, dust, 2, "unlisted", 99);
        Map<String, Integer> baseline = Map.of(iron, 4, slag, 1, dust, 1);
        OutputDelta delta = OutputDelta.compute(plan, ReleaseGate.defaultPolicy(), observed, baseline);
        assertEquals("", delta.blockerCode());
        assertEquals(1, delta.requested(iron), "only observed-baseline delta is this run's increment");
        assertEquals(0, delta.requested(slag));
        assertEquals(1, delta.requested(dust));
        assertFalse(delta.deltaByKey().containsKey("unlisted"));
        assertEquals(4, delta.baselinePreserved().get(iron));
        assertEquals(1, delta.baselinePreserved().get(dust));
        assertEquals(Map.of(iron, 4, slag, 1, dust, 1), delta.baselinePreserved());

        MachineRun partiallyReceived = CollectTestSupport.run(MachinePhase.DONE, Map.of(iron, 3, slag, 2),
                Map.of(iron, 2), Map.of());
        CollectionPlan receivedPlan = CollectionPlan.from(partiallyReceived, List.of(primary, guaranteed, chanced));
        OutputDelta capped = OutputDelta.compute(receivedPlan, ReleaseGate.defaultPolicy(),
                Map.of(iron, 8, slag, 2, dust, 4), Map.of(iron, 4, slag, 1, dust, 1));
        assertEquals(1, capped.requested(iron), "receivedOutputs already counted 2 of expected 3");
        assertEquals(3, capped.excessNotCollected().get(iron), "excess above remaining expected is not collected");
        assertEquals(1, capped.requested(slag));
        assertEquals(3, capped.requested(dust));
    }

    @Test
    void outputDeltaFailsClosedOnStaleBaselineAndHonorsLeaveExplicit() {
        OutputSpec primary = CollectTestSupport.itemSpec(CollectTestSupport.IRON, 1, 10000, OutputRole.PRIMARY);
        OutputSpec chanced = CollectTestSupport.itemSpec(CollectTestSupport.DUST, 1, 2500, OutputRole.EXTRA);
        String iron = OutputClassifier.key(primary);
        String dust = OutputClassifier.key(chanced);
        MachineRun run = CollectTestSupport.run(MachinePhase.DONE, Map.of(iron, 3), Map.of(), Map.of());
        CollectionPlan plan = CollectionPlan.from(run, List.of(primary, chanced));
        OutputDelta stale = OutputDelta.compute(plan, ReleaseGate.defaultPolicy(), Map.of(iron, 3, dust, 2),
                Map.of(iron, 4, dust, 1));
        assertEquals(OutputDelta.STALE, stale.blockerCode());
        assertTrue(stale.collectable().isEmpty(), "negative delta blocks every collection in this round");
        assertTrue(stale.excessNotCollected().isEmpty());
        assertTrue(stale.explicitLeaveKeys().isEmpty());
        assertEquals(-1, stale.deltaByKey().get(iron));
        assertEquals(4, stale.baselinePreserved().get(iron));

        OutputPolicy leave = new OutputPolicy(OutputDisposition.LEAVE_EXPLICIT, OutputDisposition.COLLECT_AND_COUNT,
                OutputDisposition.LEAVE_EXPLICIT, TailingsDisposition.RETURN_TO_SOURCE, true, 8, 10);
        OutputDelta leaving = OutputDelta.compute(plan, leave, Map.of(iron, 6, dust, 2),
                Map.of(iron, 4, dust, 1));
        assertEquals("", leaving.blockerCode());
        assertTrue(leaving.collectable().isEmpty());
        assertEquals(List.of(iron, dust), leaving.explicitLeaveKeys());
        assertEquals(2, leaving.excessNotCollected().get(iron));
        assertEquals(1, leaving.excessNotCollected().get(dust));
        assertThrows(IllegalArgumentException.class, () -> OutputDelta.compute(plan, leave, Map.of(iron, -1),
                Map.of()));
    }
}

/** Package-private pure test fixtures; kept inside the allowed test files (no extra write-set path). */
final class CollectTestSupport {
    static final ItemKey IRON = ItemKey.of("minecraft:iron_ingot", 0, "");
    static final ItemKey SLAG = ItemKey.of("mod:slag", 0, "");
    static final ItemKey DUST = ItemKey.of("mod:dust", 0, "");
    static final FluidKey WATER = FluidKey.of("minecraft:water", "");

    private CollectTestSupport() {
    }

    static OutputSpec itemSpec(ItemKey item, int count, int chanceBp, OutputRole role) {
        return new OutputSpec(item, null, count, chanceBp, role);
    }

    static OutputSpec fluidSpec(FluidKey fluid, int count, int chanceBp, OutputRole role) {
        return new OutputSpec(null, fluid, count, chanceBp, role);
    }

    static MachineRun run(MachinePhase phase, Map<String, Integer> expected, Map<String, Integer> received,
            Map<String, Integer> extras) {
        return new MachineRun("run-1", "station-1", "recipe:collect", 1, phase, List.of(),
                new OutputOwner("order-1", 0, "claim-output"), new LinkedHashMap<>(expected),
                new LinkedHashMap<>(received), new LinkedHashMap<>(extras), 0L);
    }
}
