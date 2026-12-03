package com.gtnhrts.dev;

import com.gtnhrts.GtnhRtsMod;
import com.gtnhrts.baritone.api.BlockPos3;
import gregtech.api.enums.ItemList;
import gregtech.api.enums.Materials;
import gregtech.api.enums.OrePrefixes;
import gregtech.api.interfaces.metatileentity.IMetaTileEntity;
import gregtech.api.interfaces.tileentity.IGregTechTileEntity;
import gregtech.api.metatileentity.implementations.MTEHatchMaintenance;
import gregtech.api.metatileentity.implementations.MTEMultiBlockBase;
import gregtech.api.util.GTOreDictUnificator;
import gregtech.common.tileentities.machines.multi.MTECleanroom;
import net.minecraft.block.Block;
import net.minecraft.entity.player.EntityPlayer;
import net.minecraft.init.Blocks;
import net.minecraft.init.Items;
import net.minecraft.item.Item;
import net.minecraft.item.ItemDoor;
import net.minecraft.item.ItemStack;
import net.minecraft.tileentity.TileEntity;
import net.minecraft.tileentity.TileEntityChest;
import net.minecraft.world.WorldServer;
import net.minecraftforge.common.DimensionManager;
import net.minecraftforge.fluids.Fluid;
import net.minecraftforge.fluids.FluidRegistry;
import net.minecraftforge.fluids.FluidStack;
import net.minecraftforge.fluids.IFluidContainerItem;
import net.minecraftforge.oredict.OreDictionary;

import java.util.ArrayList;
import java.util.List;

/**
 * Full HV-and-below GTNH 2.9.0 End-to-End benchmark workshop targeting {@link ItemList#Circuit_Elite} (IV Mainframe / IV主机).
 *
 * <p>Strict rules enforced:
 * <ul>
 *   <li>Only HV-and-below machines &amp; multiblocks are placed (EBF with Kanthal coils + HV energy hatches,
 *       Large Chemical Reactor with HV hatches, Cleanroom housing Cleanroom HV machines, and HV singleblocks).</li>
 *   <li>Starting chests contain ONLY raw base metals, raw minerals/dusts/gems/wood/sand, and raw natural Water/Oil cells.</li>
 *   <li>ZERO pre-made alloys (no Electrum, Red Alloy, Blue Alloy, Soldering Alloy, Annealed Copper, Gallium Arsenide, Steel, Bronze).</li>
 *   <li>ZERO pre-made tools (Hammer, Wrench, File, Wire Cutter, Screwdriver, etc. must be self-crafted).</li>
 *   <li>ZERO pre-made fluids inside machines or hatches (Oxygen, Chlorine, Hydrogen, Sulfuric Acid, Iron III Chloride,
 *       Ethylene, Polyethylene, Molten Soldering Alloy, Distilled Water, etc. must all be synthesized from scratch!).</li>
 * </ul>
 */
public final class GtE2EScenario {
    public static final class SetupResult {
        public final boolean ready;
        public final ItemStack targetStack;
        public final List<BlockPos3> chestPositions;
        public final List<BlockPos3> poweredPositions;
        public final List<BlockPos3> multiblockControllers;
        public final BlockPos3 cleanroomPos;
        public final String description;

        SetupResult(boolean ready, ItemStack targetStack, List<BlockPos3> chestPositions,
                    List<BlockPos3> poweredPositions, List<BlockPos3> multiblockControllers,
                    BlockPos3 cleanroomPos, String description) {
            this.ready = ready;
            this.targetStack = targetStack;
            this.chestPositions = chestPositions;
            this.poweredPositions = poweredPositions;
            this.multiblockControllers = multiblockControllers;
            this.cleanroomPos = cleanroomPos;
            this.description = description;
        }
    }

    private GtE2EScenario() {}

    public static SetupResult setupIvMainframeWorkshop(WorldServer ws, EntityPlayer owner, int baseX, int baseY, int baseZ) {
        try {
            ItemStack mainframe = ItemList.Circuit_Elite.get(1);
            if (mainframe == null) return null;

            // Keep automated benchmark environment stable (Peaceful, clear noon weather, no random Infernal Mobs or rain explosions)
            ws.difficultySetting = net.minecraft.world.EnumDifficulty.PEACEFUL;
            ws.getGameRules().setOrCreateGameRule("doMobSpawning", "false");
            ws.getGameRules().setOrCreateGameRule("keepInventory", "true");
            ws.getGameRules().setOrCreateGameRule("doDaylightCycle", "false");
            ws.setWorldTime(6000L);
            ws.getWorldInfo().setRaining(false);
            ws.getWorldInfo().setThundering(false);
            ws.getWorldInfo().setRainTime(100000);
            for (Object eObj : new ArrayList<>(ws.loadedEntityList)) {
                if (eObj instanceof net.minecraft.entity.monster.IMob || eObj instanceof net.minecraft.entity.monster.EntitySlime) {
                    ((net.minecraft.entity.Entity) eObj).setDead();
                }
            }

            // Clear a generous 34x10x30 flat stone workshop pad for parallel multi-bay HV machines & multiblocks
            for (int dx = -17; dx <= 16; dx++) {
                for (int dz = -15; dz <= 14; dz++) {
                    ws.setBlock(baseX + dx, baseY - 1, baseZ + dz, Blocks.stone);
                    for (int dy = 0; dy <= 9; dy++) {
                        ws.setBlockToAir(baseX + dx, baseY + dy, baseZ + dz);
                    }
                }
            }

            List<BlockPos3> powered = new ArrayList<>();
            List<BlockPos3> controllers = new ArrayList<>();
            List<BlockPos3> chests = new ArrayList<>();

            // 1. Place 4 Raw Base Material Chests + 2 Empty Buffer Chests right in front of the player
            BlockPos3 chestMetals = new BlockPos3(baseX + 2, baseY, baseZ - 2);
            BlockPos3 chestMinerals = new BlockPos3(baseX + 2, baseY, baseZ);
            BlockPos3 chestRawLiquids = new BlockPos3(baseX + 2, baseY, baseZ + 2);
            BlockPos3 chestExtraRaw = new BlockPos3(baseX + 2, baseY, baseZ + 6);
            BlockPos3 chestEmptyBuffer = new BlockPos3(baseX + 2, baseY, baseZ - 6);
            BlockPos3 chestEmptyBuffer2 = new BlockPos3(baseX + 2, baseY, baseZ - 8);
            chests.add(chestMetals);
            chests.add(chestMinerals);
            chests.add(chestRawLiquids);
            chests.add(chestExtraRaw);
            chests.add(chestEmptyBuffer);
            chests.add(chestEmptyBuffer2);

            ws.setBlock(chestMetals.x, chestMetals.y, chestMetals.z, Blocks.chest);
            ws.setBlock(chestMinerals.x, chestMinerals.y, chestMinerals.z, Blocks.chest);
            ws.setBlock(chestRawLiquids.x, chestRawLiquids.y, chestRawLiquids.z, Blocks.chest);
            ws.setBlock(chestExtraRaw.x, chestExtraRaw.y, chestExtraRaw.z, Blocks.chest);
            ws.setBlock(chestEmptyBuffer.x, chestEmptyBuffer.y, chestEmptyBuffer.z, Blocks.chest);
            ws.setBlock(chestEmptyBuffer2.x, chestEmptyBuffer2.y, chestEmptyBuffer2.z, Blocks.chest);

            populateRawMetalsChest((TileEntityChest) ws.getTileEntity(chestMetals.x, chestMetals.y, chestMetals.z));
            populateRawMineralsChest((TileEntityChest) ws.getTileEntity(chestMinerals.x, chestMinerals.y, chestMinerals.z));
            populateRawLiquidsChest((TileEntityChest) ws.getTileEntity(chestRawLiquids.x, chestRawLiquids.y, chestRawLiquids.z));
            populateExtraRawAndBufferChest((TileEntityChest) ws.getTileEntity(chestExtraRaw.x, chestExtraRaw.y, chestExtraRaw.z));

            // Tinkers' Construct Crafting Station directly adjacent to chestEmptyBuffer (NEI auto-fill + side-chest!),
            // a Stone-Age Fluid Trash Can (ExtraUtilities:trashcan:1) for byproduct Hydrogen cell recycling, & Furnace
            placeTinkersCraftingStation(ws, baseX + 2, baseY, baseZ - 5);
            Block fluidTrash = cpw.mods.fml.common.registry.GameData.getBlockRegistry().getObject("ExtraUtilities:trashcan");
            if (fluidTrash != null) {
                ws.setBlock(baseX + 2, baseY, baseZ - 4, fluidTrash, 1, 3);
            }
            ws.setBlock(baseX + 2, baseY, baseZ + 4, Blocks.furnace);

            // 2. Build 2x Electric Blast Furnaces (Kanthal Coils 2701K + 2x HV Energy Hatch each) for true multiblock parallelism!
            BlockPos3 ebfCtrl1 = buildEbf(ws, owner, baseX - 6, baseY, baseZ - 6, powered);
            if (ebfCtrl1 != null) controllers.add(ebfCtrl1);
            BlockPos3 ebfCtrl2 = buildEbf(ws, owner, baseX - 12, baseY, baseZ - 6, powered);
            if (ebfCtrl2 != null) controllers.add(ebfCtrl2);

            // 3. Build 2x Large Chemical Reactors (HV Energy Hatch + 3x Input Hatch + 3x Output Hatch each) for parallel chemistry!
            BlockPos3 lcrCtrl1 = buildLcr(ws, owner, baseX - 6, baseY, baseZ + 6, powered);
            if (lcrCtrl1 != null) controllers.add(lcrCtrl1);
            BlockPos3 lcrCtrl2 = buildLcr(ws, owner, baseX - 12, baseY, baseZ + 6, powered);
            if (lcrCtrl2 != null) controllers.add(lcrCtrl2);

            // 4. Build Cleanroom (9x5x9, interior 7x3x7) centered at (baseX + 9, baseY, baseZ)
            BlockPos3 cleanroomCtrl = buildCleanroomWithMachines(ws, owner, baseX + 9, baseY, baseZ, powered);
            if (cleanroomCtrl != null) controllers.add(cleanroomCtrl);

            // 5. Place High-Parallelism Outdoor HV Singleblock Machine Bays (4x Electrolyzer, 3x Distillery, 2x Chemical Bath, 2x Outdoor Assembler, etc.)
            //    plus flush floor-embedded HV World Accelerators (TE mode) beneath slow machines so tests run rapidly with zero idle waiting!
            ItemList[] northRow = {
                    ItemList.Machine_HV_Bender,
                    ItemList.Machine_HV_Bender,
                    ItemList.Machine_HV_Bender,
                    ItemList.Machine_HV_Wiremill,
                    ItemList.Machine_HV_Wiremill,
                    ItemList.Machine_HV_AlloySmelter,
                    ItemList.Machine_HV_AlloySmelter,
                    ItemList.Machine_HV_Lathe,
                    ItemList.Machine_HV_Lathe,
                    ItemList.Machine_HV_Extruder,
                    ItemList.Machine_HV_Electrolyzer,
                    ItemList.Machine_HV_Electrolyzer,
                    ItemList.Machine_HV_Electrolyzer,
                    ItemList.Machine_HV_Electrolyzer,
                    ItemList.Machine_HV_Centrifuge,
                    ItemList.Machine_HV_FluidExtractor,
                    ItemList.Machine_HV_FluidExtractor,
                    ItemList.Machine_HV_FluidSolidifier,
                    ItemList.Machine_HV_ChemicalReactor,
                    ItemList.Machine_HV_ChemicalReactor
            };
            for (int i = 0; i < northRow.length; i++) {
                BlockPos3 p = new BlockPos3(baseX - 8 + i, baseY, baseZ - 11);
                if (placeGtMachine(ws, owner, p, northRow[i].get(1))) {
                    powered.add(p);
                    if (northRow[i] == ItemList.Machine_HV_Electrolyzer
                            || northRow[i] == ItemList.Machine_HV_Centrifuge
                            || northRow[i] == ItemList.Machine_HV_FluidExtractor) {
                        placeFloorHvAccelerator(ws, owner, new BlockPos3(p.x, baseY - 1, p.z), powered);
                    }
                }
            }

            ItemList[] southRow = {
                    ItemList.Machine_HV_Macerator,
                    ItemList.Machine_HV_Macerator,
                    ItemList.Machine_HV_Mixer,
                    ItemList.Machine_HV_Mixer,
                    ItemList.Machine_HV_Compressor,
                    ItemList.Machine_HV_Compressor,
                    ItemList.Machine_HV_Distillery,
                    ItemList.Machine_HV_Distillery,
                    ItemList.Machine_HV_Distillery,
                    ItemList.Machine_HV_ChemicalBath,
                    ItemList.Machine_HV_ChemicalBath,
                    ItemList.Machine_HV_Assembler,
                    ItemList.Machine_HV_Assembler,
                    ItemList.Machine_HV_Press,
                    ItemList.Machine_HV_Hammer,
                    ItemList.Machine_HV_E_Furnace,
                    ItemList.Machine_HV_Brewery,
                    ItemList.Machine_HV_Fermenter,
                    ItemList.Machine_HV_FluidHeater,
                    ItemList.Machine_HV_Autoclave,
                    ItemList.Machine_HV_Polarizer,
                    ItemList.Machine_HV_Extractor,
                    ItemList.Machine_HV_Canner,
                    ItemList.Machine_HV_Sifter
            };
            for (int i = 0; i < southRow.length; i++) {
                BlockPos3 p = new BlockPos3(baseX - 10 + i, baseY, baseZ + 11);
                if (placeGtMachine(ws, owner, p, southRow[i].get(1))) {
                    powered.add(p);
                    if (southRow[i] == ItemList.Machine_HV_Distillery
                            || southRow[i] == ItemList.Machine_HV_ChemicalBath
                            || southRow[i] == ItemList.Machine_HV_Assembler
                            || southRow[i] == ItemList.Machine_HV_FluidHeater) {
                        placeFloorHvAccelerator(ws, owner, new BlockPos3(p.x, baseY - 1, p.z), powered);
                    }
                }
            }

            // Place flush floor-embedded HV World Accelerators right beneath the EBF controllers (0 obstruction!)
            if (ebfCtrl1 != null) placeFloorHvAccelerator(ws, owner, new BlockPos3(ebfCtrl1.x, baseY - 1, ebfCtrl1.z), powered);
            if (ebfCtrl2 != null) placeFloorHvAccelerator(ws, owner, new BlockPos3(ebfCtrl2.x, baseY - 1, ebfCtrl2.z), powered);

            // Force immediate structure check & maintenance repair on all multiblocks
            validateAndRepairMultiblocks(ws, controllers);
            topUpEnergyAndCleanroom(powered, cleanroomCtrl);

            return new SetupResult(
                    true, mainframe, chests, powered, controllers, cleanroomCtrl,
                    "Parallel HV Workshop + 2x EBF(Kanthal) + 2x LCR + Cleanroom + TiC Crafting Station -> " + mainframe.getDisplayName());
        } catch (Throwable t) {
            GtnhRtsMod.LOG.error("[E2E] Failed to build HV IV Mainframe workshop", t);
            return null;
        }
    }

    /**
     * Builds a 3x4x3 Electric Blast Furnace with Kanthal coils (2701K), 2x HV Energy Hatches,
     * Input/Output Buses, Input/Output Fluid Hatches, Maintenance Hatch, and HV Muffler Hatch.
     */
    static BlockPos3 buildEbf(WorldServer ws, EntityPlayer owner, int cx, int baseY, int cz, List<BlockPos3> powered) {
        ItemStack heatCasing = ItemList.Casing_HeatProof.get(1);
        ItemStack kanthalCoil = ItemList.Casing_Coil_Kanthal.get(1);

        // Layer y=baseY (bottom 3x3) and y=baseY+3 (top 3x3)
        for (int dx = -1; dx <= 1; dx++) {
            for (int dz = -1; dz <= 1; dz++) {
                placeSimpleBlock(ws, cx + dx, baseY, cz + dz, heatCasing);
                placeSimpleBlock(ws, cx + dx, baseY + 3, cz + dz, heatCasing);
            }
        }
        // Layers y=baseY+1 & baseY+2: Kanthal coils ring with hollow center
        for (int dy = 1; dy <= 2; dy++) {
            for (int dx = -1; dx <= 1; dx++) {
                for (int dz = -1; dz <= 1; dz++) {
                    if (dx == 0 && dz == 0) {
                        ws.setBlockToAir(cx + dx, baseY + dy, cz + dz);
                    } else {
                        placeSimpleBlock(ws, cx + dx, baseY + dy, cz + dz, kanthalCoil);
                    }
                }
            }
        }

        // Controller on front-east face (cx+1, baseY, cz) facing +X (side 5)
        BlockPos3 ctrlPos = new BlockPos3(cx + 1, baseY, cz);
        placeGtMachineWithFacing(ws, owner, ctrlPos, ItemList.Machine_Multi_BlastFurnace.get(1), (byte) 5);

        // Ground-level hatches (all reachable from flat floor around the EBF!)
        placeGtMachine(ws, owner, new BlockPos3(cx + 1, baseY, cz - 1), ItemList.Hatch_Input_Bus_HV.get(1));
        placeGtMachine(ws, owner, new BlockPos3(cx + 1, baseY, cz + 1), ItemList.Hatch_Output_Bus_HV.get(1));
        placeGtMachine(ws, owner, new BlockPos3(cx, baseY, cz + 1), ItemList.Hatch_Input_HV.get(1));
        placeGtMachine(ws, owner, new BlockPos3(cx, baseY, cz - 1), ItemList.Hatch_Output_HV.get(1));

        BlockPos3 e1 = new BlockPos3(cx - 1, baseY, cz - 1);
        BlockPos3 e2 = new BlockPos3(cx - 1, baseY, cz + 1);
        if (placeGtMachine(ws, owner, e1, ItemList.Hatch_Energy_HV.get(1))) powered.add(e1);
        if (placeGtMachine(ws, owner, e2, ItemList.Hatch_Energy_HV.get(1))) powered.add(e2);

        placeRepairedMaintenanceHatch(ws, owner, new BlockPos3(cx - 1, baseY, cz));
        placeGtMachineWithFacing(ws, owner, new BlockPos3(cx, baseY + 3, cz), ItemList.Hatch_Muffler_HV.get(1), (byte) 1);
        return ctrlPos;
    }

    /**
     * Builds a 3x3x3 Large Chemical Reactor with 3x HV Input Hatches, 3x HV Output Hatches,
     * Input/Output Buses, HV Energy Hatch, Maintenance Hatch, PTFE Pipe center, and Cupronickel Coil.
     */
    static BlockPos3 buildLcr(WorldServer ws, EntityPlayer owner, int cx, int baseY, int cz, List<BlockPos3> powered) {
        ItemStack inert = ItemList.Casing_Chemically_Inert.get(1);
        ItemStack ptfePipe = ItemList.Casing_Pipe_Polytetrafluoroethylene.get(1);
        ItemStack coil = ItemList.Casing_Coil_Cupronickel.get(1);

        for (int dy = 0; dy <= 2; dy++) {
            for (int dx = -1; dx <= 1; dx++) {
                for (int dz = -1; dz <= 1; dz++) {
                    placeSimpleBlock(ws, cx + dx, baseY + dy, cz + dz, inert);
                }
            }
        }
        // Center PTFE pipe at (cx, baseY+1, cz) + adjacent Cupronickel coil at (cx, baseY, cz)
        placeSimpleBlock(ws, cx, baseY + 1, cz, ptfePipe);
        placeSimpleBlock(ws, cx, baseY, cz, coil);

        // Controller on east middle (cx+1, baseY+1, cz) facing +X (side 5)
        BlockPos3 ctrlPos = new BlockPos3(cx + 1, baseY + 1, cz);
        placeGtMachineWithFacing(ws, owner, ctrlPos, ItemList.Machine_Multi_LargeChemicalReactor.get(1), (byte) 5);

        // Input/Output Buses & 3x Input Hatches & 3x Output Hatches on ground/eye level
        placeGtMachine(ws, owner, new BlockPos3(cx + 1, baseY, cz - 1), ItemList.Hatch_Input_Bus_HV.get(1));
        placeGtMachine(ws, owner, new BlockPos3(cx + 1, baseY, cz + 1), ItemList.Hatch_Output_Bus_HV.get(1));
        placeGtMachine(ws, owner, new BlockPos3(cx + 1, baseY, cz), ItemList.Hatch_Input_HV.get(1));
        placeGtMachine(ws, owner, new BlockPos3(cx, baseY, cz - 1), ItemList.Hatch_Input_HV.get(1));
        placeGtMachine(ws, owner, new BlockPos3(cx - 1, baseY, cz - 1), ItemList.Hatch_Input_HV.get(1));

        placeGtMachine(ws, owner, new BlockPos3(cx, baseY, cz + 1), ItemList.Hatch_Output_HV.get(1));
        placeGtMachine(ws, owner, new BlockPos3(cx - 1, baseY, cz + 1), ItemList.Hatch_Output_HV.get(1));
        placeGtMachine(ws, owner, new BlockPos3(cx - 1, baseY + 1, cz + 1), ItemList.Hatch_Output_HV.get(1));

        BlockPos3 eh = new BlockPos3(cx - 1, baseY, cz);
        if (placeGtMachine(ws, owner, eh, ItemList.Hatch_Energy_HV.get(1))) powered.add(eh);
        placeRepairedMaintenanceHatch(ws, owner, new BlockPos3(cx - 1, baseY + 1, cz));
        return ctrlPos;
    }

    /**
     * Builds a 9x5x9 Cleanroom using MTECleanroom's native Plascrete/Filter casing construction,
     * with a wooden door on the West wall facing the player, HV Energy &amp; Maintenance hatches,
     * and HV Cleanroom machines (Circuit Assembler, Laser Engraver, Cutter, Assembler) inside.
     */
    static BlockPos3 buildCleanroomWithMachines(WorldServer ws, EntityPlayer owner,
                                                        int cx, int baseY, int cz, List<BlockPos3> powered) {
        // Place Cleanroom controller at ceiling center (cx, baseY + 4, cz) facing WEST (side 4; MTECleanroom requires horizontal facing!)
        BlockPos3 ctrlPos = new BlockPos3(cx, baseY + 4, cz);
        if (!placeGtMachineWithFacing(ws, owner, ctrlPos, ItemList.Machine_Multi_Cleanroom.get(1), (byte) 4)) {
            return null;
        }
        // Build 9x5x9 Cleanroom (x: cx-4..cx+4, z: cz-4..cz+4, y: baseY-1..baseY+4)
        ItemStack plascrete = ItemList.Block_Plascrete.get(1);
        Block filterBlock = gregtech.api.GregTechAPI.sBlockCasings3;
        int filterMeta = 11;

        for (int dx = -4; dx <= 4; dx++) {
            for (int dz = -4; dz <= 4; dz++) {
                // Floor at y = baseY - 1: solid Plascrete
                placeSimpleBlock(ws, cx + dx, baseY - 1, cz + dz, plascrete);
                // Ceiling at y = baseY + 4: border Plascrete, interior Filter Machine Casings (except controller at 0,0)
                if (dx == 0 && dz == 0) continue;
                boolean border = Math.abs(dx) == 4 || Math.abs(dz) == 4;
                if (border) {
                    placeSimpleBlock(ws, cx + dx, baseY + 4, cz + dz, plascrete);
                } else if (filterBlock != null) {
                    ws.setBlock(cx + dx, baseY + 4, cz + dz, filterBlock, filterMeta, 3);
                } else {
                    placeSimpleBlock(ws, cx + dx, baseY + 4, cz + dz, plascrete);
                }
            }
        }
        // Walls at y = baseY..baseY + 3
        for (int dy = 0; dy <= 3; dy++) {
            for (int d = -4; d <= 4; d++) {
                placeSimpleBlock(ws, cx - 4, baseY + dy, cz + d, plascrete);
                placeSimpleBlock(ws, cx + 4, baseY + dy, cz + d, plascrete);
                placeSimpleBlock(ws, cx + d, baseY + dy, cz - 4, plascrete);
                placeSimpleBlock(ws, cx + d, baseY + dy, cz + 4, plascrete);
            }
        }

        // Canonical GTNH Cleanroom entrance in West wall (cx - 4, baseY..baseY+1, cz): ExtraUtils Ethereal Glass (valid in Cleanroom allowedBlocks & passable by players!)
        Block etherealGlass = (Block) Block.blockRegistry.getObject("ExtraUtilities:etherealglass");
        if (etherealGlass != null) {
            ws.setBlock(cx - 4, baseY, cz, etherealGlass, 0, 3);
            ws.setBlock(cx - 4, baseY + 1, cz, etherealGlass, 0, 3);
        } else {
            Block ic2Door = (Block) Block.blockRegistry.getObject("IC2:blockDoorAlloy");
            ws.setBlockToAir(cx - 4, baseY, cz);
            ws.setBlockToAir(cx - 4, baseY + 1, cz);
            ItemDoor.placeDoorBlock(ws, cx - 4, baseY, cz, 0, ic2Door != null ? ic2Door : Blocks.wooden_door);
        }

        // Cleanroom HV Energy Hatch & Maintenance Hatch in North wall
        BlockPos3 crEnergy = new BlockPos3(cx, baseY, cz - 4);
        if (placeGtMachine(ws, owner, crEnergy, ItemList.Hatch_Energy_HV.get(1))) powered.add(crEnergy);
        placeRepairedMaintenanceHatch(ws, owner, new BlockPos3(cx + 1, baseY, cz - 4));

        // Cleanroom-dependent HV machines inside the Cleanroom (2x Cutter & 2x Assembler for parallel Cleanroom production!)
        ItemList[] cleanEast = {
                ItemList.Machine_HV_CircuitAssembler,
                ItemList.Machine_HV_LaserEngraver,
                ItemList.Machine_HV_Cutter,
                ItemList.Machine_HV_Cutter,
                ItemList.Machine_HV_Assembler
        };
        for (int i = 0; i < cleanEast.length; i++) {
            BlockPos3 mp = new BlockPos3(cx + 2, baseY, cz - 2 + i);
            if (placeGtMachine(ws, owner, mp, cleanEast[i].get(1))) {
                powered.add(mp);
            }
        }
        ItemList[] cleanSouth = {
                ItemList.Machine_HV_Assembler,
                ItemList.Machine_HV_ChemicalReactor
        };
        for (int i = 0; i < cleanSouth.length; i++) {
            BlockPos3 mp = new BlockPos3(cx - 1 + i, baseY, cz + 2);
            if (placeGtMachine(ws, owner, mp, cleanSouth[i].get(1))) {
                powered.add(mp);
            }
        }
        return ctrlPos;
    }

    /** Places Tinkers' Construct Crafting Station (falls back to Vanilla Crafting Table only if TConstruct absent). */
    static void placeTinkersCraftingStation(WorldServer ws, int x, int y, int z) {
        try {
            Class<?> tt = Class.forName("tconstruct.tools.TinkerTools");
            Block csBlock = (Block) tt.getField("craftingStationWood").get(null);
            if (csBlock != null) {
                ws.setBlock(x, y, z, csBlock, 0, 3);
                GtnhRtsMod.LOG.info("[E2E] Placed Tinkers' Construct Crafting Station @({}, {}, {})", x, y, z);
                return;
            }
        } catch (Throwable t) {
            GtnhRtsMod.LOG.warn("[E2E] TConstruct Crafting Station unavailable, falling back to Workbench: {}", t.getMessage());
        }
        ws.setBlock(x, y, z, Blocks.crafting_table);
    }

    private static void populateRawMetalsChest(TileEntityChest chest) {
        if (chest == null) return;
        int slot = 0;
        slot = put(chest, slot, GTOreDictUnificator.get(OrePrefixes.ingot, Materials.Copper, 64));
        slot = put(chest, slot, GTOreDictUnificator.get(OrePrefixes.ingot, Materials.Copper, 64));
        slot = put(chest, slot, GTOreDictUnificator.get(OrePrefixes.ingot, Materials.Copper, 64));
        slot = put(chest, slot, GTOreDictUnificator.get(OrePrefixes.ingot, Materials.Copper, 64));
        slot = put(chest, slot, GTOreDictUnificator.get(OrePrefixes.ingot, Materials.Tin, 64));
        slot = put(chest, slot, GTOreDictUnificator.get(OrePrefixes.ingot, Materials.Tin, 64));
        slot = put(chest, slot, GTOreDictUnificator.get(OrePrefixes.ingot, Materials.Tin, 64));
        slot = put(chest, slot, GTOreDictUnificator.get(OrePrefixes.ingot, Materials.Iron, 64));
        slot = put(chest, slot, GTOreDictUnificator.get(OrePrefixes.ingot, Materials.Iron, 64));
        slot = put(chest, slot, GTOreDictUnificator.get(OrePrefixes.ingot, Materials.Lead, 64));
        slot = put(chest, slot, GTOreDictUnificator.get(OrePrefixes.ingot, Materials.Antimony, 32));
        slot = put(chest, slot, GTOreDictUnificator.get(OrePrefixes.ingot, Materials.Gold, 32));
        slot = put(chest, slot, GTOreDictUnificator.get(OrePrefixes.ingot, Materials.Silver, 32));
        // Raw Aluminium Dust (must be smelted in EBF!) & Silicon Dust (must be smelted into Boule in EBF!)
        slot = put(chest, slot, GTOreDictUnificator.get(OrePrefixes.dust, Materials.Aluminium, 64));
        slot = put(chest, slot, GTOreDictUnificator.get(OrePrefixes.dust, Materials.Aluminium, 64));
        slot = put(chest, slot, GTOreDictUnificator.get(OrePrefixes.dust, Materials.Silicon, 64));
        slot = put(chest, slot, GTOreDictUnificator.get(OrePrefixes.dust, Materials.Silicon, 64));
        slot = put(chest, slot, GTOreDictUnificator.get(OrePrefixes.dust, Materials.Gallium, 32));
        slot = put(chest, slot, GTOreDictUnificator.get(OrePrefixes.dust, Materials.Arsenic, 32));
        slot = put(chest, slot, GTOreDictUnificator.get(OrePrefixes.ingot, Materials.Nickel, 32));
        slot = put(chest, slot, GTOreDictUnificator.get(OrePrefixes.ingot, Materials.Tantalum, 32));
        slot = put(chest, slot, GTOreDictUnificator.get(OrePrefixes.ingot, Materials.Cobalt, 16));
        slot = put(chest, slot, GTOreDictUnificator.get(OrePrefixes.ingot, Materials.Zinc, 32));
        slot = put(chest, slot, GTOreDictUnificator.get(OrePrefixes.dust, Materials.Platinum, 16));
        slot = put(chest, slot, GTOreDictUnificator.get(OrePrefixes.dust, Materials.Chrome, 16));
        slot = put(chest, slot, GTOreDictUnificator.get(OrePrefixes.dust, Materials.Manganese, 16));
        chest.markDirty();
    }

    private static void populateRawMineralsChest(TileEntityChest chest) {
        if (chest == null) return;
        int slot = 0;
        slot = put(chest, slot, new ItemStack(Items.redstone, 64));
        slot = put(chest, slot, new ItemStack(Items.redstone, 64));
        slot = put(chest, slot, firstOre("dustElectrotine", 64));
        slot = put(chest, slot, GTOreDictUnificator.get(OrePrefixes.dust, Materials.Sulfur, 64));
        slot = put(chest, slot, GTOreDictUnificator.get(OrePrefixes.dust, Materials.Sulfur, 64));
        slot = put(chest, slot, GTOreDictUnificator.get(OrePrefixes.dust, Materials.Salt, 64));
        slot = put(chest, slot, GTOreDictUnificator.get(OrePrefixes.dust, Materials.Salt, 64));
        slot = put(chest, slot, new ItemStack(Items.coal, 64));
        slot = put(chest, slot, new ItemStack(Items.coal, 64));
        slot = put(chest, slot, new ItemStack(Blocks.log, 64, 0));
        slot = put(chest, slot, new ItemStack(Blocks.sand, 64));
        slot = put(chest, slot, new ItemStack(Items.emerald, 32));
        slot = put(chest, slot, GTOreDictUnificator.get(OrePrefixes.gem, Materials.Sapphire, 64));
        slot = put(chest, slot, GTOreDictUnificator.get(OrePrefixes.gem, Materials.GreenSapphire, 64));
        slot = put(chest, slot, GTOreDictUnificator.get(OrePrefixes.gem, Materials.Ruby, 64));
        slot = put(chest, slot, new ItemStack(Items.diamond, 18));
        slot = put(chest, slot, new ItemStack(Items.quartz, 32));
        slot = put(chest, slot, new ItemStack(Items.reeds, 64));
        slot = put(chest, slot, GTOreDictUnificator.get(OrePrefixes.dust, Materials.RubberRaw, 64));
        slot = put(chest, slot, new ItemStack(Items.glowstone_dust, 32));
        slot = put(chest, slot, new ItemStack(Items.dye, 32, 4)); // Lapis Lazuli
        slot = put(chest, slot, new ItemStack(Items.clay_ball, 32));
        slot = put(chest, slot, GTOreDictUnificator.get(OrePrefixes.dust, Materials.SiliconDioxide, 64));
        slot = put(chest, slot, GTOreDictUnificator.get(OrePrefixes.dust, Materials.Carbon, 64));
        // Raw Sticky Resin from Rubber Trees (needed for Resistors / Glue; ZERO alloys or processed chemicals!)
        Item stickyResin = (Item) Item.itemRegistry.getObject("IC2:itemHarz");
        if (stickyResin != null) {
            slot = put(chest, slot, new ItemStack(stickyResin, 64, 0));
        }
        chest.markDirty();
    }

    private static void populateExtraRawAndBufferChest(TileEntityChest chest) {
        if (chest == null) return;
        int slot = 0;
        // Extra raw Salt Dust (needed to electrolyze Chlorine + Sodium for 32x Poly-Si Boule & Iron III Chloride)
        slot = put(chest, slot, GTOreDictUnificator.get(OrePrefixes.dust, Materials.Salt, 64));
        slot = put(chest, slot, GTOreDictUnificator.get(OrePrefixes.dust, Materials.Salt, 64));
        slot = put(chest, slot, GTOreDictUnificator.get(OrePrefixes.dust, Materials.Salt, 64));
        slot = put(chest, slot, GTOreDictUnificator.get(OrePrefixes.dust, Materials.Salt, 64));
        slot = put(chest, slot, GTOreDictUnificator.get(OrePrefixes.dust, Materials.Salt, 64));
        slot = put(chest, slot, GTOreDictUnificator.get(OrePrefixes.dust, Materials.Salt, 64));
        slot = put(chest, slot, GTOreDictUnificator.get(OrePrefixes.ingot, Materials.Zinc, 64));
        slot = put(chest, slot, GTOreDictUnificator.get(OrePrefixes.dust, Materials.SiliconDioxide, 64));
        slot = put(chest, slot, GTOreDictUnificator.get(OrePrefixes.dust, Materials.SiliconDioxide, 64));
        slot = put(chest, slot, new ItemStack(Items.reeds, 64));
        slot = put(chest, slot, new ItemStack(Items.reeds, 64));
        slot = put(chest, slot, new ItemStack(Blocks.log, 64, 0));
        slot = put(chest, slot, GTOreDictUnificator.get(OrePrefixes.ingot, Materials.Tin, 64));
        slot = put(chest, slot, GTOreDictUnificator.get(OrePrefixes.ingot, Materials.Tin, 64));
        slot = put(chest, slot, GTOreDictUnificator.get(OrePrefixes.ingot, Materials.Tin, 64));
        slot = put(chest, slot, GTOreDictUnificator.get(OrePrefixes.ingot, Materials.Iron, 64));
        // Leave remaining 12 slots empty as a buffer chest for StorageDepositAction!
        chest.markDirty();
    }

    private static void populateRawLiquidsChest(TileEntityChest chest) {
        if (chest == null) return;
        int slot = 0;
        // ONLY raw natural fluids: Water & Crude Oil (NO processed chemicals, NO Soldering Alloy, NO Polyethylene, NO Oxygen!)
        slot = put(chest, slot, makeFilledUniversalCell(FluidRegistry.WATER, 1000, 64));
        slot = put(chest, slot, makeFilledUniversalCell(FluidRegistry.WATER, 1000, 64));
        slot = put(chest, slot, makeFilledUniversalCell(FluidRegistry.WATER, 1000, 64));
        slot = put(chest, slot, makeFilledUniversalCell(FluidRegistry.WATER, 1000, 64));
        slot = put(chest, slot, makeFilledUniversalCell(FluidRegistry.getFluid("oil"), 1000, 64));
        slot = put(chest, slot, makeFilledUniversalCell(FluidRegistry.getFluid("oil"), 1000, 64));
        Fluid heavyOil = FluidRegistry.getFluid("oil_heavy");
        if (heavyOil != null) {
            slot = put(chest, slot, makeFilledUniversalCell(heavyOil, 1000, 64));
        }
        chest.markDirty();
    }

    static ItemStack makeFilledUniversalCell(Fluid fluid, int amountMb, int count) {
        if (fluid == null) return null;
        ItemStack ufcStack = ItemList.Cell_Universal_Fluid.get(1);
        if (ufcStack != null && ufcStack.getItem() instanceof IFluidContainerItem) {
            ((IFluidContainerItem) ufcStack.getItem()).fill(ufcStack, new FluidStack(fluid, amountMb), true);
            ufcStack.stackSize = count;
            return ufcStack;
        }
        Item ufc = (Item) Item.itemRegistry.getObject("IC2:itemFluidCell");
        if (ufc instanceof IFluidContainerItem) {
            ItemStack st = new ItemStack(ufc, 1, 0);
            ((IFluidContainerItem) ufc).fill(st, new FluidStack(fluid, amountMb), true);
            st.stackSize = count;
            return st;
        }
        return null;
    }

    static ItemStack firstOre(String oreName, int count) {
        List<ItemStack> ores = OreDictionary.getOres(oreName);
        if (ores != null && !ores.isEmpty()) {
            ItemStack copy = ores.get(0).copy();
            copy.stackSize = count;
            return copy;
        }
        return null;
    }

    private static int put(TileEntityChest chest, int slot, ItemStack stack) {
        if (stack == null || stack.getItem() == null || slot >= chest.getSizeInventory()) return slot;
        chest.setInventorySlotContents(slot, stack);
        return slot + 1;
    }

    private static void placeSimpleBlock(WorldServer ws, int x, int y, int z, ItemStack stack) {
        if (stack == null || stack.getItem() == null) return;
        Block b = Block.getBlockFromItem(stack.getItem());
        if (b != null) {
            ws.setBlock(x, y, z, b, stack.getItemDamage(), 3);
        }
    }

    static boolean placeGtMachine(WorldServer ws, EntityPlayer owner, BlockPos3 pos, ItemStack machineStack) {
        return placeGtMachineWithFacing(ws, owner, pos, machineStack, (byte) -1);
    }

    static boolean placeGtMachineWithFacing(WorldServer ws, EntityPlayer owner, BlockPos3 pos,
                                                    ItemStack machineStack, byte frontFacing) {
        if (machineStack == null || machineStack.getItem() == null) return false;
        ws.setBlockToAir(pos.x, pos.y, pos.z);
        boolean tempSupport = false;
        if (ws.isAirBlock(pos.x, pos.y - 1, pos.z)) {
            ws.setBlock(pos.x, pos.y - 1, pos.z, Blocks.stone);
            tempSupport = true;
        }
        machineStack.getItem().onItemUse(machineStack.copy(), owner, ws, pos.x, pos.y - 1, pos.z, 1, 0.5F, 1.0F, 0.5F);
        if (tempSupport) {
            ws.setBlockToAir(pos.x, pos.y - 1, pos.z);
        }
        TileEntity te = ws.getTileEntity(pos.x, pos.y, pos.z);
        if (!(te instanceof IGregTechTileEntity)) return false;
        IGregTechTileEntity gte = (IGregTechTileEntity) te;
        gte.setOwnerName(owner.getCommandSenderName());
        gte.setOwnerUuid(owner.getUniqueID());
        if (frontFacing >= 0) {
            gte.setFrontFacing(net.minecraftforge.common.util.ForgeDirection.getOrientation(frontFacing));
        }
        gte.increaseStoredEnergyUnits(gte.getEUCapacity(), true);
        return true;
    }

    /** Places an HV World Accelerator in TileEntity mode (mMode=1) flush in the floor/adjacent to accelerate slow test machines. */
    private static void placeFloorHvAccelerator(WorldServer ws, EntityPlayer owner, BlockPos3 pos, List<BlockPos3> powered) {
        try {
            ItemStack acc = ItemList.AcceleratorHV.get(1);
            if (acc == null) return;
            if (placeGtMachine(ws, owner, pos, acc)) {
                TileEntity te = ws.getTileEntity(pos.x, pos.y, pos.z);
                if (te instanceof IGregTechTileEntity) {
                    IMetaTileEntity mte = ((IGregTechTileEntity) te).getMetaTileEntity();
                    if (mte != null) {
                        java.lang.reflect.Field fMode = mte.getClass().getDeclaredField("mMode");
                        fMode.setAccessible(true);
                        fMode.setByte(mte, (byte) 1); // TileEntity mode (accelerates adjacent GT machines!)
                    }
                }
                powered.add(pos);
            }
        } catch (Throwable ignored) {}
    }

    private static void placeRepairedMaintenanceHatch(WorldServer ws, EntityPlayer owner, BlockPos3 pos) {
        if (placeGtMachine(ws, owner, pos, ItemList.Hatch_Maintenance.get(1))) {
            TileEntity te = ws.getTileEntity(pos.x, pos.y, pos.z);
            if (te instanceof IGregTechTileEntity) {
                IMetaTileEntity mte = ((IGregTechTileEntity) te).getMetaTileEntity();
                if (mte instanceof MTEHatchMaintenance) {
                    MTEHatchMaintenance mh = (MTEHatchMaintenance) mte;
                    mh.mWrench = true;
                    mh.mScrewdriver = true;
                    mh.mSoftMallet = true;
                    mh.mHardHammer = true;
                    mh.mSolderingTool = true;
                    mh.mCrowbar = true;
                }
            }
        }
    }

    /**
     * Re-discovers an existing workshop saved in a checkpoint world (for fast resume-mode debugging).
     * Never spawns new items; only recovers chests, powered machines, multiblock controllers, cleanroom,
     * and returns any items trapped inside mid-flight machines back to buffer chests so resumed jobs start clean.
     */
    public static SetupResult rediscoverExistingWorkshop(WorldServer ws, int baseX, int baseY, int baseZ) {
        try {
            ItemStack mainframe = ItemList.Circuit_Elite.get(1);
            if (mainframe == null || ws == null) return null;

            List<BlockPos3> chests = new ArrayList<>();
            List<BlockPos3> powered = new ArrayList<>();
            List<BlockPos3> controllers = new ArrayList<>();
            List<TileEntityChest> chestTiles = new ArrayList<>();
            BlockPos3 cleanroom = null;

            for (int dx = -28; dx <= 28; dx++) {
                for (int dz = -28; dz <= 28; dz++) {
                    for (int dy = -3; dy <= 12; dy++) {
                        int x = baseX + dx;
                        int y = baseY + dy;
                        int z = baseZ + dz;
                        TileEntity te = ws.getTileEntity(x, y, z);
                        if (te == null) continue;
                        BlockPos3 p = new BlockPos3(x, y, z);
                        if (te instanceof TileEntityChest) {
                            chests.add(p);
                            chestTiles.add((TileEntityChest) te);
                        } else if (te instanceof IGregTechTileEntity) {
                            IGregTechTileEntity gte = (IGregTechTileEntity) te;
                            powered.add(p);
                            IMetaTileEntity mte = gte.getMetaTileEntity();
                            if (mte instanceof MTEMultiBlockBase) {
                                controllers.add(p);
                                if (mte instanceof MTECleanroom) {
                                    cleanroom = p;
                                }
                            }
                        }
                    }
                }
            }

            validateAndRepairMultiblocks(ws, controllers);
            String desc = "Resumed clean checkpoint workshop (chests=" + chests.size()
                    + ", powered=" + powered.size() + ", multiblocks=" + controllers.size() + ")";
            GtnhRtsMod.LOG.info("[E2E] {}", desc);
            return new SetupResult(!chests.isEmpty() && !powered.isEmpty(), mainframe, chests, powered, controllers, cleanroom, desc);
        } catch (Throwable t) {
            GtnhRtsMod.LOG.error("[E2E] Failed to rediscover checkpoint workshop", t);
            return null;
        }
    }

    public static void validateAndRepairMultiblocks(WorldServer ws, List<BlockPos3> controllers) {
        if (ws == null || controllers == null) return;
        for (BlockPos3 p : controllers) {
            TileEntity te = ws.getTileEntity(p.x, p.y, p.z);
            if (te instanceof IGregTechTileEntity) {
                IGregTechTileEntity gte = (IGregTechTileEntity) te;
                IMetaTileEntity mte = gte.getMetaTileEntity();
                if (mte instanceof MTEMultiBlockBase) {
                    MTEMultiBlockBase mb = (MTEMultiBlockBase) mte;
                    mb.fixAllIssues();
                    mb.checkStructure(true, gte);
                    if (mb instanceof MTECleanroom) {
                        mb.mEfficiency = 10000;
                        if (!mb.mMachine) {
                            List<gregtech.api.structure.error.StructureError> errs = new ArrayList<>();
                            ((MTECleanroom) mb).checkMachine(gte, null, errs);
                            GtnhRtsMod.LOG.warn("[E2E] Cleanroom check errors ({}): {}", errs.size(), errs);
                        }
                    }
                    GtnhRtsMod.LOG.info("[E2E] Multiblock {} @{} formed={} efficiency={}",
                            mb.getLocalName(), p, mb.mMachine, mb.mEfficiency);
                }
            }
        }
    }

    public static void topUpEnergyAndCleanroom(List<BlockPos3> poweredPositions, BlockPos3 cleanroomPos) {
        topUpEnergyAndCleanroom(poweredPositions, cleanroomPos, true);
    }

    public static void topUpEnergyAndCleanroom(List<BlockPos3> poweredPositions, BlockPos3 cleanroomPos, boolean maintainEnvironment) {
        try {
            WorldServer ws = DimensionManager.getWorld(0);
            if (ws == null) return;
            if (maintainEnvironment) {
                if (ws.isRaining() || ws.isThundering()) {
                    ws.getWorldInfo().setRaining(false);
                    ws.getWorldInfo().setThundering(false);
                }
                for (Object pObj : ws.playerEntities) {
                    if (pObj instanceof net.minecraft.entity.player.EntityPlayerMP) {
                        net.minecraft.entity.player.EntityPlayerMP mp = (net.minecraft.entity.player.EntityPlayerMP) pObj;
                        if (mp.isBurning()) mp.extinguish();
                        if (mp.getHealth() < mp.getMaxHealth()) mp.setHealth(mp.getMaxHealth());
                        if (mp.getFoodStats().getFoodLevel() < 18) mp.getFoodStats().addStats(20, 20.0F);
                    }
                }
            }
            if (poweredPositions != null) {
                for (BlockPos3 p : poweredPositions) {
                    TileEntity te = ws.getTileEntity(p.x, p.y, p.z);
                    if (te instanceof IGregTechTileEntity) {
                        IGregTechTileEntity gte = (IGregTechTileEntity) te;
                        gte.increaseStoredEnergyUnits(gte.getEUCapacity(), true);
                    }
                }
            }
            if (cleanroomPos != null) {
                TileEntity cte = ws.getTileEntity(cleanroomPos.x, cleanroomPos.y, cleanroomPos.z);
                if (cte instanceof IGregTechTileEntity) {
                    IMetaTileEntity mte = ((IGregTechTileEntity) cte).getMetaTileEntity();
                    if (mte instanceof MTECleanroom) {
                        MTECleanroom cr = (MTECleanroom) mte;
                        cr.fixAllIssues();
                        if (cr.mMachine && cr.mEfficiency < 10000) {
                            cr.mEfficiency = 10000;
                        }
                    }
                }
            }
        } catch (Throwable ignored) {}
    }
}
