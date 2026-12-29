package com.gtnhrts.building.construction;

import com.gtnhrts.world.BlockPos3;
import com.gtnhrts.world.PassiveBlacklistStore;
import com.gtnhrts.world.StorageAccessConfig;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 仅覆盖无头可测的纯辅助逻辑；{@link BuildOrderManager} 的 tick/投影/拆除/站点确认依赖 Minecraft 客户端运行时，
 * 由实机验证（见 build-s0-report.md）。
 */
class BuildOrderManagerTest {

    private static StorageAccessConfig.WorkArea area(StorageAccessConfig.AreaScope scope, boolean enabled) {
        return new StorageAccessConfig.WorkArea(
                new PassiveBlacklistStore.Region("基地", 0, 60, 0, 9, 70, 9), scope, enabled);
    }

    @Test
    void onlyEnabledMachineCapableAreasAreEligible() {
        assertTrue(BuildOrderManager.isMachineArea(area(StorageAccessConfig.AreaScope.MACHINES, true)));
        assertTrue(BuildOrderManager.isMachineArea(area(StorageAccessConfig.AreaScope.BOTH, true)));
        assertFalse(BuildOrderManager.isMachineArea(area(StorageAccessConfig.AreaScope.STORAGE, true)));
        assertFalse(BuildOrderManager.isMachineArea(area(StorageAccessConfig.AreaScope.MACHINES, false)));
        assertFalse(BuildOrderManager.isMachineArea(area(StorageAccessConfig.AreaScope.BOTH, false)));
        assertFalse(BuildOrderManager.isMachineArea(null));
    }

    @Test
    void projectionGroupLabelsAreStableAndOrderScoped() {
        BuildOrder order = BuildOrder.create("sp_test", 0, new AreaBox(0, 60, 0, 9, 70, 9), "基地",
                "furnace", 1, null, null);
        String deviceLabel = BuildOrderManager.deviceGroupLabel(order);
        String fillLabel = BuildOrderManager.fillGroupLabel(order);
        assertTrue(deviceLabel.startsWith("建设:furnace:"), deviceLabel);
        assertTrue(fillLabel.startsWith("建设整平:"), fillLabel);
        assertTrue(deviceLabel.endsWith(order.id.substring(0, 8)));
        assertFalse(deviceLabel.equals(fillLabel));
        assertEquals(deviceLabel, BuildOrderManager.deviceGroupLabel(order), "同一订单的标签必须稳定");
        assertFalse(deviceLabel.equals("建设:furnace:"), "短 id 不能为空");

        BuildOrder other = BuildOrder.create("sp_test", 0, new AreaBox(0, 60, 0, 9, 70, 9), "基地",
                "furnace", 1, null, null);
        assertFalse(deviceLabel.equals(BuildOrderManager.deviceGroupLabel(other)), "不同订单的标签必须区分");
        assertNotNull(other.id);
        assertFalse(other.id.equals(order.id));
    }

    @Test
    void areaBoxNormalizesAndContains() {
        AreaBox box = new AreaBox(9, 70, 9, 0, 60, 0);
        assertEquals(0, box.minX);
        assertEquals(60, box.minY);
        assertEquals(0, box.minZ);
        assertEquals(9, box.maxX);
        assertEquals(70, box.maxY);
        assertEquals(9, box.maxZ);
        assertEquals(10, box.width());
        assertEquals(11, box.height());
        assertEquals(10, box.depth());
        assertEquals(100, box.columnCount());
        assertTrue(box.contains(new BlockPos3(0, 60, 0)));
        assertTrue(box.contains(new BlockPos3(9, 70, 9)));
        assertFalse(box.contains(new BlockPos3(10, 70, 9)));
        assertFalse(box.contains(new BlockPos3(0, 59, 0)));
        assertFalse(box.contains((BlockPos3) null));
        assertTrue(box.containsXZ(4, 4));
        assertFalse(box.containsY(71));
        assertEquals(4, box.centerX());
        assertEquals(4, box.centerZ());
        assertEquals(new BlockPos3(4, 65, 4), box.center());
        assertEquals(new AreaBox(0, 60, 0, 9, 70, 9), box);
        assertEquals(new AreaBox(0, 60, 0, 9, 70, 9).hashCode(), box.hashCode());
        assertEquals(box, AreaBox.of(new BlockPos3(0, 60, 0), new BlockPos3(9, 70, 9)));
        assertNull(AreaBox.of((PassiveBlacklistStore.Region) null));
        AreaBox fromRegion = AreaBox.of(new PassiveBlacklistStore.Region("x", 9, 70, 9, 0, 60, 0));
        assertEquals(box, fromRegion);
        assertTrue(box.describe().contains("0,60,0"));
    }

    @Test
    void catalogDeviceIdsUsedByOrdersAreResolvable() {
        for (BuildDevice device : BuildDeviceCatalog.get().enabled()) {
            assertEquals(device, BuildDeviceCatalog.get().byId(device.id));
            BuildOrder order = BuildOrder.create("sp_test", 0, new AreaBox(0, 60, 0, 9, 70, 9), "基地",
                    device.id, 1, null, null);
            assertFalse(order.isFlattenOnly());
            assertNotNull(BuildOrderManager.deviceGroupLabel(order));
        }
        BuildOrder flattenOnly = BuildOrder.createFlattenOnly("sp_test", 0, new AreaBox(0, 60, 0, 9, 70, 9), "基地", null, null);
        assertTrue(flattenOnly.isFlattenOnly());
    }
}
