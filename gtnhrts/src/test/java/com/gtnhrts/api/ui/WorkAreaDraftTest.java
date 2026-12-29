package com.gtnhrts.api.ui;

import com.gtnhrts.building.projection.ProjectionMath;
import com.gtnhrts.ui.screen.Builder3DHud;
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
            String color = Builder3DHud.HudLogic.regionColorKindForDraft(draft.kind.name(), "blacklist");
            assertEquals(draft.previewColorKind(), color);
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
    void machineDraftsUseTheRightColorAndOnlyWriteToTheirStartingDimension() {
        access.ensureLoadedFor("workarea_test", 0);
        for (var kind : new RegionDrawDraft.TargetKind[]{RegionDrawDraft.TargetKind.MACHINE_WHITELIST,
                RegionDrawDraft.TargetKind.MACHINE_BLACKLIST}) {
            boolean allow = kind == RegionDrawDraft.TargetKind.MACHINE_WHITELIST;
            var rule = allow ? StorageAccessConfig.MachineRule.WHITELIST : StorageAccessConfig.MachineRule.BLACKLIST;
            var draft = RegionDrawDraft.beginStorageRegion(kind, "  化工线  ");
            assertEquals(allow ? "whitelist" : "blacklist", draft.previewColorKind());
            assertEquals(draft.previewColorKind(), Builder3DHud.HudLogic.regionColorKindForDraft(kind.name(), "line"));
            assertTrue(RegionDrawDraft.commitActive(a, b).ok);
            assertEquals("化工线", access.machineRegions(rule).get(0).label);
            assertEquals(rule, access.machineRule(a));
            assertEquals(rule, access.machineRule(b));
            assertTrue(access.machineMarks(rule).isEmpty());
            assertFalse(access.hasAnyWhitelistEntries());
            assertTrue(access.getBlacklistRegions().isEmpty());
        }
        RegionDrawDraft.beginStorageRegion(RegionDrawDraft.TargetKind.MACHINE_WHITELIST, "跨维度");
        access.ensureLoadedFor("workarea_test", 1);
        assertEquals("WORLD_CHANGED", RegionDrawDraft.commitActive(a, b).code);
        assertFalse(access.hasMachineWhitelist());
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
