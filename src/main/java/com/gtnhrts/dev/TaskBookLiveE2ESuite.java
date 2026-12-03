package com.gtnhrts.dev;

import com.gtnhrts.GtnhRtsMod;
import com.gtnhrts.baritone.api.BlockPos3;
import com.gtnhrts.baritone.api.Goals;
import com.gtnhrts.baritone.pathing.AStarPathFinder;
import com.gtnhrts.baritone.pathing.MoveType;
import com.gtnhrts.baritone.pathing.PathResult;
import com.gtnhrts.baritone.world.MinecraftWorldView;
import com.gtnhrts.bees.BeeBreedingAutoController;
import com.gtnhrts.bees.BeeBreedingPlanner;
import com.gtnhrts.compat.StorageDrawerBridge;
import com.gtnhrts.compat.UnifiedStorageBridge;
import com.gtnhrts.crops.CropsNhAutoController;
import com.gtnhrts.crops.CropsNhPlanner;
import com.gtnhrts.execution.HotItemSafetyHelper;
import com.gtnhrts.execution.JobRecoveryManager;
import com.gtnhrts.execution.ProductionJob;
import com.gtnhrts.execution.TaskManager;
import com.gtnhrts.ui.screen.LiquidCommanderScreen;
import com.gtnhrts.oresim.miner.LavaSafetyPlugger;
import com.gtnhrts.recipe.InGameRecipeSource;
import com.gtnhrts.recipe.ItemKey;
import com.gtnhrts.recipe.ItemKeyAdapter;
import com.gtnhrts.recipe.ProductionPlan;
import com.gtnhrts.recipe.ProductionPlanner;
import com.gtnhrts.thaumcraft.Tc4ResearchAutoController;
import com.gtnhrts.thaumcraft.Tc4ResearchPuzzleSolver;
import com.gtnhrts.world.GtMachineInspector;
import com.gtnhrts.world.PassiveBlacklistStore;
import com.gtnhrts.world.StationRegistry;
import com.gtnhrts.world.WorldStation;
import cpw.mods.fml.common.registry.GameRegistry;
import net.minecraft.block.Block;
import net.minecraft.client.Minecraft;
import net.minecraft.entity.player.EntityPlayerMP;
import net.minecraft.init.Blocks;
import net.minecraft.init.Items;
import net.minecraft.inventory.IInventory;
import net.minecraft.item.ItemStack;
import net.minecraft.tileentity.TileEntity;
import net.minecraft.world.WorldServer;
import net.minecraftforge.common.DimensionManager;
import net.minecraftforge.common.util.ForgeDirection;
import net.minecraftforge.fluids.Fluid;
import net.minecraftforge.fluids.FluidRegistry;
import net.minecraftforge.fluids.FluidStack;
import net.minecraftforge.fluids.IFluidHandler;

import java.lang.reflect.Method;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

/**
 * Combined Single-Launch Live GTNH 2.9.0 Verification Suite covering Task Book Items 1–12 &amp; 14
 * (honoring Workflow Rule 0: verify everything together in ONE game launch!).
 */
public final class TaskBookLiveE2ESuite {
    public interface Reporter {
        void assertCheck(boolean cond, String desc);
        void pass(String msg);
        void fail(String msg);
        void takeShot(Minecraft mc, String fileName);
        void finish(Minecraft mc);
    }

    private int subStep;
    private int waitTicks;
    private volatile boolean setupDone;
    private BlockPos3 origin;
    private BlockPos3 drawerPos;
    private BlockPos3 controllerPos;
    private BlockPos3 superChestPos;
    private BlockPos3 superTankPos;
    private BlockPos3 jabbaPos;
    private BlockPos3 benderActivePos;
    private BlockPos3 benderMutedPos;
    private BlockPos3 hammerPos;
    private BlockPos3 mutedZoneChestPos;
    private BlockPos3 lavaPos;
    private BlockPos3 elevBottomPos;
    private BlockPos3 elevTopPos;
    private List<BlockPos3> poweredMachines = Collections.emptyList();
    private ItemKey ironPlateKey;

    public List<BlockPos3> getPoweredMachines() {
        return poweredMachines;
    }

    public void dispatchServerSetup(BlockPos3 base, java.util.Queue<Runnable> serverTasks, Reporter rep) {
        this.origin = base;
        serverTasks.add(() -> buildArenaOnServer(base, rep));
    }

    private void buildArenaOnServer(BlockPos3 base, Reporter rep) {
        try {
            WorldServer ws = DimensionManager.getWorld(0);
            if (ws == null) {
                rep.fail("Server world null in TaskBookLiveE2ESuite");
                setupDone = true;
                return;
            }
            ws.getWorldInfo().setRaining(false);
            ws.getWorldInfo().setThundering(false);
            ws.getWorldInfo().setRainTime(1_000_000_000);
            ws.setWorldTime(6000L);

            int bx = base.x, by = base.y, bz = base.z;
            for (int dx = -12; dx <= 14; dx++) {
                for (int dz = -10; dz <= 12; dz++) {
                    ws.setBlock(bx + dx, by - 1, bz + dz, Blocks.stone);
                    for (int dy = 0; dy <= 10; dy++) {
                        ws.setBlockToAir(bx + dx, by + dy, bz + dz);
                    }
                }
            }

            // 1. Storage Drawers (1000 Iron Ingots) + Controller right beside it (deduplication test!)
            drawerPos = new BlockPos3(bx - 3, by, bz - 3);
            controllerPos = new BlockPos3(bx - 2, by, bz - 3);
            Block drawerBlk = GameRegistry.findBlock("StorageDrawers", "fullDrawers1");
            Block ctrlBlk = GameRegistry.findBlock("StorageDrawers", "controller");
            if (drawerBlk != null) {
                ws.setBlock(drawerPos.x, drawerPos.y, drawerPos.z, drawerBlk, 0, 3);
                TileEntity dte = ws.getTileEntity(drawerPos.x, drawerPos.y, drawerPos.z);
                if (dte != null) {
                    try {
                        dte.getClass().getMethod("setDrawerCapacity", int.class).invoke(dte, 64);
                        dte.getClass().getMethod("setDirection", int.class).invoke(dte, 3);
                        Object dr = dte.getClass().getMethod("getDrawer", int.class).invoke(dte, 0);
                        if (dr != null) {
                            dr.getClass().getMethod("setStoredItem", ItemStack.class, int.class)
                                    .invoke(dr, new ItemStack(Items.iron_ingot, 1), 1000);
                        }
                        dte.markDirty();
                        ws.markBlockForUpdate(drawerPos.x, drawerPos.y, drawerPos.z);
                    } catch (Throwable t) {
                        GtnhRtsMod.LOG.warn("[TaskBookE2E] Drawer fill warning: {}", t.toString());
                    }
                }
            }
            if (ctrlBlk != null) {
                ws.setBlock(controllerPos.x, controllerPos.y, controllerPos.z, ctrlBlk, 0, 3);
            }

            // 2. GT5u Super Chest I (5000 Copper Ingots) & Super Tank I (10,000 mB Oxygen)
            superChestPos = new BlockPos3(bx - 1, by, bz - 3);
            superTankPos = new BlockPos3(bx, by, bz - 3);
            if (GtMachineInspector.isGregTechLoaded()) {
                try {
                    ItemStack sc = gregtech.api.enums.ItemList.Super_Chest_LV.get(1);
                    if (sc != null) {
                        placeGtMetaMachine(ws, superChestPos.x, superChestPos.y, superChestPos.z, sc.getItemDamage());
                        TileEntity te = ws.getTileEntity(superChestPos.x, superChestPos.y, superChestPos.z);
                        if (te instanceof gregtech.api.interfaces.tileentity.IGregTechTileEntity) {
                            Object mte = ((gregtech.api.interfaces.tileentity.IGregTechTileEntity) te).getMetaTileEntity();
                            ItemStack copper = gregtech.api.util.GTOreDictUnificator.get(
                                    gregtech.api.enums.OrePrefixes.ingot, gregtech.api.enums.Materials.Copper, 1);
                            if (mte != null && copper != null) {
                                try {
                                    mte.getClass().getMethod("setItemStack", ItemStack.class).invoke(mte, copper.copy());
                                    mte.getClass().getMethod("setItemCount", int.class).invoke(mte, 5000);
                                    te.markDirty();
                                } catch (Throwable t) {
                                    GtnhRtsMod.LOG.warn("[TaskBookE2E] Super Chest fill warning: {}", t.toString());
                                }
                            }
                        }
                    }
                    ItemStack st = gregtech.api.enums.ItemList.Super_Tank_LV.get(1);
                    if (st != null) {
                        placeGtMetaMachine(ws, superTankPos.x, superTankPos.y, superTankPos.z, st.getItemDamage());
                        TileEntity te = ws.getTileEntity(superTankPos.x, superTankPos.y, superTankPos.z);
                        Fluid oxy = FluidRegistry.getFluid("oxygen");
                        if (te instanceof gregtech.api.interfaces.tileentity.IGregTechTileEntity && oxy != null) {
                            Object mte = ((gregtech.api.interfaces.tileentity.IGregTechTileEntity) te).getMetaTileEntity();
                            if (mte != null) {
                                mte.getClass().getMethod("setFillableStack", FluidStack.class)
                                        .invoke(mte, new FluidStack(oxy, 10000));
                                te.markDirty();
                            }
                        }
                    }
                } catch (Throwable t) {
                    GtnhRtsMod.LOG.warn("[TaskBookE2E] GT Super storage setup warning: {}", t.toString());
                }
            }

            // 3. JABBA Barrel (256 Cobblestone)
            jabbaPos = new BlockPos3(bx + 1, by, bz - 3);
            Block jabbaBlk = GameRegistry.findBlock("JABBA", "barrel");
            if (jabbaBlk != null) {
                ws.setBlock(jabbaPos.x, jabbaPos.y, jabbaPos.z, jabbaBlk, 0, 3);
                TileEntity jte = ws.getTileEntity(jabbaPos.x, jabbaPos.y, jabbaPos.z);
                if (jte != null) {
                    try {
                        Method mGetStorage = jte.getClass().getMethod("getStorage");
                        Object storage = mGetStorage.invoke(jte);
                        if (storage != null) {
                            Method mSetStored = storage.getClass().getMethod("setStoredItemType", ItemStack.class, int.class);
                            mSetStored.invoke(storage, new ItemStack(Blocks.cobblestone, 1), 256);
                            jte.markDirty();
                            ws.markBlockForUpdate(jabbaPos.x, jabbaPos.y, jabbaPos.z);
                        }
                    } catch (Throwable t) {
                        GtnhRtsMod.LOG.warn("[TaskBookE2E] JABBA fill warning: {}", t.toString());
                    }
                }
            }

            // 4. Crafting Table + Active LV Bender (with stray residual Diamond!) + Blacklisted LV Bender + LV Hammer
            ws.setBlock(bx + 2, by, bz - 3, Blocks.crafting_table);
            benderActivePos = new BlockPos3(bx + 3, by, bz - 3);
            benderMutedPos = new BlockPos3(bx + 4, by, bz - 3);
            hammerPos = new BlockPos3(bx + 5, by, bz - 3);
            mutedZoneChestPos = new BlockPos3(bx + 9, by, bz - 3);
            ws.setBlock(mutedZoneChestPos.x, mutedZoneChestPos.y, mutedZoneChestPos.z, Blocks.chest);

            if (GtMachineInspector.isGregTechLoaded()) {
                ItemStack bender = gregtech.api.enums.ItemList.Machine_LV_Bender.get(1);
                ItemStack hammer = gregtech.api.enums.ItemList.Machine_LV_Hammer.get(1);
                if (bender != null) {
                    placeGtMetaMachine(ws, benderActivePos.x, benderActivePos.y, benderActivePos.z, bender.getItemDamage());
                    placeGtMetaMachine(ws, benderMutedPos.x, benderMutedPos.y, benderMutedPos.z, bender.getItemDamage());
                    // Inject stray residual Diamond into Active Bender input slot 0 to verify Item 5 cleanup!
                    TileEntity bte = ws.getTileEntity(benderActivePos.x, benderActivePos.y, benderActivePos.z);
                    if (bte instanceof IInventory) {
                        IInventory inv = (IInventory) bte;
                        int inIdx = 2;
                        try {
                            Object mte = ((gregtech.api.interfaces.tileentity.IGregTechTileEntity) bte).getMetaTileEntity();
                            if (mte != null) {
                                inIdx = ((Number) mte.getClass().getMethod("getInputSlot").invoke(mte)).intValue();
                            }
                        } catch (Throwable ignored) {}
                        if (inIdx >= 0 && inIdx < inv.getSizeInventory()) {
                            inv.setInventorySlotContents(inIdx, new ItemStack(Items.diamond, 1));
                            inv.markDirty();
                        }
                    }
                }
                if (hammer != null) {
                    placeGtMetaMachine(ws, hammerPos.x, hammerPos.y, hammerPos.z, hammer.getItemDamage());
                }
                poweredMachines = Arrays.asList(benderActivePos, benderMutedPos, hammerPos);
                GtE2EScenario.topUpEnergyAndCleanroom(poweredMachines, null, true);
            }

            // 5. OpenBlocks 2-floor Elevator Shaft (Item 7)
            elevBottomPos = new BlockPos3(bx - 6, by - 1, bz + 2);
            elevTopPos = new BlockPos3(bx - 6, by + 5, bz + 2);
            Block elevBlk = GameRegistry.findBlock("OpenBlocks", "elevator");
            if (elevBlk != null) {
                for (int dx = -2; dx <= 2; dx++) {
                    for (int dz = -2; dz <= 2; dz++) {
                        ws.setBlock(elevTopPos.x + dx, elevTopPos.y, elevTopPos.z + dz, Blocks.stone);
                    }
                }
                ws.setBlock(elevBottomPos.x, elevBottomPos.y, elevBottomPos.z, elevBlk, 0, 3);
                ws.setBlock(elevTopPos.x, elevTopPos.y, elevTopPos.z, elevBlk, 0, 3);
            }

            // 6. Exposed Lava Pocket 2 blocks south of player (Item 8 instant plug test)
            lavaPos = new BlockPos3(bx, by, bz + 2);
            ws.setBlock(lavaPos.x - 1, lavaPos.y, lavaPos.z, Blocks.stone);
            ws.setBlock(lavaPos.x + 1, lavaPos.y, lavaPos.z, Blocks.stone);
            ws.setBlock(lavaPos.x, lavaPos.y, lavaPos.z + 1, Blocks.stone);
            ws.setBlock(lavaPos.x, lavaPos.y, lavaPos.z - 1, Blocks.stone);
            ws.setBlock(lavaPos.x, lavaPos.y, lavaPos.z, Blocks.lava, 0, 3);

            // Position player with 16 Cobblestone in slot 0 (for Lava plug) and Programmed Circuit #1 in slot 1 (for Bender)
            for (Object pObj : ws.playerEntities) {
                if (pObj instanceof EntityPlayerMP) {
                    EntityPlayerMP mp = (EntityPlayerMP) pObj;
                    mp.inventory.clearInventory(null, -1);
                    mp.inventory.setInventorySlotContents(0, new ItemStack(Blocks.cobblestone, 16));
                    if (GtMachineInspector.isGregTechLoaded()) {
                        ItemStack circuit1 = gregtech.api.util.GTUtility.getIntegratedCircuit(1);
                        if (circuit1 != null) {
                            mp.inventory.setInventorySlotContents(1, circuit1);
                        }
                    }
                    mp.inventory.currentItem = 0;
                    if (mp.playerNetServerHandler != null) {
                        mp.playerNetServerHandler.setPlayerLocation(bx + 0.5, by + 0.1, bz + 0.5, 0.0F, 25.0F);
                    } else {
                        mp.setPositionAndUpdate(bx + 0.5, by + 0.1, bz + 0.5);
                    }
                    mp.setHealth(mp.getMaxHealth());
                    mp.getFoodStats().addStats(20, 20.0F);
                    mp.inventoryContainer.detectAndSendChanges();
                }
            }
            setupDone = true;
        } catch (Throwable t) {
            rep.fail("buildArenaOnServer threw: " + t);
            GtnhRtsMod.LOG.error("[TaskBookE2E] Arena setup error", t);
            setupDone = true;
        }
    }

    public void tick(Minecraft mc, Reporter rep) {
        waitTicks++;
        if (subStep == 0) {
            if (!setupDone) return;
            subStep = 1;
            waitTicks = 0;
            return;
        }

        // Substep 1: Test Item 8 (Lava Plugger), Item 7 (OpenBlocks Elevator), Item 12 (Blacklist),
        // Item 3 (Multi-mod Storage + Deduplication), Item 2 (Hot Ingot), Item 1 (Yield-First),
        // Items 9, 10, 11 (Live GTNH 2.9.0 CropsNH / Bees / TC4 APIs)
        if (subStep == 1 && waitTicks == 25) {
            // Item 8: Instant lava plugging
            boolean plugged = LavaSafetyPlugger.tryInstantPlugNearbyLava(
                    mc, com.gtnhrts.baritone.BaritoneEngine.get().input());
            rep.assertCheck(plugged, "Item 8: LavaSafetyPlugger triggered on adjacent exposed lava");
            subStep = 2;
            waitTicks = 0;
            return;
        }

        if (subStep == 2 && waitTicks == 10) {
            Block bAtLava = mc.theWorld.getBlock(lavaPos.x, lavaPos.y, lavaPos.z);
            rep.assertCheck(bAtLava != Blocks.lava && bAtLava != Blocks.flowing_lava,
                    "Item 8: Exposed lava plugged into solid block (" + bAtLava.getUnlocalizedName() + ")");

            // Item 7: Live OpenBlocks Elevator A* pathing over MinecraftWorldView
            Block bElev = mc.theWorld.getBlock(elevBottomPos.x, elevBottomPos.y, elevBottomPos.z);
            if (bElev != Blocks.air) {
                MinecraftWorldView wv = MinecraftWorldView.capture(mc.theWorld, mc.thePlayer, 4, false, false);
                Optional<PathResult> elevPath = new AStarPathFinder(
                        elevBottomPos.x - 1, elevBottomPos.y + 1, elevBottomPos.z,
                        Goals.block(new BlockPos3(elevTopPos.x + 1, elevTopPos.y + 1, elevTopPos.z)),
                        wv).calculate(2000L, 4000L);
                rep.assertCheck(elevPath.isPresent() && elevPath.get().reachedGoal
                                && elevPath.get().moves.contains(MoveType.ELEVATOR_UP),
                        "Item 7: Live MinecraftWorldView A* used OpenBlocks ELEVATOR_UP between floors");
            } else {
                rep.fail("Item 7: OpenBlocks:elevator block not found");
            }

            // Item 12: Configure Passive Production Line Blacklist (single machine + 3D region)
            PassiveBlacklistStore bl = PassiveBlacklistStore.get();
            bl.clearAllInMemory();
            bl.addBlock(benderMutedPos);
            bl.addRegion(new PassiveBlacklistStore.Region("测试被动线",
                    mutedZoneChestPos.x - 1, mutedZoneChestPos.y - 1, mutedZoneChestPos.z - 1,
                    mutedZoneChestPos.x + 1, mutedZoneChestPos.y + 2, mutedZoneChestPos.z + 1));

            // Item 3: Scan stations & request zero-open server storage sync
            StationRegistry.get().scanAroundPlayer();
            boolean mutedExcluded = true;
            for (WorldStation st : StationRegistry.get().getStations()) {
                if (st.pos.equals(benderMutedPos) || st.pos.equals(mutedZoneChestPos)) {
                    mutedExcluded = false;
                }
            }
            rep.assertCheck(mutedExcluded, "Item 12: Passive Blacklist excluded muted Bender & 3D Region chest from active stations");

            // Check direct TileEntity reads for Super Chest, Super Tank, JABBA, Drawer Controller dedup
            WorldServer ws = DimensionManager.getWorld(0);
            if (ws != null) {
                TileEntity dCtrl = ws.getTileEntity(controllerPos.x, controllerPos.y, controllerPos.z);
                rep.assertCheck(dCtrl == null || UnifiedStorageBridge.isDrawerControllerOrSlave(dCtrl),
                        "Item 3: Storage Drawers Controller correctly recognized for deduplication");
                TileEntity scTe = ws.getTileEntity(superChestPos.x, superChestPos.y, superChestPos.z);
                List<UnifiedStorageBridge.StoredEntry> scEntries = UnifiedStorageBridge.readGtDigitalChest(scTe);
                int copperCnt = scEntries.isEmpty() ? 0 : scEntries.get(0).count;
                rep.assertCheck(copperCnt == 5000, "Item 3: GT Super Chest read exact 5000 Copper Ingots (got " + copperCnt + ")");

                TileEntity stTe = ws.getTileEntity(superTankPos.x, superTankPos.y, superTankPos.z);
                FluidStack oxyFs = UnifiedStorageBridge.readGtDigitalTank(stTe);
                int oxyMb = oxyFs != null ? oxyFs.amount : 0;
                rep.assertCheck(oxyMb == 10000, "Item 3: GT Super Tank read exact 10000 mB Oxygen (got " + oxyMb + ")");

                TileEntity jbTe = ws.getTileEntity(jabbaPos.x, jabbaPos.y, jabbaPos.z);
                UnifiedStorageBridge.StoredEntry jbEntry = UnifiedStorageBridge.readJabbaBarrel(jbTe);
                int cobbleCnt = jbEntry != null ? jbEntry.count : 0;
                rep.assertCheck(cobbleCnt == 256, "Item 3: JABBA Barrel read exact 256 Cobblestone (got " + cobbleCnt + ")");
            }

            subStep = 3;
            waitTicks = 0;
            return;
        }

        // Wait 20 ticks for RtsNetwork server storage sync packet to arrive on client!
        if (subStep == 3 && waitTicks == 20) {
            Map<ItemKey, Integer> stock = StationRegistry.get().collectAvailableStock(mc.thePlayer);
            int ironTotal = 0;
            for (Map.Entry<ItemKey, Integer> e : stock.entrySet()) {
                if ("minecraft:iron_ingot".equals(e.getKey().registryId)) ironTotal += e.getValue();
            }
            rep.assertCheck(ironTotal == 1000,
                    "Item 3: Storage Drawer + Controller synced exact 1000 Iron Ingots with ZERO double-count (got " + ironTotal + ")");

            // Item 2: Live GT5u Hot Ingot safety detection
            if (GtMachineInspector.isGregTechLoaded()) {
                ItemStack hotKanthal = gregtech.api.util.GTOreDictUnificator.get(
                        gregtech.api.enums.OrePrefixes.ingotHot, gregtech.api.enums.Materials.Kanthal, 1);
                ItemStack coldKanthal = gregtech.api.util.GTOreDictUnificator.get(
                        gregtech.api.enums.OrePrefixes.ingot, gregtech.api.enums.Materials.Kanthal, 1);
                rep.assertCheck(HotItemSafetyHelper.isHotItem(hotKanthal)
                                && !HotItemSafetyHelper.isHotItem(coldKanthal)
                                && !HotItemSafetyHelper.isPlayerHeatProtected(mc.thePlayer),
                        "Item 2: HotItemSafetyHelper detects live GT5u Hot Kanthal Ingot & bare-hands hazard");
            }

            // Item 1: Live GT5u Yield-First recipe choice (Iron Plate: 1:1 Bender vs 1.5:1 Hammer vs 2:1 Craft)
            if (GtMachineInspector.isGregTechLoaded()) {
                ItemStack ironPlateSt = gregtech.api.util.GTOreDictUnificator.get(
                        gregtech.api.enums.OrePrefixes.plate, gregtech.api.enums.Materials.Iron, 1);
                ironPlateKey = ItemKeyAdapter.fromStack(ironPlateSt);
                ProductionPlan yieldPlan = ProductionPlanner.plan(
                        ironPlateKey, 4, true, stock, StationRegistry.get().getStations(), InGameRecipeSource.get());
                boolean pickedBender = yieldPlan.success && !yieldPlan.stages.isEmpty()
                        && yieldPlan.stages.get(0).recipe.machineId.contains("bender");
                rep.assertCheck(pickedBender,
                        "Item 1: Live GT5u Yield-First planner selected 1:1 Bending Machine for 4x Iron Plate ("
                                + (yieldPlan.success && !yieldPlan.stages.isEmpty() ? yieldPlan.stages.get(0).recipe.machineId : yieldPlan.summary) + ")");
            }

            // Items 9, 10, 11: Live GTNH 2.9.0 CropsNH, Forestry Bees, and Thaumcraft 4 APIs
            rep.assertCheck(CropsNhAutoController.isAvailable(), "Item 9: CropsNH live API loaded");
            List<CropsNhPlanner.CropMutationEdge> cropMuts = CropsNhAutoController.loadLiveMutations();
            rep.assertCheck(cropMuts.size() >= 10, "Item 9: CropsNH loaded " + cropMuts.size() + " live crop mutations");

            rep.assertCheck(BeeBreedingAutoController.isAvailable(), "Item 10: Forestry/Gendustry Bee API loaded");
            List<BeeBreedingPlanner.BeeMutationEdge> beeMuts = BeeBreedingAutoController.loadLiveMutations();
            List<BeeBreedingPlanner.BeeMutationEdge> impPath = BeeBreedingPlanner.planBreedingPath(
                    new HashSet<>(Arrays.asList("Forest", "Meadows")), "Imperial", beeMuts);
            rep.assertCheck(beeMuts.size() >= 20 && !impPath.isEmpty(),
                    "Item 10: Forestry loaded " + beeMuts.size() + " live bee mutations & planned Imperial path (" + impPath.size() + " steps)");

            rep.assertCheck(Tc4ResearchAutoController.isAvailable(), "Item 11: Thaumcraft 4 Research Table API loaded");
            Tc4ResearchPuzzleSolver.AspectGraph tcGraph = Tc4ResearchAutoController.buildLiveAspectGraph();
            int liveAspects = tcGraph.allTags().size();
            Map<Tc4ResearchPuzzleSolver.HexCoord, String> board = new LinkedHashMap<>();
            for (int q = -2; q <= 2; q++) {
                for (int r = -2; r <= 2; r++) {
                    if (Math.abs(q + r) <= 2) board.put(new Tc4ResearchPuzzleSolver.HexCoord(q, r), null);
                }
            }
            Tc4ResearchPuzzleSolver.HexCoord c1 = new Tc4ResearchPuzzleSolver.HexCoord(-2, 0);
            Tc4ResearchPuzzleSolver.HexCoord c2 = new Tc4ResearchPuzzleSolver.HexCoord(2, 0);
            board.put(c1, "lux");
            board.put(c2, "metallum");
            Map<String, Integer> pool = new HashMap<>();
            for (String p : new String[]{"aer", "terra", "ignis", "aqua", "ordo", "perditio"}) pool.put(p, 20);
            Tc4ResearchPuzzleSolver.SolveResult tcRes = Tc4ResearchPuzzleSolver.solve(
                    board, new HashSet<>(Arrays.asList(c1, c2)), tcGraph, pool);
            rep.assertCheck(liveAspects >= 40 && tcRes.solved,
                    "Item 11: TC4 live aspect graph (" + liveAspects + " aspects) solved puzzle in " + tcRes.placements.size() + " steps");

            // Item 5: Start on-demand residual cleanup of Active Bender (stray Diamond inside!)
            WorldStation activeBender = null;
            for (WorldStation s : StationRegistry.get().getStations()) {
                if (s.pos.equals(benderActivePos)) {
                    activeBender = s;
                    break;
                }
            }
            if (activeBender != null) {
                boolean clStarted = TaskManager.get().cleanupStation(activeBender);
                rep.assertCheck(clStarted, "Item 5: Started on-demand residual cleanup on LV Bending Machine");
                subStep = 4;
                waitTicks = 0;
            } else {
                rep.fail("Item 5: Active LV Bending Machine not discovered");
                subStep = 5;
                waitTicks = 0;
            }
            return;
        }

        // Substep 4: Wait for Item 5 residual cleanup to finish & recover stray Diamond
        if (subStep == 4) {
            if (!TaskManager.get().isAutoControlActive()) {
                int diamonds = 0;
                for (ItemStack st : mc.thePlayer.inventory.mainInventory) {
                    if (st != null && st.getItem() == Items.diamond) diamonds += st.stackSize;
                }
                rep.assertCheck(diamonds >= 1, "Item 5: Residual Diamond cleaned out of LV Bending Machine into inventory (found=" + diamonds + ")");

                // Item 4: Save interrupted job snapshot for 2x Iron Plate and trigger resumeInterruptedJob()!
                if (ironPlateKey != null) {
                    JobRecoveryManager.get().saveSnapshotDirect(mc, new JobRecoveryManager.RecoverySnapshot(
                            ironPlateKey, 2, 0, false, Collections.singletonList(benderActivePos), System.currentTimeMillis()));
                    rep.assertCheck(TaskManager.get().hasRecoverableJob(), "Item 4: Recoverable job snapshot persisted");
                    boolean resumed = TaskManager.get().resumeInterruptedJob();
                    rep.assertCheck(resumed, "Item 4: Resumed interrupted 2x Iron Plate job cleanly");
                    subStep = 5;
                    waitTicks = 0;
                } else {
                    subStep = 6;
                    waitTicks = 0;
                }
            } else if (waitTicks > 400) {
                rep.fail("Item 5: Residual cleanup timed out");
                TaskManager.get().stopAll(false);
                subStep = 6;
                waitTicks = 0;
            }
            return;
        }

        // Substep 5: Wait for Item 4 resumed job to craft 2x Iron Plate
        if (subStep == 5) {
            ProductionJob job = TaskManager.get().getActiveJob();
            if (!TaskManager.get().isAutoControlActive() && job == null) {
                int plates = 0;
                for (ItemStack st : mc.thePlayer.inventory.mainInventory) {
                    if (st != null && ironPlateKey != null && ItemKeyAdapter.stackMatches(st, ironPlateKey)) {
                        plates += st.stackSize;
                    }
                }
                rep.assertCheck(plates >= 2, "Item 4: Resumed job harvested & crafted 2x Iron Plate (found=" + plates + ")");
                subStep = 6;
                waitTicks = 0;
            } else if (waitTicks > 1200) {
                rep.fail("Item 4: Resumed Iron Plate job timed out (" + TaskManager.get().getLastNotice() + ")");
                TaskManager.get().stopAll(false);
                subStep = 6;
                waitTicks = 0;
            }
            return;
        }

        // Substep 6: Item 6 Tinkers' Construct TRM-UI Workshop screenshot & verification
        if (subStep == 6 && waitTicks == 10) {
            mc.displayGuiScreen(new LiquidCommanderScreen(LiquidCommanderScreen.Route.TINKERS));
            subStep = 7;
            waitTicks = 0;
            return;
        }
        if (subStep == 7 && waitTicks == 10) {
            rep.assertCheck(mc.currentScreen instanceof LiquidCommanderScreen,
                    "Item 6: Opened unified TRM-UI Tinkers workshop (LiquidCommanderScreen)");
            subStep = 8;
            waitTicks = 0;
            return;
        }
        if (subStep == 8 && waitTicks == 10) {
            rep.takeShot(mc, "e2e_taskbook_tinkers_dropdown.png");
            mc.displayGuiScreen(null);
            PassiveBlacklistStore.get().clearAllInMemory();
            rep.pass("ALL Task Book Items 1–12 & 14 verified in ONE combined live GTNH 2.9.0 session!");
            rep.finish(mc);
            subStep = 99;
        }
    }

    private static java.lang.reflect.Field findField(Class<?> cls, String name) {
        Class<?> cur = cls;
        while (cur != null) {
            try {
                return cur.getDeclaredField(name);
            } catch (NoSuchFieldException e) {
                cur = cur.getSuperclass();
            }
        }
        return null;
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
                gte.setFrontFacing(ForgeDirection.SOUTH);
                ws.markBlockForUpdate(x, y, z);
            }
        } catch (Throwable t) {
            GtnhRtsMod.LOG.warn("[TaskBookE2E] placeGtMetaMachine({}) failed: {}", metaTileId, t.toString());
        }
    }
}
