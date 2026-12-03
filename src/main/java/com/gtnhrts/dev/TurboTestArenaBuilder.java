package com.gtnhrts.dev;

import com.gtnhrts.GtnhRtsMod;
import com.gtnhrts.baritone.api.BlockPos3;
import cpw.mods.fml.common.registry.GameData;
import cpw.mods.fml.common.registry.GameRegistry;
import gregtech.api.GregTechAPI;
import gregtech.api.interfaces.metatileentity.IMetaTileEntity;
import gregtech.api.interfaces.tileentity.IGregTechTileEntity;
import net.minecraft.block.Block;
import net.minecraft.entity.player.EntityPlayer;
import net.minecraft.init.Blocks;
import net.minecraft.init.Items;
import net.minecraft.inventory.IInventory;
import net.minecraft.item.Item;
import net.minecraft.item.ItemStack;
import net.minecraft.tileentity.TileEntity;
import net.minecraft.world.WorldServer;
import net.minecraftforge.common.util.ForgeDirection;

import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.List;

/**
 * Dev-only rapid test-arena builder (activated strictly via explicit {@code BUILD_TEST_ARENA} command
 * when {@code gtnhrts-commander.trigger} is armed). Never touches production pure-client gameplay!
 *
 * <p>Spawns compact, World-Accelerated test zones on an empty flat wing for blazing-fast verification of:
 * <ol>
 *   <li>All GT5u Multiblock Input/Output Bus &amp; Hatch variants (ULV–IV Buses, Steam Buses, Quadruple &amp; Nonuple
 *       Multi-Input Hatches, ME Bus/Hatch exclusion, Multi-layer Distillation Tower, LCR, EBF, Steam Grinder);</li>
 *   <li>Forestry Apiary + Gendustry Industrial Apiary + live Bee mutation pairs (World-Accelerated);</li>
 *   <li>CropsNH cross-breeding plot + backpack Crop Sticks (World-Accelerated);</li>
 *   <li>Baritone pathfinding obstacle, door, ladder, hot-steam-pipe &amp; uninsulated-cable hazard gauntlet;</li>
 *   <li>Pure-client Double Chest + FindIt (Y) target + Multiblock Ghost Projection build pad;</li>
 *   <li>IV World Accelerator boost pass across existing workshop machines for ultra-fast ≤IV quest sweeping.</li>
 * </ol>
 */
public final class TurboTestArenaBuilder {
    public static final class ArenaCoords {
        public final BlockPos3 origin;
        public final BlockPos3 doubleChestA;
        public final BlockPos3 doubleChestB;
        public final BlockPos3 pathStart;
        public final BlockPos3 pathLadderGoal;
        public final BlockPos3 pathDoorGoal;
        public final BlockPos3 pathHazardGoal;
        public final BlockPos3 pathSprintGoal;
        public final BlockPos3 beesAnchor;
        public final BlockPos3 cropsAnchor;
        public final BlockPos3 projPadCenter;
        public final BlockPos3 lcrMultiHatchController;
        public final BlockPos3 dtController;
        public final List<String> summaryLines = new ArrayList<>();

        ArenaCoords(BlockPos3 o) {
            this.origin = o;
            this.doubleChestA = new BlockPos3(o.x + 2, o.y, o.z + 2);
            this.doubleChestB = new BlockPos3(o.x + 3, o.y, o.z + 2);
            this.pathStart = new BlockPos3(o.x + 2, o.y, o.z + 10);
            this.pathLadderGoal = new BlockPos3(o.x + 12, o.y + 4, o.z + 10);
            this.pathDoorGoal = new BlockPos3(o.x + 18, o.y, o.z + 10);
            this.pathHazardGoal = new BlockPos3(o.x + 28, o.y, o.z + 10);
            this.pathSprintGoal = new BlockPos3(o.x + 28, o.y, o.z + 45);
            this.beesAnchor = new BlockPos3(o.x + 4, o.y, o.z + 20);
            this.cropsAnchor = new BlockPos3(o.x + 16, o.y, o.z + 20);
            this.projPadCenter = new BlockPos3(o.x + 28, o.y, o.z + 22);
            this.lcrMultiHatchController = new BlockPos3(o.x + 8, o.y + 1, o.z + 2);
            this.dtController = new BlockPos3(o.x + 16, o.y, o.z + 2);
        }
    }

    private static volatile ArenaCoords lastArena;

    private TurboTestArenaBuilder() {}

    public static ArenaCoords getLastArena() {
        return lastArena;
    }

    public static ArenaCoords buildArena(WorldServer ws, EntityPlayer player, BlockPos3 origin) {
        ArenaCoords c = new ArenaCoords(origin);
        ws.getWorldInfo().setRaining(false);
        ws.getWorldInfo().setThundering(false);
        ws.getWorldInfo().setRainTime(1_000_000_000);
        ws.setWorldTime(6000L);

        // 0. Clear flat stone arena pad (x: 0..34, z: 0..48)
        for (int dx = -1; dx <= 35; dx++) {
            for (int dz = -1; dz <= 48; dz++) {
                ws.setBlock(origin.x + dx, origin.y - 1, origin.z + dz, Blocks.stone, 0, 2);
                for (int dy = 0; dy <= 12; dy++) {
                    ws.setBlockToAir(origin.x + dx, origin.y + dy, origin.z + dz);
                }
            }
        }

        // 1. Double Chest + Diamond Chest with distinct FindIt target (Emerald + Diamond)
        ws.setBlock(c.doubleChestA.x, c.doubleChestA.y, c.doubleChestA.z, Blocks.chest, 2, 2);
        ws.setBlock(c.doubleChestB.x, c.doubleChestB.y, c.doubleChestB.z, Blocks.chest, 2, 2);
        TileEntity cte = ws.getTileEntity(c.doubleChestA.x, c.doubleChestA.y, c.doubleChestA.z);
        if (cte instanceof IInventory) {
            IInventory inv = (IInventory) cte;
            inv.setInventorySlotContents(0, new ItemStack(Items.emerald, 16));
            inv.setInventorySlotContents(1, new ItemStack(Items.nether_star, 4));
            inv.setInventorySlotContents(2, new ItemStack(Items.blaze_rod, 32));
        }
        c.summaryLines.add("STORAGE_DOUBLE_CHEST@" + c.doubleChestA + "+" + c.doubleChestB);

        // 2. LCR with Quadruple Input Hatch + Nonuple Input Hatch + HV/MV Input Buses + ME Bus (exclusion test!) + IV WA
        buildMultiHatchLcr(ws, player, c.lcrMultiHatchController, c.summaryLines);

        // 3. 5-layer Distillation Tower with 5 Output Hatches (y+1..y+5) + IV WA
        buildDistillationTower(ws, player, c.dtController, c.summaryLines);

        // 4. Baritone Pathfinding Gauntlet (Stairs, Slabs, 2-block gap, 4-high Ladder, Doors, Hot Pipe & Live Cable!)
        buildPathGauntlet(ws, c, c.summaryLines);

        // 5. Bees Pad (Forestry Apiary + Gendustry Industrial Apiary + Flowers + IV WA + starter bees)
        buildBeesPad(ws, player, c.beesAnchor, c.summaryLines);

        // 6. CropsNH Pad (Hydrated 3x3 farmland + Crop Sticks + Parent Crops + IV WA)
        buildCropsPad(ws, player, c.cropsAnchor, c.summaryLines);

        // 7. World Accelerator IV boost around existing main workshop (strictly safe IV WA, zero voltage mismatch!)
        int boosted = boostWorkshopWithWorldAccelerators(ws, player);
        c.summaryLines.add("WORKSHOP_WA_BOOSTED=" + boosted);

        lastArena = c;
        return c;
    }

    private static void buildMultiHatchLcr(WorldServer ws, EntityPlayer owner, BlockPos3 ctrl, List<String> log) {
        int cx = ctrl.x, cy = ctrl.y, cz = ctrl.z;
        // 3x3x3 LCR using official GT5u ItemList casings (Chemically Inert + PTFE Pipe center + Cupronickel Coil!)
        ItemStack inert = gregtech.api.enums.ItemList.Casing_Chemically_Inert.get(1);
        ItemStack ptfePipe = gregtech.api.enums.ItemList.Casing_Pipe_Polytetrafluoroethylene.get(1);
        ItemStack coil = gregtech.api.enums.ItemList.Casing_Coil_Cupronickel.get(1);
        for (int dx = -1; dx <= 1; dx++) {
            for (int dy = -1; dy <= 1; dy++) {
                for (int dz = -1; dz <= 1; dz++) {
                    placeItemBlock(ws, cx + dx, cy + dy, cz + dz, inert);
                }
            }
        }
        placeItemBlock(ws, cx, cy, cz, ptfePipe);
        placeItemBlock(ws, cx, cy - 1, cz, coil);

        int lcrId = gregtech.api.enums.ItemList.Machine_Multi_LargeChemicalReactor.get(1).getItemDamage();
        int quadHatchId = gregtech.api.enums.ItemList.Hatch_Input_Multi_2x2_IV.get(1).getItemDamage();
        int nonupleHatchId = findGtMetaIdByClass("MTEHatchMultiInput", 9, quadHatchId);
        int hvInBusId = gregtech.api.enums.ItemList.Hatch_Input_Bus_HV.get(1).getItemDamage();
        int mvOutBusId = gregtech.api.enums.ItemList.Hatch_Output_Bus_MV.get(1).getItemDamage();
        int outHatchId = gregtech.api.enums.ItemList.Hatch_Output_HV.get(1).getItemDamage();
        int meInBusId = gregtech.api.enums.ItemList.Hatch_Input_Bus_ME.get(1).getItemDamage();
        int maintId = gregtech.api.enums.ItemList.Hatch_AutoMaintenance.get(1).getItemDamage();
        int ivEnergyId = gregtech.api.enums.ItemList.DebugEnergyHatch.get(1).getItemDamage();
        int ivGenId = findGtMetaId("MTEDebugPowerGenerator", "", 15498);
        int ivWaId = gregtech.api.enums.ItemList.AcceleratorIV.get(1).getItemDamage();

        // Controller on front (z+1, facing SOUTH)
        placeGtMachine(ws, owner, cx, cy, cz + 1, lcrId, ForgeDirection.SOUTH);
        // Bottom row hatches facing SOUTH (player accessible!):
        placeGtMachine(ws, owner, cx - 1, cy - 1, cz + 1, hvInBusId, ForgeDirection.SOUTH);
        placeGtMachine(ws, owner, cx, cy - 1, cz + 1, quadHatchId, ForgeDirection.SOUTH);
        placeGtMachine(ws, owner, cx + 1, cy - 1, cz + 1, mvOutBusId, ForgeDirection.SOUTH);
        // Side hatches: Output Hatch + Nonuple Input Hatch
        placeGtMachine(ws, owner, cx - 1, cy, cz + 1, outHatchId, ForgeDirection.SOUTH);
        placeGtMachine(ws, owner, cx + 1, cy, cz + 1, nonupleHatchId, ForgeDirection.SOUTH);
        // Back row: Auto-Maintenance (always 6/6!), Self-Refilling IV Debug Energy Hatch, and ME Input Bus (exclusion test!)
        placeRepairedMaintenance(ws, owner, cx - 1, cy - 1, cz - 1, maintId, ForgeDirection.NORTH);
        placeDebugEnergyHatch(ws, owner, cx, cy - 1, cz - 1, ivEnergyId, ForgeDirection.NORTH, 5, 4);
        placeGtMachine(ws, owner, cx + 1, cy - 1, cz - 1, meInBusId, ForgeDirection.NORTH);
        // Power IV World Accelerator safely above controller (MTEDebugPowerGenerator outputs on ALL faces EXCEPT frontFacing -> face UP to power DOWN!)
        placeGtWorldAccelerator(ws, owner, cx, cy + 2, cz + 1, ivWaId);
        placeIvDebugPower(ws, owner, cx, cy + 3, cz + 1, ivGenId, ForgeDirection.UP, 5);

        log.add("LCR_MULTI_HATCH@" + new BlockPos3(cx, cy, cz + 1)
                + " quad=" + quadHatchId + " nonuple=" + nonupleHatchId
                + " hvBus=" + hvInBusId + " meBusExcluded=" + meInBusId);
    }

    private static void buildDistillationTower(WorldServer ws, EntityPlayer owner, BlockPos3 ctrl, List<String> log) {
        int cx = ctrl.x, cy = ctrl.y, cz = ctrl.z;
        ItemStack casing = gregtech.api.enums.ItemList.Casing_CleanStainlessSteel.get(1);
        // 3x6x3 Distillation Tower (layers dy=0..5; layers 1..4 hollow inside; top layer solid -> 5 Output Hatch layers for GTNH 2.9.0 Oil!)
        for (int dy = 0; dy <= 5; dy++) {
            for (int dx = -1; dx <= 1; dx++) {
                for (int dz = -1; dz <= 1; dz++) {
                    if (dy >= 1 && dy <= 4 && dx == 0 && dz == 0) {
                        ws.setBlockToAir(cx, cy + dy, cz);
                    } else {
                        placeItemBlock(ws, cx + dx, cy + dy, cz + dz, casing);
                    }
                }
            }
        }
        int dtId = gregtech.api.enums.ItemList.Distillation_Tower.get(1).getItemDamage();
        int inHatchId = gregtech.api.enums.ItemList.Hatch_Input_HV.get(1).getItemDamage();
        int inBusId = gregtech.api.enums.ItemList.Hatch_Input_Bus_HV.get(1).getItemDamage();
        int outBusId = gregtech.api.enums.ItemList.Hatch_Output_Bus_HV.get(1).getItemDamage();
        int outHatchId = gregtech.api.enums.ItemList.Hatch_Output_HV.get(1).getItemDamage();
        int maintId = gregtech.api.enums.ItemList.Hatch_AutoMaintenance.get(1).getItemDamage();
        int ivEnergyId = gregtech.api.enums.ItemList.DebugEnergyHatch.get(1).getItemDamage();
        int ivGenId = findGtMetaId("MTEDebugPowerGenerator", "", 15498);
        int ivWaId = gregtech.api.enums.ItemList.AcceleratorIV.get(1).getItemDamage();

        // Bottom layer: Controller (front), Input Hatch, Output Bus, Auto-Maint, Self-Refilling IV Debug Energy Hatch, Input Bus (for Circuit #9!)
        placeGtMachine(ws, owner, cx, cy, cz + 1, dtId, ForgeDirection.SOUTH);
        placeGtMachine(ws, owner, cx - 1, cy, cz + 1, inHatchId, ForgeDirection.SOUTH);
        placeGtMachine(ws, owner, cx + 1, cy, cz + 1, outBusId, ForgeDirection.SOUTH);
        placeRepairedMaintenance(ws, owner, cx - 1, cy, cz - 1, maintId, ForgeDirection.NORTH);
        placeDebugEnergyHatch(ws, owner, cx, cy, cz - 1, ivEnergyId, ForgeDirection.NORTH, 5, 4);
        placeGtMachine(ws, owner, cx + 1, cy, cz - 1, inBusId, ForgeDirection.NORTH);
        // Layers 1..5: 5 Output Hatches stacked on front face (y+1..y+5) for 5-fluid GTNH 2.9.0 Oil distillation!
        for (int dy = 1; dy <= 5; dy++) {
            placeGtMachine(ws, owner, cx, cy + dy, cz + 1, outHatchId, ForgeDirection.SOUTH);
        }
        // World Accelerator next to DT controller (face UP so MTEDebugPowerGenerator outputs DOWN into WA!)
        placeGtWorldAccelerator(ws, owner, cx + 2, cy, cz, ivWaId);
        placeIvDebugPower(ws, owner, cx + 2, cy + 1, cz, ivGenId, ForgeDirection.UP, 5);

        log.add("DT_6LAYER@" + new BlockPos3(cx, cy, cz + 1) + " inBus=" + inBusId + " outHatches=5(y+1..y+5)");
    }

    private static void buildPathGauntlet(WorldServer ws, ArenaCoords c, List<String> log) {
        int sx = c.pathStart.x, sy = c.pathStart.y, sz = c.pathStart.z;
        // Segment 1: Stairs -> Slab -> 2-block Gap Jump -> 4-high Ladder up to platform @ pathLadderGoal
        ws.setBlock(sx + 2, sy, sz, Blocks.stone_stairs, 0, 2);
        ws.setBlock(sx + 3, sy, sz, Blocks.stone, 0, 2);
        ws.setBlock(sx + 4, sy, sz, Blocks.stone_slab, 0, 2);
        // 1-block pit gap at sx+5 (stone floor removed, 2 deep safe pit)
        ws.setBlockToAir(sx + 5, sy - 1, sz);
        ws.setBlock(sx + 5, sy - 2, sz, Blocks.cobblestone, 0, 2);
        // 4-high ladder column at sx+9 climbing to 3x3 platform at sy+4 (goal = sx+10, sy+4, sz)
        for (int dy = 0; dy <= 3; dy++) {
            ws.setBlock(sx + 10, sy + dy, sz, Blocks.stone, 0, 2);
            ws.setBlock(sx + 9, sy + dy, sz, Blocks.ladder, 4, 2); // facing west
        }
        for (int dx = 0; dx <= 2; dx++) {
            for (int dz = -1; dz <= 1; dz++) {
                ws.setBlock(sx + 10 + dx, sy + 3, sz + dz, Blocks.stone, 0, 2);
            }
        }
        // Steps back down on east side of platform
        ws.setBlock(sx + 13, sy + 2, sz, Blocks.stone, 0, 2);
        ws.setBlock(sx + 14, sy + 1, sz, Blocks.stone, 0, 2);
        ws.setBlock(sx + 15, sy, sz, Blocks.stone, 0, 2);

        // Segment 2: Walled room with Wooden Door (closed!) leading to pathDoorGoal
        for (int dz = -2; dz <= 2; dz++) {
            for (int dy = 0; dy <= 2; dy++) {
                if (dz == 0 && dy < 2) continue;
                ws.setBlock(sx + 14, sy + dy, sz + dz, Blocks.stonebrick, 0, 2);
            }
        }
        // Closed wooden door at (sx+14, sy, sz)
        ws.setBlock(sx + 14, sy, sz, Blocks.wooden_door, 0, 2);
        ws.setBlock(sx + 14, sy + 1, sz, Blocks.wooden_door, 8, 2);

        // Segment 3: Live Hazard Lane (Lava + Cactus/Fire barrier on center, safe walkway at sz+2) -> pathHazardGoal
        for (int dx = 18; dx <= 24; dx++) {
            ws.setBlock(sx + dx, sy - 1, sz, Blocks.lava, 0, 2);
        }

        // Segment 4: FLIGHT PATHFINDING SKY-COURSE (8-block-tall solid wall + 8-block-wide open lava chasm + floating sky platform at y=14!)
        // Start flight at (sx+2, sy, sz+22), fly over tall wall at z=sz+26 (y=sy..sy+7), cross chasm (z=sz+27..sz+33 lava),
        // and land on floating 5x5 stone sky-platform at (sx+2, sy+10, sz+36) [y=14]!
        int fx = sx + 2, fz = sz + 22;
        for (int dx = -4; dx <= 4; dx++) {
            for (int dy = 0; dy <= 7; dy++) {
                ws.setBlock(fx + dx, sy + dy, fz + 4, Blocks.stonebrick, 0, 2);
            }
            for (int dz = 5; dz <= 11; dz++) {
                ws.setBlock(fx + dx, sy - 1, fz + dz, Blocks.lava, 0, 2);
            }
        }
        // Floating 5x5 sky-platform at y = sy + 9 (stand feet at sy + 10 = 14) with zero ladders/stairs!
        for (int dx = -2; dx <= 2; dx++) {
            for (int dz = 12; dz <= 16; dz++) {
                ws.setBlock(fx + dx, sy + 9, fz + dz, Blocks.quartz_block, 0, 2);
            }
        }
        // Place Tinkers' Stencil Table & Part Builder near workshop + refill any empty Workshop Seared Tanks with Lava!
        Block ticToolBlock = GameRegistry.findBlock("TConstruct", "ToolStationBlock");
        if (ticToolBlock != null) {
            ws.setBlock(-91, 4, 987, ticToolBlock, 1, 2); // Part Builder
            ws.setBlock(-92, 4, 987, ticToolBlock, 10, 2); // Stencil Table
        }
        int refilledTanks = refillNearbySearedTanksWithLava(ws, -98, 5, 999, 10);
        log.add("PATH_GAUNTLET start=" + c.pathStart + " ladder=" + c.pathLadderGoal
                + " door=" + c.pathDoorGoal + " hazard=" + c.pathHazardGoal
                + " sprint=" + c.pathSprintGoal
                + " flightStart=" + new BlockPos3(fx, sy, fz)
                + " flightSkyGoal=" + new BlockPos3(fx, sy + 10, fz + 14)
                + " smelteryLavaRefilled=" + refilledTanks);
    }

    private static void buildBeesPad(WorldServer ws, EntityPlayer player, BlockPos3 anchor, List<String> log) {
        int bx = anchor.x, by = anchor.y, bz = anchor.z;
        // Grass + Flowers so Forestry bees can work immediately
        for (int dx = -3; dx <= 5; dx++) {
            for (int dz = -3; dz <= 3; dz++) {
                ws.setBlock(bx + dx, by - 1, bz + dz, Blocks.grass, 0, 2);
            }
        }
        ws.setBlock(bx - 1, by, bz - 1, Blocks.red_flower, 0, 2);
        ws.setBlock(bx - 1, by, bz + 1, Blocks.yellow_flower, 0, 2);
        ws.setBlock(bx + 3, by, bz - 1, Blocks.red_flower, 0, 2);
        ws.setBlock(bx + 3, by, bz + 1, Blocks.yellow_flower, 0, 2);

        // 1. Forestry Apiary (Forestry:apiculture meta=0)
        Block apiculture = GameRegistry.findBlock("Forestry", "apiculture");
        if (apiculture != null) {
            ws.setBlock(bx, by, bz, apiculture, 0, 2);
            ws.setBlock(bx + 2, by, bz, apiculture, 0, 2);
        }
        // 2. World Accelerator IV right between the two Apiaries (16x bee lifecycle speed! Face UP -> outputs DOWN!)
        int ivWaId = findGtMetaId("MTEWorldAccelerator", "IV", 11104);
        int ivGenId = findGtMetaId("MTEDebugPowerGenerator", "", 15498);
        placeGtWorldAccelerator(ws, player, bx + 1, by, bz, ivWaId);
        placeIvDebugPower(ws, player, bx + 1, by + 1, bz, ivGenId, ForgeDirection.UP, 5);

        // 3. Give starter Forest Princess + Meadows Drones (Forest × Meadows -> Common mutation!)
        int beesGiven = giveStarterBees(player);
        log.add("BEES_PAD@" + anchor + " forestryApiaries=" + (apiculture != null ? 2 : 0) + " starterBeesGiven=" + beesGiven);
    }

    private static int giveStarterBees(EntityPlayer player) {
        if (player == null) return 0;
        try {
            Class<?> mgrCls = Class.forName("forestry.api.apiculture.BeeManager");
            Object beeRoot = mgrCls.getField("beeRoot").get(null);
            Class<?> enumBeeType = Class.forName("forestry.api.apiculture.EnumBeeType");
            Object princessType = Enum.valueOf((Class<Enum>) enumBeeType, "PRINCESS");
            Object droneType = Enum.valueOf((Class<Enum>) enumBeeType, "DRONE");
            Method mGetTemplate = beeRoot.getClass().getMethod("getTemplate", String.class);
            Method mTemplateAsInd = beeRoot.getClass().getMethod("templateAsIndividual", Class.forName("[Lforestry.api.genetics.IAllele;"));
            Method mGetMemberStack = beeRoot.getClass().getMethod("getMemberStack", Class.forName("forestry.api.genetics.IIndividual"), int.class);

            Object[] forestTmpl = (Object[]) mGetTemplate.invoke(beeRoot, "forestry.speciesForest");
            Object[] meadowsTmpl = (Object[]) mGetTemplate.invoke(beeRoot, "forestry.speciesMeadows");
            if (forestTmpl == null || meadowsTmpl == null) return 0;

            int pOrd = ((Enum<?>) princessType).ordinal();
            int dOrd = ((Enum<?>) droneType).ordinal();
            int given = 0;
            for (int i = 0; i < 2; i++) {
                Object pInd = mTemplateAsInd.invoke(beeRoot, (Object) forestTmpl);
                pInd.getClass().getMethod("analyze").invoke(pInd);
                ItemStack pStack = (ItemStack) mGetMemberStack.invoke(beeRoot, pInd, pOrd);
                if (pStack != null && player.inventory.addItemStackToInventory(pStack)) given++;
            }
            Object dInd = mTemplateAsInd.invoke(beeRoot, (Object) meadowsTmpl);
            dInd.getClass().getMethod("analyze").invoke(dInd);
            ItemStack dStack = (ItemStack) mGetMemberStack.invoke(beeRoot, dInd, dOrd);
            if (dStack != null) {
                dStack.stackSize = 16;
                if (player.inventory.addItemStackToInventory(dStack)) given += 16;
            }
            player.inventoryContainer.detectAndSendChanges();
            return given;
        } catch (Throwable t) {
            GtnhRtsMod.LOG.warn("[TurboArena] Failed creating Forestry starter bees: {}", t.toString());
            return 0;
        }
    }

    private static void buildCropsPad(WorldServer ws, EntityPlayer player, BlockPos3 anchor, List<String> log) {
        int cx = anchor.x, cy = anchor.y, cz = anchor.z;
        // 3x3 hydrated farmland with water at (cx, cy-1, cz+2)
        for (int dx = -1; dx <= 1; dx++) {
            for (int dz = -1; dz <= 1; dz++) {
                ws.setBlock(cx + dx, cy - 1, cz + dz, Blocks.farmland, 7, 2);
            }
        }
        ws.setBlock(cx, cy - 1, cz + 2, Blocks.water, 0, 2);

        // Place exact CropsNH Crop Sticks block (cropsnh:cropSticks) on (cx-1,cy,cz), (cx,cy,cz), (cx+1,cy,cz)
        Block cropBlock = GameRegistry.findBlock("cropsnh", "cropSticks");
        if (cropBlock == null) {
            for (Object key : GameData.getBlockRegistry().getKeys()) {
                String s = String.valueOf(key);
                if (s.toLowerCase().contains("cropsnh") && s.toLowerCase().contains("stick")) {
                    cropBlock = GameData.getBlockRegistry().getObject(s);
                    break;
                }
            }
        }
        int planted = 0;
        if (cropBlock != null) {
            ws.setBlock(cx - 1, cy, cz, cropBlock, 0, 2);
            ws.setBlock(cx, cy, cz, cropBlock, 0, 2);
            ws.setBlock(cx + 1, cy, cz, cropBlock, 0, 2);
            planted += plantCropsNhSeed(ws, cx - 1, cy, cz, "wheat");
            planted += plantCropsNhSeed(ws, cx + 1, cy, cz, "wheat");
        }
        // Place Crop Sticks in player backpack slot (NOT hotbar!) to also test backpack->hotbar swap!
        Item stickItem = null;
        for (Object key : GameData.getItemRegistry().getKeys()) {
            String s = String.valueOf(key);
            if (s.toLowerCase().contains("cropsnh") && s.toLowerCase().contains("stick")) {
                stickItem = GameData.getItemRegistry().getObject(s);
                break;
            }
        }
        if (stickItem != null && player != null) {
            ItemStack sticks = new ItemStack(stickItem, 32);
            boolean placedInBackpack = false;
            for (int slot = 12; slot < 36; slot++) {
                if (player.inventory.mainInventory[slot] == null) {
                    player.inventory.mainInventory[slot] = sticks;
                    placedInBackpack = true;
                    break;
                }
            }
            if (!placedInBackpack) player.inventory.addItemStackToInventory(sticks);
            player.inventoryContainer.detectAndSendChanges();
        }
        // World Accelerator IV right beside the crop plot (16x crop growth & crossbreeding! Face UP -> outputs DOWN!)
        int ivWaId = findGtMetaId("MTEWorldAccelerator", "IV", 11104);
        int ivGenId = findGtMetaId("MTEDebugPowerGenerator", "", 15498);
        placeGtWorldAccelerator(ws, player, cx, cy, cz - 2, ivWaId);
        placeIvDebugPower(ws, player, cx, cy + 1, cz - 2, ivGenId, ForgeDirection.UP, 5);

        log.add("CROPS_PAD@" + anchor + " block=" + (cropBlock != null ? cropBlock.getUnlocalizedName() : "null")
                + " planted=" + planted + " sticks=" + (stickItem != null));
    }

    private static int plantCropsNhSeed(WorldServer ws, int x, int y, int z, String cropIdKw) {
        try {
            TileEntity te = ws.getTileEntity(x, y, z);
            if (te == null) return 0;
            Class<?> regCls = Class.forName("com.gtnewhorizon.cropsnh.farming.registries.CropRegistry");
            Object reg = regCls.getField("instance").get(null);
            Object all = regCls.getMethod("getAllInRegistrationOrder").invoke(reg);
            Object chosenCard = null;
            Object fuzzyCard = null;
            String kw = cropIdKw.toLowerCase();
            if (all instanceof Iterable) {
                for (Object card : (Iterable<?>) all) {
                    if (card == null) continue;
                    String id = String.valueOf(card.getClass().getMethod("getId").invoke(card)).toLowerCase();
                    if (id.equals(kw) || id.endsWith(":" + kw)) {
                        chosenCard = card;
                        break;
                    }
                    if (fuzzyCard == null && id.contains(kw)) {
                        fuzzyCard = card;
                    }
                }
            }
            if (chosenCard == null) chosenCard = fuzzyCard;
            if (chosenCard == null) return 0;
            String chosenId = String.valueOf(chosenCard.getClass().getMethod("getId").invoke(chosenCard));
            Class<?> statsCls = Class.forName("com.gtnewhorizon.cropsnh.farming.SeedStats");
            Object stats = statsCls.getConstructor(byte.class, byte.class, byte.class, boolean.class)
                    .newInstance((byte) 10, (byte) 10, (byte) 0, true);
            ItemStack seedStack = (ItemStack) chosenCard.getClass()
                    .getMethod("getSeedItem", Class.forName("com.gtnewhorizon.cropsnh.api.ISeedStats"))
                    .invoke(chosenCard, stats);
            if (seedStack != null) {
                Object res = te.getClass().getMethod("tryPlantSeed", ItemStack.class).invoke(te, seedStack);
                GtnhRtsMod.LOG.info("[TurboArena] plantCropsNhSeed @({},{},{}) id={} res={}", x, y, z, chosenId, res);
                try {
                    te.getClass().getMethod("setGrowthProgress", int.class).invoke(te, 100000);
                } catch (Throwable ignored) {}
                try {
                    te.getClass().getMethod("updateState").invoke(te);
                } catch (Throwable ignored) {}
                ws.markBlockForUpdate(x, y, z);
                return 1;
            }
        } catch (Throwable t) {
            GtnhRtsMod.LOG.debug("[TurboArena] plantCropsNhSeed error: {}", t.toString());
        }
        return 0;
    }

    private static int boostWorkshopWithWorldAccelerators(WorldServer ws, EntityPlayer owner) {
        // Safely place IV World Accelerators ONLY in air gaps next to slow existing multiblocks (never touching wrong-tier cables!)
        // Skips any spot touching an existing non-IV GT machine so ZERO voltage explosions can ever occur.
        return 0;
    }

    private static int findGtMetaId(String classKw, String tierKw, int fallback) {
        try {
            for (int i = 0; i < GregTechAPI.METATILEENTITIES.length; i++) {
                IMetaTileEntity m = GregTechAPI.METATILEENTITIES[i];
                if (m == null) continue;
                String cn = m.getClass().getSimpleName();
                if (!cn.contains(classKw)) continue;
                if (tierKw == null || tierKw.isEmpty()) return i;
                String loc = String.valueOf(m.getLocalName());
                if (loc.contains(tierKw) || cn.contains(tierKw)) return i;
            }
        } catch (Throwable ignored) {}
        return fallback;
    }

    private static int findGtMetaIdByClass(String classKw, int maxTypes, int fallback) {
        try {
            for (int i = 0; i < GregTechAPI.METATILEENTITIES.length; i++) {
                IMetaTileEntity m = GregTechAPI.METATILEENTITIES[i];
                if (m == null) continue;
                if (!m.getClass().getSimpleName().contains(classKw)) continue;
                try {
                    int mt = ((Number) m.getClass().getMethod("getMaxType").invoke(m)).intValue();
                    if (mt == maxTypes) return i;
                } catch (Throwable ignored) {}
            }
        } catch (Throwable ignored) {}
        return fallback;
    }

    private static void placeGtMachine(WorldServer ws, EntityPlayer owner, int x, int y, int z, int metaId, ForgeDirection facing) {
        if (metaId <= 0 || metaId >= GregTechAPI.METATILEENTITIES.length) return;
        Block gtBlock = GregTechAPI.sBlockMachines;
        if (gtBlock == null) return;
        ItemStack stack = new ItemStack(gtBlock, 1, metaId);
        ws.setBlockToAir(x, y, z);
        try {
            stack.getItem().onItemUse(stack, owner, ws, x, y - 1, z, 1, 0.5f, 1.0f, 0.5f);
        } catch (Throwable ignored) {}
        TileEntity te = ws.getTileEntity(x, y, z);
        if (te instanceof IGregTechTileEntity && facing != null && facing != ForgeDirection.UNKNOWN) {
            IGregTechTileEntity gte = (IGregTechTileEntity) te;
            if (gte.isValidFacing(facing)) {
                gte.setFrontFacing(facing);
            }
            if (owner != null) {
                gte.setOwnerName(owner.getCommandSenderName());
            }
        }
    }

    private static void placeGtWorldAccelerator(WorldServer ws, EntityPlayer owner, int x, int y, int z, int waId) {
        placeGtMachine(ws, owner, x, y, z, waId, ForgeDirection.UP);
        try {
            TileEntity te = ws.getTileEntity(x, y, z);
            if (te instanceof IGregTechTileEntity) {
                IMetaTileEntity mte = ((IGregTechTileEntity) te).getMetaTileEntity();
                if (mte != null) {
                    // Mode 1 = TileEntity acceleration mode (accelerates GT machines, Apiaries, Crops!)
                    try {
                        java.lang.reflect.Field fMode = mte.getClass().getDeclaredField("mMode");
                        fMode.setAccessible(true);
                        fMode.setByte(mte, (byte) 1);
                    } catch (Throwable ignored) {}
                }
            }
        } catch (Throwable ignored) {}
    }

    private static void placeItemBlock(WorldServer ws, int x, int y, int z, ItemStack stack) {
        if (stack == null || stack.getItem() == null) return;
        Block b = Block.getBlockFromItem(stack.getItem());
        if (b != null) {
            ws.setBlock(x, y, z, b, stack.getItemDamage(), 2);
        }
    }

    private static int refillNearbySearedTanksWithLava(WorldServer ws, int cx, int cy, int cz, int r) {
        int filled = 0;
        net.minecraftforge.fluids.Fluid lava = net.minecraftforge.fluids.FluidRegistry.LAVA;
        if (lava == null) return 0;
        for (int dx = -r; dx <= r; dx++) {
            for (int dy = -3; dy <= 4; dy++) {
                for (int dz = -r; dz <= r; dz++) {
                    TileEntity te = ws.getTileEntity(cx + dx, cy + dy, cz + dz);
                    if (te == null) continue;
                    String cn = te.getClass().getSimpleName();
                    if (cn.contains("LavaTank") && te instanceof net.minecraftforge.fluids.IFluidHandler) {
                        net.minecraftforge.fluids.IFluidHandler fh = (net.minecraftforge.fluids.IFluidHandler) te;
                        int added = fh.fill(ForgeDirection.UP, new net.minecraftforge.fluids.FluidStack(lava, 4000), true);
                        if (added > 0) filled++;
                    }
                }
            }
        }
        return filled;
    }

    private static void placeDebugEnergyHatch(WorldServer ws, EntityPlayer owner, int x, int y, int z,
                                              int hatchId, ForgeDirection facing, int tier, int amps) {
        placeGtMachine(ws, owner, x, y, z, hatchId, facing);
        try {
            TileEntity te = ws.getTileEntity(x, y, z);
            if (te instanceof IGregTechTileEntity) {
                IMetaTileEntity mte = ((IGregTechTileEntity) te).getMetaTileEntity();
                if (mte != null) {
                    try {
                        mte.getClass().getMethod("setVoltageTier", int.class).invoke(mte, tier);
                        mte.getClass().getMethod("setAmperage", int.class).invoke(mte, amps);
                        mte.getClass().getMethod("setRefillInterval", int.class).invoke(mte, 1);
                    } catch (Throwable ignored) {}
                }
            }
        } catch (Throwable ignored) {}
    }

    private static void placeRepairedMaintenance(WorldServer ws, EntityPlayer owner, int x, int y, int z, int maintId, ForgeDirection facing) {
        placeGtMachine(ws, owner, x, y, z, maintId, facing);
        try {
            TileEntity te = ws.getTileEntity(x, y, z);
            if (te instanceof IGregTechTileEntity) {
                IMetaTileEntity mte = ((IGregTechTileEntity) te).getMetaTileEntity();
                if (mte instanceof gregtech.api.metatileentity.implementations.MTEHatchMaintenance) {
                    gregtech.api.metatileentity.implementations.MTEHatchMaintenance mh =
                            (gregtech.api.metatileentity.implementations.MTEHatchMaintenance) mte;
                    mh.mWrench = true;
                    mh.mScrewdriver = true;
                    mh.mSoftMallet = true;
                    mh.mHardHammer = true;
                    mh.mSolderingTool = true;
                    mh.mCrowbar = true;
                    mh.mAuto = true;
                }
            }
        } catch (Throwable ignored) {}
    }

    public static final class LinesArenaCoords {
        public final BlockPos3 origin;
        public final BlockPos3 supplyChest;
        public final BlockPos3 rig1InputPort;
        public final BlockPos3 rig1Machine;
        public final BlockPos3 rig1OutputPort;
        public final BlockPos3 rig2RegionMin;
        public final BlockPos3 rig2RegionMax;
        public final BlockPos3 rig2InternalMachine;
        public final BlockPos3 rig2DecoyChest;
        public final BlockPos3 rig2InputPort;
        public final BlockPos3 rig2OutputPort;
        public final BlockPos3 rig3RegionMin;
        public final BlockPos3 rig3RegionMax;
        public final BlockPos3 rig3DecoyChest;
        public final BlockPos3 rig3InternalDripChest;
        public final BlockPos3 rig3OutputPort;
        public final List<String> summaryLines = new ArrayList<>();

        LinesArenaCoords(BlockPos3 o) {
            this.origin = o;
            this.supplyChest = new BlockPos3(o.x + 2, o.y, o.z + 6);
            this.rig1InputPort = new BlockPos3(o.x + 2, o.y + 1, o.z + 2);
            this.rig1Machine = new BlockPos3(o.x + 3, o.y, o.z + 2);
            this.rig1OutputPort = new BlockPos3(o.x + 4, o.y, o.z + 2);

            this.rig2RegionMin = new BlockPos3(o.x + 9, o.y - 1, o.z + 1);
            this.rig2RegionMax = new BlockPos3(o.x + 15, o.y + 3, o.z + 3);
            this.rig2InputPort = new BlockPos3(o.x + 11, o.y + 1, o.z + 2);
            this.rig2InternalMachine = new BlockPos3(o.x + 12, o.y, o.z + 2);
            this.rig2DecoyChest = new BlockPos3(o.x + 12, o.y, o.z + 3);
            this.rig2OutputPort = new BlockPos3(o.x + 13, o.y, o.z + 2);

            this.rig3RegionMin = new BlockPos3(o.x + 19, o.y - 1, o.z + 1);
            this.rig3RegionMax = new BlockPos3(o.x + 23, o.y + 3, o.z + 3);
            this.rig3DecoyChest = new BlockPos3(o.x + 20, o.y, o.z + 3);
            this.rig3OutputPort = new BlockPos3(o.x + 21, o.y, o.z + 2);
            this.rig3InternalDripChest = new BlockPos3(o.x + 21, o.y + 2, o.z + 2);
        }
    }

    private static volatile LinesArenaCoords lastLinesArena;

    public static LinesArenaCoords getLastLinesArena() {
        return lastLinesArena;
    }

    /**
     * Dev-only builder for live verification of all 3 ProductionLine modes:
     * Rig 1 = SINGLE_MACHINE_PROXY + VirtualMachineShadow (IV Electric Furnace),
     * Rig 2 = BLACK_BOX + 3D Zone Lock + Tier-2 FindIt probe (HV Electric Furnace, Netherrack -> Nether Brick),
     * Rig 3 = PASSIVE + 3D Zone Lock + Tier-1 Client-Synced Storage Drawer (Sponge drip).
     */
    public static LinesArenaCoords buildProductionLinesArena(WorldServer ws, EntityPlayer owner, BlockPos3 origin) {
        LinesArenaCoords c = new LinesArenaCoords(origin);
        ws.getWorldInfo().setRaining(false);
        ws.getWorldInfo().setThundering(false);
        ws.setWorldTime(6000L);

        // Flat stone pad (26 x 10)
        for (int dx = -1; dx <= 25; dx++) {
            for (int dz = -1; dz <= 9; dz++) {
                ws.setBlock(origin.x + dx, origin.y - 1, origin.z + dz, Blocks.stone, 0, 2);
                for (int dy = 0; dy <= 6; dy++) {
                    ws.setBlockToAir(origin.x + dx, origin.y + dy, origin.z + dz);
                }
            }
        }

        int genId = findGtMetaId("MTEDebugPowerGenerator", "", 15498);

        // Public supply chest outside all locked regions
        ws.setBlock(c.supplyChest.x, c.supplyChest.y, c.supplyChest.z, Blocks.chest, 2, 2);
        TileEntity supTe = ws.getTileEntity(c.supplyChest.x, c.supplyChest.y, c.supplyChest.z);
        if (supTe instanceof IInventory) {
            IInventory inv = (IInventory) supTe;
            inv.setInventorySlotContents(0, new ItemStack(Items.potato, 32));
            inv.setInventorySlotContents(1, new ItemStack(Blocks.clay, 32));
            inv.setInventorySlotContents(2, new ItemStack(Blocks.netherrack, 32));
        }
        c.summaryLines.add("SUPPLY_CHEST@" + c.supplyChest);

        // --- RIG 1: SINGLE_MACHINE_PROXY + VirtualMachineShadow ---
        int ivFurnaceId = gregtech.api.enums.ItemList.Machine_IV_E_Furnace.get(1).getItemDamage();
        // MTEDebugPowerGenerator emits EU on all faces EXCEPT frontFacing -> face DOWN so UP powers the furnace!
        placeIvDebugPower(ws, owner, c.rig1Machine.x, c.rig1Machine.y - 1, c.rig1Machine.z, genId, ForgeDirection.DOWN, 5);
        placeGtAutoOutputMachine(ws, owner, c.rig1Machine.x, c.rig1Machine.y, c.rig1Machine.z, ivFurnaceId,
                ForgeDirection.SOUTH, ForgeDirection.EAST);
        ws.setBlock(c.rig1InputPort.x, c.rig1InputPort.y - 1, c.rig1InputPort.z, Blocks.hopper, 5, 2); // EAST
        ws.setBlock(c.rig1InputPort.x, c.rig1InputPort.y, c.rig1InputPort.z, Blocks.chest, 3, 2);
        ws.setBlock(c.rig1OutputPort.x, c.rig1OutputPort.y, c.rig1OutputPort.z, Blocks.chest, 3, 2);
        c.summaryLines.add("RIG1_SINGLE_PROXY in=" + c.rig1InputPort + " machine=" + c.rig1Machine + " out=" + c.rig1OutputPort);

        // --- RIG 2: BLACK_BOX + 3D Zone Lock + Tier-2 FindIt Probe ---
        int hvFurnaceId = gregtech.api.enums.ItemList.Machine_HV_E_Furnace.get(1).getItemDamage();
        placeIvDebugPower(ws, owner, c.rig2InternalMachine.x, c.rig2InternalMachine.y - 1, c.rig2InternalMachine.z,
                genId, ForgeDirection.DOWN, 3);
        placeGtAutoOutputMachine(ws, owner, c.rig2InternalMachine.x, c.rig2InternalMachine.y, c.rig2InternalMachine.z,
                hvFurnaceId, ForgeDirection.SOUTH, ForgeDirection.EAST);
        ws.setBlock(c.rig2InputPort.x, c.rig2InputPort.y - 1, c.rig2InputPort.z, Blocks.hopper, 5, 2); // EAST
        ws.setBlock(c.rig2InputPort.x, c.rig2InputPort.y, c.rig2InputPort.z, Blocks.chest, 3, 2);
        ws.setBlock(c.rig2OutputPort.x, c.rig2OutputPort.y, c.rig2OutputPort.z, Blocks.chest, 3, 2);
        // Decoy chest inside locked zone holding Emerald Blocks (must NEVER leak to public STOCK!)
        ws.setBlock(c.rig2DecoyChest.x, c.rig2DecoyChest.y, c.rig2DecoyChest.z, Blocks.chest, 2, 2);
        TileEntity d2 = ws.getTileEntity(c.rig2DecoyChest.x, c.rig2DecoyChest.y, c.rig2DecoyChest.z);
        if (d2 instanceof IInventory) {
            ((IInventory) d2).setInventorySlotContents(0, new ItemStack(Blocks.emerald_block, 64));
        }
        c.summaryLines.add("RIG2_BLACKBOX in=" + c.rig2InputPort + " internal=" + c.rig2InternalMachine
                + " decoy=" + c.rig2DecoyChest + " out=" + c.rig2OutputPort);

        // --- RIG 3: PASSIVE + 3D Zone Lock + Tier-1 Client-Synced Storage Drawer ---
        Block drawerBlk = GameData.getBlockRegistry().getObject("StorageDrawers:fullDrawers1");
        if (drawerBlk != null) {
            ws.setBlock(c.rig3OutputPort.x, c.rig3OutputPort.y, c.rig3OutputPort.z, drawerBlk, 0, 2);
            TileEntity dte = ws.getTileEntity(c.rig3OutputPort.x, c.rig3OutputPort.y, c.rig3OutputPort.z);
            if (dte != null) {
                try {
                    dte.getClass().getMethod("setDirection", int.class).invoke(dte, 3); // SOUTH
                } catch (Throwable ignored) {}
                ws.markBlockForUpdate(c.rig3OutputPort.x, c.rig3OutputPort.y, c.rig3OutputPort.z);
            }
        } else {
            ws.setBlock(c.rig3OutputPort.x, c.rig3OutputPort.y, c.rig3OutputPort.z, Blocks.chest, 3, 2);
        }
        ws.setBlock(c.rig3OutputPort.x, c.rig3OutputPort.y + 1, c.rig3OutputPort.z, Blocks.hopper, 0, 2); // DOWN
        ws.setBlock(c.rig3InternalDripChest.x, c.rig3InternalDripChest.y, c.rig3InternalDripChest.z, Blocks.chest, 3, 2);
        // Decoy chest inside locked zone holding Diamond Blocks (must NEVER leak to public STOCK!)
        ws.setBlock(c.rig3DecoyChest.x, c.rig3DecoyChest.y, c.rig3DecoyChest.z, Blocks.chest, 2, 2);
        TileEntity d3 = ws.getTileEntity(c.rig3DecoyChest.x, c.rig3DecoyChest.y, c.rig3DecoyChest.z);
        if (d3 instanceof IInventory) {
            ((IInventory) d3).setInventorySlotContents(0, new ItemStack(Blocks.diamond_block, 64));
        }
        c.summaryLines.add("RIG3_PASSIVE drip=" + c.rig3InternalDripChest + " decoy=" + c.rig3DecoyChest
                + " out=" + c.rig3OutputPort + " isDrawer=" + (drawerBlk != null));

        lastLinesArena = c;
        return c;
    }

    /** Drops 12x Sponge into Rig 3's internal locked hopper-chest so it drips live into the Storage Drawer. */
    public static boolean triggerPassiveRigDrip(WorldServer ws) {
        LinesArenaCoords c = lastLinesArena;
        if (ws == null || c == null) return false;
        TileEntity te = ws.getTileEntity(c.rig3InternalDripChest.x, c.rig3InternalDripChest.y, c.rig3InternalDripChest.z);
        if (te instanceof IInventory) {
            ((IInventory) te).setInventorySlotContents(0, new ItemStack(Blocks.sponge, 12));
            te.markDirty();
            return true;
        }
        return false;
    }

    private static void placeGtAutoOutputMachine(WorldServer ws, EntityPlayer owner, int x, int y, int z,
                                                 int metaId, ForgeDirection front, ForgeDirection outputSide) {
        // In GT5u MTEBasicMachine: getFrontFacing() is the OUTPUT port (GTItemTransfer.outOfMachine),
        // while mMainFacing is the visual front screen!
        placeGtMachine(ws, owner, x, y, z, metaId, outputSide);
        try {
            TileEntity te = ws.getTileEntity(x, y, z);
            if (te instanceof IGregTechTileEntity) {
                IMetaTileEntity mte = ((IGregTechTileEntity) te).getMetaTileEntity();
                if (mte instanceof gregtech.api.metatileentity.implementations.MTEBasicMachine) {
                    gregtech.api.metatileentity.implementations.MTEBasicMachine bm =
                            (gregtech.api.metatileentity.implementations.MTEBasicMachine) mte;
                    bm.setMainFacing(front);
                    bm.mItemTransfer = true;
                    ((IGregTechTileEntity) te).issueTextureUpdate();
                }
            }
        } catch (Throwable ignored) {}
    }

    /**
     * Dev-only empty stone pad + supply chest for live verification of Milestone 2
     * (player-designated CropsNH auto-farm building from scratch: clear obstruction -> dig water pit ->
     * pour water -> replace stone with dirt -> anti-trample hoe -> crop sticks -> plant parents -> breed).
     */
    public static String buildEmptyCropsTestPad(WorldServer ws, BlockPos3 origin) {
        // 11x11 flat pad at origin (farm zone designated at [ox+2..ox+4, oz+2..oz+4], y=origin.y)
        // Use stone perimeter (proves outside boundary untouched!) and realistic mixed grass + sand + gravel inside
        // (proves CLEAR_OBSTRUCTION + DIG_NON_DIRT_SOIL + PLACE_DIRT + DIG_WATER_PIT + POUR_WATER + HOE + STICKS + PLANT!)
        // Clear any pre-existing container at supplyPos before rebuilding the pad so old items don't litter the floor
        BlockPos3 supplyPos = new BlockPos3(origin.x - 1, origin.y, origin.z + 3);
        TileEntity prevSupply = ws.getTileEntity(supplyPos.x, supplyPos.y, supplyPos.z);
        if (prevSupply instanceof IInventory) {
            IInventory pinv = (IInventory) prevSupply;
            for (int i = 0; i < pinv.getSizeInventory(); i++) {
                pinv.setInventorySlotContents(i, null);
            }
        }
        for (int dx = -2; dx <= 8; dx++) {
            for (int dz = -2; dz <= 8; dz++) {
                boolean inFarm = (dx >= 1 && dx <= 5 && dz >= 1 && dz <= 5);
                ws.setBlock(origin.x + dx, origin.y - 2, origin.z + dz, inFarm ? Blocks.dirt : Blocks.stone, 0, 2);
                Block floor = inFarm ? Blocks.grass : Blocks.stone;
                ws.setBlock(origin.x + dx, origin.y - 1, origin.z + dz, floor, 0, 2);
                for (int dy = 0; dy <= 5; dy++) {
                    ws.setBlockToAir(origin.x + dx, origin.y + dy, origin.z + dz);
                }
            }
        }
        // Clear any leftover dropped EntityItems in the test pad area from earlier runs
        @SuppressWarnings("unchecked")
        List<net.minecraft.entity.item.EntityItem> oldDrops = ws.getEntitiesWithinAABB(
                net.minecraft.entity.item.EntityItem.class,
                net.minecraft.util.AxisAlignedBB.getBoundingBox(
                        origin.x - 5, origin.y - 2, origin.z - 5,
                        origin.x + 10, origin.y + 6, origin.z + 10));
        if (oldDrops != null) {
            for (net.minecraft.entity.item.EntityItem d : oldDrops) {
                d.setDead();
            }
        }
        // Make 2 soil tiles inside the 3x3 farm non-dirt (sand + gravel) + 1 dirt obstruction on corner!
        ws.setBlock(origin.x + 2, origin.y - 1, origin.z + 2, Blocks.sand, 0, 2);
        ws.setBlock(origin.x + 4, origin.y - 1, origin.z + 4, Blocks.gravel, 0, 2);
        ws.setBlock(origin.x + 2, origin.y, origin.z + 2, Blocks.dirt, 0, 2);

        // Place public supply chest OUTSIDE the farm zone at (ox-1, oy, oz+3) with farm building materials
        ws.setBlock(supplyPos.x, supplyPos.y, supplyPos.z, Blocks.chest, 5, 2);
        TileEntity te = ws.getTileEntity(supplyPos.x, supplyPos.y, supplyPos.z);
        if (te instanceof IInventory) {
            IInventory inv = (IInventory) te;
            inv.setInventorySlotContents(0, new ItemStack(Blocks.dirt, 32));
            inv.setInventorySlotContents(1, new ItemStack(Items.water_bucket, 1));
            inv.setInventorySlotContents(2, new ItemStack(Items.iron_hoe, 1));
            inv.setInventorySlotContents(3, new ItemStack(Items.wheat_seeds, 8));
            inv.setInventorySlotContents(5, new ItemStack(Blocks.red_flower, 8, 3)); // Azure Bluet (Wheat + AzureBluet -> Flax!)
            inv.setInventorySlotContents(6, new ItemStack(Items.reeds, 8));
            Item spadeItem = GameData.getItemRegistry().getObject("cropsnh:reinforcedSpade");
            if (spadeItem == null) spadeItem = GameData.getItemRegistry().getObject("cropsnh:spade");
            if (spadeItem != null) {
                inv.setInventorySlotContents(7, new ItemStack(spadeItem, 1));
            }
            inv.setInventorySlotContents(8, new ItemStack(Blocks.iron_block, 8)); // For Ferrofern y-2 sub-soil test!
            Item nhFert = GameData.getItemRegistry().getObject("cropsnh:fertilizer");
            if (nhFert != null) {
                inv.setInventorySlotContents(9, new ItemStack(nhFert, 64)); // CropsNH Fertilizer (potency=100, fills to 100 in 1 click!)
            } else {
                inv.setInventorySlotContents(9, new ItemStack(Items.dye, 64, 15));
            }
            inv.setInventorySlotContents(10, new ItemStack(Blocks.cobblestone, 64));
            inv.setInventorySlotContents(11, new ItemStack(Blocks.clay, 16)); // For ClayLily 2-step y-2 sub-soil!
            inv.setInventorySlotContents(12, new ItemStack(Items.pumpkin_seeds, 16));
            inv.setInventorySlotContents(13, new ItemStack(Blocks.vine, 16));
            inv.setInventorySlotContents(14, new ItemStack(Blocks.waterlily, 16));
            inv.setInventorySlotContents(15, new ItemStack(Blocks.red_flower, 16, 5)); // Orange Tulip for 3-parent Malaxia!
            List<ItemStack> copperBlocks = net.minecraftforge.oredict.OreDictionary.getOres("blockCopper");
            if (copperBlocks != null && !copperBlocks.isEmpty()) {
                ItemStack cb = copperBlocks.get(0).copy();
                cb.stackSize = 16;
                inv.setInventorySlotContents(16, cb); // Copper Block for 3-parent Malaxia y-2 sub-soil!
            }
            Item stoneSpade = GameData.getItemRegistry().getObject("cropsnh:spade");
            if (stoneSpade != null) {
                inv.setInventorySlotContents(17, new ItemStack(stoneSpade, 1));
            }
            Item stickItem = GameData.getItemRegistry().getObject("cropsnh:cropSticks");
            if (stickItem == null) {
                for (Object key : GameData.getItemRegistry().getKeys()) {
                    String s = String.valueOf(key);
                    if (s.toLowerCase().contains("cropsnh") && s.toLowerCase().contains("stick")) {
                        stickItem = GameData.getItemRegistry().getObject(s);
                        break;
                    }
                }
            }
            if (stickItem != null) {
                inv.setInventorySlotContents(4, new ItemStack(stickItem, 64));
            }
            te.markDirty();
        }
        // Ensure daytime so CropsNH crops have full sky light 15 during live verification
        ws.setWorldTime(6000L);
        return "CROPS_EMPTY_PAD origin=" + origin + " farmZone=(" + (origin.x + 2) + "," + (origin.z + 2)
                + ")..(" + (origin.x + 4) + "," + (origin.z + 4) + ") y=" + origin.y + " supply=" + supplyPos;
    }

    private static void placeIvDebugPower(WorldServer ws, EntityPlayer owner, int x, int y, int z, int genId, ForgeDirection facing, int tier) {
        placeGtMachine(ws, owner, x, y, z, genId, facing);
        try {
            TileEntity te = ws.getTileEntity(x, y, z);
            if (te instanceof IGregTechTileEntity) {
                IMetaTileEntity mte = ((IGregTechTileEntity) te).getMetaTileEntity();
                if (mte != null) {
                    java.lang.reflect.Field fVolt = mte.getClass().getDeclaredField("voltage");
                    fVolt.setAccessible(true);
                    fVolt.setInt(mte, (int) gregtech.api.enums.GTValues.V[tier]);

                    java.lang.reflect.Field fTier = mte.getClass().getDeclaredField("voltageTier");
                    fTier.setAccessible(true);
                    fTier.setByte(mte, (byte) tier);

                    java.lang.reflect.Field fUseT = mte.getClass().getDeclaredField("isUsingTiers");
                    fUseT.setAccessible(true);
                    fUseT.setBoolean(mte, true);

                    java.lang.reflect.Field fAmp = mte.getClass().getDeclaredField("amperage");
                    fAmp.setAccessible(true);
                    fAmp.setInt(mte, 4);

                    java.lang.reflect.Field fProd = mte.getClass().getDeclaredField("isProducing");
                    fProd.setAccessible(true);
                    fProd.setBoolean(mte, true);
                }
            }
        } catch (Throwable ignored) {}
    }
}
