package com.rtsforeman.legacy.task.adapters.rts;

import com.rtsforeman.legacy.task.TaskHub;
import com.rtsforeman.legacy.workflow.WorkflowRunSource;

/** 第一阶段 TaskHub 的显式装配（直接指定类，无反射 / 无扫包）。 */
public final class RtsSources {
    private RtsSources() {}

    public static TaskHub hub() {
        return TaskHub.of(
                RtsBuildOrderSource.INSTANCE,
                RtsPowerTicketSource.INSTANCE,
                RtsMaintenanceSource.INSTANCE,
                RtsProductionQueueSource.INSTANCE,
                // 工作流不再直接是工单（常驻 flow:* 没了）；这里挂的是「工作流触发后生成的工单」。
                WorkflowRunSource.INSTANCE);
    }
}
