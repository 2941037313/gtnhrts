package com.gtnhrts.rts.architect.projection;

import static org.junit.jupiter.api.Assertions.*;

import com.gtnhrts.rts.api.blueprint.*;
import com.gtnhrts.rts.api.build.*;
import com.gtnhrts.rts.api.diag.*;
import com.gtnhrts.rts.api.module.*;
import com.gtnhrts.rts.architect.projection.ProjectionRenderCache.CachedCell;
import com.gtnhrts.rts.archcore.projection.*;
import com.gtnhrts.forge.render.ForgeProjectionRenderBridge;
import java.util.*;
import org.junit.jupiter.api.Test;

final class ProjectionRenderCacheTest {
    private static ProjectionRenderKey baseKey() {
        return new ProjectionRenderKey("plan-1", "plan-hash-1", 7L, "mh-cache", 123, 0);
    }
    private static Map<GridPos, CachedCell> cells(int count) {
        Map<GridPos, CachedCell> map = new LinkedHashMap<>();
        for (int i = 0; i < count; i++) {
            GridPos target = new GridPos(i, 0, 2);
            ProjectionFace face = new ProjectionFace(target, Face.NORTH, ProjectionPalette.PLACEABLE,
                    ProjectionStatus.PLACEABLE, 0.5f);
            map.put(target, new CachedCell(target, List.of(face)));
        }
        return map;
    }
    @Test
    void everyKeyFieldIsIdentityAndInvalidateTargetsOnlyThatPlan() {
        ProjectionRenderCache cache = new ProjectionRenderCache(8, 100);
        ProjectionRenderKey base = baseKey();
        cache.put(base, cells(2));
        assertEquals(1, cache.size());
        assertTrue(cache.get(base).isPresent());
        List<ProjectionRenderKey> variants = List.of(
                new ProjectionRenderKey("plan-2", base.planHash(), base.worldRevision(), base.modelHash(), base.configHash(), base.dimension()),
                new ProjectionRenderKey(base.planId(), "hash-2", base.worldRevision(), base.modelHash(), base.configHash(), base.dimension()),
                new ProjectionRenderKey(base.planId(), base.planHash(), 8L, base.modelHash(), base.configHash(), base.dimension()),
                new ProjectionRenderKey(base.planId(), base.planHash(), base.worldRevision(), "mh-other", base.configHash(), base.dimension()),
                new ProjectionRenderKey(base.planId(), base.planHash(), base.worldRevision(), base.modelHash(), base.configHash() + 1, base.dimension()),
                new ProjectionRenderKey(base.planId(), base.planHash(), base.worldRevision(), base.modelHash(), base.configHash(), base.dimension() + 1));
        for (ProjectionRenderKey variant : variants) {
            assertNotEquals(base, variant);
            assertTrue(cache.get(variant).isEmpty(), "field change must miss: " + variant);
        }
        ProjectionRenderKey otherPlan = new ProjectionRenderKey("plan-2", "plan-hash-1", 7L, "mh-cache", 123, 0);
        cache.put(otherPlan, cells(1));
        assertEquals(2, cache.size());
        cache.invalidate("plan-1");
        assertTrue(cache.get(base).isEmpty());
        assertTrue(cache.get(otherPlan).isPresent());
        assertEquals(1, cache.size());
        cache.invalidate(null);
        cache.invalidate("absent");
        assertEquals(1, cache.size());
        cache.clear();
        assertEquals(0, cache.size());
        assertEquals(0, cache.cachedCells());
        // Stored maps/lists are read-only snapshots, not live caller collections.
        Map<GridPos, CachedCell> mutable = new LinkedHashMap<>(cells(1));
        cache.put(base, mutable);
        mutable.clear();
        assertEquals(1, cache.get(base).orElseThrow().size());
        assertThrows(UnsupportedOperationException.class, () -> cache.get(base).orElseThrow().clear());
        CachedCell cached = cache.get(base).orElseThrow().values().iterator().next();
        assertThrows(UnsupportedOperationException.class, () -> cached.faces().clear());
    }
    @Test
    void lruEvictsOldestEntriesAndTruncatesCellsToBound() {
        ProjectionRenderCache cache = new ProjectionRenderCache(2, 3);
        ProjectionRenderKey k1 = baseKey();
        cache.put(k1, cells(5));
        assertEquals(1, cache.size());
        assertEquals(3, cache.cachedCells());
        assertTrue(cache.get(k1).orElseThrow().containsKey(new GridPos(0, 0, 2)));
        assertTrue(cache.get(k1).orElseThrow().containsKey(new GridPos(2, 0, 2)));
        assertFalse(cache.get(k1).orElseThrow().containsKey(new GridPos(3, 0, 2)));
        // get(k1) above refreshed its recency; adding k2 then k3 evicts k1? No: k1 is MRU before k2.
        ProjectionRenderKey k2 = new ProjectionRenderKey("plan-2", "h", 7L, "m", 1, 0);
        ProjectionRenderKey k3 = new ProjectionRenderKey("plan-3", "h", 7L, "m", 1, 0);
        cache.put(k2, cells(1));
        assertEquals(2, cache.size());
        cache.get(k1); // k1 MRU, k2 oldest
        cache.put(k3, cells(1));
        assertEquals(2, cache.size());
        assertTrue(cache.get(k1).isPresent());
        assertTrue(cache.get(k2).isEmpty());
        assertTrue(cache.get(k3).isPresent());
        // Lowering maxCachedCells trims existing entries; per-key put also truncates.
        cache.configure(2, 2);
        assertEquals(3, cache.cachedCells());
        cache.configure(1, 1);
        assertEquals(1, cache.size());
        assertEquals(1, cache.cachedCells());
        assertTrue(cache.get(k3).isPresent());
    }
    @Test
    void plannerReusesOnlyTheExactKeyAndNewConfigOrModelMissesWithFreshColors() {
        ProjectionModel a = ProjectionFramePlannerTest.placeables("mh-a", new GridPos(0, 0, 2), new GridPos(0, 0, 4));
        ProjectionModel b = ProjectionFramePlannerTest.model("mh-b", 0, 7L, false, List.of(
                ProjectionFramePlannerTest.cell(new GridPos(0, 0, 2), ProjectionStatus.BLOCKED, ProjectionReason.TARGET_OCCUPIED),
                ProjectionFramePlannerTest.placeable(new GridPos(0, 0, 4))));
        ProjectionRenderConfig cfg = new ProjectionRenderConfig(10, 100, -1, 4, 65536, false, false);
        ProjectionCamera camera = ProjectionFramePlannerTest.frontCamera();
        ProjectionFramePlanner planner = new ProjectionFramePlanner();
        ProjectionRenderCache cache = new ProjectionRenderCache();
        ProjectionRenderKey keyA = ProjectionFramePlannerTest.key(a, cfg, 0);
        ProjectionRenderBatch miss = planner.plan(a, camera, cfg, keyA, ProjectionFrameCursor.initial(), cache);
        assertEquals(1, miss.stats().cacheMisses());
        assertEquals(0, miss.stats().cacheHits());
        assertEquals(1, cache.size());
        assertTrue(miss.faces().stream().anyMatch(f -> f.target().equals(new GridPos(0, 0, 2))
                && f.argb() == ProjectionPalette.PLACEABLE));
        ProjectionRenderBatch hit = planner.plan(a, camera, cfg, keyA, miss.next(), cache);
        assertEquals(0, hit.stats().cacheMisses());
        assertEquals(1, hit.stats().cacheHits());
        assertEquals(miss.faces(), hit.faces());
        // Same plan/world but new model hash: miss, fresh BLOCKED color never old PLACEABLE geometry.
        ProjectionRenderKey keyB = ProjectionFramePlannerTest.key(b, cfg, 0);
        ProjectionRenderBatch changed = planner.plan(b, camera, cfg, keyB, ProjectionFrameCursor.initial(), cache);
        assertEquals(1, changed.stats().cacheMisses());
        assertTrue(changed.faces().stream().anyMatch(f -> f.target().equals(new GridPos(0, 0, 2))
                && f.argb() == ProjectionPalette.BLOCKED));
        assertFalse(changed.faces().stream().anyMatch(f -> f.target().equals(new GridPos(0, 0, 2))
                && f.argb() == ProjectionPalette.PLACEABLE));
        // Config change is a new configHash/key and misses even with the same model/camera.
        ProjectionRenderConfig cfg2 = new ProjectionRenderConfig(10, 100, -1, 4, 65536, true, false);
        ProjectionRenderKey keyC = ProjectionFramePlannerTest.key(a, cfg2, 0);
        assertNotEquals(keyA.configHash(), keyC.configHash());
        assertEquals(1, planner.plan(a, camera, cfg2, keyC, ProjectionFrameCursor.initial(), cache).stats().cacheMisses());
        // Cross-dimension key never populates cache.
        cache.clear();
        ProjectionRenderKey wrongDim = new ProjectionRenderKey(a.planId(), a.planHash(), a.worldRevision(), a.modelHash(),
                cfg.configHash(), 2);
        ProjectionRenderBatch cross = planner.plan(a, camera, cfg, wrongDim, ProjectionFrameCursor.initial(), cache);
        assertTrue(cross.faces().isEmpty());
        assertEquals(0, cache.size());
        // Configuring a cache smaller than the cell count keeps rendering complete while bounding stored cells.
        ProjectionRenderConfig small = new ProjectionRenderConfig(10, 100, -1, 1, 1, false, false);
        ProjectionRenderCache smallCache = new ProjectionRenderCache();
        ProjectionRenderBatch bounded = planner.plan(a, camera, small,
                ProjectionFramePlannerTest.key(a, small, 0), ProjectionFrameCursor.initial(), smallCache);
        assertTrue(bounded.next().complete());
        assertEquals(2, bounded.stats().lastCells());
        assertEquals(1, smallCache.cachedCells());
        assertEquals(1, smallCache.size());
    }
    @Test
    void bridgeInstallIsIdempotentAndUninstallClearsListenerAndCache() {
        FakeRegistry registry = new FakeRegistry();
        FakeContext ctx = new FakeContext(registry, new ProjectionFramePlannerTest.RecordingDiag());
        ForgeProjectionRenderBridge first = ForgeProjectionRenderBridge.install(ctx);
        ForgeProjectionRenderBridge second = ForgeProjectionRenderBridge.install(ctx);
        assertSame(first, second);
        Optional<ProjectionRenderService> service = registry.find(ProjectionRenderService.class);
        assertTrue(service.isPresent());
        service.get().setHidden(true);
        service.get().renderFrame(ProjectionFramePlannerTest.frontCamera(), 1L);
        assertEquals(1, service.get().stats().frames());
        first.uninstall();
        first.uninstall();
        ForgeProjectionRenderBridge third = ForgeProjectionRenderBridge.install(ctx);
        assertSame(first, third);
        third.uninstall();
        assertEquals(0, service.get().cache().size());
    }
    private static final class FakeRegistry implements ServiceRegistry {
        final Map<Class<?>, Object> services = new LinkedHashMap<>();
        @Override public <T> void register(Class<T> type, T impl, ModuleId owner) {
            Objects.requireNonNull(type); Objects.requireNonNull(impl); Objects.requireNonNull(owner);
            services.put(type, impl);
        }
        @Override public <T> Optional<T> find(Class<T> type) {
            return Optional.ofNullable(services.get(type)).map(type::cast);
        }
        @Override public <T> T require(Class<T> type) {
            return find(type).orElseThrow(() -> new IllegalStateException("missing " + type));
        }
        @Override public Set<ModuleId> ownersOf(Class<?> type) { return Set.of(new ModuleId("test-architect")); }
    }
    private static final class FakeContext implements RtsContext {
        final ModuleId id = new ModuleId("test-architect");
        final ServiceRegistry registry;
        final DiagnosticSink diag;
        FakeContext(ServiceRegistry registry, DiagnosticSink diag) { this.registry = registry; this.diag = diag; }
        @Override public ModuleId moduleId() { return id; }
        @Override public ServiceRegistry services() { return registry; }
        @Override public com.gtnhrts.rts.api.config.ConfigService config() { return null; }
        @Override public DiagnosticSink diagnostics() { return diag; }
        @Override public com.gtnhrts.rts.api.ext.ExtensionRegistry extensions() { return null; }
    }
}
