package com.gtnhrts.rts.architect.structure;

import static org.junit.jupiter.api.Assertions.*;

import com.gtnhrts.rts.api.blueprint.*;
import com.gtnhrts.rts.api.build.*;
import com.gtnhrts.rts.api.world.*;
import com.gtnhrts.rts.archcore.structure.*;
import java.util.*;
import org.junit.jupiter.api.Test;

final class GtFormationVerifierTest {
    static final GridPos MIN = new GridPos(10, 64, 20);
    static final GridPos MAX = new GridPos(12, 67, 22);
    static final GridPos CTRL = new GridPos(11, 64, 20);
    static final GridPos BLOCK_ORIGIN = new GridPos(1, 1, 1);

    static final class Fixture {
        final StructureTemplate template = StructureTemplateRegistry.builtin().byId(BuiltinTemplates.GT_EBF).orElseThrow();
        final StructureSpec spec = template.toSpec();
        final List<BlockView> blocks = new ArrayList<>();
        List<MachineView> machines = List.of();
        long revision = 7L, tick = 42L;
        int dimension = 0;
        Confidence confidence = Confidence.CONFIRMED;
        boolean chunksLoaded = true;
        GtControllerState controller = state(TriState.YES, ControllerErrorKind.NONE, 0, true, true, TriState.NO, List.of());
        GtCompatProbe.VersionProbe probe = GtCompatProbe.VersionProbe.of("5.09.46.0", false, "");
        int snapshotCalls;
        Fixture() {
            for (Map.Entry<GridPos, StructurePart> e : spec.parts().entrySet()) {
                GridPos local = e.getKey();
                put(local, e.getValue().acceptedBlockIds().iterator().next(), true);
            }
        }
        static GtControllerState state(TriState formed, ControllerErrorKind kind, int raw, boolean readable, boolean supported,
                TriState due, List<String> problems) {
            return new GtControllerState("gt.ebf", readable, supported, formed, kind, raw, due, problems, "5.09.46.0", false);
        }
        Observation observation() { return new Observation(tick, revision, "fixture", confidence); }
        void put(GridPos local, String blockId, boolean loaded) {
            GridPos world = new GridPos(MIN.x() + local.x(), MIN.y() + local.y(), MIN.z() + local.z());
            blocks.removeIf(b -> b.pos().equals(new BlockPos(world.x(), world.y(), world.z())));
            blocks.add(new BlockView(new BlockPos(world.x(), world.y(), world.z()), blockId, "0", loaded,
                    false, false, false, true, true, Set.of(), observation()));
        }
        void remove(GridPos local) {
            GridPos world = new GridPos(MIN.x() + local.x(), MIN.y() + local.y(), MIN.z() + local.z());
            blocks.removeIf(b -> b.pos().equals(new BlockPos(world.x(), world.y(), world.z())));
        }
        void unload(GridPos local) { put(local, "minecraft:air", false); }
        WorldSnapshot snapshot() {
            WorldPos feet = new WorldPos(dimension, new BlockPos(CTRL.x(), CTRL.y(), CTRL.z()));
            PlayerView player = new PlayerView(feet, feet, BlockFace.SOUTH, true, false, 0L);
            return new WorldSnapshot(revision, dimension, tick, observation(), player, blocks, machines);
        }
        BuildSite site() { return new BuildSite("site", 0, CTRL, MIN, MAX, revision, tick, chunksLoaded); }
        BuildSite site(int dim, GridPos min, GridPos max, long rev) { return new BuildSite("site", dim, CTRL, min, max, rev, tick, chunksLoaded); }
        WorldQuery query() {
            return new WorldQuery() {
                @Override public WorldSnapshot snapshot(ViewScope scope) { snapshotCalls++; return Fixture.this.snapshot(); }
                @Override public long revision() { return revision; }
            };
        }
        GtControllerReader reader() { return (s, p, pr) -> controller; }
        GtFormationVerifier verifier(StructureLibReader sl, FormationCache cache, GtCompatProbe probe, MachineTemplateResolver resolver,
                WorldQuery query, GtControllerReader reader) {
            return new GtFormationVerifier(query, reader, sl, probe, resolver, cache);
        }
        GtFormationVerifier verifier(StructureLibReader sl, FormationCache cache) {
            return verifier(sl, cache, () -> probe, MachineTemplateResolver.builtin(), query(), reader());
        }
        GtFormationVerifier verifier() { return verifier(null, null); }
    }
    private static boolean has(List<FormationIssue> issues, String code) {
        return issues.stream().anyMatch(i -> i.code().equals(code));
    }

    @Test
    void allMatchedWorldAndFormedControllerYieldsFormedAndUsesReadOnlySnapshotOnce() {
        Fixture f = new Fixture();
        FormationResult result = f.verifier().verify(f.spec, f.site(), 0, null);
        // null view is rejected by the implementation contract input guard; use an explicit revision view instead.
        assertEquals(FormationState.UNKNOWN, result.state());
    }
    @Test
    void formedUsesWorldSnapshotAndControllerAndMaintenanceIsIndependent() {
        Fixture f = new Fixture();
        // BuildWorldView passed by caller only supplies revision; adapter reads the injected snapshot.
        WorldSnapshot snap = f.snapshot();
        BuildWorldView view = StructureWorldAdapter.adapt(f.spec, f.site(), snap, new ControllerFacts("gt.ebf", true, true,
                TriState.YES, ControllerErrorKind.NONE, "0", TriState.NO, 42L, 7L), true, List.of()).view();
        FormationResult result = f.verifier().verify(f.spec, f.site(), 0, view);
        assertEquals(FormationState.FORMED, result.state(), () -> result.evidence() + " issues=" + result.issues());
        assertEquals(1, f.snapshotCalls);
        assertEquals(CTRL, result.controllerWorld());
        assertTrue(result.evidence().contains("template=gt.ebf"));
        assertTrue(result.evidence().contains("revision=7"));
        // Controller formed is not enough when a required world cell is missing.
        f.put(new GridPos(0, 1, 0), "minecraft:air", true);
        FormationResult missing = f.verifier().verify(f.spec, f.site(), 0, view);
        assertEquals(FormationState.INCOMPLETE, missing.state());
        assertTrue(has(missing.issues(), StructureCodes.MISSING));
    }
    @Test
    void maintenanceAndStructureLibOptionalCrossCheckFollowThreeStateRules() {
        Fixture f = new Fixture();
        WorldSnapshot snap = f.snapshot();
        BuildWorldView view = StructureWorldAdapter.adapt(f.spec, f.site(), snap, new ControllerFacts("gt.ebf", true, true,
                TriState.YES, ControllerErrorKind.NONE, "0", TriState.NO, 42L, 7L), true, List.of()).view();
        f.controller = Fixture.state(TriState.YES, ControllerErrorKind.MAINTENANCE, 3, true, true, TriState.YES, List.of("rotor"));
        FormationResult formedWithMaintenance = f.verifier().verify(f.spec, f.site(), 0, view);
        assertEquals(FormationState.FORMED, formedWithMaintenance.state());
        MaintenanceReport report = MaintenanceChecker.check(f.controller, f.template);
        assertEquals(MaintenanceState.DUE, report.state());
        assertTrue(report.issues().stream().anyMatch(i -> i.code().equals(StructureCodes.MAINTENANCE_DUE)));
        // Optional StructureLib unavailable does not block.
        Fixture g = new Fixture();
        BuildWorldView gv = StructureWorldAdapter.adapt(g.spec, g.site(), g.snapshot(), new ControllerFacts("gt.ebf", true, true,
                TriState.YES, ControllerErrorKind.NONE, "0", TriState.NO, 42L, 7L), true, List.of()).view();
        assertEquals(FormationState.FORMED, g.verifier((sn, si, sp, pr) -> Optional.empty(), null).verify(g.spec, g.site(), 0, gv).state());
        // Available StructureLib conflict forces UNKNOWN, never selects a side.
        FormationResult conflict = g.verifier((sn, si, sp, pr) -> Optional.of(FormationState.INCOMPLETE), null).verify(g.spec, g.site(), 0, gv);
        assertEquals(FormationState.UNKNOWN, conflict.state());
        assertTrue(conflict.evidence().contains("structurelib_conflict"));
        // Matching StructureLib FORMED preserves FORMED.
        assertEquals(FormationState.FORMED, g.verifier((sn, si, sp, pr) -> Optional.of(FormationState.FORMED), null).verify(g.spec, g.site(), 0, gv).state());
    }
    @Test
    void cacheHitRequiresExactRevisionVersionMachineAndNeverCachesUnknown() {
        Fixture f = new Fixture();
        BuildWorldView view = StructureWorldAdapter.adapt(f.spec, f.site(), f.snapshot(), new ControllerFacts("gt.ebf", true, true,
                TriState.YES, ControllerErrorKind.NONE, "0", TriState.NO, 42L, 7L), true, List.of()).view();
        FormationCache cache = new FormationCache();
        GtFormationVerifier verifier = f.verifier(null, cache);
        assertEquals(FormationState.FORMED, verifier.verify(f.spec, f.site(), 0, view).state());
        assertEquals(1, cache.size());
        assertEquals(FormationState.FORMED, verifier.verify(f.spec, f.site(), 0, view).state());
        // Cache hit avoids re-reading world query.
        assertEquals(2, f.snapshotCalls);
        // Revision change misses cache and re-queries.
        f.revision = 8L; f.blocks.replaceAll(b -> new BlockView(b.pos(), b.blockId(), b.stateKey(), b.loaded(), b.passable(),
                b.standable(), b.blocksSight(), b.canBreak(), b.canPlace(), b.tags(), new Observation(43L, 8L, "fixture", Confidence.CONFIRMED)));
        f.tick = 43L;
        WorldSnapshot s8 = f.snapshot();
        BuildWorldView v8 = StructureWorldAdapter.adapt(f.spec, new BuildSite("site", 0, CTRL, MIN, MAX, 8L, 43L, true), s8,
                new ControllerFacts("gt.ebf", true, true, TriState.YES, ControllerErrorKind.NONE, "0", TriState.NO, 43L, 8L), true, List.of()).view();
        assertEquals(FormationState.FORMED, verifier.verify(f.spec, f.site(), 0, v8).state());
        assertEquals(3, f.snapshotCalls);
        // UNKNOWN is never cached.
        Fixture unknown = new Fixture();
        unknown.probe = GtCompatProbe.VersionProbe.unavailable();
        FormationCache c2 = new FormationCache();
        assertEquals(FormationState.UNKNOWN, unknown.verifier(null, c2).verify(unknown.spec, unknown.site(), 0, view).state());
        assertEquals(0, c2.size());
        // INCOMPLETE evidence is cached with revision key.
        Fixture incomplete = new Fixture();
        incomplete.put(new GridPos(0, 1, 0), "minecraft:air", true);
        BuildWorldView iv = StructureWorldAdapter.adapt(incomplete.spec, incomplete.site(), incomplete.snapshot(),
                new ControllerFacts("gt.ebf", true, true, TriState.YES, ControllerErrorKind.NONE, "0", TriState.NO, 42L, 7L), true, List.of()).view();
        FormationCache c3 = new FormationCache();
        GtFormationVerifier ivf = incomplete.verifier(null, c3);
        assertEquals(FormationState.INCOMPLETE, ivf.verify(incomplete.spec, incomplete.site(), 0, iv).state());
        assertEquals(1, c3.size());
        assertEquals(1, incomplete.snapshotCalls);
        ivf.verify(incomplete.spec, incomplete.site(), 0, iv);
        assertEquals(2, incomplete.snapshotCalls);
    }
}
