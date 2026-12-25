package com.gtnhrts.rts.test.archcore.projection;

import static org.junit.jupiter.api.Assertions.*;

import com.gtnhrts.rts.api.blueprint.*;
import com.gtnhrts.rts.api.build.*;
import com.gtnhrts.rts.api.resource.ItemKey;
import com.gtnhrts.rts.archcore.projection.*;
import java.util.*;
import org.junit.jupiter.api.Test;

final class ProjectionStaleRangeTest {
    private static ProjectionModel single(ProjectionStateTest.Fixture f, GridPos target, GridPos observer, int range) {
        f.config = new ProjectionConfig(observer, range, "");
        f.world.block(target, "minecraft:air", 0, null);
        f.steps.add(ProjectionStateTest.step(0, BuildStepKind.PLACE, CellAction.PLACE, "minecraft:stone", 0,
                target, null, Map.of(ProjectionStateTest.STONE, 1)));
        return f.derive();
    }
    private static ProjectionModel single(ProjectionStateTest.Fixture f, GridPos target) {
        return single(f, target, ProjectionStateTest.OBS, -1);
    }

    @Test
    void chebyshevBoundaryZeroNegativeRangeAndOutOfRangeNeverReadsWorldOrBlocks() {
        ProjectionStateTest.Fixture f = new ProjectionStateTest.Fixture();
        ProjectionModel originOnly = single(f, ProjectionStateTest.OBS, ProjectionStateTest.OBS, 0);
        assertEquals(ProjectionStatus.PLACEABLE, originOnly.cells().get(ProjectionStateTest.OBS).status());
        assertTrue(f.world.chunkReads > 0);
        f = new ProjectionStateTest.Fixture();
        ProjectionModel far0 = single(f, new GridPos(1, 0, 0), ProjectionStateTest.OBS, 0);
        ProjectionCell out = far0.cells().get(new GridPos(1, 0, 0));
        assertEquals(ProjectionStatus.OUT_OF_RANGE, out.status());
        assertEquals(ProjectionReason.OUT_OF_RANGE, out.reason());
        assertEquals("", out.code());
        assertTrue(far0.issues().isEmpty());
        assertTrue(far0.blocked().isEmpty());
        assertEquals(0, f.world.chunkReads);
        assertEquals(0, f.world.blockReads);
        assertEquals(1, far0.summary().outOfRange());
        assertEquals(0, far0.summary().blocked());
        // Chebyshev uses max axis distance, not Euclidean or each axis independently.
        int[][] cases = {{1,1,-1,1,1}, {2,0,0,1,0}, {2,-2,2,2,1}, {2,-2,3,2,0}, {-2,2,-2,2,1}, {0,3,0,2,0}};
        for (int[] c : cases) {
            ProjectionStateTest.Fixture g = new ProjectionStateTest.Fixture();
            GridPos target = new GridPos(c[0], c[1], c[2]);
            ProjectionModel m = single(g, target, ProjectionStateTest.OBS, c[3]);
            assertEquals(c[4] == 1 ? ProjectionStatus.PLACEABLE : ProjectionStatus.OUT_OF_RANGE,
                    m.cells().get(target).status(), "target " + target + " range " + c[3]);
        }
        // Negative range means unlimited, even for very distant targets.
        ProjectionStateTest.Fixture unlimited = new ProjectionStateTest.Fixture();
        GridPos distant = new GridPos(999, -500, 1200);
        ProjectionModel far = single(unlimited, distant, ProjectionStateTest.OBS, -1);
        assertEquals(ProjectionStatus.PLACEABLE, far.cells().get(distant).status());
        ProjectionModel farNegative = single(new ProjectionStateTest.Fixture(), distant, ProjectionStateTest.OBS, -100);
        assertEquals(ProjectionStatus.PLACEABLE, farNegative.cells().get(distant).status());
    }

    @Test
    void revisionDimensionIdentityAndMalformedStepsBecomeStale035OrCrossDimension015() {
        ProjectionStateTest.Fixture f = new ProjectionStateTest.Fixture();
        f.planRevision = 6L;
        f.world.block(ProjectionStateTest.TARGET, "minecraft:air", 0, null);
        f.steps.add(ProjectionStateTest.step(0, BuildStepKind.PLACE, CellAction.PLACE, "minecraft:stone", 0,
                ProjectionStateTest.TARGET, null, Map.of(ProjectionStateTest.STONE, 2)));
        BuildPlan before = f.request().plan();
        ProjectionModel stale = f.derive();
        assertTrue(stale.stale());
        assertTrue(stale.summary().stale());
        assertTrue(stale.state().stale());
        ProjectionCell cell = stale.cells().get(ProjectionStateTest.TARGET);
        assertEquals(ProjectionStatus.BLOCKED, cell.status());
        assertEquals(ProjectionReason.STALE_PLAN, cell.reason());
        assertEquals("RTS-BLD-035", cell.code());
        assertEquals(List.of(ProjectionStateTest.TARGET), stale.blocked());
        assertTrue(stale.issues().stream().anyMatch(i -> i.code().equals("RTS-BLD-035") && i.target().isEmpty()));
        assertTrue(stale.required().isEmpty());
        assertEquals(0, f.world.chunkReads);
        assertEquals(before, f.request().plan());
        // world revision newer than site/plan.
        f = new ProjectionStateTest.Fixture();
        f.world.revision = 8L;
        f.world.block(ProjectionStateTest.TARGET, "minecraft:air", 0, null);
        f.steps.add(ProjectionStateTest.step(0, BuildStepKind.PLACE, CellAction.PLACE, "minecraft:stone", 0,
                ProjectionStateTest.TARGET, null, null));
        assertEquals("RTS-BLD-035", f.derive().cells().get(ProjectionStateTest.TARGET).code());
        // blank plan id/hash -> stale 035.
        f = new ProjectionStateTest.Fixture(); f.planId = "";
        single(f, ProjectionStateTest.TARGET);
        assertEquals(ProjectionReason.STALE_PLAN, f.derive().cells().get(ProjectionStateTest.TARGET).reason());
        f = new ProjectionStateTest.Fixture(); f.planHash = "";
        single(f, ProjectionStateTest.TARGET);
        assertEquals(ProjectionReason.STALE_PLAN, f.derive().cells().get(ProjectionStateTest.TARGET).reason());
        // non-contiguous step indexes and duplicate step indexes are malformed -> stale 035, no partial plan.
        f = new ProjectionStateTest.Fixture();
        f.world.block(ProjectionStateTest.TARGET, "minecraft:air", 0, null);
        f.steps.add(ProjectionStateTest.step(0, BuildStepKind.PLACE, CellAction.PLACE, "minecraft:stone", 0,
                ProjectionStateTest.TARGET, null, null));
        f.steps.add(ProjectionStateTest.step(2, BuildStepKind.PLACE, CellAction.PLACE, "minecraft:stone", 0,
                new GridPos(5, 0, 0), null, null));
        ProjectionModel malformed = f.derive();
        assertTrue(malformed.stale());
        assertTrue(malformed.cells().values().stream().allMatch(c -> c.reason() == ProjectionReason.STALE_PLAN));
        assertTrue(malformed.issues().stream().anyMatch(i -> i.code().equals("RTS-BLD-035")));
        // Plan dimension mismatch -> 015 (and stale flag); world dimension mismatch too.
        f = new ProjectionStateTest.Fixture();
        f.planDimension = 1;
        single(f, ProjectionStateTest.TARGET);
        ProjectionModel cross = f.derive();
        assertTrue(cross.stale());
        ProjectionCell crossCell = cross.cells().get(ProjectionStateTest.TARGET);
        assertEquals(ProjectionReason.DIMENSION_MISMATCH, crossCell.reason());
        assertEquals("RTS-BLD-015", crossCell.code());
        assertTrue(cross.issues().stream().anyMatch(i -> i.code().equals("RTS-BLD-015")));
        assertFalse(cross.issues().stream().anyMatch(i -> i.code().equals("RTS-BLD-035")));
        f = new ProjectionStateTest.Fixture(); f.world.dimension = 2;
        single(f, ProjectionStateTest.TARGET);
        assertEquals(ProjectionReason.DIMENSION_MISMATCH, f.derive().cells().get(ProjectionStateTest.TARGET).reason());
        // dimension/worldRevision read exceptions degrade to stale/015 or 035.
        ProjectionStateTest.Fixture base = new ProjectionStateTest.Fixture();
        single(base, ProjectionStateTest.TARGET);
        ProjectionRequest original = base.request();
        ProjectionWorld dimThrows = new ProjectionWorld() {
            @Override public int dimension() { throw new IllegalStateException("no dimension"); }
            @Override public long worldRevision() { return 7L; }
            @Override public boolean chunkLoaded(GridPos pos) { return true; }
            @Override public BlockIdentity blockAt(GridPos pos) { return new BlockIdentity("minecraft:air", 0, null); }
            @Override public boolean isReplaceable(GridPos pos) { return false; }
            @Override public boolean configObservable(GridPos pos) { return true; }
            @Override public Map<String, String> configAt(GridPos pos) { return Map.of(); }
        };
        ProjectionModel dimFailed = new ProjectionDeriver().derive(new ProjectionRequest(original.plan(), original.site(),
                dimThrows, original.protection(), original.occupancy(), original.stock(), original.config()));
        assertEquals(ProjectionReason.DIMENSION_MISMATCH, dimFailed.cells().get(ProjectionStateTest.TARGET).reason());
        ProjectionWorld revThrows = new ProjectionWorld() {
            @Override public int dimension() { return 0; }
            @Override public long worldRevision() { throw new IllegalStateException("no revision"); }
            @Override public boolean chunkLoaded(GridPos pos) { return true; }
            @Override public BlockIdentity blockAt(GridPos pos) { return new BlockIdentity("minecraft:air", 0, null); }
            @Override public boolean isReplaceable(GridPos pos) { return false; }
            @Override public boolean configObservable(GridPos pos) { return true; }
            @Override public Map<String, String> configAt(GridPos pos) { return Map.of(); }
        };
        ProjectionModel revFailed = new ProjectionDeriver().derive(new ProjectionRequest(original.plan(), original.site(),
                revThrows, original.protection(), original.occupancy(), original.stock(), original.config()));
        assertEquals(ProjectionReason.STALE_PLAN, revFailed.cells().get(ProjectionStateTest.TARGET).reason());
        assertTrue(revFailed.stale());
    }

    @Test
    void prioritySeparatesStaleDimensionRangeKeepAndDuplicate() {
        // Range is checked before KEEP/chunk/protection: a far-away KEEP is OUT_OF_RANGE.
        ProjectionStateTest.Fixture f = new ProjectionStateTest.Fixture();
        f.config = new ProjectionConfig(ProjectionStateTest.OBS, 1, "");
        GridPos far = new GridPos(5, 0, 0);
        f.steps.add(ProjectionStateTest.step(0, BuildStepKind.PLACE, CellAction.KEEP, "minecraft:stone", 0, far, null, Map.of()));
        f.world.unloaded.add(far);
        ProjectionCell out = f.derive().cells().get(far);
        assertEquals(ProjectionReason.OUT_OF_RANGE, out.reason());
        assertEquals(ProjectionStatus.OUT_OF_RANGE, out.status());
        assertEquals(0, f.world.chunkReads);
        // Stale precedes range: stale plan remains 035 even when target is far.
        f = new ProjectionStateTest.Fixture();
        f.config = new ProjectionConfig(ProjectionStateTest.OBS, 1, "");
        f.planRevision = 1L;
        f.steps.add(ProjectionStateTest.step(0, BuildStepKind.PLACE, CellAction.KEEP, "minecraft:stone", 0, far, null, Map.of()));
        assertEquals(ProjectionReason.STALE_PLAN, f.derive().cells().get(far).reason());
        // Duplicate target precedes stale/dimension/range; model stale still reflects plan condition.
        f = new ProjectionStateTest.Fixture();
        f.planRevision = 1L;
        f.steps.add(ProjectionStateTest.step(0, BuildStepKind.PLACE, List.of(
                ProjectionStateTest.cell(far, CellAction.PLACE, "minecraft:stone", 0, null),
                ProjectionStateTest.cell(far, CellAction.PLACE, "minecraft:stone", 0, null)), Map.of()));
        ProjectionModel duplicateStale = f.derive();
        assertTrue(duplicateStale.stale());
        assertEquals(ProjectionReason.CONFLICT, duplicateStale.cells().get(far).reason());
        assertEquals("RTS-BLD-005", duplicateStale.cells().get(far).code());
        // KEEP is skipped before unloaded/protection: proven by KEEP bypass test; chunk unloaded applies to PLACE.
        f = new ProjectionStateTest.Fixture();
        f.world.unloaded.add(ProjectionStateTest.TARGET);
        f.steps.add(ProjectionStateTest.step(0, BuildStepKind.PLACE, CellAction.PLACE, "minecraft:stone", 0,
                ProjectionStateTest.TARGET, null, null));
        assertEquals(ProjectionReason.CHUNK_UNLOADED, f.derive().cells().get(ProjectionStateTest.TARGET).reason());
    }
}
