package com.rtsforeman.legacy.ai;

import com.rtsforeman.legacy.features.bees.BeeBreedingAutoController;
import com.rtsforeman.legacy.features.crops.CropBreeding;
import com.rtsforeman.legacy.features.crops.CropSeedBank;
import com.rtsforeman.legacy.features.crops.CropsFarmZone;
import com.rtsforeman.legacy.features.crops.CropsFarmZoneStore;
import com.rtsforeman.legacy.features.crops.CropsNhAutoController;
import com.rtsforeman.legacy.features.crops.CropsNhPlanner;
import com.rtsforeman.legacy.features.mining.GtnhOreSimulator;
import com.rtsforeman.legacy.features.mining.MiningManager;
import com.rtsforeman.legacy.features.mining.automation.OreMiningController;
import com.rtsforeman.legacy.features.thaumcraft.Tc4ResearchAutoController;
import com.rtsforeman.legacy.production.lines.ProductionLine;
import com.rtsforeman.legacy.production.lines.ProductionLineStore;
import com.rtsforeman.legacy.world.PassiveBlacklistStore;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.rtsforeman.legacy.building.projection.DemolitionManager;
import com.rtsforeman.legacy.building.projection.GhostProjection;
import com.rtsforeman.legacy.building.projection.ProjectionManager;
import com.rtsforeman.legacy.client.RtsI18n;
import com.rtsforeman.legacy.compat.UnifiedStorageBridge;
import com.rtsforeman.legacy.navigation.control.InputOverrideHandler;
import com.rtsforeman.legacy.production.execution.ProductionJob;
import com.rtsforeman.legacy.production.execution.TaskManager;
import com.rtsforeman.legacy.production.recipe.InGameRecipeSource;
import com.rtsforeman.legacy.production.recipe.ItemKey;
import com.rtsforeman.legacy.production.recipe.ItemKeyAdapter;
import com.rtsforeman.legacy.production.recipe.ProductionPlan;
import com.rtsforeman.legacy.production.recipe.ProductionPlanner;
import com.rtsforeman.legacy.production.recipe.ProductionQueue;
import com.rtsforeman.legacy.world.BlockPos3;
import com.rtsforeman.legacy.world.StationRegistry;
import com.rtsforeman.legacy.world.StationType;
import com.rtsforeman.legacy.world.StorageAccessConfig;
import com.rtsforeman.legacy.world.WorldStation;
import cpw.mods.fml.common.registry.GameData;
import net.minecraft.client.Minecraft;
import net.minecraft.item.Item;
import net.minecraft.item.ItemBlock;
import net.minecraft.item.ItemStack;
import net.minecraftforge.common.util.ForgeDirection;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * 纯客户端 GTNH-RTS 工具执行器，由 {@link AiAgentController}（游戏内 AI 调用）与
 * {@link AiLocalApiServer} 在 Minecraft 客户端线程上安全调用。
 */
public final class AiToolExecutor {

    private static final class ScoredItem {
        final ItemKey key;
        final int score;
        final boolean craftable;
        final int stock;

        ScoredItem(ItemKey key, int score, boolean craftable, int stock) {
            this.key = key;
            this.score = score;
            this.craftable = craftable;
            this.stock = stock;
        }
    }

    private AiToolExecutor() {}

    /** 在 Minecraft 客户端线程上执行 {@code toolName}，并返回紧凑的 UTF-8 JSON 字符串。 */
    public static String executeOnClientThread(String toolName, JsonObject rawArgs) {
        JsonObject args = rawArgs != null ? rawArgs : new JsonObject();
        Minecraft mc = Minecraft.getMinecraft();
        if (mc == null || mc.thePlayer == null || mc.theWorld == null) {
            return errJson(RtsI18n.zhEn("玩家当前未进入世界，无法执行模组操作。",
                    "Player is not currently in a world; cannot execute mod actions."));
        }
        String name = toolName != null ? toolName.trim().toLowerCase(Locale.ROOT) : "";
        try {
            switch (name) {
                case "quest_status":
                case "quest_detect":
                case "quest_submit":
                case "quest_checkbox":
                    if (!cpw.mods.fml.common.Loader.isModLoaded("betterquesting")) {
                        return errJson("BetterQuesting 未加载");
                    }
                    return BetterQuestingTools.execute(mc.thePlayer, name, args).toString();
                case "get_status":
                    return toolGetStatus(mc);
                case "search_items":
                    return toolSearchItems(mc, args);
                case "get_stock":
                    return toolGetStock(mc, args);
                case "scan_stations":
                    return toolScanStations(mc);
                case "index_storages":
                    return toolIndexStorages(args);
                case "plan_craft":
                    return toolPlanCraft(mc, args);
                case "start_craft":
                    return toolStartCraft(mc, args);
                case "fetch_item":
                    return toolFetchItem(mc, args);
                case "deposit_surplus":
                    return toolDepositSurplus(args);
                case "place_projection":
                    return toolPlaceProjection(mc, args);
                case "structurelib_autobuild":
                    return toolStructureLibAutoBuild(args);
                case "demolish_blocks":
                    return toolDemolishBlocks(mc, args);
                case "configure_storage":
                    return toolConfigureStorage(args);
                case "manage_passive_blacklist":
                    return toolManagePassiveBlacklist(args);
                case "resume_interrupted_job":
                    return toolResumeInterruptedJob();
                case "cleanup_machine":
                    return toolCleanupMachine(args);
                case "crops_preview_mutation":
                    return toolCropsPreviewMutation(args);
                case "crops_control":
                    return toolCropsControl(mc, args);
                case "bees_control":
                    return toolBeesControl(args);
                case "tc4_solve_research":
                    return toolTc4SolveResearch(mc);
                case "oresim_find_veins":
                    return toolOreSimFindVeins(mc, args);
                case "oresim_find_oil":
                    return toolOreSimFindOil(mc, args);
                case "oresim_mine_vein":
                    return toolOreSimMineVein(mc, args);
                case "list_production_lines":
                    return toolListProductionLines();
                case "walk_to":
                    return toolWalkTo(args);
                case "stop_all":
                    return toolStopAll();
                default:
                    // 所有 autobuild_* 工具（含 S7 的 creative / tree / pattern）统一走外部操作桥。
                    if (AutoBuildTools.isAutoBuildTool(name)) {
                        return AutoBuildTools.execute(mc, name, args);
                    }
                    return errJson(RtsI18n.zhEn("未知工具: ", "Unknown tool: ") + toolName);
            }
        } catch (Throwable t) {
            return errJson(RtsI18n.zhEn("工具 " + name + " 执行异常: ", "Tool " + name + " execution failed: ")
                    + t.getClass().getSimpleName() + ": " + t.getMessage());
        }
    }

    /** 每轮 AI 对话时注入到大模型系统提示词中的单段式精简实时上下文。 */
    public static String buildCompactContextSummary(Minecraft mc) {
        if (mc == null || mc.thePlayer == null || mc.theWorld == null) return RtsI18n.zhEn("未在世界中", "Not in world");
        BlockPos3 feet = InputOverrideHandler.getPlayerFeet(mc.thePlayer);
        int dim = mc.theWorld.provider != null ? mc.theWorld.provider.dimensionId : 0;
        TaskManager tm = TaskManager.get();
        StringBuilder sb = new StringBuilder();
        sb.append(RtsI18n.zhEn("玩家坐标: (", "Player Pos: (")).append(feet.x).append(", ").append(feet.y).append(", ").append(feet.z)
                .append(") dim=").append(dim);
        sb.append(RtsI18n.zhEn(" | 自动任务运行中: ", " | Auto Task Active: ")).append(tm.isAutoControlActive());
        sb.append(RtsI18n.zhEn(" | AE2无线终端: ", " | AE2 Wireless Terminal: ")).append(UnifiedStorageBridge.hasLinkedWirelessTerminal(mc.thePlayer));
        sb.append(RtsI18n.zhEn(" | 已发现站点: ", " | Discovered Stations: ")).append(StationRegistry.get().getStations().size());
        sb.append(RtsI18n.zhEn(" | 待建投影: ", " | Queued Projections: ")).append(ProjectionManager.get().size());
        sb.append(RtsI18n.zhEn(" | 待拆队列: ", " | Queued Demolitions: ")).append(DemolitionManager.get().size());
        sb.append(RtsI18n.zhEn(" | 箱子配置: ", " | Storage Config: ")).append(StorageAccessConfig.get().getStatusSummary());
        if (tm.getActiveJob() != null) {
            sb.append(RtsI18n.zhEn(" | 当前合成: ", " | Active Craft: ")).append(tm.getActiveJob().getCurrentStepText());
        }
        return sb.toString();
    }

    private static String toolGetStatus(Minecraft mc) {
        BlockPos3 feet = InputOverrideHandler.getPlayerFeet(mc.thePlayer);
        int dim = mc.theWorld.provider != null ? mc.theWorld.provider.dimensionId : 0;
        TaskManager tm = TaskManager.get();
        JsonObject out = okObj();
        JsonObject pos = new JsonObject();
        pos.addProperty("x", feet.x);
        pos.addProperty("y", feet.y);
        pos.addProperty("z", feet.z);
        pos.addProperty("dim", dim);
        out.add("playerPos", pos);
        out.addProperty("autoActive", tm.isAutoControlActive());
        out.addProperty("lastNotice", tm.getLastNotice());
        out.addProperty("hasAe2WirelessTerminal", UnifiedStorageBridge.hasLinkedWirelessTerminal(mc.thePlayer));
        out.addProperty("stationCount", StationRegistry.get().getStations().size());
        out.addProperty("readableStorageCount", StationRegistry.get().getStorageContentsSnapshot().size());
        out.addProperty("queuedProjections", ProjectionManager.get().size());
        out.addProperty("queuedDemolitions", DemolitionManager.get().size());
        out.addProperty("storageConfig", StorageAccessConfig.get().getStatusSummary());
        out.addProperty("hasRecoverableJob", tm.hasRecoverableJob());
        if (tm.hasRecoverableJob()) {
            out.addProperty("recoverableSummary", tm.getRecoverySummary());
        }
        out.addProperty("cropsActive", com.rtsforeman.legacy.features.crops.CropsNhAutoController.get().isActive());
        out.addProperty("cropsStatus", com.rtsforeman.legacy.features.crops.CropsNhAutoController.get().getStatusText());
        out.addProperty("beesActive", com.rtsforeman.legacy.features.bees.BeeBreedingAutoController.get().isActive());
        out.addProperty("beesStatus", com.rtsforeman.legacy.features.bees.BeeBreedingAutoController.get().getStatusText());
        out.addProperty("tc4Busy", com.rtsforeman.legacy.features.thaumcraft.Tc4ResearchAutoController.get().isBusy());
        out.addProperty("oreSimHasSeed", com.rtsforeman.legacy.features.mining.MiningManager.get().hasSeed());
        out.addProperty("oreMinerActive", com.rtsforeman.legacy.features.mining.MiningManager.get().getMiner().isActive());
        out.addProperty("oreMinerStatus", com.rtsforeman.legacy.features.mining.MiningManager.get().getMiner().getStatusText());
        out.addProperty("productionLineCount", com.rtsforeman.legacy.production.lines.ProductionLineStore.get().size());
        ProductionJob job = tm.getActiveJob();
        if (job != null) {
            JsonObject jo = new JsonObject();
            jo.addProperty("state", job.getState().name());
            jo.addProperty("target", job.getPlan().target.displayName);
            jo.addProperty("count", job.getPlan().targetCount);
            jo.addProperty("step", job.getCurrentStepText());
            out.add("activeJob", jo);
        }
        return out.toString();
    }

    private static String toolSearchItems(Minecraft mc, JsonObject args) {
        String query = getString(args, "query", "").trim();
        int limit = clamp(getInt(args, "limit", 12), 1, 30);
        if (query.isEmpty()) {
            return errJson(RtsI18n.zhEn("缺少搜索关键词 query", "Missing search keyword 'query'"));
        }
        List<ScoredItem> ranked = searchItemsRanked(mc, query, limit);
        JsonObject out = okObj();
        out.addProperty("query", query);
        out.addProperty("count", ranked.size());
        JsonArray arr = new JsonArray();
        for (ScoredItem si : ranked) {
            arr.add(itemToJson(si.key, si.craftable, si.stock, si.score));
        }
        out.add("matches", arr);
        return out.toString();
    }

    private static String toolGetStock(Minecraft mc, JsonObject args) {
        String query = getString(args, "query", "").trim();
        int limit = clamp(getInt(args, "limit", 20), 1, 50);
        Map<ItemKey, Integer> stock = StationRegistry.get().collectAvailableStock(mc.thePlayer);
        List<Map.Entry<ItemKey, Integer>> list = new ArrayList<>();
        for (Map.Entry<ItemKey, Integer> e : stock.entrySet()) {
            if (e.getKey() == null || e.getValue() == null || e.getValue() <= 0) continue;
            if (!query.isEmpty()) {
                int sc = AiToolSchema.scoreItemSearchMatch(query, e.getKey().displayName,
                        e.getKey().registryId, e.getKey().meta, false, e.getValue());
                if (sc <= 0) continue;
            }
            list.add(e);
        }
        list.sort((a, b) -> Integer.compare(b.getValue(), a.getValue()));
        JsonObject out = okObj();
        out.addProperty("totalMatchedTypes", list.size());
        JsonArray arr = new JsonArray();
        for (int i = 0; i < Math.min(limit, list.size()); i++) {
            Map.Entry<ItemKey, Integer> e = list.get(i);
            JsonObject row = new JsonObject();
            row.addProperty("name", e.getKey().displayName);
            row.addProperty("registryId", e.getKey().registryId);
            row.addProperty("meta", e.getKey().meta);
            row.addProperty("count", e.getValue());
            arr.add(row);
        }
        out.add("items", arr);
        return out.toString();
    }

    private static String toolScanStations(Minecraft mc) {
        int total = StationRegistry.get().scanAroundPlayer();
        Map<StationType, Integer> byType = new LinkedHashMap<>();
        for (WorldStation ws : StationRegistry.get().getStations()) {
            byType.merge(ws.type, 1, Integer::sum);
        }
        JsonObject out = okObj();
        out.addProperty("totalStations", total);
        JsonObject counts = new JsonObject();
        for (Map.Entry<StationType, Integer> e : byType.entrySet()) {
            counts.addProperty(e.getKey().name(), e.getValue());
        }
        out.add("byType", counts);
        return out.toString();
    }

    private static String toolIndexStorages(JsonObject args) {
        boolean refreshWireless = getBool(args, "refreshWireless", true);
        boolean started = TaskManager.get().startStorageIndex(refreshWireless);
        JsonObject out = okObj();
        out.addProperty("started", started);
        out.addProperty("notice", TaskManager.get().getLastNotice());
        return out.toString();
    }

    private static String toolPlanCraft(Minecraft mc, JsonObject args) {
        ResolvedItem res = resolveTargetItem(mc, args);
        if (res.errorJson != null) return res.errorJson;
        int count = clamp(getInt(args, "count", 1), 1, 1024);

        StationRegistry.get().scanAroundPlayer();
        BlockPos3 feet = InputOverrideHandler.getPlayerFeet(mc.thePlayer);
        List<WorldStation> stations = StationRegistry.get().getStationsSortedByDistance(feet);
        Map<ItemKey, Integer> stock = StationRegistry.get().collectAvailableStock(mc.thePlayer);

        ProductionPlan plan = ProductionPlanner.plan(
                res.key, count, true, stock, stations,
                InGameRecipeSource.get(), ProductionQueue.get().getEffectivePinnedRecipes(res.key, count),
                ItemKeyAdapter.getUniversalFluidCellKey());

        JsonObject out = okObj();
        out.addProperty("craftable", plan.success);
        out.addProperty("targetName", res.key.displayName);
        out.addProperty("registryId", res.key.registryId);
        out.addProperty("meta", res.key.meta);
        out.addProperty("count", count);
        out.addProperty("summary", plan.summary);
        addPlanStages(out, plan);
        JsonArray missing = new JsonArray();
        for (ProductionPlan.MissingRequirement mr : plan.missing) {
            JsonObject mo = new JsonObject();
            mo.addProperty("item", mr.item != null ? mr.item.displayName : "?");
            mo.addProperty("registryId", mr.item != null ? mr.item.registryId : "");
            mo.addProperty("meta", mr.item != null ? mr.item.meta : 0);
            mo.addProperty("amount", mr.missingCount);
            mo.addProperty("reason", mr.reason != null ? mr.reason : "");
            missing.add(mo);
        }
        out.add("missing", missing);
        return out.toString();
    }

    private static void addPlanStages(JsonObject out, ProductionPlan plan) {
        JsonArray stages = new JsonArray();
        JsonArray timings = new JsonArray();
        for (ProductionPlan.PlannedStage stage : plan.stages) {
            stages.add(new com.google.gson.JsonPrimitive(stage.toString()));
            JsonObject timing = new JsonObject();
            timing.addProperty("stage", stage.stageIndex + 1);
            timing.addProperty("recipeTicksPerBatch", stage.recipe.durationTicks);
            timing.addProperty("batches", stage.batches);
            timing.addProperty("estimatedProcessingTicks", stage.estimatedDurationTicks());
            timings.add(timing);
        }
        out.add("stages", stages);
        out.add("stageTimings", timings);
    }

    private static String toolStartCraft(Minecraft mc, JsonObject args) {
        ResolvedItem res = resolveTargetItem(mc, args);
        if (res.errorJson != null) return res.errorJson;
        int count = clamp(getInt(args, "count", 1), 1, 1024);

        boolean started = TaskManager.get().startProduction(res.key, count);
        JsonObject out = new JsonObject();
        out.addProperty("ok", started);
        out.addProperty("started", started);
        out.addProperty("targetName", res.key.displayName);
        out.addProperty("registryId", res.key.registryId);
        out.addProperty("meta", res.key.meta);
        out.addProperty("count", count);
        out.addProperty("notice", TaskManager.get().getLastNotice());
        ProductionJob job = TaskManager.get().getActiveJob();
        if (job != null && job.getPlan() != null) {
            addPlanStages(out, job.getPlan());
        } else if (!started) {
            // 提供精确的缺失材料明细，以便 AI 向玩家清晰说明所缺物品！
            StationRegistry.get().scanAroundPlayer();
            BlockPos3 feet = InputOverrideHandler.getPlayerFeet(mc.thePlayer);
            ProductionPlan diag = ProductionPlanner.plan(
                    res.key, count, true,
                    StationRegistry.get().collectAvailableStock(mc.thePlayer),
                    StationRegistry.get().getStationsSortedByDistance(feet),
                    InGameRecipeSource.get(), ProductionQueue.get().getEffectivePinnedRecipes(res.key, count),
                    ItemKeyAdapter.getUniversalFluidCellKey());
            JsonArray missing = new JsonArray();
            for (ProductionPlan.MissingRequirement mr : diag.missing) {
                JsonObject mo = new JsonObject();
                mo.addProperty("item", mr.item != null ? mr.item.displayName : "?");
                mo.addProperty("amount", mr.missingCount);
                mo.addProperty("reason", mr.reason != null ? mr.reason : "");
                missing.add(mo);
            }
            out.add("missing", missing);
        }
        return out.toString();
    }

    private static String toolFetchItem(Minecraft mc, JsonObject args) {
        ResolvedItem res = resolveTargetItem(mc, args);
        if (res.errorJson != null) return res.errorJson;
        int count = clamp(getInt(args, "count", 1), 1, 2304);
        boolean ok = TaskManager.get().startFetchFromStorage(res.key, count);
        JsonObject out = new JsonObject();
        out.addProperty("ok", ok);
        out.addProperty("targetName", res.key.displayName);
        out.addProperty("count", count);
        out.addProperty("notice", TaskManager.get().getLastNotice());
        return out.toString();
    }

    private static String toolDepositSurplus(JsonObject args) {
        int slots = clamp(getInt(args, "targetFreeSlots", 16), 4, 34);
        boolean ok = TaskManager.get().startDepositSurplusToChest(slots);
        JsonObject out = new JsonObject();
        out.addProperty("ok", ok);
        out.addProperty("notice", TaskManager.get().getLastNotice());
        return out.toString();
    }

    private static String toolPlaceProjection(Minecraft mc, JsonObject args) {
        if (!args.has("x") || !args.has("y") || !args.has("z")) {
            return errJson(RtsI18n.zhEn("缺少目标坐标 x, y, z", "Missing target coordinates x, y, z"));
        }
        ResolvedItem res = resolveTargetItem(mc, args);
        if (res.errorJson != null) return res.errorJson;
        ItemStack proto = ItemKeyAdapter.toStack(res.key);
        if (proto == null || !(proto.getItem() instanceof ItemBlock)) {
            return errJson(res.key.displayName + RtsI18n.zhEn(" 不是可放置的方块物品。", " is not a placeable block item."));
        }
        int x = getInt(args, "x", 0);
        int y = getInt(args, "y", 64);
        int z = getInt(args, "z", 0);
        ForgeDirection facing = parseFacing(getString(args, "facing", "NORTH"));
        ProjectionManager.get().setAutoBuildEnabled(true);
        GhostProjection gp = ProjectionManager.get().addProjection(
                mc.theWorld, new BlockPos3(x, y, z), proto, facing, "", true);
        JsonObject out = new JsonObject();
        out.addProperty("ok", gp != null);
        out.addProperty("targetName", res.key.displayName);
        out.addProperty("pos", "(" + x + ", " + y + ", " + z + ")");
        out.addProperty("facing", facing.name());
        out.addProperty("queuedProjections", ProjectionManager.get().size());
        return out.toString();
    }

    private static String toolStructureLibAutoBuild(JsonObject args) {
        if (!args.has("x") || !args.has("y") || !args.has("z")) {
            return errJson(RtsI18n.zhEn("缺少控制器坐标 x, y, z", "Missing controller coordinates x, y, z"));
        }
        BlockPos3 pos = new BlockPos3(getInt(args, "x", 0), getInt(args, "y", 64), getInt(args, "z", 0));
        int maxClicks = clamp(getInt(args, "maxClicks", 40), 1, 200);
        boolean ok = TaskManager.get().startStructureLibAutoBuild(pos, maxClicks);
        JsonObject out = new JsonObject();
        out.addProperty("ok", ok);
        out.addProperty("pos", pos.toString());
        out.addProperty("notice", TaskManager.get().getLastNotice());
        return out.toString();
    }

    private static String toolDemolishBlocks(Minecraft mc, JsonObject args) {
        if (!args.has("x1") || !args.has("y1") || !args.has("z1")) {
            return errJson(RtsI18n.zhEn("缺少起点坐标 x1, y1, z1", "Missing start coordinates x1, y1, z1"));
        }
        int x1 = getInt(args, "x1", 0);
        int y1 = getInt(args, "y1", 64);
        int z1 = getInt(args, "z1", 0);
        DemolitionManager.get().setAutoDemolishEnabled(true);
        int added;
        if (args.has("x2") && args.has("y2") && args.has("z2")) {
            BlockPos3 a = new BlockPos3(x1, y1, z1);
            BlockPos3 b = new BlockPos3(getInt(args, "x2", x1), getInt(args, "y2", y1), getInt(args, "z2", z1));
            added = DemolitionManager.get().addBox(mc.theWorld, a, b, true);
        } else {
            DemolitionManager.DemolitionTarget dt =
                    DemolitionManager.get().addTarget(mc.theWorld, new BlockPos3(x1, y1, z1), true);
            added = dt != null ? 1 : 0;
        }
        JsonObject out = okObj();
        out.addProperty("added", added);
        out.addProperty("queueSize", DemolitionManager.get().size());
        return out.toString();
    }

    private static String toolConfigureStorage(JsonObject args) {
        StorageAccessConfig cfg = StorageAccessConfig.get();
        if (getBool(args, "clearWhitelist", false)) cfg.clearWhitelist();
        if (getBool(args, "clearBlacklist", false)) cfg.clearBlacklist();
        if (args.has("mode") && !args.get("mode").isJsonNull()) {
            cfg.setFilterMode(StorageAccessConfig.StorageFilterMode.fromString(args.get("mode").getAsString()));
        }
        if (args.has("radius") && !args.get("radius").isJsonNull()) {
            cfg.setStorageScanRadius(args.get("radius").getAsInt());
        }
        if (args.has("verticalRadius") && !args.get("verticalRadius").isJsonNull()) {
            cfg.setStorageScanVerticalRadius(args.get("verticalRadius").getAsInt());
        }
        if (args.has("whitelistRespectsRange") && !args.get("whitelistRespectsRange").isJsonNull()) {
            cfg.setWhitelistRespectsRange(args.get("whitelistRespectsRange").getAsBoolean());
        }
        if (args.has("hybridIncludeInRange") && !args.get("hybridIncludeInRange").isJsonNull()) {
            cfg.setHybridIncludeInRange(args.get("hybridIncludeInRange").getAsBoolean());
        }
        if (args.has("allowAe2InWhitelist") && !args.get("allowAe2InWhitelist").isJsonNull()) {
            cfg.setAllowAe2WirelessInWhitelistMode(args.get("allowAe2InWhitelist").getAsBoolean());
        }
        BlockPos3 wlPos = parsePosCsv(getString(args, "addWhitelistPos", ""));
        if (wlPos != null) cfg.addWhitelistBlock(wlPos);
        BlockPos3 blPos = parsePosCsv(getString(args, "addBlacklistPos", ""));
        if (blPos != null) cfg.addBlacklistBlock(blPos);
        PassiveBlacklistStore.Region wlReg = parseRegionCsv(
                getString(args, "addWhitelistRegion", ""), RtsI18n.zhEn("AI白名单区", "AI Whitelist Zone"));
        if (wlReg != null) cfg.addWhitelistRegion(wlReg);
        PassiveBlacklistStore.Region blReg = parseRegionCsv(
                getString(args, "addBlacklistRegion", ""), RtsI18n.zhEn("AI黑名单区", "AI Blacklist Zone"));
        if (blReg != null) cfg.addBlacklistRegion(blReg);
        JsonObject out = okObj();
        out.addProperty("storageConfig", cfg.getStatusSummary());
        out.addProperty("readableStorageCount", StationRegistry.get().getStorageContentsSnapshot().size());
        return out.toString();
    }

    private static String toolManagePassiveBlacklist(JsonObject args) {
        String action = getString(args, "action", "list").trim().toLowerCase(Locale.ROOT);
        PassiveBlacklistStore store = PassiveBlacklistStore.get();
        store.ensureLoadedCurrent();
        JsonObject out = okObj();
        switch (action) {
            case "add_block":
                store.addBlock(new BlockPos3(getInt(args, "x", 0), getInt(args, "y", 64), getInt(args, "z", 0)));
                break;
            case "remove_block":
                store.removeBlock(new BlockPos3(getInt(args, "x", 0), getInt(args, "y", 64), getInt(args, "z", 0)));
                break;
            case "add_region":
                store.addRegion(new PassiveBlacklistStore.Region(
                        getString(args, "label", RtsI18n.zhEn("被动产线区", "Passive Line Zone")),
                        getInt(args, "x", 0), getInt(args, "y", 64), getInt(args, "z", 0),
                        getInt(args, "x2", getInt(args, "x", 0)),
                        getInt(args, "y2", getInt(args, "y", 64)),
                        getInt(args, "z2", getInt(args, "z", 0))));
                break;
            case "clear_regions":
                store.clearRegions();
                break;
            case "list":
            default:
                break;
        }
        out.addProperty("totalEntries", store.totalEntryCount());
        JsonArray blkArr = new JsonArray();
        for (BlockPos3 p : store.getBlockedPositions()) {
            blkArr.add(new com.google.gson.JsonPrimitive(p.toString()));
        }
        out.add("blockedBlocks", blkArr);
        JsonArray regArr = new JsonArray();
        for (PassiveBlacklistStore.Region r : store.getBlockedRegions()) {
            regArr.add(new com.google.gson.JsonPrimitive(r.toString()));
        }
        out.add("blockedRegions", regArr);
        return out.toString();
    }

    private static String toolResumeInterruptedJob() {
        boolean ok = TaskManager.get().resumeInterruptedJob();
        JsonObject out = new JsonObject();
        out.addProperty("ok", ok);
        out.addProperty("notice", TaskManager.get().getLastNotice());
        return out.toString();
    }

    private static String toolCleanupMachine(JsonObject args) {
        BlockPos3 pos = new BlockPos3(getInt(args, "x", 0), getInt(args, "y", 64), getInt(args, "z", 0));
        WorldStation st = StationRegistry.get().getStationAt(pos);
        if (st == null) {
            StationRegistry.get().scanAroundPlayer();
            st = StationRegistry.get().getStationAt(pos);
        }
        if (st == null) {
            return errJson(RtsI18n.zhEn("坐标 " + pos + " 未发现可清理的机器站点。",
                    "No cleanable machine station found at " + pos + "."));
        }
        boolean ok = TaskManager.get().cleanupStation(st);
        JsonObject out = new JsonObject();
        out.addProperty("ok", ok);
        out.addProperty("station", st.displayName);
        out.addProperty("notice", TaskManager.get().getLastNotice());
        return out.toString();
    }

    private static String toolCropsPreviewMutation(JsonObject args) {
        String target = getString(args, "targetCrop", "").trim();
        if (target.isEmpty()) return errJson(RtsI18n.zhEn("缺少 targetCrop 参数。", "Missing 'targetCrop' parameter."));
        String zoneId = getString(args, "zoneId", "").trim();
        CropsFarmZone zone = zoneId.isEmpty() ? null
                : CropsFarmZoneStore.get().getZone(zoneId);
        CropsNhAutoController.MutationPlanSummary plan =
                CropsNhAutoController.get().previewMutationPlan(target, zone);
        JsonObject out = okObj();
        out.addProperty("targetCrop", plan.targetCrop);
        out.addProperty("reachable", plan.reachable);
        out.addProperty("alreadyOwned", plan.alreadyOwned);
        out.addProperty("summary", plan.summaryText);
        JsonArray chainArr = new JsonArray();
        for (CropsNhPlanner.CropMutationEdge edge : plan.chain) {
            chainArr.add(new com.google.gson.JsonPrimitive(edge.toString()));
        }
        out.add("chain", chainArr);
        JsonArray subArr = new JsonArray();
        for (ItemKey ss : plan.requiredSubSoils) {
            subArr.add(new com.google.gson.JsonPrimitive(ss.displayName + " (" + ss.registryId + "@" + ss.meta + ")"));
        }
        out.add("requiredSubSoils", subArr);
        return out.toString();
    }

    private static String toolCropsControl(Minecraft mc, JsonObject args) {
        String action = getString(args, "action", "status").trim().toLowerCase(Locale.ROOT);
        CropsNhAutoController ctrl = CropsNhAutoController.get();
        if ("stop".equals(action)) {
            ctrl.stop();
            JsonObject out = okObj();
            out.addProperty("stopped", true);
            return out.toString();
        }
        if ("pause".equals(action)) {
            ctrl.pauseBreeding();
            return toolCropsControl(mc, new JsonObject());
        }
        if ("resume".equals(action)) {
            if (!ctrl.resumeBreeding()) return errJson(ctrl.getStatusText());
            return toolCropsControl(mc,new JsonObject());
        }
        if ("seed_bank".equals(action)) {
            JsonObject result = okObj();
            JsonArray rows = new JsonArray();
            for (String row : CropSeedBank.list(mc))
                rows.add(new com.google.gson.JsonPrimitive(row));
            result.add("seeds",rows);
            return result.toString();
        }
        if ("list_zones".equals(action)) {
            JsonObject out = okObj();
            JsonArray arr = new JsonArray();
            for (CropsFarmZone z : CropsFarmZoneStore.get().getAllZones()) {
                JsonObject zo = new JsonObject();
                zo.addProperty("id", z.id);
                zo.addProperty("name", z.name);
                zo.addProperty("bounds", "[" + z.minX + "," + z.minZ + " -> " + z.maxX + "," + z.maxZ + "] y=" + z.y);
                arr.add(zo);
            }
            out.add("zones", arr);
            return out.toString();
        }
        if ("status".equals(action)) {
            JsonObject out = okObj();
            out.addProperty("available", com.rtsforeman.legacy.features.crops.CropsNhAutoController.isAvailable());
            out.addProperty("active", ctrl.isActive());
            out.addProperty("buildingFarm", ctrl.isBuildingFarm());
            out.addProperty("checkpoint", ctrl.hasCheckpoint());
            out.addProperty("mode", ctrl.getMode().name());
            out.addProperty("stage", ctrl.getCurrentStageLabel());
            out.addProperty("status", ctrl.getStatusText());
            return out.toString();
        }

        String targetCrop = getString(args, "targetCrop", "").trim();
        if (targetCrop.isEmpty()) return errJson(RtsI18n.zhEn("缺少 targetCrop 参数。", "Missing 'targetCrop' parameter."));
        // 沿用旧接口的参数名，三个数值都表示最低要求。
        int minGr = CropBreeding.clampGrowth(getInt(args, "maxGr", 21));
        int minGa = clamp(getInt(args, "maxGa", 31), 1, 31);
        int minRe = clamp(getInt(args, "maxRe", 1), 1, 31);
        boolean alsoStat = getBool(args, "alsoStatLevelAfter", false);

        boolean ok;
        if (ctrl.isActive()) return errJson("请先停止当前育种任务");
        if ("start_parallel".equals(action)) {
            java.util.List<CropsFarmZone> zones = new java.util.ArrayList<>();
            for (String id : getString(args,"zoneIds","").split(","))
                zones.add(CropsFarmZoneStore.get().getZone(id.trim()));
            ok = ctrl.startParallel(zones,targetCrop,alsoStat,minGr,minGa,minRe);
        } else if ("start_mutate".equals(action)) {
            ok = ctrl.startAutoMutation(targetCrop);
        } else if ("start_stat".equals(action)) {
            ok = ctrl.startStatLeveling(targetCrop, minGr, minGa, minRe);
        } else if ("start_zone_mutate".equals(action) || "start_zone_stat".equals(action)) {
            String zoneId = getString(args, "zoneId", "").trim();
            CropsFarmZone zone = !zoneId.isEmpty()
                    ? CropsFarmZoneStore.get().getZone(zoneId) : null;
            if (zone == null) {
                if (args.has("x1") && args.has("z1") && args.has("x2") && args.has("z2")) {
                    BlockPos3 feet = InputOverrideHandler.getPlayerFeet(mc.thePlayer);
                    int cy = getInt(args, "y", feet.y);
                    String zid = zoneId.isEmpty() ? ("ai_farm_" + (System.currentTimeMillis() % 10000)) : zoneId;
                    zone = new CropsFarmZone(zid, zid,
                            getInt(args, "x1", feet.x - 1), getInt(args, "z1", feet.z - 1),
                            getInt(args, "x2", feet.x + 1), getInt(args, "z2", feet.z + 1), cy, null);
                } else {
                    return errJson(RtsI18n.zhEn("未找到 zoneId，请提供已保存的 zoneId 或农田坐标 x1, z1, x2, z2, y（至少 3x3）。",
                            "Farm zoneId not found; please provide a saved zoneId or farm coordinates x1, z1, x2, z2, y (at least 3x3)."));
                }
            }
            if (!zone.isValid()) {
                return errJson(RtsI18n.zhEn("农田区域无效（必须至少 3x3 且 Y 在 3..250）。",
                        "Invalid farm zone (must be at least 3x3 with Y in 3..250)."));
            }
            ok = "start_zone_mutate".equals(action)
                    ? ctrl.startAutoMutationInZone(zone, targetCrop, alsoStat, minGr, minGa, minRe)
                    : ctrl.startAutoStatLevelInZone(zone, targetCrop, minGr, minGa, minRe);
        } else {
            return errJson(RtsI18n.zhEn("未知 crops_control 操作: ", "Unknown crops_control action: ") + action);
        }
        JsonObject out = new JsonObject();
        out.addProperty("ok", ok);
        out.addProperty("status", ctrl.getStatusText());
        return out.toString();
    }

    private static String toolBeesControl(JsonObject args) {
        String action = getString(args, "action", "status").trim().toLowerCase(Locale.ROOT);
        BeeBreedingAutoController bees = BeeBreedingAutoController.get();
        if ("stop".equals(action)) {
            bees.stop();
            JsonObject out = okObj();
            out.addProperty("stopped", true);
            return out.toString();
        }
        if ("start".equals(action)) {
            String species = getString(args, "targetSpecies", "").trim();
            if (species.isEmpty()) return errJson(RtsI18n.zhEn("缺少 targetSpecies 目标蜂种名称。", "Missing 'targetSpecies' bee species name."));
            boolean ok = bees.startBreeding(species);
            JsonObject out = new JsonObject();
            out.addProperty("ok", ok);
            out.addProperty("status", bees.getStatusText());
            return out.toString();
        }
        JsonObject out = okObj();
        out.addProperty("available", com.rtsforeman.legacy.features.bees.BeeBreedingAutoController.isAvailable());
        out.addProperty("active", bees.isActive());
        out.addProperty("generationsCompleted", bees.getGenerationsCompleted());
        out.addProperty("status", bees.getStatusText());
        return out.toString();
    }

    private static String toolTc4SolveResearch(Minecraft mc) {
        Tc4ResearchAutoController tc4 = Tc4ResearchAutoController.get();
        boolean ok = tc4.solveOpenResearchTable(mc);
        JsonObject out = new JsonObject();
        out.addProperty("ok", ok);
        out.addProperty("status", tc4.getLastStatus());
        return out.toString();
    }

    private static String toolOreSimFindVeins(Minecraft mc, JsonObject args) {
        MiningManager mgr = MiningManager.get();
        if (!mgr.hasSeed()) {
            return errJson(RtsI18n.zhEn("OreSim 尚未配置世界种子，无法预测矿脉（请先在 OreSim 中设置种子或运行 SeedCracker）。",
                    "OreSim world seed is not configured; cannot predict veins (set seed in OreSim or run SeedCracker first)."));
        }
        String query = getString(args, "query", "").trim();
        int rad = clamp(getInt(args, "radiusChunks", 24), 4, 64);
        int maxRes = clamp(getInt(args, "maxResults", 10), 1, 20);
        int dimId = mc.theWorld.provider != null ? mc.theWorld.provider.dimensionId : 0;
        String dimName = GtnhOreSimulator.getDimensionName(mc.theWorld);
        List<GtnhOreSimulator.VeinSearchResult> hits =
                GtnhOreSimulator.findNearestVeins(
                        mgr.getActiveSeed(), dimId, dimName,
                        mc.thePlayer.posX, mc.thePlayer.posZ, rad, query, maxRes, mc.theWorld);
        JsonObject out = okObj();
        out.addProperty("dimension", dimName);
        out.addProperty("count", hits.size());
        JsonArray arr = new JsonArray();
        for (GtnhOreSimulator.VeinSearchResult r : hits) {
            JsonObject vo = new JsonObject();
            vo.addProperty("name", r.roll.vein.displayName);
            vo.addProperty("internalName", r.roll.vein.internalName);
            vo.addProperty("x", r.roll.centerBlockX());
            vo.addProperty("y", r.roll.centerBlockY());
            vo.addProperty("z", r.roll.centerBlockZ());
            vo.addProperty("distanceBlocks", Math.round(r.distanceBlocks));
            arr.add(vo);
        }
        out.add("veins", arr);
        return out.toString();
    }

    private static String toolOreSimFindOil(Minecraft mc, JsonObject args) {
        MiningManager mgr = MiningManager.get();
        if (!mgr.hasWorldSeed()) {
            return errJson(RtsI18n.zhEn("油田预测需要完整世界种子，S48 只能预测矿脉。",
                    "Oil predictions require a full world seed. S48 only supports ore prediction."));
        }
        String query = getString(args, "query", "").trim();
        int rad = clamp(getInt(args, "radiusRegions", 3), 1, 8);
        int maxRes = clamp(getInt(args, "maxResults", 8), 1, 16);
        int dimId = mc.theWorld.provider != null ? mc.theWorld.provider.dimensionId : 0;
        List<GtnhOreSimulator.PredictedOilField> fields =
                GtnhOreSimulator.findNearestOilFields(
                        mgr.getActiveSeed(), dimId, mc.thePlayer.posX, mc.thePlayer.posZ, rad, query, maxRes);
        JsonObject out = okObj();
        out.addProperty("count", fields.size());
        JsonArray arr = new JsonArray();
        for (GtnhOreSimulator.PredictedOilField f : fields) {
            JsonObject fo = new JsonObject();
            fo.addProperty("fluid", f.fluidDisplayName);
            fo.addProperty("chunkX", f.chunkX);
            fo.addProperty("chunkZ", f.chunkZ);
            fo.addProperty("blockX", (f.chunkX << 4) + 8);
            fo.addProperty("blockZ", (f.chunkZ << 4) + 8);
            fo.addProperty("litersPerCycle", f.litersPerCycle);
            fo.addProperty("distanceBlocks", Math.round(f.distanceBlocks));
            arr.add(fo);
        }
        out.add("oilFields", arr);
        return out.toString();
    }

    private static String toolOreSimMineVein(Minecraft mc, JsonObject args) {
        String action = getString(args, "action", "status").trim().toLowerCase(Locale.ROOT);
        MiningManager mgr = MiningManager.get();
        OreMiningController miner = mgr.getMiner();
        if ("stop".equals(action)) {
            miner.stop(true);
            JsonObject out = okObj();
            out.addProperty("stopped", true);
            return out.toString();
        }
        if ("status".equals(action)) {
            JsonObject out = okObj();
            out.addProperty("active", miner.isActive());
            out.addProperty("state", miner.getState().name());
            out.addProperty("minedCount", miner.getMinedCount());
            out.addProperty("status", miner.getStatusText());
            return out.toString();
        }
        if (!"start".equals(action)) {
            return errJson(RtsI18n.zhEn("未知 oresim_mine_vein 操作: ", "Unknown oresim_mine_vein action: ") + action);
        }
        if (!mgr.hasSeed()) {
            return errJson(RtsI18n.zhEn("OreSim 尚未配置世界种子，请先设置种子。",
                    "OreSim world seed is not configured; please set a seed first."));
        }
        String query = getString(args, "query", "").trim();
        if (query.isEmpty()) return errJson(RtsI18n.zhEn("请指定要挖掘的矿脉或矿物关键词 query。", "Please specify a vein or ore keyword 'query' to mine."));
        int rad = clamp(getInt(args, "radiusChunks", 24), 4, 64);
        int dimId = mc.theWorld.provider != null ? mc.theWorld.provider.dimensionId : 0;
        String dimName = GtnhOreSimulator.getDimensionName(mc.theWorld);
        List<GtnhOreSimulator.VeinSearchResult> hits =
                GtnhOreSimulator.findNearestVeins(
                        mgr.getActiveSeed(), dimId, dimName,
                        mc.thePlayer.posX, mc.thePlayer.posZ, rad, query, 1, mc.theWorld);
        if (hits.isEmpty()) {
            return errJson(RtsI18n.zhEn("半径 " + rad + " 区块内未找到匹配“" + query + "”的矿脉。",
                    "No vein matching \"" + query + "\" found within " + rad + " chunks."));
        }
        GtnhOreSimulator.VeinSearchResult best = hits.get(0);
        boolean ok = miner.startMiningVein(best.roll, query);
        JsonObject out = new JsonObject();
        out.addProperty("ok", ok);
        out.addProperty("vein", best.roll.vein.displayName);
        out.addProperty("center", "(" + best.roll.centerBlockX() + "," + best.roll.centerBlockY() + "," + best.roll.centerBlockZ() + ")");
        out.addProperty("status", miner.getStatusText());
        return out.toString();
    }

    private static String toolListProductionLines() {
        ProductionLineStore.get().ensureLoadedCurrent();
        List<ProductionLine> lines = ProductionLineStore.get().getAllLines();
        JsonObject out = okObj();
        out.addProperty("count", lines.size());
        JsonArray arr = new JsonArray();
        for (ProductionLine l : lines) {
            JsonObject lo = new JsonObject();
            lo.addProperty("id", l.id);
            lo.addProperty("name", l.name);
            lo.addProperty("mode", l.mode.name());
            lo.addProperty("enabled", l.enabled);
            arr.add(lo);
        }
        out.add("lines", arr);
        return out.toString();
    }

    private static BlockPos3 parsePosCsv(String csv) {
        if (csv == null || csv.trim().isEmpty()) return null;
        String[] p = csv.trim().split(",");
        if (p.length != 3) return null;
        try {
            return new BlockPos3(Integer.parseInt(p[0].trim()), Integer.parseInt(p[1].trim()), Integer.parseInt(p[2].trim()));
        } catch (NumberFormatException ignored) {
            return null;
        }
    }

    private static PassiveBlacklistStore.Region parseRegionCsv(String csv, String label) {
        if (csv == null || csv.trim().isEmpty()) return null;
        String[] p = csv.trim().split(",");
        if (p.length != 6) return null;
        try {
            return new PassiveBlacklistStore.Region(label,
                    Integer.parseInt(p[0].trim()), Integer.parseInt(p[1].trim()), Integer.parseInt(p[2].trim()),
                    Integer.parseInt(p[3].trim()), Integer.parseInt(p[4].trim()), Integer.parseInt(p[5].trim()));
        } catch (NumberFormatException ignored) {
            return null;
        }
    }

    private static String toolWalkTo(JsonObject args) {
        if (!args.has("x") || !args.has("y") || !args.has("z")) {
            return errJson(RtsI18n.zhEn("缺少目标坐标 x, y, z", "Missing target coordinates x, y, z"));
        }
        int x = getInt(args, "x", 0);
        int y = getInt(args, "y", 64);
        int z = getInt(args, "z", 0);
        int range = clamp(getInt(args, "range", 1), 0, 4);
        TaskManager.get().walkTo(new BlockPos3(x, y, z), range);
        JsonObject out = okObj();
        out.addProperty("walkingTo", "(" + x + ", " + y + ", " + z + ")");
        return out.toString();
    }

    private static String toolStopAll() {
        TaskManager.get().stopAll(true);
        JsonObject out = okObj();
        out.addProperty("stopped", true);
        return out.toString();
    }

    // -------------------------------------------------------------------------
    // 智能模糊物品搜索与解析
    // -------------------------------------------------------------------------

    private static final class ResolvedItem {
        final ItemKey key;
        final String errorJson;

        ResolvedItem(ItemKey key, String errorJson) {
            this.key = key;
            this.errorJson = errorJson;
        }
    }

    private static ResolvedItem resolveTargetItem(Minecraft mc, JsonObject args) {
        String regId = getString(args, "registryId", "").trim();
        int meta = getInt(args, "meta", 0);
        if (!regId.isEmpty()) {
            ItemKey k = resolveExactRegistryKey(regId, meta);
            if (k == null) {
                return new ResolvedItem(null, errJson(RtsI18n.zhEn("未找到注册物品: ", "Registered item not found: ") + regId + "@" + meta));
            }
            return new ResolvedItem(k, null);
        }

        String query = getString(args, "query", "").trim();
        if (query.isEmpty()) {
            return new ResolvedItem(null, errJson(RtsI18n.zhEn("请提供 query（中文/英文名）或 registryId。", "Please provide 'query' (item name) or 'registryId'.")));
        }
        List<ScoredItem> ranked = searchItemsRanked(mc, query, 8);
        if (ranked.isEmpty()) {
            return new ResolvedItem(null, errJson(RtsI18n.zhEn("未找到匹配“" + query + "”的物品，请尝试更换关键词。",
                    "No item matching \"" + query + "\" found; please try another keyword.")));
        }
        ScoredItem top = ranked.get(0);
        boolean clearWinner = ranked.size() == 1
                || top.score >= 10000
                || (top.score >= ranked.get(1).score + 1500);
        if (clearWinner) {
            return new ResolvedItem(top.key, null);
        }
        JsonObject amb = new JsonObject();
        amb.addProperty("ok", false);
        amb.addProperty("ambiguous", true);
        amb.addProperty("error", RtsI18n.zhEn(
                "“" + query + "”匹配到多个候选物品，请从 candidates 中选择精确 registryId + meta 再次调用。",
                "\"" + query + "\" matched multiple candidate items; please pick an exact registryId + meta from candidates and call again."));
        JsonArray arr = new JsonArray();
        for (ScoredItem si : ranked) {
            arr.add(itemToJson(si.key, si.craftable, si.stock, si.score));
        }
        amb.add("candidates", arr);
        return new ResolvedItem(null, amb.toString());
    }

    private static ItemKey resolveExactRegistryKey(String regId, int meta) {
        if (regId.startsWith("fluid:")) {
            return ItemKey.of(regId, 0, regId.substring("fluid:".length()));
        }
        Item item = GameData.getItemRegistry().getObject(regId);
        if (item == null) return null;
        ItemStack st = new ItemStack(item, 1, Math.max(0, meta));
        ItemKey k = ItemKeyAdapter.fromRecipeOrNeiStack(st);
        return k != null ? k : ItemKey.of(regId, meta, st.getDisplayName());
    }

    private static List<ScoredItem> searchItemsRanked(Minecraft mc, String query, int limit) {
        Map<ItemKey, Integer> stock = StationRegistry.get().collectAvailableStock(mc.thePlayer);
        Map<String, Integer> stockByCanon = new LinkedHashMap<>();
        for (Map.Entry<ItemKey, Integer> e : stock.entrySet()) {
            if (e.getKey() != null && e.getValue() != null && e.getValue() > 0) {
                stockByCanon.merge(e.getKey().canonicalKey(), e.getValue(), Integer::sum);
            }
        }

        Set<String> seen = new HashSet<>();
        List<ScoredItem> results = new ArrayList<>();

        // 1. 所有可合成的 GTNH 物品（机器、砖高炉等多方块结构、板材、导线、电路等）
        for (ItemKey k : InGameRecipeSource.get().getAllCraftableOutputKeys()) {
            if (k == null || !seen.add(k.canonicalKey())) continue;
            int stk = stockByCanon.getOrDefault(k.canonicalKey(), 0);
            int sc = AiToolSchema.scoreItemSearchMatch(query, k.displayName, k.registryId, k.meta, true, stk);
            if (sc > 0) {
                results.add(new ScoredItem(k, sc, true, stk));
            }
        }

        // 2. 当前玩家背包 / AE2 / 箱子中已有的不可合成物品
        for (Map.Entry<ItemKey, Integer> e : stock.entrySet()) {
            ItemKey k = e.getKey();
            if (k == null || !seen.add(k.canonicalKey())) continue;
            int stk = e.getValue() != null ? e.getValue() : 0;
            int sc = AiToolSchema.scoreItemSearchMatch(query, k.displayName, k.registryId, k.meta, false, stk);
            if (sc > 0) {
                results.add(new ScoredItem(k, sc, false, stk));
            }
        }

        results.sort(Comparator.comparingInt((ScoredItem s) -> s.score).reversed()
                .thenComparingInt(s -> s.key.displayName.length()));
        if (results.size() > limit) {
            return new ArrayList<>(results.subList(0, limit));
        }
        return results;
    }

    private static JsonObject itemToJson(ItemKey k, boolean craftable, int stock, int score) {
        JsonObject o = new JsonObject();
        o.addProperty("name", k.displayName);
        o.addProperty("registryId", k.registryId);
        o.addProperty("meta", k.meta);
        o.addProperty("craftable", craftable);
        o.addProperty("stock", stock);
        o.addProperty("score", score);
        return o;
    }

    private static ForgeDirection parseFacing(String raw) {
        if (raw == null) return ForgeDirection.NORTH;
        switch (raw.trim().toUpperCase(Locale.ROOT)) {
            case "SOUTH": return ForgeDirection.SOUTH;
            case "EAST": return ForgeDirection.EAST;
            case "WEST": return ForgeDirection.WEST;
            case "NORTH":
            default: return ForgeDirection.NORTH;
        }
    }

    private static JsonObject okObj() {
        JsonObject o = new JsonObject();
        o.addProperty("ok", true);
        return o;
    }

    private static String errJson(String msg) {
        JsonObject o = new JsonObject();
        o.addProperty("ok", false);
        o.addProperty("error", msg != null ? msg : "error");
        return o.toString();
    }

    private static String getString(JsonObject obj, String key, String def) {
        if (obj == null || !obj.has(key) || obj.get(key).isJsonNull()) return def;
        try {
            return obj.get(key).getAsString();
        } catch (Throwable ignored) {
            return def;
        }
    }

    private static int getInt(JsonObject obj, String key, int def) {
        if (obj == null || !obj.has(key) || obj.get(key).isJsonNull()) return def;
        try {
            return obj.get(key).getAsInt();
        } catch (Throwable ignored) {
            return def;
        }
    }

    private static boolean getBool(JsonObject obj, String key, boolean def) {
        if (obj == null || !obj.has(key) || obj.get(key).isJsonNull()) return def;
        try {
            return obj.get(key).getAsBoolean();
        } catch (Throwable ignored) {
            return def;
        }
    }

    private static int clamp(int v, int lo, int hi) {
        return Math.max(lo, Math.min(hi, v));
    }
}
