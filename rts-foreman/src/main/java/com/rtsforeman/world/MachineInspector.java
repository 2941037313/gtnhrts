package com.rtsforeman.world;

import java.util.ArrayList;
import java.util.List;

import gregtech.api.interfaces.metatileentity.IMetaTileEntity;
import gregtech.api.interfaces.tileentity.IGregTechTileEntity;
import gregtech.api.metatileentity.implementations.MTEBasicMachine;
import gregtech.api.metatileentity.implementations.MTEMultiBlockBase;
import net.minecraft.init.Blocks;
import net.minecraft.inventory.IInventory;
import net.minecraft.tileentity.TileEntity;
import net.minecraft.tileentity.TileEntityFurnace;
import net.minecraft.world.World;

/**
 * rtsforeman 自己的站点识别（2026-12-24「精简自立 M1」）。
 *
 * <p>gtnhrts 不在场后顶替原来的 {@code GtnhrtsStationSync.inspect}（gtnhrts 的
 * {@code StationRegistry.classifyTileEntity} / {@code GtMachineInspector}）。**这是精简版**：
 * <ul>
 *   <li>GT 单方块（{@code MTEBasicMachine}）：recipe map id、名字、tier、metaTileId、configuredCircuit=-1；</li>
 *   <li>GT 多方块（{@code MTEMultiBlockBase}，排除超净间）：recipe map id、名字、metaTileId；仓室列表直接读
 *       {@code mInputBusses/mOutputBusses/mInputHatches/mOutputHatches}（客户端没同步就是空——不做 BFS 补扫）；</li>
 *   <li>原版熔炉（{@code TileEntityFurnace}）；</li>
 *   <li>其余 {@code IInventory}（箱子、抽屉、AE2 终端等凡实现 IInventory 的）→ STORAGE，名字用
 *       {@code getInventoryName()}。</li>
 * </ul>
 * 与 gtnhrts 的完整识别相比**少了**：抽屉/JABBA/AE2/GT 数字箱等专门分支、仓室 BFS 补扫、电压/欠电
 * （underpowered 恒 false）、EBF 线圈炉温（heatCapacity 恒 0）、超净间（insideCleanroom 恒 false）、
 * 焦炉/砖高炉成型校验、匠魂站点、流体垃圾桶、蓄水仓、RC 焦炉等。这些等 P1b 全量移植时再补。
 */
public final class MachineInspector {

    private MachineInspector() {}

    public static Station inspect(World world, int x, int y, int z) {
        TileEntity te = world.getTileEntity(x, y, z);
        if (te == null || te.isInvalid()) return null;
        BlockPos3 pos = new BlockPos3(x, y, z);
        try {
            if (te instanceof IGregTechTileEntity) {
                Station s = inspectGt((IGregTechTileEntity) te, pos);
                if (s != null) return s;
            }
        } catch (Throwable ignored) {}
        try {
            if (te instanceof TileEntityFurnace) {
                return new Station(pos, StationType.VANILLA_FURNACE, "vanilla:furnace",
                        Blocks.furnace.getLocalizedName(), 0, -1, -1);
            }
        } catch (Throwable ignored) {}
        try {
            if (te instanceof IInventory) {
                String name = null;
                try {
                    name = ((IInventory) te).getInventoryName();
                } catch (Throwable ignored) {}
                if (name == null || name.isEmpty()) name = te.getClass().getSimpleName();
                return new Station(pos, StationType.STORAGE, "storage", name, 0, -1, -1);
            }
        } catch (Throwable ignored) {}
        return null;
    }

    private static Station inspectGt(IGregTechTileEntity gte, BlockPos3 pos) {
        IMetaTileEntity mte = gte.getMetaTileEntity();
        if (mte == null) return null; // 区块刚加载时客户端还没收到机型
        if (mte instanceof MTEBasicMachine) {
            MTEBasicMachine basic = (MTEBasicMachine) mte;
            String name = null;
            try {
                name = basic.getLocalName();
            } catch (Throwable ignored) {}
            // RecipeMap (and its appeng interface reference) is not on rtsforeman's compile classpath:
            // read the map id through reflection instead of importing gregtech.api.recipe.RecipeMap.
            String machineId = recipeMapId(basic);
            if (machineId == null || machineId.isEmpty()) {
                // 无配方表的 GT 基础机（例如 GT 数字箱/量子箱之类的存储）→ 当存储收进账本。
                if (name == null || name.isEmpty()) name = mte.getClass().getSimpleName();
                return new Station(pos, StationType.STORAGE, "storage", name, 0, gte.getMetaTileID(), -1);
            }
            int tier = Math.max(1, basic.mTier);
            if (name == null || name.isEmpty()) name = machineId;
            return new Station(pos, StationType.GT_SINGLEBLOCK, machineId, name, tier, gte.getMetaTileID(), -1);
        }
        if (mte instanceof MTEMultiBlockBase
                && !(mte instanceof gregtech.common.tileentities.machines.multi.MTECleanroom)) {
            MTEMultiBlockBase multi = (MTEMultiBlockBase) mte;
            String machineId = recipeMapId(multi);
            if (machineId == null) machineId = "";
            String name = null;
            try {
                name = multi.getLocalName();
            } catch (Throwable ignored) {}
            if (name == null || name.isEmpty()) name = machineId;
            List<BlockPos3> inBuses = new ArrayList<>();
            List<BlockPos3> outBuses = new ArrayList<>();
            List<BlockPos3> inHatches = new ArrayList<>();
            List<BlockPos3> outHatches = new ArrayList<>();
            collect(multi.mInputBusses, inBuses);
            collect(multi.mOutputBusses, outBuses);
            collect(multi.mInputHatches, inHatches);
            collect(multi.mOutputHatches, outHatches);
            return new Station(pos, StationType.GT_MULTIBLOCK, machineId, name, 0, gte.getMetaTileID(), -1,
                    0, false, false, inBuses, outBuses, inHatches, outHatches, null);
        }
        return null;
    }

    /** RecipeMap id via reflection (getRecipeMap().unlocalizedName); null if unavailable. */
    private static String recipeMapId(IMetaTileEntity mte) {
        try {
            java.lang.reflect.Method m = mte.getClass().getMethod("getRecipeMap");
            Object map = m.invoke(mte);
            if (map == null) return null;
            java.lang.reflect.Field f = map.getClass().getField("unlocalizedName");
            Object v = f.get(map);
            return v == null ? null : String.valueOf(v);
        } catch (Throwable t) {
            return null;
        }
    }

    private static void collect(List<?> hatches, List<BlockPos3> out) {
        if (hatches == null) return;
        for (Object hatch : hatches) {
            try {
                if (!(hatch instanceof IMetaTileEntity)) continue;
                IGregTechTileEntity base = ((IMetaTileEntity) hatch).getBaseMetaTileEntity();
                if (base != null) out.add(new BlockPos3(base.getXCoord(), base.getYCoord(), base.getZCoord()));
            } catch (Throwable ignored) {}
        }
    }
}
