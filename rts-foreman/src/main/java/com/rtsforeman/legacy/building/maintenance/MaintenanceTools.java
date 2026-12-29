package com.rtsforeman.legacy.building.maintenance;

import com.rtsforeman.legacy.production.recipe.ItemKey;
import com.rtsforeman.legacy.world.StationRegistry;

/**
 * S5 P2：维护工具候选与仓储取料口径（与 {@code StageSupplies} / {@code MultiblockProcessAction}
 * 保持一致：带 NBT 的可复用工具箱优先，其次一次性胶带，最后才是软锤）。
 */
public final class MaintenanceTools {
    public static final ItemKey GT_TOOLBOX =
            ItemKey.of("gregtech:gt.Item_Toolbox", ItemKey.WILDCARD_META, "GT Maintenance Toolbox");
    public static final ItemKey IC2_TOOLBOX =
            ItemKey.of("IC2:itemToolbox", ItemKey.WILDCARD_META, "IC2 Toolbox");
    public static final ItemKey DUCT_TAPE =
            ItemKey.of("gregtech:gt.metaitem.01", 32764, "Duct Tape");
    public static final ItemKey SOFT_MALLET =
            ItemKey.of("gregtech:gt.metatool.01", 14, "Soft Mallet");

    private MaintenanceTools() {
    }

    /**
     * 维修工具在仓储里的候选顺序：GT 工具箱 → IC2 工具箱 → 胶带。
     * 仓储里哪个先有就取哪个；都找不到返回 {@code null}（只报告，不取）。
     */
    public static ItemKey pickRepairFetchKey() {
        try {
            StationRegistry reg = StationRegistry.get();
            if (reg == null) return null;
            for (ItemKey key : new ItemKey[] {GT_TOOLBOX, IC2_TOOLBOX, DUCT_TAPE}) {
                if (!reg.findStoragesContaining(key).isEmpty()) return key;
            }
        } catch (Throwable ignored) {
        }
        return null;
    }

    /** 是否需要先取软锤（开机）：仓储有则返回对应 key，否则 null。 */
    public static ItemKey pickMalletFetchKey() {
        try {
            StationRegistry reg = StationRegistry.get();
            if (reg != null && !reg.findStoragesContaining(SOFT_MALLET).isEmpty()) return SOFT_MALLET;
        } catch (Throwable ignored) {
        }
        return null;
    }
}
