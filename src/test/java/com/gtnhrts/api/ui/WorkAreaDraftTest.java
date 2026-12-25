package com.gtnhrts.api.ui;

import com.gtnhrts.building.projection.ProjectionMath;
import com.gtnhrts.world.BlockPos3;
import com.gtnhrts.world.StorageAccessConfig;
import com.gtnhrts.world.StorageAccessConfig.AreaScope;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class WorkAreaDraftTest {
    private final StorageAccessConfig access = StorageAccessConfig.get();
    private final BlockPos3 a = new BlockPos3(20, 70, -2);
    private final BlockPos3 b = new BlockPos3(11, 62, 4);

    @BeforeEach
    @AfterEach
    void reset() {
        RegionDrawDraft.clear();
        access.clearMemory();
    }

    @Test
    void storesTheChosenScopeAndNormalizedCornersWithoutChangingLegacyLists() {
        access.ensureLoadedFor("workarea_test", 0);
        for (AreaScope scope : AreaScope.values()) {
            RegionDrawDraft draft = RegionDrawDraft.beginWorkArea("  车间  ", scope);
            assertEquals(RegionDrawDraft.TargetKind.WORK_AREA, draft.kind);
            assertEquals(RegionDrawDraft.ROUTE_STORAGE, draft.returnRouteName);
            assertEquals("车间", draft.label);
            String color = draft.previewColorKind();
            assertEquals("workArea", color);
            assertEquals(ProjectionMath.ToolPreviewKind.REGION_WORK_AREA,
                    ProjectionMath.resolveToolPreviewKind("REGION", false, false, color));
            assertTrue(RegionDrawDraft.commitActive(a, b).ok);
            assertNull(RegionDrawDraft.getActive());
            var areas = access.getWorkAreas();
            var saved = areas.get(areas.size() - 1);
            assertTrue(saved.enabled());
            assertEquals(scope, saved.scope());
            assertTrue(saved.region().contains(a));
            assertTrue(saved.region().contains(b));
        }
        assertFalse(access.hasAnyWhitelistEntries());
        assertTrue(access.getBlacklistRegions().isEmpty());
    }

    @Test
    void areaActionsAreFixedByThePageAndOnlyWriteToTheirStartingDimension() {
        access.ensureLoadedFor("workarea_test", 0);
        for (var mode : java.util.List.of(UnifiedBindDraft.Mode.SELECT, UnifiedBindDraft.Mode.REMOVE,
                UnifiedBindDraft.Mode.RESTORE)) {
            var draft = UnifiedBindDraft.select(UnifiedBindDraft.Context.AREAS, mode, "化工线",
                    positions -> fail("Changed dimension must not reach the callback"));
            assertTrue(draft.pick(null, a).ok);
            draft.cycleWheel(120);
            assertTrue(draft.pick(null, b).ok);
            draft.setMode(UnifiedBindDraft.Mode.MB_PORTS);
            assertEquals(java.util.List.of(mode), draft.availableModes());
            assertEquals(mode, draft.mode());
            access.ensureLoadedFor("workarea_test", 1);
            assertEquals("WORLD_CHANGED", draft.commit(null).code);
            assertTrue(access.getWorkAreas().isEmpty());
            assertFalse(access.hasMachineWhitelist());
            assertFalse(access.hasAnyWhitelistEntries());
            access.ensureLoadedFor("workarea_test", 0);
        }
    }

    @Test
    void preventsSavingToAnotherWorldOrDimension() {
        access.ensureLoadedFor("workarea_test", 0);
        RegionDrawDraft draft = RegionDrawDraft.beginWorkArea("机器", AreaScope.MACHINES);
        access.ensureLoadedFor("workarea_test", 1);
        assertEquals("WORLD_CHANGED", RegionDrawDraft.commitActive(a, b).code);
        assertTrue(access.getWorkAreas().isEmpty());
        access.ensureLoadedFor("workarea_other", 0);
        assertEquals("WORLD_CHANGED", RegionDrawDraft.commitActive(a, b).code);
        assertTrue(access.getWorkAreas().isEmpty());
        assertSame(draft, RegionDrawDraft.getActive());
        RegionDrawDraft.clear();
        assertEquals("NO_DRAFT", RegionDrawDraft.commitActive(a, b).code);
    }

    @Test
    void missingCornersAndDuplicateAreasKeepTheSelectionDraftForAnotherTry() {
        access.ensureLoadedFor("workarea_test", 0);
        assertTrue(access.addWorkArea("原料箱", AreaScope.STORAGE, a, b));
        RegionDrawDraft draft = RegionDrawDraft.beginWorkArea("仓储", AreaScope.STORAGE);
        assertEquals("INVALID_REGION", RegionDrawDraft.commitActive(a, null).code);
        assertEquals("INVALID_WORK_AREA", RegionDrawDraft.commitActive(b, a).code);
        assertSame(draft, RegionDrawDraft.getActive());
        assertEquals(1, access.getWorkAreas().size());
        assertTrue(RegionDrawDraft.commitActive(a, new BlockPos3(9, 64, 1)).ok);
        assertEquals(2, access.getWorkAreas().size());
    }
}
