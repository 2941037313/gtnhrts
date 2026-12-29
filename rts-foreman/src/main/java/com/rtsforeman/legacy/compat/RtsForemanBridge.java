package com.rtsforeman.legacy.compat;

import com.rtsforeman.legacy.world.BlockPos3;
import net.minecraft.world.World;

import java.lang.reflect.Method;
import java.util.Collection;

/**
 * 可选接入 rtsforeman 的站点账本（软依赖，全部反射调用；没装 rtsforeman 时一律 no-op）。
 *
 * <p>背景：rtsforeman 的账本是站点的唯一来源（{@code ForemanStations.syncToGtnhrts} 会把不在账本里的
 * 站点从 gtnhrts 的站点表里清掉）。gtnhrts 自己的工作区页「点选绑定」此前只写 gtnhrts 的
 * 白名单/规则，不写 rtsforeman 账本，于是选中的机器/箱子在下一轮对账时就被清掉（“绑了又消失”）。
 * 这里让点选绑定在提交成功后同时把选中的方块登记进 rtsforeman 账本。</p>
 *
 * <p>另一个方向：明确“使用”某个站点（{@code WalkAndOpenAction} 去开它）时若发现方块真的不在了，
 * 通知 rtsforeman 解除登记（扫描不到/区块未加载不算）。</p>
 */
public final class RtsForemanBridge {
    private RtsForemanBridge() {}

    private static boolean resolved;
    private static Class<?> foremanStationsClass;
    private static Method getInstance;
    private static Method bindAt;
    private static Method reportMissingOnUse;
    /** true = rtsforeman 的 reportMissingOnUse 是 (int,int,int) 重载（2026-12-24 P1a 起自带 BlockPos3 类型）；false = 旧 (BlockPos3) 签名。 */
    private static boolean reportMissingByCoord;

    private static synchronized boolean resolve() {
        if (resolved) return foremanStationsClass != null;
        resolved = true;
        try {
            Class<?> cls = Class.forName("com.rtsforeman.scan.ForemanStations");
            getInstance = cls.getMethod("get");
            bindAt = cls.getMethod("bindAt", int.class, int.class, int.class, int.class);
            reportMissingOnUse = null;
            reportMissingByCoord = false;
            try {
                // rtsforeman 2026-12-24 P1a 起用自己的 com.rtsforeman.world.BlockPos3：它新增了
                // reportMissingOnUse(int,int,int) 重载；旧签名 (com.rtsforeman.legacy.world.BlockPos3) 作兼容保留。
                reportMissingOnUse = cls.getMethod("reportMissingOnUse", int.class, int.class, int.class);
                reportMissingByCoord = true;
            } catch (NoSuchMethodException ignored) {
                try {
                    reportMissingOnUse = cls.getMethod("reportMissingOnUse", BlockPos3.class);
                } catch (NoSuchMethodException ignored2) {
                    reportMissingOnUse = null;
                }
            }
            foremanStationsClass = cls;
        } catch (Throwable unavailable) {
            foremanStationsClass = null;
        }
        return foremanStationsClass != null;
    }

    /** 是否有 rtsforeman 可用（用于提示文案）。 */
    public static boolean available() {
        return resolve();
    }

    /**
     * 把选中的方块登记进 rtsforeman 账本（已登记则刷新）。返回成功（含已登记）的数量。
     * 没有 rtsforeman 时返回 0。
     */
    public static int bindAll(World world, Collection<BlockPos3> positions) {
        if (world == null || positions == null || positions.isEmpty() || !resolve()) return 0;
        int dim = world.provider != null ? world.provider.dimensionId : 0;
        int ok = 0;
        try {
            Object instance = getInstance.invoke(null);
            if (instance == null) return 0;
            for (BlockPos3 pos : positions) {
                if (pos == null) continue;
                try {
                    Object result = bindAt.invoke(instance, dim, pos.x, pos.y, pos.z);
                    if (result == null) continue;
                    Object flag = result.getClass().getField("ok").get(result);
                    if (Boolean.TRUE.equals(flag)) ok++;
                } catch (Throwable ignored) {
                    // 单个方块登记失败不影响其它方块，也不影响 gtnhrts 自己的规则保存。
                }
            }
        } catch (Throwable ignored) {
            return 0;
        }
        return ok;
    }

    /**
     * 明确使用某站点（去开它）时发现方块真的不在了 → 通知 rtsforeman 解除登记。
     * 区块未加载或方块还在时返回 false（不做任何事）。
     */
    public static boolean reportMissingOnUse(World world, BlockPos3 pos) {
        if (world == null || pos == null || !resolve() || reportMissingOnUse == null) return false;
        try {
            if (!world.blockExists(pos.x, pos.y, pos.z)) return false;
            boolean gone = world.isAirBlock(pos.x, pos.y, pos.z)
                    || world.getBlock(pos.x, pos.y, pos.z).getMaterial().isLiquid();
            if (!gone) return false;
            Object instance = getInstance.invoke(null);
            if (instance == null) return false;
            Object removed = reportMissingByCoord
                    ? reportMissingOnUse.invoke(instance, pos.x, pos.y, pos.z)
                    : reportMissingOnUse.invoke(instance, pos);
            return Boolean.TRUE.equals(removed);
        } catch (Throwable ignored) {
            return false;
        }
    }
}
