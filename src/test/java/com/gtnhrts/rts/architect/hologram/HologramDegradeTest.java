package com.gtnhrts.rts.architect.hologram;

import static org.junit.jupiter.api.Assertions.*;

import com.gtnhrts.rts.api.blueprint.*;
import com.gtnhrts.rts.api.build.*;
import com.gtnhrts.rts.api.resource.ItemKey;
import java.util.*;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;

final class HologramDegradeTest {
    private static final HologramAdapter ADAPTER = new HologramAdapter();

    @Test
    void dimensionChunkProtectionBoundsAndRangeFailuresBlockNativeGuidanceWithExistingCodes() {
        HologramProjectorTest.Fixture f = new HologramProjectorTest.Fixture();
        BuildPlan plan = f.typicalPlan();
        Map<GridPos, BlockIdentity> before = new LinkedHashMap<>(f.blocks);
        // Cross-dimension (site dimension differs from plan/projector dimension)
        BuildSite crossSite = new BuildSite("cross", 1, new GridPos(0, 0, 0), new GridPos(0, 0, 0),
                new GridPos(1, 0, 0), 7L, 42L, true);
        HologramResult cross = ADAPTER.prepare(plan, crossSite, f.world, f.allow, f.probe, f.libProbe, HologramMode.PROJECT);
        assertEquals("RTS-BLD-015", cross.primaryCode());
        assertEquals(HologramOutcome.DEGRADED_RTS, cross.outcome());
        assertTrue(cross.guide().isEmpty());
        assertTrue(cross.capability().readOnly());
        assertFalse(cross.capability().canExecute());
        assertTrue(cross.capability().deniedReasons().contains("RTS-BLD-015"));
        assertEquals(HologramOutcome.MANUAL_GUIDE, ADAPTER.prepare(plan, crossSite, f.world, f.allow, f.probe,
                f.libProbe, HologramMode.PROJECT, HologramDegradePolicy.manualOnly()).outcome());
        // Unloaded chunk
        f.unloaded.add(new GridPos(1, 0, 0));
        HologramResult unloaded = ADAPTER.prepare(plan, f.typicalSite(), f.world, f.allow, f.probe, f.libProbe, HologramMode.PROJECT);
        assertEquals("RTS-BLD-016", unloaded.primaryCode());
        assertEquals(HologramOutcome.DEGRADED_RTS, unloaded.outcome());
        assertTrue(unloaded.scope().orElseThrow().failures().stream().anyMatch(c -> c.code().equals("RTS-BLD-016")
                && c.target().equals(Optional.of(new GridPos(1, 0, 0)))));
        assertTrue(unloaded.guide().isEmpty());
        f.unloaded.clear();
        // Protection DENY / UNKNOWN / policy exception / null policy
        ProtectionPolicy deny = (p, a, r) -> new ProtectionVerdict(ProtectionDecision.DENY, ProtectionSource.CLAIM, "claimed");
        ProtectionPolicy unknown = (p, a, r) -> new ProtectionVerdict(ProtectionDecision.UNKNOWN, ProtectionSource.SERVER_EVENT, "unclear");
        ProtectionPolicy throwsPolicy = (p, a, r) -> { throw new IllegalStateException("protection read failed"); };
        assertEquals("RTS-BLD-017", ADAPTER.prepare(plan, f.typicalSite(), f.world, deny, f.probe, f.libProbe, HologramMode.PROJECT).primaryCode());
        assertEquals("RTS-BLD-018", ADAPTER.prepare(plan, f.typicalSite(), f.world, unknown, f.probe, f.libProbe, HologramMode.PROJECT).primaryCode());
        assertEquals("RTS-BLD-018", ADAPTER.prepare(plan, f.typicalSite(), f.world, throwsPolicy, f.probe, f.libProbe, HologramMode.PROJECT).primaryCode());
        assertEquals("RTS-BLD-018", ADAPTER.prepare(plan, f.typicalSite(), f.world, null, f.probe, f.libProbe, HologramMode.PROJECT).primaryCode());
        // Site bounds mismatch -> 013, no target silently dropped
        BuildSite smallSite = f.site(0, new GridPos(0, 0, 0), new GridPos(0, 0, 0), 7L);
        HologramResult outsideSite = ADAPTER.prepare(plan, smallSite, f.world, f.allow, f.probe, f.libProbe, HologramMode.PROJECT);
        assertEquals("RTS-BLD-013", outsideSite.primaryCode());
        assertEquals(1, outsideSite.scope().orElseThrow().checks().stream().filter(c -> c.code().equals("RTS-BLD-013")).count());
        assertTrue(outsideSite.scope().orElseThrow().failures().stream().anyMatch(c -> c.code().equals("RTS-BLD-013")
                && c.target().equals(Optional.of(new GridPos(1, 0, 0)))));
        // Out of range -> 021; exactly at range boundary is allowed.
        ProjectorState shortRange = new ProjectorState(f.descriptor, 0, new GridPos(0, 0, 0), 2, 2, 1000L, true, false, true, 42L);
        BuildPlan far = f.plan(7L, 0, new GridPos(0, 0, 0), new GridPos(3, 0, 0),
                List.of(HologramProjectorTest.Fixture.cell(new GridPos(3, 0, 0), "minecraft:stone", 0)), 1);
        f.blocks.put(new GridPos(3, 0, 0), new BlockIdentity("minecraft:stone", 0, null));
        HologramResult outOfRange = ADAPTER.prepare(far, f.site(0, new GridPos(0, 0, 0), new GridPos(3, 0, 0), 7L),
                f.world, f.allow, () -> Optional.of(shortRange), f.libProbe, HologramMode.PROJECT);
        assertEquals("RTS-BLD-021", outOfRange.primaryCode());
        assertTrue(outOfRange.capability().deniedReasons().contains("RTS-BLD-021"));
        BuildPlan boundary = f.plan(7L, 0, new GridPos(0, 0, 0), new GridPos(2, 0, 0),
                List.of(HologramProjectorTest.Fixture.cell(new GridPos(2, 0, 0), "minecraft:stone", 0)), 1);
        f.blocks.put(new GridPos(2, 0, 0), new BlockIdentity("minecraft:stone", 0, null));
        HologramResult inRange = ADAPTER.prepare(boundary, f.site(0, new GridPos(0, 0, 0), new GridPos(2, 0, 0), 7L),
                f.world, f.allow, () -> Optional.of(shortRange), f.libProbe, HologramMode.PROJECT);
        assertEquals(HologramOutcome.GUIDED, inRange.outcome());
        assertTrue(inRange.capability().readOnly());
        assertFalse(inRange.capability().canExecute());
        assertTrue(inRange.capability().deniedReasons().isEmpty());
        assertEquals(before.get(new GridPos(0, 0, 0)), f.blocks.get(new GridPos(0, 0, 0)));
        assertEquals(before.get(new GridPos(1, 0, 0)), f.blocks.get(new GridPos(1, 0, 0)));
    }

    @Test
    void degradationPolicyChoosesRtsThenManualThenBlockedAndStructureLibFormedCannotBypassProbe() {
        assertEquals(HologramOutcome.DEGRADED_RTS, HologramDegradePolicy.standard().chooseFallback());
        assertEquals(HologramOutcome.DEGRADED_RTS, HologramDegradePolicy.rtsOnly().chooseFallback());
        assertEquals(HologramOutcome.MANUAL_GUIDE, HologramDegradePolicy.manualOnly().chooseFallback());
        assertEquals(HologramOutcome.BLOCKED, new HologramDegradePolicy(false, false).chooseFallback());
        HologramProjectorTest.Fixture f = new HologramProjectorTest.Fixture();
        BuildPlan plan = f.typicalPlan();
        StructureLibReadback formed = new StructureLibReadback(true, "1.1.0", true, FormationState.FORMED,
                new GridPos(0, 0, 0), List.of(), "formed evidence", 42L);
        StructureLibProbe lib = () -> Optional.of(formed);
        HologramResult unavailable = ADAPTER.prepare(plan, f.typicalSite(), f.world, f.allow, () -> Optional.empty(), lib,
                HologramMode.PROJECT, HologramDegradePolicy.rtsOnly());
        assertEquals(HologramOutcome.DEGRADED_RTS, unavailable.outcome());
        assertEquals("RTS-BLD-021", unavailable.primaryCode());
        HologramResult manual = ADAPTER.prepare(plan, f.typicalSite(), f.world, f.allow, () -> Optional.empty(), lib,
                HologramMode.PROJECT, HologramDegradePolicy.manualOnly());
        assertEquals(HologramOutcome.MANUAL_GUIDE, manual.outcome());
        assertTrue(manual.guide().isEmpty());
        HologramResult blocked = ADAPTER.prepare(plan, f.typicalSite(), f.world, f.allow, () -> Optional.empty(), lib,
                HologramMode.PROJECT, new HologramDegradePolicy(false, false));
        assertEquals(HologramOutcome.BLOCKED, blocked.outcome());
        assertTrue(blocked.capability().deniedReasons().contains("RTS-BLD-021:projector_unavailable"));
        // Even a StructureLib FORMED self-report cannot confirm without world readback and projector capability.
        HologramResult rb = ADAPTER.readback(plan, f.typicalSite(), f.world, f.allow, () -> Optional.empty(), lib,
                (spec, site, copy, view) -> new FormationResult(FormationState.FORMED, new GridPos(0, 0, 0), List.of(), "formed"),
                new StructureSpec("s", "s", new GridPos(2, 1, 1), Map.of(), Optional.empty(), new Pivot(new GridPos(0, 0, 0)), false, Set.of()),
                0, HologramMode.PROJECT, HologramDegradePolicy.manualOnly());
        assertEquals(HologramOutcome.MANUAL_GUIDE, rb.outcome());
        assertFalse(rb.confirmed());
        assertEquals("RTS-BLD-021", rb.primaryCode());
    }

    @Test
    void malformedPlansBlockWithBld014NoMappingNoGuideAndNoWorldWrites() {
        HologramProjectorTest.Fixture f = new HologramProjectorTest.Fixture();
        BuildPlan base = f.typicalPlan();
        Map<GridPos, BlockIdentity> before = new LinkedHashMap<>(f.blocks);
        BuildPlan blankHash = new BuildPlan(base.planId(), base.sourceHash(), 0, base.anchorCell(), base.pivot(),
                base.transform(), base.array(), base.steps(), base.materialCost(), base.issues(), "", base.worldRevision());
        ItemKey item = ItemKey.of("minecraft:cobblestone", 0, "");
        BuildPlan negativeCost = new BuildPlan(base.planId(), base.sourceHash(), 0, base.anchorCell(), base.pivot(),
                base.transform(), base.array(), base.steps(), Map.of(item, -1), base.issues(), base.planHash(), base.worldRevision());
        BuildStep dup1 = new BuildStep(0, BuildStepKind.PLACE, List.of(), Set.of(), false, Map.of());
        BuildPlan duplicateStep = new BuildPlan(base.planId(), base.sourceHash(), 0, base.anchorCell(), base.pivot(),
                base.transform(), base.array(), List.of(dup1, dup1), Map.of(), base.issues(), base.planHash(), base.worldRevision());
        for (BuildPlan invalid : Arrays.asList(null, blankHash, negativeCost, duplicateStep)) {
            HologramResult result = ADAPTER.prepare(invalid, f.typicalSite(), f.world, f.allow, f.probe, f.libProbe,
                    HologramMode.PROJECT, HologramDegradePolicy.rtsOnly());
            assertEquals(HologramOutcome.BLOCKED, result.outcome());
            assertEquals("RTS-BLD-014", result.primaryCode());
            assertTrue(result.mapping().isEmpty());
            assertTrue(result.guide().isEmpty());
            assertTrue(result.readback().isEmpty());
            assertTrue(result.capability().readOnly());
            assertFalse(result.capability().canExecute());
            assertFalse(result.capability().deniedReasons().isEmpty());
            assertThrows(RuntimeException.class, () -> HologramPlanMapping.from(invalid));
        }
        HologramResult badCopy = ADAPTER.readback(base, f.typicalSite(), f.world, f.allow, f.probe, f.libProbe,
                null, null, -1, HologramMode.PROJECT);
        assertEquals(HologramOutcome.BLOCKED, badCopy.outcome());
        assertEquals("RTS-BLD-014", badCopy.primaryCode());
        assertEquals(before, f.blocks);
    }

    @Test
    void playerChangesCancelAndRepeatedReadbackNeverClaimRollbackOrCacheSuccess() {
        HologramProjectorTest.Fixture f = new HologramProjectorTest.Fixture();
        BuildPlan plan = f.typicalPlan();
        AtomicInteger probes = new AtomicInteger();
        HologramProbe counting = () -> { probes.incrementAndGet(); return Optional.of(f.projector.withObservedTick(50L)); };
        HologramResult prepared = ADAPTER.prepare(plan, f.typicalSite(), f.world, f.allow, counting, f.libProbe, HologramMode.PROJECT);
        assertEquals(HologramOutcome.GUIDED, prepared.outcome());
        assertEquals(1, probes.get());
        assertEquals(50L, prepared.observedAtTick());
        HologramGuide cancelled = ADAPTER.cancel(prepared.guide().orElseThrow());
        assertTrue(cancelled.cancelled());
        // Player edits a source/target block and changes projector state; no cached success or rollback claim.
        f.blocks.put(new GridPos(1, 0, 0), new BlockIdentity("minecraft:dirt", 0, null));
        HologramResult afterChange = ADAPTER.readback(plan, f.typicalSite(), f.world, f.allow, counting, f.libProbe,
                null, null, 0, HologramMode.PROJECT);
        assertEquals(2, probes.get());
        assertEquals(HologramOutcome.GUIDED, afterChange.outcome());
        assertFalse(afterChange.confirmed());
        assertEquals(50L, afterChange.observedAtTick());
        HologramReadback rb = afterChange.readback().orElseThrow();
        assertEquals(1, rb.matched());
        assertEquals(1, rb.mismatched());
        assertEquals(new BlockIdentity("minecraft:dirt", 0, null), f.blocks.get(new GridPos(1, 0, 0)));
        assertTrue(cancelled.cancelled());
        assertFalse(cancelled.writesWorld());
        assertFalse(cancelled.injectsInput());
        assertTrue(cancelled.steps().isEmpty());
        // Restore world and confirm; a later tick still re-probes and never reuses a cached old result.
        f.blocks.put(new GridPos(1, 0, 0), new BlockIdentity("minecraft:glass", 0, null));
        HologramResult confirmed = ADAPTER.readback(plan, f.typicalSite(), f.world, f.allow, counting, f.libProbe,
                null, null, 0, HologramMode.PROJECT);
        assertEquals(HologramOutcome.READBACK_CONFIRMED, confirmed.outcome());
        assertEquals(3, probes.get());
        HologramProbe changedTick = () -> { probes.incrementAndGet(); return Optional.of(f.projector.withObservedTick(60L)); };
        HologramResult reprobe = ADAPTER.prepare(plan, f.typicalSite(), f.world, f.allow, changedTick, f.libProbe, HologramMode.PROJECT);
        assertEquals(4, probes.get());
        assertEquals(60L, reprobe.observedAtTick());
        assertEquals(HologramOutcome.GUIDED, reprobe.outcome());
        assertFalse(reprobe.confirmed());
    }
}
