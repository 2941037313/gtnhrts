package com.gtnhrts.api.ui;

import com.gtnhrts.Tags;
import com.gtnhrts.ai.AiAgentController;
import com.gtnhrts.baritone.api.BlockPos3;
import com.gtnhrts.bees.BeeBreedingAutoController;
import com.gtnhrts.client.RtsI18n;
import com.gtnhrts.compat.UnifiedStorageBridge;
import com.gtnhrts.crops.CropsNhAutoController;
import com.gtnhrts.execution.ProductionJob;
import com.gtnhrts.execution.TaskManager;
import com.gtnhrts.lines.ProductionLineStore;
import com.gtnhrts.oresim.OreSimManager;
import com.gtnhrts.projection.DemolitionManager;
import com.gtnhrts.projection.ProjectionManager;
import com.gtnhrts.thaumcraft.Tc4ResearchAutoController;
import com.gtnhrts.world.StationRegistry;
import com.gtnhrts.world.StorageAccessConfig;
import net.minecraft.client.Minecraft;

/**
 * Master UI API Entrypoint for GTNH-RTS (100% Pure Client-Side, zero chat command bindings).
 *
 * <p>Call any subsystem cleanly from your custom Minecraft GUI / ModularUI / overlay:</p>
 * <ul>
 *   <li>{@link #ai()} — AI chat, reactive listeners, provider presets, API config, connection test, local HTTP server &amp; 26 tools</li>
 *   <li>{@link #crafting()} — Item search, stock query, craft planning/execution, queue, recipe pinning, stations &amp; cleanup</li>
 *   <li>{@link #storage()} — Adjustable chest read radius, BLACKLIST/WHITELIST/HYBRID filter &amp; passive line blacklist</li>
 *   <li>{@link #projection()} — RTS ghost projections, AE2 direct PickBlock &amp; StructureLib hologram multiblock auto-build</li>
 *   <li>{@link #demolition()} — Surgical 1x1 WailaHarvestability tool-matched demolition queue</li>
 *   <li>{@link #crops()} — CropsNH mutation planner, auto-farm builder, dual-layer soil sniper &amp; stat leveling</li>
 *   <li>{@link #bees()} — Forestry/Gendustry automated bee breeding</li>
 *   <li>{@link #tc4()} — Thaumcraft 4 Research Table auto-solver</li>
 *   <li>{@link #oresim()} — Seed management, vein/oil prediction, ESP config &amp; Baritone auto-miner</li>
 *   <li>{@link #lines()} — Black-Box, Passive &amp; Single-Machine Proxy production lines</li>
 *   <li>{@link #tinkers()} — Tinkers' Construct custom tool &amp; smeltery automation</li>
 *   <li>{@link #world()} — Player position, crosshair target, Baritone walk, wrench connect &amp; RTS camera</li>
 *   <li>{@link #config()} — Runtime mod configuration persisted to {@code config/gtnhrts.cfg}</li>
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
    //  Subsystem Entrypoints
    // =========================================================================

    public static AiUiApi ai() {
        return AiUiApi.get();
    }

    public static CraftingUiApi crafting() {
        return CraftingUiApi.get();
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
    //  Global Actions & Overview Snapshot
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

    /** Non-destructive Pause <-> Resume toggle (matching hotkey [P]), preserving active jobs and running furnaces. */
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
                OreSimManager.get().hasSeed(),
                OreSimManager.get().getMiner().isActive(),
                ProductionLineStore.get().size(),
                ai.isBusy(),
                ai.getActivePhase(),
                ai.isLocalServerRunning(),
                ai.getLocalServerPort());
    }
}
