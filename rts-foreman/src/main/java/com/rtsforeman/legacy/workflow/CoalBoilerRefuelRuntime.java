package com.rtsforeman.legacy.workflow;

import cpw.mods.fml.common.eventhandler.SubscribeEvent;
import cpw.mods.fml.common.gameevent.TickEvent;
import net.minecraftforge.event.world.BlockEvent;

/**
 * @deprecated 第一版写死的燃煤锅炉补煤 Runtime，已删除所有逻辑，仅作为热部署时
 * 卸载旧监听器的空壳保留；新逻辑是配置驱动的 {@link WorkflowRuntime}。
 */
@Deprecated
public final class CoalBoilerRefuelRuntime {
    private static final CoalBoilerRefuelRuntime INSTANCE = new CoalBoilerRefuelRuntime();

    public static CoalBoilerRefuelRuntime get() {
        return INSTANCE;
    }

    public static void ensureRegistered() {
        // 由 TaskManager.onClientTick 迁移到 WorkflowRuntime.ensureRegistered()
    }

    private CoalBoilerRefuelRuntime() {}

    @SubscribeEvent
    public void onBlockPlace(BlockEvent.PlaceEvent event) {
        // 旧硬编码入口：停用。规则配置驱动的入口见 WorkflowRuntime.onBlockPlace。
    }

    @SubscribeEvent
    public void onClientTick(TickEvent.ClientTickEvent event) {
        // 旧硬编码入口：停用。
    }
}
