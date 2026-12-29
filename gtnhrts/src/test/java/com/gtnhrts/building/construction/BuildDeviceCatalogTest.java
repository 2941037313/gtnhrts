package com.gtnhrts.building.construction;

import com.gtnhrts.production.recipe.ItemKey;
import com.gtnhrts.world.StationType;
import net.minecraftforge.common.util.ForgeDirection;
import org.junit.jupiter.api.Test;

import java.util.Arrays;
import java.util.Collections;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

class BuildDeviceCatalogTest {

    @Test
    void furnaceCatalogEntryMatchesS0Contract() {
        BuildDeviceCatalog catalog = BuildDeviceCatalog.get();
        BuildDevice furnace = catalog.byId("furnace");
        assertNotNull(furnace, "S0 必须有熔炉条目");

        assertEquals("minecraft:furnace", furnace.itemKey.registryId);
        assertEquals(0, furnace.itemKey.meta);
        assertEquals("vanilla:furnace", furnace.stationType);
        assertEquals("VANILLA_FURNACE", furnace.stationKind);
        assertEquals(1, furnace.sizeX);
        assertEquals(1, furnace.sizeY);
        assertEquals(1, furnace.sizeZ);
        assertTrue(furnace.isSingleBlock());
        assertTrue(furnace.requiresSupportBelow);
        assertEquals(BuildDevice.FacingPolicy.PLAYER, furnace.facingPolicy);
        assertTrue(furnace.enabled);
        assertTrue(furnace.requiresFacing());
        assertFalse(furnace.displayName.isEmpty());
        assertFalse(furnace.buildHint.isEmpty());
        assertEquals(1, furnace.defaultCount);

        assertTrue(furnace.matchesStation(StationType.VANILLA_FURNACE, "vanilla:furnace"));
        assertTrue(furnace.matchesStation(StationType.VANILLA_FURNACE, "other:id"));
        assertTrue(furnace.matchesStation(StationType.GT_SINGLEBLOCK, "vanilla:furnace"));
        assertFalse(furnace.matchesStation(StationType.GT_SINGLEBLOCK, "gt.recipe.furnace"));
        assertFalse(furnace.matchesStation(null, null));

        assertSame(furnace, catalog.byItemRegistryId("MINECRAFT:FURNACE"));
        assertSame(furnace, catalog.byItemKey(ItemKey.of("minecraft:furnace", 0)));
        assertTrue(catalog.enabled().contains(furnace));
        assertTrue(catalog.all().contains(furnace));
        assertNull(catalog.byId("does-not-exist"));
        assertNull(catalog.byId(null));
    }

    @Test
    void enabledOnlyExposesEnabledDevicesAndUnknownItemsResolveToNull() {
        BuildDeviceCatalog catalog = BuildDeviceCatalog.get();
        for (BuildDevice device : catalog.enabled()) {
            assertTrue(device.enabled);
        }
        assertNull(catalog.byItemRegistryId("minecraft:not_a_real_item"));
        assertNull(catalog.byItemKey(null));
    }

    @Test
    void missingMachineLookupFindsTheFurnaceForVanillaFurnaceRecipes() {
        BuildDeviceCatalog catalog = BuildDeviceCatalog.get();
        BuildDevice furnace = catalog.byId("furnace");
        assertSame(furnace, catalog.forMachine("vanilla:furnace"), "missing-station gap -> build one");
        assertSame(furnace, catalog.forMachine(" VANILLA:FURNACE "));
        assertSame(catalog.byId("crafting_table"), catalog.forMachine("vanilla:crafting_table"));
        assertSame(catalog.byId("cauldron"), catalog.forMachine("gt.recipe.cauldron"));
        assertNull(catalog.forMachine("gt.recipe.macerator"), "machines without a catalog entry cannot be built yet");
        assertNull(catalog.forMachine(""));
        assertNull(catalog.forMachine(null));
    }

    @Test
    void s1SingleBlockDevicesRegisterAsTheirScannedStationTypes() {
        BuildDeviceCatalog catalog = BuildDeviceCatalog.get();
        BuildDevice table = catalog.byId("crafting_table");
        BuildDevice cauldron = catalog.byId("cauldron");
        assertNotNull(table);
        assertNotNull(cauldron);
        assertEquals("minecraft:crafting_table", table.itemKey.registryId);
        assertEquals("CRAFTING_STATION", table.stationKind);
        assertEquals("vanilla:crafting_table", table.stationType);
        assertTrue(table.matchesStation(StationType.CRAFTING_STATION, "vanilla:crafting_table"));
        assertFalse(table.matchesStation(StationType.VANILLA_FURNACE, "vanilla:furnace"));
        assertTrue(table.requiresSupportBelow);
        assertFalse(table.requiresFacing(), "a crafting table has no facing");

        assertEquals("minecraft:cauldron", cauldron.itemKey.registryId);
        assertEquals("CAULDRON", cauldron.stationKind);
        assertEquals("gt.recipe.cauldron", cauldron.stationType);
        assertTrue(cauldron.matchesStation(StationType.CAULDRON, "gt.recipe.cauldron"));
        assertTrue(cauldron.enabled);
        assertTrue(catalog.enabled().contains(table));
        assertTrue(catalog.enabled().contains(cauldron));
    }

    @Test
    void dynamicallyDiscoveredGtDevicesMatchOnlyTheirOwnRecipeMap() {
        // GtDeviceDiscovery 造出来的条目长这样：stationKind=GT_SINGLEBLOCK、stationType=配方表 unlocalizedName、tier。
        BuildDevice macerator = new BuildDevice("gt-mte-1", "Macerator", ItemKey.of("gregtech:gt.blockmachines", 1),
                "gt.recipe.macerator", StationType.GT_SINGLEBLOCK.name(), 1, 1, 1, true,
                BuildDevice.FacingPolicy.PLAYER, ForgeDirection.UNKNOWN, true, "hint", 1, 1);
        assertEquals(1, macerator.tier);
        assertTrue(macerator.matchesStation(StationType.GT_SINGLEBLOCK, "gt.recipe.macerator"));
        assertFalse(macerator.matchesStation(StationType.GT_SINGLEBLOCK, "gt.recipe.electrolyzer"),
                "all GT singleblocks share StationType.GT_SINGLEBLOCK, so the recipe map must still be matched");
        assertFalse(macerator.matchesStation(StationType.VANILLA_FURNACE, "vanilla:furnace"));
        // 静态原版设备不受 tier 过滤影响（tier=0 = 不适用）。
        assertSame(BuildDeviceCatalog.get().byId("furnace"), BuildDeviceCatalog.get().forMachine("vanilla:furnace", 3));
    }

    @Test
    void injectedMultiblockControllersAreCataloguedAndUsedOnlyAsFallback() {
        BuildDeviceCatalog catalog = BuildDeviceCatalog.get();
        BuildDevice blast = new BuildDevice("gt-multi-1", "Blast Furnace", ItemKey.of("gregtech:gt.blockmachines", 1000),
                "gt.recipe.blastfurnace", StationType.GT_MULTIBLOCK.name(), 1, 1, 1, false,
                BuildDevice.FacingPolicy.PLAYER, ForgeDirection.UNKNOWN, true, "multi", 1, 0, true, true);
        BuildDevice macerator = new BuildDevice("gt-mte-2", "Macerator", ItemKey.of("gregtech:gt.blockmachines", 2),
                "gt.recipe.macerator", StationType.GT_SINGLEBLOCK.name(), 1, 1, 1, true,
                BuildDevice.FacingPolicy.PLAYER, ForgeDirection.UNKNOWN, true, "single", 1, 2);
        try {
            catalog.setDynamicForTest(Collections.singletonList(macerator), Collections.singletonList(blast));

            assertSame(blast, catalog.byId("gt-multi-1"));
            assertSame(macerator, catalog.byId("gt-mte-2"));
            assertTrue(catalog.all().contains(blast));
            assertTrue(catalog.enabled().contains(blast));
            assertSame(blast, catalog.byItemKey(blast.itemKey));
            assertSame(blast, catalog.byItemKey(ItemKey.of("gregtech:gt.blockmachines", 1000)));
            assertEquals(0, blast.tier);
            assertTrue(blast.multiblock);
            assertTrue(blast.tierFlexible);
            assertTrue(blast.stationKind.equals(StationType.GT_MULTIBLOCK.name()));

            // 多方块只在单方块没有候选时才作为回退，并且不做 minTier 静态淘汰（tierFlexible）。
            assertSame(blast, catalog.forMachine("gt.recipe.blastfurnace", 2));
            assertSame(blast, catalog.forMachine("gt.recipe.blastfurnace", 99));
            assertSame(blast, catalog.forMachine(" GT.RECIPE.BLASTFURNACE "));
            // 单方块仍按原逻辑（够级 + 最低 tier）。
            assertSame(macerator, catalog.forMachine("gt.recipe.macerator", 2));
            assertNull(catalog.forMachine("gt.recipe.macerator", 3), "singleblock tier 2 is below minTier 3");
            // 未匹配的 machineId 仍返回 null。
            assertNull(catalog.forMachine("gt.recipe.vacuumfreezer", 1));

            // 站点匹配：多方块必须同时是 GT_MULTIBLOCK 且 machineId 相等。
            assertTrue(blast.matchesStation(StationType.GT_MULTIBLOCK, "gt.recipe.blastfurnace"));
            assertFalse(blast.matchesStation(StationType.GT_MULTIBLOCK, "gt.recipe.macerator"));
            assertFalse(blast.matchesStation(StationType.GT_SINGLEBLOCK, "gt.recipe.macerator"));
            assertTrue(blast.matchesStation(null, "gt.recipe.blastfurnace"), "kind can be absent; machineId must match");
            assertFalse(blast.matchesStation(StationType.GT_MULTIBLOCK, null));

            List<BuildDevice> candidates = catalog.forMachineCandidates("gt.recipe.blastfurnace", 2);
            assertEquals(1, candidates.size());
            assertSame(blast, candidates.get(0));
            assertEquals(0, catalog.forMachineCandidates("gt.recipe.blastfurnace", 0).size() - 1);
            assertTrue(catalog.forMachineCandidates("gt.recipe.vacuumfreezer", 1).isEmpty());
        } finally {
            catalog.setDynamicForTest(null, null);
        }
        // 注入清掉后：真实发现（无头环境为空）恢复，固定条目不受影响。
        assertNull(catalog.byId("gt-multi-1"));
        assertNotNull(catalog.byId("furnace"));
    }

    @Test
    void singleblockCandidatesSortBeforeMultiblocksSharingTheSameMachineId() {
        BuildDeviceCatalog catalog = BuildDeviceCatalog.get();
        BuildDevice single = new BuildDevice("gt-mte-fake-blast", "Blast Furnace (single)", ItemKey.of("gregtech:gt.blockmachines", 1001),
                "gt.recipe.blastfurnace", StationType.GT_SINGLEBLOCK.name(), 1, 1, 1, true,
                BuildDevice.FacingPolicy.PLAYER, ForgeDirection.UNKNOWN, true, "single", 1, 3);
        BuildDevice multi = new BuildDevice("gt-multi-fake-blast", "Blast Furnace (multi)", ItemKey.of("gregtech:gt.blockmachines", 1002),
                "gt.recipe.blastfurnace", StationType.GT_MULTIBLOCK.name(), 1, 1, 1, false,
                BuildDevice.FacingPolicy.PLAYER, ForgeDirection.UNKNOWN, true, "multi", 1, 0, true, true);
        try {
            catalog.setDynamicForTest(Collections.singletonList(single), Collections.singletonList(multi));
            assertSame(single, catalog.forMachine("gt.recipe.blastfurnace", 0), "singleblocks stay first");
            assertSame(single, catalog.forMachine("gt.recipe.blastfurnace", 3), "singleblock meets minTier 3");
            List<BuildDevice> candidates = catalog.forMachineCandidates("gt.recipe.blastfurnace", 3);
            assertEquals(Arrays.asList(single, multi), candidates, "candidates: fixed/single first, multiblocks last");
            // Even with minTier above the singleblock tier, the flexible multiblock is still offered.
            List<BuildDevice> highTier = catalog.forMachineCandidates("gt.recipe.blastfurnace", 9);
            assertEquals(1, highTier.size());
            assertSame(multi, highTier.get(0));
            assertSame(multi, catalog.forMachine("gt.recipe.blastfurnace", 9));
        } finally {
            catalog.setDynamicForTest(null, null);
        }
    }
}
