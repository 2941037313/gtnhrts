package com.rtsforeman.legacy.production.recipe;

import com.rtsforeman.legacy.world.BlockPos3;
import com.rtsforeman.legacy.world.StorageAccessConfig;
import com.rtsforeman.legacy.world.WorldStation;

import java.util.List;

import static com.rtsforeman.legacy.client.RtsI18n.zhEn;

/** Explains a failed station match using the last scan, including machines excluded by access rules. */
public final class StationDiagnostics {
    private StationDiagnostics() {}

    private static final List<String> TIERS = List.of("ULV", "LV", "MV", "HV", "EV", "IV", "LuV",
            "ZPM", "UV", "UHV", "UEV", "UIV", "UMV", "UXV", "MAX");

    private static String tier(int level) {
        return (level >= 0 && level < TIERS.size() ? TIERS.get(level) + " " : "") + "T" + level;
    }

    public static String explain(RecipeStep recipe, List<WorldStation> discovered, StorageAccessConfig access, BlockPos3 feet) {
        var slots = StageMetrics.machineSlots(recipe);
        String blocked = null, incompatible = null;
        int bestTier = -1;
        for (WorldStation st : discovered) {
            if (!st.matchesGtMap(recipe.machineId)) continue;
            var reason = access.stationAccess(st, feet);
            if (reason != StorageAccessConfig.Access.ALLOWED) {
                if (blocked == null) blocked = switch (reason) {
                    case NOT_LISTED -> access.isInStorageWhitelist(st.pos)
                            ? zhEn("只加了仓储，请把主机加入机器白名单", "Only storage listed. Allow the machine controller.")
                            : zhEn("主机未加入白名单", "Controller not on allow list");
                    case OUTSIDE_AREA -> zhEn("不在机器工作区", "Outside machine area");
                    case OUT_OF_RANGE -> zhEn("超出范围", "Out of range");
                    case MACHINE_DENIED, STORAGE_DENIED -> zhEn("黑名单禁用", "Blocked by deny list");
                    case ATTACHMENT -> zhEn("附属仓受限", "Port restricted");
                    case LINE, PROTECTED -> zhEn("产线保护", "Line protected");
                    default -> zhEn("权限受限", "Access restricted");
                };
                continue;
            }
            if (st.isUnderpowered()) {
                if (incompatible == null) incompatible = zhEn("蒸汽不足", "Low steam");
                continue;
            }
            bestTier = Math.max(bestTier, st.tier);
            if (st.tier < recipe.minTier) continue;
            if (st.heatCapacity < recipe.requiredHeat) incompatible = zhEn("需炉温 ", "Heat required ")
                    + recipe.requiredHeat + " K" + (st.heatCapacity > 0
                    ? zhEn("，检测到 ", ", detected ") + st.heatCapacity + " K" : "");
            else if (recipe.requiresCleanroom && !st.insideCleanroom) incompatible = zhEn("需超净间", "Cleanroom required");
            else if (!st.supportsCircuit(recipe.requiredCircuit)) incompatible = zhEn("不支持电路设置", "No circuit slot");
            else if (!slots.fits(st, recipe)) {
                if (st.matchesGtMap("gt.recipe.blastfurnace") && slots.itemIn() > 0 && st.inputBuses.isEmpty()) {
                    incompatible = zhEn("未识别到物品输入总线", "Item input bus not found");
                } else if (st.matchesGtMap("gt.recipe.blastfurnace") && slots.itemOut() > 0 && st.outputBuses.isEmpty()) {
                    incompatible = zhEn("未识别到物品输出总线", "Item output bus not found");
                } else if (st.matchesGtMap("gt.recipe.blastfurnace") && slots.fluidIn() > st.getInputFluidTankCapacity()) {
                    incompatible = zhEn("流体输入仓不足", "Insufficient fluid input hatches");
                } else incompatible = zhEn("输入输出槽或仓室不足", "Insufficient slots or hatches");
            }
            else return zhEn("已识别，请重新规划", "Found, replan");
        }
        if (incompatible != null) return incompatible;
        if (bestTier >= 0) return zhEn("配方需 ", "Recipe needs ") + tier(recipe.minTier)
                + zhEn("，可用同类机器最高 ", ", highest accessible tier ") + tier(bestTier);
        return blocked != null ? blocked : zhEn("未识别到机器，请重扫", "Not detected, rescan");
    }
}
