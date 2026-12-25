package com.gtnhrts.rts.test.archcore.projection;

import static org.junit.jupiter.api.Assertions.*;

import com.gtnhrts.rts.api.blueprint.*;
import com.gtnhrts.rts.api.build.*;
import com.gtnhrts.rts.api.resource.ItemKey;
import com.gtnhrts.rts.archcore.projection.*;
import java.util.*;
import org.junit.jupiter.api.Test;

final class ProjectionStateTest {
    static final ItemKey STONE = ItemKey.of("minecraft:stone", 0, "");
    static final ItemKey IRON = ItemKey.of("minecraft:iron_ingot", 0, "");
    static final ItemKey GOLD = ItemKey.of("minecraft:gold_ingot", 0, "");
    static final GridPos OBS = new GridPos(0, 0, 0);
    static final GridPos TARGET = new GridPos(2, 0, 0);

    static final class FakeWorld implements ProjectionWorld {
        int dimension = 0;
        long revision = 7L;
        final Map<GridPos, BlockIdentity> blocks = new LinkedHashMap<>();
        final Map<GridPos, Map<String, String>> configs = new LinkedHashMap<>();
        final Set<GridPos> unloaded = new HashSet<>();
        final Set<GridPos> replaceable = new HashSet<>();
        final Set<GridPos> configUnobservable = new HashSet<>();
        final Set<GridPos> configThrows = new HashSet<>();
        final Set<GridPos> unreadable = new HashSet<>();
        final Set<GridPos> throwsChunk = new HashSet<>();
        boolean chunkThrow;
        boolean configReturnNull;
        int chunkReads, configReads, blockReads;
        @Override public int dimension() { return dimension; }
        @Override public long worldRevision() { return revision; }
        @Override public boolean chunkLoaded(GridPos pos) {
            chunkReads++;
            if (chunkThrow || throwsChunk.contains(pos)) throw new IllegalStateException("chunk failed");
            return !unloaded.contains(pos);
        }
        @Override public BlockIdentity blockAt(GridPos pos) {
            blockReads++;
            if (unreadable.contains(pos)) throw new IllegalStateException("block failed");
            return blocks.get(pos);
        }
        @Override public boolean isReplaceable(GridPos pos) { return replaceable.contains(pos); }
        @Override public boolean configObservable(GridPos pos) {
            configReads++;
            return !configUnobservable.contains(pos);
        }
        @Override public Map<String, String> configAt(GridPos pos) {
            if (configThrows.contains(pos)) throw new IllegalStateException("config failed");
            if (configReturnNull) return null;
            return configs.getOrDefault(pos, Map.of());
        }
        void block(GridPos pos, String id, int meta, String machineId) {
            blocks.put(pos, new BlockIdentity(id, meta, machineId));
        }
        void cfg(GridPos pos, Map<String, String> values) { configs.put(pos, new HashMap<>(values)); }
    }
    static final class Fixture {
        final FakeWorld world = new FakeWorld();
        final BuildSite site = new BuildSite("site", 0, new GridPos(0, 0, 0), new GridPos(0, 0, 0),
                new GridPos(10, 4, 10), 7L, 42L, true);
        ProtectionPolicy protection = (pos, action, revision) -> new ProtectionVerdict(ProtectionDecision.ALLOW, ProtectionSource.PASSIVE, "ok");
        ProjectionOccupancy occupancy = ProjectionOccupancy.none();
        Map<ItemKey, Integer> stockMap = new LinkedHashMap<>(Map.of(STONE, 100, IRON, 100));
        boolean stockKnown = true;
        ProjectionConfig config = new ProjectionConfig(OBS, -1, "");
        int planDimension = 0;
        long planRevision = 7L;
        String planId = "plan-1", planHash = "plan-hash";
        String planSourceHash = "source-hash";
        List<BuildStep> steps = new ArrayList<>();
        ProjectionRequest request() { return request(steps); }
        ProjectionRequest request(List<BuildStep> stepList) {
            BuildPlan plan = new BuildPlan(planId, planSourceHash, planDimension, new GridPos(0, 0, 0),
                    new Pivot(new GridPos(0, 0, 0)), new Transform(Face.SOUTH, Face.UP, 0),
                    new ArraySpec(1, 1, 1, new GridPos(1, 0, 0), false), stepList,
                    Map.of(STONE, 1), List.of(), planHash, planRevision);
            return new ProjectionRequest(plan, site, world, protection, occupancy,
                    new ProjectionStock(stockMap, stockKnown, 42L), config);
        }
        ProjectionModel derive() { return new ProjectionDeriver().derive(request()); }
        ProjectionModel derive(List<BuildStep> stepList) { return new ProjectionDeriver().derive(request(stepList)); }
    }
    static BuildStep step(int index, BuildStepKind kind, CellAction action, String block, int meta, GridPos target,
            Map<String, String> expectedConfig, Map<ItemKey, Integer> cost) {
        PlacementCell cell = new PlacementCell(target, new GridPos(0, 0, 0), 0, action, block, meta,
                expectedConfig == null ? Map.of() : expectedConfig, StructureRole.ANY, "g");
        return new BuildStep(index, kind, List.of(cell), Set.of(), false, cost == null ? Map.of() : cost);
    }
    static BuildStep step(int index, BuildStepKind kind, List<PlacementCell> cells, Map<ItemKey, Integer> cost) {
        return new BuildStep(index, kind, cells, Set.of(), false, cost == null ? Map.of() : cost);
    }
    static BuildStep step(int index, BuildStepKind kind, PlacementCell cell, Map<ItemKey, Integer> cost) {
        return step(index, kind, List.of(cell), cost);
    }
    static PlacementCell cell(GridPos target, CellAction action, String block, int meta, Map<String, String> config) {
        return new PlacementCell(target, new GridPos(0, 0, 0), 0, action, block, meta,
                config == null ? Map.of() : config, StructureRole.ANY, "g");
    }
    static Fixture placeFixture(String worldBlock, int meta, String expectedBlock, int expectedMeta, Map<String, String> expectedCfg) {
        Fixture f = new Fixture();
        f.world.block(TARGET, worldBlock, meta, null);
        f.steps.add(step(0, BuildStepKind.PLACE, CellAction.PLACE, expectedBlock, expectedMeta, TARGET, expectedCfg, Map.of(STONE, 1)));
        return f;
    }

    @Test
    void placeReplaceConfigureAlreadyRemoveKeepAndVerifyClassifyAsFrozen() {
        Fixture f = placeFixture("minecraft:air", 0, "minecraft:stone", 0, null);
        ProjectionCell place = f.derive().cells().get(TARGET);
        assertEquals(ProjectionStatus.PLACEABLE, place.status());
        assertEquals(ProjectionReason.ACTIONABLE, place.reason());
        assertEquals("", place.code());
        // target already matches expected block+meta -> already matched, no material.
        f = placeFixture("minecraft:stone", 0, "minecraft:stone", 0, null);
        ProjectionModel matched = f.derive();
        assertEquals(ProjectionStatus.ALREADY_MATCHED, matched.cells().get(TARGET).status());
        assertTrue(matched.required().isEmpty());
        // identity mismatch and non-replaceable -> target occupied blocked.
        f = placeFixture("minecraft:dirt", 0, "minecraft:stone", 0, null);
        assertEquals(ProjectionReason.TARGET_OCCUPIED, f.derive().cells().get(TARGET).reason());
        assertEquals("RTS-BLD-032", f.derive().cells().get(TARGET).code());
        f.world.replaceable.add(TARGET);
        assertEquals(ProjectionStatus.PLACEABLE, f.derive().cells().get(TARGET).status());
        // PLACE/REPLACE same identity but config differs -> CONFIG_MISMATCH; unreadable config -> BLOCKED.
        f = placeFixture("minecraft:stone", 0, "minecraft:stone", 0, Map.of("mode", "b"));
        f.world.cfg(TARGET, Map.of("mode", "a"));
        assertEquals(ProjectionStatus.CONFIG_MISMATCH, f.derive().cells().get(TARGET).status());
        assertEquals(ProjectionReason.CONFIG_MISMATCH, f.derive().cells().get(TARGET).reason());
        f.world.cfg(TARGET, Map.of("mode", "b"));
        assertEquals(ProjectionStatus.ALREADY_MATCHED, f.derive().cells().get(TARGET).status());
        f = placeFixture("minecraft:stone", 0, "minecraft:stone", 0, Map.of("mode", "b"));
        f.world.configUnobservable.add(TARGET);
        ProjectionCell unreadable = f.derive().cells().get(TARGET);
        assertEquals(ProjectionStatus.BLOCKED, unreadable.status());
        assertEquals(ProjectionReason.CONFIG_UNREADABLE, unreadable.reason());
        assertEquals("RTS-BLD-032", unreadable.code());
        f.world.configUnobservable.clear(); f.world.configReturnNull = true;
        assertEquals(ProjectionReason.CONFIG_UNREADABLE, f.derive().cells().get(TARGET).reason());
        // CONFIGURE: same -> matched, differs -> CONFIG_MISMATCH, identity wrong -> TARGET_STALE, unreadable -> blocked.
        f = new Fixture(); f.world.block(TARGET, "minecraft:chest", 0, null);
        f.world.cfg(TARGET, Map.of("tier", "2"));
        f.steps.add(step(0, BuildStepKind.CONFIGURE, CellAction.CONFIGURE, "minecraft:chest", 0, TARGET,
                Map.of("tier", "2"), Map.of()));
        assertEquals(ProjectionStatus.ALREADY_MATCHED, f.derive().cells().get(TARGET).status());
        f.world.cfg(TARGET, Map.of("tier", "3"));
        assertEquals(ProjectionStatus.CONFIG_MISMATCH, f.derive().cells().get(TARGET).status());
        f.world.block(TARGET, "minecraft:stone", 0, null);
        assertEquals(ProjectionReason.TARGET_STALE, f.derive().cells().get(TARGET).reason());
        // machineId is compared for expectedConfig even with same blockId+meta.
        f = placeFixture("minecraft:stone", 0, "minecraft:stone", 0, Map.of("machineId", "gt.ebf"));
        f.world.blocks.put(TARGET, new BlockIdentity("minecraft:stone", 0, "gt.other"));
        assertEquals(ProjectionStatus.CONFIG_MISMATCH, f.derive().cells().get(TARGET).status());
        f.world.blocks.put(TARGET, new BlockIdentity("minecraft:stone", 0, "gt.ebf"));
        assertEquals(ProjectionStatus.ALREADY_MATCHED, f.derive().cells().get(TARGET).status());
        // REMOVE air -> matched; REMOVE matching identity -> actionable no material.
        f = new Fixture(); f.world.block(TARGET, "minecraft:air", 0, null);
        f.steps.add(step(0, BuildStepKind.REMOVE, CellAction.REMOVE, "minecraft:stone", 0, TARGET, null, Map.of(STONE, 1)));
        ProjectionModel removeAir = f.derive();
        assertEquals(ProjectionStatus.ALREADY_MATCHED, removeAir.cells().get(TARGET).status());
        assertTrue(removeAir.required().isEmpty());
        f.world.block(TARGET, "minecraft:stone", 0, null);
        ProjectionModel removeMatch = f.derive();
        assertEquals(ProjectionStatus.PLACEABLE, removeMatch.cells().get(TARGET).status());
        assertTrue(removeMatch.required().isEmpty());
        f.world.block(TARGET, "minecraft:dirt", 0, null);
        assertEquals(ProjectionReason.TARGET_STALE, f.derive().cells().get(TARGET).reason());
        // KEEP bypasses world/chunk/protection/occupancy and material.
        f = new Fixture();
        f.world.unloaded.add(TARGET); f.protection = (p, a, r) -> new ProtectionVerdict(ProtectionDecision.DENY, ProtectionSource.CLAIM, "no");
        f.steps.add(step(0, BuildStepKind.PLACE, CellAction.KEEP, "anything", 0, TARGET, null, Map.of(STONE, 5)));
        ProjectionCell keep = f.derive().cells().get(TARGET);
        assertEquals(ProjectionStatus.ALREADY_MATCHED, keep.status());
        assertEquals(ProjectionReason.KEEP, keep.reason());
        assertEquals("", keep.code());
        assertEquals(0, f.world.blockReads);
        // VERIFY via stepKind: matching -> matched, mismatch -> BLOCKED VERIFY_MISMATCH 032.
        f = new Fixture(); f.world.block(TARGET, "minecraft:stone", 0, null);
        f.steps.add(step(0, BuildStepKind.VERIFY, CellAction.ALREADY_MATCHED, "minecraft:stone", 0, TARGET, null, Map.of(STONE, 3)));
        ProjectionModel verifyOk = f.derive();
        assertEquals(ProjectionStatus.ALREADY_MATCHED, verifyOk.cells().get(TARGET).status());
        assertTrue(verifyOk.required().isEmpty());
        f.world.block(TARGET, "minecraft:dirt", 0, null);
        ProjectionCell verifyBad = f.derive().cells().get(TARGET);
        assertEquals(ProjectionStatus.BLOCKED, verifyBad.status());
        assertEquals(ProjectionReason.VERIFY_MISMATCH, verifyBad.reason());
        assertEquals("RTS-BLD-032", verifyBad.code());
        // ALREADY_MATCHED action re-check mismatch -> BLOCKED TARGET_STALE 019.
        f = new Fixture(); f.world.block(TARGET, "minecraft:dirt", 0, null);
        f.steps.add(step(0, BuildStepKind.PLACE, CellAction.ALREADY_MATCHED, "minecraft:stone", 0, TARGET, null, Map.of()));
        ProjectionCell stale = f.derive().cells().get(TARGET);
        assertEquals(ProjectionReason.TARGET_STALE, stale.reason());
        assertEquals("RTS-BLD-019", stale.code());
    }

    @Test
    void protectionOccupancyAndChunkPriorityAreLiveAndExplicit() {
        Fixture f = placeFixture("minecraft:air", 0, "minecraft:stone", 0, null);
        f.protection = (pos, action, rev) -> new ProtectionVerdict(ProtectionDecision.DENY, ProtectionSource.CLAIM, "claimed");
        ProjectionCell denied = f.derive().cells().get(TARGET);
        assertEquals(ProjectionStatus.BLOCKED, denied.status());
        assertEquals(ProjectionReason.PROTECTION_DENIED, denied.reason());
        assertEquals("RTS-BLD-017", denied.code());
        f.protection = (pos, action, rev) -> new ProtectionVerdict(ProtectionDecision.UNKNOWN, ProtectionSource.SERVER_EVENT, "unknown");
        ProjectionCell unknown = f.derive().cells().get(TARGET);
        assertEquals(ProjectionReason.PROTECTION_UNKNOWN, unknown.reason());
        assertEquals("RTS-BLD-018", unknown.code());
        f.protection = (pos, action, rev) -> null;
        assertEquals(ProjectionReason.PROTECTION_UNKNOWN, f.derive().cells().get(TARGET).reason());
        f.protection = (pos, action, rev) -> { throw new IllegalStateException("protect fail"); };
        assertEquals(ProjectionReason.PROTECTION_UNKNOWN, f.derive().cells().get(TARGET).reason());
        // occupancy: other owner blocks 032, ownOwner does not block, throw fails closed.
        f = placeFixture("minecraft:air", 0, "minecraft:stone", 0, null);
        f.occupancy = pos -> Optional.of(new Occupancy(pos, OccupancyKind.PROJECTION, "other", 7L));
        ProjectionCell occupied = f.derive().cells().get(TARGET);
        assertEquals(ProjectionReason.OCCUPIED, occupied.reason());
        assertEquals("RTS-BLD-032", occupied.code());
        f.config = new ProjectionConfig(OBS, -1, "self");
        f.occupancy = pos -> Optional.of(new Occupancy(pos, OccupancyKind.BUILD_JOB, "self", 7L));
        assertEquals(ProjectionStatus.PLACEABLE, f.derive().cells().get(TARGET).status());
        f.occupancy = pos -> { throw new IllegalStateException("occ fail"); };
        assertEquals(ProjectionReason.OCCUPIED, f.derive().cells().get(TARGET).reason());
        // empty own id never treats explicit other occupancy as self.
        f.occupancy = pos -> Optional.of(new Occupancy(pos, OccupancyKind.BUILD_JOB, "self", 7L));
        f.config = new ProjectionConfig(OBS, -1, "");
        assertEquals(ProjectionReason.OCCUPIED, f.derive().cells().get(TARGET).reason());
        // chunk unloaded precedes protection/occupancy and is not treated as air.
        f = placeFixture("minecraft:air", 0, "minecraft:stone", 0, null);
        f.world.unloaded.add(TARGET);
        f.protection = (p, a, r) -> new ProtectionVerdict(ProtectionDecision.DENY, ProtectionSource.CLAIM, "no");
        ProjectionCell unloaded = f.derive().cells().get(TARGET);
        assertEquals(ProjectionReason.CHUNK_UNLOADED, unloaded.reason());
        assertEquals("RTS-BLD-016", unloaded.code());
        f.world.unloaded.clear(); f.world.chunkThrow = true;
        assertEquals(ProjectionReason.CHUNK_UNLOADED, f.derive().cells().get(TARGET).reason());
        // world block read failure is blocked, never air or missing.
        f = placeFixture("minecraft:air", 0, "minecraft:stone", 0, null);
        f.world.unreadable.add(TARGET);
        assertEquals(ProjectionReason.TARGET_STALE, f.derive().cells().get(TARGET).reason());
        // each derive re-checks protection/occupancy (no cross-revision cache).
        f = placeFixture("minecraft:air", 0, "minecraft:stone", 0, null);
        int[] calls = {0};
        f.protection = (p, a, r) -> { calls[0]++; return new ProtectionVerdict(calls[0] == 1 ? ProtectionDecision.ALLOW : ProtectionDecision.DENY,
                ProtectionSource.PASSIVE, "flip"); };
        assertEquals(ProjectionStatus.PLACEABLE, f.derive().cells().get(TARGET).status());
        assertEquals(ProjectionReason.PROTECTION_DENIED, f.derive().cells().get(TARGET).reason());
        // Protection receives live action name; VERIFY step uses VERIFY although CellAction has no VERIFY member.
        List<String> seenActions = new ArrayList<>();
        f = placeFixture("minecraft:stone", 0, "minecraft:stone", 0, null);
        f.protection = (p, a, r) -> { seenActions.add(a); return new ProtectionVerdict(ProtectionDecision.ALLOW, ProtectionSource.PASSIVE, "ok"); };
        f.steps.set(0, step(0, BuildStepKind.VERIFY, CellAction.ALREADY_MATCHED, "minecraft:stone", 0, TARGET, null, Map.of()));
        assertEquals(ProjectionStatus.ALREADY_MATCHED, f.derive().cells().get(TARGET).status());
        assertEquals(List.of("VERIFY"), seenActions);
        f = placeFixture("minecraft:air", 0, "minecraft:stone", 0, null);
        f.protection = (p, a, r) -> { seenActions.add(a); return new ProtectionVerdict(ProtectionDecision.ALLOW, ProtectionSource.PASSIVE, "ok"); };
        f.derive();
        assertEquals("PLACE", seenActions.get(seenActions.size() - 1));
    }

    @Test
    void duplicateTargetsBecomeOneConflictBlockedCellAndSummaryCountsStayExact() {
        Fixture f = new Fixture();
        f.world.block(TARGET, "minecraft:air", 0, null);
        PlacementCell first = cell(TARGET, CellAction.PLACE, "minecraft:stone", 0, null);
        PlacementCell second = new PlacementCell(TARGET, new GridPos(1, 0, 0), 0, CellAction.REPLACE,
                "minecraft:stone", 0, Map.of(), StructureRole.ANY, "g2");
        f.steps.add(step(0, BuildStepKind.PLACE, List.of(first, second), Map.of(STONE, 3)));
        ProjectionModel model = f.derive();
        assertEquals(1, model.cells().size());
        ProjectionCell cell = model.cells().get(TARGET);
        assertEquals(ProjectionStatus.BLOCKED, cell.status());
        assertEquals(ProjectionReason.CONFLICT, cell.reason());
        assertEquals("RTS-BLD-005", cell.code());
        assertEquals(List.of(TARGET), model.blocked());
        assertTrue(model.issues().stream().anyMatch(i -> i.code().equals("RTS-BLD-005") && i.target().equals(Optional.of(TARGET))));
        assertTrue(model.required().isEmpty());
        assertEquals(1, model.summary().total());
        assertEquals(1, model.summary().blocked());
        assertEquals(0, model.summary().placeable());
        // ProjectionState contains only the six statuses and explicit blocked list.
        ProjectionState state = model.state();
        assertEquals(Map.of(TARGET, ProjectionStatus.BLOCKED), state.cells());
        assertEquals(List.of(TARGET), state.blocked());
        assertEquals(model.stale(), state.stale());
        assertEquals(model.required(), state.required());
        assertEquals(model.available(), state.available());
        assertEquals(model.missing(), state.missing());
        assertEquals("plan-1", state.planId());
    }
}
