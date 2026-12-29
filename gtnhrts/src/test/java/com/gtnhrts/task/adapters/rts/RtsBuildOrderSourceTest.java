package com.gtnhrts.task.adapters.rts;

import com.gtnhrts.building.construction.AreaBox;
import com.gtnhrts.building.construction.BuildOrder;
import com.gtnhrts.task.Task;
import com.gtnhrts.task.TaskKind;
import com.gtnhrts.task.TaskState;
import com.gtnhrts.task.WorkOrder;
import com.gtnhrts.task.WorkOrderState;
import com.gtnhrts.world.BlockPos3;
import net.minecraftforge.common.util.ForgeDirection;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** 第一阶段：RTS 建设订单 → 工单只读快照的映射。纯 Java，无 Minecraft 运行时。 */
class RtsBuildOrderSourceTest {
    private static final AreaBox BOX = new AreaBox(10, 60, 20, 15, 70, 25);

    private static BuildOrder newOrder() {
        return BuildOrder.create("sp_test", 0, BOX, "基地", "furnace", 1, null, null);
    }

    @Test
    void queuedOrderIsReadOnlyWorkOrderWithBuildTask() {
        BuildOrder o = newOrder();
        WorkOrder wo = RtsBuildOrderSource.adapt(o);
        assertEquals("build", wo.template);
        assertEquals("rts.build", wo.source);
        assertTrue(wo.readOnly);
        assertNotNull(wo.goal);
        assertEquals(WorkOrderState.ACTIVE, wo.state);
        Task main = wo.task(wo.id + ":main");
        assertNotNull(main);
        assertEquals(TaskKind.BUILD, main.kind);
        assertEquals(TaskState.QUEUED, main.state);
        assertEquals(o.id, main.refId);
        assertTrue(main.readOnly);
    }

    @Test
    void runningOrderMapsToRunningTaskAndKeepsPhaseDetail() {
        BuildOrder o = newOrder();
        assertTrue(o.transition(BuildOrder.State.FLATTENING, "整平"));
        WorkOrder wo = RtsBuildOrderSource.adapt(o);
        Task main = wo.task(wo.id + ":main");
        assertEquals(TaskState.RUNNING, main.state);
        assertTrue(main.phase.contains("FLATTENING"));
        assertEquals(WorkOrderState.ACTIVE, wo.state);
    }

    @Test
    void powerStageFoldsPowerTaskAndMarksBuildDone() {
        BuildOrder o = newOrder();
        assertTrue(o.transition(BuildOrder.State.FLATTENING, "整平"));
        o.enterBuildStage();
        assertTrue(o.transition(BuildOrder.State.SITE_SEARCH, "选址"));
        BuildOrder.Site site = new BuildOrder.Site(new BlockPos3(12, 65, 22), ForgeDirection.NORTH);
        o.setSite(site);
        assertTrue(o.transition(BuildOrder.State.PLACING, "放置"));
        assertTrue(o.transition(BuildOrder.State.VERIFYING, "验证"));
        o.setStationPos(site.pos);
        o.markSiteBuilt(site);
        assertTrue(o.beginPowerStage("进入供电"));

        WorkOrder wo = RtsBuildOrderSource.adapt(o);
        assertEquals(2, wo.tasks.size());
        assertEquals(TaskState.DONE, wo.task(wo.id + ":main").state);
        Task power = wo.task(wo.id + ":power");
        assertNotNull(power);
        assertEquals(TaskKind.POWER, power.kind);
        assertEquals(TaskState.PLANNING, power.state);
    }

    @Test
    void cancelledOrderMapsToCancelled() {
        BuildOrder o = newOrder();
        assertTrue(o.cancel());
        WorkOrder wo = RtsBuildOrderSource.adapt(o);
        assertEquals(WorkOrderState.CANCELLED, wo.state);
        assertEquals(TaskState.CANCELLED, wo.tasks.get(0).state);
    }

    @Test
    void flattenAndRoofTemplatesUseTheirOwnKind() {
        BuildOrder flat = BuildOrder.createFlattenOnly("sp_test", 0, BOX, "基地", 62, null);
        WorkOrder flatWo = RtsBuildOrderSource.adapt(flat);
        assertEquals("flatten", flatWo.template);
        assertEquals(TaskKind.FLATTEN, flatWo.tasks.get(0).kind);

        BuildOrder roof = BuildOrder.createRoof("sp_test", 0, BOX, "基地", 68, null);
        WorkOrder roofWo = RtsBuildOrderSource.adapt(roof);
        assertEquals("roof", roofWo.template);
        assertEquals(TaskKind.ROOF, roofWo.tasks.get(0).kind);
    }
}
