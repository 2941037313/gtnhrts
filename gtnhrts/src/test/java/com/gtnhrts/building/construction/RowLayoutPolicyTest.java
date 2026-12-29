package com.gtnhrts.building.construction;

import com.gtnhrts.world.BlockPos3;
import net.minecraftforge.common.util.ForgeDirection;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.Collection;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** 排式布局策略注册表：8 台/排只是 GT 单方块的策略；其它设备族不套用，要单独登记。 */
class RowLayoutPolicyTest {

    @BeforeEach
    void reset() {
        RowLayoutPolicies.resetToDefaults();
    }

    @AfterEach
    void cleanup() {
        RowLayoutPolicies.resetToDefaults();
    }

    private static BuildDevice gtSingleblock() {
        for (BuildDevice d : BuildDeviceCatalog.get().enabled()) {
            if (!d.multiblock && "GT_SINGLEBLOCK".equals(d.stationKind)) return d;
        }
        // 无头测试目录里没有 GT 设备：造一个同 stationKind 的设备即可（策略只看 stationKind）。
        return new BuildDevice("gt.test.device", "测试 GT 单方块",
                com.gtnhrts.production.recipe.ItemKey.of("gt:testdevice"), "gt.machine", "GT_SINGLEBLOCK",
                1, 1, 1, true, null, net.minecraftforge.common.util.ForgeDirection.UNKNOWN, true, "", 1);
    }

    @Test
    void vanillaFurnaceIsNotClaimedByTheGtPolicy() {
        BuildDevice furnace = BuildDeviceCatalog.get().byId("furnace");
        assertNotNull(furnace);
        assertNull(RowLayoutPolicies.forDevice(furnace),
                "vanilla furnace must not silently use the GT singleblock 8-per-row policy");
        assertFalse(new GtSingleBlockRowPolicy().matches(furnace));
    }

    @Test
    void gtSingleblockDeviceGetsTheGtPolicyWithRowMaxEight() {
        BuildDevice gt = gtSingleblock();
        assertNotNull(gt, "gt singleblock test device");
        RowLayoutPolicy p = RowLayoutPolicies.forDevice(gt);
        assertNotNull(p);
        assertEquals(GtSingleBlockRowPolicy.ID, p.id());
        assertTrue(p.matches(gt));
        assertEquals(8, new GtSingleBlockRowPolicy().rowMax());
        assertEquals(GtSingleBlockRowPolicy.ID, RowLayoutPolicies.byId(GtSingleBlockRowPolicy.ID).id());
    }

    @Test
    void customFamilyPolicyCanBeRegisteredAndPlanned() {
        build();
        RowLayoutPolicy custom = new RowLayoutPolicy() {
            @Override public String id() { return "test.vanilla_furnace"; }
            @Override public boolean matches(BuildDevice d) { return d != null && "furnace".equals(d.id); }
            @Override public RowLayoutPlanner.Plan plan(AreaBox box, int machineY, BuildDevice device, int count,
                                                        ForgeDirection facing, BuildWorldView view,
                                                        Collection<BlockPos3> obstacles) {
                // 自定义：每排 2 台（示例）—— 策略自己定几何
                return RowLayoutPlanner.plan(box, machineY, device, count, facing, view, obstacles, 2);
            }
        };
        RowLayoutPolicies.register(custom);
        BuildDevice furnace = BuildDeviceCatalog.get().byId("furnace");
        assertNotNull(RowLayoutPolicies.forDevice(furnace));
        assertEquals("test.vanilla_furnace", RowLayoutPolicies.forDevice(furnace).id());

        TestBuildWorld w = new TestBuildWorld();
        w.floor(0, 12, 0, 30, 64);
        RowLayoutPlanner.Plan p = RowLayoutPolicies.forDevice(furnace).plan(
                new AreaBox(0, 60, 0, 12, 75, 30), 66, furnace, 5, ForgeDirection.SOUTH, w, List.of());
        assertTrue(p.success(), p.failureReason);
        assertEquals(3, p.rows.size(), "5 台按 2 台/排 → 3 排（自定义策略生效）");
        assertEquals(2, p.rows.get(0).machines.size());
    }

    private static void build() {
        // 仅占位：确保 catalog 已初始化（build() 名称保留给可读性）
        BuildDeviceCatalog.get();
    }
}
