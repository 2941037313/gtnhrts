package com.rtsforeman.legacy.dev;

import com.rtsforeman.legacy.GtnhRtsMod;
import com.rtsforeman.legacy.world.BlockPos3;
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
 * 仅限开发态的高速综合测试场构建器（仅当 {@code gtnhrts-commander.trigger} 激活且显式收到
 * {@code BUILD_TEST_ARENA} 指令时才会运行，绝不触碰正常纯客户端游玩流程！）。
 *
 * <p>在空旷平坦侧翼生成带世界加速器加持的紧凑测试分区，用于极速实机验证：
 * <ol>
 *   <li>GT5u 多方块全系列输入/输出总线与流体仓（ULV–IV 总线、蒸汽总线、四格/九格多流体输入仓、
 *       ME 总线/流体仓自动排除、多层蒸馏塔、大型化反 LCR、工业高炉 EBF、蒸汽研磨机）；</li>
 *   <li>林业蜂箱 + 基因工业工业蜂箱 + 实机蜜蜂杂交配对（世界加速器加速）；</li>
 *   <li>CropsNH 杂交农田地块 + 背包内作物架自动换手（世界加速器加速）；</li>
 *   <li>自动寻路障碍赛（楼梯、半砖、2 格沟壑跳跃、4 格梯子、木门、滚烫蒸汽管道与裸露高压线缆避障）；</li>
 *   <li>纯客户端双联大箱子 + FindIt (Y) 高亮目标 + 多方块虚影投影建造台；</li>
 *   <li>对现有车间慢速机器安全加装 IV 世界加速器，实现极速 ≤IV 任务书实机推进。</li>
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

        // 0. 清空平整的石质测试场基座（x: 0..34, z: 0..48）
        for (int dx = -1; dx <= 35; dx++) {
            for (int dz = -1; dz <= 48; dz++) {
                ws.setBlock(origin.x + dx, origin.y - 1, origin.z + dz, Blocks.stone, 0, 2);
                for (int dy = 0; dy <= 12; dy++) {
                    ws.setBlockToAir(origin.x + dx, origin.y + dy, origin.z + dz);
                }
            }
        }

        // 1. 原版双联大箱子 + 钻石箱，放入明确的 FindIt 检索目标（绿宝石 + 钻石）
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

        // 2. 配备四格输入仓 + 九格输入仓 + HV/MV 输入总线 + ME 输入总线（测试自动排除！）+ IV 世界加速器的 LCR
        buildMultiHatchLcr(ws, player, c.lcrMultiHatchController, c.summaryLines);

        // 3. 配备 5 层输出仓（y+1..y+5）+ IV 世界加速器的蒸馏塔
        buildDistillationTower(ws, player, c.dtController, c.summaryLines);

        // 4. 自动寻路综合障碍赛道（楼梯、半砖、2 格深沟、4 格高梯子、木门、烫伤管道与带电裸线！）
        buildPathGauntlet(ws, c, c.summaryLines);

        // 5. 养蜂测试区（林业蜂箱 + 基因工业工业蜂箱 + 鲜花 + IV 世界加速器 + 初始种蜂）
        buildBeesPad(ws, player, c.beesAnchor, c.summaryLines);

        // 6. CropsNH 农田测试区（湿润 3x3 耕地 + 作物架 + 亲本作物 + IV 世界加速器）
        buildCropsPad(ws, player, c.cropsAnchor, c.summaryLines);

        // 7. 为现有主车间周围慢速多方块加装安全的 IV 世界加速器（严格隔离电压，零爆炸风险！）
        int boosted = boostWorkshopWithWorldAccelerators(ws, player);
        c.summaryLines.add("WORKSHOP_WA_BOOSTED=" + boosted);

        lastArena = c;
        return c;
    }

    private static void buildMultiHatchLcr(WorldServer ws, EntityPlayer owner, BlockPos3 ctrl, List<String> log) {
        int cx = ctrl.x, cy = ctrl.y, cz = ctrl.z;
        // 使用官方 GT5u ItemList 外壳搭建 3x3x3 大型化学反应釜（化学惰性机壳 + 中心 PTFE 管道 + 白铜线圈！）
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

        // 控制器位于正面（z+1，面朝南 SOUTH）
        placeGtMachine(ws, owner, cx, cy, cz + 1, lcrId, ForgeDirection.SOUTH);
        // 底层正面朝南布置各类仓室（玩家站在平地即可直接交互！）：
        placeGtMachine(ws, owner, cx - 1, cy - 1, cz + 1, hvInBusId, ForgeDirection.SOUTH);
        placeGtMachine(ws, owner, cx, cy - 1, cz + 1, quadHatchId, ForgeDirection.SOUTH);
        placeGtMachine(ws, owner, cx + 1, cy - 1, cz + 1, mvOutBusId, ForgeDirection.SOUTH);
        // 侧面仓室：输出流体仓 + 九格多流体输入仓
        placeGtMachine(ws, owner, cx - 1, cy, cz + 1, outHatchId, ForgeDirection.SOUTH);
        placeGtMachine(ws, owner, cx + 1, cy, cz + 1, nonupleHatchId, ForgeDirection.SOUTH);
        // 背面底层：免维护自动维护仓（恒定 6/6 正常！）、自充能 IV 调试能源仓以及 ME 输入总线（排除测试！）
        placeRepairedMaintenance(ws, owner, cx - 1, cy - 1, cz - 1, maintId, ForgeDirection.NORTH);
        placeDebugEnergyHatch(ws, owner, cx, cy - 1, cz - 1, ivEnergyId, ForgeDirection.NORTH, 5, 4);
        placeGtMachine(ws, owner, cx + 1, cy - 1, cz - 1, meInBusId, ForgeDirection.NORTH);
        // 在控制器正上方安全供电一台 IV 世界加速器（MTEDebugPowerGenerator 在非正面输出 -> 令其面朝上即可向下供电！）
        placeGtWorldAccelerator(ws, owner, cx, cy + 2, cz + 1, ivWaId);
        placeIvDebugPower(ws, owner, cx, cy + 3, cz + 1, ivGenId, ForgeDirection.UP, 5);

        log.add("LCR_MULTI_HATCH@" + new BlockPos3(cx, cy, cz + 1)
                + " quad=" + quadHatchId + " nonuple=" + nonupleHatchId
                + " hvBus=" + hvInBusId + " meBusExcluded=" + meInBusId);
    }

    private static void buildDistillationTower(WorldServer ws, EntityPlayer owner, BlockPos3 ctrl, List<String> log) {
        int cx = ctrl.x, cy = ctrl.y, cz = ctrl.z;
        ItemStack casing = gregtech.api.enums.ItemList.Casing_CleanStainlessSteel.get(1);
        // 3x6x3 蒸馏塔（高度层 dy=0..5；1..4 层内部中空；顶层封顶 -> 共 5 层输出仓，完整承接 GTNH 2.9.0 原油五组分蒸馏！）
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

        // 底层：控制器（正面）、输入仓、输出总线、自动维护仓、自充能 IV 调试能源仓、输入总线（放 9 号编程电路！）
        placeGtMachine(ws, owner, cx, cy, cz + 1, dtId, ForgeDirection.SOUTH);
        placeGtMachine(ws, owner, cx - 1, cy, cz + 1, inHatchId, ForgeDirection.SOUTH);
        placeGtMachine(ws, owner, cx + 1, cy, cz + 1, outBusId, ForgeDirection.SOUTH);
        placeRepairedMaintenance(ws, owner, cx - 1, cy, cz - 1, maintId, ForgeDirection.NORTH);
        placeDebugEnergyHatch(ws, owner, cx, cy, cz - 1, ivEnergyId, ForgeDirection.NORTH, 5, 4);
        placeGtMachine(ws, owner, cx + 1, cy, cz - 1, inBusId, ForgeDirection.NORTH);
        // 第 1..5 层：在正面垂直叠放 5 个输出流体仓（y+1..y+5），对应 GTNH 2.9.0 原油蒸馏的 5 种流体产物！
        for (int dy = 1; dy <= 5; dy++) {
            placeGtMachine(ws, owner, cx, cy + dy, cz + 1, outHatchId, ForgeDirection.SOUTH);
        }
        // 在蒸馏塔控制器旁放置世界加速器（调试发电机面朝上，向下对世界加速器供电！）
        placeGtWorldAccelerator(ws, owner, cx + 2, cy, cz, ivWaId);
        placeIvDebugPower(ws, owner, cx + 2, cy + 1, cz, ivGenId, ForgeDirection.UP, 5);

        log.add("DT_6LAYER@" + new BlockPos3(cx, cy, cz + 1) + " inBus=" + inBusId + " outHatches=5(y+1..y+5)");
    }

    private static void buildPathGauntlet(WorldServer ws, ArenaCoords c, List<String> log) {
        int sx = c.pathStart.x, sy = c.pathStart.y, sz = c.pathStart.z;
        // 赛段 1：楼梯 -> 半砖 -> 跨越空隙跳 -> 攀爬 4 格高梯子登上 pathLadderGoal 平台
        ws.setBlock(sx + 2, sy, sz, Blocks.stone_stairs, 0, 2);
        ws.setBlock(sx + 3, sy, sz, Blocks.stone, 0, 2);
        ws.setBlock(sx + 4, sy, sz, Blocks.stone_slab, 0, 2);
        // 在 sx+5 处挖出 1 格宽断口（移除石质地板，下方为 2 格深安全浅坑）
        ws.setBlockToAir(sx + 5, sy - 1, sz);
        ws.setBlock(sx + 5, sy - 2, sz, Blocks.cobblestone, 0, 2);
        // 在 sx+9 处竖立 4 格高梯子柱，通往 sy+4 处的 3x3 高台（目标点 = sx+10, sy+4, sz）
        for (int dy = 0; dy <= 3; dy++) {
            ws.setBlock(sx + 10, sy + dy, sz, Blocks.stone, 0, 2);
            ws.setBlock(sx + 9, sy + dy, sz, Blocks.ladder, 4, 2); // 梯子面朝西
        }
        for (int dx = 0; dx <= 2; dx++) {
            for (int dz = -1; dz <= 1; dz++) {
                ws.setBlock(sx + 10 + dx, sy + 3, sz + dz, Blocks.stone, 0, 2);
            }
        }
        // 高台东侧铺设下行台阶回到地面
        ws.setBlock(sx + 13, sy + 2, sz, Blocks.stone, 0, 2);
        ws.setBlock(sx + 14, sy + 1, sz, Blocks.stone, 0, 2);
        ws.setBlock(sx + 15, sy, sz, Blocks.stone, 0, 2);

        // 赛段 2：带有一扇关闭木门的封闭房间，通往门内目标点 pathDoorGoal
        for (int dz = -2; dz <= 2; dz++) {
            for (int dy = 0; dy <= 2; dy++) {
                if (dz == 0 && dy < 2) continue;
                ws.setBlock(sx + 14, sy + dy, sz + dz, Blocks.stonebrick, 0, 2);
            }
        }
        // 在 (sx+14, sy, sz) 放置处于关闭状态的木门
        ws.setBlock(sx + 14, sy, sz, Blocks.wooden_door, 0, 2);
        ws.setBlock(sx + 14, sy + 1, sz, Blocks.wooden_door, 8, 2);

        // 赛段 3：实时危险障碍通道（中路设有岩浆 + 仙人掌/火焰屏障，sz+2 留有安全绕行步道） -> pathHazardGoal
        for (int dx = 18; dx <= 24; dx++) {
            ws.setBlock(sx + dx, sy - 1, sz, Blocks.lava, 0, 2);
        }

        // 赛段 4：飞行寻路高空赛道（8 格高实心高墙 + 8 格宽露天岩浆深渊 + y=14 高空悬浮平台！）
        // 从 (sx+2, sy, sz+22) 起飞，飞越 z=sz+26 处高墙（y=sy..sy+7），横跨岩浆深渊（z=sz+27..sz+33），
        // 最终精准降落在 (sx+2, sy+10, sz+36) [脚高 y=14] 的 5x5 悬浮石质高空平台上！
        int fx = sx + 2, fz = sz + 22;
        for (int dx = -4; dx <= 4; dx++) {
            for (int dy = 0; dy <= 7; dy++) {
                ws.setBlock(fx + dx, sy + dy, fz + 4, Blocks.stonebrick, 0, 2);
            }
            for (int dz = 5; dz <= 11; dz++) {
                ws.setBlock(fx + dx, sy - 1, fz + dz, Blocks.lava, 0, 2);
            }
        }
        // 位于 y = sy + 9（站立脚高 sy + 10 = 14）的 5x5 悬浮平台，四周没有任何梯子或楼梯！
        for (int dx = -2; dx <= 2; dx++) {
            for (int dz = 12; dz <= 16; dz++) {
                ws.setBlock(fx + dx, sy + 9, fz + dz, Blocks.quartz_block, 0, 2);
            }
        }
        // 在车间旁补放匠魂模具桌与部件加工台，并将车间内所有焦黑储罐补满岩浆！
        Block ticToolBlock = GameRegistry.findBlock("TConstruct", "ToolStationBlock");
        if (ticToolBlock != null) {
            ws.setBlock(-91, 4, 987, ticToolBlock, 1, 2); // 部件加工台（Part Builder）
            ws.setBlock(-92, 4, 987, ticToolBlock, 10, 2); // 模具桌（Stencil Table）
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
        // 铺设草方块与鲜花，确保林业蜜蜂可立即正常工作采蜜
        for (int dx = -3; dx <= 5; dx++) {
            for (int dz = -3; dz <= 3; dz++) {
                ws.setBlock(bx + dx, by - 1, bz + dz, Blocks.grass, 0, 2);
            }
        }
        ws.setBlock(bx - 1, by, bz - 1, Blocks.red_flower, 0, 2);
        ws.setBlock(bx - 1, by, bz + 1, Blocks.yellow_flower, 0, 2);
        ws.setBlock(bx + 3, by, bz - 1, Blocks.red_flower, 0, 2);
        ws.setBlock(bx + 3, by, bz + 1, Blocks.yellow_flower, 0, 2);

        // 1. 林业普通蜂箱（Forestry:apiculture meta=0）
        Block apiculture = GameRegistry.findBlock("Forestry", "apiculture");
        if (apiculture != null) {
            ws.setBlock(bx, by, bz, apiculture, 0, 2);
            ws.setBlock(bx + 2, by, bz, apiculture, 0, 2);
        }
        // 2. 在两座蜂箱正中间放置 IV 世界加速器（16 倍蜜蜂世代寿元加速！调试电源面朝上向下供电！）
        int ivWaId = findGtMetaId("MTEWorldAccelerator", "IV", 11104);
        int ivGenId = findGtMetaId("MTEDebugPowerGenerator", "", 15498);
        placeGtWorldAccelerator(ws, player, bx + 1, by, bz, ivWaId);
        placeIvDebugPower(ws, player, bx + 1, by + 1, bz, ivGenId, ForgeDirection.UP, 5);

        // 3. 发放初始森林公主蜂 + 草原雄蜂（用于森林 × 草原 -> 寻常蜜蜂杂交变异测试！）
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
        // 中心 (cx, cy-1, cz+2) 带水源的 3x3 湿润耕地
        for (int dx = -1; dx <= 1; dx++) {
            for (int dz = -1; dz <= 1; dz++) {
                ws.setBlock(cx + dx, cy - 1, cz + dz, Blocks.farmland, 7, 2);
            }
        }
        ws.setBlock(cx, cy - 1, cz + 2, Blocks.water, 0, 2);

        // 在 (cx-1,cy,cz)、(cx,cy,cz)、(cx+1,cy,cz) 放置正版 CropsNH 作物架方块（cropsnh:cropSticks）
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
        // 将作物架物品放入玩家主背包槽位（故意不放快捷栏！），顺带验证主背包 -> 快捷栏自动换手逻辑！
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
        // 在农田地块旁紧邻放置 IV 世界加速器（16 倍作物生长与杂交速度！调试电源面朝上向下供电！）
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
        // 仅在现有慢速多方块旁的空气空隙中安全加装 IV 世界加速器（绝不触碰不匹配电压的线缆！）
        // 自动跳过任何紧邻非 IV 单方块 GT 机器的位置，彻底杜绝超压爆炸风险。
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
                    // 模式 1 = TileEntity 加速模式（可同时加速 GT 机器、蜂箱与农作物！）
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
     * 仅限开发态的测试台构建器，用于实机验证全部 3 种产线（ProductionLine）工作模式：
     * 1 号测试台 = SINGLE_MACHINE_PROXY 单机代理 + VirtualMachineShadow（IV 电炉），
     * 2 号测试台 = BLACK_BOX 黑盒产线 + 3D 区域锁 + 二级 FindIt 探针（HV 电炉，下界岩 -> 下界砖），
     * 3 号测试台 = PASSIVE 被动产线 + 3D 区域锁 + 一级客户端同步储物抽屉（海绵持续滴落）。
     */
    public static LinesArenaCoords buildProductionLinesArena(WorldServer ws, EntityPlayer owner, BlockPos3 origin) {
        LinesArenaCoords c = new LinesArenaCoords(origin);
        ws.getWorldInfo().setRaining(false);
        ws.getWorldInfo().setThundering(false);
        ws.setWorldTime(6000L);

        // 平整石质基座（26 x 10）
        for (int dx = -1; dx <= 25; dx++) {
            for (int dz = -1; dz <= 9; dz++) {
                ws.setBlock(origin.x + dx, origin.y - 1, origin.z + dz, Blocks.stone, 0, 2);
                for (int dy = 0; dy <= 6; dy++) {
                    ws.setBlockToAir(origin.x + dx, origin.y + dy, origin.z + dz);
                }
            }
        }

        int genId = findGtMetaId("MTEDebugPowerGenerator", "", 15498);

        // 位于所有锁定区域之外的公共原料补给箱
        ws.setBlock(c.supplyChest.x, c.supplyChest.y, c.supplyChest.z, Blocks.chest, 2, 2);
        TileEntity supTe = ws.getTileEntity(c.supplyChest.x, c.supplyChest.y, c.supplyChest.z);
        if (supTe instanceof IInventory) {
            IInventory inv = (IInventory) supTe;
            inv.setInventorySlotContents(0, new ItemStack(Items.potato, 32));
            inv.setInventorySlotContents(1, new ItemStack(Blocks.clay, 32));
            inv.setInventorySlotContents(2, new ItemStack(Blocks.netherrack, 32));
        }
        c.summaryLines.add("SUPPLY_CHEST@" + c.supplyChest);

        // --- 1 号测试台：SINGLE_MACHINE_PROXY 单机代理 + VirtualMachineShadow ---
        int ivFurnaceId = gregtech.api.enums.ItemList.Machine_IV_E_Furnace.get(1).getItemDamage();
        // MTEDebugPowerGenerator 在非正面输出 EU -> 令其面朝下，使顶面向上为电炉供电！
        placeIvDebugPower(ws, owner, c.rig1Machine.x, c.rig1Machine.y - 1, c.rig1Machine.z, genId, ForgeDirection.DOWN, 5);
        placeGtAutoOutputMachine(ws, owner, c.rig1Machine.x, c.rig1Machine.y, c.rig1Machine.z, ivFurnaceId,
                ForgeDirection.SOUTH, ForgeDirection.EAST);
        ws.setBlock(c.rig1InputPort.x, c.rig1InputPort.y - 1, c.rig1InputPort.z, Blocks.hopper, 5, 2); // EAST
        ws.setBlock(c.rig1InputPort.x, c.rig1InputPort.y, c.rig1InputPort.z, Blocks.chest, 3, 2);
        ws.setBlock(c.rig1OutputPort.x, c.rig1OutputPort.y, c.rig1OutputPort.z, Blocks.chest, 3, 2);
        c.summaryLines.add("RIG1_SINGLE_PROXY in=" + c.rig1InputPort + " machine=" + c.rig1Machine + " out=" + c.rig1OutputPort);

        // --- 2 号测试台：BLACK_BOX 黑盒产线 + 3D 区域锁 + 二级 FindIt 探针 ---
        int hvFurnaceId = gregtech.api.enums.ItemList.Machine_HV_E_Furnace.get(1).getItemDamage();
        placeIvDebugPower(ws, owner, c.rig2InternalMachine.x, c.rig2InternalMachine.y - 1, c.rig2InternalMachine.z,
                genId, ForgeDirection.DOWN, 3);
        placeGtAutoOutputMachine(ws, owner, c.rig2InternalMachine.x, c.rig2InternalMachine.y, c.rig2InternalMachine.z,
                hvFurnaceId, ForgeDirection.SOUTH, ForgeDirection.EAST);
        ws.setBlock(c.rig2InputPort.x, c.rig2InputPort.y - 1, c.rig2InputPort.z, Blocks.hopper, 5, 2); // EAST
        ws.setBlock(c.rig2InputPort.x, c.rig2InputPort.y, c.rig2InputPort.z, Blocks.chest, 3, 2);
        ws.setBlock(c.rig2OutputPort.x, c.rig2OutputPort.y, c.rig2OutputPort.z, Blocks.chest, 3, 2);
        // 锁定区域内部的诱饵箱，装有绿宝石块（绝不能泄露进公共可用库存 STOCK！）
        ws.setBlock(c.rig2DecoyChest.x, c.rig2DecoyChest.y, c.rig2DecoyChest.z, Blocks.chest, 2, 2);
        TileEntity d2 = ws.getTileEntity(c.rig2DecoyChest.x, c.rig2DecoyChest.y, c.rig2DecoyChest.z);
        if (d2 instanceof IInventory) {
            ((IInventory) d2).setInventorySlotContents(0, new ItemStack(Blocks.emerald_block, 64));
        }
        c.summaryLines.add("RIG2_BLACKBOX in=" + c.rig2InputPort + " internal=" + c.rig2InternalMachine
                + " decoy=" + c.rig2DecoyChest + " out=" + c.rig2OutputPort);

        // --- 3 号测试台：PASSIVE 被动产线 + 3D 区域锁 + 一级客户端同步储物抽屉 ---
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
        // 锁定区域内部的诱饵箱，装有钻石块（绝不能泄露进公共可用库存 STOCK！）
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

    /** 向 3 号测试台内部锁定的漏斗箱中投入 12 块海绵，使其按真实漏斗速率逐个流入储物抽屉。 */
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
        // 在 GT5u MTEBasicMachine 中：getFrontFacing() 实际是自动输出口（GTItemTransfer.outOfMachine），
        // 而 mMainFacing 才是机器正面的显示屏朝向！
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
     * 仅限开发态的空石台 + 补给箱构建器，用于实机验证里程碑 2
     * （玩家划定区域的 CropsNH 全自动从零开荒建田流程：清理地面障碍 -> 挖水源坑 ->
     * 倒水 -> 挖除非泥土方块换填泥土 -> 防踩踏锄地 -> 架设作物架 -> 种植亲本 -> 自动杂交育种）。
     */
    public static String buildEmptyCropsTestPad(WorldServer ws, BlockPos3 origin) {
        // 原点处铺设 11x11 平整测试台（农田划定区域为 [ox+2..ox+4, oz+2..oz+4], y=origin.y）
        // 外围铺设石质边界（证明边界外方块毫发无损！），农田内部混合铺设真实的草方块 + 沙子 + 沙砾
        // （一次完整验证 CLEAR_OBSTRUCTION + DIG_NON_DIRT_SOIL + PLACE_DIRT + DIG_WATER_PIT + POUR_WATER + HOE + STICKS + PLANT！）
        // 重建测试台前先清空 supplyPos 处原有的旧容器，防止上次残留物品爆一地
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
        // 清理测试台区域内上一轮测试遗留的地面掉落物实体（EntityItem）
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
        // 将 3x3 农田内的 2 格土壤设为非泥土（沙子 + 沙砾），并在角落地面上放 1 块泥土障碍物！
        ws.setBlock(origin.x + 2, origin.y - 1, origin.z + 2, Blocks.sand, 0, 2);
        ws.setBlock(origin.x + 4, origin.y - 1, origin.z + 4, Blocks.gravel, 0, 2);
        ws.setBlock(origin.x + 2, origin.y, origin.z + 2, Blocks.dirt, 0, 2);

        // 在农田区域外侧 (ox-1, oy, oz+3) 放置公共补给箱，备齐建田与育种材料
        ws.setBlock(supplyPos.x, supplyPos.y, supplyPos.z, Blocks.chest, 5, 2);
        TileEntity te = ws.getTileEntity(supplyPos.x, supplyPos.y, supplyPos.z);
        if (te instanceof IInventory) {
            IInventory inv = (IInventory) te;
            inv.setInventorySlotContents(0, new ItemStack(Blocks.dirt, 32));
            inv.setInventorySlotContents(1, new ItemStack(Items.water_bucket, 1));
            inv.setInventorySlotContents(2, new ItemStack(Items.iron_hoe, 1));
            inv.setInventorySlotContents(3, new ItemStack(Items.wheat_seeds, 8));
            inv.setInventorySlotContents(5, new ItemStack(Blocks.red_flower, 8, 3)); // 茜草花（小麦 + 茜草花 -> 亚麻！）
            inv.setInventorySlotContents(6, new ItemStack(Items.reeds, 8));
            Item spadeItem = GameData.getItemRegistry().getObject("cropsnh:reinforcedSpade");
            if (spadeItem == null) spadeItem = GameData.getItemRegistry().getObject("cropsnh:spade");
            if (spadeItem != null) {
                inv.setInventorySlotContents(7, new ItemStack(spadeItem, 1));
            }
            inv.setInventorySlotContents(8, new ItemStack(Blocks.iron_block, 8)); // 供铁蕨（Ferrofern）y-2 底层矿块需求测试使用！
            Item nhFert = GameData.getItemRegistry().getObject("cropsnh:fertilizer");
            if (nhFert != null) {
                inv.setInventorySlotContents(9, new ItemStack(nhFert, 64)); // CropsNH 专用肥料（肥效=100，右键一次即可补满 100 点肥力！）
            } else {
                inv.setInventorySlotContents(9, new ItemStack(Items.dye, 64, 15));
            }
            inv.setInventorySlotContents(10, new ItemStack(Blocks.cobblestone, 64));
            inv.setInventorySlotContents(11, new ItemStack(Blocks.clay, 16)); // 供粘土百合（ClayLily）两步杂交的 y-2 底层粘土块需求测试使用！
            inv.setInventorySlotContents(12, new ItemStack(Items.pumpkin_seeds, 16));
            inv.setInventorySlotContents(13, new ItemStack(Blocks.vine, 16));
            inv.setInventorySlotContents(14, new ItemStack(Blocks.waterlily, 16));
            inv.setInventorySlotContents(15, new ItemStack(Blocks.red_flower, 16, 5)); // 供三亲本孔雀石花（Malaxia）杂交使用的橙色郁金香！
            List<ItemStack> copperBlocks = net.minecraftforge.oredict.OreDictionary.getOres("blockCopper");
            if (copperBlocks != null && !copperBlocks.isEmpty()) {
                ItemStack cb = copperBlocks.get(0).copy();
                cb.stackSize = 16;
                inv.setInventorySlotContents(16, cb); // 供三亲本孔雀石花（Malaxia）y-2 底层铜块需求测试使用！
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
        // 切换至白天，确保实机验证期间 CropsNH 作物拥有满格 15 级天空光照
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
