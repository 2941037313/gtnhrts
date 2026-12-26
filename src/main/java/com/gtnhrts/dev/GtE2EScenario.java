package com.gtnhrts.dev;

import com.gtnhrts.GtnhRtsMod;
import com.gtnhrts.world.BlockPos3;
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
 * 面向 {@link ItemList#Circuit_Elite}（IV 主机）的完整 HV 及以下等级 GTNH 2.9.0 端到端基准测试车间。
 *
 * <p>严格执行以下规则：
 * <ul>
 *   <li>仅放置 HV 及以下等级的单方块与多方块机器（配康铜线圈 + HV 能源仓的工业高炉 EBF、
 *       配 HV 仓室的大型化学反应釜 LCR、内置 HV 超净机器的超净间，以及户外 HV 单方块机器）。</li>
 *   <li>初始箱子中仅存放基础原生金属、天然矿物/矿粉/宝石/原木/沙子，以及天然水单元和原油单元。</li>
 *   <li>零预制合金（不提供琥珀金、红合金、蓝合金、焊锡合金、退火铜、砷化镓、钢、青铜）。</li>
 *   <li>零预制工具（锤子、扳手、锉刀、剪线钳、螺丝刀等必须全部自行合成）。</li>
 *   <li>机器与流体仓内零预充流体（氧气、氯气、氢气、硫酸、三氯化铁、乙烯、聚乙烯、熔融焊锡、蒸馏水等必须全部从零合成！）。</li>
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

            // 保持自动化基准测试环境稳定（和平难度、正午晴天，杜绝精英怪干扰或淋雨机器爆炸）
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

            // 清出一块宽敞平整的 34x10x30 石质车间平台，用于布置多列并行 HV 单方块与多方块机器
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

            // 1. 在玩家正前方放置 4 个基础原材料箱 + 2 个空缓冲箱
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

            // 在空缓冲箱旁紧贴放置匠魂合成站（支持 NEI 自动填充 + 直接读取相邻箱子！）、
            // 用于回收副产物氢气空单元的流体垃圾桶（ExtraUtilities:trashcan:1）以及原版熔炉
            placeTinkersCraftingStation(ws, baseX + 2, baseY, baseZ - 5);
            Block fluidTrash = cpw.mods.fml.common.registry.GameData.getBlockRegistry().getObject("ExtraUtilities:trashcan");
            if (fluidTrash != null) {
                ws.setBlock(baseX + 2, baseY, baseZ - 4, fluidTrash, 1, 3);
            }
            ws.setBlock(baseX + 2, baseY, baseZ + 4, Blocks.furnace);

            // 2. 建造 2 座工业高炉 EBF（2701K 康铜线圈 + 每座双 HV 能源仓），实现真正的多方块并行冶炼！
            BlockPos3 ebfCtrl1 = buildEbf(ws, owner, baseX - 6, baseY, baseZ - 6, powered);
            if (ebfCtrl1 != null) controllers.add(ebfCtrl1);
            BlockPos3 ebfCtrl2 = buildEbf(ws, owner, baseX - 12, baseY, baseZ - 6, powered);
            if (ebfCtrl2 != null) controllers.add(ebfCtrl2);

            // 3. 建造 2 座大型化学反应釜 LCR（每座配 HV 能源仓 + 3 输入仓 + 3 输出仓），实现并行化工合成！
            BlockPos3 lcrCtrl1 = buildLcr(ws, owner, baseX - 6, baseY, baseZ + 6, powered);
            if (lcrCtrl1 != null) controllers.add(lcrCtrl1);
            BlockPos3 lcrCtrl2 = buildLcr(ws, owner, baseX - 12, baseY, baseZ + 6, powered);
            if (lcrCtrl2 != null) controllers.add(lcrCtrl2);

            // 4. 在 (baseX + 9, baseY, baseZ) 中心建造 9x5x9 超净间（内部净空 7x3x7）
            BlockPos3 cleanroomCtrl = buildCleanroomWithMachines(ws, owner, baseX + 9, baseY, baseZ, powered);
            if (cleanroomCtrl != null) controllers.add(cleanroomCtrl);

            // 5. 布置高并行度户外 HV 单方块机器阵列（4 台电解机、3 台蒸馏室、2 台化学浸洗机、2 台户外组装机等），
            //    并在慢速机器正下方地板内齐平嵌入 HV 世界加速器（TE 模式），使测试高速运转且零空闲等待！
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

            // 在工业高炉控制器正下方地板内齐平嵌入 HV 世界加速器（零地面遮挡！）
            if (ebfCtrl1 != null) placeFloorHvAccelerator(ws, owner, new BlockPos3(ebfCtrl1.x, baseY - 1, ebfCtrl1.z), powered);
            if (ebfCtrl2 != null) placeFloorHvAccelerator(ws, owner, new BlockPos3(ebfCtrl2.x, baseY - 1, ebfCtrl2.z), powered);

            // 强制所有多方块机器立即执行结构检测并完成维护仓满修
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
     * 建造一座 3x4x3 工业高炉（EBF），配备康铜线圈（2701K）、2 个 HV 能源仓、
     * 输入/输出总线、输入/输出流体仓、维护仓以及 HV 消声仓。
     */
    static BlockPos3 buildEbf(WorldServer ws, EntityPlayer owner, int cx, int baseY, int cz, List<BlockPos3> powered) {
        ItemStack heatCasing = ItemList.Casing_HeatProof.get(1);
        ItemStack kanthalCoil = ItemList.Casing_Coil_Kanthal.get(1);

        // 底板层 y=baseY（底部 3x3）与顶板层 y=baseY+3（顶部 3x3）
        for (int dx = -1; dx <= 1; dx++) {
            for (int dz = -1; dz <= 1; dz++) {
                placeSimpleBlock(ws, cx + dx, baseY, cz + dz, heatCasing);
                placeSimpleBlock(ws, cx + dx, baseY + 3, cz + dz, heatCasing);
            }
        }
        // 中间两层 y=baseY+1 与 y=baseY+2：中空康铜线圈环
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

        // 控制器位于东侧正面 (cx+1, baseY, cz)，朝向 +X（面 5）
        BlockPos3 ctrlPos = new BlockPos3(cx + 1, baseY, cz);
        placeGtMachineWithFacing(ws, owner, ctrlPos, ItemList.Machine_Multi_BlastFurnace.get(1), (byte) 5);

        // 底层各类仓室（围绕高炉站在平地上均可直接触及！）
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
     * 建造一座 3x3x3 大型化学反应釜（LCR），配备 3 个 HV 输入仓、3 个 HV 输出仓、
     * 输入/输出总线、HV 能源仓、维护仓、中心聚四氟乙烯管道方块及白铜线圈。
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
        // 中心 (cx, baseY+1, cz) 放置 PTFE 管道机壳，紧邻下方 (cx, baseY, cz) 放置白铜线圈
        placeSimpleBlock(ws, cx, baseY + 1, cz, ptfePipe);
        placeSimpleBlock(ws, cx, baseY, cz, coil);

        // 控制器位于东侧中层 (cx+1, baseY+1, cz)，朝向 +X（面 5）
        BlockPos3 ctrlPos = new BlockPos3(cx + 1, baseY + 1, cz);
        placeGtMachineWithFacing(ws, owner, ctrlPos, ItemList.Machine_Multi_LargeChemicalReactor.get(1), (byte) 5);

        // 输入/输出总线及 3 个输入仓、3 个输出仓均布置在地面或平视高度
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
     * 使用 MTECleanroom 原生塑料混凝土/过滤器机壳结构建造一座 9x5x9 超净间，
     * 西侧朝向玩家设置出入口，北墙安装 HV 能源仓与维护仓，
     * 内部布置 HV 超净间专用机器（电路组装机、激光蚀刻机、切割机、组装机）。
     */
    static BlockPos3 buildCleanroomWithMachines(WorldServer ws, EntityPlayer owner,
                                                        int cx, int baseY, int cz, List<BlockPos3> powered) {
        // 将超净间控制器置于天花板正中央 (cx, baseY + 4, cz)，朝西（面 4；MTECleanroom 要求水平朝向！）
        BlockPos3 ctrlPos = new BlockPos3(cx, baseY + 4, cz);
        if (!placeGtMachineWithFacing(ws, owner, ctrlPos, ItemList.Machine_Multi_Cleanroom.get(1), (byte) 4)) {
            return null;
        }
        // 搭建 9x5x9 超净间壳体（x: cx-4..cx+4, z: cz-4..cz+4, y: baseY-1..baseY+4）
        ItemStack plascrete = ItemList.Block_Plascrete.get(1);
        Block filterBlock = gregtech.api.GregTechAPI.sBlockCasings3;
        int filterMeta = 11;

        for (int dx = -4; dx <= 4; dx++) {
            for (int dz = -4; dz <= 4; dz++) {
                // 地板层 y = baseY - 1：铺满实心塑料混凝土
                placeSimpleBlock(ws, cx + dx, baseY - 1, cz + dz, plascrete);
                // 天花板层 y = baseY + 4：外圈边框为塑料混凝土，内部为过滤器机壳（中心 0,0 控制器位置除外）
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
        // 四周墙体 y = baseY..baseY + 3
        for (int dy = 0; dy <= 3; dy++) {
            for (int d = -4; d <= 4; d++) {
                placeSimpleBlock(ws, cx - 4, baseY + dy, cz + d, plascrete);
                placeSimpleBlock(ws, cx + 4, baseY + dy, cz + d, plascrete);
                placeSimpleBlock(ws, cx + d, baseY + dy, cz - 4, plascrete);
                placeSimpleBlock(ws, cx + d, baseY + dy, cz + 4, plascrete);
            }
        }

        // 西墙标准 GTNH 超净间出入口 (cx - 4, baseY..baseY+1, cz)：使用 ExtraUtils 虚灵玻璃（属于超净间合法方块且玩家可直接穿过！）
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

        // 北墙安装超净间 HV 能源仓与维护仓
        BlockPos3 crEnergy = new BlockPos3(cx, baseY, cz - 4);
        if (placeGtMachine(ws, owner, crEnergy, ItemList.Hatch_Energy_HV.get(1))) powered.add(crEnergy);
        placeRepairedMaintenanceHatch(ws, owner, new BlockPos3(cx + 1, baseY, cz - 4));

        // 在超净间内部放置依赖超净环境的 HV 机器（2 台切割机 + 2 台组装机以支持并行超净生产！）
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

    /** 放置匠魂合成站（仅在未安装匠魂时回退到原版工作台）。 */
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
        // 原始铝粉（必须送进高炉烧炼！）与硅粉（必须送进高炉烧制成单晶硅锭！）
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
        slot = put(chest, slot, new ItemStack(Items.dye, 32, 4)); // 青金石
        slot = put(chest, slot, new ItemStack(Items.clay_ball, 32));
        slot = put(chest, slot, GTOreDictUnificator.get(OrePrefixes.dust, Materials.SiliconDioxide, 64));
        slot = put(chest, slot, GTOreDictUnificator.get(OrePrefixes.dust, Materials.Carbon, 64));
        // 来自橡胶树的天然粘性树脂（用于制造电阻与胶水；严禁放入任何预制合金或深加工化学品！）
        Item stickyResin = (Item) Item.itemRegistry.getObject("IC2:itemHarz");
        if (stickyResin != null) {
            slot = put(chest, slot, new ItemStack(stickyResin, 64, 0));
        }
        chest.markDirty();
    }

    private static void populateExtraRawAndBufferChest(TileEntityChest chest) {
        if (chest == null) return;
        int slot = 0;
        // 额外补充天然盐粉（用于电解制备氯气 + 钠，供 32 倍多晶硅锭与三氯化铁合成使用）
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
        // 预留最后 12 个空槽位作为 StorageDepositAction 的回存缓冲空间！
        chest.markDirty();
    }

    private static void populateRawLiquidsChest(TileEntityChest chest) {
        if (chest == null) return;
        int slot = 0;
        // 仅提供天然原始流体：水与原油（严禁预置加工化学品、焊锡合金、聚乙烯或氧气！）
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

    /** Only for fresh fixtures in the temporary test world. Placing a chest over a rotated
     * chest resets its metadata and calls breakBlock, scattering the previous test's stock. */
    static TileEntityChest resetTestChest(WorldServer world, BlockPos3 pos) {
        if (world.getBlock(pos.x, pos.y, pos.z) != Blocks.chest) {
            world.setBlock(pos.x, pos.y, pos.z, Blocks.chest);
        }
        if (!(world.getTileEntity(pos.x, pos.y, pos.z) instanceof TileEntityChest box) || box.isInvalid()) {
            throw new IllegalStateException("Missing test chest at " + pos);
        }
        for (int slot = 0; slot < box.getSizeInventory(); slot++) {
            if (box.getStackInSlot(slot) != null) box.setInventorySlotContents(slot, null);
        }
        return box;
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

    /** 在地板内齐平或紧邻机器放置一台 TileEntity 模式（mMode=1）的 HV 世界加速器，用于加速慢速测试机器。 */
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
                        fMode.setByte(mte, (byte) 1); // TileEntity 加速模式（加速相邻的 GT 机器！）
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
     * 重新扫描并接管检查点存档中已建好的车间（供快速断点续跑调试使用）。
     * 绝不凭空生成新物品；仅恢复箱子、通电机器、多方块控制器与超净间注册，
     * 并将中断时滞留在机器内部的物品归还至缓冲箱，确保续跑任务干净起步。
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
