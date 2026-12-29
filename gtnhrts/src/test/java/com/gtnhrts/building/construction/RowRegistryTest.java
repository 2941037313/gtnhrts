package com.gtnhrts.building.construction;

import com.gtnhrts.world.BlockPos3;
import net.minecraftforge.common.util.ForgeDirection;
import org.junit.jupiter.api.Test;

import java.io.File;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** 工作排注册表（SQLite）：登记一排 → 重新打开库仍能查到格子 / 状态。 */
class RowRegistryTest {

    private static RowLayoutPlanner.Plan plan() {
        TestBuildWorld w = new TestBuildWorld();
        w.floor(0, 12, 0, 20, 64);
        return RowLayoutPlanner.plan(new AreaBox(0, 60, 0, 12, 75, 20), 66,
                BuildDeviceCatalog.get().byId("furnace"), 9, ForgeDirection.SOUTH, w);
    }

    @Test
    void registersRowCellsAndSurvivesReopen() throws Exception {
        RowLayoutPlanner.Plan p = plan();
        assertTrue(p.success(), p.failureReason);
        File db = File.createTempFile("gtnhrts-rows", ".sqlite");
        assertTrue(db.delete() || db.length() == 0);
        try (RowRegistry reg = new RowRegistry(db)) {
            String id1 = reg.register("w1", 0, "工作区", 0, 0, 12, 20, "SOUTH", 66, 0, "furnace",
                    p.rows.get(0), "order-1");
            String id2 = reg.register("w1", 0, "工作区", 0, 0, 12, 20, "SOUTH", 66, 0, "furnace",
                    p.rows.get(1), "order-2");
            reg.register("w2", -1, "别的世界", 0, 0, 12, 20, "SOUTH", 66, 0, "furnace", p.rows.get(0), "");
            assertNotNull(id1);
            assertNotNull(id2);
            RowRegistry.RowRecord r = reg.get(id1);
            assertEquals("PLANNED", r.status);
            assertEquals("SOUTH", r.facing);
            assertEquals(66, r.machineY);
            assertEquals(8, r.machines.size());
            assertEquals(8, r.lines.size());
            assertNotNull(r.supply);
            assertEquals(1, r.machines.get(0)[2]); // z = 1
            assertTrue(reg.updateStatus(id1, RowRegistry.STATUS_BUILDING));
            assertEquals(RowRegistry.STATUS_BUILDING, reg.get(id1).status);
        }
        try (RowRegistry again = new RowRegistry(db)) {
            List<RowRegistry.RowRecord> rows = again.list("w1", 0);
            assertEquals(2, rows.size());
            assertEquals(8, rows.get(0).machines.size());
            assertEquals(1, rows.get(1).machines.size());
            assertEquals(RowRegistry.STATUS_BUILDING, rows.get(0).status);
            assertEquals(1, again.list("w2", -1).size());
            assertEquals(0, again.list("w1", -1).size());
        }
        db.delete();
    }

    @Test
    void rowRegistrySharesTheUnifiedRtsDatabaseConnection() throws Exception {
        File db = File.createTempFile("gtnhrts-rows-shared", ".sqlite");
        assertTrue(db.delete() || db.length() == 0);
        try (com.gtnhrts.storage.RtsDatabase database = com.gtnhrts.storage.RtsDatabase.open(db)) {
            RowRegistry reg = new RowRegistry(database.connection());
            RowLayoutPlanner.Plan p = plan();
            String id = reg.register("w1", 0, "工作区", 0, 0, 12, 20, "SOUTH", 66, 0, "furnace",
                    p.rows.get(0), "");
            assertEquals(1, reg.list("w1", 0).size());
            assertEquals(id, reg.list("w1", 0).get(0).id);
            // 同一个连接/同一个库：RtsDatabase 的 schema 版本表也能看到
            assertTrue(database.schemaVersion() >= 1);
        }
        db.delete();
    }

    @Test
    void slotsCanBeReservedReusedAndReleased() throws Exception {
        RowLayoutPlanner.Plan p = plan();
        File db = File.createTempFile("gtnhrts-row-slots", ".sqlite");
        assertTrue(db.delete() || db.length() == 0);
        try (RowRegistry reg = new RowRegistry(db)) {
            String id = reg.register("w1", 0, "工作区", 0, 0, 12, 20, "SOUTH", 66, 0, "furnace",
                    "gt.singleblock", "EAST", p.rows.get(0), "order-1");
            RowRegistry.RowRecord r = reg.get(id);
            assertEquals("gt.singleblock", r.policyId);
            assertEquals("EAST", r.lineDir);
            assertEquals(8, r.slots.size());
            for (RowRegistry.Slot s : r.slots) assertEquals(RowRegistry.SLOT_FREE, s.state);

            List<RowRegistry.Slot> got = reg.reserveSlots(id, "order-1", 2, "furnace");
            assertEquals(2, got.size());
            assertEquals(0, got.get(0).index);
            assertEquals(1, got.get(1).index);
            r = reg.get(id);
            assertEquals("order-1", r.slots.get(0).orderId);
            assertEquals("furnace", r.slots.get(0).deviceId);
            assertEquals(RowRegistry.SLOT_RESERVED, r.slots.get(0).state);
            assertEquals(RowRegistry.SLOT_FREE, r.slots.get(2).state);

            // 另一张工单续用：只占一个指定的空槽
            assertTrue(reg.reserveSlot(id, 3, "order-2", "steam-macerator"));
            assertEquals("order-2", reg.get(id).slots.get(3).orderId);
            assertEquals("steam-macerator", reg.get(id).slots.get(3).deviceId);
            // 同一个槽不能再被别人的预留抢走
            assertTrue(!reg.reserveSlot(id, 3, "order-3"));

            // 同区/同设备/同朝向/同 machineY 的排能续位
            RowRegistry.RowRecord reusable = reg.findReusableRow("w1", 0, "工作区", "SOUTH", 66, "furnace");
            assertNotNull(reusable);
            assertEquals(id, reusable.id);
            // 设备不同/朝向不同/高度不同 → 不能同排
            assertNull(reg.findReusableRow("w1", 0, "工作区", "SOUTH", 66, "maceration_tower"));
            assertNull(reg.findReusableRow("w1", 0, "工作区", "NORTH", 66, "furnace"));
            assertNull(reg.findReusableRow("w1", 0, "工作区", "SOUTH", 67, "furnace"));

            // 工单失败/取消 → 它的预留退回 FREE（已建成的不动）
            assertEquals(2, reg.releaseSlotsForOrder("order-1"));
            r = reg.get(id);
            assertEquals(RowRegistry.SLOT_FREE, r.slots.get(0).state);
            assertEquals(RowRegistry.SLOT_FREE, r.slots.get(1).state);
            assertNull(r.slots.get(0).deviceId);
            assertEquals("order-2", r.slots.get(3).orderId);

            // 槽的机器放好了 → BUILT（不再当空槽）
            assertTrue(reg.setSlotState(id, 3, RowRegistry.SLOT_BUILT));
            assertTrue(reg.reserveSlot(id, 3, "order-4") == false);
            assertEquals(RowRegistry.SLOT_BUILT, reg.get(id).slots.get(3).state);
        }
        db.delete();
    }
}
