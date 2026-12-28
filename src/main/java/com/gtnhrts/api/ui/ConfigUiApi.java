package com.gtnhrts.api.ui;

import com.gtnhrts.RtsConfig;
import com.gtnhrts.navigation.FlightSafety;
import com.gtnhrts.navigation.MovementStrategy;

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
        public final MovementStrategy movementStrategy = RtsConfig.movementStrategy;
        public final FlightSafety flightSafety = RtsConfig.flightSafety;
        public final boolean autoTakeoff = movementStrategy.canTakeOff();
        public final boolean autoSleepAtNight = RtsConfig.autoSleepAtNight;
        public final boolean allowSprint;
        public final boolean freeLook;
        public final boolean showHud;
        public final boolean renderPath;
        public final int toolMinDurability;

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
                                     int toolMinDurability) {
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
                RtsConfig.toolMinDurability);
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
        setMovementStrategy(enabled ? MovementStrategy.SMART : MovementStrategy.WALK);
    }

    public void setMovementStrategy(MovementStrategy strategy) {
        RtsConfig.movementStrategy = java.util.Objects.requireNonNull(strategy);
        RtsConfig.save();
    }

    public void setFlightSafety(FlightSafety safety) {
        RtsConfig.flightSafety = java.util.Objects.requireNonNull(safety);
        RtsConfig.save();
    }

    public void setAutoSleepAtNight(boolean enabled) {
        RtsConfig.autoSleepAtNight = enabled;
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
}
