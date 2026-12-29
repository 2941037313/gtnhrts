package com.gtnhrts.task.adapters.rts;

import com.gtnhrts.building.power.PowerDemand;
import com.gtnhrts.building.power.PowerTicket;
import com.gtnhrts.task.Task;
import com.gtnhrts.task.TaskKind;
import com.gtnhrts.task.TaskState;
import com.gtnhrts.task.WorkOrder;
import com.gtnhrts.task.WorkOrderState;
import com.gtnhrts.world.BlockPos3;
import org.junit.jupiter.api.Test;

import java.util.Collections;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;

/** 第一阶段：RTS 供电工单 → 工单只读快照的映射。纯 Java，无 Minecraft 运行时。 */
class RtsPowerTicketSourceTest {
    private static final BlockPos3 SINK = new BlockPos3(2, 0, 0);

    private static PowerTicket ticket() {
        return new PowerTicket("pw-1", "sp_World", 0, null,
                Collections.singletonList(PowerDemand.fallback(SINK, "machine", 1)), SINK, 1000L);
    }

    @Test
    void planningTicketBecomesActiveWorkOrderWithPlanningTask() {
        WorkOrder wo = RtsPowerTicketSource.adapt(ticket());
        assertEquals("power", wo.template);
        assertEquals(WorkOrderState.ACTIVE, wo.state);
        Task t = wo.tasks.get(0);
        assertEquals(TaskKind.POWER, t.kind);
        assertEquals(TaskState.PLANNING, t.state);
        assertEquals("pw-1", t.refId);
    }

    @Test
    void blockedTicketIsDegradedWithBlockedTask() {
        PowerTicket t = ticket();
        t.block("NO_SOURCE", "找不到电源", 0L, 2000L);
        WorkOrder wo = RtsPowerTicketSource.adapt(t);
        assertEquals(WorkOrderState.DEGRADED, wo.state);
        assertEquals(TaskState.BLOCKED, wo.tasks.get(0).state);
        assertNotNull(wo.tasks.get(0).blockedReason);
        assertEquals("找不到电源", wo.tasks.get(0).blockedReason.text);
    }

    @Test
    void cancelledTicketMapsToCancelled() {
        PowerTicket t = ticket();
        t.cancel("用户取消", 2000L);
        WorkOrder wo = RtsPowerTicketSource.adapt(t);
        assertEquals(WorkOrderState.CANCELLED, wo.state);
        assertEquals(TaskState.CANCELLED, wo.tasks.get(0).state);
    }
}
