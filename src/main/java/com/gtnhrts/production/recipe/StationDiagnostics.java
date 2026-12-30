package com.gtnhrts.production.recipe;

import com.gtnhrts.world.BlockPos3;
import com.gtnhrts.world.StationType;
import com.gtnhrts.world.StorageAccessConfig;
import com.gtnhrts.world.WorldStation;

import java.util.List;

import static com.gtnhrts.client.RtsI18n.zhEn;

/** Explains a failed station match using the last scan, including machines excluded by access rules. */
public final class StationDiagnostics {
    private StationDiagnostics() {}

    private static final List<String> TIERS = List.of("ULV", "LV", "MV", "HV", "EV", "IV", "LuV",
            "ZPM", "UV", "UHV", "UEV", "UIV", "UMV", "UXV", "MAX");

    public static String tierName(int level) {
        return level >= 0 && level < TIERS.size() ? TIERS.get(level) : "T" + level;
    }

    public static String tier(int level) {
        return (level >= 0 && level < TIERS.size() ? TIERS.get(level) + " " : "") + "T" + level;
    }

    public static String heat(int kelvin) {
        return kelvin > 0 ? kelvin + " K" : zhEn("未知", "Unknown");
    }

    public static String furnace(WorldStation st) {
        String coil = st.blast != null && st.blast.baseHeat() > 0
                ? st.blast.coil() + zhEn("线圈 ", " coil ") + heat(st.blast.baseHeat()) + " · " : "";
        return coil + zhEn("有效炉温 ", "Effective heat ") + heat(st.heatCapacity)
                + (st.blast != null && !st.blast.measured() && st.heatCapacity > 0 ? zhEn("（推算）", " (calculated)") : "");
    }

    /** 解释管理列表中已发现但不参与规划的设备。只读权限，不能把解释结果作为授权。 */
    public static String restriction(WorldStation st, StorageAccessConfig access, BlockPos3 feet) {
        var reason = access.stationAccess(st, feet);
        return switch (reason) {
            case ALLOWED -> "";
            case NOT_LISTED -> access.isInStorageWhitelist(st.pos)
                    ? zhEn("仓储已启用，请在工作区允许使用主机", "Only storage listed. Allow the machine controller.")
                    : zhEn("尚未允许使用主机", "Controller not allowed yet");
            case OUTSIDE_AREA -> zhEn("主机在基地范围外", "Controller outside base boundary");
            case OUT_OF_RANGE -> zhEn("主机超出工作半径", "Controller out of range");
            case MACHINE_DENIED -> zhEn("机器已被拉黑或停用", "Machine blacklisted or disabled");
            case STORAGE_DENIED -> zhEn("机器受仓储设置限制", "Blocked by linked storage rules");
            case ATTACHMENT -> {
                var port = access.restrictedPort(st);
                if (port == null) yield zhEn("仓室绑定已变化，请重新识别", "Bindings changed. Rescan ports");
                String message = switch (access.portAccess(st, port)) {
                    case OUTSIDE_AREA -> zhEn("仓室在基地范围外", "Port outside base boundary");
                    case PROTECTED -> zhEn("仓室在保护区内", "Port is protected");
                    case LINE -> zhEn("仓室由其他产线占用", "Port reserved by another line");
                    case ATTACHMENT -> zhEn("仓室已指定给其他控制器", "Port assigned to another controller");
                    case STORAGE_DENIED -> zhEn("仓室受仓储设置限制", "Port blocked by linked storage rules");
                    default -> zhEn("仓室已被拉黑或停用", "Port blacklisted or disabled");
                };
                yield message + " " + port;
            }
            case LINE -> zhEn("产线专用或已暂停，请检查产线设置", "Reserved or paused. Check line settings");
            case PROTECTED -> zhEn("设备在保护区内", "Protected device");
            default -> st.inspectionFailed() ? st.blast.description() : zhEn("权限受限", "Access restricted");
        };
    }

    public static String explain(RecipeStep recipe, List<WorldStation> discovered, StorageAccessConfig access, BlockPos3 feet) {
        var slots = StageMetrics.machineSlots(recipe);
        String blocked = null, incompatible = null;
        int bestTier = -1, bestHeat = -1;
        String capacity = null;
        for (WorldStation st : discovered) {
            boolean enderIo = st.type == StationType.ENDER_IO && st.machineId.equals(recipe.machineId);
            if (!enderIo && !st.matchesGtMap(recipe.machineId)) continue;
            String reason = restriction(st, access, feet);
            if (!reason.isEmpty()) {
                if (blocked == null) blocked = st.pos + " · " + reason;
                continue;
            }
            if (enderIo && st.extraMachineIds.contains("enderio:furnace_only")) {
                incompatible = zhEn("合金炉处于仅烧炼模式，请切换为仅合金", "Switch the Alloy Smelter from furnace to alloys only");
                continue;
            }
            if (st.isBlastFurnace() && (st.tier < recipe.minTier || st.heatCapacity < recipe.requiredHeat)) {
                if (st.tier > bestTier || st.tier == bestTier && st.heatCapacity > bestHeat) {
                    bestTier = st.tier;
                    bestHeat = st.heatCapacity;
                    String needs = zhEn("该做法需 ", "Method requires ") + tier(recipe.minTier)
                            + (recipe.requiredHeat > 0 ? " · " + heat(recipe.requiredHeat) : "");
                    capacity = needs + "\n" + st.pos + zhEn(" 供电 ", " Power ") + tier(st.tier) + " · " + furnace(st);
                }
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
            else if (!st.setup.allows(recipe)) incompatible = zhEn("产线的电路或产物设置不匹配", "Check line circuit and product filters");
            else if (!slots.fitsPhysical(st, recipe)) {
                if (st.matchesGtMap("gt.recipe.blastfurnace") && (slots.itemIn() > 0 || recipe.requiredCircuit >= 0) && st.inputBuses.isEmpty()) {
                    incompatible = zhEn("未识别到物品输入总线", "Item input bus not found");
                } else if (st.matchesGtMap("gt.recipe.blastfurnace") && slots.itemOut() > 0 && st.outputBuses.isEmpty()) {
                    incompatible = zhEn("未识别到物品输出总线", "Item output bus not found");
                } else if (st.matchesGtMap("gt.recipe.blastfurnace") && slots.fluidIn() > st.getInputFluidTankCapacity()) {
                    incompatible = zhEn("流体输入仓不足", "Insufficient fluid input hatches");
                } else if (st.isBlastFurnace() && slots.fluidOut() > st.outputHatches.size()) {
                    incompatible = zhEn("流体输出仓不足", "Insufficient fluid output hatches");
                } else incompatible = zhEn("输入输出槽或仓室不足", "Insufficient slots or hatches");
            }
            else if (recipe.physical().atStation(st) == null || recipe.physical() != recipe && !slots.fits(st, recipe))
                incompatible = zhEn("请检查产线进料限制和常驻物料", "Check line inputs and installed supplies");
            else return zhEn("已识别，请重新规划", "Found, replan");
        }
        if (incompatible != null) return incompatible;
        if (capacity != null) return blocked == null ? capacity : capacity + "\n" + blocked;
        if (bestTier >= 0) return zhEn("该做法需 ", "Method requires ") + tier(recipe.minTier)
                + zhEn("，可用同类机器最高 ", ", highest accessible tier ") + tier(bestTier);
        if (blocked != null) return blocked;
        return "gt.recipe.blastfurnace".equals(recipe.machineId)
                ? zhEn("未找到工业高炉控制器，请靠近后在工作区重新识别", "No electric blast furnace controller. Move closer and rescan.")
                : zhEn("未识别到机器，请重扫", "Not detected, rescan");
    }
}
