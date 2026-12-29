package com.rtsforeman.legacy.building.power;

import com.rtsforeman.legacy.world.BlockPos3;
import com.rtsforeman.legacy.world.GtMachineInspector;
import gregtech.api.interfaces.metatileentity.IMetaTileEntity;
import gregtech.api.interfaces.tileentity.IGregTechTileEntity;
import net.minecraft.tileentity.TileEntity;
import net.minecraft.world.World;
import net.minecraft.world.chunk.Chunk;
import net.minecraftforge.common.util.ForgeDirection;
import net.minecraftforge.fluids.FluidStack;
import net.minecraftforge.fluids.FluidTankInfo;
import net.minecraftforge.fluids.IFluidHandler;

import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.List;

/**
 * S4 蒸汽：只读的逐台「锅炉 / 蒸汽罐」探针（与 {@link GtPowerProbe} 并列，供 {@link SteamPlanner} 使用）。
 *
 * <p>类名规则沿用 {@code GtMachineInspector.inspectPowerBudget}：GT 锅炉 = 类名以 {@code MTEBoiler}/
 * {@code MTELargeBoiler}/{@code MTEThermalBoiler}/{@code MTEAdvancedBoiler} 开头（额定产汽用
 * {@link SteamMath#ratedBoilerSteamLt} 同一张表）；Railcraft 火箱 = 非 GT TE 类名以
 * {@code TileBoilerFirebox} 开头（180 L/t）。蒸汽罐 = 类名含 {@code Tank} 的 GT tile，或任何非 GT 的
 * {@link IFluidHandler} 且某个储罐里有 ≥1000 L 蒸汽（与 inspectPowerBudget 相同）；罐内蒸汽量 = 其储罐中的
 * 蒸汽总量，候选能力按 min(量, {@link SteamMath#TANK_OUTPUT_LT}) 计（缓冲源，不是持续产能）。</p>
 *
 * <p>输出/输入面来自 GT 自身的 {@code isLiquidOutput/isLiquidInput}（{@link SteamPortProbe}），
 * 读不到时 6 面全可。只读已加载区块（{@code chunkExists && isChunkLoaded}），不修改世界、不加载区块。
 * 纯客户端同步数据可能不完整（温度/存量可能为 0）→ 不可用的源不进候选；是否正在烧燃料只作提示，
 * 冷锅炉仍可被规划（可加燃料），但 {@code active/sustained=false} 会如实标注。</p>
 */
public final class GtSteamProbe {
    /** 非 GT 流体储罐被当作蒸汽罐候选所需的最小现有蒸汽量（L，沿用 inspectPowerBudget 的 1000 L）。 */
    public static final long MIN_TANK_STEAM_L = 1000L;

    private GtSteamProbe() {}

    /**
     * 纯 Java 的类名判别：锅炉 / 蒸汽罐 / 其它（null）。Railcraft 火箱（非 GT）也归 BOILER。
     */
    public static SteamSourceCandidate.Kind sourceKindOf(String simpleClassName) {
        if (simpleClassName == null || simpleClassName.isEmpty()) return null;
        if (SteamMath.isGtBoilerClass(simpleClassName) || simpleClassName.startsWith("TileBoilerFirebox")) {
            return SteamSourceCandidate.Kind.BOILER;
        }
        if (simpleClassName.contains("Tank")) return SteamSourceCandidate.Kind.STEAM_TANK;
        return null;
    }

    /** 球心 {@code center}、半径 {@code radius}（格）内已加载的蒸汽源候选（按坐标确定性排序）。 */
    public static List<SteamSourceCandidate> probeNear(World world, BlockPos3 center, int radius) {
        if (world == null || center == null || radius < 0) return Collections.emptyList();
        return scan(world, center.x - radius, center.y - radius, center.z - radius,
                center.x + radius, center.y + radius, center.z + radius, center, (double) radius * (double) radius);
    }

    /** 轴对齐盒内已加载的蒸汽源候选（min/max inclusive，按坐标确定性排序）。 */
    public static List<SteamSourceCandidate> probeBox(World world, int minX, int minY, int minZ,
                                                       int maxX, int maxY, int maxZ) {
        if (world == null) return Collections.emptyList();
        if (minX > maxX) { int t = minX; minX = maxX; maxX = t; }
        if (minY > maxY) { int t = minY; minY = maxY; maxY = t; }
        if (minZ > maxZ) { int t = minZ; minZ = maxZ; maxZ = t; }
        return scan(world, minX, minY, minZ, maxX, maxY, maxZ, null, -1.0);
    }

    private static List<SteamSourceCandidate> scan(World world, int minX, int minY, int minZ,
                                                   int maxX, int maxY, int maxZ, BlockPos3 center, double radiusSq) {
        List<SteamSourceCandidate> out = new ArrayList<>();
        try {
            int minCX = minX >> 4, maxCX = maxX >> 4;
            int minCZ = minZ >> 4, maxCZ = maxZ >> 4;
            if ((long) (maxCX - minCX + 1) * (long) (maxCZ - minCZ + 1) > 4096L) return Collections.emptyList();
            for (int cx = minCX; cx <= maxCX; cx++) {
                for (int cz = minCZ; cz <= maxCZ; cz++) {
                    if (!world.getChunkProvider().chunkExists(cx, cz)) continue;
                    Chunk chunk = world.getChunkFromChunkCoords(cx, cz);
                    if (chunk == null || !chunk.isChunkLoaded) continue;
                    @SuppressWarnings("unchecked")
                    Collection<TileEntity> tes = chunk.chunkTileEntityMap.values();
                    for (TileEntity te : tes) {
                        if (te == null || te.isInvalid()) continue;
                        int x = te.xCoord, y = te.yCoord, z = te.zCoord;
                        if (x < minX || x > maxX || y < minY || y > maxY || z < minZ || z > maxZ) continue;
                        BlockPos3 p = new BlockPos3(x, y, z);
                        if (center != null && p.distSq(center) > radiusSq) continue;
                        try {
                            SteamSourceCandidate c = readTile(te, p);
                            if (c != null && c.available()) out.add(c);
                        } catch (Throwable ignored) {
                            // 单个 tile 读失败不影响其它候选；数据未知 → 不进候选。
                        }
                    }
                }
            }
        } catch (Throwable ignored) {
        }
        Collections.sort(out, new java.util.Comparator<SteamSourceCandidate>() {
            @Override
            public int compare(SteamSourceCandidate a, SteamSourceCandidate b) {
                return PowerPlan.POS_ORDER.compare(a.pos, b.pos);
            }
        });
        return out;
    }

    /** 从单个 tile 读出蒸汽源候选；不是锅炉/蒸汽罐或数据不足返回 null。 */
    public static SteamSourceCandidate readTile(TileEntity te, BlockPos3 pos) {
        if (te == null || pos == null) return null;
        if (te instanceof IGregTechTileEntity) {
            IGregTechTileEntity gte = (IGregTechTileEntity) te;
            IMetaTileEntity mte = gte.getMetaTileEntity();
            if (mte == null) return null;
            String cls = mte.getClass().getSimpleName();
            SteamSourceCandidate.Kind kind = sourceKindOf(cls);
            if (kind == null) return null;
            if (kind == SteamSourceCandidate.Kind.BOILER) {
                int rate = SteamMath.ratedBoilerSteamLt(cls, gte.getMetaTileID());
                if (rate <= 0) return null;
                long stored = steamInTanks(mte);
                boolean active = false;
                try {
                    active = gte.isActive()
                            || GtMachineInspector.ReflectionCache.readIntField(mte, "mTemperature", 20) >= 100;
                } catch (Throwable ignored) {}
                int mask = SteamPortProbe.liquidOutputMask(mte);
                return SteamSourceCandidate.boiler(pos, rate, stored, active, mask);
            }
            long stored = steamInTanks(mte);
            if (stored <= 0L) return null;
            return SteamSourceCandidate.tank(pos, stored, SteamPortProbe.liquidOutputMask(mte));
        }
        String cls = te.getClass().getSimpleName();
        if (cls.startsWith("TileBoilerFirebox")) {
            return SteamSourceCandidate.boiler(pos, SteamMath.RAILCRAFT_FIREBOX_LT, 0L, true);
        }
        if (te instanceof IFluidHandler) {
            long stored = steamInHandler((IFluidHandler) te);
            if (stored < MIN_TANK_STEAM_L) return null;
            return SteamSourceCandidate.tank(pos, stored, PowerDirs.ALL);
        }
        return null;
    }

    /** 读取某个代表流体蒸汽储罐格的受汽面（单方块机器的 isLiquidInput；读不到 → 6 面全可）。 */
    public static int sinkAcceptMask(World world, BlockPos3 pos) {
        if (world == null || pos == null) return PowerDirs.ALL;
        try {
            TileEntity te = world.getTileEntity(pos.x, pos.y, pos.z);
            if (te instanceof IGregTechTileEntity) {
                IMetaTileEntity mte = ((IGregTechTileEntity) te).getMetaTileEntity();
                return SteamPortProbe.liquidInputMask(mte);
            }
        } catch (Throwable ignored) {}
        return PowerDirs.ALL;
    }

    /** GT tile 所有储罐里名为 "steam" 的流体总量（L）；读不到返回 0。 */
    static long steamInTanks(IMetaTileEntity mte) {
        if (mte == null) return 0L;
        try {
            return sumSteam(mte.getTankInfo(ForgeDirection.UNKNOWN));
        } catch (Throwable ignored) {
            return 0L;
        }
    }

    /** 非 GT 流体处理器的储罐中名为 "steam" 的流体总量（L）；读不到返回 0。 */
    static long steamInHandler(IFluidHandler handler) {
        if (handler == null) return 0L;
        try {
            return sumSteam(handler.getTankInfo(ForgeDirection.UNKNOWN));
        } catch (Throwable ignored) {
            return 0L;
        }
    }

    static long sumSteam(FluidTankInfo[] infos) {
        if (infos == null) return 0L;
        long sum = 0L;
        for (FluidTankInfo info : infos) {
            if (info == null) continue;
            FluidStack fs = info.fluid;
            if (fs == null || fs.amount <= 0) continue;
            if (!isSteamFluidName(fs)) continue;
            sum += fs.amount;
        }
        return sum;
    }

    /** 流体栈是否是普通蒸汽（流体名 "steam"，大小写不敏感；不含过热/致密蒸汽变体）。 */
    public static boolean isSteamFluidName(FluidStack fs) {
        if (fs == null || fs.getFluid() == null) return false;
        String n = fs.getFluid().getName();
        return n != null && n.equalsIgnoreCase("steam");
    }
}
