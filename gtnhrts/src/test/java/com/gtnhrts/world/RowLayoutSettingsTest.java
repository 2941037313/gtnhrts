package com.gtnhrts.world;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.File;

import static org.junit.jupiter.api.Assertions.assertEquals;

/** 排式布局设备型号设置（供能设备 / 线缆 / 蒸汽管 / 排气孔 / 临时支撑块）：有默认、可改、持久化。 */
class RowLayoutSettingsTest {
    @TempDir
    File dir;

    @Test
    void defaultsAreEmptyExceptSupport() {
        StorageAccessConfig cfg = StorageAccessConfig.createIsolatedForTest(new File(dir, "fresh.properties"));
        assertEquals("", cfg.getRowSupplyItem());
        assertEquals("", cfg.getRowCableItem());
        assertEquals("", cfg.getRowSteamPipeItem());
        assertEquals("", cfg.getRowSteamVentItem());
        assertEquals("minecraft:cobblestone", cfg.getRowSupportItem());
    }

    @Test
    void settingsSurviveReload() {
        File f = new File(dir, "row.properties");
        StorageAccessConfig cfg = StorageAccessConfig.createIsolatedForTest(f);
        cfg.setRowLayoutItems("gregtech:gt.blockmachines@170", "gregtech:gt.cable@1",
                "gregtech:gt.pipe@1", "gregtech:gt.vent@0", "minecraft:stone");

        StorageAccessConfig reloaded = StorageAccessConfig.createIsolatedForTest(f);
        assertEquals("gregtech:gt.blockmachines@170", reloaded.getRowSupplyItem());
        assertEquals("gregtech:gt.cable@1", reloaded.getRowCableItem());
        assertEquals("gregtech:gt.pipe@1", reloaded.getRowSteamPipeItem());
        assertEquals("gregtech:gt.vent@0", reloaded.getRowSteamVentItem());
        assertEquals("minecraft:stone", reloaded.getRowSupportItem());
    }

    @Test
    void nullLeavesFieldUnchangedAndEmptyClears() {
        File f = new File(dir, "row2.properties");
        StorageAccessConfig cfg = StorageAccessConfig.createIsolatedForTest(f);
        cfg.setRowLayoutItems("a:b@1", "c:d@2", null, null, null);
        cfg.setRowLayoutItems(null, "", null, null, null);
        assertEquals("a:b@1", cfg.getRowSupplyItem());
        assertEquals("", cfg.getRowCableItem());
        assertEquals("minecraft:cobblestone", cfg.getRowSupportItem(), "空 support 不允许 → 保持默认");
    }
}
