package com.gtnhrts.rts.architect.hologram;

import static org.junit.jupiter.api.Assertions.*;

import com.gtnhrts.rts.api.blueprint.*;
import com.gtnhrts.rts.api.build.*;
import com.gtnhrts.rts.api.resource.ItemKey;
import java.util.*;
import org.junit.jupiter.api.Test;

final class HologramProjectorTest {
    static final class Fixture {
        final Map<GridPos, BlockIdentity> blocks = new LinkedHashMap<>();
        final Set<GridPos> unloaded = new HashSet<>();
        long revision = 7L;
        long tick = 42L;
        final BuildWorldView world = new BuildWorldView() {
            @Override public boolean chunkLoaded(GridPos pos) { return !unloaded.contains(pos); }
            @Override public BlockIdentity blockAt(GridPos pos) { return blocks.get(pos); }
            @Override public boolean isReplaceable(GridPos pos) { return false; }
            @Override public String cableIdAt(GridPos pos) { return ""; }
            @Override public int connectionsAt(GridPos pos) { return 0; }
            @Override public long revision() { return revision; }
        };
        final ProtectionPolicy allow = (pos, action, revision) ->
                new ProtectionVerdict(ProtectionDecision.ALLOW, ProtectionSource.PASSIVE, "fixture allow");
        final ItemKey cobble = ItemKey.of("minecraft:cobblestone", 0, "");
        final ProjectorDescriptor descriptor = new ProjectorDescriptor(HologramAdapter.PROVIDER_HOLOGRAM,
                "rts:holo_projector", "hologram.projector", true, true, "1.1.0",
                Set.of(HologramMode.PROJECT, HologramMode.NATIVE_BUILD, HologramMode.VERIFY), "fake-probe", 42L);
        final ProjectorState projector = new ProjectorState(descriptor, 0, new GridPos(0, 0, 0), 8, 2, 1000L,
                true, false, true, 42L);
        final StructureLibReadback structureLib = new StructureLibReadback(true, "1.1.0", true,
                FormationState.UNKNOWN, new GridPos(0, 0, 0), List.of(), "fake-structurelib-probe", 42L);
        final HologramProbe probe = () -> Optional.of(projector);
        final StructureLibProbe libProbe = () -> Optional.of(structureLib);
        BuildSite site(int dim, GridPos min, GridPos max, long worldRevision) {
            return new BuildSite("site", dim, min, min, max, worldRevision, tick, true);
        }
        BuildPlan plan(long worldRevision, int dim, GridPos min, GridPos max, List<PlacementCell> cells, int materialAmount) {
            Map<ItemKey, Integer> cost = new LinkedHashMap<>();
            cost.put(cobble, materialAmount);
            BuildStep step = new BuildStep(0, BuildStepKind.PLACE, cells, Set.of(), false, cost);
            return new BuildPlan("plan-1", "source-hash", dim, min, new Pivot(new GridPos(0, 0, 0)),
                    new Transform(Face.SOUTH, Face.UP, 0), new ArraySpec(1, 1, 1, new GridPos(1, 0, 0), false),
                    List.of(step), cost, List.of(), "plan-hash", worldRevision);
        }
        static PlacementCell cell(GridPos target, String block, int meta) {
            return new PlacementCell(target, target, 0, CellAction.PLACE, block, meta, Map.of(), StructureRole.ANY, "hull");
        }
        BuildPlan typicalPlan() {
            blocks.put(new GridPos(0, 0, 0), new BlockIdentity("minecraft:stone", 0, null));
            blocks.put(new GridPos(1, 0, 0), new BlockIdentity("minecraft:glass", 0, null));
            return plan(7L, 0, new GridPos(0, 0, 0), new GridPos(1, 0, 0),
                    List.of(cell(new GridPos(0, 0, 0), "minecraft:stone", 0),
                            cell(new GridPos(1, 0, 0), "minecraft:glass", 0)), 2);
        }
        BuildSite typicalSite() { return site(0, new GridPos(0, 0, 0), new GridPos(1, 0, 0), 7L); }
    }

    @Test
    void validPlanMapsProjectionMaterialsStepsAndGuideWithoutInputOrWorldMutation() {
        Fixture f = new Fixture();
        BuildPlan plan = f.typicalPlan();
        Map<GridPos, BlockIdentity> before = new LinkedHashMap<>(f.blocks);
        HologramResult result = new HologramAdapter().prepare(plan, f.typicalSite(), f.world, f.allow, f.probe, f.libProbe,
                HologramMode.PROJECT);
        assertEquals(HologramOutcome.GUIDED, result.outcome());
        assertEquals("", result.primaryCode());
        assertTrue(result.diagnostics().isEmpty());
        assertFalse(result.capability().canExecute());
        assertTrue(result.capability().readOnly());
        assertTrue(result.capability().deniedReasons().isEmpty());
        assertEquals(ToolKind.HOLOGRAM, result.capability().kind());
        assertTrue(result.capability().deniedReasons().isEmpty());
        assertEquals(Set.of("PROJECT", "NATIVE_BUILD", "VERIFY"), result.capability().modes());
        assertEquals(7L, result.worldRevision());
        assertEquals(42L, result.observedAtTick());
        HologramPlanMapping mapping = result.mapping().orElseThrow();
        assertEquals("plan-1", mapping.planId());
        assertEquals("plan-hash", mapping.planHash());
        assertEquals("source-hash", mapping.sourceHash());
        assertEquals(Optional.of(new GridPos(0, 0, 0)), mapping.projection().targetMin());
        assertEquals(Optional.of(new GridPos(1, 0, 0)), mapping.projection().targetMax());
        assertEquals(2, mapping.projection().cells().size());
        assertEquals(1, mapping.steps().size());
        assertEquals(1, mapping.materials().size());
        assertEquals(f.cobble, mapping.materials().get(0).item());
        assertEquals(2, mapping.materials().get(0).amount());
        assertTrue(result.scope().orElseThrow().ok());
        HologramGuide guide = result.guide().orElseThrow();
        assertEquals(HologramMode.PROJECT, guide.mode());
        assertTrue(guide.requiresSecondConfirmation());
        assertFalse(guide.injectsInput());
        assertFalse(guide.writesWorld());
        assertFalse(guide.cancelled());
        assertFalse(guide.steps().isEmpty());
        assertFalse(result.confirmed());
        assertEquals(before, f.blocks);
        // Non-PROJECT modes are supported as read-only guided modes.
        assertEquals(HologramOutcome.GUIDED, new HologramAdapter().prepare(plan, f.typicalSite(), f.world, f.allow,
                f.probe, f.libProbe, HologramMode.NATIVE_BUILD).outcome());
        assertEquals(HologramOutcome.READY, new HologramAdapter().prepare(plan, f.typicalSite(), f.world, f.allow,
                f.probe, f.libProbe, HologramMode.VERIFY).outcome());
    }

    @Test
    void missingUnknownVersionModeCameraEnergyAndStructureLibFailClosed() {
        Fixture f = new Fixture();
        BuildPlan plan = f.typicalPlan();
        BuildSite site = f.typicalSite();
        HologramAdapter adapter = new HologramAdapter();
        HologramResult noProbe = adapter.prepare(plan, site, f.world, f.allow, () -> Optional.empty(), f.libProbe, HologramMode.PROJECT);
        assertEquals(HologramOutcome.DEGRADED_RTS, noProbe.outcome());
        assertEquals("RTS-BLD-021", noProbe.primaryCode());
        assertTrue(noProbe.capability().readOnly());
        assertFalse(noProbe.capability().canExecute());
        assertTrue(noProbe.capability().deniedReasons().contains("RTS-BLD-021:projector_unavailable"));
        assertTrue(noProbe.guide().isEmpty());
        assertEquals(HologramOutcome.MANUAL_GUIDE, adapter.prepare(plan, site, f.world, f.allow, () -> Optional.empty(),
                f.libProbe, HologramMode.PROJECT, HologramDegradePolicy.manualOnly()).outcome());
        assertEquals(HologramOutcome.BLOCKED, adapter.prepare(plan, site, f.world, f.allow, () -> Optional.empty(),
                f.libProbe, HologramMode.PROJECT, new HologramDegradePolicy(false, false)).outcome());
        HologramProbe throwing = () -> { throw new AssertionError("probe fault"); };
        HologramResult thrown = adapter.prepare(plan, site, f.world, f.allow, throwing, f.libProbe, HologramMode.PROJECT);
        assertEquals(HologramOutcome.DEGRADED_RTS, thrown.outcome());
        assertTrue(thrown.capability().deniedReasons().contains("RTS-BLD-021:projector_unavailable"));
        ProjectorDescriptor future = new ProjectorDescriptor(HologramAdapter.PROVIDER_HOLOGRAM, "rts:holo_projector", "hologram.projector",
                true, true, "9.9.9", Set.of(HologramMode.PROJECT), "probe", 42L);
        HologramResult version = adapter.prepare(plan, site, f.world, f.allow,
                () -> Optional.of(new ProjectorState(future, 0, new GridPos(0, 0, 0), 8, 2, 1000L, true, false, true, 42L)),
                f.libProbe, HologramMode.PROJECT);
        assertTrue(version.capability().deniedReasons().contains("RTS-BLD-021:version_unsupported"));
        assertEquals(HologramOutcome.DEGRADED_RTS, version.outcome());
        ProjectorState onlyProject = new ProjectorState(new ProjectorDescriptor(HologramAdapter.PROVIDER_HOLOGRAM,
                "rts:holo_projector", "hologram.projector", true, true, "1.1.0", Set.of(HologramMode.PROJECT),
                "probe", 42L), 0, new GridPos(0, 0, 0), 8, 2, 1000L, true, false, true, 42L);
        HologramResult mode = adapter.prepare(plan, site, f.world, f.allow, () -> Optional.of(onlyProject), f.libProbe, HologramMode.NATIVE_BUILD);
        assertTrue(mode.capability().deniedReasons().contains("RTS-BLD-021:mode_unsupported"));
        HologramResult camera = adapter.prepare(plan, site, f.world, f.allow,
                () -> Optional.of(new ProjectorState(f.descriptor, 0, new GridPos(0, 0, 0), 8, 2, 1000L, true, true, true, 42L)),
                f.libProbe, HologramMode.PROJECT);
        assertTrue(camera.capability().deniedReasons().contains("RTS-BLD-021:camera_active"));
        assertTrue(camera.guide().isEmpty());
        HologramResult energy = adapter.prepare(plan, site, f.world, f.allow,
                () -> Optional.of(new ProjectorState(f.descriptor, 0, new GridPos(0, 0, 0), 8, 2, 0L, false, false, true, 42L)),
                f.libProbe, HologramMode.PROJECT);
        assertTrue(energy.capability().deniedReasons().contains("RTS-BLD-021:energy_insufficient"));
        HologramResult remote = adapter.prepare(plan, site, f.world, f.allow,
                () -> Optional.of(new ProjectorState(f.descriptor, 0, new GridPos(0, 0, 0), 8, 2, 1000L, true, false, false, 42L)),
                f.libProbe, HologramMode.PROJECT);
        assertTrue(remote.capability().deniedReasons().contains("RTS-BLD-021:remote_control_unavailable"));
        for (StructureLibProbe badLib : List.of((StructureLibProbe) () -> Optional.empty(),
                () -> Optional.of(new StructureLibReadback(true, "9.9.9", true, FormationState.FORMED, new GridPos(0, 0, 0), List.of(), "fake", 42L)),
                () -> Optional.of(new StructureLibReadback(true, "1.1.0", false, FormationState.UNKNOWN, new GridPos(0, 0, 0), List.of(), "fake", 42L)))) {
            HologramResult libResult = adapter.prepare(plan, site, f.world, f.allow, f.probe, badLib, HologramMode.PROJECT);
            assertFalse(libResult.capability().canExecute());
            assertTrue(libResult.capability().readOnly());
            assertTrue(libResult.capability().deniedReasons().stream().anyMatch(r -> r.contains("structurelib")));
            assertTrue(libResult.guide().isEmpty());
            assertEquals(HologramOutcome.DEGRADED_RTS, libResult.outcome());
        }
    }

    @Test
    void emptyPlanIsReadyWithoutProjectionOrGuide() {
        Fixture f = new Fixture();
        BuildPlan empty = new BuildPlan("plan-empty", "src", 0, new GridPos(0, 0, 0), new Pivot(new GridPos(0, 0, 0)),
                new Transform(Face.SOUTH, Face.UP, 0), new ArraySpec(1, 1, 1, new GridPos(1, 0, 0), false),
                List.of(), Map.of(), List.of(), "hash", 7L);
        HologramResult result = new HologramAdapter().prepare(empty, f.typicalSite(), f.world, f.allow, f.probe, f.libProbe, HologramMode.PROJECT);
        assertEquals(HologramOutcome.READY, result.outcome());
        assertTrue(result.mapping().orElseThrow().projection().empty());
        assertTrue(result.guide().isEmpty());
        assertTrue(result.capability().readOnly());
        assertFalse(result.capability().canExecute());
        assertTrue(result.capability().deniedReasons().isEmpty());
        assertEquals(HologramOutcome.READY, new HologramAdapter().readback(empty, f.typicalSite(),
                f.world, f.allow, f.probe, f.libProbe, null, null, 0, HologramMode.VERIFY).outcome());
    }

    @Test
    void cancelGuideOnlyStopsGuidanceAndNeverRollsBackOrWrites() {
        Fixture f = new Fixture();
        HologramAdapter adapter = new HologramAdapter();
        HologramResult prepared = adapter.prepare(f.typicalPlan(), f.typicalSite(), f.world, f.allow, f.probe, f.libProbe, HologramMode.PROJECT);
        Map<GridPos, BlockIdentity> before = new LinkedHashMap<>(f.blocks);
        HologramGuide cancelled = adapter.cancel(prepared.guide().orElseThrow());
        assertTrue(cancelled.cancelled());
        assertTrue(cancelled.steps().isEmpty());
        assertFalse(cancelled.requiresSecondConfirmation());
        assertFalse(cancelled.injectsInput());
        assertFalse(cancelled.writesWorld());
        assertFalse(prepared.guide().orElseThrow().cancelled());
        assertEquals(before, f.blocks);
        assertNotEquals(HologramOutcome.READBACK_CONFIRMED, prepared.outcome());
        assertNull(adapter.cancel(null));
        assertThrows(IllegalArgumentException.class, () -> new HologramGuide(HologramMode.PROJECT, "p", "h", 7L, 42L,
                prepared.mapping().orElseThrow().projection(), List.of(), List.of(), false, true, false, false));
        assertThrows(IllegalArgumentException.class, () -> new HologramProjection.Cell(-1, new GridPos(0, 0, 0), new GridPos(0, 0, 0),
                0, CellAction.PLACE, "minecraft:stone", 0, Map.of(), StructureRole.ANY, "g"));
    }
}
