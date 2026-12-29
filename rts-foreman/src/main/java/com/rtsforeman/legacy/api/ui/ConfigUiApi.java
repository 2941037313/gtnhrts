package com.rtsforeman.legacy.api.ui;

import com.rtsforeman.legacy.RtsConfig;

/**
 * GTNH-RTS 运行时设置完整 UI API（修改后自动持久化至 {@code config/gtnhrts.cfg}）。
 */
public final class ConfigUiApi {
    private static final ConfigUiApi INSTANCE = new ConfigUiApi();

    public static final class RuntimeConfigSnapshot {
        public final int stationScanRadius;
        public final int clickCooldownTicks;
        public final int machineWaitTimeoutTicks;
        public final int machineStallTimeoutTicks;
        public final boolean useAe2DirectPickBlock;
        public final boolean useStructureLibAutoBuild;
        public final boolean avoidAoEToolsForDemolition;
        public final int demolitionPostBreakCooldownTicks;
        public final boolean allowPathBreakBlocks;
        public final boolean allowPathPlaceBlocks;
        public final boolean automationCamera = RtsConfig.automationCamera;
        public final boolean autoTakeoff = RtsConfig.autoTakeoff;
        public final boolean allowSprint;
        public final boolean freeLook;
        public final boolean showHud;
        public final boolean renderPath;
        public final int toolMinDurability;
        /** 仿真最高电压等级：-1 = 自动（按已绑定站点推断），0=ULV/蒸汽 … 8=UV, 9=UHV。 */
        public final int simulationMaxVoltageTier;
        /** 仿真勾选的可访问维度（默认仅 Overworld）。 */
        public final String[] simulationDimensions;

        public RuntimeConfigSnapshot(int stationScanRadius,
                                     int clickCooldownTicks,
                                     int machineWaitTimeoutTicks,
                                     int machineStallTimeoutTicks,
                                     boolean useAe2DirectPickBlock,
                                     boolean useStructureLibAutoBuild,
                                     boolean avoidAoEToolsForDemolition,
                                     int demolitionPostBreakCooldownTicks,
                                     boolean allowPathBreakBlocks,
                                     boolean allowPathPlaceBlocks,
                                     boolean allowSprint,
                                     boolean freeLook,
                                     boolean showHud,
                                     boolean renderPath,
                                     int toolMinDurability,
                                     int simulationMaxVoltageTier,
                                     String[] simulationDimensions) {
            this.stationScanRadius = stationScanRadius;
            this.clickCooldownTicks = clickCooldownTicks;
            this.machineWaitTimeoutTicks = machineWaitTimeoutTicks;
            this.machineStallTimeoutTicks = machineStallTimeoutTicks;
            this.useAe2DirectPickBlock = useAe2DirectPickBlock;
            this.useStructureLibAutoBuild = useStructureLibAutoBuild;
            this.avoidAoEToolsForDemolition = avoidAoEToolsForDemolition;
            this.demolitionPostBreakCooldownTicks = demolitionPostBreakCooldownTicks;
            this.allowPathBreakBlocks = allowPathBreakBlocks;
            this.allowPathPlaceBlocks = allowPathPlaceBlocks;
            this.allowSprint = allowSprint;
            this.freeLook = freeLook;
            this.showHud = showHud;
            this.renderPath = renderPath;
            this.toolMinDurability = toolMinDurability;
            this.simulationMaxVoltageTier = simulationMaxVoltageTier;
            this.simulationDimensions = simulationDimensions != null
                    ? simulationDimensions.clone() : new String[] { "Overworld" };
        }
    }

    private ConfigUiApi() {}

    public static ConfigUiApi get() {
        return INSTANCE;
    }

    public RuntimeConfigSnapshot getSnapshot() {
        return new RuntimeConfigSnapshot(
                RtsConfig.stationScanRadius,
                RtsConfig.clickCooldownTicks,
                RtsConfig.machineWaitTimeoutTicks,
                RtsConfig.machineStallTimeoutTicks,
                RtsConfig.useAe2DirectPickBlock,
                RtsConfig.useStructureLibAutoBuild,
                RtsConfig.avoidAoEToolsForDemolition,
                RtsConfig.demolitionPostBreakCooldownTicks,
                RtsConfig.allowPathBreakBlocks,
                RtsConfig.allowPathPlaceBlocks,
                RtsConfig.allowSprint,
                RtsConfig.freeLook,
                RtsConfig.showHud,
                RtsConfig.renderPath,
                RtsConfig.toolMinDurability,
                RtsConfig.simulationMaxVoltageTier,
                RtsConfig.simulationDimensions);
    }

    public void setStationScanRadius(int radius) {
        RtsConfig.stationScanRadius = Math.max(8, Math.min(256, radius));
        RtsConfig.save();
    }

    public void setClickCooldownTicks(int ticks) {
        RtsConfig.clickCooldownTicks = Math.max(0, Math.min(10, ticks));
        RtsConfig.save();
    }

    public void setMachineWaitTimeoutTicks(int ticks) {
        RtsConfig.machineWaitTimeoutTicks = Math.max(200, Math.min(24000, ticks));
        RtsConfig.save();
    }

    public void setMachineStallTimeoutTicks(int ticks) {
        RtsConfig.machineStallTimeoutTicks = Math.max(60, Math.min(6000, ticks));
        RtsConfig.save();
    }

    public void setUseAe2DirectPickBlock(boolean enabled) {
        RtsConfig.useAe2DirectPickBlock = enabled;
        RtsConfig.save();
    }

    public void setUseStructureLibAutoBuild(boolean enabled) {
        RtsConfig.useStructureLibAutoBuild = enabled;
        RtsConfig.save();
    }

    public void setAvoidAoEToolsForDemolition(boolean avoid) {
        RtsConfig.avoidAoEToolsForDemolition = avoid;
        RtsConfig.save();
    }

    public void setDemolitionPostBreakCooldownTicks(int ticks) {
        RtsConfig.demolitionPostBreakCooldownTicks = Math.max(0, Math.min(10, ticks));
        RtsConfig.save();
    }

    public void setAllowPathBreakBlocks(boolean allow) {
        RtsConfig.allowPathBreakBlocks = allow;
        RtsConfig.save();
    }

    public void setAllowPathPlaceBlocks(boolean allow) {
        RtsConfig.allowPathPlaceBlocks = allow;
        RtsConfig.save();
    }

    public void setAutomationCamera(boolean enabled) {
        RtsConfig.automationCamera = enabled;
        RtsConfig.save();
    }

    public void setAutoTakeoff(boolean enabled) {
        RtsConfig.autoTakeoff = enabled;
        RtsConfig.save();
    }

    public void setAllowSprint(boolean allow) {
        RtsConfig.allowSprint = allow;
        RtsConfig.save();
    }

    public void setFreeLook(boolean freeLook) {
        RtsConfig.freeLook = freeLook;
        RtsConfig.save();
    }

    public void setShowHud(boolean showHud) {
        RtsConfig.showHud = showHud;
        RtsConfig.save();
    }

    public void setRenderPath(boolean renderPath) {
        RtsConfig.renderPath = renderPath;
        RtsConfig.save();
    }

    public void setToolMinDurability(int minDurability) {
        RtsConfig.toolMinDurability = Math.max(0, Math.min(100, minDurability));
        RtsConfig.save();
    }

    /** 设置仿真最高电压等级：-1 = 自动（按已绑定站点推断），0=ULV/蒸汽 … 9=UHV。 */
    public void setSimulationMaxVoltageTier(int tier) {
        RtsConfig.simulationMaxVoltageTier = Math.max(-1, Math.min(9, tier));
        RtsConfig.save();
    }

    /** 覆盖仿真可访问维度列表（空数组 = 一个都不勾；null = 恢复默认仅主世界）。 */
    public void setSimulationDimensions(String[] dimensions) {
        RtsConfig.simulationDimensions = RtsConfig.normalizeSimulationDimensions(dimensions);
        RtsConfig.save();
    }

    /** 勾选/取消一个仿真维度；返回操作后是否处于勾选状态。 */
    public boolean toggleSimulationDimension(String dimension) {
        if (dimension == null || dimension.trim().isEmpty()) return false;
        String norm = dimension.trim().toLowerCase(java.util.Locale.ROOT).replaceAll("[\\s_-]+", "");
        java.util.List<String> next = new java.util.ArrayList<>();
        boolean present = false;
        String[] current = RtsConfig.normalizeSimulationDimensions(RtsConfig.simulationDimensions);
        for (String raw : current) {
            String key = raw.toLowerCase(java.util.Locale.ROOT).replaceAll("[\\s_-]+", "");
            if (key.equals(norm)) {
                present = true;
                continue;
            }
            next.add(raw);
        }
        if (!present) next.add(dimension.trim());
        RtsConfig.simulationDimensions = next.toArray(new String[0]);
        RtsConfig.save();
        return !present;
    }

    /** 恢复默认仿真维度（仅主世界）。 */
    public void resetSimulationDimensions() {
        RtsConfig.simulationDimensions = RtsConfig.normalizeSimulationDimensions(null);
        RtsConfig.save();
    }

    /** 勾选全部已知维度（来自 GatherableResources 的候选列表；不改变配置里未列出的自定义维度）。 */
    public void selectAllSimulationDimensions() {
        java.util.List<String> all = new java.util.ArrayList<>();
        for (com.rtsforeman.legacy.production.recipe.GatherableResources.DimensionOption option
                : com.rtsforeman.legacy.production.recipe.GatherableResources.get().dimensionChoices()) {
            if (option != null && option.name != null && !option.name.trim().isEmpty()) all.add(option.name);
        }
        RtsConfig.simulationDimensions = RtsConfig.normalizeSimulationDimensions(all.toArray(new String[0]));
        RtsConfig.save();
    }
}
