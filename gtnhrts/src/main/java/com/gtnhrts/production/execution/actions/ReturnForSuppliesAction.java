package com.gtnhrts.production.execution.actions;

import com.gtnhrts.GtnhRtsMod;
import com.gtnhrts.client.RtsI18n;
import com.gtnhrts.navigation.NavigationEngine;
import com.gtnhrts.navigation.api.Goals;
import com.gtnhrts.world.BlockPos3;
import net.minecraft.client.Minecraft;

/** 仅负责回到供料范围。无论寻路结果如何，下一步都重新读取真实库存，不推进工序。 */
public final class ReturnForSuppliesAction implements IExecutionStep {
    private final BlockPos3 origin;
    private boolean started;
    private int ticks;

    public ReturnForSuppliesAction(BlockPos3 origin) {
        this.origin = origin;
    }

    @Override
    public Status tick(Minecraft mc) {
        NavigationEngine navigation = NavigationEngine.get();
        if (!started) {
            started = true;
            navigation.setGoalAndPath(Goals.block(origin), false, false);
        }
        if (navigation.isBusy() && ++ticks < 1200) return Status.RUNNING;
        if (navigation.getState() != NavigationEngine.State.ARRIVED) {
            GtnhRtsMod.LOG.warn("[ParallelJob] Supply return ended without arrival ({}), rechecking local stock",
                    navigation.getState());
        }
        navigation.cancel();
        return Status.DONE;
    }

    @Override
    public String getStatusText() {
        return RtsI18n.zhEn("正在返回开工地点核对库存", "Returning to recheck supplies");
    }

    @Override
    public void cancel(Minecraft mc) {
        NavigationEngine.get().cancel();
    }
}
