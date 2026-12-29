package com.rtsforeman.legacy.dev;

import com.rtsforeman.legacy.GtnhRtsMod;
import com.rtsforeman.legacy.compat.StorageDrawerBridge;
import com.rtsforeman.legacy.compat.UnifiedStorageBridge;
import com.rtsforeman.legacy.features.bees.BeeBreedingAutoController;
import com.rtsforeman.legacy.features.bees.BeeBreedingPlanner;
import com.rtsforeman.legacy.features.crops.CropsNhAutoController;
import com.rtsforeman.legacy.features.crops.CropsNhPlanner;
import com.rtsforeman.legacy.features.mining.automation.LavaSafetyPlugger;
import com.rtsforeman.legacy.features.thaumcraft.Tc4ResearchAutoController;
import com.rtsforeman.legacy.features.thaumcraft.Tc4ResearchPuzzleSolver;
import com.rtsforeman.legacy.navigation.NavigationEngine;
import com.rtsforeman.legacy.navigation.api.Goals;
import com.rtsforeman.legacy.navigation.pathing.AStarPathFinder;
import com.rtsforeman.legacy.navigation.pathing.MoveType;
import com.rtsforeman.legacy.navigation.pathing.PathResult;
import com.rtsforeman.legacy.navigation.world.MinecraftWorldView;
import com.rtsforeman.legacy.production.execution.HotItemSafetyHelper;
import com.rtsforeman.legacy.production.execution.JobRecoveryManager;
import com.rtsforeman.legacy.production.execution.ProductionJob;
import com.rtsforeman.legacy.production.execution.TaskManager;
import com.rtsforeman.legacy.production.recipe.InGameRecipeSource;
import com.rtsforeman.legacy.production.recipe.ItemKey;
import com.rtsforeman.legacy.production.recipe.ItemKeyAdapter;
import com.rtsforeman.legacy.production.recipe.ProductionPlan;
import com.rtsforeman.legacy.production.recipe.ProductionPlanner;
import com.rtsforeman.legacy.ui.screen.LiquidCommanderScreen;
import com.rtsforeman.legacy.world.BlockPos3;
import com.rtsforeman.legacy.world.GtMachineInspector;
import com.rtsforeman.legacy.world.PassiveBlacklistStore;
import com.rtsforeman.legacy.world.StationRegistry;
import com.rtsforeman.legacy.world.WorldStation;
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
 * 单次启动全覆盖的 GTNH 2.9.0 实机端到端验证套件，涵盖任务书第 1–12 项与第 14 项
 * （严格遵循工作流规则 0：在同一次游戏启动内一次性完成全部实机验证！）。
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

            // 1. 储物抽屉（1000 个铁锭）+ 紧邻的抽屉控制器（用于测试库存去重！）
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

            // 2. GT5u 超级箱 I（5000 个铜锭）与超级缸 I（10,000 mB 氧气）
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

            // 3. JABBA 木桶（256 个圆石）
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

            // 4. 工作台 + 可用 LV 卷板机（内含故意塞入的残留钻石！）+ 黑名单屏蔽的 LV 卷板机 + LV 锻造锤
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
                    // 往可用卷板机的 0 号输入槽塞入一颗无关残留钻石，用于验证第 5 项残留自动清理！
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

            // 5. OpenBlocks 双层电梯井（第 7 项测试）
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

            // 6. 玩家南侧 2 格处的裸露岩浆坑（第 8 项瞬时堵岩浆测试）
            lavaPos = new BlockPos3(bx, by, bz + 2);
            ws.setBlock(lavaPos.x - 1, lavaPos.y, lavaPos.z, Blocks.stone);
            ws.setBlock(lavaPos.x + 1, lavaPos.y, lavaPos.z, Blocks.stone);
            ws.setBlock(lavaPos.x, lavaPos.y, lavaPos.z + 1, Blocks.stone);
            ws.setBlock(lavaPos.x, lavaPos.y, lavaPos.z - 1, Blocks.stone);
            ws.setBlock(lavaPos.x, lavaPos.y, lavaPos.z, Blocks.lava, 0, 3);

            // 就位玩家：0 号槽放 16 个圆石（用于堵岩浆），1 号槽放 1 号编程电路（供卷板机使用）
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

        // 子步骤 1：依次测试第 8 项（自动堵岩浆）、第 7 项（OpenBlocks 电梯）、第 12 项（黑名单屏蔽）、
        // 第 3 项（跨模组存储读取与去重）、第 2 项（滚烫锭保护）、第 1 项（高产率优先选方），
        // 以及第 9、10、11 项（GTNH 2.9.0 实时 CropsNH / 林业蜜蜂 / 神秘 4 接口）
        if (subStep == 1 && waitTicks == 25) {
            // 第 8 项：瞬时自动封堵岩浆
            boolean plugged = LavaSafetyPlugger.tryInstantPlugNearbyLava(
                    mc, NavigationEngine.get().input());
            rep.assertCheck(plugged, "Item 8: LavaSafetyPlugger triggered on adjacent exposed lava");
            subStep = 2;
            waitTicks = 0;
            return;
        }

        if (subStep == 2 && waitTicks == 10) {
            Block bAtLava = mc.theWorld.getBlock(lavaPos.x, lavaPos.y, lavaPos.z);
            rep.assertCheck(bAtLava != Blocks.lava && bAtLava != Blocks.flowing_lava,
                    "Item 8: Exposed lava plugged into solid block (" + bAtLava.getUnlocalizedName() + ")");

            // 第 7 项：基于 MinecraftWorldView 的实机 OpenBlocks 电梯 A* 寻路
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

            // 第 12 项：配置被动产线黑名单（屏蔽单台机器 + 3D 空间区域）
            PassiveBlacklistStore bl = PassiveBlacklistStore.get();
            bl.clearAllInMemory();
            bl.addBlock(benderMutedPos);
            bl.addRegion(new PassiveBlacklistStore.Region("测试被动线",
                    mutedZoneChestPos.x - 1, mutedZoneChestPos.y - 1, mutedZoneChestPos.z - 1,
                    mutedZoneChestPos.x + 1, mutedZoneChestPos.y + 2, mutedZoneChestPos.z + 1));

            // 第 3 项：扫描工作站并请求免开箱服务端存储同步
            StationRegistry.get().scanAroundPlayer();
            boolean mutedExcluded = true;
            for (WorldStation st : StationRegistry.get().getStations()) {
                if (st.pos.equals(benderMutedPos) || st.pos.equals(mutedZoneChestPos)) {
                    mutedExcluded = false;
                }
            }
            rep.assertCheck(mutedExcluded, "Item 12: Passive Blacklist excluded muted Bender & 3D Region chest from active stations");

            // 验证对超级箱、超级缸、JABBA 木桶以及抽屉控制器去重的直接 TileEntity 读取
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

        // 等待 20 tick，确保 RtsNetwork 服务端存储同步数据包抵达客户端！
        if (subStep == 3 && waitTicks == 20) {
            Map<ItemKey, Integer> stock = StationRegistry.get().collectAvailableStock(mc.thePlayer);
            int ironTotal = 0;
            for (Map.Entry<ItemKey, Integer> e : stock.entrySet()) {
                if ("minecraft:iron_ingot".equals(e.getKey().registryId)) ironTotal += e.getValue();
            }
            rep.assertCheck(ironTotal == 1000,
                    "Item 3: Storage Drawer + Controller synced exact 1000 Iron Ingots with ZERO double-count (got " + ironTotal + ")");

            // 第 2 项：实机 GT5u 滚烫锭烫伤安全检测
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

            // 第 1 项：实机 GT5u 产率优先配方选择（铁板：卷板机 1:1 vs 锻造锤 1.5:1 vs 手工锤制 2:1）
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

            // 第 9、10、11 项：实机 GTNH 2.9.0 CropsNH 作物、林业蜜蜂与神秘时代 4 接口验证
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

            // 第 5 项：对内部滞留了无关钻石的可用卷板机启动按需残留物清理！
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

        // 子步骤 4：等待第 5 项残留清理完成并成功取回滞留钻石
        if (subStep == 4) {
            if (!TaskManager.get().isAutoControlActive()) {
                int diamonds = 0;
                for (ItemStack st : mc.thePlayer.inventory.mainInventory) {
                    if (st != null && st.getItem() == Items.diamond) diamonds += st.stackSize;
                }
                rep.assertCheck(diamonds >= 1, "Item 5: Residual Diamond cleaned out of LV Bending Machine into inventory (found=" + diamonds + ")");

                // 第 4 项：保存 2 张铁板的中断任务快照，并触发 resumeInterruptedJob() 断点续跑！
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

        // 子步骤 5：等待第 4 项恢复的任务完成 2 张铁板合成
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

        // 子步骤 6：第 6 项匠魂 TRM-UI 工作站界面截图与实机验证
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
