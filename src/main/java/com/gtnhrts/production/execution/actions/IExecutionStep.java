package com.gtnhrts.production.execution.actions;

import com.gtnhrts.production.execution.gui.CursorReturn;
import net.minecraft.client.Minecraft;

/**
 * 按 tick 驱动的客户端执行步骤接口（寻路走位、打开机器、放入物料、等待加工、工作台合成等）。
 */
public interface IExecutionStep {
    enum Status {
        RUNNING,
        DONE,
        FAILED
    }

    /** 直接从机器排液的步骤。取用仓库或生产线端口库存不能作为回收依据。 */
    interface FluidCollector extends IExecutionStep {
        com.gtnhrts.production.execution.ActiveMachineRun getRun();
        int drainedFluidMb(String fluidName);
    }

    Status tick(Minecraft mc);

    /** Only a step with a matching item and a way to reconcile its original transfer may resume. */
    default CursorReturn recoverCursor(Minecraft mc) { return null; }

    String getStatusText();

    default String diagnosticDetail() {
        return getClass().getSimpleName() + " " + getStatusText();
    }

    default String getFailureReason() {
        return "";
    }

    default void cancel(Minecraft mc) {}
}
