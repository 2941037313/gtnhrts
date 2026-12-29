package com.rtsforeman.legacy.building.power;

import com.rtsforeman.legacy.world.BlockPos3;
import com.rtsforeman.legacy.world.GtMachineInspector;
import gregtech.api.interfaces.metatileentity.IMetaTileEntity;
import gregtech.api.interfaces.tileentity.IGregTechTileEntity;
import net.minecraft.tileentity.TileEntity;
import net.minecraft.world.World;
import net.minecraft.world.chunk.Chunk;

import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.List;

/**
 * S4 P1：只读的逐台电源探针。
 *
 * <p>类名判别与 {@code GtMachineInspector.inspectPowerBudget} 的“3. GT 发电机 / 调试电源 / 电池箱 / 动力仓”
 * 分支共用同一份规则（{@link #kindOfClass(String)}），所以 {@code PowerBudget} 的公共字段语义不变。
 * 与预算的差别只在此处逐台输出 {@link SourceCandidate}：位置、输出电压/安培、存量、active、候选输出面。
 * 输出面来自 GT 自己的 {@code isOutputFacing}（{@link PowerPortProbe}），读不到时 6 面全可。</p>
 *
 * <p>只读已加载区块（{@code chunkExists && isChunkLoaded}）；不修改世界、不加载区块、不发起网络请求。
 * 纯客户端同步数据可能不完整（active/存量可能为 0）→ 不可用的源不进候选，不猜。</p>
 */
public final class GtPowerProbe {
    private GtPowerProbe() {}

    /**
     * 与 {@code inspectPowerBudget} 完全一致的类名判别。含 {@code BatteryBuffer}/{@code Transformer}
     * 的类优先归为对应缓冲/变压类别（预算里它们不计入 {@code generatorCount} / {@code ratedEuGenPerTick}）；
     * 其余 Generator/Turbine/HatchDynamo/CreativeEnergy/DebugPower/InfinityEnergy 归为 GENERATOR/TURBINE。
     * 非电源类返回 {@code null}。
     */
    public static SourceCandidate.Kind kindOfClass(String simpleName) {
        if (simpleName == null || simpleName.isEmpty()) return null;
        if (simpleName.contains("BatteryBuffer")) return SourceCandidate.Kind.BATTERY_BUFFER;
        if (simpleName.contains("Transformer")) return SourceCandidate.Kind.TRANSFORMER;
        if (simpleName.contains("Generator") || simpleName.contains("Turbine") || simpleName.contains("HatchDynamo")
                || simpleName.contains("CreativeEnergy") || simpleName.contains("DebugPower")
                || simpleName.contains("InfinityEnergy")) {
            return simpleName.contains("Turbine") ? SourceCandidate.Kind.TURBINE : SourceCandidate.Kind.GENERATOR;
        }
        return null;
    }

    /** 该类名在 {@code PowerBudget} 里是否计入 {@code generatorCount} / {@code ratedEuGenPerTick}。 */
    public static boolean countsAsBudgetGenerator(SourceCandidate.Kind kind) {
        return kind != null && kind != SourceCandidate.Kind.BATTERY_BUFFER
                && kind != SourceCandidate.Kind.TRANSFORMER;
    }

    /** 球心 {@code center}、半径 {@code radius}（格）内已加载的电源候选（按坐标确定性排序）。 */
    public static List<SourceCandidate> probeNear(World world, BlockPos3 center, int radius) {
        if (world == null || center == null || radius < 0) return Collections.emptyList();
        return scan(world, center.x - radius, center.y - radius, center.z - radius,
                center.x + radius, center.y + radius, center.z + radius, center, (double) radius * (double) radius);
    }

    /** 轴对齐盒内已加载的电源候选（min/max inclusive，按坐标确定性排序）。 */
    public static List<SourceCandidate> probeBox(World world, int minX, int minY, int minZ,
                                                 int maxX, int maxY, int maxZ) {
        if (world == null) return Collections.emptyList();
        if (minX > maxX) { int t = minX; minX = maxX; maxX = t; }
        if (minY > maxY) { int t = minY; minY = maxY; maxY = t; }
        if (minZ > maxZ) { int t = minZ; minZ = maxZ; maxZ = t; }
        return scan(world, minX, minY, minZ, maxX, maxY, maxZ, null, -1.0);
    }

    private static List<SourceCandidate> scan(World world, int minX, int minY, int minZ,
                                              int maxX, int maxY, int maxZ, BlockPos3 center, double radiusSq) {
        List<SourceCandidate> out = new ArrayList<>();
        try {
            int minCX = minX >> 4, maxCX = maxX >> 4;
            int minCZ = minZ >> 4, maxCZ = maxZ >> 4;
            // 防止一次传入过大的盒把客户端卡死（已加载区块也有限；此上限与常规搜索范围相称）。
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
                        if (!(te instanceof IGregTechTileEntity)) continue;
                        try {
                            IGregTechTileEntity gte = (IGregTechTileEntity) te;
                            IMetaTileEntity mte = gte.getMetaTileEntity();
                            if (mte == null) continue;
                            SourceCandidate.Kind kind = kindOfClass(mte.getClass().getSimpleName());
                            if (kind == null) continue;
                            SourceCandidate c = read(gte, mte, p, kind);
                            if (c != null) out.add(c);
                        } catch (Throwable ignored) {
                            // 单个 tile 读失败不影响其它候选；数据未知 → 不进候选。
                        }
                    }
                }
            }
        } catch (Throwable ignored) {
        }
        Collections.sort(out, new java.util.Comparator<SourceCandidate>() {
            @Override
            public int compare(SourceCandidate a, SourceCandidate b) {
                return PowerPlan.POS_ORDER.compare(a.pos, b.pos);
            }
        });
        return out;
    }

    /** 从一台 GT tile 读出候选源；不可用（无电/未运行/电池为空）或元数据无效返回 null。 */
    public static SourceCandidate read(IGregTechTileEntity gte, IMetaTileEntity mte, BlockPos3 pos,
                                       SourceCandidate.Kind kind) {
        if (gte == null || mte == null || pos == null || kind == null) return null;
        long outV = gte.getOutputVoltage();
        long outA = gte.getOutputAmperage();
        long stored = gte.getStoredEU();
        String cls = mte.getClass().getSimpleName();
        // 与 inspectPowerBudget 相同的调试/创造电源覆盖：仅当 isProducing 且 getActualVoltage>0 时采用实际值。
        if (cls.contains("DebugPower") || cls.contains("CreativeEnergy")) {
            try {
                Class<?> mteCls = mte.getClass();
                Method mActV = GtMachineInspector.ReflectionCache.findMethod(mteCls, "getActualVoltage");
                Method mAmp = GtMachineInspector.ReflectionCache.findMethod(mteCls, "getAmperage");
                Method mProd = GtMachineInspector.ReflectionCache.findMethod(mteCls, "isProducing");
                boolean prod = mProd != null && Boolean.TRUE.equals(mProd.invoke(mte));
                if (prod && mActV != null && mAmp != null) {
                    long av = ((Number) mActV.invoke(mte)).longValue();
                    long aa = ((Number) mAmp.invoke(mte)).longValue();
                    if (av > 0) {
                        outV = av;
                        outA = Math.max(1L, aa);
                    }
                }
            } catch (Throwable ignored) {}
        }
        boolean active = gte.isActive();
        int outputMask = PowerPortProbe.outputMask(mte);
        return candidate(pos, kind, outV, outA, stored, active, outputMask);
    }

    /**
     * 纯 Java 的候选构造（无 MC/GT 依赖，可在无头测试里直接调用）：
     * 电压/安培必须 &gt; 0；用 {@link SourceCandidate#available()} 过滤不可用源（电池存量不足 1A、发电机未运行且缓存为 0 …）。
     * {@code sustained}：发电机/涡轮 = active；电池 = 存量 &gt; 0；变压器 = active 或存量 &gt; 0（未知时为 false）。
     */
    public static SourceCandidate candidate(BlockPos3 pos, SourceCandidate.Kind kind, long voltage, long amps,
                                            long storedEu, boolean active, int outputMask) {
        if (pos == null || kind == null || voltage <= 0 || amps <= 0) return null;
        int v = (int) Math.min(Integer.MAX_VALUE, voltage);
        int a = (int) Math.min(Integer.MAX_VALUE, amps);
        long stored = Math.max(0L, storedEu);
        boolean sustained;
        switch (kind) {
            case BATTERY_BUFFER:
                sustained = stored > 0;
                break;
            case TRANSFORMER:
                sustained = active || stored > 0;
                break;
            default:
                sustained = active;
                break;
        }
        SourceCandidate c = new SourceCandidate(pos, kind, v, a, stored, PowerMath.ratedEuT(v, a),
                active, outputMask, sustained);
        return c.available() ? c : null;
    }
}
