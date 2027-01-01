package com.gtnhrts.production.execution.actions;

import com.gtnhrts.interaction.click.CursorReturn;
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

    /** 仅在尚未动料、没有在途交互且允许撤销派发时返回。 */
    enum PreLoadFailure { NO_PATH, MACHINE, UNREAD }
    default PreLoadFailure preLoadFailure() { return null; }

    /** 直接从机器排液的步骤。取用仓库或生产线端口库存不能作为回收依据。 */
    interface FluidCollector extends IExecutionStep {
        com.gtnhrts.production.execution.ActiveMachineRun getRun();
        int drainedFluidMb(String fluidName);
    }

    Status tick(Minecraft mc);

    /** 尚未发出开窗请求，可以先腾格再继续本次访问。 */
    default boolean needsEmptySlotForCover() { return false; }

    /** 只核对当前动作，不在恢复入口补发点击。返回 true 后下一刻再按实物继续。 */
    default boolean reconcileRejected(Minecraft mc) { return false; }
    default boolean reopenLostOutput(Minecraft mc) { return false; }
    default boolean tryAcceptBeforeWindowLoss(Minecraft mc) { return false; }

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
