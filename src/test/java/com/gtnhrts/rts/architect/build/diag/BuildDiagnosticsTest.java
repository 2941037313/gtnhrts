package com.gtnhrts.rts.architect.build.diag;

import static org.junit.jupiter.api.Assertions.*;

import com.gtnhrts.rts.api.blueprint.*;
import com.gtnhrts.rts.api.build.*;
import com.gtnhrts.rts.api.resource.ItemKey;
import com.gtnhrts.rts.architect.build.place.*;
import java.util.*;
import org.junit.jupiter.api.Test;

final class BuildDiagnosticsTest {
    @Test
    void missingCellIs012AndNotAcceptedEvenWhenProjectionLooksReady() {
        BuildPlan plan = DiagFixtures.plan("p-missing", 7L, DiagFixtures.cell(1));
        DiagFixtures.World world = new DiagFixtures.World().airEverywhere();
        ProjectionState projection = DiagFixtures.state(plan, ProjectionStatus.PLACEABLE);
        BuildDiagnosticSnapshot s = DiagFixtures.diagnose(plan, projection, world, List.of(), List.of());
        assertEquals(1, s.findings().size());
        BuildFinding f = s.findings().get(0);
        assertEquals("RTS-BLD-012", f.code());
        assertEquals(BuildFindingKind.MISSING, f.kind());
        assertEquals(0, f.stepIndex());
        assertEquals(Optional.of(new GridPos(1, 0, 0)), f.worldPos());
        assertEquals("test:block@0", f.expected());
        assertEquals("minecraft:air@0", f.actual());
        assertEquals(0, s.progress().matched());
        assertEquals(1, s.progress().remaining());
        assertFalse(s.acceptance().accepted());
        assertEquals(BuildAcceptanceReport.Outcome.INCOMPLETE, s.acceptance().outcome());
        assertEquals(1, s.repairSuggestions().size());
        assertEquals(new BlockIdentity("minecraft:air", 0, null),
                s.repairSuggestions().get(0).cells().get(0).expectedNow());
    }
    @Test
    void orientationDiffIs013AndOnlySuggestsRepairWithoutExecuting() {
        BuildPlan plan = DiagFixtures.plan("p-orient", 7L,
                DiagFixtures.cellWithConfig(1, Map.of("orientation", "north")));
        DiagFixtures.World world = new DiagFixtures.World().expect(plan).orient(new GridPos(1, 0, 0), "east");
        BuildDiagnosticSnapshot s = DiagFixtures.diagnose(plan, DiagFixtures.state(plan, ProjectionStatus.PLACEABLE),
                world, List.of(), List.of());
        BuildFinding f = s.findings().get(0);
        assertEquals("RTS-BLD-013", f.code());
        assertEquals(BuildFindingKind.ORIENTATION, f.kind());
        assertEquals("orientation:north", f.expected());
        assertEquals("orientation:east", f.actual());
        assertFalse(s.acceptance().accepted());
        assertFalse(s.acceptance().outcome() == BuildAcceptanceReport.Outcome.ACCEPTED);
        BuildRepairSuggestion suggestion = s.repairSuggestions().get(0);
        assertFalse(suggestion.executable());
        assertEquals(List.of("RTS-BLD-013"), suggestion.codes());
        assertEquals("order-1", suggestion.sourceOrderId());
        assertEquals(0, world.writes, "diagnosis reads only the world");
    }
    @Test
    void blockedProtectionUnloadedAndDimensionMismatchAreDistinctNeverSkipped() {
        BuildPlan plan = DiagFixtures.plan("p-blocked", 7L, DiagFixtures.cell(1));
        DiagFixtures.World world = new DiagFixtures.World().expect(plan);
        BuildDiagnosticSnapshot blocked = DiagFixtures.diagnose(plan,
                DiagFixtures.state(plan, ProjectionStatus.BLOCKED), world, List.of(), List.of());
        assertTrue(blocked.findings().stream().anyMatch(f -> f.code().equals("RTS-BLD-032")));
        assertEquals(1, blocked.progress().blocked());
        assertEquals(0, blocked.progress().matched());
        assertFalse(blocked.acceptance().accepted());
        assertTrue(blocked.repairSuggestions().isEmpty(), "blocked is not an invitation to break blocks");

        BuildEvidence ev = DiagFixtures.evidence("interaction");
        BuildFinding protection = BuildFinding.of("RTS-BLD-017", 0, Optional.of(new GridPos(1, 0, 0)),
                "test:block@0", "protected", "protection-denied", ev);
        BuildDiagnosticSnapshot withEvidence = DiagFixtures.diagnose(plan,
                DiagFixtures.state(plan, ProjectionStatus.PLACEABLE), world, List.of(), List.of(protection));
        assertTrue(withEvidence.findings().stream().anyMatch(f -> f.kind() == BuildFindingKind.PROTECTION
                && f.code().equals("RTS-BLD-017")));
        assertFalse(withEvidence.acceptance().accepted());

        DiagFixtures.World unloaded = new DiagFixtures.World().expect(plan).unload(new GridPos(1, 0, 0));
        BuildDiagnosticSnapshot waiting = DiagFixtures.diagnose(plan,
                DiagFixtures.state(plan, ProjectionStatus.PLACEABLE), unloaded, List.of(), List.of());
        assertTrue(waiting.findings().stream().anyMatch(f -> f.code().equals("RTS-BLD-016")
                && f.kind() == BuildFindingKind.UNLOADED));
        assertTrue(waiting.findings().stream().noneMatch(f -> f.code().equals("RTS-BLD-012")),
                "unloaded is unknown, not air/missing");
        assertFalse(waiting.acceptance().accepted());
        assertEquals(BuildAcceptanceReport.Outcome.UNKNOWN, waiting.acceptance().outcome());
        assertTrue(waiting.repairSuggestions().isEmpty());

        BuildSite wrongDimension = new BuildSite("site-wrong", 1, plan.anchorCell(), plan.anchorCell(),
                plan.anchorCell(), plan.worldRevision(), 7L, true);
        BuildDiagnostics diag = new BuildDiagnostics(BuildWorldProbe.from(world), DiagFixtures.noFormation(), world);
        BuildDiagnosticSnapshot dimension = diag.diagnose("order-1", plan, wrongDimension,
                DiagFixtures.state(plan, ProjectionStatus.PLACEABLE), plan.planHash(), plan.worldRevision(), 7L,
                List.of(), Set.of(), Set.of(), List.of(), List.of());
        assertTrue(dimension.findings().stream().anyMatch(f -> f.code().equals("RTS-BLD-015")));
        assertTrue(dimension.findings().stream().anyMatch(f -> f.code().equals("RTS-BLD-035")));
        assertEquals(BuildAcceptanceReport.Outcome.STALE, dimension.acceptance().outcome());
    }
    @Test
    void changedTargetIdentityIs019AndRepairKeepsActualNowAndPlanDesiredAfter() {
        BuildPlan plan = DiagFixtures.plan("p-target", 7L, DiagFixtures.cell(1));
        DiagFixtures.World world = new DiagFixtures.World().expect(plan).replace(new GridPos(1, 0, 0),
                new BlockIdentity("test:other", 3, null));
        BuildDiagnosticSnapshot s = DiagFixtures.diagnose(plan, DiagFixtures.state(plan, ProjectionStatus.PLACEABLE),
                world, List.of(), List.of());
        assertTrue(s.findings().stream().anyMatch(f -> f.code().equals("RTS-BLD-019")
                && f.kind() == BuildFindingKind.TARGET_STALE));
        assertEquals(0, s.progress().matched());
        assertFalse(s.acceptance().accepted());
        RepairCell repair = s.repairSuggestions().get(0).cells().get(0);
        assertEquals(new GridPos(1, 0, 0), repair.pos());
        assertEquals(new BlockIdentity("test:other", 3, null), repair.expectedNow());
        assertEquals(new BlockIdentity("test:block", 0, null), repair.desiredAfter());
        assertEquals(1, s.repairSuggestions().size());
    }

    @Test
    void sameBlockDifferentMachineIs019NotOrientationOrSuccess() {
        BuildPlan plan = DiagFixtures.plan("p-machine", 7L, DiagFixtures.cellWithConfig(1,
                Map.of("machineId", "test:press")));
        DiagFixtures.World world = new DiagFixtures.World().expect(plan).replace(new GridPos(1, 0, 0),
                new BlockIdentity("test:block", 0, "test:other_press"));
        BuildDiagnosticSnapshot s = DiagFixtures.diagnose(plan, DiagFixtures.state(plan, ProjectionStatus.PLACEABLE),
                world, List.of(), List.of());
        assertTrue(s.findings().stream().anyMatch(f -> f.code().equals("RTS-BLD-019")
                && f.detail().equals("identity-or-machine-mismatch")));
        assertFalse(s.acceptance().accepted());
        assertEquals("test:other_press", s.repairSuggestions().get(0).cells().get(0).expectedNow().machineId());
    }
}

final class DiagFixtures {
    static final GridPos ORIGIN = new GridPos(0, 0, 0);
    static PlacementCell cell(int x) { return cellWithConfig(x, Map.of()); }
    static PlacementCell cellWithConfig(int x, Map<String, String> config) {
        return new PlacementCell(new GridPos(x, 0, 0), ORIGIN, 0, CellAction.PLACE, "test:block", 0, config,
                StructureRole.CASING, "g");
    }
    static BuildPlan plan(String id, long revision, PlacementCell... cells) {
        BuildStep step = new BuildStep(0, BuildStepKind.PLACE, List.of(cells), Set.of(), false, Map.of());
        return new BuildPlan(id, "src-" + id, 0, ORIGIN, new Pivot(ORIGIN), new Transform(Face.EAST, Face.UP, 0),
                new ArraySpec(1, 1, 1, new GridPos(1, 0, 0), false), List.of(step), Map.of(), List.of(),
                "ph-" + id, revision);
    }
    static BuildPlan planTwoSteps(String id, long revision) {
        BuildStep zero = new BuildStep(0, BuildStepKind.PLACE, List.of(cell(2)), Set.of(), false, Map.of());
        BuildStep one = new BuildStep(1, BuildStepKind.PLACE, List.of(cell(1)), Set.of(0), false, Map.of());
        return new BuildPlan(id, "src-" + id, 0, ORIGIN, new Pivot(ORIGIN), new Transform(Face.EAST, Face.UP, 0),
                new ArraySpec(1, 1, 1, new GridPos(1, 0, 0), false), List.of(zero, one), Map.of(), List.of(),
                "ph-" + id, revision);
    }
    static BuildSite site(BuildPlan plan) {
        return new BuildSite("site-1", plan.dimension(), plan.anchorCell(), plan.anchorCell(), plan.anchorCell(),
                plan.worldRevision(), 7L, true);
    }
    static ProjectionState state(BuildPlan plan, ProjectionStatus status) {
        LinkedHashMap<GridPos, ProjectionStatus> cells = new LinkedHashMap<>();
        for (BuildStep step : plan.steps()) for (PlacementCell c : step.cells()) cells.put(c.target(), status);
        return new ProjectionState(plan.planId(), cells, Map.of(), Map.of(), Map.of(), List.of(), false);
    }
    static ProjectionState withMissing(BuildPlan plan, ItemKey item, int missing) {
        LinkedHashMap<GridPos, ProjectionStatus> cells = new LinkedHashMap<>();
        for (BuildStep step : plan.steps()) for (PlacementCell c : step.cells()) cells.put(c.target(), ProjectionStatus.PLACEABLE);
        return new ProjectionState(plan.planId(), cells, Map.of(item, missing), Map.of(), Map.of(item, missing),
                List.of(), false);
    }
    static BuildEvidence evidence(String source) {
        return new BuildEvidence(source, "ref:" + source, "observed", 7L, 7L);
    }
    static FormationVerifier noFormation() {
        return (spec, site, copy, view) -> new FormationResult(FormationState.INCOMPLETE, ORIGIN, List.of(),
                "not-a-multiblock");
    }
    static FormationVerifier formation(FormationState state) {
        return (spec, site, copy, view) -> new FormationResult(state, ORIGIN, List.of(), "injected-verifier");
    }
    static List<StructureSpec> structures() {
        return List.of(new StructureSpec("structure-1", "test", new GridPos(1, 1, 1), Map.of(), Optional.empty(),
                new Pivot(ORIGIN), false, Set.of()));
    }
    static PlacementReceipt receipt(BuildPlan plan, PlacementCell cell, PlacementOutcome outcome, int step) {
        return new PlacementReceipt(plan.planId(), plan.planHash(), step, cell.target(), cell.copyIndex(),
                cell.action(), new BlockIdentity("minecraft:air", 0, null),
                new BlockIdentity(cell.expectedBlockId(), cell.expectedMeta(), null), cell.expectedConfig(), outcome,
                0, plan.worldRevision(), "", Map.of(), 7L);
    }
    static BuildDiagnosticSnapshot diagnose(BuildPlan plan, ProjectionState projection, World world,
            List<PlacementReceipt> receipts, List<BuildFinding> observed) {
        return diagnose(plan, projection, world, noFormation(), receipts, List.of(), observed);
    }
    static BuildDiagnosticSnapshot diagnose(BuildPlan plan, ProjectionState projection, World world,
            List<PlacementReceipt> receipts, List<StructureSpec> structures, List<BuildFinding> observed) {
        return diagnose(plan, projection, world, noFormation(), receipts, structures, observed);
    }
    static BuildDiagnosticSnapshot diagnose(BuildPlan plan, ProjectionState projection, World world,
            FormationVerifier formation, List<PlacementReceipt> receipts, List<StructureSpec> structures,
            List<BuildFinding> observed) {
        BuildWorldProbe probe = world.unsupported ? pos -> new BuildWorldProbe.Observation(
                BuildWorldProbe.ReadState.UNSUPPORTED, Optional.empty(), false, Optional.empty(), Map.of())
                : BuildWorldProbe.from(world, pos -> Optional.ofNullable(world.orientations.get(pos)));
        return new BuildDiagnostics(probe, formation, world).diagnose("order-1", plan, site(plan), projection,
                plan.planHash(), plan.worldRevision(), 7L, receipts, Set.of(), Set.of(), structures, observed);
    }
    static final class World implements BuildWorldView {
        final Map<GridPos, BlockIdentity> blocks = new LinkedHashMap<>();
        final Map<GridPos, String> orientations = new LinkedHashMap<>();
        final Set<GridPos> unloaded = new HashSet<>();
        boolean unsupported;
        long revision = 7L;
        int writes;
        World airEverywhere() { blocks.clear(); return this; }
        World expect(BuildPlan plan) {
            blocks.clear();
            for (BuildStep step : plan.steps()) for (PlacementCell c : step.cells()) blocks.put(c.target(),
                    new BlockIdentity(c.expectedBlockId(), c.expectedMeta(), c.expectedConfig().get("machineId")));
            return this;
        }
        World unload(GridPos pos) { unloaded.add(pos); return this; }
        World orient(GridPos pos, String orientation) { orientations.put(pos, orientation); return this; }
        World replace(GridPos pos, BlockIdentity identity) { blocks.put(pos, identity); return this; }
        @Override public boolean chunkLoaded(GridPos pos) { return !unloaded.contains(pos); }
        @Override public BlockIdentity blockAt(GridPos pos) {
            return blocks.getOrDefault(pos, new BlockIdentity("minecraft:air", 0, null));
        }
        @Override public boolean isReplaceable(GridPos pos) { return false; }
        @Override public String cableIdAt(GridPos pos) { return ""; }
        @Override public int connectionsAt(GridPos pos) { return 0; }
        @Override public long revision() { return revision; }
    }
}
