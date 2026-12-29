package com.gtnhrts.production.execution.actions;

import com.gtnhrts.production.recipe.NasaTier1Layout;
import com.gtnhrts.world.BlockPos3;
import com.gtnhrts.world.StationType;
import com.gtnhrts.world.WorldStation;
import org.junit.jupiter.api.Test;

import java.util.Arrays;

import static org.junit.jupiter.api.Assertions.*;

/** 验证 NASA 桌面的格子映射、错误窗口回执和实物验收条件。 */
class NasaWorkbenchExecutionTest {
    private static int[] installedMatrixOrder() {
        int[] matrix = new int[58];
        Arrays.fill(matrix, -1);
        for (int i = 1; i <= 6; i++) matrix[i] = i;
        matrix[7] = 21;
        for (int i = 8; i <= 21; i++) matrix[i] = i - 1;
        return matrix;
    }

    /** 验证 21 号可选箱子槽插入容器第 7 号物理位置时，逻辑矩阵索引仍能精确映射到正确的整流罩与箭身点击槽位。 */
    @Test void optionalCargoIsNotTheNoseConeClickSlot() {
        int[] order = NasaWindowPolicy.byMatrixIndex(installedMatrixOrder(), NasaTier1Layout.INPUT_SLOTS);
        assertNotNull(order);
        assertEquals(7, order[21]);
        assertEquals(8, order[7]);
        assertEquals(21, order[20]);
        assertEquals(1, order[1]);
    }

    /** 验证缺失、重复或越界的矩阵槽位索引均会被拒绝，避免错位投料。 */
    @Test void rejectsMissingDuplicateAndUnknownMatrixIndices() {
        for (int broken : new int[] {-1, 0, 2, 22}) {
            int[] layout = installedMatrixOrder();
            layout[1] = broken;
            assertNull(NasaWindowPolicy.byMatrixIndex(layout, 21));
        }
    }

    /** 验证点击事务回执严格绑定连接实例、windowId 与 actionNumber，绝不误认旧点击、跨窗口或他人连接的确认包。 */
    @Test void doesNotAcceptAStaleForeignOrUnrelatedClick() {
        Object conn = new Object();
        NasaClickReceipt t = NasaClickReceipt.begin(conn, 2, 0, 0, 1);
        try {
            NasaClickReceipt.confirmed(conn, 2, (short)17, true);
            NasaClickReceipt.sent(conn, 2, 0, 1, 1, (short)17);
            NasaClickReceipt.confirmed(conn, 2, (short)17, true);
            assertEquals(0, t.result());
            NasaClickReceipt.sent(conn, 2, 0, 0, 1, (short)18);
            NasaClickReceipt.confirmed(new Object(), 2, (short)18, true);
            NasaClickReceipt.confirmed(conn, 3, (short)18, true);
            NasaClickReceipt.confirmed(conn, 2, (short)17, true);
            assertEquals(0, t.result());
            NasaClickReceipt.confirmed(conn, 2, (short)18, false);
            NasaClickReceipt.confirmed(conn, 2, (short)18, true);
            assertEquals(-1, t.result());
        } finally { t.clear(); }
    }

    /** 验证单批火箭完成判定同时要求服务端肯定回执、背包成品精确净增、矩阵清空以及鼠标光标无残留。 */
    @Test void requiresPositiveServerReceiptAndExactInventoryGainAndConsumption() {
        Object conn = new Object();
        NasaClickReceipt t = NasaClickReceipt.begin(conn, 37, 0, 0, 1);
        try {
            NasaClickReceipt.sent(conn, 37, 0, 0, 1, Short.MIN_VALUE);
            assertFalse(NasaWindowPolicy.finishedBatch(t.result() == 1, 2, 3, 1, true, true));
            NasaClickReceipt.confirmed(conn, 37, Short.MIN_VALUE, true);
            assertFalse(NasaWindowPolicy.finishedBatch(true, 2, 2, 1, true, true));
            assertFalse(NasaWindowPolicy.finishedBatch(true, 2, 4, 1, true, true));
            assertFalse(NasaWindowPolicy.finishedBatch(true, 2, 3, 1, false, true));
            assertFalse(NasaWindowPolicy.finishedBatch(true, 2, 3, 1, true, false));
            assertTrue(NasaWindowPolicy.finishedBatch(t.result() == 1, 2, 3, 1, true, true));
        } finally { t.clear(); }
    }

    /** 验证普通 3x3 工作台站点与 NASA 一级火箭工作台站点在机器类型匹配上严格双向隔离。 */
    @Test void regularWorkbenchCannotStandInForNasa() {
        BlockPos3 p = new BlockPos3(377,4,-279);
        WorldStation nasa = new WorldStation(p, StationType.NASA_T1_WORKBENCH, NasaTier1Layout.MACHINE_ID, "NASA", 0,-1,-1);
        assertTrue(nasa.supportsMachine(NasaTier1Layout.MACHINE_ID, 0));
        assertFalse(nasa.supportsMachine("vanilla:crafting_table", 0));
        assertFalse(WorldStation.craftingStation(p,"bench").supportsMachine(NasaTier1Layout.MACHINE_ID, 0));
    }
}
