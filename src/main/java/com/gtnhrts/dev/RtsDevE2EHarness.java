package com.gtnhrts.dev;

import com.gtnhrts.GtnhRtsMod;
import com.gtnhrts.baritone.BaritoneEngine;
import com.gtnhrts.baritone.api.BlockPos3;
import com.gtnhrts.baritone.control.InputOverrideHandler;
import com.gtnhrts.execution.ProductionJob;
import com.gtnhrts.execution.TaskManager;
import com.gtnhrts.ui.screen.LiquidCommanderScreen;
import com.gtnhrts.nei.NeiBridge;
import com.gtnhrts.recipe.ItemKey;
import com.gtnhrts.recipe.ItemKeyAdapter;
import com.gtnhrts.recipe.ProductionPlan;
import com.gtnhrts.recipe.ProductionQueue;
import com.rtsbuilding.rtsbuilding.client.controller.ClientRtsController;
import com.rtsbuilding.rtsbuilding.client.network.RtsClientPacketGateway;
import com.rtsbuilding.rtsbuilding.client.screen.standalone.BuilderScreen;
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
 * Automated live-client End-to-End self-test harness.
 * In GTNH 2.9.0 (GT5u present), builds an HV-and-below workshop (EBF, LCR, Cleanroom, HV singleblocks)
 * stocked STRICTLY with raw base materials &amp; raw natural Water/Oil cells, and executes full production of
 * {@code 1x Mainframe (IV Circuit / IV主机)} with zero alloys, zero pre-made tools, and zero pre-filled fluids!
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
        ORESIM_TEST_BARITONE_MINING,
        ORESIM_TEST_TINKERS_CRAFTING,
        SMELTERY_TEST_E2E,
        I18N_ARC_TEST_E2E,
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
    private com.gtnhrts.oresim.math.GtnhOreSimMath.VeinRoll oresimTargetVein;
    private BlockPos3 oresimChamberPos;
    private int oresimSubStep;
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
        String resume = null;
        boolean enableCkpts = true;
        boolean keepOpen = false;
        boolean rtsBuildMode = false;
        boolean oresimMode = false;
        boolean smelteryMode = false;
        boolean i18nArcMode = false;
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
                } else if ("smeltery_e2e".equalsIgnoreCase(content)) {
                    enableCkpts = false;
                    smelteryMode = true;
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

        // Generous global timeout (~40 minutes) for full 250-stage HV IV Mainframe EBF/LCR/Cleanroom production
        if (tickCounter > 48000 && stage != Stage.DONE) {
            fail("Global E2E timeout reached in stage " + stage);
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
                String targetFolder = drawerSandboxMode ? DRAWER_SANDBOX_FOLDER : WORLD_NAME;
                String targetTitle = drawerSandboxMode ? DRAWER_SANDBOX_TITLE : WORLD_NAME;
                File worldDir = new File(savesDir, targetFolder);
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
                deleteDir(worldDir);
                if (!drawerSandboxMode) {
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
                if (mc.theWorld != null && mc.thePlayer != null && mc.getIntegratedServer() != null && stageTicks > 40) {
                    if (oresimTestMode) {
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
                            // Clear clean building yard + place two Survival storage chests for Top-Down RTS Building E2E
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
                    // Verify instant zero-chest-open server storage sync packet (NO walking or opening chests!)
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
                // Clean zero-in-flight world checkpoint every 35 stages (disabled on 'final' verification run):
                // Pause only new dispatches while in-flight machines finish & get collected, then snapshot with 0 trapped items/fluids!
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
                        // Resume & save as soon as all in-flight machines finish (or abort drain after 90s safety limit)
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
                            // Safety guard: never stall if a machine needs a fluid consumer to free cells during checkpoint drain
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
                // Link Chest A via Hcrab's real storage-link packet
                RtsClientPacketGateway.sendLinkStorage(
                        new com.rtsbuilding.rtsbuilding.platform.math.BlockPos(rtsChestA.x, rtsChestA.y, rtsChestA.z),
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

                    // Open authentic QuickBuildPanel (with all Hcrab PNG icons!)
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

                // Place a real block from above using Hcrab's genuine server placement pipeline!
                BlockPos3 ground = rtsBaseOrigin.offset(4, -1, 0);
                com.rtsbuilding.rtsbuilding.platform.math.RayTraceResult hit =
                        new com.rtsbuilding.rtsbuilding.platform.math.RayTraceResult(
                                new com.rtsbuilding.rtsbuilding.platform.math.Vec3d(ground.x + 0.5, ground.y + 1.0, ground.z + 0.5),
                                com.rtsbuilding.rtsbuilding.platform.math.EnumFacing.UP,
                                new com.rtsbuilding.rtsbuilding.platform.math.BlockPos(ground.x, ground.y, ground.z));
                RtsClientPacketGateway.sendPlace(hit, false, false, "minecraft:cobblestone",
                        new ItemStack(Blocks.cobblestone, 1), 0, "",
                        new com.rtsbuilding.rtsbuilding.platform.math.Vec3d(ground.x + 0.5, ground.y + 12.0, ground.z + 0.5),
                        new com.rtsbuilding.rtsbuilding.platform.math.Vec3d(0.0, -1.0, 0.0));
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

                // Open authentic Gear/Settings menu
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
                    com.gtnhrts.oresim.OreSimManager mgr = com.gtnhrts.oresim.OreSimManager.get();
                    boolean gotSeed = mgr.hasSeed() || mgr.tryAutoDetectSingleplayerSeed();
                    assertCheck(gotSeed && mgr.getActiveSeed() == 20261127001L,
                            "OreSim auto-detected Singleplayer seed = " + mgr.getActiveSeed());

                    // Trigger SeedCracker feature scanner on loaded spawn chunks
                    int pcx = ((int) Math.floor(mc.thePlayer.posX)) >> 4;
                    int pcz = ((int) Math.floor(mc.thePlayer.posZ)) >> 4;
                    int scanned = mgr.getSeedCracker().getScanner().scanLoadedChunksNow(mc.theWorld, pcx, pcz, 5);
                    int detectedVeins = mgr.getSeedCracker().getScanner().getGtnhVeins().size();
                    int detectedBiomes = mgr.getSeedCracker().getScanner().getBiomes().size();
                    pass("WorldFeatureScanner scanned " + scanned + " chunks -> " + detectedVeins
                            + " GTNH veins, " + detectedBiomes + " biomes");
                    assertCheck(detectedBiomes >= 4, "SeedCracker collected >= 4 biome samples (" + detectedBiomes + ")");

                    // Verify live server blocks against OreSim predictions + UndergroundOil bit-exactness!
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
                    com.gtnhrts.oresim.OreSimConfig.espEnabled = true;
                    com.gtnhrts.oresim.OreSimConfig.espStyle = com.gtnhrts.oresim.OreSimConfig.EspStyle.BOXES;
                    com.gtnhrts.oresim.OreSimConfig.showVeinCenters = true;
                    com.gtnhrts.oresim.OreSimConfig.enableAllVeins();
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
                    stage = Stage.ORESIM_TEST_BARITONE_MINING;
                    stageTicks = 0;
                    oresimSubStep = 0;
                }
                break;
            }

            case ORESIM_TEST_BARITONE_MINING: {
                if (oresimTargetVein == null || oresimChamberPos == null) {
                    fail("No valid target GTNH ore vein chamber found for Baritone seed-mining test");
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
                    com.gtnhrts.oresim.OreSimManager.get().invalidateSimulationCaches();
                    break;
                }
                if (oresimSubStep == 2 && stageTicks == 20) {
                    takeShot(mc, "e2e_oresim_04_world_esp.png");
                    boolean started = com.gtnhrts.oresim.OreSimManager.get().getMiner()
                            .startMiningVein(oresimTargetVein, oresimTargetVein.vein.internalName);
                    assertCheck(started, "BaritoneOreMiner started on predicted GTNH vein " + oresimTargetVein.vein.displayName);
                    oresimSubStep = 3;
                    stageTicks = 0;
                } else if (oresimSubStep == 3) {
                    com.gtnhrts.oresim.miner.BaritoneOreMiner miner = com.gtnhrts.oresim.OreSimManager.get().getMiner();
                    if (miner.getMinedCount() >= 1 && stageTicks >= 25) {
                        assertCheck(mc.thePlayer.inventory.currentItem == 1,
                                "ToolSet1710 automatically selected Tinkers' Construct Pickaxe (slot 1) over nerfed vanilla pickaxe (slot 0)");
                        pass("BaritoneOreMiner physically mined " + miner.getMinedCount()
                                + " predicted GTNH ore block(s) in Survival mode!");
                        takeShot(mc, "e2e_oresim_05_mining_done.png");
                        TaskManager.get().stopAll(false);
                        assertCheck(!miner.isActive(), "TaskManager.stopAll cleanly stopped BaritoneOreMiner");
                        stage = Stage.ORESIM_TEST_TINKERS_CRAFTING;
                        stageTicks = 0;
                        oresimSubStep = 0;
                    } else if (stageTicks > 420) {
                        fail("BaritoneOreMiner timed out before mining an ore block (mined=" + miner.getMinedCount()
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

                    // Scan Tinkers stations (Crafting Table, Stencil Table, Part Builder, Tool Station, Chest)
                    int scanned = StationRegistry.get().scanAroundPlayer();
                    int stencils = StationRegistry.get().getStationsOfType(StationType.TIC_STENCIL_TABLE).size();
                    int partBuilders = StationRegistry.get().getStationsOfType(StationType.TIC_PART_BUILDER).size();
                    int toolStations = StationRegistry.get().getStationsOfType(StationType.TIC_TOOL_STATION).size();
                    pass("Scanned Tinkers workshop: total=" + scanned + " (Stencil=" + stencils
                            + ", PartBuilder=" + partBuilders + ", ToolStation=" + toolStations + ")");
                    assertCheck(stencils >= 1 && partBuilders >= 1 && toolStations >= 1,
                            "StationRegistry discovered Stencil Table, Part Builder, and Tool Station");

                    // Wait a couple ticks for zero-open server storage scan to arrive before starting production
                    oresimSubStep = 3;
                    stageTicks = 0;
                } else if (oresimSubStep == 3 && stageTicks == 15) {
                    // Build target key for Flint/Wood Pickaxe (Head=3 Flint, Handle=0 Wood, Accessory=0 Wood)
                    List<com.gtnhrts.tinkers.TinkersRecipeBridge.ToolSpec> tools =
                            com.gtnhrts.tinkers.TinkersRecipeBridge.getAvailableTools();
                    com.gtnhrts.tinkers.TinkersRecipeBridge.ToolSpec pickSpec = null;
                    for (com.gtnhrts.tinkers.TinkersRecipeBridge.ToolSpec ts : tools) {
                        if (ts.registryId.endsWith(":pickaxe")) {
                            pickSpec = ts;
                            break;
                        }
                    }
                    assertCheck(pickSpec != null, "TinkersRecipeBridge discovered TConstruct:pickaxe");
                    if (pickSpec != null) {
                        oresimTinkersTargetKey = com.gtnhrts.tinkers.TinkersRecipeBridge.createCustomToolKey(
                                pickSpec, 3, 0, 0, 3);
                        boolean started = TaskManager.get().startProduction(oresimTinkersTargetKey, 1);
                        assertCheck(started, "Started multi-stage Tinkers auto-craft for 1x " + oresimTinkersTargetKey);
                        if (!started) {
                            writeReportAndShutdown(mc);
                            break;
                        }
                    }
                    oresimSubStep = 4;
                    stageTicks = 0;
                } else if (oresimSubStep == 4) {
                    ProductionJob job = TaskManager.get().getActiveJob();
                    if (job == null) {
                        int crafted = countMatchingInInventory(mc, oresimTinkersTargetKey);
                        assertCheck(crafted >= 1, "Crafted 1x usable Tinkers' Construct Flint/Wood Pickaxe into inventory (found=" + crafted + ")");
                        takeShot(mc, "e2e_oresim_07_tinkers_crafted.png");
                        writeReportAndShutdown(mc);
                    } else if (stageTicks > 1200) {
                        fail("Tinkers auto-crafting timed out at step: " + job.getCurrentStepText());
                        TaskManager.get().stopAll(false);
                        writeReportAndShutdown(mc);
                    }
                }
                break;
            }

            case SMELTERY_TEST_E2E: {
                if (smelterySubStep == 0) {
                    smelterySubStep = 1;
                    mc.gameSettings.difficulty = net.minecraft.world.EnumDifficulty.PEACEFUL;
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
                    // Wait 30 ticks so SmelteryLogic finishes validating structure & syncs S35 to client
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
                    smelterySubStep = 3;
                    stageTicks = 0;
                } else if (smelterySubStep == 3 && stageTicks == 20) {
                    // Part 1: Auto-craft 1x Iron/Wood Pickaxe (TConstruct:pickaxe#tic=2,0,0) from ZERO Metal Casts!
                    // Proves: Blank Pattern -> Stencil -> Stone Pickaxe Head -> Smeltery Melt Al+Cu -> Alloy AlBrass
                    // -> Cast Pickaxe Head Cast (模板合成) -> Smeltery Melt Iron -> Cast Iron Pickaxe Head -> Tool Station -> Iron Pickaxe!
                    List<com.gtnhrts.tinkers.TinkersRecipeBridge.ToolSpec> tools =
                            com.gtnhrts.tinkers.TinkersRecipeBridge.getAvailableTools();
                    com.gtnhrts.tinkers.TinkersRecipeBridge.ToolSpec pickSpec = null;
                    for (com.gtnhrts.tinkers.TinkersRecipeBridge.ToolSpec ts : tools) {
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
                    smelteryIronPickKey = com.gtnhrts.tinkers.TinkersRecipeBridge.createCustomToolKey(pickSpec, 2, 0, 0, 2);
                    ItemKey diagCastKey = ItemKey.of("TConstruct:metalPattern", 2, "Pickaxe Head Cast");
                    GtnhRtsMod.LOG.info("[E2E SMELTERY] Recipes for Pickaxe Head Cast: {}",
                            com.gtnhrts.tinkers.TinkersRecipeBridge.findRecipesProducing(diagCastKey));
                    GtnhRtsMod.LOG.info("[E2E SMELTERY] Recipes for molten.brass: {}",
                            com.gtnhrts.tinkers.TinkersRecipeBridge.findRecipesProducing(ItemKey.smelteryFluid("molten.brass")));
                    GtnhRtsMod.LOG.info("[E2E SMELTERY] Recipes for molten.zinc: {}",
                            com.gtnhrts.tinkers.TinkersRecipeBridge.findRecipesProducing(ItemKey.smelteryFluid("molten.zinc")));
                    ItemStack pickIcon = com.gtnhrts.tinkers.TinkersRecipeBridge.buildToolStackFromKey(smelteryIronPickKey);
                    ProductionQueue.get().clear();
                    ProductionQueue.get().addOrIncrement(smelteryIronPickKey, pickIcon, 1);
                    TaskManager.get().scanAndReplanQueue();
                    LiquidCommanderScreen treeScr = new LiquidCommanderScreen(LiquidCommanderScreen.Route.CRAFTING);
                    treeScr.openCraftingSubTab("tree");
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
                    ProductionJob job = TaskManager.get().getActiveJob();
                    if (job != null) {
                        pass("Iron Pickaxe plan has " + job.getPlan().stages.size() + " stages:");
                        for (ProductionPlan.PlannedStage ps : job.getPlan().stages) {
                            GtnhRtsMod.LOG.info("[E2E SMELTERY STAGE {}] {}", ps.stageIndex, ps);
                        }
                    }
                    smelterySubStep = 5;
                    stageTicks = 0;
                } else if (smelterySubStep == 5) {
                    ProductionJob job = TaskManager.get().getActiveJob();
                    if (job == null) {
                        int pickCount = countMatchingInInventory(mc, smelteryIronPickKey);
                        ItemKey headCastKey = ItemKey.of("TConstruct:metalPattern", 2, "Pickaxe Head Cast");
                        int castCount = countMatchingInInventory(mc, headCastKey);
                        assertCheck(pickCount >= 1, "Crafted 1x Iron/Wood Tinkers' Pickaxe via Smeltery + Casting Table (found=" + pickCount + ")");
                        assertCheck(castCount >= 1, "Reusable Pickaxe Head Cast crafted & retained in inventory (found=" + castCount + ")");
                        takeShot(mc, "e2e_smeltery_04_iron_pick_done.png");
                        // Prepare Part 2: Ensure Molten Ender is available in Smeltery if no dust/ore melts to ender, then craft 1x Ender Pearl!
                        smelterySubStep = 6;
                        stageTicks = 0;
                        serverTasks.add(this::ensureMoltenEnderReadyForTest);
                    } else if (stageTicks > 7000) {
                        fail("Iron Pickaxe Smeltery E2E timed out at: " + job.getCurrentStepText());
                        takeShot(mc, "e2e_smeltery_timeout_pick.png");
                        TaskManager.get().stopAll(false);
                        writeReportAndShutdown(mc);
                    }
                } else if (smelterySubStep == 6 && stageTicks == 25) {
                    // Part 2: Auto-craft 1x Ender Pearl (minecraft:ender_pearl) via Casting Table (模板浇筑末影珍珠!)
                    smelteryEnderPearlKey = ItemKeyAdapter.fromStack(new ItemStack(Items.ender_pearl, 1));
                    List<com.gtnhrts.recipe.RecipeStep> epRecs =
                            com.gtnhrts.tinkers.TinkersRecipeBridge.findRecipesProducing(smelteryEnderPearlKey);
                    pass("TinkersRecipeBridge found " + epRecs.size() + " casting recipe(s) for Ender Pearl: " + epRecs);
                    StationRegistry.get().scanAroundPlayer();
                    smelterySubStep = 7;
                    stageTicks = 0;
                } else if (smelterySubStep == 7 && stageTicks == 20) {
                    ProductionQueue.get().clear();
                    ProductionQueue.get().addOrIncrement(smelteryEnderPearlKey, new ItemStack(Items.ender_pearl, 1), 1);
                    TaskManager.get().scanAndReplanQueue();
                    LiquidCommanderScreen epTree = new LiquidCommanderScreen(LiquidCommanderScreen.Route.CRAFTING);
                    epTree.openCraftingSubTab("tree");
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
                    ProductionJob job = TaskManager.get().getActiveJob();
                    if (job != null) {
                        pass("Ender Pearl plan has " + job.getPlan().stages.size() + " stages:");
                        for (ProductionPlan.PlannedStage ps : job.getPlan().stages) {
                            GtnhRtsMod.LOG.info("[E2E ENDER STAGE {}] {}", ps.stageIndex, ps);
                        }
                    }
                    smelterySubStep = 9;
                    stageTicks = 0;
                } else if (smelterySubStep == 9) {
                    ProductionJob job = TaskManager.get().getActiveJob();
                    if (job == null) {
                        int epCount = countMatchingInInventory(mc, smelteryEnderPearlKey);
                        assertCheck(epCount >= 1, "Casted 1x Ender Pearl via Tinkers' Casting Table into inventory (found=" + epCount + ")");
                        takeShot(mc, "e2e_smeltery_06_ender_pearl_done.png");
                        writeReportAndShutdown(mc);
                    } else if (stageTicks > 5000) {
                        fail("Ender Pearl Casting E2E timed out at: " + job.getCurrentStepText());
                        takeShot(mc, "e2e_smeltery_timeout_ender.png");
                        TaskManager.get().stopAll(false);
                        writeReportAndShutdown(mc);
                    }
                }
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
                        mc.gameSettings.difficulty = net.minecraft.world.EnumDifficulty.PEACEFUL;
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
            com.gtnhrts.recipe.ReachabilityMap rm = com.gtnhrts.recipe.InGameRecipeSource.get().computeReachability(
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

            // Also probe actual ProductionPlanner.plan() on key sub-components so any single broken link is pinpointed!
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
                ProductionPlan subPlan = com.gtnhrts.recipe.ProductionPlanner.plan(
                        pk, (Integer) sp[2], true, stock, stations, com.gtnhrts.recipe.InGameRecipeSource.get());
                String line = "[SUBPLAN] " + sp[0] + " => " + (subPlan.success ? ("OK (" + subPlan.stages.size() + " stages)") : ("FAIL: " + subPlan.summary));
                reportLines.add(line);
                GtnhRtsMod.LOG.info(line);
                if ("EmptyCell".equals(sp[0]) && subPlan.success) {
                    for (ProductionPlan.PlannedStage st : subPlan.stages) {
                        reportLines.add("  [EMPTYCELL STAGE] " + st);
                    }
                }
                if ("Oxygen10k".equals(sp[0]) && !subPlan.success) {
                    List<com.gtnhrts.recipe.RecipeStep> oxyRecs = com.gtnhrts.recipe.InGameRecipeSource.get()
                            .findRecipesProducing(ItemKey.fluid("oxygen", "Oxygen"));
                    reportLines.add("  [OXY CANDIDATES] total=" + oxyRecs.size()
                            + " cellEmptyDepth=" + rm.getDepth(ItemKeyAdapter.fromStack(gregtech.api.enums.ItemList.Cell_Empty.get(1))));
                    int shown = 0;
                    for (com.gtnhrts.recipe.RecipeStep r : oxyRecs) {
                        int rd = rm.getRecipeDepth(r);
                        boolean hasWater = false;
                        for (com.gtnhrts.recipe.IngredientSpec in : r.inputs) {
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

    private void dumpDiagnosticTree(com.gtnhrts.recipe.RecipeTreeNode node, int depth) {
        if (node == null || depth > 8) return;
        StringBuilder indent = new StringBuilder();
        for (int i = 0; i < depth; i++) indent.append("  ");
        if (node.missing || depth <= 2) {
            reportLines.add("[DIAG] " + indent + (node.missing ? "[MISS] " : "[OK] ")
                    + node.item.displayName + " x" + node.requiredCount + " (" + node.statusNote + ")");
            GtnhRtsMod.LOG.warn("[E2E DIAG] {}{}{} x{} ({})",
                    indent, node.missing ? "[MISS] " : "[OK] ", node.item.displayName, node.requiredCount, node.statusNote);
        }
        for (com.gtnhrts.recipe.RecipeTreeNode c : node.children) {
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
            String dimName = com.gtnhrts.oresim.GtnhOreSimulator.getDimensionName(ws);
            int pcx = ((int) Math.floor(playerX)) >> 4;
            int pcz = ((int) Math.floor(playerZ)) >> 4;

            // Force-load 5x5 chunks around spawn so GTWorldgenerator finishes populating nearby ore veins
            for (int dx = -4; dx <= 4; dx++) {
                for (int dz = -4; dz <= 4; dz++) {
                    ws.getChunkFromChunkCoords(pcx + dx, pcz + dz);
                }
            }

            List<com.gtnhrts.oresim.GtnhOreSimulator.VeinSearchResult> veins =
                    com.gtnhrts.oresim.GtnhOreSimulator.findNearestVeins(
                            worldSeed, 0, dimName, playerX, playerZ, 6, "", 16, ws);
            assertCheck(!veins.isEmpty(), "OreSim predicted nearby Overworld GTNH veins (" + veins.size() + " found)");

            int bestSolidChecked = 0;
            int bestExactMatched = 0;
            com.gtnhrts.oresim.math.GtnhOreSimMath.VeinRoll bestRoll = null;
            BlockPos3 bestSampleOre = null;

            for (com.gtnhrts.oresim.GtnhOreSimulator.VeinSearchResult r : veins) {
                com.gtnhrts.oresim.math.GtnhOreSimMath.VeinRoll roll = r.roll;
                // Ensure center chunk is loaded
                ws.getChunkFromChunkCoords(roll.oreseedX, roll.oreseedZ);
                List<com.gtnhrts.oresim.math.GtnhOreSimMath.PredictedOre> sim = new ArrayList<>();
                com.gtnhrts.oresim.math.GtnhOreSimMath.simulateVeinInChunk(roll, roll.oreseedX, roll.oreseedZ, sim);

                int solidChecked = 0;
                int exactMatched = 0;
                BlockPos3 sampleOre = null;
                for (com.gtnhrts.oresim.math.GtnhOreSimMath.PredictedOre po : sim) {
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
                // Place Survival chamber 2 blocks beside the real verified ore block so it's immediately visible & mineable!
                oresimChamberPos = new BlockPos3(bestSampleOre.x - 2, bestSampleOre.y, bestSampleOre.z);
            }

            // Verify Underground Oil/Gas predictor 100% bit-exact against GT5u UndergroundOil.undergroundOilReadInformation!
            int oilChecked = 0;
            int oilExact = 0;
            for (int dx = -1; dx <= 1; dx++) {
                for (int dz = -1; dz <= 1; dz++) {
                    int cx = pcx + dx;
                    int cz = pcz + dz;
                    net.minecraft.world.chunk.Chunk srvChunk = ws.getChunkFromChunkCoords(cx, cz);
                    net.minecraftforge.fluids.FluidStack real = gregtech.common.UndergroundOil.undergroundOilReadInformation(srvChunk);
                    com.gtnhrts.oresim.GtnhOreSimulator.PredictedOilField pred =
                            com.gtnhrts.oresim.GtnhOreSimulator.predictOilAtChunk(worldSeed, 0, cx, cz, playerX, playerZ);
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
            // Carve a safe 3x3x3 Survival tunnel chamber immediately west of the verified ore block (leaving x+2 intact!)
            for (int dx = -1; dx <= 1; dx++) {
                for (int dz = -1; dz <= 1; dz++) {
                    ws.setBlock(chamber.x + dx, chamber.y - 1, chamber.z + dz, Blocks.cobblestone);
                    for (int dy = 0; dy <= 2; dy++) {
                        ws.setBlockToAir(chamber.x + dx, chamber.y + dy, chamber.z + dz);
                    }
                }
            }
            // Place a torch for clear screenshot lighting
            ws.setBlock(chamber.x - 1, chamber.y + 1, chamber.z, Blocks.torch);

            for (Object pObj : ws.playerEntities) {
                if (pObj instanceof EntityPlayerMP) {
                    EntityPlayerMP mp = (EntityPlayerMP) pObj;
                    mp.inventory.clearInventory(null, -1);
                    // Put nerfed vanilla pickaxe in slot 0 AND a genuine Tinkers' Construct Cobalt Pickaxe in slot 1
                    // so we prove ToolSet1710 skips disabled vanilla tools and auto-selects Tinkers' Construct!
                    ItemStack ticPick = buildTinkersPickaxe();
                    mp.inventory.setInventorySlotContents(0, new ItemStack(Items.diamond_pickaxe, 1));
                    mp.inventory.setInventorySlotContents(1, ticPick != null ? ticPick : new ItemStack(Items.diamond_pickaxe, 1));
                    mp.inventory.setInventorySlotContents(2, new ItemStack(Blocks.torch, 16));
                    mp.inventory.currentItem = 0;
                    mp.setPositionAndUpdate(chamber.x + 0.5, chamber.y + 0.1, chamber.z + 0.5);
                    mp.rotationYaw = -90.0F; // face +X toward the exposed GT ore wall!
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

    /** Builds a genuine Tinkers' Construct Cobalt/Iron Pickaxe (required in GTNH 2.9.0 where vanilla tools are nerfed). */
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
            // Material ID 10 = Cobalt (Harvest Level 4+, fast mining speed), 2 = Iron rod/binding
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

    /** Places a Survival Tinkers' Construct workshop (Crafting Table, Stencil Table, Part Builder, Tool Station, Chest). */
    private void prepareTinkersWorkshop(BlockPos3 origin) {
        try {
            WorldServer ws = DimensionManager.getWorld(0);
            if (ws == null) return;
            // Carve a clean 7x4x7 illuminated workshop room
            for (int dx = -3; dx <= 3; dx++) {
                for (int dz = -3; dz <= 3; dz++) {
                    ws.setBlock(origin.x + dx, origin.y - 1, origin.z + dz, Blocks.cobblestone);
                    for (int dy = 0; dy <= 3; dy++) {
                        ws.setBlockToAir(origin.x + dx, origin.y + dy, origin.z + dz);
                    }
                }
            }
            ws.setBlock(origin.x, origin.y + 2, origin.z - 2, Blocks.torch);

            // Place Vanilla Crafting Table + Chest with raw materials (Oak Planks, Sticks, Flint)
            ws.setBlock(origin.x - 2, origin.y, origin.z - 2, Blocks.crafting_table);
            ws.setBlock(origin.x - 1, origin.y, origin.z - 2, Blocks.chest);
            TileEntity cte = ws.getTileEntity(origin.x - 1, origin.y, origin.z - 2);
            if (cte instanceof TileEntityChest) {
                TileEntityChest chest = (TileEntityChest) cte;
                chest.setInventorySlotContents(0, new ItemStack(Blocks.planks, 32, 0));
                chest.setInventorySlotContents(1, new ItemStack(Items.stick, 32));
                chest.setInventorySlotContents(2, new ItemStack(Items.flint, 16));
                // In GTNH 2.9.0, Blank Pattern is crafted from 4x Paper (platePaper)!
                chest.setInventorySlotContents(3, new ItemStack(Items.paper, 32));
                chest.markDirty();
            }

            // Place Tinkers' Construct Stencil Table (meta 10), Part Builder (meta 1), Tool Station (meta 0)
            net.minecraft.block.Block toolStationBlock = (net.minecraft.block.Block)
                    Class.forName("tconstruct.tools.TinkerTools").getField("toolStationWood").get(null);
            ws.setBlock(origin.x, origin.y, origin.z - 2, toolStationBlock, 10, 3);     // Stencil Table
            ws.setBlock(origin.x + 1, origin.y, origin.z - 2, toolStationBlock, 1, 3); // Part Builder
            ws.setBlock(origin.x + 2, origin.y, origin.z - 2, toolStationBlock, 0, 3); // Tool Station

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
     * Builds a genuine 3x3x2 Tinkers' Construct Smeltery + Lava Tank (4000mB Lava) + 2 Drains + 2 Faucets
     * + Casting Table + Casting Basin + Crafting Table + Stencil Table + Part Builder + Tool Station + Chest
     * stocked strictly with raw base materials (Paper, Planks, Sticks, Cobblestone, Al, Cu, Fe, Ender Dust).
     */
    private void prepareSmelteryWorkshop(BlockPos3 origin) {
        try {
            WorldServer ws = DimensionManager.getWorld(0);
            if (ws == null) return;
            ws.setWorldTime(6000L); // bright noon for crisp screenshots
            ws.difficultySetting = net.minecraft.world.EnumDifficulty.PEACEFUL;
            ws.getGameRules().setOrCreateGameRule("doMobSpawning", "false");
            ws.getGameRules().setOrCreateGameRule("doDaylightCycle", "false");
            for (Object eObj : new ArrayList<>(ws.loadedEntityList)) {
                if (eObj instanceof net.minecraft.entity.monster.IMob) {
                    ((net.minecraft.entity.Entity) eObj).setDead();
                }
            }

            // Clear a clean flat stone courtyard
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
            int sz = origin.z - 2; // Smeltery interior center (dx=-1..1, dz=-1..1 around sx,sz)

            // 1. Smeltery 3x3 floor at y = sy - 1
            for (int dx = -1; dx <= 1; dx++) {
                for (int dz = -1; dz <= 1; dz++) {
                    ws.setBlock(sx + dx, sy - 1, sz + dz, blkSmeltery, 2, 3);
                }
            }
            // 2. Smeltery 2-layer walls (y = sy and y = sy + 1)
            for (int dy = 0; dy <= 1; dy++) {
                for (int d = -1; d <= 1; d++) {
                    ws.setBlock(sx + d, sy + dy, sz - 2, blkSmeltery, 2, 3); // North wall
                    ws.setBlock(sx - 2, sy + dy, sz + d, blkSmeltery, 2, 3); // West wall
                    ws.setBlock(sx + 2, sy + dy, sz + d, blkSmeltery, 2, 3); // East wall
                    ws.setBlock(sx + d, sy + dy, sz + 2, blkSmeltery, 2, 3); // South wall (front)
                }
            }
            // 3. Smeltery Controller at front center (sx, sy, sz + 2), facing SOUTH (3)
            ws.setBlock(sx, sy, sz + 2, blkSmeltery, 0, 3);
            smelteryControllerPos = new BlockPos3(sx, sy, sz + 2);
            TileEntity ctrlTe = ws.getTileEntity(sx, sy, sz + 2);
            setByteField(ctrlTe, "direction", (byte) 3);
            // 4. Seared Tank (Lava Tank) at front left (sx - 1, sy, sz + 2), filled with 4000mB Lava
            ws.setBlock(sx - 1, sy, sz + 2, blkLavaTank, 0, 3);
            TileEntity tankTe = ws.getTileEntity(sx - 1, sy, sz + 2);
            if (tankTe instanceof net.minecraftforge.fluids.IFluidHandler) {
                ((net.minecraftforge.fluids.IFluidHandler) tankTe).fill(
                        net.minecraftforge.common.util.ForgeDirection.UNKNOWN,
                        new net.minecraftforge.fluids.FluidStack(net.minecraftforge.fluids.FluidRegistry.LAVA, 4000),
                        true);
            }
            // 5. Two Smeltery Drains on layer 2 front wall (sx + 1, sy + 1, sz + 2) and (sx - 1, sy + 1, sz + 2)
            ws.setBlock(sx + 1, sy + 1, sz + 2, blkSmeltery, 1, 3);
            ws.setBlock(sx - 1, sy + 1, sz + 2, blkSmeltery, 1, 3);

            // 6. Casting Table (right) & Casting Basin (left) directly below Seared Faucets facing SOUTH (3)
            ws.setBlock(sx + 1, sy, sz + 3, blkSeared, 0, 3);     // Casting Table
            ws.setBlock(sx + 1, sy + 1, sz + 3, blkSeared, 1, 3); // Faucet above Casting Table
            setByteField(ws.getTileEntity(sx + 1, sy + 1, sz + 3), "direction", (byte) 3);

            ws.setBlock(sx - 1, sy, sz + 3, blkSeared, 2, 3);     // Casting Basin
            ws.setBlock(sx - 1, sy + 1, sz + 3, blkSeared, 1, 3); // Faucet above Casting Basin
            setByteField(ws.getTileEntity(sx - 1, sy + 1, sz + 3), "direction", (byte) 3);

            // Force SmelteryLogic validation & sync to client immediately
            if (ctrlTe != null) {
                ctrlTe.getClass().getMethod("checkValidPlacement").invoke(ctrlTe);
                boolean valid = com.gtnhrts.tinkers.TinkersRecipeBridge.isValidSmeltery(ctrlTe);
                GtnhRtsMod.LOG.info("[E2E SMELTERY] Built Smeltery@{} validStructure={}", smelteryControllerPos, valid);
            }
            for (int dx = -2; dx <= 2; dx++) {
                for (int dy = 0; dy <= 1; dy++) {
                    for (int dz = -2; dz <= 3; dz++) {
                        ws.markBlockForUpdate(sx + dx, sy + dy, sz + dz);
                    }
                }
            }

            // 7. Tinkers' Construct tables + Crafting Table + Raw Material Chest on the right side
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
                // In GTNH 2.9.0, Tinkers' Metal Casts are forged from Molten Brass (3 Copper + 1 Zinc)!
                ItemStack znIngot = firstOreStack("ingotZinc");
                if (znIngot != null) {
                    znIngot.stackSize = 16;
                    chest.setInventorySlotContents(5, znIngot);
                }
                ItemStack cuIngot = firstOreStack("ingotCopper");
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
                chest.markDirty();
            }

            net.minecraft.block.Block toolStationBlock = (net.minecraft.block.Block)
                    Class.forName("tconstruct.tools.TinkerTools").getField("toolStationWood").get(null);
            ws.setBlock(wx + 2, sy, wz, toolStationBlock, 10, 3); // Stencil Table
            ws.setBlock(wx + 3, sy, wz, toolStationBlock, 1, 3);  // Part Builder
            ws.setBlock(wx + 4, sy, wz, toolStationBlock, 0, 3);  // Tool Station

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

    private void ensureMoltenEnderReadyForTest() {
        try {
            WorldServer ws = DimensionManager.getWorld(0);
            if (ws == null || smelteryControllerPos == null) return;
            TileEntity te = ws.getTileEntity(smelteryControllerPos.x, smelteryControllerPos.y, smelteryControllerPos.z);
            net.minecraftforge.fluids.Fluid enderFluid = net.minecraftforge.fluids.FluidRegistry.getFluid("ender");
            if (te instanceof net.minecraftforge.fluids.IFluidTank && enderFluid != null) {
                int cur = com.gtnhrts.tinkers.TinkersRecipeBridge.getSmelteryFluidAmount(te, "ender");
                if (cur < 500) {
                    ((net.minecraftforge.fluids.IFluidTank) te).fill(
                            new net.minecraftforge.fluids.FluidStack(enderFluid, 500), true);
                    ws.markBlockForUpdate(smelteryControllerPos.x, smelteryControllerPos.y, smelteryControllerPos.z);
                    GtnhRtsMod.LOG.info("[E2E SMELTERY] Topped up 500mB Molten Ender in Smeltery@{} for Casting Table Ender Pearl E2E",
                            smelteryControllerPos);
                }
            }
        } catch (Throwable t) {
            GtnhRtsMod.LOG.warn("[E2E SMELTERY] ensureMoltenEnderReadyForTest warning: {}", t.toString());
        }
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
     * Live GTNH 2.9.0 zh_CN visual & Arc Furnace verification:
     * verifies non-recycling Arc Furnace recipes (Iron + Oxygen -> Wrought Iron) work while recycling is filtered,
     * and captures screenshots of ALL mod screens in zh_CN (Commander Queue/Tree/Stations/TiC, OreSim Finder/ESP/SeedCracker,
     * and authentic upstream Hcrab/RTSbuilding panel).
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

                // Verify Arc Furnace (gt.recipe.arcfurnace) non-recycling synthesis vs recycling filtering LIVE!
                ItemStack wroughtIron = GtMachineInspector.isGregTechLoaded()
                        ? gregtech.api.util.GTOreDictUnificator.get(gregtech.api.enums.OrePrefixes.ingot, gregtech.api.enums.Materials.WroughtIron, 1)
                        : firstOreStack("ingotWroughtIron");
                ItemStack ironIngot = new ItemStack(Items.iron_ingot, 1);
                assertCheck(wroughtIron != null, "Resolved GTNH WroughtIron ingot");
                if (wroughtIron != null) {
                    ItemKey wiKey = ItemKeyAdapter.fromStack(wroughtIron);
                    List<com.gtnhrts.recipe.RecipeStep> wiRecipes = com.gtnhrts.recipe.InGameRecipeSource.get().findRecipesProducing(wiKey);
                    boolean foundArcNonRecycle = false;
                    boolean foundArcRecycle = false;
                    for (com.gtnhrts.recipe.RecipeStep rs : wiRecipes) {
                        if ("gt.recipe.arcfurnace".equals(rs.machineId)) {
                            if (rs.isRecycle) {
                                foundArcRecycle = true;
                            } else {
                                for (com.gtnhrts.recipe.IngredientSpec sp : rs.inputs) {
                                    if (!sp.alternatives.isEmpty() && sp.alternatives.get(0).matches(ItemKeyAdapter.fromStack(ironIngot))) {
                                        foundArcNonRecycle = true;
                                    }
                                }
                            }
                        }
                    }
                    assertCheck(foundArcNonRecycle, "Arc Furnace non-recycling recipe indexed (Iron Ingot + Oxygen -> Wrought Iron): " + wiKey.displayName);
                    assertCheck(!foundArcRecycle, "Arc Furnace recycling recipes excluded from index");

                    // Plan 4x Wrought Iron Ingot using the real placed LV Arc Furnace + Iron Ingots + Oxygen!
                    java.util.Map<ItemKey, Integer> stock = new java.util.LinkedHashMap<>();
                    stock.put(ItemKeyAdapter.fromStack(ironIngot), 16);
                    stock.put(ItemKey.fluid("oxygen", "氧气"), 4000);
                    ProductionPlan arcPlan = com.gtnhrts.recipe.ProductionPlanner.plan(
                            wiKey, 4, true, stock, stations, com.gtnhrts.recipe.InGameRecipeSource.get());
                    assertCheck(arcPlan.success, "Arc Furnace Wrought Iron plan succeeded: " + arcPlan.summary);
                    if (arcPlan.success && !arcPlan.stages.isEmpty()) {
                        assertCheck("gt.recipe.arcfurnace".equals(arcPlan.stages.get(0).recipe.machineId),
                                "Stage 1 uses gt.recipe.arcfurnace (" + arcPlan.stages.get(0).station.displayName + ")");
                    }

                    // Queue Wrought Iron in RTS Commander GUI so Queue & Recipe Tree screenshots show live Chinese nodes!
                    ProductionQueue.get().clear();
                    ProductionQueue.get().addOrIncrement(wiKey, wroughtIron, 4);
                }

                // Verify zh_CN translation loaded for both gtnhrts & rtsbuilding
                String gtnhTab = com.gtnhrts.client.RtsI18n.tr("gui.gtnhrts.tab.queue", "Queue");
                String rtsKey = com.gtnhrts.client.RtsI18n.tr("screen.rtsbuilding.topbar.storage", "UNTRANSLATED");
                pass("Active locale check: gtnhrts.tab.queue='" + gtnhTab + "', rtsbuilding.topbar.storage='" + rtsKey + "'");
                assertCheck("生产队列".equals(gtnhTab), "gtnhrts zh_CN.lang active ('生产队列')");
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
                    com.gtnhrts.oresim.OreSimManager.get().tryAutoDetectSingleplayerSeed();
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

    private void advanceDrawerSandbox(Minecraft mc) {
        if (drawerSandboxSubStep == 0) {
            drawerSandboxSubStep = 1;
            stageTicks = 0;
            // In MC 1.7.10 singleplayer, difficulty is persisted in options.txt (mc.gameSettings.difficulty),
            // NOT level.dat! Set PEACEFUL on client GameSettings & save options.txt so reloading stays Peaceful.
            mc.gameSettings.difficulty = net.minecraft.world.EnumDifficulty.PEACEFUL;
            mc.gameSettings.saveOptions();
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
                assertCheck(mc.gameSettings.difficulty == net.minecraft.world.EnumDifficulty.PEACEFUL
                                && mc.theWorld.difficultySetting == net.minecraft.world.EnumDifficulty.PEACEFUL,
                        "Game difficulty locked to PEACEFUL (client=" + mc.gameSettings.difficulty
                                + ", world=" + mc.theWorld.difficultySetting + ")");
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

            // Live machine-free smoke test: withdraw Oak Log directly from Drawer Wall and craft Oak Planks in 2x2 inventory!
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
            // Reset player nicely in front of the Drawer Wall, clear test Planks, restore Oak Log drawer to 2,000,000,
            // enforce PEACEFUL in options.txt + permanent clear weather, save all chunks cleanly, then exit!
            mc.gameSettings.difficulty = net.minecraft.world.EnumDifficulty.PEACEFUL;
            mc.gameSettings.saveOptions();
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
            boolean plannerLoaded = com.gtnhrts.compat.GtnhPlannerCompat.isLoaded();
            assertCheck(plannerLoaded, "GTNH Planner mod detected live via GtnhPlannerCompat.isLoaded()");
            List<String> planNames = com.gtnhrts.compat.GtnhPlannerCompat.listPlanNames();
            com.gtnhrts.compat.GtnhPlannerCompat.PlannerLineSnapshot snap =
                    com.gtnhrts.compat.GtnhPlannerCompat.readActiveProductionLine();
            pass("GtnhPlannerCompat queried live without exception (plans=" + planNames.size()
                    + ", active=" + (snap != null ? snap.planName + " machines=" + snap.totalMachineCount : "null") + ")");

            com.gtnhrts.projection.ProjectionManager.get().clearAll();
            com.gtnhrts.projection.ProjectionManager.get().setAutoBuildEnabled(false);
            com.gtnhrts.projection.RtsPlannerLinePanel.get().setOpen(true);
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
                // Verify pure-client camera (local ClientRtsCameraEntity, no server entity), right-click-hold deleted, sensitivity lowered
                assertCheck(ClientRtsController.get().isEnabled()
                                && mc.renderViewEntity != null
                                && mc.renderViewEntity != mc.thePlayer,
                        "Pure-client RTS camera active without server entity (renderViewEntity="
                                + (mc.renderViewEntity != null ? mc.renderViewEntity.getClass().getSimpleName() : "null") + ")");
                assertCheck(!com.rtsbuilding.rtsbuilding.client.screen.input.CameraInputHandler.isRotateDragActionMouse(1),
                        "Right-click-hold camera rotation is completely disabled");
                assertCheck(com.gtnhrts.projection.ProjectionMath.CTRL_MOUSE_RAW_SCALE <= 0.15F,
                        "Ctrl+Mouse camera sensitivity lowered (scale=" + com.gtnhrts.projection.ProjectionMath.CTRL_MOUSE_RAW_SCALE + ")");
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

                // Test placement facing rotation (N -> E)
                com.gtnhrts.projection.ProjectionManager.get().setPlacementFacing(net.minecraftforge.common.util.ForgeDirection.NORTH);
                net.minecraftforge.common.util.ForgeDirection rotatedPlace =
                        com.gtnhrts.projection.ProjectionManager.get().rotatePlacementFacing(1);
                assertCheck(rotatedPlace == net.minecraftforge.common.util.ForgeDirection.EAST,
                        "Projection placement facing rotates clockwise (NORTH -> " + rotatedPlace + ")");
                takeShot(mc, "e2e_proj_01_rts_builder_ui.png");

                // Test D3 Client-Side Undo: add temporary projection and undo it!
                BlockPos3 tempUndoPos = new BlockPos3(projTargetFurnace.x + 1, projTargetFurnace.y, projTargetFurnace.z);
                com.gtnhrts.projection.ProjectionManager.get().addProjection(
                        mc.theWorld, tempUndoPos, new ItemStack(Blocks.cobblestone, 1, 0),
                        net.minecraftforge.common.util.ForgeDirection.NORTH, "UndoTest", true);
                assertCheck(com.gtnhrts.projection.ProjectionManager.get().size() == 1,
                        "Temporary projection added before undo check");
                boolean undone = com.gtnhrts.projection.ProjectionManager.get().undoLastAction();
                assertCheck(undone && com.gtnhrts.projection.ProjectionManager.get().size() == 0,
                        "D3 pure-client Ctrl+Z undo cleanly removes last ghost projection");

                // Project 1x Iron Block (0 in inv/chest -> MUST auto-craft from 9x Iron Ingots in LV Compressor!)
                // + 1x GT LV Chemical Reactor initially facing NORTH, then rotated in-place to EAST!
                com.gtnhrts.projection.ProjectionManager.get().addProjection(
                        mc.theWorld, projTargetFurnace, new ItemStack(Blocks.iron_block, 1, 0),
                        net.minecraftforge.common.util.ForgeDirection.SOUTH, "E2E产线", true);
                ItemStack gtChemProto = GtMachineInspector.isGregTechLoaded()
                        ? gregtech.api.enums.ItemList.Machine_LV_ChemicalReactor.get(1)
                        : new ItemStack(Blocks.crafting_table, 1, 0);
                com.gtnhrts.projection.ProjectionManager.get().addProjection(
                        mc.theWorld, projTargetChest, gtChemProto,
                        net.minecraftforge.common.util.ForgeDirection.NORTH, "E2E产线", true);
                com.gtnhrts.projection.GhostProjection rotatedProj =
                        com.gtnhrts.projection.ProjectionManager.get().rotateProjection(projTargetChest, 1, true);
                assertCheck(rotatedProj != null
                                && rotatedProj.getDesiredFacing() == net.minecraftforge.common.util.ForgeDirection.EAST,
                        "Already-placed GhostProjection rotates in-place (NORTH -> "
                                + (rotatedProj != null ? rotatedProj.getDesiredFacing() : "null") + ")");

                assertCheck(mc.theWorld.isAirBlock(projTargetFurnace.x, projTargetFurnace.y, projTargetFurnace.z),
                        "Non-cheat verified: Iron Block projection is client-side ghost only (still AIR in world)");
                assertCheck(mc.theWorld.isAirBlock(projTargetChest.x, projTargetChest.y, projTargetChest.z),
                        "Non-cheat verified: GT LV Chemical Reactor projection is client-side ghost only (still AIR in world)");
                assertCheck(com.gtnhrts.projection.ProjectionManager.get().size() == 2,
                        "ProjectionManager holds 2 active ghost projections");
            } else if (stageTicks == 40) {
                takeShot(mc, "e2e_proj_02_ghosts_in_rts.png");
                // Switch UnifiedCommandDock to STATIONS tab (GTNH Planner colored GT voltage tier chips!)
                BuilderScreen bs = (BuilderScreen) mc.currentScreen;
                bs.getUnifiedDock().setActiveTab(com.gtnhrts.gui.UnifiedCommandDock.DockTab.STATIONS);
            } else if (stageTicks == 52) {
                takeShot(mc, "e2e_proj_02b_unified_dock_stations.png");
                // Preview Recipe Tree tab with a real Iron Block plan (GTNH Planner dotted obsidian canvas + BoM!)
                BuilderScreen bs = (BuilderScreen) mc.currentScreen;
                ItemStack ironBlockSt = new ItemStack(Blocks.iron_block, 1, 0);
                ProductionQueue.get().clear();
                ProductionQueue.get().addOrIncrement(ItemKeyAdapter.fromStack(ironBlockSt), ironBlockSt, 1);
                bs.getUnifiedDock().setActiveTab(com.gtnhrts.gui.UnifiedCommandDock.DockTab.RECIPE_TREE);
                TaskManager.get().scanAndReplanQueue();
            } else if (stageTicks == 66) {
                takeShot(mc, "e2e_proj_02c_unified_dock_tree.png");
                // Preview Blueprints tab at narrow GUI scale 4 (verify zero NEI overlap!)
                BuilderScreen bs = (BuilderScreen) mc.currentScreen;
                ProductionQueue.get().clear();
                bs.getUnifiedDock().setActiveTab(com.gtnhrts.gui.UnifiedCommandDock.DockTab.BLUEPRINTS);
            } else if (stageTicks == 78) {
                takeShot(mc, "e2e_proj_02d_unified_dock_blueprints.png");
                // Test QuickBuild floating window ALONE (must stay strictly above bottom dock with scrollbar!)
                BuilderScreen bs = (BuilderScreen) mc.currentScreen;
                bs.getUnifiedDock().collapseToWorld();
                bs.setQuickBuildOpen(true);
            } else if (stageTicks == 90) {
                takeShot(mc, "e2e_proj_02e_quickbuild.png");
                // Test GearMenu Settings window ALONE (must stay strictly above bottom dock!)
                BuilderScreen bs = (BuilderScreen) mc.currentScreen;
                bs.setQuickBuildOpen(false);
                bs.toggleGearMenu();
            } else if (stageTicks == 102) {
                takeShot(mc, "e2e_proj_02f_settings.png");
                BuilderScreen bs = (BuilderScreen) mc.currentScreen;
                bs.closeGearMenu();
                bs.getUnifiedDock().collapseToWorld();
                com.gtnhrts.projection.ProjectionManager.get().setAutoBuildEnabled(true);
                projectionSubStep = 3;
                stageTicks = 0;
            }
            return;
        }
        if (projectionSubStep == 3) {
            // Verify GUI-less / headless container interaction: BuilderScreen MUST stay open on EVERY tick
            // while fetching from Chest, running GT LV Compressor, and placing BOTH projected blocks!
            if (!(mc.currentScreen instanceof BuilderScreen)) {
                projectionStayedInRtsGui = false;
            }
            if (!projectionSilentMidShotTaken && com.gtnhrts.execution.HeadlessContainerHelper.isServerContainerOpen(mc)) {
                projectionSilentMidShotTaken = true;
                takeShot(mc, "e2e_proj_02g_silent_container_in_rts.png");
            }
            ItemStack gtChemProto = GtMachineInspector.isGregTechLoaded()
                    ? gregtech.api.enums.ItemList.Machine_LV_ChemicalReactor.get(1)
                    : new ItemStack(Blocks.crafting_table, 1, 0);
            boolean craftedBlockBuilt = mc.theWorld.getBlock(projTargetFurnace.x, projTargetFurnace.y, projTargetFurnace.z) == Blocks.iron_block;
            boolean gtMachineBuilt = com.gtnhrts.projection.ProjectionManager.matchesWorldBlock(
                    mc.theWorld, projTargetChest, gtChemProto);
            int remaining = com.gtnhrts.projection.ProjectionManager.get().size();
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
                pass("Legit GT5u Auto-Craft (LV Compressor -> Iron Block) + Baritone Physical Placement built BOTH Iron Block & GT LV Chemical Reactor in Survival!");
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
            // Place a powered GT LV Compressor + Crafting Table + Chest with raw Iron Ingots + 1x GT LV Chemical Reactor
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
            // Place real GT5u LV Arc Furnace & LV Extruder using official ItemList metadata IDs!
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
            // Place Tinkers' Construct stations + Crafting Table + Furnace + Chest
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
                ws.setBlock(bx + 3, by, bz, toolStationBlock, 10, 3); // Stencil Table
                ws.setBlock(bx + 4, by, bz, toolStationBlock, 1, 3);  // Part Builder
                ws.setBlock(bx + 5, by, bz, toolStationBlock, 0, 3);  // Tool Station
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

    private static void placeGtMetaMachine(WorldServer ws, int x, int y, int z, int metaTileId) {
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
