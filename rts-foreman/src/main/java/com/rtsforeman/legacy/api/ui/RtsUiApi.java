package com.rtsforeman.legacy.api.ui;

import com.rtsforeman.legacy.Tags;
import com.rtsforeman.legacy.ai.AiAgentController;
import com.rtsforeman.legacy.building.projection.DemolitionManager;
import com.rtsforeman.legacy.building.projection.ProjectionManager;
import com.rtsforeman.legacy.client.RtsI18n;
import com.rtsforeman.legacy.compat.UnifiedStorageBridge;
import com.rtsforeman.legacy.features.bees.BeeBreedingAutoController;
import com.rtsforeman.legacy.features.crops.CropsNhAutoController;
import com.rtsforeman.legacy.features.mining.MiningManager;
import com.rtsforeman.legacy.features.thaumcraft.Tc4ResearchAutoController;
import com.rtsforeman.legacy.production.execution.ProductionJob;
import com.rtsforeman.legacy.production.execution.TaskManager;
import com.rtsforeman.legacy.production.lines.ProductionLineStore;
import com.rtsforeman.legacy.world.BlockPos3;
import com.rtsforeman.legacy.world.StationRegistry;
import com.rtsforeman.legacy.world.StorageAccessConfig;
import net.minecraft.client.Minecraft;

/**
 * GTNH-RTS 主控 UI API 总入口（100% 纯客户端实现，零聊天指令绑定）。
 *
 * <p>可从自定义 Minecraft GUI / ModularUI / 悬浮界面直接清晰地调用任意子系统：</p>
 * <ul>
 *   <li>{@link #ai()} — AI 对话、响应式监听器、服务商预设、API 配置、连通性测试、本地 HTTP 服务与 26 个工具</li>
 *   <li>{@link #crafting()} — 物品搜索、库存查询、合成规划/执行、队列、配方固定、工作站与机器清理</li>
 *   <li>{@link #storage()} — 可调箱子读取半径、BLACKLIST/WHITELIST/HYBRID 过滤与被动产线保护黑名单</li>
 *   <li>{@link #projection()} — RTS 虚影投影、AE2 直接 PickBlock 与 StructureLib 全息多方块自动建造</li>
 *   <li>{@link #demolition()} — 基于 WailaHarvestability 工具匹配的精准 1x1 拆除队列</li>
 *   <li>{@link #crops()} — CropsNH 突变规划器、自动农田建造、双层底块狙击与属性育种升级</li>
 *   <li>{@link #bees()} — Forestry/Gendustry 自动蜜蜂培育</li>
 *   <li>{@link #tc4()} — Thaumcraft 4 研究台自动解谜器</li>
 *   <li>{@link #oresim()} — 种子管理、矿脉/石油预测、ESP 透视配置与自动挖矿</li>
 *   <li>{@link #lines()} — 黑盒产线、被动产线与单机代理生产线</li>
 *   <li>{@link #tinkers()} — Tinkers' Construct 自定义工具与冶炼炉自动化</li>
 *   <li>{@link #world()} — 玩家坐标、准星目标、自动寻路行走、扳手连接与 RTS 视角切换</li>
 *   <li>{@link #config()} — 持久化至 {@code config/gtnhrts.cfg} 的运行时模组配置</li>
 * </ul>
 */
public final class RtsUiApi {
    private static final RtsUiApi INSTANCE = new RtsUiApi();

    public static final class GlobalStatusSnapshot {
        public final boolean inWorld;
        public final BlockPos3 playerPos;
        public final int dimensionId;
        public final boolean autoActive;
        public final String activeJobSummary;
        public final String lastNotice;
        public final boolean hasAe2WirelessTerminal;
        public final int stationCount;
        public final int readableStorageCount;
        public final String storageConfigSummary;
        public final int queuedProjections;
        public final int queuedDemolitions;
        public final boolean hasRecoverableJob;
        public final String recoverableSummary;
        public final boolean cropsActive;
        public final String cropsStatus;
        public final boolean beesActive;
        public final String beesStatus;
        public final boolean tc4Busy;
        public final boolean oreSimHasSeed;
        public final boolean oreMinerActive;
        public final int productionLineCount;
        public final boolean aiBusy;
        public final String aiActivePhase;
        public final boolean aiLocalServerRunning;
        public final int aiLocalServerPort;

        public GlobalStatusSnapshot(boolean inWorld,
                                    BlockPos3 playerPos,
                                    int dimensionId,
                                    boolean autoActive,
                                    String activeJobSummary,
                                    String lastNotice,
                                    boolean hasAe2WirelessTerminal,
                                    int stationCount,
                                    int readableStorageCount,
                                    String storageConfigSummary,
                                    int queuedProjections,
                                    int queuedDemolitions,
                                    boolean hasRecoverableJob,
                                    String recoverableSummary,
                                    boolean cropsActive,
                                    String cropsStatus,
                                    boolean beesActive,
                                    String beesStatus,
                                    boolean tc4Busy,
                                    boolean oreSimHasSeed,
                                    boolean oreMinerActive,
                                    int productionLineCount,
                                    boolean aiBusy,
                                    String aiActivePhase,
                                    boolean aiLocalServerRunning,
                                    int aiLocalServerPort) {
            this.inWorld = inWorld;
            this.playerPos = playerPos;
            this.dimensionId = dimensionId;
            this.autoActive = autoActive;
            this.activeJobSummary = activeJobSummary != null ? activeJobSummary : "";
            this.lastNotice = lastNotice != null ? lastNotice : "";
            this.hasAe2WirelessTerminal = hasAe2WirelessTerminal;
            this.stationCount = stationCount;
            this.readableStorageCount = readableStorageCount;
            this.storageConfigSummary = storageConfigSummary != null ? storageConfigSummary : "";
            this.queuedProjections = queuedProjections;
            this.queuedDemolitions = queuedDemolitions;
            this.hasRecoverableJob = hasRecoverableJob;
            this.recoverableSummary = recoverableSummary != null ? recoverableSummary : "";
            this.cropsActive = cropsActive;
            this.cropsStatus = cropsStatus != null ? cropsStatus : "";
            this.beesActive = beesActive;
            this.beesStatus = beesStatus != null ? beesStatus : "";
            this.tc4Busy = tc4Busy;
            this.oreSimHasSeed = oreSimHasSeed;
            this.oreMinerActive = oreMinerActive;
            this.productionLineCount = productionLineCount;
            this.aiBusy = aiBusy;
            this.aiActivePhase = aiActivePhase != null ? aiActivePhase : "";
            this.aiLocalServerRunning = aiLocalServerRunning;
            this.aiLocalServerPort = aiLocalServerPort;
        }
    }

    private RtsUiApi() {}

    public static RtsUiApi get() {
        return INSTANCE;
    }

    // =========================================================================
    // 子系统访问入口
    // =========================================================================

    public static AiUiApi ai() {
        return AiUiApi.get();
    }

    public static CraftingUiApi crafting() {
        return CraftingUiApi.get();
    }

    /** 自动合成「仿真求解」的主动求解/结果/下单状态机（与现有预览、pin、历史流程隔离）。 */
    public static SimulationUiApi simulation() {
        return SimulationUiApi.get();
    }

    public static StorageUiApi storage() {
        return StorageUiApi.get();
    }

    public static ProjectionUiApi projection() {
        return ProjectionUiApi.get();
    }

    public static DemolitionUiApi demolition() {
        return DemolitionUiApi.get();
    }

    public static CropsUiApi crops() {
        return CropsUiApi.get();
    }

    public static BeesUiApi bees() {
        return BeesUiApi.get();
    }

    public static Tc4UiApi tc4() {
        return Tc4UiApi.get();
    }

    public static OreSimUiApi oresim() {
        return OreSimUiApi.get();
    }

    public static ProductionLineUiApi lines() {
        return ProductionLineUiApi.get();
    }

    public static TinkersUiApi tinkers() {
        return TinkersUiApi.get();
    }

    public static WorldNavUiApi world() {
        return WorldNavUiApi.get();
    }

    public static ConfigUiApi config() {
        return ConfigUiApi.get();
    }

    // =========================================================================
    // 全局操作与总览快照
    // =========================================================================

    public String getModVersion() {
        return Tags.VERSION;
    }

    public UiActionResult stopAll() {
        return stopAll(false);
    }

    public UiActionResult stopAll(boolean notifyChat) {
        TaskManager.get().stopAll(notifyChat);
        return UiActionResult.ok(RtsI18n.zhEn("已停止所有自动化任务。", "Stopped all automation tasks."));
    }

    /** 无损切换「暂停 <-> 继续」（对应快捷键 [P]），保留当前任务与运行中的熔炉状态。 */
    public UiActionResult togglePauseOrStop() {
        String msg = TaskManager.get().togglePauseOrStopFromHotkey();
        if (msg == null || msg.isEmpty()) {
            return UiActionResult.fail("IDLE", RtsI18n.zhEn("当前无运行或待产任务。", "No active or queued tasks."));
        }
        return UiActionResult.ok(msg);
    }

    public boolean hasPausedOrSuspendedJob() {
        return TaskManager.get().hasPausedOrSuspendedJob();
    }

    public boolean hasRecoverableJob() {
        return TaskManager.get().hasRecoverableJob();
    }

    public String getRecoverySummary() {
        return TaskManager.get().getRecoverySummary();
    }

    public UiActionResult resumeInterruptedJob() {
        boolean ok = TaskManager.get().resumeInterruptedJob();
        return ok
                ? UiActionResult.ok(RtsI18n.zhEn("已恢复中断的自动合成任务。", "Resumed interrupted crafting job."))
                : UiActionResult.fail("RESUME_FAILED", TaskManager.get().getLastNotice());
    }

    public String getLastNotice() {
        return TaskManager.get().getLastNotice();
    }

    public GlobalStatusSnapshot getGlobalStatus() {
        Minecraft mc = Minecraft.getMinecraft();
        boolean inWorld = mc != null && mc.thePlayer != null && mc.theWorld != null;
        BlockPos3 feet = inWorld ? WorldNavUiApi.get().getPlayerFeet() : null;
        int dim = inWorld ? WorldNavUiApi.get().getCurrentDimensionId() : 0;
        TaskManager tm = TaskManager.get();
        ProductionJob job = tm.getActiveJob();
        String jobSummary = "";
        if (job != null) {
            if (job.isFurnaceReadyForResume()) {
                jobSummary = RtsI18n.zhEn("烧制完成待继续 · ", "Smelting ready to resume · ") + job.getCurrentStepText();
            } else if (job.isFurnaceSuspended()) {
                jobSummary = RtsI18n.zhEn("等待烧制中 · ", "Waiting for smelting · ") + job.getCurrentStepText();
            } else if (job.isUserPaused()) {
                jobSummary = RtsI18n.zhEn("已暂停 · ", "Paused · ") + job.getCurrentStepText();
            } else {
                jobSummary = job.getCurrentStepText();
            }
        }
        AiAgentController ai = AiAgentController.get();
        boolean recoverable = tm.hasRecoverableJob();
        return new GlobalStatusSnapshot(
                inWorld,
                feet,
                dim,
                tm.isAutoControlActive(),
                jobSummary,
                tm.getLastNotice(),
                inWorld && UnifiedStorageBridge.hasLinkedWirelessTerminal(mc.thePlayer),
                StationRegistry.get().getEffectiveStationCount(),
                StationRegistry.get().getReadableStorageCount(),
                StorageAccessConfig.get().getStatusSummary(),
                ProjectionManager.get().size(),
                DemolitionManager.get().size(),
                recoverable,
                recoverable ? tm.getRecoverySummary() : "",
                CropsNhAutoController.get().isActive(),
                CropsNhAutoController.get().getStatusText(),
                BeeBreedingAutoController.get().isActive(),
                BeeBreedingAutoController.get().getStatusText(),
                Tc4ResearchAutoController.get().isBusy(),
                MiningManager.get().hasSeed(),
                MiningManager.get().getMiner().isActive(),
                ProductionLineStore.get().size(),
                ai.isBusy(),
                ai.getActivePhase(),
                ai.isLocalServerRunning(),
                ai.getLocalServerPort());
    }
}
