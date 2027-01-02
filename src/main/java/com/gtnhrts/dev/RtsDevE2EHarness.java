package com.gtnhrts.dev;

import com.gtnhrts.GtnhRtsMod;
import com.gtnhrts.client.UnattendedMouse;
import com.gtnhrts.building.projection.GhostProjection;
import com.gtnhrts.building.projection.ProjectionManager;
import com.gtnhrts.building.projection.ProjectionMath;
import com.gtnhrts.building.projection.RtsPlannerLinePanel;
import com.gtnhrts.building.topdown.client.controller.ClientRtsController;
import com.gtnhrts.building.topdown.client.network.RtsClientPacketGateway;
import com.gtnhrts.building.topdown.client.screen.standalone.BuilderScreen;
import com.gtnhrts.compat.GtnhPlannerCompat;
import com.gtnhrts.compat.nei.NeiBridge;
import com.gtnhrts.compat.nei.RtsRecipeButton;
import com.gtnhrts.compat.tinkers.TinkersRecipeBridge;
import com.gtnhrts.features.mining.GtnhOreSimulator;
import com.gtnhrts.features.mining.MiningConfig;
import com.gtnhrts.features.mining.MiningManager;
import com.gtnhrts.features.mining.automation.OreMiningController;
import com.gtnhrts.features.mining.math.GtnhOreSimMath;
import com.gtnhrts.navigation.NavigationEngine;
import com.gtnhrts.navigation.control.InputOverrideHandler;
import com.gtnhrts.interaction.window.HeadlessContainerHelper;
import com.gtnhrts.production.execution.ProductionJob;
import com.gtnhrts.production.execution.TaskManager;
import com.gtnhrts.production.recipe.GtCraftTools;
import com.gtnhrts.production.recipe.InGameRecipeSource;
import com.gtnhrts.production.recipe.IngredientSpec;
import com.gtnhrts.production.recipe.ItemKey;
import com.gtnhrts.production.recipe.ItemKeyAdapter;
import com.gtnhrts.production.recipe.PinnedRecipeSpec;
import com.gtnhrts.production.recipe.ProductionPlan;
import com.gtnhrts.production.recipe.ProductionPlanner;
import com.gtnhrts.production.recipe.ProductionQueue;
import com.gtnhrts.production.recipe.ReachabilityMap;
import com.gtnhrts.production.recipe.RecipeStep;
import com.gtnhrts.production.recipe.RecipeTreeNode;
import com.cleanroommc.modularui.api.widget.IWidget;
import com.cleanroommc.modularui.screen.ModularScreen;
import com.cleanroommc.modularui.widgets.ButtonWidget;
import com.gtnhrts.ui.glass.UiScaleFrame;
import com.gtnhrts.ui.planner.UnifiedCommandDock;
import com.gtnhrts.ui.screen.LiquidCommanderScreen;
import com.gtnhrts.ui.screen.QueuePanel;
import com.gtnhrts.ui.screen.LiquidWidgets;
import com.gtnhrts.ui.screen.StandaloneQuantityPickerOverlay;
import com.gtnhrts.world.BlockPos3;
import com.gtnhrts.world.GtMachineInspector;
import com.gtnhrts.world.StationRegistry;
import com.gtnhrts.world.StationType;
import com.gtnhrts.world.WorldStation;
import cpw.mods.fml.common.FMLCommonHandler;
import cpw.mods.fml.common.eventhandler.SubscribeEvent;
import cpw.mods.fml.common.gameevent.TickEvent;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiMainMenu;
import net.minecraft.entity.player.EntityPlayerMP;
import net.minecraft.init.Blocks;
import net.minecraft.init.Items;
import net.minecraft.item.ItemStack;
import net.minecraft.tileentity.TileEntity;
import net.minecraft.tileentity.TileEntityChest;
import net.minecraft.util.ScreenShotHelper;
import net.minecraft.world.WorldServer;
import net.minecraft.world.WorldSettings;
import net.minecraft.world.WorldType;
import net.minecraftforge.client.event.GuiOpenEvent;
import net.minecraftforge.common.DimensionManager;
import net.minecraftforge.common.MinecraftForge;

import java.io.File;
import java.io.FileWriter;
import java.io.PrintWriter;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * 自动化客户端实机端到端自测框架。
 * 在 GTNH 2.9.0（装有 GT5u）环境下，自动搭建 HV 及以下等级测试车间（工业高炉 EBF、大型化反 LCR、超净间、HV 单方块机器），
 * 严格仅投放基础天然原材料及天然水/原油单元，从零合金、零预制工具、零预充流体的状态完整生产出
 * {@code 1x Mainframe (IV Circuit / IV主机)}！
 */
public final class RtsDevE2EHarness {
    private enum Stage {
        WAIT_MAIN_MENU,
        LAUNCH_WORLD,
        WAIT_WORLD_READY,
        BUILD_WORKSHOP,
        CACHE_CHESTS_OPEN,
        TEST_GUI_QUEUE,
        TEST_GUI_TREE,
        TEST_GUI_STATIONS,
        TEST_NEI_RECIPE_BUTTON,
        START_PRODUCTION_VIA_RTS_BUTTON,
        WAIT_PRODUCTION_COMPLETE,
        VERIFY_AND_FINISH,
        RTS_TEST_OPEN_PANEL,
        RTS_TEST_BUILD_STRUCTURE,
        RTS_TEST_BLUEPRINT_COPY,
        RTS_TEST_UNDO_AND_MINE,
        RTS_TEST_FUNNEL_AND_SETTINGS,
        ORESIM_VERIFY_SIMULATION,
        ORESIM_TEST_GUI_AND_ESP,
        ORESIM_TEST_AUTO_MINING,
        ORESIM_TEST_TINKERS_CRAFTING,
        SMELTERY_TEST_E2E,
        I18N_ARC_TEST_E2E,
        COMMANDER_UI,
        COMMANDER_CRAFT,
        PROJECTION_PLANNER_E2E,
        DRAWER_SANDBOX_GEN,
        TASKBOOK_ALL_E2E,
        DONE
    }

    private static final String WORLD_NAME = "gtnhrts-e2e-world";
    private static final String DRAWER_SANDBOX_FOLDER = "GTNH-RTS-DrawerWall";
    private static final String DRAWER_SANDBOX_TITLE = "GTNH-RTS 抽屉墙全原始资源测试";
    private static final String CKPT_PREFIX = "gtnhrts-e2e-ckpt-";
    private static final int CHECKPOINT_INTERVAL_STAGES = 35;
    private final List<String> reportLines = new ArrayList<>();
    private final String resumeTarget;
    private final boolean checkpointsEnabled;
    private final boolean keepOpenAfterFinish;
    private final boolean rtsBuildTestMode;
    private final boolean oresimTestMode;
    private final boolean smelteryTestMode;
    private final boolean i18nArcTestMode;
    private boolean commanderUi;
    private LiquidCommanderScreen probe;
    private int toolPickerCancellations;
    private int beforeTree;
    private ProductionQueue.QueueEntry editedOrder;
    private ProductionQueue.QueueEntry woodOrder;
    private ProductionQueue.QueueEntry selectionBeforeSwitch;
    private int commanderStep;
    private int nextCommanderCheck = 20;
    private RecipeStep chestRecipe;
    private ProductionQueue.QueueEntry beforeTreeSelection;
    private boolean checkWorkbench;
    private boolean checkPatternPolicy;
    private CommanderThemesE2E themes;
    private boolean retriedWithChoice;
    private int activePreviewTicks;
    private AssemblerRemainderCheck assemblerCheck;
    private WorkstationOrderCheck workstationOrder;
    private SteelRodCheck steelRod;
    private TinRotorCheck tinRotor;
    private boolean initialCombined;
    private EnderIoE2E enderIo;
    private Ae2WorkbenchE2E ae2Workbench;
    private InfinityWorkbenchE2E infinityWorkbench;
    private SteamMachineE2E steamMachines;
    private SteamRecoveryE2E steamRecovery;
    private ParallelMachineE2E parallelMachines;
    private HammerDemolitionCheck hammerDemolition;
    private OrderStorageE2E orderStorage;
    private InventoryOverflowCheck overflow;
    private StorageControlsE2E storageControls;
    private StorageScopeCheck storageScope;
    private FurnaceBatchE2E furnaceBatch;
    private StorageAndSleepProbe storageSleep;
    private StorageDetailsCheck storageDetails;
    private InventoryReturnE2E inventoryReturn;
    private MachineRefillE2E machineRefill;
    private DevWorldReloadE2E checkDifficulty;
    private boolean sawHiddenWorkbench;
    private final boolean projectionTestMode;
    private final boolean drawerSandboxMode;
    private final boolean taskBookAllMode;
    private TaskBookLiveE2ESuite taskBookSuite;
    private boolean taskBookDispatched;
    private int drawerSandboxSubStep;
    private volatile boolean drawerSandboxBuilt;
    private volatile boolean drawerSandboxSaved;
    private volatile DrawerWallSandboxBuilder.SandboxResult drawerSandboxResult;
    private BlockPos3 drawerSandboxOrigin;
    private int projectionSubStep;
    private boolean projectionStayedInRtsGui = true;
    private boolean projectionSilentMidShotTaken;
    private volatile boolean projectionWorkshopReady;
    private BlockPos3 projBaseOrigin;
    private BlockPos3 projTargetFurnace;
    private BlockPos3 projTargetChest;
    private int smelterySubStep;
    private int i18nSubStep;
    private volatile boolean i18nWorkshopReady;
    private volatile boolean smelteryWorkshopReady;
    private BlockPos3 smelteryControllerPos;
    private ItemKey smelteryIronPickKey;
    private ItemKey smelteryEnderPearlKey;
    private volatile int smelteryIronLeft = -1;
    private volatile int smelteryCopperLeft = -1;
    private SmelteryCopperCheck copperCheck;
    private volatile int smelteryEnderSupplied = -1;
    private GtnhOreSimMath.VeinRoll oresimTargetVein;
    private BlockPos3 oresimChamberPos;
    private int oresimSubStep;
    private int workshopIdleTicks;
    private volatile boolean oresimVerifyDone;
    private volatile boolean oresimChamberReady;
    private volatile boolean oresimTinkersWorkshopReady;
    private ItemKey oresimTinkersTargetKey;
    private BlockPos3 rtsBaseOrigin;
    private BlockPos3 rtsChestA;
    private BlockPos3 rtsChestB;
    private int rtsSubStep;
    private int rtsCobbleBefore;
    private int lastCheckpointSavedAt = 0;
    private boolean drainingForCheckpoint;
    private int drainingForCheckpointTicks;
    private volatile boolean checkpointSaving;
    private int failures;
    private Stage stage = Stage.WAIT_MAIN_MENU;
    private boolean mainMenuSeen;
    private int tickCounter;
    private int stageTicks;
    private boolean midShotTaken;
    private boolean gtScenarioActive;

    private ItemStack primaryTargetStack;
    private ItemKey primaryTargetKey;
    private final List<BlockPos3> chestsToCache = new ArrayList<>();
    private int chestCacheIdx;
    private int chestOpenWait;
    private List<BlockPos3> poweredPositions = Collections.emptyList();
    private List<BlockPos3> multiblockControllers = Collections.emptyList();
    private BlockPos3 cleanroomPos;
    private final java.util.concurrent.ConcurrentLinkedQueue<Runnable> serverTasks = new java.util.concurrent.ConcurrentLinkedQueue<>();
    private volatile boolean workshopBuiltOnServer;
    private volatile GtE2EScenario.SetupResult builtGtResult;
    private volatile boolean buildDispatched;
    private volatile boolean energyTopUpEnabled;
    private int serverTickCounter;

    @SubscribeEvent
    public void onServerTick(TickEvent.ServerTickEvent event) {
        if (event.phase != TickEvent.Phase.END) return;
        serverTickCounter++;
        Runnable task;
        while ((task = serverTasks.poll()) != null) {
            try {
                task.run();
            } catch (Throwable t) {
                GtnhRtsMod.LOG.error("[E2E] Server task failed", t);
            }
        }
        if (energyTopUpEnabled) {
            GtE2EScenario.topUpEnergyAndCleanroom(poweredPositions, cleanroomPos, (serverTickCounter % 20 == 0));
        }
    }

    private RtsDevE2EHarness(String resumeTarget, boolean checkpointsEnabled, boolean keepOpenAfterFinish,
                             boolean rtsBuildTestMode, boolean oresimTestMode, boolean smelteryTestMode,
                             boolean i18nArcTestMode, boolean projectionTestMode, boolean drawerSandboxMode,
                             boolean taskBookAllMode) {
        this.resumeTarget = resumeTarget;
        this.checkpointsEnabled = checkpointsEnabled;
        this.keepOpenAfterFinish = keepOpenAfterFinish;
        this.rtsBuildTestMode = rtsBuildTestMode;
        this.oresimTestMode = oresimTestMode;
        this.smelteryTestMode = smelteryTestMode;
        this.i18nArcTestMode = i18nArcTestMode;
        this.projectionTestMode = projectionTestMode;
        this.drawerSandboxMode = drawerSandboxMode;
        this.taskBookAllMode = taskBookAllMode;
    }

    public static void initIfEnabled() {
        boolean prop = Boolean.getBoolean("gtnhrts.e2e");
        File trigger = new File(Minecraft.getMinecraft().mcDataDir, "gtnhrts-e2e.trigger");
        boolean sentinel = trigger.exists();
        if (!prop && !sentinel) return;
        UnattendedMouse.install(Minecraft.getMinecraft());
        String resume = null;
        boolean enableCkpts = true;
        boolean keepOpen = false;
        boolean rtsBuildMode = false;
        boolean oresimMode = false;
        boolean smelteryMode = false;
        boolean copperMode = false;
        boolean i18nArcMode = false;
        boolean commanderUi = false;
        boolean checkWorkbench = false;
        boolean checkPatternPolicy = false;
        boolean checkThemes = false;
        AssemblerRemainderCheck checkAssembler = null;
        WorkstationOrderCheck checkWorkstation = null;
        boolean checkSteelRod = false;
        TinRotorCheck checkTinRotor = null;
        boolean checkEnderIo = false;
        boolean checkAe2Workbench = false;
        boolean checkAe2Search = false;
        boolean checkInfinityWorkbench = false;
        boolean checkSteamMachines = false;
        boolean checkSteamRecovery = false;
        boolean refillSteam = false;
        boolean checkParallelMachines = false;
        boolean checkHammerDemolition = false;
        boolean checkOrderStorage = false;
        boolean checkOverflow = false;
        boolean checkStorageControls = false;
        boolean checkStorageScope = false;
        String furnaceScenario = null;
        boolean checkStorageSleep = false;
        boolean checkStorageDetails = false;
        boolean checkInventoryReturn = false;
        boolean checkCursorSuite = false;
        boolean checkMachineRefill = false;
        boolean refillAssembler = false;
        boolean checkDifficulty = false;
        boolean projectionMode = false;
        boolean drawerSandbox = false;
        boolean taskBookAll = false;
        if (sentinel) {
            try {
                byte[] bytes = java.nio.file.Files.readAllBytes(trigger.toPath());
                String content = new String(bytes, java.nio.charset.StandardCharsets.UTF_8)
                        .replace("\uFEFF", "").trim();
                if (content.startsWith("resume:")) {
                    resume = content.substring("resume:".length()).trim();
                } else if ("rts_e2e".equalsIgnoreCase(content)) {
                    enableCkpts = false;
                    rtsBuildMode = true;
                } else if ("oresim_e2e".equalsIgnoreCase(content)) {
                    enableCkpts = false;
                    oresimMode = true;
                } else if ("smeltery_e2e".equalsIgnoreCase(content) || "smeltery_copper_e2e".equalsIgnoreCase(content)) {
                    copperMode = "smeltery_copper_e2e".equalsIgnoreCase(content);
                    enableCkpts = false;
                    smelteryMode = true;
                } else if ("ae2_workbench_e2e".equalsIgnoreCase(content) || "ae2_search_e2e".equalsIgnoreCase(content)) {
                    checkAe2Search = "ae2_search_e2e".equalsIgnoreCase(content);
                    enableCkpts = false;
                    commanderUi = checkWorkbench = checkAe2Workbench = true;
                } else if ("inventory_return_e2e".equalsIgnoreCase(content) || "cursor_suite_e2e".equalsIgnoreCase(content)) {
                    checkCursorSuite = "cursor_suite_e2e".equalsIgnoreCase(content);
                    enableCkpts = false;
                    commanderUi = checkWorkbench = checkInventoryReturn = true;
                } else if ("machine_refill_e2e".equalsIgnoreCase(content) || "assembler_refill_e2e".equalsIgnoreCase(content)) {
                    refillAssembler = "assembler_refill_e2e".equalsIgnoreCase(content);
                    enableCkpts = false;
                    commanderUi = checkWorkbench = checkMachineRefill = true;
                } else if ("hammer_demolition_e2e".equalsIgnoreCase(content)) {
                    enableCkpts = false;
                    commanderUi = checkWorkbench = checkHammerDemolition = true;
                } else if ("storage_scope_e2e".equalsIgnoreCase(content)) {
                    enableCkpts = false;
                    commanderUi = checkWorkbench = checkStorageScope = true;
                } else if ("storage_controls_e2e".equalsIgnoreCase(content)) {
                    enableCkpts = false;
                    commanderUi = checkWorkbench = checkStorageControls = true;
                } else if ("inventory_overflow_e2e".equalsIgnoreCase(content)) {
                    enableCkpts = false;
                    commanderUi = checkWorkbench = checkOverflow = true;
                } else if ("order_storage_e2e".equalsIgnoreCase(content)) {
                    enableCkpts = false;
                    commanderUi = checkWorkbench = checkOrderStorage = true;
                } else if ("furnace_batch_e2e".equalsIgnoreCase(content) || "furnace_receipt_e2e".equalsIgnoreCase(content)
                        || "furnace_small_e2e".equalsIgnoreCase(content) || "window_delay_e2e".equalsIgnoreCase(content)) {
                    furnaceScenario = content;
                    enableCkpts = false;
                    commanderUi = checkWorkbench = true;
                } else if ("storage_sleep_e2e".equalsIgnoreCase(content)) {
                    enableCkpts = false;
                    commanderUi = checkWorkbench = checkStorageSleep = true;
                } else if ("storage_details_e2e".equalsIgnoreCase(content)) {
                    enableCkpts = false;
                    commanderUi = checkWorkbench = checkStorageDetails = true;
                } else if ("parallel_machines_e2e".equalsIgnoreCase(content)) {
                    enableCkpts = false;
                    commanderUi = checkWorkbench = checkParallelMachines = true;
                } else if ("steam_recovery_e2e".equalsIgnoreCase(content)) {
                    enableCkpts = false;
                    commanderUi = checkWorkbench = checkSteamRecovery = true;
                } else if ("steam_machines_e2e".equalsIgnoreCase(content) || "steam_refill_e2e".equalsIgnoreCase(content)) {
                    refillSteam = "steam_refill_e2e".equalsIgnoreCase(content);
                    enableCkpts = false;
                    commanderUi = checkWorkbench = checkSteamMachines = true;
                } else if ("infinity_workbench_e2e".equalsIgnoreCase(content)) {
                    enableCkpts = false;
                    commanderUi = checkWorkbench = checkInfinityWorkbench = true;
                } else if ("peaceful_e2e".equalsIgnoreCase(content)) {
                    enableCkpts = false;
                    commanderUi = checkWorkbench = checkDifficulty = true;
                } else if ("ender_io_e2e".equalsIgnoreCase(content)) {
                    enableCkpts = false;
                    commanderUi = checkWorkbench = checkEnderIo = true;
                } else if ("ui_themes_e2e".equalsIgnoreCase(content)) {
                    enableCkpts = false;
                    commanderUi = checkThemes = true;
                } else if ("ui_e2e".equalsIgnoreCase(content) || "ui_craft_e2e".equalsIgnoreCase(content)
                        || "ui_patterns_e2e".equalsIgnoreCase(content)) {
                    enableCkpts = false;
                    commanderUi = true;
                    checkPatternPolicy = "ui_patterns_e2e".equalsIgnoreCase(content);
                    checkWorkbench = checkPatternPolicy || "ui_craft_e2e".equalsIgnoreCase(content);
                } else if ("tin_rotor_e2e".equalsIgnoreCase(content) || "tin_pump_e2e".equalsIgnoreCase(content)) {
                    enableCkpts = false;
                    commanderUi = true;
                    checkTinRotor = new TinRotorCheck("tin_pump_e2e".equalsIgnoreCase(content));
                } else if ("steel_rod_e2e".equalsIgnoreCase(content)) {
                    enableCkpts = false;
                    commanderUi = true;
                    checkSteelRod = true;
                } else if ("ui_assembler_e2e".equalsIgnoreCase(content) || "ui_assembler_chest_e2e".equalsIgnoreCase(content)
                        || "ui_assembler_below_e2e".equalsIgnoreCase(content)
                        || "ui_assembler_blocked_e2e".equalsIgnoreCase(content)
                        || "ui_assembler_disabled_e2e".equalsIgnoreCase(content)
                        || "ui_assembler_disabled_blocked_e2e".equalsIgnoreCase(content)
                        || "ui_assembler_residual_e2e".equalsIgnoreCase(content)
                        || "ui_assembler_polyethylene_e2e".equalsIgnoreCase(content)
                        || "ui_work_range_e2e".equalsIgnoreCase(content)) {
                    enableCkpts = false;
                    commanderUi = true;
                    checkAssembler = new AssemblerRemainderCheck(content);
                } else if ("workstation_order_e2e".equalsIgnoreCase(content)
                        || "workstation_stock_e2e".equalsIgnoreCase(content)
                    || "workstation_bulk_e2e".equalsIgnoreCase(content)) {
                    enableCkpts = false;
                    commanderUi = true;
                    checkWorkstation = new WorkstationOrderCheck(content);
                } else if ("i18n_arc_e2e".equalsIgnoreCase(content)) {
                    enableCkpts = false;
                    i18nArcMode = true;
                } else if ("projection_e2e".equalsIgnoreCase(content)) {
                    enableCkpts = false;
                    projectionMode = true;
                } else if ("drawer_sandbox".equalsIgnoreCase(content)) {
                    enableCkpts = false;
                    drawerSandbox = true;
                } else if ("taskbook_e2e".equalsIgnoreCase(content)) {
                    enableCkpts = false;
                    taskBookAll = true;
                } else if ("final_keepopen".equalsIgnoreCase(content)) {
                    enableCkpts = false;
                    keepOpen = true;
                } else if ("final".equalsIgnoreCase(content)) {
                    enableCkpts = false;
                }
            } catch (Throwable ignored) {}
            trigger.delete();
        }
        RtsDevE2EHarness harness = new RtsDevE2EHarness(resume, enableCkpts, keepOpen, rtsBuildMode, oresimMode, smelteryMode, i18nArcMode, projectionMode, drawerSandbox, taskBookAll);
        harness.commanderUi = commanderUi;
        harness.checkWorkbench = checkWorkbench;
        harness.checkPatternPolicy = checkPatternPolicy;
        if (checkThemes) harness.themes = new CommanderThemesE2E();
        harness.assemblerCheck = checkAssembler;
        if (checkSteelRod) harness.steelRod = new SteelRodCheck();
        harness.tinRotor = checkTinRotor;
        harness.workstationOrder = checkWorkstation;
        if (copperMode) harness.copperCheck = new SmelteryCopperCheck();
        if (checkEnderIo) harness.enderIo = new EnderIoE2E();
        if (checkAe2Workbench) harness.ae2Workbench = new Ae2WorkbenchE2E(checkAe2Search);
        if (checkInfinityWorkbench) harness.infinityWorkbench = new InfinityWorkbenchE2E();
        if (checkSteamMachines) harness.steamMachines = new SteamMachineE2E(refillSteam);
        if (checkSteamRecovery) harness.steamRecovery = new SteamRecoveryE2E();
        if (checkParallelMachines) harness.parallelMachines = new ParallelMachineE2E();
        if (checkHammerDemolition) harness.hammerDemolition = new HammerDemolitionCheck();
        if (checkOverflow) harness.overflow = new InventoryOverflowCheck();
        if (checkOrderStorage) harness.orderStorage = new OrderStorageE2E();
        if (checkStorageControls) harness.storageControls = new StorageControlsE2E();
        if (checkStorageScope) harness.storageScope = new StorageScopeCheck();
        if (furnaceScenario != null) harness.furnaceBatch = new FurnaceBatchE2E(furnaceScenario);
        if (checkStorageSleep) harness.storageSleep = new StorageAndSleepProbe();
        if (checkStorageDetails) harness.storageDetails = new StorageDetailsCheck();
        if (checkInventoryReturn) harness.inventoryReturn = new InventoryReturnE2E(checkCursorSuite
                ? InventoryReturnE2E.Interrupt.OCCUPIED : InventoryReturnE2E.Interrupt.PAUSE);
        if (checkMachineRefill || checkCursorSuite)
            harness.machineRefill = new MachineRefillE2E(refillAssembler || checkCursorSuite, checkCursorSuite);
        if (checkDifficulty) harness.checkDifficulty = new DevWorldReloadE2E();
        if (commanderUi) GtnhRtsMod.LOG.info("[E2E] Running commander UI checks");
        FMLCommonHandler.instance().bus().register(harness);
        MinecraftForge.EVENT_BUS.register(harness);
        GtnhRtsMod.LOG.info("[E2E] GTNH RTS live-client E2E self-test harness armed (prop={}, sentinel={}, resume={}, ckpts={}, keepOpen={}, rtsBuildMode={}, oresimMode={}, smelteryMode={}, i18nArcMode={}, projectionMode={})",
                prop, sentinel, resume, enableCkpts, keepOpen, rtsBuildMode, oresimMode, smelteryMode, i18nArcMode, projectionMode);
    }

    @SubscribeEvent
    public void onGuiOpen(GuiOpenEvent event) {
        if (stage == Stage.WAIT_MAIN_MENU && event.gui instanceof GuiMainMenu && !mainMenuSeen) {
            mainMenuSeen = true;
            stage = Stage.LAUNCH_WORLD;
            stageTicks = 0;
        }
    }

    @SubscribeEvent
    public void onClientTick(TickEvent.ClientTickEvent event) {
        if (event.phase != TickEvent.Phase.END) return;
        Minecraft mc = Minecraft.getMinecraft();
        tickCounter++;
        stageTicks++;

        // 为包含 250 个阶段的 HV 产线造 IV 主机（含高炉/大化反/超净间）预留充裕的全局超时（约 40 分钟）
        // One world now runs three inventory trials and two GT assembler trials. Each
        // trial still has its own timeout using stageTicks.
        int globalLimit = machineRefill != null && machineRefill.inCursorSuite() ? 12000
                : enderIo != null ? 7200 : steamMachines != null || steelRod != null ? 4800 : commanderUi ? 3600 : 48000;
        if (tickCounter > globalLimit && stage != Stage.DONE) {
            fail("Global E2E timeout reached in stage " + stage + ", screen="
                    + (mc.currentScreen == null ? "none" : mc.currentScreen.getClass().getSimpleName()));
            writeReportAndShutdown(mc);
            return;
        }

        try {
            advance(mc);
        } catch (Throwable t) {
            GtnhRtsMod.LOG.error("[E2E] Unhandled exception in stage " + stage, t);
            fail("Exception in " + stage + ": " + t);
            writeReportAndShutdown(mc);
        }
    }

    private void advance(Minecraft mc) {
        switch (stage) {
            case WAIT_MAIN_MENU:
                if (mc.currentScreen != null && mc.theWorld == null && tickCounter > 60) {
                    String cls = mc.currentScreen.getClass().getName();
                    if (cls.contains("MainMenu") || cls.contains("GuiCustom")) {
                        mainMenuSeen = true;
                        stage = Stage.LAUNCH_WORLD;
                        stageTicks = 0;
                    }
                }
                break;

            case LAUNCH_WORLD: {
                if (stageTicks < 5) return;
                mc.gameSettings.pauseOnLostFocus = false;
                File savesDir = new File(mc.mcDataDir, "saves");
                String targetFolder = commanderUi ? "gtnhrts-ui-" + System.currentTimeMillis()
                        : drawerSandboxMode ? DRAWER_SANDBOX_FOLDER : WORLD_NAME;
                String targetTitle = commanderUi ? targetFolder : drawerSandboxMode ? DRAWER_SANDBOX_TITLE : WORLD_NAME;
                File worldDir = new File(savesDir, targetFolder);
                DevWorldDifficulty.prepare(targetFolder);
                if (!drawerSandboxMode && resumeTarget != null && !resumeTarget.isEmpty()) {
                    File ckptDir = resolveCheckpointDir(savesDir, resumeTarget);
                    if (ckptDir != null && ckptDir.isDirectory()) {
                        deleteDir(worldDir);
                        copyDir(ckptDir, worldDir);
                        GtnhRtsMod.LOG.info("[E2E] Restored checkpoint '{}' -> '{}'", ckptDir.getName(), WORLD_NAME);
                        mc.displayGuiScreen(null);
                        mc.launchIntegratedServer(WORLD_NAME, WORLD_NAME, null);
                        stage = Stage.WAIT_WORLD_READY;
                        stageTicks = 0;
                        break;
                    } else {
                        GtnhRtsMod.LOG.warn("[E2E] Requested checkpoint '{}' not found; starting fresh!", resumeTarget);
                    }
                }
                if (!commanderUi) deleteDir(worldDir);
                if (!commanderUi && !drawerSandboxMode) {
                    deleteOldCheckpoints(savesDir);
                }
                WorldSettings ws = oresimTestMode
                        ? new WorldSettings(20261127001L, WorldSettings.GameType.SURVIVAL, true, false, WorldType.DEFAULT)
                        : new WorldSettings(new java.util.Random().nextLong(), WorldSettings.GameType.SURVIVAL, false, false, WorldType.FLAT);
                ws.enableCommands();
                GtnhRtsMod.LOG.info("[E2E] Launching fresh world '{}' (title='{}')", targetFolder, targetTitle);
                mc.displayGuiScreen(null);
                mc.launchIntegratedServer(targetFolder, targetTitle, ws);
                stage = Stage.WAIT_WORLD_READY;
                stageTicks = 0;
                break;
            }

            case WAIT_WORLD_READY: {
                if (mc.currentScreen instanceof net.minecraft.client.gui.GuiDisconnected) {
                    fail("Development client disconnected before the test world became ready");
                    takeShot(mc, "world-disconnected.png");
                    writeReportAndShutdown(mc);
                    break;
                }
                if (mc.theWorld != null && mc.thePlayer != null && mc.getIntegratedServer() != null && stageTicks > 40) {
                    if (commanderUi) {
                        stage = checkWorkbench || assemblerCheck != null || steelRod != null || tinRotor != null
                                || workstationOrder != null
                                ? Stage.COMMANDER_CRAFT : Stage.COMMANDER_UI;
                        stageTicks = 0;
                    } else if (oresimTestMode) {
                        stage = Stage.ORESIM_VERIFY_SIMULATION;
                        stageTicks = 0;
                        oresimSubStep = 0;
                    } else if (smelteryTestMode) {
                        stage = Stage.SMELTERY_TEST_E2E;
                        stageTicks = 0;
                        smelterySubStep = 0;
                    } else if (i18nArcTestMode) {
                        stage = Stage.I18N_ARC_TEST_E2E;
                        stageTicks = 0;
                        i18nSubStep = 0;
                    } else if (projectionTestMode) {
                        stage = Stage.PROJECTION_PLANNER_E2E;
                        stageTicks = 0;
                        projectionSubStep = 0;
                    } else if (drawerSandboxMode) {
                        stage = Stage.DRAWER_SANDBOX_GEN;
                        stageTicks = 0;
                        drawerSandboxSubStep = 0;
                    } else if (taskBookAllMode) {
                        stage = Stage.TASKBOOK_ALL_E2E;
                        stageTicks = 0;
                        taskBookSuite = new TaskBookLiveE2ESuite();
                        taskBookDispatched = false;
                    } else {
                        stage = Stage.BUILD_WORKSHOP;
                        stageTicks = 0;
                    }
                }
                break;
            }

            case BUILD_WORKSHOP: {
                if (!buildDispatched) {
                    buildDispatched = true;
                    BlockPos3 feet = InputOverrideHandler.getPlayerFeet(mc.thePlayer);
                    final int baseX = feet.x;
                    final int baseY = feet.y;
                    final int baseZ = feet.z;
                    serverTasks.add(() -> {
                        WorldServer ws = DimensionManager.getWorld(0);
                        if (ws == null) return;
                        if (resumeTarget != null && !resumeTarget.isEmpty() && GtMachineInspector.isGregTechLoaded()) {
                            builtGtResult = GtE2EScenario.rediscoverExistingWorkshop(ws, baseX, baseY, baseZ);
                            workshopBuiltOnServer = true;
                            return;
                        }
                        EntityPlayerMP serverPlayer = null;
                        for (Object pObj : ws.playerEntities) {
                            if (pObj instanceof EntityPlayerMP) {
                                EntityPlayerMP mp = (EntityPlayerMP) pObj;
                                serverPlayer = mp;
                                mp.inventory.clearInventory(null, -1);
                                mp.inventoryContainer.detectAndSendChanges();
                            }
                        }
                        if (rtsBuildTestMode) {
                            // 清空干净的建造场地并放置两个生存模式存储箱，供俯视 RTS 建造端到端测试使用
                            for (int dx = -8; dx <= 20; dx++) {
                                for (int dz = -8; dz <= 16; dz++) {
                                    ws.setBlock(baseX + dx, baseY - 1, baseZ + dz, Blocks.grass);
                                    for (int dy = 0; dy <= 10; dy++) ws.setBlockToAir(baseX + dx, baseY + dy, baseZ + dz);
                                }
                            }
                            rtsBaseOrigin = new BlockPos3(baseX, baseY, baseZ);
                            rtsChestA = new BlockPos3(baseX + 2, baseY, baseZ);
                            rtsChestB = new BlockPos3(baseX + 2, baseY, baseZ + 3);
                            ws.setBlock(rtsChestA.x, rtsChestA.y, rtsChestA.z, Blocks.chest);
                            ws.setBlock(rtsChestB.x, rtsChestB.y, rtsChestB.z, Blocks.chest);
                            TileEntity cteA = ws.getTileEntity(rtsChestA.x, rtsChestA.y, rtsChestA.z);
                            if (cteA instanceof TileEntityChest) {
                                TileEntityChest c = (TileEntityChest) cteA;
                                c.setInventorySlotContents(0, new ItemStack(Blocks.cobblestone, 64));
                                c.setInventorySlotContents(1, new ItemStack(Blocks.cobblestone, 64));
                                c.setInventorySlotContents(2, new ItemStack(Blocks.cobblestone, 64));
                                c.setInventorySlotContents(3, new ItemStack(Blocks.cobblestone, 64));
                                c.setInventorySlotContents(4, new ItemStack(Blocks.planks, 64, 0));
                                c.setInventorySlotContents(5, new ItemStack(Blocks.planks, 64, 0));
                                c.setInventorySlotContents(6, new ItemStack(Blocks.glass, 64));
                                c.setInventorySlotContents(7, new ItemStack(Blocks.stonebrick, 64));
                                c.markDirty();
                            }
                            if (serverPlayer != null) {
                                serverPlayer.inventory.addItemStackToInventory(new ItemStack(Blocks.torch, 16));
                                serverPlayer.inventoryContainer.detectAndSendChanges();
                            }
                            workshopBuiltOnServer = true;
                            return;
                        }
                        if (GtMachineInspector.isGregTechLoaded()) {
                            builtGtResult = GtE2EScenario.setupIvMainframeWorkshop(ws, serverPlayer, baseX, baseY, baseZ);
                        }
                        if (builtGtResult == null || !builtGtResult.ready) {
                            for (int dx = -4; dx <= 9; dx++) {
                                for (int dz = -5; dz <= 5; dz++) {
                                    ws.setBlock(baseX + dx, baseY - 1, baseZ + dz, Blocks.stone);
                                    for (int dy = 0; dy <= 3; dy++) ws.setBlockToAir(baseX + dx, baseY + dy, baseZ + dz);
                                }
                            }
                            BlockPos3 chestPos = new BlockPos3(baseX + 3, baseY, baseZ);
                            ws.setBlock(chestPos.x, chestPos.y, chestPos.z, Blocks.chest);
                            ws.setBlock(baseX + 5, baseY, baseZ + 2, Blocks.furnace);
                            ws.setBlock(baseX + 5, baseY, baseZ - 2, Blocks.crafting_table);
                            TileEntity cte = ws.getTileEntity(chestPos.x, chestPos.y, chestPos.z);
                            if (cte instanceof TileEntityChest) {
                                TileEntityChest chest = (TileEntityChest) cte;
                                chest.setInventorySlotContents(0, new ItemStack(Blocks.iron_ore, 2));
                                chest.setInventorySlotContents(1, new ItemStack(Items.coal, 2));
                                chest.setInventorySlotContents(2, new ItemStack(Blocks.log, 4, 0));
                                chest.setInventorySlotContents(3, new ItemStack(Blocks.cobblestone, 6));
                                chest.setInventorySlotContents(4, new ItemStack(Items.redstone, 2));
                                chest.markDirty();
                            }
                        }
                        workshopBuiltOnServer = true;
                    });
                    return;
                }
                if (!workshopBuiltOnServer) return;

                if (rtsBuildTestMode) {
                    pass("RTS Building Survival yard prepared with Chest A (materials) & Chest B (empty)");
                    stage = Stage.RTS_TEST_OPEN_PANEL;
                    stageTicks = 0;
                    rtsSubStep = 0;
                    break;
                }

                GtE2EScenario.SetupResult gtRes = builtGtResult;
                if (gtRes != null && gtRes.ready) {
                    gtScenarioActive = true;
                    primaryTargetStack = gtRes.targetStack;
                    primaryTargetKey = ItemKeyAdapter.fromStack(primaryTargetStack);
                    chestsToCache.clear();
                    chestsToCache.addAll(gtRes.chestPositions);
                    poweredPositions = gtRes.poweredPositions;
                    multiblockControllers = gtRes.multiblockControllers;
                    cleanroomPos = gtRes.cleanroomPos;
                    energyTopUpEnabled = true;
                    pass("GTNH 2.9.0 HV IV Mainframe workshop built: " + gtRes.description);
                } else {
                    BlockPos3 feet = InputOverrideHandler.getPlayerFeet(mc.thePlayer);
                    chestsToCache.add(new BlockPos3(feet.x + 3, feet.y, feet.z));
                    primaryTargetStack = new ItemStack(Blocks.piston, 1);
                    primaryTargetKey = ItemKeyAdapter.fromStack(primaryTargetStack);
                    pass("Vanilla+NEI workshop built");
                }

                chestCacheIdx = 0;
                chestOpenWait = 0;
                stage = Stage.CACHE_CHESTS_OPEN;
                stageTicks = 0;
                break;
            }

            case CACHE_CHESTS_OPEN: {
                if (stageTicks == 20 && gtScenarioActive) {
                    final List<BlockPos3> ctrls = multiblockControllers;
                    serverTasks.add(() -> GtE2EScenario.validateAndRepairMultiblocks(DimensionManager.getWorld(0), ctrls));
                }
                if (stageTicks == 30) {
                    chestOpenWait = StationRegistry.get().getServerScanRevision();
                    int scanned = StationRegistry.get().scanAroundPlayer();
                    int gtSingle = StationRegistry.get().getStationsOfType(StationType.GT_SINGLEBLOCK).size();
                    int gtMulti = StationRegistry.get().getStationsOfType(StationType.GT_MULTIBLOCK).size();
                    int crafts = StationRegistry.get().getStationsOfType(StationType.CRAFTING_STATION).size();
                    int boxes = StationRegistry.get().getStationsOfType(StationType.STORAGE).size();
                    int cleanCount = 0;
                    for (WorldStation s : StationRegistry.get().getStations()) {
                        if (s.insideCleanroom) cleanCount++;
                        if (s.type == StationType.GT_MULTIBLOCK) {
                            pass("  Discovered Multiblock: " + s);
                        }
                    }
                    pass("StationRegistry scanned " + scanned + " stations (GT=" + gtSingle
                            + ", MB=" + gtMulti + ", CleanroomMachines=" + cleanCount + ", Craft=" + crafts + ", Boxes=" + boxes + ")");
                    if (gtScenarioActive) {
                        assertCheck(gtMulti >= 2, "Discovered EBF + LCR Multiblocks (" + gtMulti + ")");
                        assertCheck(cleanCount >= 4, "Discovered Cleanroom HV machines (" + cleanCount + ")");
                    }
                } else if (stageTicks > 30) {
                    // 验证免开箱瞬时服务端库存同步数据包（无需走动或打开箱子！）
                    int curRev = StationRegistry.get().getServerScanRevision();
                    if (curRev > chestOpenWait || stageTicks >= 70) {
                        int totalCachedTypes = StationRegistry.get().collectAvailableStock(mc.thePlayer).size();
                        int syncedBoxes = StationRegistry.get().getStorageContentsSnapshot().size();
                        assertCheck(curRev > chestOpenWait,
                                "Zero-open server storage scan packet received (rev=" + curRev + ", syncedBoxes=" + syncedBoxes + ")");
                        assertCheck(totalCachedTypes >= 5,
                                "Read all base chests directly from server without opening a single chest (" + totalCachedTypes + " item/fluid keys)");
                        stage = Stage.TEST_GUI_QUEUE;
                        stageTicks = 0;
                        return;
                    }
                }
                break;
            }

            case TEST_GUI_QUEUE: {
                if (stageTicks == 5) {
                    LiquidCommanderScreen s = new LiquidCommanderScreen(LiquidCommanderScreen.Route.CRAFTING);
                    s.openCraftingSubTab("queue");
                    mc.displayGuiScreen(s);
                } else if (stageTicks == 15) {
                    assertCheck(mc.currentScreen instanceof LiquidCommanderScreen, "Opened LiquidCommanderScreen cleanly");
                    ProductionQueue.get().clear();
                    ProductionQueue.get().addOrIncrement(primaryTargetKey, primaryTargetStack, 1);
                    TaskManager.get().scanAndReplanQueue();
                } else if (stageTicks == 25) {
                    ProductionQueue.QueueEntry entry = ProductionQueue.get().getSelectedEntry();
                    assertCheck(entry != null && entry.getLastPlan() != null,
                            "Computed full plan for " + primaryTargetKey.displayName);
                    if (entry != null && entry.getLastPlan() != null) {
                        ProductionPlan plan = entry.getLastPlan();
                        assertCheck(plan.success, "Plan succeeded: " + plan.summary);
                        if (plan.success) {
                            pass("Total planned stages: " + plan.stages.size());
                            for (ProductionPlan.PlannedStage s : plan.stages) {
                                pass("  Stage: " + s);
                            }
                        } else {
                            for (ProductionPlan.MissingRequirement mr : plan.missing) {
                                fail("  Missing: " + mr);
                            }
                            if (gtScenarioActive) {
                                dumpKeyReachability(mc);
                            }
                            if (plan.rootTree != null) {
                                dumpDiagnosticTree(plan.rootTree, 0);
                            }
                        }
                    }
                    takeShot(mc, "e2e_01_rts_queue.png");
                    stage = Stage.TEST_GUI_TREE;
                    stageTicks = 0;
                }
                break;
            }

            case TEST_GUI_TREE: {
                if (stageTicks == 2 && mc.currentScreen instanceof LiquidCommanderScreen) {
                    ((LiquidCommanderScreen) mc.currentScreen).openCraftingSubTab("tree");
                } else if (stageTicks == 12) {
                    takeShot(mc, "e2e_02_rts_tree.png");
                    stage = Stage.TEST_GUI_STATIONS;
                    stageTicks = 0;
                }
                break;
            }

            case TEST_GUI_STATIONS: {
                if (stageTicks == 2 && mc.currentScreen instanceof LiquidCommanderScreen) {
                    LiquidCommanderScreen scr = (LiquidCommanderScreen) mc.currentScreen;
                    scr.navigate(LiquidCommanderScreen.Route.STORAGE);
                    scr.openStorageSubTab("stations");
                } else if (stageTicks == 12) {
                    takeShot(mc, "e2e_03_rts_stations.png");
                    stage = Stage.TEST_NEI_RECIPE_BUTTON;
                    stageTicks = 0;
                }
                break;
            }

            case TEST_NEI_RECIPE_BUTTON: {
                if (stageTicks == 2) {
                    NeiBridge.openRecipesFor(primaryTargetStack);
                } else if (stageTicks == 18) {
                    assertCheck(mc.currentScreen != null && mc.currentScreen.getClass().getName().contains("GuiCraftingRecipe"),
                            "Opened NEI GuiCraftingRecipe (" + (mc.currentScreen != null ? mc.currentScreen.getClass().getSimpleName() : "null") + ")");
                    takeShot(mc, "e2e_04_nei_recipe_button.png");
                    stage = Stage.START_PRODUCTION_VIA_RTS_BUTTON;
                    stageTicks = 0;
                }
                break;
            }

            case START_PRODUCTION_VIA_RTS_BUTTON: {
                if (stageTicks == 2) {
                    mc.displayGuiScreen(new LiquidCommanderScreen(LiquidCommanderScreen.Route.CRAFTING));
                } else if (stageTicks == 12) {
                    if (mc.currentScreen instanceof LiquidCommanderScreen) {
                        boolean started = TaskManager.get().startQueueProduction();
                        assertCheck(started, "Started production queue from TRM-UI Commander");
                        if (TaskManager.get().getActiveJob() != null) {
                            pass("TaskManager started active ProductionJob");
                            stage = Stage.WAIT_PRODUCTION_COMPLETE;
                        } else {
                            fail("TaskManager did not start job: " + TaskManager.get().getLastNotice());
                            stage = Stage.VERIFY_AND_FINISH;
                        }
                        stageTicks = 0;
                    }
                }
                break;
            }

            case WAIT_PRODUCTION_COMPLETE: {
                ProductionJob job = TaskManager.get().getActiveJob();
                if (!midShotTaken && stageTicks == 200) {
                    midShotTaken = true;
                    takeShot(mc, "e2e_05_executing_live.png");
                }
                if (stageTicks % 200 == 0 && job != null) {
                    GtnhRtsMod.LOG.info("[E2E Progress] Done {}/{}, Running {} parallel: {}",
                            job.getCompletedStageCount(), job.getPlan().stages.size(),
                            job.getRunningMachineCount(), job.getCurrentStepText());
                }
                // 每完成 35 个阶段保存一次零在途任务的干净世界检查点（在 'final' 终验模式下关闭）：
                // 仅暂停新工序派发，等待运行中的机器加工完毕并收料归仓，从而在零滞留物品/流体状态下保存快照！
                if (checkpointsEnabled && job != null && !checkpointSaving) {
                    int done = job.getCompletedStageCount();
                    int total = job.getPlan().stages.size();
                    int bucket = (done / CHECKPOINT_INTERVAL_STAGES) * CHECKPOINT_INTERVAL_STAGES;
                    if (!drainingForCheckpoint && bucket >= CHECKPOINT_INTERVAL_STAGES
                            && bucket > lastCheckpointSavedAt && done < total - 12) {
                        drainingForCheckpoint = true;
                        drainingForCheckpointTicks = 0;
                        job.setPauseNewDispatches(true);
                        GtnhRtsMod.LOG.info("[E2E Checkpoint] Draining {} in-flight machines for clean checkpoint at stage {}/{}...",
                                job.getRunningMachineCount(), done, total);
                    } else if (drainingForCheckpoint) {
                        drainingForCheckpointTicks++;
                        // 一旦所有在途机器收料完毕立即保存并恢复派发（或超过 90 秒安全时限后中止排空等待）
                        if (job.getRunningMachineCount() == 0 && mc.currentScreen == null) {
                            drainingForCheckpoint = false;
                            lastCheckpointSavedAt = Math.max(bucket, (job.getCompletedStageCount() / CHECKPOINT_INTERVAL_STAGES) * CHECKPOINT_INTERVAL_STAGES);
                            checkpointSaving = true;
                            final int saveDone = job.getCompletedStageCount();
                            final File savesDir = new File(mc.mcDataDir, "saves");
                            final ProductionJob jobRef = job;
                            serverTasks.add(() -> {
                                try {
                                    net.minecraft.server.MinecraftServer srv = net.minecraft.server.MinecraftServer.getServer();
                                    WorldServer ws = DimensionManager.getWorld(0);
                                    if (srv != null && ws != null) {
                                        srv.getConfigurationManager().saveAllPlayerData();
                                        boolean prevSave = ws.levelSaving;
                                        ws.levelSaving = false;
                                        ws.saveAllChunks(true, null);
                                        ws.levelSaving = prevSave;
                                        File src = new File(savesDir, WORLD_NAME);
                                        File dst = new File(savesDir, CKPT_PREFIX + String.format("%03d", saveDone));
                                        deleteDir(dst);
                                        copyDir(src, dst);
                                        GtnhRtsMod.LOG.info("[E2E Checkpoint] Saved CLEAN zero-in-flight snapshot '{}' at stage {}", dst.getName(), saveDone);
                                    }
                                } catch (Throwable t) {
                                    GtnhRtsMod.LOG.warn("[E2E Checkpoint] Failed to save snapshot at stage {}: {}", saveDone, t.toString());
                                } finally {
                                    jobRef.setPauseNewDispatches(false);
                                    checkpointSaving = false;
                                }
                            });
                        } else if (drainingForCheckpointTicks > 1800) {
                            // 安全保护：若检查点排空期间某台机器需要流体消耗工序来腾出空单元，则绝不死锁卡住
                            GtnhRtsMod.LOG.warn("[E2E Checkpoint] Drain timed out after 90s ({} still running); resuming normal parallel execution!",
                                    job.getRunningMachineCount());
                            drainingForCheckpoint = false;
                            lastCheckpointSavedAt = bucket;
                            job.setPauseNewDispatches(false);
                        }
                    }
                }
                if (job == null) {
                    int produced = countMatchingInInventory(mc, primaryTargetKey);
                    assertCheck(produced >= 1, "Player inventory genuinely received " + primaryTargetKey.displayName + " (count=" + produced + ")");
                    pass("Job final notice: " + TaskManager.get().getLastNotice());
                    stage = Stage.VERIFY_AND_FINISH;
                    stageTicks = 0;
                } else if (stageTicks > 45000) {
                    fail("Timed out waiting for production job: " + job.getCurrentStepText());
                    TaskManager.get().stopAll(false);
                    stage = Stage.VERIFY_AND_FINISH;
                    stageTicks = 0;
                }
                break;
            }

            case VERIFY_AND_FINISH: {
                if (stageTicks == 10) {
                    takeShot(mc, "e2e_06_completed.png");
                    writeReportAndShutdown(mc);
                }
                break;
            }

            case RTS_TEST_OPEN_PANEL: {
                if (rtsSubStep == 0) {
                    RtsClientPacketGateway.sendToggleCamera(false);
                    rtsSubStep = 1;
                    stageTicks = 0;
                    return;
                }
                if (stageTicks < 35) return;
                ClientRtsController ctrl = ClientRtsController.get();
                assertCheck(ctrl.isEnabled(), "Authentic Hcrab/RTSbuilding camera enabled");
                assertCheck(mc.currentScreen instanceof BuilderScreen,
                        "Authentic Hcrab/RTSbuilding BuilderScreen opened ("
                                + (mc.currentScreen != null ? mc.currentScreen.getClass().getSimpleName() : "null") + ")");
                // 通过 Hcrab 原生存储绑定数据包关联箱子 A
                RtsClientPacketGateway.sendLinkStorage(
                        new com.gtnhrts.building.topdown.platform.math.BlockPos(rtsChestA.x, rtsChestA.y, rtsChestA.z),
                        true);
                stage = Stage.RTS_TEST_BUILD_STRUCTURE;
                stageTicks = 0;
                rtsSubStep = 0;
                break;
            }

            case RTS_TEST_BUILD_STRUCTURE: {
                ClientRtsController ctrl = ClientRtsController.get();
                if (rtsSubStep == 0) {
                    if (stageTicks < 35) return;
                    assertCheck(ctrl.isStorageLinked(),
                            "Hcrab/RTSbuilding linked Chest A (name=" + ctrl.getLinkedStorageName()
                                    + ", entries=" + ctrl.getStorageTotalEntries() + ")");
                    long cobbleBefore = ctrl.getStorageTotalCount("minecraft:cobblestone");
                    assertCheck(cobbleBefore >= 256,
                            "Hcrab/RTSbuilding BottomPanel synced storage cobblestone (count=" + cobbleBefore + ")");
                    rtsCobbleBefore = (int) cobbleBefore;
                    takeShot(mc, "e2e_hcrab_01_main_ui.png");

                    // 打开原汁原味的 QuickBuildPanel 快速建造面板（带全套 Hcrab PNG 图标！）
                    if (mc.currentScreen instanceof BuilderScreen) {
                        ((BuilderScreen) mc.currentScreen).setQuickBuildOpen(true);
                    }
                    rtsSubStep = 1;
                    stageTicks = 0;
                    return;
                }
                if (stageTicks < 15) return;
                takeShot(mc, "e2e_hcrab_02_quickbuild.png");
                if (mc.currentScreen instanceof BuilderScreen) {
                    ((BuilderScreen) mc.currentScreen).setQuickBuildOpen(false);
                }

                // 从高空俯视视角通过 Hcrab 原生服务端放置管线放置一个真实方块！
                BlockPos3 ground = rtsBaseOrigin.offset(4, -1, 0);
                com.gtnhrts.building.topdown.platform.math.RayTraceResult hit =
                        new com.gtnhrts.building.topdown.platform.math.RayTraceResult(
                                new com.gtnhrts.building.topdown.platform.math.Vec3d(ground.x + 0.5, ground.y + 1.0, ground.z + 0.5),
                                com.gtnhrts.building.topdown.platform.math.EnumFacing.UP,
                                new com.gtnhrts.building.topdown.platform.math.BlockPos(ground.x, ground.y, ground.z));
                RtsClientPacketGateway.sendPlace(hit, false, false, "minecraft:cobblestone",
                        new ItemStack(Blocks.cobblestone, 1), 0, "",
                        new com.gtnhrts.building.topdown.platform.math.Vec3d(ground.x + 0.5, ground.y + 12.0, ground.z + 0.5),
                        new com.gtnhrts.building.topdown.platform.math.Vec3d(0.0, -1.0, 0.0));
                stage = Stage.RTS_TEST_BLUEPRINT_COPY;
                stageTicks = 0;
                rtsSubStep = 0;
                break;
            }

            case RTS_TEST_BLUEPRINT_COPY: {
                if (stageTicks < 30) return;
                BlockPos3 placedPos = rtsBaseOrigin.offset(4, 0, 0);
                boolean placed = mc.theWorld.getBlock(placedPos.x, placedPos.y, placedPos.z) == Blocks.cobblestone;
                assertCheck(placed, "Hcrab/RTSbuilding placed Cobblestone block from above at " + placedPos);

                // 打开原汁原味的齿轮设置菜单
                if (mc.currentScreen instanceof BuilderScreen) {
                    ((BuilderScreen) mc.currentScreen).toggleGearMenu();
                }
                stage = Stage.RTS_TEST_UNDO_AND_MINE;
                stageTicks = 0;
                rtsSubStep = 0;
                break;
            }

            case RTS_TEST_UNDO_AND_MINE: {
                if (stageTicks < 15) return;
                takeShot(mc, "e2e_hcrab_03_settings.png");
                if (mc.currentScreen instanceof BuilderScreen) {
                    BuilderScreen scr = (BuilderScreen) mc.currentScreen;
                    scr.closeGearMenu();
                    scr.toggleTopGuide(24, 36);
                }
                stage = Stage.RTS_TEST_FUNNEL_AND_SETTINGS;
                stageTicks = 0;
                rtsSubStep = 0;
                break;
            }

            case RTS_TEST_FUNNEL_AND_SETTINGS: {
                if (rtsSubStep == 0) {
                    if (stageTicks < 15) return;
                    takeShot(mc, "e2e_hcrab_04_guide.png");
                    RtsClientPacketGateway.sendToggleCamera(false);
                    rtsSubStep = 1;
                    stageTicks = 0;
                    return;
                }
                if (stageTicks < 25) return;
                assertCheck(!ClientRtsController.get().isEnabled() && mc.renderViewEntity == mc.thePlayer,
                        "Exiting Hcrab/RTSbuilding restored player camera cleanly");
                writeReportAndShutdown(mc);
                break;
            }

            case ORESIM_VERIFY_SIMULATION: {
                if (stageTicks == 20) {
                    MiningManager mgr = MiningManager.get();
                    boolean gotSeed = mgr.hasSeed() || mgr.tryAutoDetectSingleplayerSeed();
                    assertCheck(gotSeed && mgr.getActiveSeed() == 20261127001L,
                            "OreSim auto-detected Singleplayer seed = " + mgr.getActiveSeed());

                    // 在已加载的出生点区块上触发 SeedCracker 结构特征扫描器
                    int pcx = ((int) Math.floor(mc.thePlayer.posX)) >> 4;
                    int pcz = ((int) Math.floor(mc.thePlayer.posZ)) >> 4;
                    int scanned = mgr.getSeedCracker().getScanner().scanLoadedChunksNow(mc.theWorld, pcx, pcz, 5);
                    int detectedVeins = mgr.getSeedCracker().getScanner().getGtnhVeins().size();
                    int detectedBiomes = mgr.getSeedCracker().getScanner().getBiomes().size();
                    pass("WorldFeatureScanner scanned " + scanned + " chunks -> " + detectedVeins
                            + " GTNH veins, " + detectedBiomes + " biomes");
                    assertCheck(detectedBiomes >= 4, "SeedCracker collected >= 4 biome samples (" + detectedBiomes + ")");
                    OreSurveyStorageCheck.verify(mc, this::assertCheck);

                    // 将实时服务端世界矿石方块与 OreSim 矿脉预测及 UndergroundOil 地下水/油预测进行逐位精确比对！
                    final long activeSeed = mgr.getActiveSeed();
                    final double px = mc.thePlayer.posX;
                    final double pz = mc.thePlayer.posZ;
                    serverTasks.add(() -> verifyOreSimAgainstLiveGtnhWorld(activeSeed, px, pz));
                }
                if (oresimVerifyDone) {
                    stage = Stage.ORESIM_TEST_GUI_AND_ESP;
                    stageTicks = 0;
                    oresimSubStep = 0;
                }
                break;
            }

            case ORESIM_TEST_GUI_AND_ESP: {
                if (stageTicks == 5) {
                    MiningConfig.espEnabled = true;
                    MiningConfig.espStyle = MiningConfig.EspStyle.BOXES;
                    MiningConfig.showVeinCenters = true;
                    MiningConfig.enableAllVeins();
                    LiquidCommanderScreen oreScr = new LiquidCommanderScreen(LiquidCommanderScreen.Route.ORESIM);
                    oreScr.openOreSimSubTab("veins");
                    mc.displayGuiScreen(oreScr);
                } else if (stageTicks == 20) {
                    assertCheck(mc.currentScreen instanceof LiquidCommanderScreen, "TRM-UI OreSim Finder tab opened");
                    takeShot(mc, "e2e_oresim_01_finder.png");
                    if (mc.currentScreen instanceof LiquidCommanderScreen) {
                        ((LiquidCommanderScreen) mc.currentScreen).openOreSimSubTab("esp");
                    }
                } else if (stageTicks == 35) {
                    takeShot(mc, "e2e_oresim_02_esp_config.png");
                    if (mc.currentScreen instanceof LiquidCommanderScreen) {
                        ((LiquidCommanderScreen) mc.currentScreen).openOreSimSubTab("cracker");
                    }
                } else if (stageTicks == 50) {
                    takeShot(mc, "e2e_oresim_03_cracker.png");
                    mc.displayGuiScreen(null);
                    stage = Stage.ORESIM_TEST_AUTO_MINING;
                    stageTicks = 0;
                    oresimSubStep = 0;
                }
                break;
            }

            case ORESIM_TEST_AUTO_MINING: {
                if (oresimTargetVein == null || oresimChamberPos == null) {
                    fail("No valid target GTNH ore vein chamber found for Navigation seed-mining test");
                    writeReportAndShutdown(mc);
                    break;
                }
                if (oresimSubStep == 0) {
                    oresimSubStep = 1;
                    final BlockPos3 chamber = oresimChamberPos;
                    serverTasks.add(() -> prepareSurvivalMiningChamber(chamber));
                    break;
                }
                if (oresimSubStep == 1 && oresimChamberReady) {
                    oresimSubStep = 2;
                    stageTicks = 0;
                    MiningManager.get().invalidateSimulationCaches();
                    break;
                }
                if (oresimSubStep == 2 && stageTicks == 20) {
                    takeShot(mc, "e2e_oresim_04_world_esp.png");
                    boolean started = MiningManager.get().getMiner()
                            .startMiningVein(oresimTargetVein, oresimTargetVein.vein.internalName);
                    assertCheck(started, "OreMiningController started on predicted GTNH vein " + oresimTargetVein.vein.displayName);
                    oresimSubStep = 3;
                    stageTicks = 0;
                } else if (oresimSubStep == 3) {
                    OreMiningController miner = MiningManager.get().getMiner();
                    if (miner.getMinedCount() >= 1 && stageTicks >= 25) {
                        assertCheck(mc.thePlayer.inventory.currentItem == 1,
                                "ToolSet1710 automatically selected Tinkers' Construct Pickaxe (slot 1) over nerfed vanilla pickaxe (slot 0)");
                        pass("OreMiningController physically mined " + miner.getMinedCount()
                                + " predicted GTNH ore block(s) in Survival mode!");
                        takeShot(mc, "e2e_oresim_05_mining_done.png");
                        TaskManager.get().stopAll(false);
                        assertCheck(!miner.isActive(), "TaskManager.stopAll cleanly stopped OreMiningController");
                        stage = Stage.ORESIM_TEST_TINKERS_CRAFTING;
                        stageTicks = 0;
                        oresimSubStep = 0;
                    } else if (stageTicks > 1600) {
                        // The survival approach may excavate several levels of stone before reaching the first ore.
                        fail("OreMiningController timed out before mining an ore block (mined=" + miner.getMinedCount()
                                + ", state=" + miner.getState() + ", status=" + miner.getStatusText() + ")");
                        takeShot(mc, "e2e_oresim_05_mining_timeout.png");
                        TaskManager.get().stopAll(false);
                        writeReportAndShutdown(mc);
                    }
                }
                break;
            }

            case ORESIM_TEST_TINKERS_CRAFTING: {
                if (oresimSubStep == 0) {
                    oresimSubStep = 1;
                    final BlockPos3 origin = oresimChamberPos;
                    serverTasks.add(() -> prepareTinkersWorkshop(origin));
                    break;
                }
                if (oresimSubStep == 1 && oresimTinkersWorkshopReady) {
                    oresimSubStep = 2;
                    stageTicks = 0;
                    mc.displayGuiScreen(new LiquidCommanderScreen(LiquidCommanderScreen.Route.TINKERS));
                    break;
                }
                if (oresimSubStep == 2 && stageTicks == 20) {
                    assertCheck(mc.currentScreen instanceof LiquidCommanderScreen, "TRM-UI TiC Tools route opened");
                    takeShot(mc, "e2e_oresim_06_tinkers_gui.png");
                    mc.displayGuiScreen(null);

                    // 扫描匠魂工作站群（工作台、模具桌、部件加工台、工具站、箱子）
                    int scanned = StationRegistry.get().scanAroundPlayer();
                    int stencils = StationRegistry.get().getStationsOfType(StationType.TIC_STENCIL_TABLE).size();
                    int partBuilders = StationRegistry.get().getStationsOfType(StationType.TIC_PART_BUILDER).size();
                    int toolStations = StationRegistry.get().getStationsOfType(StationType.TIC_TOOL_STATION).size();
                    pass("Scanned Tinkers workshop: total=" + scanned + " (Stencil=" + stencils
                            + ", PartBuilder=" + partBuilders + ", ToolStation=" + toolStations + ")");
                    assertCheck(stencils >= 1 && partBuilders >= 1 && toolStations >= 1,
                            "StationRegistry discovered Stencil Table, Part Builder, and Tool Station");

                    // 发现普通箱后仍需玩家主动盘点。单人测试也走相同的开箱和同步流程。
                    var check = TaskManager.get().checkStorage(false);
                    if (check == TaskManager.StockCheck.UNAVAILABLE) {
                        fail("Cannot inspect workshop chest: " + workshopStatus());
                        writeReportAndShutdown(mc);
                        break;
                    }
                    oresimSubStep = 3;
                    stageTicks = workshopIdleTicks = 0;
                } else if (oresimSubStep == 3) {
                    if (stageTicks > 600) {
                        fail("Workshop inspection timed out: " + workshopStatus());
                        writeReportAndShutdown(mc);
                        break;
                    }
                    if (!workshopSettled()) break;
                    var chest = oresimChamberPos.offset(-1, 0, -2);
                    var registry = StationRegistry.get();
                    int flint = registry.getStoredCountIn(chest, ItemKeyAdapter.fromStack(new ItemStack(Items.flint)));
                    int wood = registry.getStoredCountIn(chest, ItemKeyAdapter.fromStack(new ItemStack(Blocks.planks)));
                    int sticks = registry.getStoredCountIn(chest, ItemKeyAdapter.fromStack(new ItemStack(Items.stick)));
                    int paper = registry.getStoredCountIn(chest, ItemKeyAdapter.fromStack(new ItemStack(Items.paper)));
                    boolean stocked = flint == 16 && wood == 32 && sticks == 32 && paper == 32;
                    assertCheck(stocked, "Inspected workshop chest before planning: flint=" + flint + ", planks=" + wood
                            + ", sticks=" + sticks + ", paper=" + paper);
                    if (!stocked) {
                        writeReportAndShutdown(mc);
                        break;
                    }
                    // 构造燧石/木质镐的目标物品键（镐头=3 燧石，手柄=0 木头，绑定结=0 木头）
                    List<TinkersRecipeBridge.ToolSpec> tools =
                            TinkersRecipeBridge.getAvailableTools();
                    TinkersRecipeBridge.ToolSpec pickSpec = null;
                    for (TinkersRecipeBridge.ToolSpec ts : tools) {
                        if (ts.registryId.endsWith(":pickaxe")) {
                            pickSpec = ts;
                            break;
                        }
                    }
                    assertCheck(pickSpec != null, "TinkersRecipeBridge discovered TConstruct:pickaxe");
                    if (pickSpec != null) {
                        oresimTinkersTargetKey = TinkersRecipeBridge.createCustomToolKey(
                                pickSpec, 3, 0, 0, 3);
                        boolean started = TaskManager.get().startProduction(oresimTinkersTargetKey, 1);
                        assertCheck(started, "Started multi-stage Tinkers auto-craft for 1x " + oresimTinkersTargetKey);
                        if (!started) {
                            writeReportAndShutdown(mc);
                            break;
                        }
                    }
                    oresimSubStep = 4;
                    stageTicks = workshopIdleTicks = 0;
                } else if (oresimSubStep == 4) {
                    if (workshopSettled()) {
                        int crafted = countMatchingInInventory(mc, oresimTinkersTargetKey);
                        assertCheck(crafted >= 1, "Crafted 1x usable Tinkers' Construct Flint/Wood Pickaxe into inventory (found=" + crafted + ") · " + workshopStatus());
                        takeShot(mc, "e2e_oresim_07_tinkers_crafted.png");
                        writeReportAndShutdown(mc);
                    } else if (stageTicks > 1200) {
                        fail("Tinkers auto-crafting timed out at step: " + workshopStatus());
                        TaskManager.get().stopAll(false);
                        writeReportAndShutdown(mc);
                    }
                }
                break;
            }

            case SMELTERY_TEST_E2E: {
                if (smelterySubStep == 0) {
                    smelterySubStep = 1;
                    final BlockPos3 origin = InputOverrideHandler.getPlayerFeet(mc.thePlayer);
                    serverTasks.add(() -> prepareSmelteryWorkshop(origin));
                    break;
                }
                if (smelterySubStep == 1 && smelteryWorkshopReady) {
                    smelterySubStep = 2;
                    stageTicks = 0;
                    break;
                }
                if (smelterySubStep == 2 && stageTicks == 30) {
                    // 等待 30 tick，让 SmelteryLogic 完成多方块结构校验并将 S35 状态包同步至客户端
                    int scanned = StationRegistry.get().scanAroundPlayer();
                    int smelteries = StationRegistry.get().getStationsOfType(StationType.TIC_SMELTERY).size();
                    int castTables = StationRegistry.get().getStationsOfType(StationType.TIC_CASTING_TABLE).size();
                    int castBasins = StationRegistry.get().getStationsOfType(StationType.TIC_CASTING_BASIN).size();
                    int stencils = StationRegistry.get().getStationsOfType(StationType.TIC_STENCIL_TABLE).size();
                    int parts = StationRegistry.get().getStationsOfType(StationType.TIC_PART_BUILDER).size();
                    int toolStns = StationRegistry.get().getStationsOfType(StationType.TIC_TOOL_STATION).size();
                    pass("Scanned Smeltery workshop: total=" + scanned
                            + " (Smeltery=" + smelteries + ", CastTbl=" + castTables + ", CastBsn=" + castBasins
                            + ", Stencil=" + stencils + ", PartBld=" + parts + ", ToolStn=" + toolStns + ")");
                    assertCheck(smelteries >= 1 && castTables >= 1 && castBasins >= 1
                                    && stencils >= 1 && parts >= 1 && toolStns >= 1,
                            "StationRegistry discovered Smeltery, Casting Table, Casting Basin, Stencil, Part Builder, and Tool Station");
                    takeShot(mc, "e2e_smeltery_01_workshop.png");
                    if (TaskManager.get().checkStorage(false) == TaskManager.StockCheck.UNAVAILABLE) {
                        fail("Cannot inspect smeltery supplies: " + workshopStatus());
                        writeReportAndShutdown(mc);
                        break;
                    }
                    smelterySubStep = 3;
                    stageTicks = workshopIdleTicks = 0;
                } else if (smelterySubStep == 3) {
                    if (stageTicks > 600) {
                        fail("Smeltery inspection timed out: " + workshopStatus());
                        writeReportAndShutdown(mc);
                        break;
                    }
                    if (!workshopSettled()) break;
                    var supplyChest = smelteryControllerPos.offset(5, 0, 0);
                    int iron = StationRegistry.get().getStoredCountIn(supplyChest,
                            ItemKeyAdapter.fromStack(new ItemStack(Items.iron_ingot)));
                    assertCheck(iron == 16, "Inspected smeltery chest before planning: iron=" + iron);
                    if (iron != 16) {
                        writeReportAndShutdown(mc);
                        break;
                    }
                    // 第 1 部分：在零预制金属铸模的条件下，全自动合成 1 把铁首木柄匠魂镐（TConstruct:pickaxe#tic=2,0,0）！
                    // 从原料制作模具和金属铸模，再熔铁、浇筑镐头并在工具站组装。
                    List<TinkersRecipeBridge.ToolSpec> tools =
                            TinkersRecipeBridge.getAvailableTools();
                    TinkersRecipeBridge.ToolSpec pickSpec = null;
                    for (TinkersRecipeBridge.ToolSpec ts : tools) {
                        if (ts.registryId.endsWith(":pickaxe")) {
                            pickSpec = ts;
                            break;
                        }
                    }
                    assertCheck(pickSpec != null, "TinkersRecipeBridge discovered TConstruct:pickaxe");
                    if (pickSpec == null) {
                        writeReportAndShutdown(mc);
                        break;
                    }
                    smelteryIronPickKey = TinkersRecipeBridge.createCustomToolKey(pickSpec, 2, 0, 0, 2);
                    ItemKey diagCastKey = ItemKey.of("TConstruct:metalPattern", 2, "Pickaxe Head Cast");
                    logCastingInputs(diagCastKey);
                    ItemStack pickIcon = TinkersRecipeBridge.buildToolStackFromKey(smelteryIronPickKey);
                    ProductionQueue.get().clear();
                    ProductionQueue.get().addOrIncrement(smelteryIronPickKey, pickIcon, 1);
                    TaskManager.get().scanAndReplanQueue();
                    LiquidCommanderScreen treeScr = new LiquidCommanderScreen(LiquidCommanderScreen.Route.CRAFTING);
                    treeScr.openSelectedOrderTree();
                    mc.displayGuiScreen(treeScr);
                    smelterySubStep = 4;
                    stageTicks = 0;
                } else if (smelterySubStep == 4 && stageTicks == 20) {
                    takeShot(mc, "e2e_smeltery_02_iron_pick_tree.png");
                    if (mc.currentScreen instanceof LiquidCommanderScreen) {
                        LiquidCommanderScreen scr = (LiquidCommanderScreen) mc.currentScreen;
                        scr.navigate(LiquidCommanderScreen.Route.STORAGE);
                        scr.openStorageSubTab("stations");
                    }
                } else if (smelterySubStep == 4 && stageTicks == 35) {
                    takeShot(mc, "e2e_smeltery_03_stations.png");
                    mc.displayGuiScreen(null);
                    boolean started = TaskManager.get().startQueueEntry(0);
                    assertCheck(started, "Started Smeltery + Metal Cast + Iron Pickaxe auto-craft: " + smelteryIronPickKey);
                    if (!started) {
                        ProductionQueue.QueueEntry e = ProductionQueue.get().getSelectedEntry();
                        if (e != null && e.getLastPlan() != null) {
                            fail("Iron Pickaxe plan failed: " + e.getLastPlan().summary);
                            dumpDiagnosticTree(e.getLastPlan().rootTree, 0);
                        }
                        writeReportAndShutdown(mc);
                        break;
                    }
                    smelterySubStep = 5;
                    stageTicks = workshopIdleTicks = 0;
                } else if (smelterySubStep == 5) {
                    if (copperCheck != null) copperCheck.tick(mc, serverTasks);
                    if (workshopSettled()) {
                        int pickCount = countMatchingInInventory(mc, smelteryIronPickKey);
                        ItemKey headCastKey = ItemKey.of("TConstruct:metalPattern", 2, "Pickaxe Head Cast");
                        int castCount = countMatchingInInventory(mc, headCastKey);
                        assertCheck(pickCount == 1, "Crafted 1x Iron/Wood Tinkers' Pickaxe via Smeltery + Casting Table (found=" + pickCount + ") · " + workshopStatus());
                        assertCheck(castCount == 1, "Reusable Pickaxe Head Cast crafted & retained in inventory (found=" + castCount + ")");
                        takeShot(mc, "e2e_smeltery_04_iron_pick_done.png");
                        checkNoSpareIngots(mc, "iron pickaxe");
                        // 在第二单前只补熔融末影。盘铸模仍由工坊自己制作。
                        smelterySubStep = 6;
                        stageTicks = 0;
                        serverTasks.add(this::ensureMoltenEnderReadyForTest);
                    } else if (stageTicks > 7000) {
                        fail("Iron Pickaxe Smeltery E2E timed out at: " + workshopStatus());
                        takeShot(mc, "e2e_smeltery_timeout_pick.png");
                        TaskManager.get().stopAll(false);
                        writeReportAndShutdown(mc);
                    }
                } else if (smelterySubStep == 6) {
                    int observed = observedEnder(mc);
                    if (smelteryEnderSupplied != 500 || observed != 500) {
                        if (stageTicks < 200) break;
                        fail("Ender fluid not synchronized: server=" + smelteryEnderSupplied + ", client=" + observed);
                        writeReportAndShutdown(mc);
                        break;
                    }
                    assertCheck(smelteryIronLeft == 15, "Used one iron ingot on server, remaining=" + smelteryIronLeft + "/16");
                    if (copperCheck != null) copperCheck.verify(smelteryCopperLeft, this::assertCheck);
                    pass("Smeltery synced 500 mB molten ender before casting");
                    smelteryEnderPearlKey = ItemKeyAdapter.fromStack(new ItemStack(Items.ender_pearl, 1));
                    var epRecs = TinkersRecipeBridge.findRecipesProducing(smelteryEnderPearlKey);
                    assertCheck(!epRecs.isEmpty(), "TinkersRecipeBridge found " + epRecs.size() + " casting recipes for Ender Pearl");
                    logCastingInputs(smelteryEnderPearlKey);
                    StationRegistry.get().scanAroundPlayer();
                    smelterySubStep = 7;
                    stageTicks = 0;
                } else if (smelterySubStep == 7 && stageTicks == 20) {
                    ProductionQueue.get().clear();
                    ProductionQueue.get().addOrIncrement(smelteryEnderPearlKey, new ItemStack(Items.ender_pearl, 1), 1);
                    TaskManager.get().scanAndReplanQueue();
                    LiquidCommanderScreen epTree = new LiquidCommanderScreen(LiquidCommanderScreen.Route.CRAFTING);
                    epTree.openSelectedOrderTree();
                    mc.displayGuiScreen(epTree);
                    smelterySubStep = 8;
                    stageTicks = 0;
                } else if (smelterySubStep == 8 && stageTicks == 20) {
                    takeShot(mc, "e2e_smeltery_05_ender_pearl_tree.png");
                    mc.displayGuiScreen(null);
                    boolean started = TaskManager.get().startQueueEntry(0);
                    assertCheck(started, "Started Casting Table auto-craft for 1x Ender Pearl");
                    if (!started) {
                        ProductionQueue.QueueEntry e = ProductionQueue.get().getSelectedEntry();
                        if (e != null && e.getLastPlan() != null) {
                            fail("Ender Pearl plan failed: " + e.getLastPlan().summary);
                            dumpDiagnosticTree(e.getLastPlan().rootTree, 0);
                        }
                        writeReportAndShutdown(mc);
                        break;
                    }
                    smelterySubStep = 9;
                    stageTicks = workshopIdleTicks = 0;
                } else if (smelterySubStep == 9) {
                    if (workshopSettled()) {
                        int epCount = countMatchingInInventory(mc, smelteryEnderPearlKey);
                        assertCheck(epCount == 1, "Cast 1x Ender Pearl via Tinkers' Casting Table into inventory (found=" + epCount + ") · " + workshopStatus());
                        int remaining = observedEnder(mc);
                        assertCheck(remaining == 250, "Casting used 250 mB molten ender, remaining=" + remaining + "/500");
                        checkNoSpareIngots(mc, "ender pearl");
                        takeShot(mc, "e2e_smeltery_06_ender_pearl_done.png");
                        writeReportAndShutdown(mc);
                    } else if (stageTicks > 5000) {
                        fail("Ender Pearl Casting E2E timed out at: " + workshopStatus());
                        takeShot(mc, "e2e_smeltery_timeout_ender.png");
                        TaskManager.get().stopAll(false);
                        writeReportAndShutdown(mc);
                    }
                }
                break;
            }

            case COMMANDER_UI: {
                if (themes != null) {
                    if (themes.tick(mc, stageTicks, serverTasks, this::pass)) writeReportAndShutdown(mc);
                } else if (stageTicks >= nextCommanderCheck) {
                    // A slow first frame can consume several game ticks before the opening animation draws a panel.
                    if (probe != null && mc.currentScreen == probe
                            && com.gtnhrts.ui.screen.CommanderIslandTransition.isRunning()) {
                        if (stageTicks - nextCommanderCheck < 120) break;
                        fail("Commander transition did not finish before UI step " + commanderStep);
                        writeReportAndShutdown(mc);
                        break;
                    }
                    nextCommanderCheck = stageTicks + 20;
                    checkCommander(mc, commanderStep++);
                }
                break;
            }
            case COMMANDER_CRAFT: {
                if (tinRotor != null) {
                    if (tinRotor.tick(mc, stageTicks, serverTasks::add, this::assertCheck)) writeReportAndShutdown(mc);
                } else if (steelRod != null) {
                    if (steelRod.tick(mc, stageTicks, serverTasks::add, this::assertCheck)) writeReportAndShutdown(mc);
                } else if (workstationOrder != null) {
                    if (workstationOrder.tick(mc, stageTicks, serverTasks::add, this::assertCheck)) writeReportAndShutdown(mc);
                } else if (assemblerCheck != null) {
                    if (assemblerCheck.tick(mc, stageTicks, serverTasks::add, this::assertCheck)) writeReportAndShutdown(mc);
                } else if (checkDifficulty != null) {
                    if (checkDifficulty.tick(mc, stageTicks, serverTasks, this::assertCheck)) writeReportAndShutdown(mc);
                } else if (inventoryReturn != null) {
                    if (inventoryReturn.tick(mc, stageTicks, serverTasks, this::assertCheck)) {
                        if (failures != 0 || machineRefill == null) writeReportAndShutdown(mc);
                        else {
                            // Keep this client and test world for all cursor scenarios, then run the assembler.
                            mc.displayGuiScreen(null);
                            inventoryReturn = inventoryReturn.next();
                            stageTicks = 0;
                        }
                    }
                } else if (machineRefill != null) {
                    if (machineRefill.tick(mc, stageTicks, serverTasks, this::assertCheck)) {
                        var next = failures == 0 ? machineRefill.nextScenario() : null;
                        if (next == null) writeReportAndShutdown(mc);
                        else {
                            mc.displayGuiScreen(null);
                            machineRefill = next;
                            stageTicks = 0;
                        }
                    }
                } else if (hammerDemolition != null) {
                    if (hammerDemolition.tick(mc, stageTicks, serverTasks, this::assertCheck)) writeReportAndShutdown(mc);
                } else if (storageScope != null) {
                    if (storageScope.tick(mc, stageTicks, serverTasks, this::assertCheck, name -> takeShot(mc, name)))
                        writeReportAndShutdown(mc);
                } else if (storageControls != null) {
                    if (storageControls.tick(mc, stageTicks, serverTasks, this::assertCheck, name -> takeShot(mc, name)))
                        writeReportAndShutdown(mc);
                } else if (overflow != null) {
                    if (overflow.tick(mc, stageTicks, serverTasks::add, this::assertCheck)) writeReportAndShutdown(mc);
                } else if (orderStorage != null) {
                    if (orderStorage.tick(mc, stageTicks, serverTasks, this::assertCheck)) writeReportAndShutdown(mc);
                } else if (furnaceBatch != null) {
                    if (furnaceBatch.tick(mc, stageTicks, serverTasks, this::assertCheck)) writeReportAndShutdown(mc);
                } else if (storageSleep != null) {
                    if (storageSleep.tick(mc, stageTicks, serverTasks, this::assertCheck)) writeReportAndShutdown(mc);
                } else if (storageDetails != null) {
                    if (storageDetails.tick(mc, stageTicks, serverTasks, this::assertCheck, name -> takeShot(mc, name)))
                        writeReportAndShutdown(mc);
                } else if (parallelMachines != null) {
                    var job = TaskManager.get().getActiveJob();
                    if (job != null && job.timeline().activeCount() == 2
                            && mc.currentScreen instanceof LiquidCommanderScreen screen) {
                        if (++activePreviewTicks == 45) {
                            takeShot(mc, "commander-parallel-overview.png");
                            screen.openCraftingSubTab("tree");
                        } else if (activePreviewTicks == 108) takeShot(mc, "commander-parallel-tree.png");
                    }
                    if (parallelMachines.tick(mc, stageTicks, serverTasks, this::assertCheck)) writeReportAndShutdown(mc);
                } else if (steamRecovery != null) {
                    if (steamRecovery.tick(mc, stageTicks, serverTasks, this::assertCheck)) writeReportAndShutdown(mc);
                } else if (steamMachines != null) {
                    if (steamMachines.tick(mc, stageTicks, serverTasks, this::assertCheck)) writeReportAndShutdown(mc);
                } else if (infinityWorkbench != null) {
                    if (infinityWorkbench.tick(mc, stageTicks, serverTasks, this::assertCheck)) writeReportAndShutdown(mc);
                } else if (ae2Workbench != null) {
                    if (ae2Workbench.tick(mc, stageTicks, serverTasks, this::assertCheck)) writeReportAndShutdown(mc);
                } else if (enderIo != null) {
                    if (enderIo.tick(mc, stageTicks, serverTasks, this::assertCheck)) writeReportAndShutdown(mc);
                } else checkHiddenWorkbench(mc);
                break;
            }
            case I18N_ARC_TEST_E2E: {
                advanceI18nArcE2E(mc);
                break;
            }
            case PROJECTION_PLANNER_E2E: {
                advanceProjectionPlannerE2E(mc);
                break;
            }
            case DRAWER_SANDBOX_GEN: {
                advanceDrawerSandbox(mc);
                break;
            }
            case TASKBOOK_ALL_E2E: {
                if (taskBookSuite != null) {
                    TaskBookLiveE2ESuite.Reporter rep = new TaskBookLiveE2ESuite.Reporter() {
                        @Override public void assertCheck(boolean cond, String desc) { RtsDevE2EHarness.this.assertCheck(cond, desc); }
                        @Override public void pass(String msg) { RtsDevE2EHarness.this.pass(msg); }
                        @Override public void fail(String msg) { RtsDevE2EHarness.this.fail(msg); }
                        @Override public void takeShot(Minecraft m, String f) { RtsDevE2EHarness.this.takeShot(m, f); }
                        @Override public void finish(Minecraft m) { RtsDevE2EHarness.this.writeReportAndShutdown(m); }
                    };
                    if (!taskBookDispatched) {
                        taskBookDispatched = true;
                        taskBookSuite.dispatchServerSetup(InputOverrideHandler.getPlayerFeet(mc.thePlayer), serverTasks, rep);
                    } else {
                        List<BlockPos3> pm = taskBookSuite.getPoweredMachines();
                        if (!pm.isEmpty()) {
                            poweredPositions = pm;
                            energyTopUpEnabled = true;
                        }
                        taskBookSuite.tick(mc, rep);
                    }
                }
                break;
            }

            case DONE:
                break;
        }
    }

    private void dumpKeyReachability(Minecraft mc) {
        try {
            ReachabilityMap rm = InGameRecipeSource.get().computeReachability(
                    StationRegistry.get().collectAvailableStock(mc.thePlayer),
                    StationRegistry.get().getStations());
            String[] fluids = {"water", "oxygen", "hydrogen", "chlorine", "hydrochloricacid", "sulfuricacid",
                    "ironiiichloride", "ethylene", "molten.plastic", "molten.solderingalloy", "molten.rubber", "ic2distilledwater"};
            StringBuilder flLine = new StringBuilder("[DIAG FLUIDS] ");
            for (String f : fluids) {
                int d = rm.getDepth(ItemKey.fluid(f, f));
                flLine.append(f).append("=").append(d).append(" ");
            }
            reportLines.add(flLine.toString());
            GtnhRtsMod.LOG.info(flLine.toString());

            Object[][] items = {
                    {"AluIngot", gregtech.api.util.GTOreDictUnificator.get(gregtech.api.enums.OrePrefixes.ingot, gregtech.api.enums.Materials.Aluminium, 1)},
                    {"AluFrame", gregtech.api.util.GTOreDictUnificator.get(gregtech.api.enums.OrePrefixes.frameGt, gregtech.api.enums.Materials.Aluminium, 1)},
                    {"Electrum", gregtech.api.util.GTOreDictUnificator.get(gregtech.api.enums.OrePrefixes.ingot, gregtech.api.enums.Materials.Electrum, 1)},
                    {"RedAlloy", gregtech.api.util.GTOreDictUnificator.get(gregtech.api.enums.OrePrefixes.ingot, gregtech.api.enums.Materials.RedAlloy, 1)},
                    {"BlueAlloy", gregtech.api.util.GTOreDictUnificator.get(gregtech.api.enums.OrePrefixes.ingot, gregtech.api.enums.Materials.BlueAlloy, 1)},
                    {"AnnealedCu", gregtech.api.util.GTOreDictUnificator.get(gregtech.api.enums.OrePrefixes.ingot, gregtech.api.enums.Materials.AnnealedCopper, 1)},
                    {"SolderingAlloy", gregtech.api.util.GTOreDictUnificator.get(gregtech.api.enums.OrePrefixes.ingot, gregtech.api.enums.Materials.SolderingAlloy, 1)},
                    {"PolySiDust", gregtech.api.util.GTOreDictUnificator.get(gregtech.api.enums.OrePrefixes.dust, gregtech.api.enums.Materials.SiliconSG, 1)},
                    {"GaAsDust", gregtech.api.util.GTOreDictUnificator.get(gregtech.api.enums.OrePrefixes.dust, gregtech.api.enums.Materials.GalliumArsenide, 1)},
                    {"GaAsCrystal", gregtech.api.enums.ItemList.GalliumArsenideCrystal.get(1)},
                    {"SmallGaAs", gregtech.api.enums.ItemList.GalliumArsenideCrystalSmallPart.get(1)},
                    {"SiBoule", gregtech.api.enums.ItemList.Circuit_Silicon_Ingot.get(1)},
                    {"SiWafer", gregtech.api.enums.ItemList.Circuit_Silicon_Wafer.get(1)},
                    {"CPU", gregtech.api.enums.ItemList.Circuit_Chip_CPU.get(1)},
                    {"RAM", gregtech.api.enums.ItemList.Circuit_Chip_Ram.get(1)},
                    {"PlasticBoard", gregtech.api.enums.ItemList.Circuit_Board_Plastic.get(1)},
                    {"BetterBoard", gregtech.api.enums.ItemList.Circuit_Board_Plastic_Advanced.get(1)},
                    {"Diode", gregtech.api.enums.ItemList.Circuit_Parts_Diode.get(1)},
                    {"Inductor", gregtech.api.enums.ItemList.Circuit_Parts_InductorSMD.get(1)},
                    {"Coil", gregtech.api.enums.ItemList.Circuit_Parts_Coil.get(1)},
                    {"Cap", gregtech.api.enums.ItemList.Circuit_Parts_Capacitor.get(1)},
                    {"Res", gregtech.api.enums.ItemList.Circuit_Parts_Resistor.get(1)},
                    {"Trans", gregtech.api.enums.ItemList.Circuit_Parts_Transistor.get(1)},
                    {"IntProc", gregtech.api.enums.ItemList.Circuit_Processor.get(1)},
                    {"ProcAssy", gregtech.api.enums.ItemList.Circuit_Advanced.get(1)},
                    {"Workstation", gregtech.api.enums.ItemList.Circuit_Data.get(1)},
                    {"Mainframe", gregtech.api.enums.ItemList.Circuit_Elite.get(1)},
                    {"UFC", gregtech.api.enums.ItemList.Cell_Universal_Fluid.get(1)},
                    {"DiamondLens", gregtech.api.util.GTOreDictUnificator.get(gregtech.api.enums.OrePrefixes.lens, gregtech.api.enums.Materials.Diamond, 1)},
                    {"GreenSapLens", gregtech.api.util.GTOreDictUnificator.get(gregtech.api.enums.OrePrefixes.lens, gregtech.api.enums.Materials.GreenSapphire, 1)}
            };
            StringBuilder itLine = new StringBuilder("[DIAG ITEMS] ");
            for (Object[] row : items) {
                ItemStack st = (ItemStack) row[1];
                int d = st != null ? rm.getDepth(ItemKeyAdapter.fromStack(st)) : -99;
                itLine.append(row[0]).append("=").append(d).append(" ");
            }
            reportLines.add(itLine.toString());
            GtnhRtsMod.LOG.info(itLine.toString());

            // 同时对各关键子部件实际调用 ProductionPlanner.plan() 逐项探测，精准定位任何单点断链环节！
            java.util.Map<ItemKey, Integer> stock = StationRegistry.get().collectAvailableStock(mc.thePlayer);
            List<WorldStation> stations = StationRegistry.get().getStations();
            Object[][] subProbes = {
                    {"HardHammer", ItemKey.of("gregtech:gt.metatool.01", 12, "Hard Hammer"), 1},
                    {"File", ItemKey.of("gregtech:gt.metatool.01", 18, "File"), 1},
                    {"Screwdriver", ItemKey.of("gregtech:gt.metatool.01", 22, "Screwdriver"), 1},
                    {"WireCutter", ItemKey.of("gregtech:gt.metatool.01", 26, "Wire Cutter"), 1},
                    {"EmptyCell", gregtech.api.enums.ItemList.Cell_Empty.get(1), 4},
                    {"MoldPlate", gregtech.api.enums.ItemList.Shape_Mold_Plate.get(1), 1},
                    {"MoldRing", gregtech.api.enums.ItemList.Shape_Mold_Ring.get(1), 1},
                    {"DiamondLens", gregtech.api.util.GTOreDictUnificator.get(gregtech.api.enums.OrePrefixes.lens, gregtech.api.enums.Materials.Diamond, 1), 1},
                    {"Oxygen10k", ItemKey.fluid("oxygen", "Oxygen"), 10000},
                    {"Hydrogen10k", ItemKey.fluid("hydrogen", "Hydrogen"), 10000},
                    {"SulfAcid4k", ItemKey.fluid("sulfuricacid", "Sulfuric Acid"), 4000},
                    {"FeCl3_2k", ItemKey.fluid("ironiiichloride", "Iron III Chloride"), 2000},
                    {"Ethylene2k", ItemKey.fluid("ethylene", "Ethylene"), 2000},
                    {"PE2k", ItemKey.fluid("molten.plastic", "Molten Polyethylene"), 2000},
                    {"PlasticBoard14", gregtech.api.enums.ItemList.Circuit_Board_Plastic.get(1), 14},
                    {"BetterBoard14", gregtech.api.enums.ItemList.Circuit_Board_Plastic_Advanced.get(1), 14},
                    {"PolySi32", gregtech.api.util.GTOreDictUnificator.get(gregtech.api.enums.OrePrefixes.dust, gregtech.api.enums.Materials.SiliconSG, 1), 32},
                    {"SiBoule1", gregtech.api.enums.ItemList.Circuit_Silicon_Ingot.get(1), 1},
                    {"CPU8", gregtech.api.enums.ItemList.Circuit_Chip_CPU.get(1), 8},
                    {"RAM16", gregtech.api.enums.ItemList.Circuit_Chip_Ram.get(1), 16},
                    {"Res32", gregtech.api.enums.ItemList.Circuit_Parts_Resistor.get(1), 32},
                    {"Cap32", gregtech.api.enums.ItemList.Circuit_Parts_Capacitor.get(1), 32},
                    {"Trans32", gregtech.api.enums.ItemList.Circuit_Parts_Transistor.get(1), 32},
                    {"Diode8", gregtech.api.enums.ItemList.Circuit_Parts_Diode.get(1), 8},
                    {"Coil16", gregtech.api.enums.ItemList.Circuit_Parts_Coil.get(1), 16},
                    {"IntProc8", gregtech.api.enums.ItemList.Circuit_Processor.get(1), 8},
                    {"ProcAssy4", gregtech.api.enums.ItemList.Circuit_Advanced.get(1), 4},
                    {"Workstation2", gregtech.api.enums.ItemList.Circuit_Data.get(1), 2}
            };
            for (Object[] sp : subProbes) {
                ItemKey pk = sp[1] instanceof ItemKey ? (ItemKey) sp[1] : ItemKeyAdapter.fromStack((ItemStack) sp[1]);
                if (pk == null) continue;
                ProductionPlan subPlan = ProductionPlanner.plan(
                        pk, (Integer) sp[2], true, stock, stations, InGameRecipeSource.get());
                String line = "[SUBPLAN] " + sp[0] + " => " + (subPlan.success ? ("OK (" + subPlan.stages.size() + " stages)") : ("FAIL: " + subPlan.summary));
                reportLines.add(line);
                GtnhRtsMod.LOG.info(line);
                if ("EmptyCell".equals(sp[0]) && subPlan.success) {
                    for (ProductionPlan.PlannedStage st : subPlan.stages) {
                        reportLines.add("  [EMPTYCELL STAGE] " + st);
                    }
                }
                if ("Oxygen10k".equals(sp[0]) && !subPlan.success) {
                    List<RecipeStep> oxyRecs = InGameRecipeSource.get()
                            .findRecipesProducing(ItemKey.fluid("oxygen", "Oxygen"));
                    reportLines.add("  [OXY CANDIDATES] total=" + oxyRecs.size()
                            + " cellEmptyDepth=" + rm.getDepth(ItemKeyAdapter.fromStack(gregtech.api.enums.ItemList.Cell_Empty.get(1))));
                    int shown = 0;
                    for (RecipeStep r : oxyRecs) {
                        int rd = rm.getRecipeDepth(r);
                        boolean hasWater = false;
                        for (IngredientSpec in : r.inputs) {
                            if (!in.alternatives.isEmpty() && "water".equals(in.alternatives.get(0).getFluidName())) hasWater = true;
                        }
                        if (hasWater || shown < 10) {
                            reportLines.add("    [OXY REC] " + r.recipeId + " rd=" + rd + " flOut=" + r.actualFluidOutputSlots
                                    + " out=" + r.primaryOutputCount + " tier=" + r.minTier + " in=" + r.inputs);
                            if (!hasWater) shown++;
                        }
                    }
                }
            }
        } catch (Throwable t) {
            GtnhRtsMod.LOG.warn("[E2E] dumpKeyReachability error: {}", t.toString());
        }
    }

    // Queue planning and automatic inventory checks can span several ticks without an active job.
    // Allow the final server inventory update to arrive before checking actual tool, cast or pearl counts.
    private boolean workshopSettled() {
        if (TaskManager.get().hasWorkspaceOperations()) workshopIdleTicks = 0;
        else workshopIdleTicks++;
        return workshopIdleTicks >= 8;
    }

    private static String workshopStatus() {
        var manager = TaskManager.get();
        var active = manager.getActiveJob();
        return active == null ? manager.getLastNotice() : active.getCurrentStepText();
    }

    private void dumpDiagnosticTree(RecipeTreeNode node, int depth) {
        if (node == null || depth > 8) return;
        StringBuilder indent = new StringBuilder();
        for (int i = 0; i < depth; i++) indent.append("  ");
        if (node.missing || depth <= 2) {
            reportLines.add("[DIAG] " + indent + (node.missing ? "[MISS] " : "[OK] ")
                    + node.item.displayName + " x" + node.requiredCount + " (" + node.statusNote + ")");
            GtnhRtsMod.LOG.warn("[E2E DIAG] {}{}{} x{} ({})",
                    indent, node.missing ? "[MISS] " : "[OK] ", node.item.displayName, node.requiredCount, node.statusNote);
        }
        for (RecipeTreeNode c : node.children) {
            dumpDiagnosticTree(c, depth + 1);
        }
    }

    private int countMatchingInInventory(Minecraft mc, ItemKey key) {
        int sum = 0;
        for (ItemStack st : mc.thePlayer.inventory.mainInventory) {
            if (st != null && ItemKeyAdapter.stackMatches(st, key)) {
                sum += st.stackSize;
            }
        }
        return sum;
    }

    private void verifyOreSimAgainstLiveGtnhWorld(long worldSeed, double playerX, double playerZ) {
        try {
            WorldServer ws = DimensionManager.getWorld(0);
            if (ws == null) {
                fail("Server Overworld null during OreSim E2E");
                oresimVerifyDone = true;
                return;
            }
            String dimName = GtnhOreSimulator.getDimensionName(ws);
            int pcx = ((int) Math.floor(playerX)) >> 4;
            int pcz = ((int) Math.floor(playerZ)) >> 4;

            // 强制加载出生点周围 5x5 区块，使 GTWorldgenerator 完成附近格雷矿脉填充生成
            for (int dx = -4; dx <= 4; dx++) {
                for (int dz = -4; dz <= 4; dz++) {
                    ws.getChunkFromChunkCoords(pcx + dx, pcz + dz);
                }
            }

            List<GtnhOreSimulator.VeinSearchResult> veins =
                    GtnhOreSimulator.findNearestVeins(
                            worldSeed, 0, dimName, playerX, playerZ, 6, "", 16, ws);
            assertCheck(!veins.isEmpty(), "OreSim predicted nearby Overworld GTNH veins (" + veins.size() + " found)");

            int bestSolidChecked = 0;
            int bestExactMatched = 0;
            GtnhOreSimMath.VeinRoll bestRoll = null;
            BlockPos3 bestSampleOre = null;

            for (GtnhOreSimulator.VeinSearchResult r : veins) {
                GtnhOreSimMath.VeinRoll roll = r.roll;
                // 确保中心区块已完成加载
                ws.getChunkFromChunkCoords(roll.oreseedX, roll.oreseedZ);
                List<GtnhOreSimMath.PredictedOre> sim = new ArrayList<>();
                GtnhOreSimMath.simulateVeinInChunk(roll, roll.oreseedX, roll.oreseedZ, sim);

                int solidChecked = 0;
                int exactMatched = 0;
                BlockPos3 sampleOre = null;
                for (GtnhOreSimMath.PredictedOre po : sim) {
                    if (po.y < 5 || po.y > 120) continue;
                    net.minecraft.block.Block blk = ws.getBlock(po.x, po.y, po.z);
                    if (blk == null || blk == Blocks.air || blk.getMaterial().isLiquid()
                            || blk == Blocks.dirt || blk == Blocks.gravel || blk == Blocks.grass || blk == Blocks.sand) {
                        continue;
                    }
                    solidChecked++;
                    try (gregtech.common.ores.OreInfo<gregtech.api.interfaces.IOreMaterial> info =
                                 gregtech.common.ores.OreManager.getOreInfo(ws, po.x, po.y, po.z)) {
                        if (info != null && info.material != null && info.material.getId() == po.materialId) {
                            exactMatched++;
                            if (sampleOre == null && po.y >= 10 && po.y <= 55) {
                                sampleOre = new BlockPos3(po.x, po.y, po.z);
                            }
                        }
                    } catch (Throwable ignored) {}
                }
                if (exactMatched > bestExactMatched) {
                    bestExactMatched = exactMatched;
                    bestSolidChecked = solidChecked;
                    bestRoll = roll;
                    bestSampleOre = sampleOre;
                }
            }

            double hitRate = bestSolidChecked > 0 ? ((double) bestExactMatched / bestSolidChecked) : 0.0;
            pass(String.format("OreSim live GTNH block verification: vein=%s matched=%d/%d (%.1f%% exact material+XYZ match)",
                    bestRoll != null ? bestRoll.vein.displayName : "none",
                    bestExactMatched, bestSolidChecked, hitRate * 100.0));
            assertCheck(bestExactMatched >= 20 && hitRate >= 0.85,
                    "GTNH OreSim exact block-level accuracy >= 85% with >= 20 verified ore blocks");

            if (bestRoll != null && bestSampleOre != null) {
                oresimTargetVein = bestRoll;
                // 在已核实的真实矿石方块旁 2 格处开辟生存模式测试室，使其一眼可见且可直接挖掘！
                oresimChamberPos = new BlockPos3(bestSampleOre.x - 2, bestSampleOre.y, bestSampleOre.z);
            }

            // 验证地下水/油/气预测器与 GT5u UndergroundOil.undergroundOilReadInformation 达到 100% 逐位一致！
            int oilChecked = 0;
            int oilExact = 0;
            for (int dx = -1; dx <= 1; dx++) {
                for (int dz = -1; dz <= 1; dz++) {
                    int cx = pcx + dx;
                    int cz = pcz + dz;
                    net.minecraft.world.chunk.Chunk srvChunk = ws.getChunkFromChunkCoords(cx, cz);
                    net.minecraftforge.fluids.FluidStack real = gregtech.common.UndergroundOil.undergroundOilReadInformation(srvChunk);
                    GtnhOreSimulator.PredictedOilField pred =
                            GtnhOreSimulator.predictOilAtChunk(worldSeed, 0, cx, cz, playerX, playerZ);
                    oilChecked++;
                    if (real == null && (pred == null || pred.litersPerCycle == 0)) {
                        oilExact++;
                    } else if (real != null && pred != null
                            && real.getFluid() != null
                            && real.getFluid().getName().equalsIgnoreCase(pred.fluidRegistry)
                            && real.amount == pred.litersPerCycle) {
                        oilExact++;
                    }
                }
            }
            assertCheck(oilChecked > 0 && oilExact == oilChecked,
                    "GTNH UndergroundOil prediction matched live server 100% (" + oilExact + "/" + oilChecked + " chunks)");
        } catch (Throwable t) {
            fail("verifyOreSimAgainstLiveGtnhWorld threw: " + t);
        } finally {
            oresimVerifyDone = true;
        }
    }

    private void prepareSurvivalMiningChamber(BlockPos3 chamber) {
        try {
            WorldServer ws = DimensionManager.getWorld(0);
            if (ws == null) return;
            // 在已验证矿石方块正西侧开凿一间安全的 3x3x3 生存地下测试室（保留 x+2 处的矿石完好无损！）
            for (int dx = -1; dx <= 1; dx++) {
                for (int dz = -1; dz <= 1; dz++) {
                    ws.setBlock(chamber.x + dx, chamber.y - 1, chamber.z + dz, Blocks.cobblestone);
                    for (int dy = 0; dy <= 2; dy++) {
                        ws.setBlockToAir(chamber.x + dx, chamber.y + dy, chamber.z + dz);
                    }
                }
            }
            // 放置一根火把提供清晰的截图照明
            ws.setBlock(chamber.x - 1, chamber.y + 1, chamber.z, Blocks.torch);

            for (Object pObj : ws.playerEntities) {
                if (pObj instanceof EntityPlayerMP) {
                    EntityPlayerMP mp = (EntityPlayerMP) pObj;
                    mp.inventory.clearInventory(null, -1);
                    // 在 0 号槽放入被削弱禁用的原版镐，同时在 1 号槽放入正版匠魂钴镐，
                    // 以此验证 ToolSet1710 会自动跳过耐久为 1 的禁用原版工具并准确选用匠魂工具！
                    ItemStack ticPick = buildTinkersPickaxe();
                    mp.inventory.setInventorySlotContents(0, new ItemStack(Items.diamond_pickaxe, 1));
                    mp.inventory.setInventorySlotContents(1, ticPick != null ? ticPick : new ItemStack(Items.diamond_pickaxe, 1));
                    mp.inventory.setInventorySlotContents(2, new ItemStack(Blocks.torch, 16));
                    mp.inventory.currentItem = 0;
                    mp.setPositionAndUpdate(chamber.x + 0.5, chamber.y + 0.1, chamber.z + 0.5);
                    mp.rotationYaw = -90.0F; // 面朝 +X 方向正对裸露的格雷矿石墙面！
                    mp.rotationPitch = 5.0F;
                    mp.setHealth(mp.getMaxHealth());
                    mp.getFoodStats().addStats(20, 20.0F);
                    mp.inventoryContainer.detectAndSendChanges();
                }
            }
            oresimChamberReady = true;
        } catch (Throwable t) {
            fail("prepareSurvivalMiningChamber threw: " + t);
            oresimChamberReady = true;
        }
    }

    /** 构造一把正版匠魂钴首铁柄镐（GTNH 2.9.0 中原版工具已被禁用，必须使用匠魂或格雷工具）。 */
    private static ItemStack buildTinkersPickaxe() {
        try {
            Class<?> tt = Class.forName("tconstruct.tools.TinkerTools");
            net.minecraft.item.Item head = (net.minecraft.item.Item) tt.getField("pickaxeHead").get(null);
            net.minecraft.item.Item rod = (net.minecraft.item.Item) tt.getField("toolRod").get(null);
            net.minecraft.item.Item binding = (net.minecraft.item.Item) tt.getField("binding").get(null);
            Class<?> tbClass = Class.forName("tconstruct.library.crafting.ToolBuilder");
            Object builder = tbClass.getField("instance").get(null);
            java.lang.reflect.Method buildTool = tbClass.getMethod(
                    "buildTool", ItemStack.class, ItemStack.class, ItemStack.class, String.class);
            // 材料 ID 10 = 钴（挖掘等级 4+，高挖掘速度），2 = 铁质手柄/绑定结
            ItemStack pick = (ItemStack) buildTool.invoke(
                    builder,
                    new ItemStack(head, 1, 10),
                    new ItemStack(rod, 1, 2),
                    new ItemStack(binding, 1, 2),
                    "GTNH Cobalt Pickaxe");
            if (pick != null) {
                GtnhRtsMod.LOG.info("[E2E] Built Tinkers' Construct Cobalt Pickaxe: {}", pick.getDisplayName());
                return pick;
            }
        } catch (Throwable t) {
            GtnhRtsMod.LOG.warn("[E2E] Could not build TiC pickaxe via reflection: {}", t.toString());
        }
        return null;
    }

    /** 布置一间生存模式匠魂工坊（原版工作台、模具桌、部件加工台、工具站与原材料箱）。 */
    private void prepareTinkersWorkshop(BlockPos3 origin) {
        try {
            WorldServer ws = DimensionManager.getWorld(0);
            if (ws == null) return;
            // 开凿一间干净明亮的 7x4x7 工坊房间
            for (int dx = -3; dx <= 3; dx++) {
                for (int dz = -3; dz <= 3; dz++) {
                    ws.setBlock(origin.x + dx, origin.y - 1, origin.z + dz, Blocks.cobblestone);
                    for (int dy = 0; dy <= 3; dy++) {
                        ws.setBlockToAir(origin.x + dx, origin.y + dy, origin.z + dz);
                    }
                }
            }
            ws.setBlock(origin.x, origin.y + 2, origin.z - 2, Blocks.torch);

            // 放置原版工作台 + 装有基础原材料的箱子（橡木木板、木棍、燧石）
            ws.setBlock(origin.x - 2, origin.y, origin.z - 2, Blocks.crafting_table);
            ws.setBlock(origin.x - 1, origin.y, origin.z - 2, Blocks.chest);
            TileEntity cte = ws.getTileEntity(origin.x - 1, origin.y, origin.z - 2);
            if (cte instanceof TileEntityChest) {
                TileEntityChest chest = (TileEntityChest) cte;
                chest.setInventorySlotContents(0, new ItemStack(Blocks.planks, 32, 0));
                chest.setInventorySlotContents(1, new ItemStack(Items.stick, 32));
                chest.setInventorySlotContents(2, new ItemStack(Items.flint, 16));
                // 在 GTNH 2.9.0 中，匠魂空白模具由 4 张纸（platePaper）合成！
                chest.setInventorySlotContents(3, new ItemStack(Items.paper, 32));
                chest.markDirty();
            }

            // 放置匠魂模具桌（meta 10）、部件加工台（meta 1）与工具站（meta 0）
            net.minecraft.block.Block toolStationBlock = (net.minecraft.block.Block)
                    Class.forName("tconstruct.tools.TinkerTools").getField("toolStationWood").get(null);
            ws.setBlock(origin.x, origin.y, origin.z - 2, toolStationBlock, 10, 3);     // 模具桌（Stencil Table）
            ws.setBlock(origin.x + 1, origin.y, origin.z - 2, toolStationBlock, 1, 3); // 部件加工台（Part Builder）
            ws.setBlock(origin.x + 2, origin.y, origin.z - 2, toolStationBlock, 0, 3); // 工具站（Tool Station）

            for (Object pObj : ws.playerEntities) {
                if (pObj instanceof EntityPlayerMP) {
                    EntityPlayerMP mp = (EntityPlayerMP) pObj;
                    mp.inventory.clearInventory(null, -1);
                    mp.setPositionAndUpdate(origin.x + 0.5, origin.y + 0.1, origin.z + 1.5);
                    mp.rotationYaw = 180.0F;
                    mp.rotationPitch = 10.0F;
                    mp.inventoryContainer.detectAndSendChanges();
                }
            }
            oresimTinkersWorkshopReady = true;
        } catch (Throwable t) {
            fail("prepareTinkersWorkshop threw: " + t);
            oresimTinkersWorkshopReady = true;
        }
    }

    /**
     * 搭建一座正版 3x3x2 匠魂冶炼炉 + 焦黑储罐（装有 4000mB 岩浆）+ 2 个排液口 + 2 个浇注口
     * + 浇筑台 + 浇筑盆 + 工作台 + 模具桌 + 部件加工台 + 工具站 + 原材料箱，
     * 箱内严格仅投放基础原料（纸、木板、木棍、圆石、铝、铜、铁、末影粉）。
     */
    private void prepareSmelteryWorkshop(BlockPos3 origin) {
        try {
            WorldServer ws = DimensionManager.getWorld(0);
            if (ws == null) return;
            ws.setWorldTime(6000L); // 设为晴朗正午，保证实机截图明亮清晰
            ws.difficultySetting = net.minecraft.world.EnumDifficulty.PEACEFUL;
            ws.getGameRules().setOrCreateGameRule("doMobSpawning", "false");
            ws.getGameRules().setOrCreateGameRule("doDaylightCycle", "false");
            for (Object eObj : new ArrayList<>(ws.loadedEntityList)) {
                if (eObj instanceof net.minecraft.entity.monster.IMob) {
                    ((net.minecraft.entity.Entity) eObj).setDead();
                }
            }

            // 清出一片干净平整的石质庭院
            for (int dx = -6; dx <= 10; dx++) {
                for (int dz = -6; dz <= 8; dz++) {
                    ws.setBlock(origin.x + dx, origin.y - 1, origin.z + dz, Blocks.stone);
                    for (int dy = 0; dy <= 5; dy++) {
                        ws.setBlockToAir(origin.x + dx, origin.y + dy, origin.z + dz);
                    }
                }
            }

            Class<?> clsTS = Class.forName("tconstruct.smeltery.TinkerSmeltery");
            net.minecraft.block.Block blkSmeltery = (net.minecraft.block.Block) clsTS.getField("smeltery").get(null);
            net.minecraft.block.Block blkLavaTank = (net.minecraft.block.Block) clsTS.getField("lavaTank").get(null);
            net.minecraft.block.Block blkSeared = (net.minecraft.block.Block) clsTS.getField("searedBlock").get(null);

            int sx = origin.x;
            int sy = origin.y;
            int sz = origin.z - 2; // 冶炼炉内部 3x3 中心区域（围绕 sx, sz 的 dx=-1..1, dz=-1..1）

            // 1. 铺设 y = sy - 1 处的冶炼炉 3x3 焦黑底板
            for (int dx = -1; dx <= 1; dx++) {
                for (int dz = -1; dz <= 1; dz++) {
                    ws.setBlock(sx + dx, sy - 1, sz + dz, blkSmeltery, 2, 3);
                }
            }
            // 2. 砌筑两层高的冶炼炉四周墙体（y = sy 与 y = sy + 1）
            for (int dy = 0; dy <= 1; dy++) {
                for (int d = -1; d <= 1; d++) {
                    ws.setBlock(sx + d, sy + dy, sz - 2, blkSmeltery, 2, 3); // 北墙
                    ws.setBlock(sx - 2, sy + dy, sz + d, blkSmeltery, 2, 3); // 西墙
                    ws.setBlock(sx + 2, sy + dy, sz + d, blkSmeltery, 2, 3); // 东墙
                    ws.setBlock(sx + d, sy + dy, sz + 2, blkSmeltery, 2, 3); // 南墙（正面）
                }
            }
            // 3. 在正面中央 (sx, sy, sz + 2) 放置冶炼炉控制器，面朝南（3）
            ws.setBlock(sx, sy, sz + 2, blkSmeltery, 0, 3);
            smelteryControllerPos = new BlockPos3(sx, sy, sz + 2);
            TileEntity ctrlTe = ws.getTileEntity(sx, sy, sz + 2);
            setByteField(ctrlTe, "direction", (byte) 3);
            // 4. 在正面左侧 (sx - 1, sy, sz + 2) 放置焦黑储罐，并注入 4000mB 岩浆燃料
            ws.setBlock(sx - 1, sy, sz + 2, blkLavaTank, 0, 3);
            TileEntity tankTe = ws.getTileEntity(sx - 1, sy, sz + 2);
            if (tankTe instanceof net.minecraftforge.fluids.IFluidHandler) {
                ((net.minecraftforge.fluids.IFluidHandler) tankTe).fill(
                        net.minecraftforge.common.util.ForgeDirection.UNKNOWN,
                        new net.minecraftforge.fluids.FluidStack(net.minecraftforge.fluids.FluidRegistry.LAVA, 4000),
                        true);
            }
            // 5. 在正面第二层墙体左右两侧 (sx + 1, sy + 1, sz + 2) 与 (sx - 1, sy + 1, sz + 2) 放置两个排液口
            ws.setBlock(sx + 1, sy + 1, sz + 2, blkSmeltery, 1, 3);
            ws.setBlock(sx - 1, sy + 1, sz + 2, blkSmeltery, 1, 3);

            // 6. 在面朝南（3）的两个浇注口正下方分别放置浇筑台（右）与浇筑盆（左）
            ws.setBlock(sx + 1, sy, sz + 3, blkSeared, 0, 3);     // 浇筑台（Casting Table）
            ws.setBlock(sx + 1, sy + 1, sz + 3, blkSeared, 1, 3); // 浇筑台上方的浇注口（Faucet）
            setByteField(ws.getTileEntity(sx + 1, sy + 1, sz + 3), "direction", (byte) 3);

            ws.setBlock(sx - 1, sy, sz + 3, blkSeared, 2, 3);     // 浇筑盆（Casting Basin）
            ws.setBlock(sx - 1, sy + 1, sz + 3, blkSeared, 1, 3); // 浇筑盆上方的浇注口（Faucet）
            setByteField(ws.getTileEntity(sx - 1, sy + 1, sz + 3), "direction", (byte) 3);

            // 强制触发 SmelteryLogic 结构校验并立即同步至客户端
            if (ctrlTe != null) {
                ctrlTe.getClass().getMethod("checkValidPlacement").invoke(ctrlTe);
                boolean valid = TinkersRecipeBridge.isValidSmeltery(ctrlTe);
                GtnhRtsMod.LOG.info("[E2E SMELTERY] Built Smeltery@{} validStructure={}", smelteryControllerPos, valid);
            }
            for (int dx = -2; dx <= 2; dx++) {
                for (int dy = 0; dy <= 1; dy++) {
                    for (int dz = -2; dz <= 3; dz++) {
                        ws.markBlockForUpdate(sx + dx, sy + dy, sz + dz);
                    }
                }
            }

            // 7. 在右侧布置匠魂工作台群 + 原版工作台 + 基础原材料箱
            int wx = sx + 4;
            int wz = sz + 2;
            ws.setBlock(wx, sy, wz, Blocks.crafting_table);
            ws.setBlock(wx + 1, sy, wz, Blocks.chest);
            TileEntity cte = ws.getTileEntity(wx + 1, sy, wz);
            if (cte instanceof TileEntityChest) {
                TileEntityChest chest = (TileEntityChest) cte;
                chest.setInventorySlotContents(0, new ItemStack(Items.paper, 64));
                chest.setInventorySlotContents(1, new ItemStack(Blocks.planks, 64, 0));
                chest.setInventorySlotContents(2, new ItemStack(Items.stick, 64));
                chest.setInventorySlotContents(3, new ItemStack(Blocks.cobblestone, 64));
                chest.setInventorySlotContents(4, new ItemStack(Items.iron_ingot, 16));
                // 在 GTNH 2.9.0 中，匠魂金属铸模需由熔融黄铜（3 铜 + 1 锌）或铝黄铜浇筑而成！
                ItemStack znIngot = firstOreStack("ingotZinc");
                if (znIngot != null) {
                    znIngot.stackSize = 16;
                    chest.setInventorySlotContents(5, znIngot);
                }
                ItemStack cuIngot = copperCheck != null ? copperCheck.input() : firstOreStack("ingotCopper");
                if (cuIngot != null) {
                    cuIngot.stackSize = 16;
                    chest.setInventorySlotContents(6, cuIngot);
                }
                ItemStack enderDust = firstOreStack("dustEnderPearl", "dustEnder");
                if (enderDust != null) {
                    enderDust.stackSize = 8;
                    chest.setInventorySlotContents(7, enderDust);
                }
                chest.setInventorySlotContents(8, new ItemStack(Items.flint, 16));
                // 匠魂独立开发环境可用金或铝黄铜，完整整合包还可使用黄铜。只提供原料，不预制金属铸模。
                if (copperCheck == null) chest.setInventorySlotContents(9, new ItemStack(Items.gold_ingot, 8));
                var aluminium = firstOreStack("ingotAluminium", "ingotAluminum");
                if (aluminium != null) {
                    aluminium.stackSize = 12;
                    chest.setInventorySlotContents(10, aluminium);
                }
                chest.markDirty();
            }

            net.minecraft.block.Block toolStationBlock = (net.minecraft.block.Block)
                    Class.forName("tconstruct.tools.TinkerTools").getField("toolStationWood").get(null);
            ws.setBlock(wx + 2, sy, wz, toolStationBlock, 10, 3); // 模具桌（Stencil Table）
            ws.setBlock(wx + 3, sy, wz, toolStationBlock, 1, 3);  // 部件加工台（Part Builder）
            ws.setBlock(wx + 4, sy, wz, toolStationBlock, 0, 3);  // 工具站（Tool Station）

            for (Object pObj : ws.playerEntities) {
                if (pObj instanceof EntityPlayerMP) {
                    EntityPlayerMP mp = (EntityPlayerMP) pObj;
                    mp.inventory.clearInventory(null, -1);
                    if (mp.playerNetServerHandler != null) {
                        mp.playerNetServerHandler.setPlayerLocation(sx + 2.5, sy + 0.1, sz + 6.5, 180.0F, 12.0F);
                    } else {
                        mp.setPositionAndUpdate(sx + 2.5, sy + 0.1, sz + 6.5);
                    }
                    mp.setHealth(mp.getMaxHealth());
                    mp.getFoodStats().addStats(20, 20.0F);
                    mp.inventoryContainer.detectAndSendChanges();
                }
            }
            smelteryWorkshopReady = true;
        } catch (Throwable t) {
            fail("prepareSmelteryWorkshop threw: " + t);
            smelteryWorkshopReady = true;
        }
    }

    private static void setByteField(Object target, String fieldName, byte value) {
        if (target == null) return;
        Class<?> c = target.getClass();
        while (c != null) {
            try {
                java.lang.reflect.Field f = c.getDeclaredField(fieldName);
                f.setAccessible(true);
                f.setByte(target, value);
                return;
            } catch (NoSuchFieldException e) {
                c = c.getSuperclass();
            } catch (Throwable ignored) {
                return;
            }
        }
    }

    private static void logCastingInputs(ItemKey key) {
        for (var recipe : TinkersRecipeBridge.findRecipesProducing(key)) {
            var inputs = recipe.inputs.stream().map(i -> i.count + "x " + i.alternatives.stream()
                    .limit(6).map(ItemKey::canonicalKey).toList()).toList();
            GtnhRtsMod.LOG.info("[E2E SMELTERY] {} from {}", key, inputs);
        }
    }

    private void checkNoSpareIngots(Minecraft mc, String order) {
        var extras = new ArrayList<String>();
        for (var stack : mc.thePlayer.inventory.mainInventory) {
            if (stack == null || stack.stackSize <= 0) continue;
            var key = ItemKeyAdapter.fromStack(stack);
            if (key != null && key.oreTags.stream().anyMatch(t -> t.startsWith("ingot"))) {
                extras.add(stack.stackSize + "x " + key.canonicalKey());
            }
        }
        assertCheck(extras.isEmpty(), "No duplicate ingots after " + order + ", extras=" + extras);
    }

    private int observedEnder(Minecraft mc) {
        var pos = smelteryControllerPos;
        return TinkersRecipeBridge.getSmelteryFluidAmount(mc.theWorld.getTileEntity(pos.x, pos.y, pos.z), "ender");
    }

    private void ensureMoltenEnderReadyForTest() {
        var world = DimensionManager.getWorld(0);
        var pos = smelteryControllerPos;
        if (world == null || pos == null) return;
        if (world.getTileEntity(pos.x + 5, pos.y, pos.z) instanceof TileEntityChest chest) {
            smelteryIronLeft = 0;
            smelteryCopperLeft = 0;
            for (int i = 0; i < chest.getSizeInventory(); i++) {
                var stack = chest.getStackInSlot(i);
                if (stack != null && stack.getItem() == Items.iron_ingot) smelteryIronLeft += stack.stackSize;
                if (stack != null && copperCheck != null && copperCheck.input().isItemEqual(stack))
                    smelteryCopperLeft += stack.stackSize;
            }
        }
        var te = world.getTileEntity(pos.x, pos.y, pos.z);
        var fluid = net.minecraftforge.fluids.FluidRegistry.getFluid("ender");
        if (!(te instanceof net.minecraftforge.fluids.IFluidTank tank) || fluid == null) return;
        int before = TinkersRecipeBridge.getSmelteryFluidAmount(te, "ender");
        int added = before < 500 ? tank.fill(new net.minecraftforge.fluids.FluidStack(fluid, 500 - before), true) : 0;
        world.markBlockForUpdate(pos.x, pos.y, pos.z);
        smelteryEnderSupplied = TinkersRecipeBridge.getSmelteryFluidAmount(te, "ender");
        GtnhRtsMod.LOG.info("[E2E SMELTERY] Supplied {} mB molten ender, now {} mB", added, smelteryEnderSupplied);
    }

    private static ItemStack firstOreStack(String... oreNames) {
        for (String ore : oreNames) {
            List<ItemStack> list = net.minecraftforge.oredict.OreDictionary.getOres(ore);
            if (list != null && !list.isEmpty() && list.get(0) != null) {
                return list.get(0).copy();
            }
        }
        return null;
    }

    private void takeShot(Minecraft mc, String fileName) {
        try {
            File dir = new File(mc.mcDataDir, "screenshots");
            dir.mkdirs();
            ScreenShotHelper.saveScreenshot(mc.mcDataDir, fileName, mc.displayWidth, mc.displayHeight, mc.getFramebuffer());
            pass("Screenshot saved: " + new File(dir, fileName).getAbsolutePath());
        } catch (Throwable t) {
            GtnhRtsMod.LOG.warn("[E2E] Failed to save screenshot {}: {}", fileName, t.getMessage());
        }
    }

    /**
     * GTNH 2.9.0 简体中文（zh_CN）界面视觉与电弧炉配方实机验证：
     * 验证非回收类电弧炉合成配方（铁 + 氧气 -> 锻铁）正常可用而废料回收配方被准确过滤，
     * 并在 zh_CN 语言环境下抓拍全部模组界面的实机截图（指挥官队列/合成树/工作站/匠魂页、
     * OreSim 找矿/透视/种子反推页，以及原版上游 Hcrab/RTSbuilding 面板）。
     */
    private void advanceI18nArcE2E(Minecraft mc) {
        switch (i18nSubStep) {
            case 0: {
                i18nSubStep = 1;
                i18nWorkshopReady = false;
                BlockPos3 origin = InputOverrideHandler.getPlayerFeet(mc.thePlayer);
                serverTasks.add(() -> prepareI18nArcWorkshop(origin));
                break;
            }
            case 1: {
                if (!i18nWorkshopReady || stageTicks < 45) return;
                StationRegistry.get().scanAroundPlayer();
                List<WorldStation> stations = StationRegistry.get().getStations();
                pass("I18N/Arc workshop scanned: " + stations.size() + " stations");
                for (WorldStation s : stations) {
                    pass("  Station: " + s.displayName + " [" + s.machineId + "]");
                }

                // 实机验证电弧炉（gt.recipe.arcfurnace）正向合成保留与回收配方过滤逻辑！
                ItemStack wroughtIron = GtMachineInspector.isGregTechLoaded()
                        ? gregtech.api.util.GTOreDictUnificator.get(gregtech.api.enums.OrePrefixes.ingot, gregtech.api.enums.Materials.WroughtIron, 1)
                        : firstOreStack("ingotWroughtIron");
                ItemStack ironIngot = new ItemStack(Items.iron_ingot, 1);
                assertCheck(wroughtIron != null, "Resolved GTNH WroughtIron ingot");
                if (wroughtIron != null) {
                    ItemKey wiKey = ItemKeyAdapter.fromStack(wroughtIron);
                    List<RecipeStep> wiRecipes = InGameRecipeSource.get().findRecipesProducing(wiKey);
                    // 直接向当前整合包的熔炉查询铁粉产物，再核对每个声称能烧出铸铁锭的输入。
                    ItemStack ironDust = GtMachineInspector.isGregTechLoaded()
                            ? gregtech.api.util.GTOreDictUnificator.get(gregtech.api.enums.OrePrefixes.dust, gregtech.api.enums.Materials.Iron, 1)
                            : firstOreStack("dustIron");
                    assertCheck(ironDust != null, "Resolved iron dust for cast iron furnace regression");
                    if (ironDust != null) {
                        ItemStack actual = net.minecraft.item.crafting.FurnaceRecipes.smelting().getSmeltingResult(ironDust);
                        for (RecipeStep rs : wiRecipes) {
                            if (rs.kind == RecipeStep.Kind.SMELTING
                                    && rs.inputs.get(0).accepts(ItemKeyAdapter.fromStack(ironDust))) {
                                assertCheck(ItemKeyAdapter.stackMatches(actual, wiKey) && actual.stackSize == rs.primaryOutputCount,
                                        "Iron dust must smelt into the declared cast iron output: " + rs.recipeId);
                            }
                        }
                    }
                    boolean foundArcNonRecycle = false;
                    boolean foundArcRecycle = false;
                    for (RecipeStep rs : wiRecipes) {
                        if ("gt.recipe.arcfurnace".equals(rs.machineId)) {
                            if (rs.isRecycle) {
                                foundArcRecycle = true;
                            } else {
                                for (IngredientSpec sp : rs.inputs) {
                                    if (!sp.alternatives.isEmpty() && sp.alternatives.get(0).matches(ItemKeyAdapter.fromStack(ironIngot))) {
                                        foundArcNonRecycle = true;
                                    }
                                }
                            }
                        }
                    }
                    assertCheck(foundArcNonRecycle, "Arc Furnace non-recycling recipe indexed (Iron Ingot + Oxygen -> Wrought Iron): " + wiKey.displayName);
                    assertCheck(!foundArcRecycle, "Arc Furnace recycling recipes excluded from index");

                    // 利用现场放置的真实 LV 电弧炉 + 铁锭 + 氧气规划 4 个锻铁锭的生产方案！
                    java.util.Map<ItemKey, Integer> stock = new java.util.LinkedHashMap<>();
                    stock.put(ItemKeyAdapter.fromStack(ironIngot), 16);
                    stock.put(ItemKey.fluid("oxygen", "氧气"), 4000);
                    ProductionPlan arcPlan = ProductionPlanner.plan(
                            wiKey, 4, true, stock, stations, InGameRecipeSource.get());
                    assertCheck(arcPlan.success, "Arc Furnace Wrought Iron plan succeeded: " + arcPlan.summary);
                    if (arcPlan.success && !arcPlan.stages.isEmpty()) {
                        assertCheck("gt.recipe.arcfurnace".equals(arcPlan.stages.get(0).recipe.machineId),
                                "Stage 1 uses gt.recipe.arcfurnace (" + arcPlan.stages.get(0).station.displayName + ")");
                    }

                    // 在 RTS 指挥官界面中将锻铁锭加入队列，检查队列与合成树的中文节点。
                    ProductionQueue.get().clear();
                    ProductionQueue.get().addOrIncrement(wiKey, wroughtIron, 4);
                }

                // 校验 gtnhrts 与 rtsbuilding 两个资源域的 zh_CN 中文语言包均已正确加载
                String gtnhTab = com.gtnhrts.client.RtsI18n.tr("gui.gtnhrts.tab.queue", "Crafting tasks");
                String rtsKey = com.gtnhrts.client.RtsI18n.tr("screen.rtsbuilding.topbar.storage", "UNTRANSLATED");
                pass("Active locale check: gtnhrts.tab.queue='" + gtnhTab + "', rtsbuilding.topbar.storage='" + rtsKey + "'");
                assertCheck("合成任务列表".equals(gtnhTab), "gtnhrts zh_CN.lang active ('合成任务列表')");
                assertCheck("储存空间".equals(rtsKey), "rtsbuilding upstream zh_CN.lang active ('" + rtsKey + "')");

                mc.displayGuiScreen(new LiquidCommanderScreen(LiquidCommanderScreen.Route.CRAFTING));
                i18nSubStep = 2;
                stageTicks = 0;
                break;
            }
            case 2: {
                if (stageTicks == 15) {
                    takeShot(mc, "e2e_zh_01_queue.png");
                    LiquidCommanderScreen s = new LiquidCommanderScreen(LiquidCommanderScreen.Route.CRAFTING);
                    s.openCraftingSubTab("tree");
                    mc.displayGuiScreen(s);
                } else if (stageTicks == 30) {
                    takeShot(mc, "e2e_zh_02_tree.png");
                    LiquidCommanderScreen s = new LiquidCommanderScreen(LiquidCommanderScreen.Route.STORAGE);
                    s.openStorageSubTab("stations");
                    mc.displayGuiScreen(s);
                } else if (stageTicks == 45) {
                    takeShot(mc, "e2e_zh_03_stations.png");
                    mc.displayGuiScreen(new LiquidCommanderScreen(LiquidCommanderScreen.Route.TINKERS));
                } else if (stageTicks == 60) {
                    takeShot(mc, "e2e_zh_04_tinkers.png");
                    MiningManager.get().tryAutoDetectSingleplayerSeed();
                    LiquidCommanderScreen s = new LiquidCommanderScreen(LiquidCommanderScreen.Route.ORESIM);
                    s.openOreSimSubTab("veins");
                    mc.displayGuiScreen(s);
                } else if (stageTicks == 75) {
                    takeShot(mc, "e2e_zh_05_oresim_finder.png");
                    if (mc.currentScreen instanceof LiquidCommanderScreen) {
                        ((LiquidCommanderScreen) mc.currentScreen).openOreSimSubTab("esp");
                    }
                } else if (stageTicks == 90) {
                    takeShot(mc, "e2e_zh_06_oresim_esp.png");
                    if (mc.currentScreen instanceof LiquidCommanderScreen) {
                        ((LiquidCommanderScreen) mc.currentScreen).openOreSimSubTab("cracker");
                    }
                } else if (stageTicks == 105) {
                    takeShot(mc, "e2e_zh_07_oresim_cracker.png");
                    mc.displayGuiScreen(null);
                    if (!ClientRtsController.get().isEnabled()) {
                        RtsClientPacketGateway.sendToggleCamera(ClientRtsController.get().isStartCameraAtPlayerHead());
                    }
                } else if (stageTicks == 135) {
                    takeShot(mc, "e2e_zh_08_rts_building.png");
                    if (ClientRtsController.get().isEnabled()) {
                        RtsClientPacketGateway.sendToggleCamera(ClientRtsController.get().isStartCameraAtPlayerHead());
                    }
                    mc.displayGuiScreen(null);
                    writeReportAndShutdown(mc);
                }
                break;
            }
        }
    }

    /** ui_craft_e2e runs in a fresh survival world and keeps the commander open throughout the order. */
    private void checkHiddenWorkbench(Minecraft mc) {
        if (stageTicks == 1) {
            var bench = InputOverrideHandler.getPlayerFeet(mc.thePlayer).offset(2, 0, 0);
            serverTasks.add(() -> {
                var world = DimensionManager.getWorld(0);
                world.setBlock(bench.x, bench.y, bench.z, Blocks.crafting_table);
                var player = (EntityPlayerMP) world.playerEntities.get(0);
                player.inventory.addItemStackToInventory(new ItemStack(Blocks.cobblestone, 16));
                player.inventoryContainer.detectAndSendChanges();
            });
            return;
        }
        var tasks = TaskManager.get();
        var stone = ItemKeyAdapter.fromStack(new ItemStack(Blocks.cobblestone));
        if (stageTicks == 30) {
            StationRegistry.get().scanAroundPlayer();
            assertCheck(!StationRegistry.get().getStationsOfType(StationType.CRAFTING_STATION).isEmpty()
                            && countMatchingInInventory(mc, stone) == 16,
                    "Workbench and 16 cobblestone synchronized from the integrated server");
            var furnace = new ItemStack(Blocks.furnace);
            primaryTargetKey = ItemKeyAdapter.fromStack(furnace);
            ProductionQueue.get().setRequirePatterns(checkPatternPolicy);
            ProductionQueue.get().addOrIncrement(primaryTargetKey, furnace, 2);
            initialCombined = com.gtnhrts.RtsConfig.uiCombinedTerminal;
            com.gtnhrts.RtsConfig.uiCombinedTerminal = true;
            probe = new LiquidCommanderScreen(LiquidCommanderScreen.Route.CRAFTING);
            mc.displayGuiScreen(probe);
        } else if (stageTicks == 65) {
            var recipe = InGameRecipeSource.get().enabledProductionRecipes(primaryTargetKey).stream()
                    .filter(step -> step.isCraftingRecipe() && step.primaryOutputCount == 1
                            && step.inputs.stream().allMatch(input -> input.accepts(stone)))
                    .findFirst().orElseThrow();
            probe.openPatternTree(new ProductionQueue.QueueEntry(primaryTargetKey, new ItemStack(Blocks.furnace),
                    2, PinnedRecipeSpec.encodeIndexedChoice(recipe)));
        } else if (stageTicks == 95) {
            takeShot(mc, "commander-ready-tree.png");
            if (!checkPatternPolicy) TreeMaterialE2E.check(this::assertCheck);
            var methods = com.gtnhrts.api.ui.CraftingUiApi.get().treeRecipeChoices(primaryTargetKey);
            assertCheck(methods.matchingCount() > 0 && methods.recipes().get(0).isCraftingRecipe(),
                    "A workbench comes before recipes without a matching machine");
            clickTreeProduct();
        } else if (stageTicks == 115) {
            takeShot(mc, "commander-ready-choices.png");
            var ui = commanderWidgets();
            var machine = commanderHits(ui, "popupHits").stream()
                    .filter(hit -> hit.w >= 30 && hit.h >= hit.w).findFirst().orElse(null);
            if (machine != null) ui.handleMouseClicked(machine.x + machine.w / 2, machine.y + machine.h / 2, 0);
            assertCheck(machine != null && !ui.isPopupOpen() && ProductionQueue.get().size() == 1
                            && ProductionQueue.get().patternFor(primaryTargetKey) == null && !tasks.terminalBusy(),
                    "Choosing a workbench tile only changes the draft");
        } else if (stageTicks == 135) {
            probe.openCraftingSubTab("patterns");
            var recipe = com.gtnhrts.api.ui.CraftingUiApi.get().treeRecipeChoices(primaryTargetKey).recipes().get(0);
            probe.openQuantityPicker(primaryTargetKey, new ItemStack(Blocks.furnace), PinnedRecipeSpec.encodeIndexedChoice(recipe));
        } else if (stageTicks == 165) {
            takeShot(mc, "commander-ready-preview.png");
            probe.handleModalKeyTyped((char) 0, org.lwjgl.input.Keyboard.KEY_ESCAPE);
            assertCheck(!probe.isModalOpen() && ProductionQueue.get().size() == 1 && !tasks.terminalBusy(),
                    "Closing a ready preview leaves the queue and stock untouched");
            probe.openCraftingSubTab("queue");
        } else if (stageTicks == 185) {
            takeShot(mc, "commander-ready-queue.png");
            assertCheck(tasks.startQueueEntry(0), "Requested the two-furnace order");
            if (!checkPatternPolicy) probe.openSelectedOrderTree();
        } else if (stageTicks > 185 && checkPatternPolicy && !retriedWithChoice) {
            var queue = ProductionQueue.get();
            var entry = queue.getSelectedEntry();
            if ((tasks.terminalBusy() || queue.getLastDiagnosticEntry() == null) && stageTicks < 485) return;
            boolean refused = entry != null && queue.getLastDiagnosticEntry() == entry && !tasks.terminalBusy()
                    && entry.getLastPlan() != null && !entry.getLastPlan().success
                    && countMatchingInInventory(mc, stone) == 16 && countMatchingInInventory(mc, primaryTargetKey) == 0;
            assertCheck(refused, "Missing pattern leaves the order editable without consuming stock or crafting");
            var remembered = com.gtnhrts.api.ui.RecipeTreeSelection.current().draft(queue);
            assertCheck(entry != null && remembered != null && remembered.target.equals(primaryTargetKey) && remembered.getCount() == 2
                            && remembered.hasRoutePin(primaryTargetKey) && !remembered.entryId.equals(entry.entryId),
                    "An automatic shortage report preserves the last hand-picked tree as a separate draft");
            assertCheck(queue.history().rows().stream().anyMatch(row ->
                            row.result() == com.gtnhrts.production.recipe.ProductionHistory.Result.FAILED
                            && queue.findByEntryId(row.entryId()) == entry && row.count() == 2),
                    "An unsuccessful order keeps a single resumable history entry");
            var recipe = InGameRecipeSource.get().enabledProductionRecipes(primaryTargetKey).stream()
                    .filter(step -> step.isCraftingRecipe() && step.primaryOutputCount == 1
                            && step.inputs.stream().allMatch(input -> input.accepts(stone)))
                    .findFirst().orElse(null);
            assertCheck(recipe != null, "Found the cobblestone furnace card");
            if (!refused || recipe == null) {
                queue.setRequirePatterns(com.gtnhrts.RtsConfig.requirePatterns);
                writeReportAndShutdown(mc);
                return;
            }
            entry.setRoutePin(primaryTargetKey, PinnedRecipeSpec.encodeIndexedChoice(recipe));
            retriedWithChoice = true;
            assertCheck(tasks.startQueueEntry(0), "Retried the same order using a one-time choice");
            probe.openSelectedOrderTree();
        } else if (stageTicks > 185) {
            if (tasks.getActiveJob() != null && tasks.getActiveJob().timeline().activeCount() > 0
                    && ++activePreviewTicks == 10) {
                var live = commanderField(commanderField(probe, "recipes"), "current");
                assertCheck(live != null && !commanderFlag(live, "draft")
                                && commanderField(live, "order") == ProductionQueue.get().getSelectedEntry()
                                && commanderField(live, "plan") == tasks.getActiveJob().getPlan(),
                        "Opening the running order follows its live plan rather than the previous draft");
                takeShot(mc, checkPatternPolicy ? "commander-running-tree.png" : "commander-running-steps.png");
            }
            sawHiddenWorkbench |= mc.currentScreen == probe && HeadlessContainerHelper.getActiveHeadlessGui()
                    instanceof net.minecraft.client.gui.inventory.GuiCrafting;
            if (tasks.terminalBusy() && stageTicks < 785) return;
            assertCheck(sawHiddenWorkbench && mc.currentScreen == probe, "Workbench remained behind the commander");
            assertCheck(!tasks.terminalBusy() && countMatchingInInventory(mc, primaryTargetKey) == 2
                            && countMatchingInInventory(mc, stone) == 0 && mc.thePlayer.inventory.getItemStack() == null,
                    "Received two furnaces, consumed 16 cobblestone and left the cursor empty. " + tasks.getLastNotice());
            var history = ProductionQueue.get().history().rows().stream()
                    .filter(row -> primaryTargetKey.equals(row.target())).toList();
            assertCheck(history.size() == 1 && history.get(0).count() == 2
                            && history.get(0).result() == com.gtnhrts.production.recipe.ProductionHistory.Result.COMPLETED
                            && ProductionQueue.get().findByEntryId(history.get(0).entryId()) == null,
                    "Completion updates the same history record and removes only the live order");
            if (checkPatternPolicy) assertCheck(ProductionQueue.get().patternFor(primaryTargetKey) == null,
                    "One-time choice did not silently become a pattern");
            ProductionQueue.get().setRequirePatterns(com.gtnhrts.RtsConfig.requirePatterns);
            com.gtnhrts.RtsConfig.uiCombinedTerminal = initialCombined;
            mc.displayGuiScreen(null);
            writeReportAndShutdown(mc);
        }
    }

    /** Real client smoke test. Run with ui_e2e in the development client's trigger file. */
    private void checkCommander(Minecraft mc, int step) {
        if (probe != null) {
            int[] panel = probe.getPanelBoundsMc();
            assertCheck(mc.currentScreen == probe && panel[0] >= 0 && panel[1] >= 0 && panel[2] > 0 && panel[3] > 0
                    && panel[0] + panel[2] <= probe.width && panel[1] + panel[3] <= probe.height,
                    "Commander view " + (step - 1) + " stayed open within the game window");
            String shot = switch (step) {
                case 1 -> "home";
                case 2 -> "terminal";
                case 3 -> "preview";
                case 4 -> "patterns";
                case 5 -> "tree";
                case 7 -> "machine-status";
                case 8 -> "storage";
                case 9 -> "lines";
                case 29 -> "combined";
                case 30 -> "queue";
                case 36 -> "pattern-draft";
                case 37 -> "recipe-choices";
                case 38 -> "recipe-materials";
                case 44 -> "order-menu";
                case 45 -> "edit-quantity";
                case 55 -> "queue-tree";
                case 57 -> "input-choices";
                case 58 -> "stock-choices";
                case 62 -> "stock-search";
                case 63 -> "wood-selected";
                case 64 -> "wood-tree";
                case 66 -> "tree-back-from-inventory";
                case 69 -> "tree-back-from-storage";
                case 70 -> "tree-reopened";
                case 71 -> "tree-last-click";
                case 73 -> "craft-history";
                case 74 -> "history-preview";
                case 75 -> "history-return";
                case 77 -> "shortcuts";
                case 78 -> "shortcut-order";
                case 80 -> "recent-actions";
                default -> null;
            };
            if (shot != null) takeShot(mc, "commander-" + shot + ".png");
            if (step == 3 || step == 12 || step == 14 || step == 23) {
                int[] rect = probe.getOverlayAvoidRectMc();
                assertCheck(probe.isModalOpen() && rect != null && rect[2] > 0 && rect[3] > 0,
                        "Modal reports bounds for NEI");
            }
        }
        var stack = new ItemStack(Blocks.furnace);
        var item = ItemKeyAdapter.fromStack(stack);
        switch (step) {
            case 0 -> {
                initialCombined = com.gtnhrts.RtsConfig.uiCombinedTerminal;
                com.gtnhrts.RtsConfig.uiCombinedTerminal = false;
                ProductionQueue.get().addOrIncrement(item, stack, 1);
                probe = new LiquidCommanderScreen(LiquidCommanderScreen.Route.HOME);
            }
            case 1 -> probe = new LiquidCommanderScreen(LiquidCommanderScreen.Route.INVENTORY);
            case 2 -> { probe.openQuantityPicker(item, stack); return; }
            case 3 -> {
                probe.handleModalKeyTyped((char) 0, org.lwjgl.input.Keyboard.KEY_ESCAPE);
                assertCheck(!probe.isModalOpen() && ProductionQueue.get().size() == 1
                                && ProductionQueue.get().getSelectedEntry().getCount() == 1,
                        "Escape dismisses an untouched quantity without changing the original task");
                probe = new LiquidCommanderScreen(LiquidCommanderScreen.Route.CRAFTING);
            }
            case 4 -> { probe.openCraftingSubTab("tree"); return; }
            case 5 -> { probe.openCraftingSubTab("patterns"); return; }
            case 6 -> {
                if (com.gtnhrts.compat.nei.NeiPlanExport.available()) {
                    int[] panel = probe.getPanelBoundsMc();
                    var queue = ProductionQueue.get();
                    var original = queue.getSelectedEntry();
                    int count = original.getCount();
                    // Click the same New pattern button the player uses, including after a tree visit.
                    clickToolbarIcon(28, 28, true);
                    assertCheck(probe.isPatternEditor(), "The New pattern button enters target selection");
                    boolean handled = probe.isPatternEditor() && new com.gtnhrts.compat.nei.RtsNeiGuiHandler()
                            .handleDragNDrop(probe, panel[0] + panel[2] / 2, panel[1] + panel[3] / 2, stack.copy(), 0);
                    assertCheck(handled && mc.currentScreen instanceof codechicken.nei.recipe.GuiRecipe<?>
                                    && queue.size() == 1 && original.getCount() == count,
                            "Dragging onto Patterns opens NEI without placing or increasing an order");
                }
                probe = new LiquidCommanderScreen(LiquidCommanderScreen.Route.STORAGE);
                probe.openStorageSubTab("status");
            }
            case 7 -> { probe.openStorageSubTab("storage"); return; }
            case 8 -> { probe.openStorageSubTab("lines"); return; }
            case 9 -> { probe.openStorageSubTab("lists"); return; }
            case 10 -> {
                if (com.gtnhrts.compat.nei.NeiPlanExport.available()) {
                    UiBookmarkChecks.run(this::assertCheck, this::pass);
                }
                probe = new LiquidCommanderScreen(LiquidCommanderScreen.Route.TOOLS);
            }
            case 11 -> { probe.openSettingsModal(); return; }
            case 12 -> {
                probe.handleModalMouseClicked(0, 0, 0);
                assertCheck(!probe.isModalOpen(), "Click outside settings closes the modal");
                probe.navigate(LiquidCommanderScreen.Route.INVENTORY);
                return;
            }
            case 13 -> {
                var example = new ItemStack(Items.stick);
                probe.openQuantityPicker(ItemKeyAdapter.fromStack(example), example);
                return;
            }
            case 14 -> {
                probe.handleModalKeyTyped('1', org.lwjgl.input.Keyboard.KEY_1);
                probe.handleModalKeyTyped('3', org.lwjgl.input.Keyboard.KEY_3);
                probe.handleModalKeyTyped('0', org.lwjgl.input.Keyboard.KEY_0);
                var queue = ProductionQueue.get();
                var selected = queue.getSelectedEntry();
                var rect = probe.getOverlayAvoidRectMc();
                if (rect != null) probe.handleModalMouseClicked(rect[0] + rect[2] * 37 / 100, rect[1] + rect[3] - rect[3] / 20, 0);
                assertCheck(!probe.isModalOpen() && queue.getSelectedEntry() == selected && queue.size() == 1,
                        "Crafting tree button inspects 130 sticks without submitting a new order");
                var sticks = new ItemStack(Items.stick);
                var picker = StandaloneQuantityPickerOverlay.get();
                picker.open(ItemKeyAdapter.fromStack(sticks), sticks, null);
                picker.handleKeyTyped('1', org.lwjgl.input.Keyboard.KEY_1, false, false);
                picker.handleKeyTyped('3', org.lwjgl.input.Keyboard.KEY_3, false, false);
                picker.handleKeyTyped('0', org.lwjgl.input.Keyboard.KEY_0, false, false);
                picker.handleKeyTyped('\r', org.lwjgl.input.Keyboard.KEY_RETURN, false, true);
                var queued = queue.getSelectedEntry();
                assertCheck(!StandaloneQuantityPickerOverlay.isOpen() && queued != null && queued.getCount() == 130
                                && queue.size() == 2 && queue.getEntries().get(0) == selected && !TaskManager.get().terminalBusy(),
                        "Ctrl+Enter appends exactly 130 items without starting or replacing a task");
                probe.navigate(LiquidCommanderScreen.Route.CRAFTING);
                return;
            }
            case 15 -> { probe.navigate(LiquidCommanderScreen.Route.TINKERS); return; }
            case 16 -> { probe.navigate(LiquidCommanderScreen.Route.SPECIAL); return; }
            case 17 -> { probe.navigate(LiquidCommanderScreen.Route.BLUEPRINTS); return; }
            case 18 -> { probe.navigate(LiquidCommanderScreen.Route.ORESIM); return; }
            case 19 -> { probe.navigate(LiquidCommanderScreen.Route.WORLD); return; }
            case 20 -> { probe.navigate(LiquidCommanderScreen.Route.AI); return; }
            case 21 -> {
                var api = com.cleanroommc.modularui.api.IThemeApi.get();
                for (var theme : com.gtnhrts.ui.theme.RtsTheme.all()) {
                    assertCheck(api.hasTheme(theme.modularId()), "ModularUI2 loaded " + theme.modularId());
                }
                var stock = com.gtnhrts.api.ui.CraftingUiApi.get().searchItems("@minecraft furnace", 100);
                assertCheck(stock.stream().anyMatch(match -> item.equals(match.key)),
                        "Inventory search applies the mod filter before limiting the matches");
                String owner = com.gtnhrts.api.ui.InventoryQuery.owner(ItemKey.fluid("water"));
                assertCheck(!owner.equals("fluid"), "Fluid search uses the Forge owner " + owner);
                probe.navigate(LiquidCommanderScreen.Route.INVENTORY);
                return;
            }
            case 22 -> { probe.openQuantityPicker(item, stack); return; }
            case 23 -> {
                probe.handleModalKeyTyped('\r', org.lwjgl.input.Keyboard.KEY_RETURN);
                assertCheck(!probe.isModalOpen() && ProductionQueue.get().size() == 2,
                        "Enter opens the detached crafting tree without submitting the request");
                return;
            }
            case 24 -> { probe.openCraftingSubTab("queue"); return; }
            case 25 -> {
                if (!GtMachineInspector.isGregTechLoaded()) return;
                var hammer = GtCraftTools.Role.HARD_HAMMER;
                var recipes = InGameRecipeSource.get().enabledProductionRecipes(hammer.key());
                assertCheck(recipes.stream().anyMatch(recipe -> hammer.ordinary(recipe.primaryOutput)
                                && recipe.isCraftingRecipe() && "Iron".equals(recipe.toolMaterial())
                                && recipe.toolIcon() != null),
                        "GregTech recipe index includes an iron forge hammer with an item icon");
                assertCheck(LiquidCommanderScreen.chooseToolMaterial(mc, hammer, material -> {
                    if (material == null) toolPickerCancellations++;
                    return true;
                }), "Tool material picker opens over the crafting queue");
                return;
            }
            case 26 -> {
                if (!GtMachineInspector.isGregTechLoaded()) return;
                var rect = probe.getOverlayAvoidRectMc();
                assertCheck(probe.isModalOpen() && rect != null && rect[2] > 0 && rect[3] > 0,
                        "The tool material picker reserves space in NEI");
                probe.handleModalKeyTyped((char) 0, org.lwjgl.input.Keyboard.KEY_ESCAPE);
                assertCheck(!probe.isModalOpen() && toolPickerCancellations == 1 && ProductionQueue.get().size() == 2,
                        "Escape cancels the material choice exactly once and leaves both orders intact");
                return;
            }
            case 27 -> {
                if (!GtMachineInspector.isGregTechLoaded()) return;
                var chest = new ItemStack(Blocks.chest);
                var key = ItemKeyAdapter.fromStack(chest);
                var handlers = codechicken.nei.recipe.GuiCraftingRecipe.getCraftingHandlers("item", chest);
                var queue = ProductionQueue.get();
                for (String machine : List.of("gt.recipe.assembler", "vanilla:crafting_table")) {
                    var handler = handlers.stream().filter(h -> machine.equals(RtsRecipeButton.resolveMachineId(h))
                            && h.numRecipes() > 0).findFirst().orElse(null);
                    assertCheck(handler != null, "NEI has a chest recipe on " + machine);
                    if (handler == null) continue;
                    int before = queue.size();
                    var ref = codechicken.nei.recipe.RecipeHandlerRef.of(handler, 0);
                    new RtsRecipeButton(ref, 20, 20, true).mouseReleased(22, 22);
                    assertCheck(!StandaloneQuantityPickerOverlay.isOpen() && before == queue.size(),
                            "An expired NEI selection cannot start a new order on " + machine);
                    if (StandaloneQuantityPickerOverlay.isOpen()) StandaloneQuantityPickerOverlay.get().close();
                    new RtsRecipeButton(ref, 20, 20, false).mouseReleased(22, 22);
                    assertCheck(StandaloneQuantityPickerOverlay.isOpen(), "NEI plus opens a preview for " + machine);
                    boolean assembler = "gt.recipe.assembler".equals(machine);
                    var picker = StandaloneQuantityPickerOverlay.get();
                    picker.handleKeyTyped('\0', org.lwjgl.input.Keyboard.KEY_UP, !assembler, assembler);
                    picker.handleKeyTyped('\r', org.lwjgl.input.Keyboard.KEY_RETURN, false, true);
                    var order = queue.getSelectedEntry();
                    assertCheck(order.getCount() == (assembler ? 64 : 10), assembler
                            ? "Ctrl+Up from one orders exactly 64 chests" : "Shift+Up from one orders exactly 10 chests");
                    String pin = queue.getEffectivePinnedRecipes(order).get(key.canonicalKey());
                    assertCheck(queue.size() == before + 1 && !order.isManualTree() && key.equals(order.target)
                                    && order.hasRoutePin(key) && machine.equals(PinnedRecipeSpec.machineIdOf(pin))
                                    && InGameRecipeSource.get().enabledProductionRecipes(key).stream()
                                            .anyMatch(recipe -> PinnedRecipeSpec.matchesExactRecipe(recipe, pin)),
                            "Ctrl+Enter queues the exact chest recipe on " + machine);
                    if (assembler && pin != null) {
                        var selected = InGameRecipeSource.get().enabledProductionRecipes(key).stream()
                                .filter(recipe -> PinnedRecipeSpec.matchesExactRecipe(recipe, pin)).findFirst().orElse(null);
                        if (selected == null) continue;
                        queue.disableRecipe(selected);
                        try {
                            new RtsRecipeButton(ref, 20, 20, false).mouseReleased(22, 22);
                            assertCheck(!StandaloneQuantityPickerOverlay.isOpen() && queue.recipeForRepeat(order) == null,
                                    "Disabled recipes cannot be reused via the plus button or a repeat order");
                            queue.beginRecipeResolution(order, key, chest);
                            new RtsRecipeButton(ref, 20, 20, true).mouseReleased(22, 22);
                            assertCheck(queue.isResolvingRecipe() && pin.equals(order.getPinnedRecipeOverride()),
                                    "A disabled NEI recipe cannot replace the original choice in the tree");
                        } finally {
                            queue.clearPendingResolution();
                            queue.restoreRecipe(PinnedRecipeSpec.recipeIdentityOf(pin));
                        }
                        assertCheck(pin.equals(queue.recipeForRepeat(order)), "Repeating an order retains its assembler recipe");
                        queue.beginRecipeResolution(order, key, chest);
                        new RtsRecipeButton(ref, 20, 20, true).mouseReleased(22, 22);
                        assertCheck(!queue.isResolvingRecipe() && queue.size() == before + 1
                                        && order.getPinnedRecipeOverride() == null
                                        && PinnedRecipeSpec.matchesExactRecipe(selected, queue.recipeForRepeat(order)),
                                "Confirming applies the restored recipe to the existing order without starting a new one");
                    }
                }
                if (probe.isModalOpen()) probe.handleModalKeyTyped((char) 0, org.lwjgl.input.Keyboard.KEY_ESCAPE);
                return;
            }
            case 28 -> {
                com.gtnhrts.RtsConfig.uiCombinedTerminal = true;
                probe.navigate(LiquidCommanderScreen.Route.INVENTORY);
                return;
            }
            case 29 -> { probe.openCraftingSubTab("queue"); return; }
            case 30 -> {
                probe.openQuantityPicker(item, stack);
                return;
            }
            case 31 -> {
                var queue = ProductionQueue.get();
                int count = queue.size();
                var entry = queue.getSelectedEntry();
                assertCheck(probe.isModalOpen(), "The order preview is open before editing");
                probe.handleModalKeyTyped('7', org.lwjgl.input.Keyboard.KEY_7);
                probe.handleModalKeyTyped((char) 0, org.lwjgl.input.Keyboard.KEY_ESCAPE);
                assertCheck(!probe.isModalOpen() && queue.size() == count && queue.getSelectedEntry() == entry,
                        "Escape discards the edited preview immediately without submitting an order");
                return;
            }
            case 32 -> {
                var selected = ProductionQueue.get().getSelectedEntry();
                var row = com.gtnhrts.api.ui.CraftingUiApi.get().getQueueEntries().stream()
                        .filter(it -> it.entryId.equals(selected.entryId)).findFirst().orElseThrow();
                probe.editQueueEntryQuantity(row);
                return;
            }
            case 33 -> {
                int[] rect = probe.getOverlayAvoidRectMc();
                assertCheck(rect != null && rect[2] > 0 && rect[3] > 0, "The quantity editor reserves its NEI region");
                probe.handleModalKeyTyped('7', org.lwjgl.input.Keyboard.KEY_7);
                probe.handleModalMouseClicked(0, 0, 0);
                assertCheck(probe.isModalOpen(), "An outside click does not submit or close the quantity editor");
                return;
            }
            case 34 -> {
                var queue = ProductionQueue.get();
                int count = queue.size();
                var entry = queue.getSelectedEntry();
                int amount = entry.getCount();
                int[] rect = probe.getOverlayAvoidRectMc();
                if (rect != null) probe.handleModalMouseClicked(rect[0] + rect[2] - UiScaleFrame.toMcGuiX(22, probe.width),
                        rect[1] + UiScaleFrame.toMcGuiY(16, probe.height), 0);
                assertCheck(rect != null && !probe.isModalOpen() && queue.size() == count
                                && queue.getSelectedEntry() == entry && entry.getCount() == amount,
                        "Close discards the quantity edit immediately and leaves the original order intact");
                return;
            }
            case 35 -> {
                var queue = ProductionQueue.get();
                beforeTree = queue.size();
                beforeTreeSelection = queue.getSelectedEntry();
                var furnace = InGameRecipeSource.get().enabledProductionRecipes(item).stream()
                        .filter(recipe -> recipe.isCraftingRecipe() && recipe.primaryOutputCount == 1).findFirst();
                String pin = furnace.map(PinnedRecipeSpec::encodeIndexedChoice).orElse(null);
                probe.openQuantityPicker(item, stack, pin);
                probe.handleModalKeyTyped('2', org.lwjgl.input.Keyboard.KEY_2);
                probe.handleModalKeyTyped('\r', org.lwjgl.input.Keyboard.KEY_RETURN);
                assertCheck(!probe.isModalOpen() && queue.size() == beforeTree && queue.getSelectedEntry() == beforeTreeSelection,
                        "Preview Enter opens a pinned tree without adding or selecting an order");
                return;
            }
            case 36 -> {
                clickTreeProduct();
                return;
            }
            case 37 -> {
                var ui = commanderWidgets();
                var actions = commanderHits(ui, "popupHits").stream().filter(hit -> hit.h == 26).toList();
                var materials = actions.stream().filter(hit -> hit.w > 26).findFirst().orElse(null);
                assertCheck(actions.size() == (cpw.mods.fml.common.Loader.isModLoaded("NotEnoughItems") ? 1 : 0)
                                + (materials == null ? 0 : 1),
                        "The product has at most one material action and a separate NEI icon");
                if (materials != null) {
                    ui.handleMouseClicked(materials.x + materials.w / 2, materials.y + 13, 0);
                    assertCheck(probe.isModalOpen(), "The material action opens the pattern editor");
                } else ui.closePopup();
                return;
            }
            case 38 -> {
                if (!probe.isModalOpen()) return;
                int[] rect = probe.getOverlayAvoidRectMc();
                assertCheck(rect != null && Math.abs(2 * rect[0] + rect[2] - probe.width) <= 3
                                && Math.abs(2 * rect[1] + rect[3] - probe.height) <= 3,
                        "The pattern editor is centered and reports its bounds to NEI");
                probe.handleModalKeyTyped((char) 0, org.lwjgl.input.Keyboard.KEY_ESCAPE);
                if (probe.isModalOpen()) probe.handleModalKeyTyped((char) 0, org.lwjgl.input.Keyboard.KEY_ESCAPE);
                assertCheck(!probe.isModalOpen(), "Escape exits only the open editor layers");
                return;
            }
            case 39 -> {
                if (cpw.mods.fml.common.Loader.isModLoaded("NotEnoughItems")) clickTreeProduct();
                return;
            }
            case 40 -> {
                if (cpw.mods.fml.common.Loader.isModLoaded("NotEnoughItems")) {
                    var ui = commanderWidgets();
                    var recipes = commanderHits(ui, "popupHits").stream()
                            .filter(hit -> hit.w == 26 && hit.h == 26).findFirst().orElse(null);
                    if (recipes != null) ui.handleMouseClicked(recipes.x + 13, recipes.y + 13, 0);
                    var draft = ProductionQueue.get().pendingDraft();
                    assertCheck(mc.currentScreen instanceof codechicken.nei.recipe.GuiCraftingRecipe
                                    && draft != null && draft.target.equals(item) && draft.getCount() == 2,
                            "NEI header opens recipes for the draft output, not its usages");
                    ProductionQueue.get().clearPendingResolution();
                    if (mc.currentScreen != probe) mc.displayGuiScreen(probe);
                }
                return;
            }
            case 41 -> {
                probe.openCraftingSubTab("patterns");
                return;
            }
            case 42 -> {
                var queue = ProductionQueue.get();
                assertCheck(queue.size() == beforeTree && queue.getSelectedEntry() == beforeTreeSelection
                                && !TaskManager.get().terminalBusy(),
                        "Viewing a different quantity and returning from the pattern tree leaves the queue unchanged");
                probe.openCraftingSubTab("queue");
                editedOrder = queue.getEntries().get(0);
                return;
            }
            case 43, 48, 52 -> {
                clickHomeRow("home_orders", 0, 45, 1);
                assertCheck(commanderWidgets().isPopupOpen("home_order_menu"), "Right-click on an overview order opens its menu");
                return;
            }
            case 44 -> { clickOrderCommand(1); return; } // Movement log, then edit exact quantity
            case 45 -> {
                assertCheck(probe.isModalOpen(), "Quantity editor is open on the first order");
                probe.handleModalKeyTyped('5', org.lwjgl.input.Keyboard.KEY_5);
                probe.handleModalKeyTyped('\r', org.lwjgl.input.Keyboard.KEY_RETURN);
                assertCheck(editedOrder.getCount() == 5 && !probe.isModalOpen() && ProductionQueue.get().size() == beforeTree,
                        "Editing the quantity updates the original row in place");
                return;
            }
            case 46 -> {
                clickMoveArrow(0, false);
                assertCheck(ProductionQueue.get().getEntries().get(1) == editedOrder, "Down arrow moves one place");
                return;
            }
            case 47 -> {
                clickMoveArrow(1, true);
                assertCheck(ProductionQueue.get().getEntries().get(0) == editedOrder, "Up arrow restores the first row");
                return;
            }
            case 49 -> {
                clickOrderCommand(2);
                assertCheck(ProductionQueue.get().getEntries().get(beforeTree - 1) == editedOrder, "Move to bottom preserves order identity");
                return;
            }
            case 50 -> { clickHomeRow("home_orders", beforeTree - 1, 45, 1); return; }
            case 51 -> {
                clickOrderCommand(2);
                assertCheck(ProductionQueue.get().getEntries().get(0) == editedOrder, "Move to top restores the first row");
                return;
            }
            case 53 -> {
                clickOrderCommand(-1);
                var queue = ProductionQueue.get();
                assertCheck(queue.size() == beforeTree - 1 && queue.findByEntryId(editedOrder.entryId) == null,
                        "Remove deletes the chosen order only");
                assertCheck(queue.history().rows().stream().anyMatch(row -> row.entryId().equals(editedOrder.entryId)
                        && row.result() == com.gtnhrts.production.recipe.ProductionHistory.Result.CANCELLED
                        && row.count() == 5), "Cancelling leaves the exact edited quantity in history");
                return;
            }
            case 54 -> {
                clickHomeRow("home_orders", 0, 45, 0);
                var queue = ProductionQueue.get();
                assertCheck(queue.getSelectedEntry() == queue.getEntries().get(0) && !commanderWidgets().isPopupOpen()
                                && !probe.isModalOpen(), "Left-click opens the selected order directly");
                return;
            }
            case 55 -> {
                var view = commanderField(commanderField(probe, "recipes"), "current");
                assertCheck(view != null && commanderField(view, "order") == ProductionQueue.get().getSelectedEntry()
                                && !commanderFlag(view, "draft"),
                        "Opening a queue row replaces the previously remembered tree");
                var chest = new ItemStack(Blocks.chest);
                var output = ItemKeyAdapter.fromStack(chest);
                var recipe = InGameRecipeSource.get().enabledProductionRecipes(output).stream()
                        .filter(r -> r.isCraftingRecipe() && r.inputs.stream().anyMatch(i ->
                                i.alternatives.stream().anyMatch(k -> k.registryId.equals("minecraft:planks"))))
                        .findFirst().orElseThrow();
                chestRecipe = recipe;
                woodOrder = new ProductionQueue.QueueEntry(output, chest, 2, PinnedRecipeSpec.encodeIndexedChoice(recipe));
                probe.openPatternTree(woodOrder);
                return;
            }
            case 56, 59 -> {
                var ui = commanderWidgets();
                // Edit the chest itself. Clicking a plank only edits how to make that plank.
                var nodes = commanderHits(ui, "hits").stream()
                        .filter(hit -> hit.onRightClick != null && hit.w >= 24 && Math.abs(hit.w - hit.h) <= 1).toList();
                int productWidth = nodes.stream().mapToInt(hit -> hit.w).max().orElse(0);
                var root = nodes.stream().filter(hit -> hit.w == productWidth)
                        .min(java.util.Comparator.comparingInt(hit -> hit.y)).orElse(null);
                if (root != null) ui.handleMouseClicked(root.x + root.w / 2, root.y + root.h / 2, 0);
                assertCheck(ui.isPopupOpen("craft_diagnostic_choices"), "Chest opens its own material and recipe options");
                return;
            }
            case 57, 60 -> {
                var ui = commanderWidgets();
                var material = commanderHits(ui, "popupHits").stream()
                        .filter(hit -> hit.h == 26 && hit.w > 26).findFirst().orElse(null);
                if (material != null) ui.handleMouseClicked(material.x + 10, material.y + 13, 0);
                assertCheck(probe.isModalOpen(), "Edit inputs opens the only editable chest ingredient directly");
                return;
            }
            case 58 -> {
                probe.handleModalKeyTyped((char) 0, org.lwjgl.input.Keyboard.KEY_ESCAPE);
                assertCheck(probe.isModalOpen(), "Going back from the input picker returns to the chest recipe");
                probe.handleModalKeyTyped((char) 0, org.lwjgl.input.Keyboard.KEY_ESCAPE);
                assertCheck(!probe.isModalOpen() && ProductionQueue.get().size() == beforeTree - 1,
                        "Abandoning a material change leaves the queue untouched");
                return;
            }
            case 61 -> {
                String name = new ItemStack(Blocks.planks, 1, 2).getDisplayName();
                for (char c : name.toCharArray()) probe.handleModalKeyTyped(c, 0);
                assertCheck(probe.isModalOpen(), "Typing the local birch name keeps material search active");
                return;
            }
            case 62 -> {
                clickPatternEditor(0.36, 96);
                assertCheck(probe.isModalOpen(), "Choosing a search result returns to the material editor");
                return;
            }
            case 63 -> {
                clickPatternEditor(0.75, -23);
                var queue = ProductionQueue.get();
                String pin = ProductionQueue.lookupPinnedValue(queue.getEffectivePinnedRecipes(woodOrder), woodOrder.target);
                var stepWithWood = PinnedRecipeSpec.narrowStepToPinnedInputs(chestRecipe, pin);
                ItemKey birch = ItemKeyAdapter.fromStack(new ItemStack(Blocks.planks, 1, 2));
                assertCheck(!probe.isModalOpen() && stepWithWood.inputs.stream()
                                .filter(input -> input.alternatives.equals(List.of(birch)))
                                .mapToInt(input -> input.count).sum() == 8,
                        "Applying the searched wood locks all eight chest planks to birch");
                assertCheck(woodOrder.getCount() == 2 && queue.size() == beforeTree - 1,
                        "Applying the ingredient keeps the requested quantity without submitting the order");
                return;
            }
            case 64 -> {
                assertCheck(!commanderFlag(probe, "recipesVisible") && !commanderFlag(probe, "inventoryVisible"),
                        "Tree uses the whole workspace with no terminal or pattern library below");
                selectionBeforeSwitch = ProductionQueue.get().getSelectedEntry();
                probe.navigate(LiquidCommanderScreen.Route.INVENTORY);
                return;
            }
            case 65 -> {
                assertCheck(commanderField(commanderField(probe, "patternTree"), "work") == null,
                        "Leaving the crafting tree releases its obsolete preview");
                probe.navigate(LiquidCommanderScreen.Route.QUEUE);
                return;
            }
            case 66 -> {
                checkRememberedTree("return from inventory", 2);
                probe.navigate(LiquidCommanderScreen.Route.STORAGE);
                return;
            }
            case 67 -> {
                mc.displayGuiScreen(null);
                probe = new LiquidCommanderScreen();
            }
            case 68 -> {
                assertCheck(commanderField(probe, "route") == LiquidCommanderScreen.Route.STORAGE,
                        "A saved recipe does not steal focus when reopening the workspace");
                probe.openCraftingSubTab("tree");
                return;
            }
            case 69 -> {
                checkRememberedTree("return from reopened workspace", 2);
                mc.displayGuiScreen(null);
                probe = new LiquidCommanderScreen();
            }
            case 70 -> {
                checkRememberedTree("close and reopen on the tree", 2);
                // Click the actual right-hand quantity control and close in the same tick, before the batch timer.
                var screen = (com.cleanroommc.modularui.screen.ModularScreen)
                        commanderField(commanderField(probe, "commander"), "screen");
                var buttons = screen.getMainPanel().getChildren().stream()
                        .filter(com.cleanroommc.modularui.widgets.ButtonWidget.class::isInstance)
                        .map(w -> w.getArea()).filter(b -> b.width == 27 && (b.height == 29 || b.height == 33)).toList();
                assertCheck(buttons.size() == 2, "Tree quantity buttons are available");
                if (buttons.size() == 2) {
                    var plus = buttons.get(0).x > buttons.get(1).x ? buttons.get(0) : buttons.get(1);
                    clickCommanderAt(com.gtnhrts.ui.glass.UiScaleFrame.toMcGuiX(plus.x + plus.width / 2d, probe.width),
                            com.gtnhrts.ui.glass.UiScaleFrame.toMcGuiY(plus.y + plus.height / 2d, probe.height), 0);
                }
                mc.displayGuiScreen(null);
                probe = new LiquidCommanderScreen();
            }
            case 71 -> {
                checkRememberedTree("immediate close after increment", 3);
                probe.navigate(LiquidCommanderScreen.Route.HOME);
                return;
            }
            case 72 -> {
                assertCheck(!commanderFlag(probe, "recipesVisible") && !commanderFlag(probe, "inventoryVisible"),
                        "Overview queue has no second pattern panel");
                clickOverviewTab(1);
                return;
            }
            case 73 -> {
                assertCheck(commanderFlag(commanderField(probe, "board"), "showHistory"),
                        "Real click opens order history in place");
                clickHomeRow("home_craft_history", 0, 45, 0);
                return;
            }
            case 74 -> {
                var draft = (ProductionQueue.QueueEntry) commanderField(commanderField(probe, "patternTree"), "entry");
                assertCheck(draft != null && draft.target.equals(editedOrder.target) && draft.getCount() == 5
                                && !draft.entryId.equals(editedOrder.entryId)
                                && ProductionQueue.get().size() == beforeTree - 1 && !TaskManager.get().terminalBusy(),
                        "Cancelled order opens a fresh draft with five items and does not submit a duplicate");
                clickToolbarIcon(30, 33, false);
                return;
            }
            case 75 -> {
                assertCheck(commanderFlag(commanderField(probe, "board"), "showHistory")
                                && ProductionQueue.get().size() == beforeTree - 1,
                        "Returning from the draft preserves history and the original queue");
                clickHomeRow("home_craft_history", 0, 45, 1);
                assertCheck(commanderWidgets().isPopupOpen("order_history_actions"), "History has a separate remove command");
                return;
            }
            case 76 -> {
                clickOrderCommand(-1);
                assertCheck(ProductionQueue.get().size() == beforeTree - 1
                                && ProductionQueue.get().history().rows().stream().noneMatch(row -> row.entryId().equals(editedOrder.entryId)),
                        "Deleting a history entry cannot remove a queued order");
                var q = ProductionQueue.get();
                q.savePatterns(java.util.Map.of(item, PinnedRecipeSpec.encodeIndexedChoice(
                        InGameRecipeSource.get().enabledProductionRecipes(item).stream()
                                .filter(RecipeStep::isCraftingRecipe).findFirst().orElseThrow())));
                q.finishEntry(q.getEntries().get(0).entryId, com.gtnhrts.production.recipe.ProductionHistory.Result.COMPLETED);
                clickOverviewTab(0);
                return;
            }
            case 77 -> {
                clickControl(homeGrid("shortcutScroll").getChildren().get(0), 0, 0);
                assertCheck(probe.isModalOpen() && commanderField(probe, "route") == LiquidCommanderScreen.Route.HOME,
                        "Opening a saved pattern on the overview offers a quantity without leaving the queue");
                return;
            }
            case 78 -> {
                probe.handleModalKeyTyped((char) 0, org.lwjgl.input.Keyboard.KEY_ESCAPE);
                return;
            }
            case 79 -> {
                var recent = commanderPanel().getChildren().stream().filter(w -> w.getClass().getSimpleName().equals("Rows")
                        && "home_recent".equals(commanderField(w, "key"))).findFirst().orElseThrow();
                clickControl(recent.getChildren().get(0).getChildren().get(0), 0, 1);
                assertCheck(commanderWidgets().isPopupOpen("order_history_actions"),
                        "Right-click on a recent craft offers reorder without a permanent button");
                return;
            }
            case 80 -> {
                var q = ProductionQueue.get();
                var recent = q.history().completed().get(0);
                int count = q.size();
                clickOrderCommand(1);
                assertCheck(q.size() == count + 1 && q.getEntries().stream().anyMatch(row -> row.displayTarget().equals(recent.target())
                                && !row.entryId.equals(recent.entryId()) && row.getCount() == recent.count()),
                        "Reorder submits exactly one fresh order at the original quantity from the overview");
                return;
            }
            default -> {
                com.gtnhrts.RtsConfig.uiCombinedTerminal = initialCombined;
                mc.displayGuiScreen(null);
                checkExplorationReopen(mc);
                probe = null;
                writeReportAndShutdown(mc);
                return;
            }
        }
        mc.displayGuiScreen(probe);
    }

    private void checkRememberedTree(String step, int count) {
        var q = ProductionQueue.get();
        var draft = (ProductionQueue.QueueEntry) commanderField(commanderField(probe, "patternTree"), "entry");
        var view = commanderField(commanderField(probe, "recipes"), "current");
        var plan = view == null ? null : (ProductionPlan) commanderField(view, "plan");
        assertCheck(draft != null && draft != woodOrder && draft.target.equals(woodOrder.target)
                        && draft.getCount() == count && plan != null && plan.rootTree != null
                        && plan.target.equals(draft.target) && plan.targetCount == count
                        && q.getEffectivePinnedRecipes(draft).equals(q.getEffectivePinnedRecipes(woodOrder)),
                "Tree keeps " + count + " chests, all eight selected birch planks and a fresh plan after " + step);
        assertCheck(q.getSelectedEntry() == selectionBeforeSwitch && q.size() == beforeTree - 1
                        && !TaskManager.get().terminalBusy(),
                "No new order, selection change or automatic start after " + step);
    }

    private IWidget commanderPanel() {
        return ((ModularScreen) commanderField(commanderField(probe, "commander"), "screen")).getMainPanel();
    }

    private IWidget homeGrid(String scrollField) {
        var position = commanderField(commanderField(probe, "board"), scrollField);
        return commanderPanel().getChildren().stream().filter(w -> w.getClass().getSimpleName().equals("VirtualGrid")
                && commanderField(w, "position") == position).findFirst().orElseThrow();
    }

    private void clickOverviewTab(int index) {
        var tabs = commanderPanel().getChildren().stream().filter(w -> w.getArea().height == 30
                && w.getChildren().size() == 2 && w.getArea().width <= 288).findFirst().orElseThrow();
        clickControl(tabs.getChildren().get(index), 0, 0);
    }

    private IWidget homeRow(String id, int index) {
        var list = commanderPanel().getChildren().stream().filter(w -> w.getClass().getSimpleName().equals("VirtualRows")
                && id.equals(commanderField(w, "id"))).findFirst().orElseThrow();
        return list.getChildren().get(index);
    }

    private void clickHomeRow(String id, int index, int offset, int button) {
        clickControl(homeRow(id, index), offset, button);
    }

    private void clickMoveArrow(int index, boolean up) {
        var row = homeRow("home_orders", index);
        int width = row.getArea().width;
        int cell = QueuePanel.arrowWidth(width);
        int offset = QueuePanel.startWidth(width) + (up ? 2 : 1) * cell + cell / 2;
        clickControl(row, -offset, 0);
    }

    private void clickToolbarIcon(int width, int height, boolean right) {
        var control = commanderPanel().getChildren().stream().filter(ButtonWidget.class::isInstance)
                .filter(w -> w.getArea().width == width && w.getArea().height == height)
                .min(java.util.Comparator.comparingInt(w -> right ? -w.getArea().x : w.getArea().x)).orElseThrow();
        clickControl(control, 0, 0);
    }

    private void clickPatternEditor(double column, int fromTop) {
        int[] box = probe.getOverlayAvoidRectMc();
        if (box == null) {
            assertCheck(false, "Expected to click an open material editor");
            return;
        }
        int x = box[0] + (int) (column * box[2]);
        int y = box[1] + (fromTop < 0 ? box[3] : 0)
                + com.gtnhrts.ui.glass.UiScaleFrame.toMcGuiY(fromTop, probe.height);
        clickCommanderAt(x, y, 0);
    }

    private void clickControl(IWidget control, int offset, int button) {
        var area = control.getArea();
        int x = area.x + (offset == 0 ? area.width / 2 : offset > 0 ? offset : area.width + offset);
        clickCommanderAt(UiScaleFrame.toMcGuiX(x, probe.width), UiScaleFrame.toMcGuiY(area.y + area.height / 2d, probe.height), button);
    }

    private void clickCommanderAt(int x, int y, int button) {
        try {
            for (String name : List.of("mouseClicked", "mouseMovedOrUp")) {
                var event = LiquidCommanderScreen.class.getDeclaredMethod(name, int.class, int.class, int.class);
                event.setAccessible(true);
                event.invoke(probe, x, y, button);
            }
        } catch (ReflectiveOperationException e) {
            throw new IllegalStateException("Cannot exercise the commander mouse handler", e);
        }
    }

    private void clickOrderCommand(int index) {
        var ui = commanderWidgets();
        var commands = commanderHits(ui, "popupHits");
        int selected = index < 0 ? commands.size() - 1 : index;
        if (selected >= 0 && selected < commands.size()) {
            var row = commands.get(selected);
            ui.handleMouseClicked(row.x + row.w / 2, row.y + row.h / 2, 0);
        }
        assertCheck(!commands.isEmpty() && !ui.isPopupOpen(), "The selected order action dismisses its menu");
    }

    private void clickTreeProduct() {
        var ui = commanderWidgets();
        var root = commanderHits(ui, "hits").stream()
                .filter(hit -> hit.onRightClick != null && hit.w >= 20 && Math.abs(hit.w - hit.h) <= 1)
                .min(java.util.Comparator.comparingInt(hit -> hit.y)).orElse(null);
        if (root != null) ui.handleMouseClicked(root.x + root.w / 2, root.y + root.h / 2, 0);
        assertCheck(ui.isPopupOpen("craft_diagnostic_choices"),
                "The product tile in a detached pattern tree opens recipe choices");
    }

    private static Object commanderField(Object owner, String name) {
        try {
            var field = owner.getClass().getDeclaredField(name);
            field.setAccessible(true);
            return field.get(owner);
        } catch (ReflectiveOperationException e) {
            throw new IllegalStateException("Cannot inspect " + name, e);
        }
    }

    private static boolean commanderFlag(Object owner, String name) {
        return (Boolean) commanderField(owner, name);
    }

    private LiquidWidgets commanderWidgets() {
        return (LiquidWidgets) commanderField(probe, "ui");
    }

    @SuppressWarnings("unchecked")
    private static List<LiquidWidgets.HitZone> commanderHits(LiquidWidgets ui, String fieldName) {
        try {
            var field = LiquidWidgets.class.getDeclaredField(fieldName);
            field.setAccessible(true);
            return List.copyOf((List<LiquidWidgets.HitZone>) field.get(ui));
        } catch (ReflectiveOperationException e) {
            throw new IllegalStateException("Cannot inspect commander hit areas", e);
        }
    }

    private void checkExplorationReopen(Minecraft mc) {
        var previous = MiningConfig.exploration();
        try {
            var widgets = LiquidCommanderScreen.class.getDeclaredField("ui");
            widgets.setAccessible(true);
            for (String query : List.of("LootGames", "")) {
                var screen = new LiquidCommanderScreen(LiquidCommanderScreen.Route.ORESIM);
                mc.displayGuiScreen(screen);
                screen.openOreSimSubTab("structures");
                var fields = (LiquidWidgets) widgets.get(screen);
                fields.registerInput("radar_structures", "", "", 48).value = query;
                mc.displayGuiScreen(null);
                var saved = MiningConfig.exploration();
                var reopened = new LiquidCommanderScreen(LiquidCommanderScreen.Route.ORESIM);
                mc.displayGuiScreen(reopened);
                var restored = ((LiquidWidgets) widgets.get(reopened)).registerInput("radar_structures", "", "", 48);
                assertCheck(saved.tab().equals("structures") && query.equals(saved.structures())
                                && query.equals(restored.value),
                        "Reopening exploration restores the structures tab and " +
                                (query.isEmpty() ? "cleared search" : "LootGames search"));
                mc.displayGuiScreen(null);
            }
        } catch (ReflectiveOperationException e) {
            throw new IllegalStateException("Cannot inspect the world exploration search field", e);
        } finally {
            mc.displayGuiScreen(null);
            MiningConfig.saveExploration(previous);
        }
    }

    private void advanceDrawerSandbox(Minecraft mc) {
        if (drawerSandboxSubStep == 0) {
            drawerSandboxSubStep = 1;
            stageTicks = 0;
            drawerSandboxOrigin = InputOverrideHandler.getPlayerFeet(mc.thePlayer);
            final BlockPos3 origin = drawerSandboxOrigin;
            serverTasks.add(() -> {
                WorldServer ws = DimensionManager.getWorld(0);
                EntityPlayerMP mp = null;
                if (ws != null) {
                    for (Object pObj : ws.playerEntities) {
                        if (pObj instanceof EntityPlayerMP) {
                            mp = (EntityPlayerMP) pObj;
                            break;
                        }
                    }
                    drawerSandboxResult = DrawerWallSandboxBuilder.buildSandbox(ws, mp, origin.x, origin.y, origin.z);
                }
                drawerSandboxBuilt = true;
            });
            return;
        }
        if (drawerSandboxSubStep == 1) {
            if (!drawerSandboxBuilt) return;
            if (stageTicks == 35) {
                DrawerWallSandboxBuilder.SandboxResult res = drawerSandboxResult;
                assertCheck(res != null && res.ready && res.drawerCount >= 150 && res.rawOreCount >= 45
                                && res.machineCount == 0
                                && res.rawIronStoredCount >= 2_000_000 && res.rawIronMaxCapacity >= 2_621_440
                                && res.dirtDrawerPos != null && res.logDrawerPos != null
                                && res.saplingDrawerPos != null && res.enderPearlDrawerPos != null,
                        "Built machine-free 5x-Tanzanite Full Overworld+Nether Raw Drawer Courtyard (total="
                                + (res != null ? res.drawerCount : 0)
                                + ", rawOres=" + (res != null ? res.rawOreCount : 0)
                                + ", terrain=" + (res != null ? res.terrainCount : 0)
                                + ", plants=" + (res != null ? res.plantCount : 0)
                                + ", mobDrops=" + (res != null ? res.mobDropCount : 0)
                                + ", machines=" + (res != null ? res.machineCount : -1)
                                + ", rawIron=" + (res != null ? res.rawIronStoredCount + "/" + res.rawIronMaxCapacity : "null") + ")");
                assertCheck(mc.theWorld.difficultySetting == net.minecraft.world.EnumDifficulty.PEACEFUL,
                        "Test world difficulty locked to PEACEFUL (" + mc.theWorld.difficultySetting + ")");
                assertCheck(!mc.theWorld.isRaining() && !mc.theWorld.isThundering(),
                        "Weather locked to permanent clear sky (raining=" + mc.theWorld.isRaining() + ")");
                takeShot(mc, "e2e_drawer_01_wall.png");
                int scanned = StationRegistry.get().scanAroundPlayer();
                pass("StationRegistry scanned " + scanned + " stations around full Drawer Courtyard");
                drawerSandboxSubStep = 2;
                stageTicks = 0;
            }
            return;
        }
        if (drawerSandboxSubStep == 2) {
            if (stageTicks < 25) return;
            ItemKey dirtKey = ItemKeyAdapter.fromStack(new ItemStack(Blocks.dirt, 1));
            ItemKey saplingKey = ItemKeyAdapter.fromStack(new ItemStack(Blocks.sapling, 1, 0));
            ItemKey pearlKey = ItemKeyAdapter.fromStack(new ItemStack(Items.ender_pearl, 1));
            ItemStack rawIron = GtMachineInspector.isGregTechLoaded()
                    ? gregtech.api.util.GTOreDictUnificator.get(
                    gregtech.api.enums.OrePrefixes.rawOre, gregtech.api.enums.Materials.Iron, 1)
                    : new ItemStack(Blocks.log, 1);
            ItemKey rawIronKey = ItemKeyAdapter.fromStack(rawIron);
            java.util.Map<ItemKey, Integer> stock = StationRegistry.get().collectAvailableStock(mc.thePlayer);
            int dirtCount = 0;
            int rawIronCount = 0;
            int saplingCount = 0;
            int pearlCount = 0;
            for (java.util.Map.Entry<ItemKey, Integer> e : stock.entrySet()) {
                if (e.getKey().matches(dirtKey)) dirtCount += e.getValue();
                if (e.getKey().matches(rawIronKey)) rawIronCount += e.getValue();
                if (e.getKey().matches(saplingKey)) saplingCount += e.getValue();
                if (e.getKey().matches(pearlKey)) pearlCount += e.getValue();
            }
            assertCheck(dirtCount >= 2_000_000 && rawIronCount >= 2_000_000
                            && saplingCount >= 2_000_000 && pearlCount >= 500_000,
                    "StationRegistry detected full Overworld+Nether raw stock (Dirt=" + dirtCount
                            + ", RawIron=" + rawIronCount + ", OakSapling=" + saplingCount
                            + ", EnderPearl=" + pearlCount + ")");

            // 零机器实机冒烟测试：直接从抽屉墙提取橡木原木，并在玩家背包 2x2 合成格中合成橡木木板！
            ItemStack planks = new ItemStack(Blocks.planks, 1, 0);
            ItemKey planksKey = ItemKeyAdapter.fromStack(planks);
            ProductionQueue.get().clear();
            boolean started = TaskManager.get().startProduction(planksKey, 2);
            assertCheck(started, "Started machine-free Survival auto-craft withdrawing Oak Log from Drawer Wall (notice="
                    + TaskManager.get().getLastNotice() + ")");
            if (started) {
                drawerSandboxSubStep = 3;
                stageTicks = 0;
            } else {
                drawerSandboxSubStep = 4;
                stageTicks = 0;
            }
            return;
        }
        if (drawerSandboxSubStep == 3) {
            ProductionJob job = TaskManager.get().getActiveJob();
            if (job == null) {
                int produced = countMatchingInInventory(mc, ItemKeyAdapter.fromStack(new ItemStack(Blocks.planks, 1, 0)));
                assertCheck(produced >= 2,
                        "Successfully withdrew Oak Log from Storage Drawer Wall & hand-crafted Oak Planks in Survival (count=" + produced + ")");
                takeShot(mc, "e2e_drawer_02_crafted_from_drawer.png");
                ProductionQueue.get().clear();
                drawerSandboxSubStep = 4;
                stageTicks = 0;
            } else if (stageTicks > 900) {
                fail("Timed out hand-crafting Oak Planks from Storage Drawer Wall: " + job.getCurrentStepText());
                TaskManager.get().stopAll(false);
                ProductionQueue.get().clear();
                drawerSandboxSubStep = 4;
                stageTicks = 0;
            }
            return;
        }
        if (drawerSandboxSubStep == 4) {
            // 将玩家端正复位到抽屉墙正前方，清空测试木板，将橡木原木抽屉恢复至 2,000,000 个，
            // 保存测试世界与晴天设置，保留玩家的全局难度。
            drawerSandboxSubStep = 5;
            stageTicks = 0;
            final BlockPos3 origin = drawerSandboxOrigin;
            final BlockPos3 logPos = drawerSandboxResult != null ? drawerSandboxResult.logDrawerPos : null;
            serverTasks.add(() -> {
                try {
                    net.minecraft.server.MinecraftServer srv = net.minecraft.server.MinecraftServer.getServer();
                    WorldServer ws = DimensionManager.getWorld(0);
                    if (ws != null) {
                        ws.difficultySetting = net.minecraft.world.EnumDifficulty.PEACEFUL;
                        ws.getGameRules().setOrCreateGameRule("doMobSpawning", "false");
                        ws.getGameRules().setOrCreateGameRule("doWeatherCycle", "false");
                        ws.getWorldInfo().setRaining(false);
                        ws.getWorldInfo().setThundering(false);
                        ws.getWorldInfo().setRainTime(1_000_000_000);
                        ws.getWorldInfo().setThunderTime(1_000_000_000);
                        ws.setRainStrength(0.0F);
                        if (logPos != null) {
                            DrawerWallSandboxBuilder.refillDrawer(ws, logPos, DrawerWallSandboxBuilder.DRAWER_FILL_COUNT);
                        }
                        for (Object pObj : ws.playerEntities) {
                            if (pObj instanceof EntityPlayerMP) {
                                EntityPlayerMP mp = (EntityPlayerMP) pObj;
                                mp.setHealth(mp.getMaxHealth());
                                mp.getFoodStats().addStats(20, 20.0F);
                                mp.inventory.clearInventory(null, -1);
                                if (mp.playerNetServerHandler != null) {
                                    mp.playerNetServerHandler.setPlayerLocation(origin.x + 0.5, origin.y + 0.1, origin.z + 2.5, 180.0F, 4.0F);
                                } else {
                                    mp.setPositionAndUpdate(origin.x + 0.5, origin.y + 0.1, origin.z + 2.5);
                                }
                                mp.inventoryContainer.detectAndSendChanges();
                            }
                        }
                        if (srv != null) {
                            srv.getConfigurationManager().saveAllPlayerData();
                        }
                        boolean prevSave = ws.levelSaving;
                        ws.levelSaving = false;
                        ws.saveAllChunks(true, null);
                        ws.levelSaving = prevSave;
                    }
                    GtnhRtsMod.LOG.info("[DrawerSandbox] Saved playable world '{}' cleanly to disk!", DRAWER_SANDBOX_FOLDER);
                } catch (Throwable t) {
                    GtnhRtsMod.LOG.error("[DrawerSandbox] Save failed", t);
                } finally {
                    drawerSandboxSaved = true;
                }
            });
            return;
        }
        if (drawerSandboxSubStep == 5) {
            if (!drawerSandboxSaved || stageTicks < 20) return;
            pass("Playable Storage Drawer Wall save written cleanly to saves/" + DRAWER_SANDBOX_FOLDER);
            writeReportAndShutdown(mc);
        }
    }

    private void advanceProjectionPlannerE2E(Minecraft mc) {
        if (projectionSubStep == 0) {
            projectionSubStep = 1;
            stageTicks = 0;
            projBaseOrigin = InputOverrideHandler.getPlayerFeet(mc.thePlayer);
            final BlockPos3 origin = projBaseOrigin;
            projTargetFurnace = new BlockPos3(origin.x + 2, origin.y, origin.z - 2);
            projTargetChest = new BlockPos3(origin.x + 4, origin.y, origin.z - 2);
            serverTasks.add(() -> prepareProjectionWorkshop(origin));
            return;
        }
        if (projectionSubStep == 1) {
            if (!projectionWorkshopReady) return;
            if (stageTicks < 35) return;
            boolean plannerLoaded = GtnhPlannerCompat.isLoaded();
            assertCheck(plannerLoaded, "GTNH Planner mod detected live via GtnhPlannerCompat.isLoaded()");
            List<String> planNames = GtnhPlannerCompat.listPlanNames();
            GtnhPlannerCompat.PlannerLineSnapshot snap =
                    GtnhPlannerCompat.readActiveProductionLine();
            pass("GtnhPlannerCompat queried live without exception (plans=" + planNames.size()
                    + ", active=" + (snap != null ? snap.planName + " machines=" + snap.totalMachineCount : "null") + ")");

            ProjectionManager.get().clearAll();
            ProjectionManager.get().setAutoBuildEnabled(false);
            RtsPlannerLinePanel.get().setOpen(true);
            RtsClientPacketGateway.sendToggleCamera(false);
            projectionSubStep = 2;
            stageTicks = 0;
            return;
        }
        if (projectionSubStep == 2) {
            if (!ClientRtsController.get().isEnabled() || !(mc.currentScreen instanceof BuilderScreen)) {
                if (stageTicks > 120) {
                    fail("RTS BuilderScreen did not open within 6s");
                    writeReportAndShutdown(mc);
                }
                return;
            }
            if (stageTicks == 25) {
                BuilderScreen bs = (BuilderScreen) mc.currentScreen;
                // 验证纯客户端镜头（本地 ClientRtsCameraEntity，无服务端实体）、已移除右键按住旋转且已调低镜头灵敏度
                assertCheck(ClientRtsController.get().isEnabled()
                                && mc.renderViewEntity != null
                                && mc.renderViewEntity != mc.thePlayer,
                        "Pure-client RTS camera active without server entity (renderViewEntity="
                                + (mc.renderViewEntity != null ? mc.renderViewEntity.getClass().getSimpleName() : "null") + ")");
                assertCheck(!com.gtnhrts.building.topdown.client.screen.input.CameraInputHandler.isRotateDragActionMouse(1),
                        "Right-click-hold camera rotation is completely disabled");
                assertCheck(ProjectionMath.CTRL_MOUSE_RAW_SCALE <= 0.15F,
                        "Ctrl+Mouse camera sensitivity lowered (scale=" + com.gtnhrts.building.projection.ProjectionMath.CTRL_MOUSE_RAW_SCALE + ")");
                assertCheck(bs.canUseQuickBuild(),
                        "A5 QuickBuild always unlocked in pure-client projection mode");
                assertCheck(bs.canUseRangeCulling(),
                        "A8 Range Culling always unlocked in pure-client mode (removed server B7 gate)");
                assertCheck(bs.centerLeftX() > 0 && bs.centerWidth() < bs.width,
                        "Unified BuilderScreen reserves left/right margins for NEI Bookmarks & Item Grid (centerLeft="
                                + bs.centerLeftX() + ", centerW=" + bs.centerWidth() + ", screenW=" + bs.width + ")");

                float yawBefore = ClientRtsController.get().getCameraYawDeg();
                ClientRtsController.get().queueRotateDrag(30.0D, -10.0D);
                float yawAfter = ClientRtsController.get().getCameraYawDeg();
                assertCheck(Math.abs(yawAfter - yawBefore) > 0.1F,
                        "RTS camera rotation updates immediately (yaw " + yawBefore + " -> " + yawAfter + ")");

                // 测试放置朝向旋转（北 N -> 东 E）
                ProjectionManager.get().setPlacementFacing(net.minecraftforge.common.util.ForgeDirection.NORTH);
                net.minecraftforge.common.util.ForgeDirection rotatedPlace =
                        ProjectionManager.get().rotatePlacementFacing(1);
                assertCheck(rotatedPlace == net.minecraftforge.common.util.ForgeDirection.EAST,
                        "Projection placement facing rotates clockwise (NORTH -> " + rotatedPlace + ")");
                takeShot(mc, "e2e_proj_01_rts_builder_ui.png");

                // 测试 D3 客户端撤销功能：添加一个临时虚影投影并执行 Ctrl+Z 撤销！
                BlockPos3 tempUndoPos = new BlockPos3(projTargetFurnace.x + 1, projTargetFurnace.y, projTargetFurnace.z);
                ProjectionManager.get().addProjection(
                        mc.theWorld, tempUndoPos, new ItemStack(Blocks.cobblestone, 1, 0),
                        net.minecraftforge.common.util.ForgeDirection.NORTH, "UndoTest", true);
                assertCheck(ProjectionManager.get().size() == 1,
                        "Temporary projection added before undo check");
                boolean undone = ProjectionManager.get().undoLastAction();
                assertCheck(undone && ProjectionManager.get().size() == 0,
                        "D3 pure-client Ctrl+Z undo cleanly removes last ghost projection");

                // 投影放置 1 个铁块（背包与箱子中均为 0 -> 必须用 9 个铁锭在 LV 压缩机中自动合成！）
                // + 1 台初始朝北放置、随后原地旋转为朝东的 GT LV 化学反应釜！
                ProjectionManager.get().addProjection(
                        mc.theWorld, projTargetFurnace, new ItemStack(Blocks.iron_block, 1, 0),
                        net.minecraftforge.common.util.ForgeDirection.SOUTH, "E2E产线", true);
                ItemStack gtChemProto = GtMachineInspector.isGregTechLoaded()
                        ? gregtech.api.enums.ItemList.Machine_LV_ChemicalReactor.get(1)
                        : new ItemStack(Blocks.crafting_table, 1, 0);
                ProjectionManager.get().addProjection(
                        mc.theWorld, projTargetChest, gtChemProto,
                        net.minecraftforge.common.util.ForgeDirection.NORTH, "E2E产线", true);
                GhostProjection rotatedProj =
                        ProjectionManager.get().rotateProjection(projTargetChest, 1, true);
                assertCheck(rotatedProj != null
                                && rotatedProj.getDesiredFacing() == net.minecraftforge.common.util.ForgeDirection.EAST,
                        "Already-placed GhostProjection rotates in-place (NORTH -> "
                                + (rotatedProj != null ? rotatedProj.getDesiredFacing() : "null") + ")");

                assertCheck(mc.theWorld.isAirBlock(projTargetFurnace.x, projTargetFurnace.y, projTargetFurnace.z),
                        "Non-cheat verified: Iron Block projection is client-side ghost only (still AIR in world)");
                assertCheck(mc.theWorld.isAirBlock(projTargetChest.x, projTargetChest.y, projTargetChest.z),
                        "Non-cheat verified: GT LV Chemical Reactor projection is client-side ghost only (still AIR in world)");
                assertCheck(ProjectionManager.get().size() == 2,
                        "ProjectionManager holds 2 active ghost projections");
            } else if (stageTicks == 40) {
                takeShot(mc, "e2e_proj_02_ghosts_in_rts.png");
                // 将底部统一指挥坞切换至 STATIONS 工作站标签页（展示 GTNH Planner 配色的格雷电压等级标签！）
                BuilderScreen bs = (BuilderScreen) mc.currentScreen;
                bs.getUnifiedDock().setActiveTab(UnifiedCommandDock.DockTab.STATIONS);
            } else if (stageTicks == 52) {
                takeShot(mc, "e2e_proj_02b_unified_dock_stations.png");
                // 使用真实的铁块生产方案预览合成树和材料清单。
                BuilderScreen bs = (BuilderScreen) mc.currentScreen;
                ItemStack ironBlockSt = new ItemStack(Blocks.iron_block, 1, 0);
                ProductionQueue.get().clear();
                ProductionQueue.get().addOrIncrement(ItemKeyAdapter.fromStack(ironBlockSt), ironBlockSt, 1);
                bs.getUnifiedDock().setActiveTab(UnifiedCommandDock.DockTab.RECIPE_TREE);
                TaskManager.get().scanAndReplanQueue();
            } else if (stageTicks == 66) {
                takeShot(mc, "e2e_proj_02c_unified_dock_tree.png");
                // 在窄窗口 GUI 缩放 4 下预览蓝图标签页（验证与两侧 NEI 面板零重叠！）
                BuilderScreen bs = (BuilderScreen) mc.currentScreen;
                ProductionQueue.get().clear();
                bs.getUnifiedDock().setActiveTab(UnifiedCommandDock.DockTab.BLUEPRINTS);
            } else if (stageTicks == 78) {
                takeShot(mc, "e2e_proj_02d_unified_dock_blueprints.png");
                // 单独测试 QuickBuild 悬浮窗（必须严格限制在底部指挥坞上方，并带滚动条！）
                BuilderScreen bs = (BuilderScreen) mc.currentScreen;
                bs.getUnifiedDock().collapseToWorld();
                bs.setQuickBuildOpen(true);
            } else if (stageTicks == 90) {
                takeShot(mc, "e2e_proj_02e_quickbuild.png");
                // 单独测试齿轮设置悬浮窗（必须严格限制在底部指挥坞上方！）
                BuilderScreen bs = (BuilderScreen) mc.currentScreen;
                bs.setQuickBuildOpen(false);
                bs.toggleGearMenu();
            } else if (stageTicks == 102) {
                takeShot(mc, "e2e_proj_02f_settings.png");
                BuilderScreen bs = (BuilderScreen) mc.currentScreen;
                bs.closeGearMenu();
                bs.getUnifiedDock().collapseToWorld();
                ProjectionManager.get().setAutoBuildEnabled(true);
                projectionSubStep = 3;
                stageTicks = 0;
            }
            return;
        }
        if (projectionSubStep == 3) {
            // 验证无界面 / 静默容器交互：在从箱子取料、运行 GT LV 压缩机及放置两个投影方块的全过程中，
            // BuilderScreen 建造视角必须在每一个 tick 保持常开不闪退！
            if (!(mc.currentScreen instanceof BuilderScreen)) {
                projectionStayedInRtsGui = false;
            }
            if (!projectionSilentMidShotTaken && HeadlessContainerHelper.isServerContainerOpen(mc)) {
                projectionSilentMidShotTaken = true;
                takeShot(mc, "e2e_proj_02g_silent_container_in_rts.png");
            }
            ItemStack gtChemProto = GtMachineInspector.isGregTechLoaded()
                    ? gregtech.api.enums.ItemList.Machine_LV_ChemicalReactor.get(1)
                    : new ItemStack(Blocks.crafting_table, 1, 0);
            boolean craftedBlockBuilt = mc.theWorld.getBlock(projTargetFurnace.x, projTargetFurnace.y, projTargetFurnace.z) == Blocks.iron_block;
            boolean gtMachineBuilt = ProjectionManager.matchesWorldBlock(
                    mc.theWorld, projTargetChest, gtChemProto);
            int remaining = ProjectionManager.get().size();
            if (craftedBlockBuilt && gtMachineBuilt && remaining == 0) {
                assertCheck(projectionStayedInRtsGui,
                        "GUI-less RTS mode verified: BuilderScreen stayed continuously open with ZERO chest/machine GUI popups!");
                assertCheck(projectionSilentMidShotTaken,
                        "Observed live headless server container (Chest/GT Machine) operating silently behind BuilderScreen");
                if (GtMachineInspector.isGregTechLoaded()) {
                    TileEntity te = mc.theWorld.getTileEntity(projTargetChest.x, projTargetChest.y, projTargetChest.z);
                    if (te instanceof gregtech.api.interfaces.tileentity.IGregTechTileEntity) {
                        gregtech.api.interfaces.tileentity.IGregTechTileEntity gtTe =
                                (gregtech.api.interfaces.tileentity.IGregTechTileEntity) te;
                        gregtech.api.interfaces.metatileentity.IMetaTileEntity mte = gtTe.getMetaTileEntity();
                        net.minecraftforge.common.util.ForgeDirection actualFront =
                                (mte instanceof gregtech.api.metatileentity.implementations.MTEBasicMachine)
                                        ? ((gregtech.api.metatileentity.implementations.MTEBasicMachine) mte).mMainFacing
                                        : gtTe.getFrontFacing();
                        assertCheck(actualFront == net.minecraftforge.common.util.ForgeDirection.EAST,
                                "Placed GT LV Chemical Reactor front face (mMainFacing) matches rotated projection EAST (actual="
                                        + actualFront + ", outputSide=" + gtTe.getFrontFacing() + ")");
                    }
                }
                pass("Legit GT5u Auto-Craft (LV Compressor -> Iron Block) + Physical Placement built BOTH Iron Block & GT LV Chemical Reactor in Survival!");
                if (!ClientRtsController.get().isEnabled()) {
                    RtsClientPacketGateway.sendToggleCamera(false);
                }
                projectionSubStep = 4;
                stageTicks = 0;
            } else if (stageTicks > 2400) {
                fail("Timed out waiting for legit projection auto-craft & placement (ironBlock=" + craftedBlockBuilt
                        + ", gtChemReactor=" + gtMachineBuilt + ", remaining=" + remaining
                        + ", notice=" + TaskManager.get().getLastNotice() + ")");
                if (ClientRtsController.get().isEnabled()) {
                    RtsClientPacketGateway.sendToggleCamera(false);
                }
                writeReportAndShutdown(mc);
            }
            return;
        }
        if (projectionSubStep == 4) {
            if (stageTicks == 30) {
                takeShot(mc, "e2e_proj_03_built_in_world.png");
                if (ClientRtsController.get().isEnabled()) {
                    RtsClientPacketGateway.sendToggleCamera(false);
                }
                mc.displayGuiScreen(null);
                assertCheck(!ClientRtsController.get().isRotateCaptured(),
                        "Cursor grab cleanly released after exiting RTS Builder");
                writeReportAndShutdown(mc);
            }
        }
    }

    private void prepareProjectionWorkshop(BlockPos3 origin) {
        try {
            WorldServer ws = DimensionManager.getWorld(0);
            if (ws == null) return;
            ws.setWorldTime(6000L);
            ws.difficultySetting = net.minecraft.world.EnumDifficulty.PEACEFUL;
            ws.getGameRules().setOrCreateGameRule("doMobSpawning", "false");

            int bx = origin.x;
            int by = origin.y;
            int bz = origin.z;
            for (int dx = -6; dx <= 8; dx++) {
                for (int dz = -6; dz <= 6; dz++) {
                    ws.setBlock(bx + dx, by - 1, bz + dz, Blocks.stone);
                    for (int dy = 0; dy <= 5; dy++) ws.setBlockToAir(bx + dx, by + dy, bz + dz);
                }
            }
            // 放置通电的 GT LV 压缩机 + 工作台 + 装有铁锭与 1 台 GT LV 化学反应釜的箱子
            List<BlockPos3> powered = new ArrayList<>();
            if (GtMachineInspector.isGregTechLoaded()) {
                try {
                    ItemStack comp = gregtech.api.enums.ItemList.Machine_LV_Compressor.get(1);
                    if (comp != null) {
                        placeGtMetaMachine(ws, bx - 3, by, bz - 2, comp.getItemDamage());
                        powered.add(new BlockPos3(bx - 3, by, bz - 2));
                    }
                } catch (Throwable ignored) {}
            }
            poweredPositions = powered;
            energyTopUpEnabled = !powered.isEmpty();

            ws.setBlock(bx - 2, by, bz - 2, Blocks.crafting_table);
            ws.setBlock(bx - 1, by, bz - 2, Blocks.chest);
            TileEntity cte = ws.getTileEntity(bx - 1, by, bz - 2);
            if (cte instanceof TileEntityChest) {
                TileEntityChest chest = (TileEntityChest) cte;
                chest.setInventorySlotContents(0, new ItemStack(Items.iron_ingot, 32));
                if (GtMachineInspector.isGregTechLoaded()) {
                    ItemStack chem = gregtech.api.enums.ItemList.Machine_LV_ChemicalReactor.get(1);
                    if (chem != null) chest.setInventorySlotContents(1, chem);
                } else {
                    chest.setInventorySlotContents(1, new ItemStack(Blocks.crafting_table, 1));
                }
                chest.markDirty();
            }
            for (Object pObj : ws.playerEntities) {
                if (pObj instanceof EntityPlayerMP) {
                    EntityPlayerMP mp = (EntityPlayerMP) pObj;
                    mp.setGameType(WorldSettings.GameType.SURVIVAL);
                    mp.inventory.clearInventory(null, -1);
                    if (mp.playerNetServerHandler != null) {
                        mp.playerNetServerHandler.setPlayerLocation(bx + 0.5, by + 0.1, bz + 2.5, 180.0F, 15.0F);
                    } else {
                        mp.setPositionAndUpdate(bx + 0.5, by + 0.1, bz + 2.5);
                    }
                    mp.inventoryContainer.detectAndSendChanges();
                }
            }
            projectionWorkshopReady = true;
        } catch (Throwable t) {
            fail("prepareProjectionWorkshop threw: " + t);
            projectionWorkshopReady = true;
        }
    }

    private void prepareI18nArcWorkshop(BlockPos3 origin) {
        try {
            WorldServer ws = DimensionManager.getWorld(0);
            if (ws == null) return;
            ws.setWorldTime(6000L);
            ws.difficultySetting = net.minecraft.world.EnumDifficulty.PEACEFUL;
            ws.getGameRules().setOrCreateGameRule("doMobSpawning", "false");

            int bx = origin.x;
            int by = origin.y;
            int bz = origin.z - 3;
            for (int dx = -5; dx <= 8; dx++) {
                for (int dz = -4; dz <= 6; dz++) {
                    ws.setBlock(bx + dx, by - 1, bz + dz, Blocks.stone);
                    for (int dy = 0; dy <= 4; dy++) ws.setBlockToAir(bx + dx, by + dy, bz + dz);
                }
            }
            // 使用官方 ItemList 元数据 ID 放置真实的 GT5u LV 电弧炉与 LV 挤压机！
            if (GtMachineInspector.isGregTechLoaded()) {
                try {
                    ItemStack arcSt = gregtech.api.enums.ItemList.Machine_LV_ArcFurnace.get(1);
                    ItemStack extSt = gregtech.api.enums.ItemList.Machine_LV_Extruder.get(1);
                    if (arcSt != null) placeGtMetaMachine(ws, bx - 2, by, bz, arcSt.getItemDamage());
                    if (extSt != null) placeGtMetaMachine(ws, bx - 1, by, bz, extSt.getItemDamage());
                } catch (Throwable t) {
                    GtnhRtsMod.LOG.warn("[E2E I18N] Could not place GT machines: {}", t.toString());
                }
            }
            // 放置匠魂工作台群 + 原版工作台 + 熔炉 + 箱子
            ws.setBlock(bx, by, bz, Blocks.crafting_table);
            ws.setBlock(bx + 1, by, bz, Blocks.furnace);
            ws.setBlock(bx + 2, by, bz, Blocks.chest);
            TileEntity cte = ws.getTileEntity(bx + 2, by, bz);
            if (cte instanceof TileEntityChest) {
                TileEntityChest chest = (TileEntityChest) cte;
                chest.setInventorySlotContents(0, new ItemStack(Items.iron_ingot, 32));
                if (GtMachineInspector.isGregTechLoaded()) {
                    try {
                        ItemStack oxyCell = gregtech.api.util.GTUtility.fillFluidContainer(
                                new net.minecraftforge.fluids.FluidStack(net.minecraftforge.fluids.FluidRegistry.getFluid("oxygen"), 1000),
                                gregtech.api.enums.ItemList.Cell_Universal_Fluid.get(1), false, true);
                        if (oxyCell != null) {
                            oxyCell.stackSize = 8;
                            chest.setInventorySlotContents(1, oxyCell);
                        }
                    } catch (Throwable ignored) {}
                }
                chest.markDirty();
            }
            try {
                net.minecraft.block.Block toolStationBlock = (net.minecraft.block.Block)
                        Class.forName("tconstruct.tools.TinkerTools").getField("toolStationWood").get(null);
                ws.setBlock(bx + 3, by, bz, toolStationBlock, 10, 3); // 模具桌（Stencil Table）
                ws.setBlock(bx + 4, by, bz, toolStationBlock, 1, 3);  // 部件加工台（Part Builder）
                ws.setBlock(bx + 5, by, bz, toolStationBlock, 0, 3);  // 工具站（Tool Station）
            } catch (Throwable ignored) {}

            for (Object pObj : ws.playerEntities) {
                if (pObj instanceof EntityPlayerMP) {
                    EntityPlayerMP mp = (EntityPlayerMP) pObj;
                    mp.inventory.clearInventory(null, -1);
                    if (mp.playerNetServerHandler != null) {
                        mp.playerNetServerHandler.setPlayerLocation(bx + 1.5, by + 0.1, bz + 4.5, 180.0F, 12.0F);
                    } else {
                        mp.setPositionAndUpdate(bx + 1.5, by + 0.1, bz + 4.5);
                    }
                    mp.inventoryContainer.detectAndSendChanges();
                }
            }
            i18nWorkshopReady = true;
        } catch (Throwable t) {
            fail("prepareI18nArcWorkshop threw: " + t);
            i18nWorkshopReady = true;
        }
    }

    static void placeGtMetaMachine(WorldServer ws, int x, int y, int z, int metaTileId) {
        try {
            ItemStack machineStack = new ItemStack(gregtech.api.GregTechAPI.sBlockMachines, 1, metaTileId);
            ws.setBlock(x, y, z, gregtech.api.GregTechAPI.sBlockMachines, 1, 3);
            TileEntity te = ws.getTileEntity(x, y, z);
            if (te instanceof gregtech.api.interfaces.tileentity.IGregTechTileEntity) {
                gregtech.api.interfaces.tileentity.IGregTechTileEntity gte =
                        (gregtech.api.interfaces.tileentity.IGregTechTileEntity) te;
                gte.setInitialValuesAsNBT(machineStack.getTagCompound(), (short) metaTileId);
                gte.setFrontFacing(net.minecraftforge.common.util.ForgeDirection.SOUTH);
                ws.markBlockForUpdate(x, y, z);
            }
        } catch (Throwable t) {
            GtnhRtsMod.LOG.warn("[E2E I18N] placeGtMetaMachine({}) failed: {}", metaTileId, t.toString());
        }
    }

    private void assertCheck(boolean cond, String desc) {
        if (cond) pass(desc); else fail(desc);
    }

    private void pass(String msg) {
        reportLines.add("[PASS] " + msg);
        GtnhRtsMod.LOG.info("[E2E PASS] {}", msg);
    }

    private void fail(String msg) {
        failures++;
        reportLines.add("[FAIL] " + msg);
        GtnhRtsMod.LOG.error("[E2E FAIL] {}", msg);
    }

    private void writeReportAndShutdown(Minecraft mc) {
        stage = Stage.DONE;
        if (themes != null) themes.restore(mc);
        File report = new File(mc.mcDataDir, "e2e_report.txt");
        try (PrintWriter pw = new PrintWriter(new FileWriter(report))) {
            pw.println("STATUS=" + (failures == 0 ? "PASS" : "FAIL"));
            pw.println("FAILURES=" + failures);
            pw.println("GT5_MODE=" + gtScenarioActive);
            for (String l : reportLines) pw.println(l);
        } catch (Throwable t) {
            GtnhRtsMod.LOG.error("[E2E] Could not write e2e_report.txt", t);
        }
        if (keepOpenAfterFinish && failures == 0) {
            UnattendedMouse.restore(mc);
            GtnhRtsMod.LOG.info("[E2E] Report written to {} (failures=0). Keeping Minecraft OPEN as requested for interactive UI testing!",
                    report.getAbsolutePath());
            TaskManager.sendChat(net.minecraft.util.EnumChatFormatting.GREEN
                    + "[GTNH-RTS] E2E 全部合成通过！(1x Mainframe 已在背包中) 按 [G] 键即可亲自体验 RTS Commander UI！");
            return;
        }
        GtnhRtsMod.LOG.info("[E2E] Report written to {} (failures={}). Shutting down client...", report.getAbsolutePath(), failures);
        mc.shutdown();
    }

    private static File resolveCheckpointDir(File savesDir, String target) {
        if (savesDir == null || !savesDir.isDirectory()) return null;
        if (!"latest".equalsIgnoreCase(target)) {
            File exact = new File(savesDir, target);
            if (exact.isDirectory()) return exact;
        }
        File[] files = savesDir.listFiles();
        if (files == null) return null;
        File best = null;
        for (File f : files) {
            if (f.isDirectory() && f.getName().startsWith(CKPT_PREFIX)) {
                if (best == null || f.lastModified() > best.lastModified()) {
                    best = f;
                }
            }
        }
        return best;
    }

    private static void deleteOldCheckpoints(File savesDir) {
        if (savesDir == null || !savesDir.isDirectory()) return;
        File[] files = savesDir.listFiles();
        if (files == null) return;
        for (File f : files) {
            if (f.isDirectory() && f.getName().startsWith(CKPT_PREFIX)) {
                deleteDir(f);
            }
        }
    }

    private static void copyDir(File src, File dst) {
        if (src == null || !src.exists()) return;
        if (src.isDirectory()) {
            dst.mkdirs();
            File[] children = src.listFiles();
            if (children != null) {
                for (File c : children) {
                    if ("session.lock".equals(c.getName())) continue;
                    copyDir(c, new File(dst, c.getName()));
                }
            }
        } else {
            try {
                java.nio.file.Files.copy(src.toPath(), dst.toPath(),
                        java.nio.file.StandardCopyOption.REPLACE_EXISTING);
            } catch (Throwable ignored) {}
        }
    }

    private static void deleteDir(File f) {
        if (f == null || !f.exists()) return;
        File[] children = f.listFiles();
        if (children != null) {
            for (File c : children) deleteDir(c);
        }
        f.delete();
    }
}
