package com.gtnhrts.rts.architect.hologram;

import static org.junit.jupiter.api.Assertions.*;

import com.gtnhrts.rts.api.blueprint.*;
import com.gtnhrts.rts.api.build.*;
import java.util.*;
import org.junit.jupiter.api.Test;

final class HologramReadbackTest {
    private static final HologramAdapter ADAPTER = new HologramAdapter();

    private static StructureSpec structure() {
        Map<GridPos, StructurePart> parts = new LinkedHashMap<>();
        parts.put(new GridPos(0, 0, 0), new StructurePart(StructureRole.CONTROLLER, true, Set.of("minecraft:stone")));
        parts.put(new GridPos(1, 0, 0), new StructurePart(StructureRole.CASING, true, Set.of("minecraft:glass")));
        return new StructureSpec("struct-1", "Fixture Structure", new GridPos(2, 1, 1), parts,
                Optional.of(new GridPos(0, 0, 0)), new Pivot(new GridPos(0, 0, 0)), false, Set.of());
    }

    @Test
    void matchedSingleBlockReadbackIsConfirmedOnlyFromWorldReadback() {
        HologramProjectorTest.Fixture f = new HologramProjectorTest.Fixture();
        BuildPlan plan = f.typicalPlan();
        HologramResult result = ADAPTER.readback(plan, f.typicalSite(), f.world, f.allow, f.probe, f.libProbe,
                null, null, 0, HologramMode.PROJECT);
        assertEquals(HologramOutcome.READBACK_CONFIRMED, result.outcome());
        assertTrue(result.confirmed());
        assertEquals("", result.primaryCode());
        assertTrue(result.capability().readOnly());
        assertFalse(result.capability().canExecute());
        assertTrue(result.capability().deniedReasons().isEmpty());
        HologramReadback rb = result.readback().orElseThrow();
        assertEquals(2, rb.matched());
        assertEquals(0, rb.mismatched());
        assertEquals(0, rb.missing());
        assertEquals(0, rb.unknown());
        assertEquals(0, rb.outOfRange());
        assertFalse(rb.stale());
        assertTrue(rb.planRevisionCurrent());
        assertTrue(rb.formationState().isEmpty());
        assertTrue(rb.formationConfirmed());
        assertTrue(rb.allMatched());
        assertEquals(7L, rb.worldRevision());
        assertEquals(42L, rb.observedAtTick());
        assertTrue(result.guide().isEmpty());
    }

    @Test
    void multiblockConfirmationRequiresInjectedVerifierToReturnFormed() {
        HologramProjectorTest.Fixture f = new HologramProjectorTest.Fixture();
        BuildPlan plan = f.typicalPlan();
        BuildSite site = f.typicalSite();
        StructureSpec spec = structure();
        FormationResult formed = new FormationResult(FormationState.FORMED, new GridPos(0, 0, 0), List.of(), "readback-evidence");
        HologramResult confirmed = ADAPTER.readback(plan, site, f.world, f.allow, f.probe, f.libProbe,
                (s, siteArg, copy, view) -> formed, spec, 0, HologramMode.PROJECT);
        assertEquals(HologramOutcome.READBACK_CONFIRMED, confirmed.outcome());
        assertEquals(Optional.of(FormationState.FORMED), confirmed.readback().orElseThrow().formationState());
        assertTrue(confirmed.readback().orElseThrow().formationConfirmed());
        FormationResult incomplete = new FormationResult(FormationState.INCOMPLETE, new GridPos(0, 0, 0),
                List.of(new FormationIssue("RTS-BLD-012", new GridPos(1, 0, 0), "missing glass")), "not formed");
        HologramResult notFormed = ADAPTER.readback(plan, site, f.world, f.allow, f.probe, f.libProbe,
                (s, siteArg, copy, view) -> incomplete, spec, 0, HologramMode.PROJECT);
        assertEquals(HologramOutcome.GUIDED, notFormed.outcome());
        assertFalse(notFormed.confirmed());
        assertEquals("RTS-BLD-012", notFormed.primaryCode());
        assertFalse(notFormed.readback().orElseThrow().formationConfirmed());
        assertEquals(Optional.of(FormationState.INCOMPLETE), notFormed.readback().orElseThrow().formationState());
        FormationResult unknown = new FormationResult(FormationState.UNKNOWN, new GridPos(0, 0, 0), List.of(), "unreadable");
        HologramResult unknownResult = ADAPTER.readback(plan, site, f.world, f.allow, f.probe, f.libProbe,
                (s, siteArg, copy, view) -> unknown, spec, 0, HologramMode.PROJECT);
        assertEquals(HologramOutcome.GUIDED, unknownResult.outcome());
        assertEquals("RTS-BLD-014", unknownResult.primaryCode());
        assertFalse(unknownResult.confirmed());
        FormationResult accounted = new FormationResult(FormationState.FORMED, new GridPos(0, 0, 0), List.of(), "not-called");
        assertFalse(ADAPTER.readback(plan, site, f.world, f.allow, f.probe, f.libProbe, null, spec, 0, HologramMode.PROJECT).confirmed());
        HologramResult noVerifier = ADAPTER.readback(plan, site, f.world, f.allow, f.probe, f.libProbe, null, spec, 0, HologramMode.PROJECT);
        assertEquals(Optional.of(FormationState.UNKNOWN), noVerifier.readback().orElseThrow().formationState());
        assertEquals("RTS-BLD-014", noVerifier.primaryCode());
        HologramResult thrown = ADAPTER.readback(plan, site, f.world, f.allow, f.probe, f.libProbe,
                (s, siteArg, copy, view) -> { throw new IllegalStateException("verifier fault"); }, spec, 0, HologramMode.PROJECT);
        assertEquals(HologramOutcome.GUIDED, thrown.outcome());
        assertEquals("RTS-BLD-014", thrown.primaryCode());
        assertFalse(thrown.confirmed());
        assertTrue(accounted.state() == FormationState.FORMED);
    }

    @Test
    void missingMismatchWrongMetaUnknownConfigAndUnloadedCellsAreLocatedWithCodes() {
        HologramProjectorTest.Fixture f = new HologramProjectorTest.Fixture();
        List<PlacementCell> cells = new ArrayList<>();
        for (int x = 0; x < 5; x++) cells.add(HologramProjectorTest.Fixture.cell(new GridPos(x, 0, 0), "minecraft:stone", 0));
        cells.set(1, new PlacementCell(new GridPos(1, 0, 0), new GridPos(1, 0, 0), 0, CellAction.PLACE, "minecraft:glass", 0, Map.of(), StructureRole.ANY, "hull"));
        cells.set(2, new PlacementCell(new GridPos(2, 0, 0), new GridPos(2, 0, 0), 0, CellAction.PLACE, "minecraft:stone", 2, Map.of(), StructureRole.ANY, "hull"));
        cells.set(3, new PlacementCell(new GridPos(3, 0, 0), new GridPos(3, 0, 0), 0, CellAction.PLACE, "minecraft:chest", 0,
                Map.of("tier", "2"), StructureRole.ANY, "hull"));
        BuildPlan plan = f.plan(7L, 0, new GridPos(0, 0, 0), new GridPos(4, 0, 0), cells, 5);
        f.blocks.put(new GridPos(0, 0, 0), new BlockIdentity("minecraft:stone", 0, null));
        f.blocks.put(new GridPos(1, 0, 0), new BlockIdentity("minecraft:air", 0, null));
        f.blocks.put(new GridPos(2, 0, 0), new BlockIdentity("minecraft:stone", 1, null));
        f.blocks.put(new GridPos(3, 0, 0), new BlockIdentity("minecraft:chest", 0, null));
        f.blocks.put(new GridPos(4, 0, 0), new BlockIdentity("minecraft:stone", 0, null));
        f.unloaded.add(new GridPos(4, 0, 0));
        HologramResult result = ADAPTER.readback(plan, f.site(0, new GridPos(0, 0, 0), new GridPos(4, 0, 0), 7L),
                f.world, f.allow, f.probe, f.libProbe, null, null, 0, HologramMode.PROJECT);
        assertFalse(result.confirmed());
        assertNotEquals(HologramOutcome.READBACK_CONFIRMED, result.outcome());
        HologramReadback rb = result.readback().orElseThrow();
        assertEquals(1, rb.matched());
        assertEquals(1, rb.mismatched());
        assertEquals(1, rb.missing());
        assertEquals(2, rb.unknown());
        assertEquals(0, rb.outOfRange());
        assertEquals(5, rb.cells().size());
        assertEquals(HologramReadback.Status.MATCHED, rb.cells().get(0).status());
        assertEquals(HologramReadback.Status.MISSING, rb.cells().get(1).status());
        assertEquals("RTS-BLD-012", rb.cells().get(1).code());
        assertEquals(HologramReadback.Status.MISMATCHED, rb.cells().get(2).status());
        assertEquals("RTS-BLD-013", rb.cells().get(2).code());
        assertEquals(HologramReadback.Status.UNKNOWN, rb.cells().get(3).status());
        assertEquals("RTS-BLD-014", rb.cells().get(3).code());
        assertFalse(rb.cells().get(3).expectedConfigReadable());
        assertEquals("expected_config_unavailable", rb.cells().get(3).detail());
        assertEquals(HologramReadback.Status.UNKNOWN, rb.cells().get(4).status());
        assertEquals("chunk_unloaded", rb.cells().get(4).detail());
        assertEquals("RTS-BLD-016", result.primaryCode());
        assertEquals(HologramOutcome.DEGRADED_RTS, result.outcome());
    }

    @Test
    void nullBlockOrExceptionIsUnknownNotAirAndCannotConfirm() {
        HologramProjectorTest.Fixture f = new HologramProjectorTest.Fixture();
        BuildPlan plan = f.plan(7L, 0, new GridPos(0, 0, 0), new GridPos(1, 0, 0),
                List.of(HologramProjectorTest.Fixture.cell(new GridPos(0, 0, 0), "minecraft:stone", 0),
                        HologramProjectorTest.Fixture.cell(new GridPos(1, 0, 0), "minecraft:glass", 0)), 2);
        // target 0 missing block identity -> unreadable UNKNOWN (not air/missing)
        BuildWorldView throwing = new BuildWorldView() {
            @Override public boolean chunkLoaded(GridPos pos) { return true; }
            @Override public BlockIdentity blockAt(GridPos pos) { throw new IllegalStateException("world read failed"); }
            @Override public boolean isReplaceable(GridPos pos) { return false; }
            @Override public String cableIdAt(GridPos pos) { return ""; }
            @Override public int connectionsAt(GridPos pos) { return 0; }
            @Override public long revision() { return 7L; }
        };
        HologramResult result = ADAPTER.readback(plan, f.typicalSite(), throwing, f.allow, f.probe, f.libProbe,
                null, null, 0, HologramMode.PROJECT);
        HologramReadback rb = result.readback().orElseThrow();
        assertEquals(2, rb.unknown());
        assertEquals(0, rb.matched());
        assertEquals(0, rb.missing());
        assertEquals(HologramReadback.Status.UNKNOWN, rb.cells().get(0).status());
        assertEquals("block_unreadable", rb.cells().get(0).detail());
        assertEquals(HologramOutcome.GUIDED, result.outcome());
        assertFalse(result.confirmed());
        HologramResult absent = ADAPTER.readback(plan, f.typicalSite(), f.world, f.allow, f.probe, f.libProbe,
                null, null, 0, HologramMode.PROJECT);
        assertEquals(2, absent.readback().orElseThrow().unknown());
        assertEquals(HologramReadback.Status.UNKNOWN, absent.readback().orElseThrow().cells().get(0).status());
        assertFalse(absent.confirmed());
    }

    @Test
    void staleRevisionAndProjectorUnavailableNeverConfirmOrReuseOldSuccess() {
        HologramProjectorTest.Fixture f = new HologramProjectorTest.Fixture();
        BuildPlan stalePlan = f.typicalPlan();
        BuildPlan oldPlan = new BuildPlan(stalePlan.planId(), stalePlan.sourceHash(), stalePlan.dimension(), stalePlan.anchorCell(),
                stalePlan.pivot(), stalePlan.transform(), stalePlan.array(), stalePlan.steps(), stalePlan.materialCost(),
                stalePlan.issues(), stalePlan.planHash(), 6L);
        BuildSite oldSite = f.site(0, new GridPos(0, 0, 0), new GridPos(1, 0, 0), 6L);
        HologramResult prepared = ADAPTER.prepare(oldPlan, oldSite, f.world, f.allow, f.probe, f.libProbe, HologramMode.PROJECT);
        assertEquals(HologramOutcome.DEGRADED_RTS, prepared.outcome());
        assertEquals("RTS-BLD-035", prepared.primaryCode());
        assertTrue(prepared.guide().isEmpty());
        assertTrue(prepared.capability().readOnly());
        assertFalse(prepared.capability().canExecute());
        HologramResult staleRead = ADAPTER.readback(oldPlan, oldSite, f.world, f.allow, f.probe, f.libProbe,
                null, null, 0, HologramMode.PROJECT);
        assertTrue(staleRead.readback().orElseThrow().stale());
        assertFalse(staleRead.readback().orElseThrow().planRevisionCurrent());
        assertFalse(staleRead.confirmed());
        assertEquals("RTS-BLD-035", staleRead.primaryCode());
        assertEquals(HologramOutcome.MANUAL_GUIDE, ADAPTER.readback(oldPlan, oldSite, f.world, f.allow, f.probe, f.libProbe,
                null, null, 0, HologramMode.PROJECT, HologramDegradePolicy.manualOnly()).outcome());
        // A projector that vanishes at readback cannot confirm even if world blocks still match.
        HologramResult unavailable = ADAPTER.readback(stalePlan, f.typicalSite(), f.world, f.allow,
                () -> Optional.empty(), f.libProbe, null, null, 0, HologramMode.PROJECT);
        assertFalse(unavailable.confirmed());
        assertEquals("RTS-BLD-021", unavailable.primaryCode());
        assertEquals(HologramOutcome.DEGRADED_RTS, unavailable.outcome());
        assertEquals(2, unavailable.readback().orElseThrow().outOfRange());
        assertEquals(0, unavailable.readback().orElseThrow().matched());
        assertTrue(unavailable.capability().readOnly());
        // World revision change after a successful read cannot be reused as success.
        HologramResult ok = ADAPTER.readback(stalePlan, f.typicalSite(), f.world, f.allow, f.probe, f.libProbe,
                null, null, 0, HologramMode.PROJECT);
        assertTrue(ok.confirmed());
        f.revision = 8L;
        HologramResult changed = ADAPTER.readback(stalePlan, f.typicalSite(), f.world, f.allow, f.probe, f.libProbe,
                null, null, 0, HologramMode.PROJECT);
        assertFalse(changed.confirmed());
        assertEquals("RTS-BLD-035", changed.primaryCode());
        assertTrue(changed.readback().orElseThrow().stale());
        assertEquals(8L, changed.readback().orElseThrow().worldRevision());
    }
}
