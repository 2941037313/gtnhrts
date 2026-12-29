package com.rtsforeman.legacy.ai;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.rtsforeman.legacy.building.construction.BatchSitePlanner;
import com.rtsforeman.legacy.building.construction.AreaBox;
import com.rtsforeman.legacy.building.construction.BuildDevice;
import com.rtsforeman.legacy.building.construction.BuildDeviceCatalog;
import com.rtsforeman.legacy.building.construction.BuildOrder;
import com.rtsforeman.legacy.building.construction.BuildOrderManager;
import com.rtsforeman.legacy.building.construction.BuildOrderStore;
import com.rtsforeman.legacy.building.construction.FlattenPlanner;
import com.rtsforeman.legacy.building.construction.RoofPlanner;
import com.rtsforeman.legacy.building.construction.RowLayoutPlanner;
import com.rtsforeman.legacy.building.construction.BuildWorldView;
import com.rtsforeman.legacy.building.construction.MinecraftBuildWorldView;
import com.rtsforeman.legacy.building.maintenance.MaintenanceService;
import com.rtsforeman.legacy.building.maintenance.MaintenanceSnapshot;
import com.rtsforeman.legacy.building.maintenance.StationWatch;
import com.rtsforeman.legacy.building.maintenance.WatchState;
import com.rtsforeman.legacy.building.maintenance.WatchSource;
import com.rtsforeman.legacy.building.power.PowerDemand;
import com.rtsforeman.legacy.building.power.PowerPlan;
import com.rtsforeman.legacy.building.power.PowerReservationRegistry;
import com.rtsforeman.legacy.building.power.PowerRoute;
import com.rtsforeman.legacy.building.power.PowerTicket;
import com.rtsforeman.legacy.building.power.PowerTicketManager;
import com.rtsforeman.legacy.building.power.PowerVerification;
import com.rtsforeman.legacy.building.power.Shortage;
import com.rtsforeman.legacy.building.projection.DemolitionManager;
import com.rtsforeman.legacy.building.projection.ProjectionManager;
import com.rtsforeman.legacy.client.RtsI18n;
import com.rtsforeman.legacy.external.CraftTreePort;
import com.rtsforeman.legacy.external.CreativeModePort;
import com.rtsforeman.legacy.external.RtsCraftTreeAdapter;
import com.rtsforeman.legacy.external.RtsCreativeModeAdapter;
import com.rtsforeman.legacy.navigation.control.InputOverrideHandler;
import com.rtsforeman.legacy.production.recipe.ItemKey;
import com.rtsforeman.legacy.world.BlockPos3;
import com.rtsforeman.legacy.world.StorageAccessConfig;
import net.minecraft.client.Minecraft;
import net.minecraftforge.common.util.ForgeDirection;

import java.util.List;
import java.util.Locale;

/**
 * 自动建造的「外部操作桥 + 遥测」。
 *
 * <p>用户 2026-12-23 决定：新功能不再塞进游戏内界面（游戏内 UI 太难写），统一由外部页面通过
 * 本地 HTTP API（{@code /api/v1/tools/call}）操作。这个类就是那座桥：只暴露 JSON 数据与
 * 少量动作（读状态 / 设备目录 / 整平·顶棚预览 / 下单 / 取消 / 重试），供外部
 * {@code autobuild-web} 服务与页面使用。</p>
 *
 * <p>全部在 Minecraft 客户端线程上执行（{@link AiToolExecutor#executeOnClientThread} 已保证）。</p>
 */
final class AutoBuildTools {
    private AutoBuildTools() {}

    /** 自动建造工具名集合（供 schema / 测试引用）。 */
    static final String[] TOOL_NAMES = {
            "autobuild_status", "autobuild_devices",
            "autobuild_jobs_status", "autobuild_mes_order", "autobuild_mes_workflow",
            "autobuild_map_data", "autobuild_map_slice", "autobuild_map_trail_clear",
            "autobuild_area_add", "autobuild_area_remove",
            "autobuild_items", "autobuild_item_icon",
            "autobuild_row_plan", "autobuild_area_facing",
            "autobuild_rows_list", "autobuild_row_build", "autobuild_row_settings", "autobuild_rows_clear",
            "autobuild_rows_cables", "autobuild_placement_settings", "autobuild_workflow_settings",
            "autobuild_preview_flatten", "autobuild_preview_roof",
            "autobuild_submit", "autobuild_submit_flatten", "autobuild_submit_roof",
            "autobuild_cancel", "autobuild_retry", "autobuild_skip_power",
            "autobuild_watch_status", "autobuild_watch_add", "autobuild_watch_remove",
            "autobuild_watch_pause", "autobuild_watch_resume",
            "autobuild_power_status", "autobuild_power_submit",
            "autobuild_power_cancel", "autobuild_power_retry",
            // S7 创造开关 + 外部合成树（端口/适配器在 com.rtsforeman.legacy.external，这里只做 JSON 工具层）
            "autobuild_creative_get", "autobuild_creative_set",
            "autobuild_tree_status", "autobuild_tree_select", "autobuild_tree_replan",
            "autobuild_tree_recipe_choices", "autobuild_tree_pick_recipe",
            "autobuild_tree_manual", "autobuild_tree_start",
            "autobuild_tree_recipe_disable", "autobuild_tree_recipe_restore",
            "autobuild_tree_pattern_draft", "autobuild_tree_pattern_save",
            "autobuild_patterns_list", "autobuild_pattern_delete",
            "autobuild_tree_queue_add", "autobuild_tree_queue_remove",
            "autobuild_tree_queue_count", "autobuild_tree_queue_clear",
            "autobuild_tree_simulate", "autobuild_tree_sim_status",
            "autobuild_station_info",
            // S2/S3 合成树工单：下单缓存编号任务列表 → 单任务预检 / 执行 / 故障（com.rtsforeman.legacy.craftorder）
            "autobuild_craftorder_create", "autobuild_craftorder_status",
            "autobuild_craftorder_cancel", "autobuild_craftorder_retry",
            "autobuild_craftorder_pause", "autobuild_craftorder_resume", "autobuild_craftorder_delete",
            "autobuild_sim_voltage",
            // 工作流 v2（独立菜单 / 图编排 / 触发成工单）
            "autobuild_workflow_list", "autobuild_workflow_get", "autobuild_workflow_validate",
            "autobuild_workflow_save", "autobuild_workflow_enable", "autobuild_workflow_delete",
            "autobuild_workflow_meta", "autobuild_workflow_instances", "autobuild_workflow_cancel"
    };

    /** S7：JSON 工具层依赖端口接口；RTS 实现只在换适配器时改这一行（显式类引用，无反射）。 */
    private static final CreativeModePort CREATIVE = RtsCreativeModeAdapter.INSTANCE;
    private static final CraftTreePort CRAFT_TREE = RtsCraftTreeAdapter.INSTANCE;

    static boolean isAutoBuildTool(String name) {
        if (name == null) return false;
        for (String n : TOOL_NAMES) if (n.equals(name)) return true;
        // 热部署（HotswapAgent 重定义类）不会重跑 <clinit>，TOOL_NAMES 静态数组可能还是旧版；
        // 新增工具在这里补一条，重启游戏后由 TOOL_NAMES 覆盖。
        if ("autobuild_map_trail_clear".equals(name)) return true;
        if ("autobuild_items".equals(name) || "autobuild_item_icon".equals(name)) return true;
        if ("autobuild_row_plan".equals(name)) return true;
        if ("autobuild_area_facing".equals(name)) return true;
        if ("autobuild_rows_list".equals(name)) return true;
        if ("autobuild_row_build".equals(name)) return true;
        // 热部署时 TOOL_NAMES 停在哪一版都可能：所有 autobuild_* 一律放行进 execute 的 switch，
        // 真不认识的会在 switch default 里回「未知工具」。这样新工具热重载后马上能用。
        if (name.startsWith("autobuild_")) return true;
        return false;
    }

    static String execute(Minecraft mc, String name, JsonObject args) {
        JsonObject a = args != null ? args : new JsonObject();
        try {
            switch (name) {
                case "autobuild_mes_order":
                    return com.rtsforeman.legacy.craftorder.CraftOrderService.get().request(a).toString();
                case "autobuild_mes_workflow":
                    return com.rtsforeman.legacy.workflow.WorkflowRuntime.get()
                            .control(str(a,"runId",""),str(a,"action","")).toString();
                case "autobuild_status":
                    return status(mc);
                case "autobuild_jobs_status":
                    return JobStatusTools.status();
                case "autobuild_map_data":
                    return MapTools.data(mc);
                case "autobuild_map_slice":
                    return MapTools.slice(mc, a);
                case "autobuild_map_topdown":
                    return MapTools.topdown(mc, a);
                case "autobuild_map_trail_clear":
                    return MapTools.trailClear(a);
                case "autobuild_items":
                    return ItemBrowserTools.items(mc, a);
                case "autobuild_item_icon":
                    return ItemBrowserTools.icon(mc, a);
                case "autobuild_row_plan":
                    return rowPlan(mc, a);
                case "autobuild_area_facing":
                    return MapTools.areaFacing(a);
                case "autobuild_rows_list":
                    return MapTools.rowsList(mc, a);
                case "autobuild_row_build":
                    return rowBuild(mc, a);
                case "autobuild_placement_settings":
                    return placementSettings(a);
                case "autobuild_workflow_settings":
                    return workflowSettings(a);
                case "autobuild_row_settings":
                    return rowSettings(a);
                case "autobuild_rows_clear":
                    return rowsClear(mc, a);
                case "autobuild_rows_cables":
                    return rowsCables(mc, a);
                case "autobuild_area_add":
                    return MapTools.areaAdd(a);
                case "autobuild_area_remove":
                    return MapTools.areaRemove(a);
                case "autobuild_devices":
                    return devices(mc, a);
                case "autobuild_preview_flatten":
                    return previewFlatten(mc, a);
                case "autobuild_preview_roof":
                    return previewRoof(mc, a);
                case "autobuild_submit":
                    return submit(mc, a);
                case "autobuild_submit_flatten":
                    return submitFlatten(mc, a);
                case "autobuild_submit_roof":
                    return submitRoof(mc, a);
                case "autobuild_cancel":
                    return cancel(mc, a);
                case "autobuild_retry":
                    return retry(mc, a);
                case "autobuild_skip_power":
                    return skipPower(mc, a);
                case "autobuild_watch_status":
                    return watchStatus(mc, a);
                case "autobuild_watch_add":
                    return watchAdd(mc, a);
                case "autobuild_watch_remove":
                    return watchRemove(mc, a);
                case "autobuild_watch_pause":
                    return watchSetEnabled(mc, a, false);
                case "autobuild_watch_resume":
                    return watchSetEnabled(mc, a, true);
                case "autobuild_power_status":
                    return powerStatus(mc, a);
                case "autobuild_power_submit":
                    return powerSubmit(mc, a);
                case "autobuild_power_cancel":
                    return powerCancel(mc, a);
                case "autobuild_power_retry":
                    return powerRetry(mc, a);
                // ---- S7：创造开关（端口）----
                case "autobuild_creative_get":
                    return creativeJson();
                case "autobuild_creative_set":
                    CREATIVE.setConfigured(bool(a, "enabled", false));
                    return creativeJson();
                // ---- S7：外部合成树（端口 → RTS 适配器）----
                case "autobuild_tree_status":
                    return CRAFT_TREE.status(a).toString();
                case "autobuild_tree_select":
                    return CRAFT_TREE.select(a).toString();
                case "autobuild_tree_replan":
                    return CRAFT_TREE.replan(a).toString();
                case "autobuild_tree_recipe_choices":
                    return CRAFT_TREE.recipeChoices(a).toString();
                case "autobuild_tree_pick_recipe":
                    return CRAFT_TREE.pickRecipe(a).toString();
                case "autobuild_tree_manual":
                    return CRAFT_TREE.setManualTree(a).toString();
                case "autobuild_tree_start":
                    return CRAFT_TREE.startEntry(a).toString();
                case "autobuild_tree_simulate":
                    return treeSimulate(a);
                case "autobuild_tree_sim_status":
                    return treeSimStatus(a);
                case "autobuild_station_info":
                    return stationInfo(a);
                case "autobuild_craftorder_create":
                    return com.rtsforeman.legacy.craftorder.CraftOrderService.get().createFromSnapshot(str(a, "entryId", ""),a).toString();
                case "autobuild_craftorder_status":
                    if (a.has("seq")) return com.rtsforeman.legacy.craftorder.CraftOrderService.get()
                            .taskPlan(str(a,"id",""),num(a,"seq",-1)).toString();
                    JsonObject status = com.rtsforeman.legacy.craftorder.CraftOrderService.get().statusObject();
                    if (bool(a,"mes",false)) status.add("workflow", com.rtsforeman.legacy.workflow.WorkflowRuntime.get().mesOrders());
                    return status.toString();
                case "autobuild_craftorder_cancel":
                    return com.rtsforeman.legacy.craftorder.CraftOrderService.cancelJson(str(a, "id", ""));
                case "autobuild_craftorder_retry":
                    return com.rtsforeman.legacy.craftorder.CraftOrderService.retryJson(str(a, "id", ""));
                case "autobuild_craftorder_pause":
                    return com.rtsforeman.legacy.craftorder.CraftOrderService.pauseJson(str(a, "id", ""));
                case "autobuild_craftorder_resume":
                    return com.rtsforeman.legacy.craftorder.CraftOrderService.resumeJson(str(a, "id", ""));
                case "autobuild_craftorder_delete":
                    return com.rtsforeman.legacy.craftorder.CraftOrderService.deleteJson(str(a, "id", ""));
                case "autobuild_sim_voltage":
                    return simVoltage(a);
                case "autobuild_workflow_list":
                    return com.rtsforeman.legacy.workflow.WorkflowRuntime.get().listJson().toString();
                case "autobuild_workflow_get":
                    return com.rtsforeman.legacy.workflow.WorkflowRuntime.get().getJson(str(a, "id", "")).toString();
                case "autobuild_workflow_validate":
                    return com.rtsforeman.legacy.workflow.WorkflowRuntime.get()
                            .validateJson(a.has("spec") ? a.get("spec") : a).toString();
                case "autobuild_workflow_save":
                    return com.rtsforeman.legacy.workflow.WorkflowRuntime.get()
                            .saveJson(a.has("spec") ? a.get("spec") : a).toString();
                case "autobuild_workflow_enable":
                    return com.rtsforeman.legacy.workflow.WorkflowRuntime.get()
                            .enableJson(str(a, "id", ""), bool(a, "enabled", true)).toString();
                case "autobuild_workflow_delete":
                    return com.rtsforeman.legacy.workflow.WorkflowRuntime.get().deleteJson(str(a, "id", "")).toString();
                case "autobuild_workflow_meta":
                    return com.rtsforeman.legacy.workflow.WorkflowRuntime.get().metaJson().toString();
                case "autobuild_workflow_instances":
                    return com.rtsforeman.legacy.workflow.WorkflowRuntime.get().instancesJson(str(a, "id", "")).toString();
                case "autobuild_workflow_cancel":

                    return com.rtsforeman.legacy.workflow.WorkflowRuntime.get().cancelRun(str(a, "runId", "")).toString();
                case "autobuild_tree_recipe_disable":
                    return CRAFT_TREE.disableRecipe(a).toString();
                case "autobuild_tree_recipe_restore":
                    return CRAFT_TREE.restoreRecipe(a).toString();
                case "autobuild_tree_pattern_draft":
                    return CRAFT_TREE.patternDraft(a).toString();
                case "autobuild_tree_pattern_save":
                    return CRAFT_TREE.savePatterns(a).toString();
                case "autobuild_patterns_list":
                    return CRAFT_TREE.listPatterns(a).toString();
                case "autobuild_pattern_delete":
                    return CRAFT_TREE.deletePattern(a).toString();
                case "autobuild_tree_queue_add":
                    return CRAFT_TREE.addQueueEntry(a).toString();
                case "autobuild_tree_queue_remove":
                    return CRAFT_TREE.removeQueueEntry(a).toString();
                case "autobuild_tree_queue_count":
                    return CRAFT_TREE.setQueueCount(a).toString();
                case "autobuild_tree_queue_clear":
                    return CRAFT_TREE.clearQueue(a).toString();
                default:
                    return err(RtsI18n.zhEn("未知工具: ", "Unknown tool: ") + name);
            }
        } catch (Throwable t) {
            return err(RtsI18n.zhEn("自动建造工具异常: ", "Auto-build tool failed: ")
                    + t.getClass().getSimpleName() + ": " + t.getMessage());
        }
    }

    // ---------------------------------------------------------------------
    //  telemetry
    // ---------------------------------------------------------------------

    private static String status(Minecraft mc) {
        BuildOrderManager mgr = BuildOrderManager.get();
        StorageAccessConfig cfg = StorageAccessConfig.get();
        cfg.ensureLoadedCurrent();
        JsonObject out = ok();
        out.addProperty("inWorld", mc != null && mc.thePlayer != null && mc.theWorld != null);
        if (mc != null && mc.thePlayer != null) {
            out.add("player", pos(InputOverrideHandler.getPlayerFeet(mc.thePlayer)));
        }
        if (mc != null && mc.theWorld != null) {
            out.addProperty("dim", mc.theWorld.provider != null ? mc.theWorld.provider.dimensionId : 0);
            try {
                out.addProperty("worldKey", BuildOrderStore.currentWorldKey(mc));
            } catch (Throwable ignored) {
            }
        }
        out.addProperty("autoBuild", ProjectionManager.get().isAutoBuildEnabled());
        out.addProperty("autoDemolish", DemolitionManager.get().isAutoDemolishEnabled());
        out.addProperty("busy", mgr.isBusy());
        out.addProperty("hasActiveRuntime", mgr.hasActiveRuntime());
        try {
            out.addProperty("currentScreen", mc == null || mc.currentScreen == null
                    ? "" : mc.currentScreen.getClass().getSimpleName());
            out.addProperty("openContainerWindowId",
                    mc == null || mc.thePlayer == null || mc.thePlayer.openContainer == null
                            ? -1 : mc.thePlayer.openContainer.windowId);
        } catch (Throwable ignored) {
        }
        out.addProperty("maxOrders", BuildOrderManager.MAX_ORDERS);
        out.addProperty("maxBatchCount", BuildOrderManager.MAX_BATCH_COUNT);
        out.addProperty("maxStoredOrders", BuildOrderManager.MAX_STORED_ORDERS);
        out.addProperty("deviceCount", BuildDeviceCatalog.get().enabled().size());
        try {
            out.addProperty("creativeFreeBuild", CREATIVE.configured());
            out.addProperty("creativeBuildActive", CREATIVE.active());
            out.addProperty("playerCreative", CREATIVE.playerCreative());
        } catch (Throwable ignored) {
        }

        JsonArray areas = new JsonArray();
        List<StorageAccessConfig.WorkArea> list = cfg.getWorkAreas();
        for (int i = 0; i < list.size(); i++) {
            StorageAccessConfig.WorkArea area = list.get(i);
            if (area == null || area.region() == null) continue;
            JsonObject aj = new JsonObject();
            aj.addProperty("index", i);
            aj.addProperty("label", area.region().label);
            aj.addProperty("minX", area.region().minX);
            aj.addProperty("minY", area.region().minY);
            aj.addProperty("minZ", area.region().minZ);
            aj.addProperty("maxX", area.region().maxX);
            aj.addProperty("maxY", area.region().maxY);
            aj.addProperty("maxZ", area.region().maxZ);
            aj.addProperty("width", area.region().maxX - area.region().minX + 1);
            aj.addProperty("height", area.region().maxY - area.region().minY + 1);
            aj.addProperty("depth", area.region().maxZ - area.region().minZ + 1);
            aj.addProperty("scope", area.scope() == null ? "" : area.scope().name());
            aj.addProperty("enabled", area.enabled());
            aj.addProperty("machineOk", BuildOrderManager.isMachineArea(area));
            areas.add(aj);
        }
        out.add("areas", areas);

        JsonArray orders = new JsonArray();
        for (BuildOrder order : mgr.getOrders()) orders.add(orderJson(order));
        out.add("orders", orders);
        try {
            MaintenanceSnapshot snap = MaintenanceService.get().snapshot();
            out.addProperty("watchCount", snap.total);
            out.add("watchesByState", stateCounts(snap));
        } catch (Throwable ignored) {
            out.addProperty("watchCount", 0);
        }
        try {
            out.add("powerTickets", powerSummary());
        } catch (Throwable ignored) {
        }
        try {
            out.add("workflowGate", com.rtsforeman.legacy.workflow.WorkflowRuntime.get().gateSnapshot());
        } catch (Throwable ignored) {
        }
        return out.toString();
    }

    private static String devices(Minecraft mc, JsonObject a) {
        String query = str(a, "query", "").trim().toLowerCase(Locale.ROOT);
        int limit = clamp(num(a, "limit", 80), 1, 300);
        int offset = Math.max(0, num(a, "offset", 0));
        List<BuildDevice> all = BuildDeviceCatalog.get().enabled();
        JsonArray matched = new JsonArray();
        for (BuildDevice d : all) {
            if (d == null) continue;
            if (!query.isEmpty() && !deviceMatches(d, query)) continue;
            matched.add(deviceJson(d));
        }
        int total = matched.size();
        JsonArray page = new JsonArray();
        for (int i = offset; i < total && i < offset + limit; i++) page.add(matched.get(i));
        JsonObject out = ok();
        out.addProperty("total", all.size());
        out.addProperty("matched", total);
        out.addProperty("offset", offset);
        out.addProperty("limit", limit);
        out.add("devices", page);
        return out.toString();
    }

    private static boolean deviceMatches(BuildDevice d, String query) {
        return contains(d.displayName, query) || contains(d.id, query) || contains(d.stationType, query)
                || contains(d.stationKind, query)
                || (d.itemKey != null && (contains(d.itemKey.registryId, query) || contains(d.itemKey.displayName, query)));
    }

    private static boolean contains(String s, String q) {
        return s != null && s.toLowerCase(Locale.ROOT).contains(q);
    }

    // ---------------------------------------------------------------------
    //  previews
    // ---------------------------------------------------------------------

    private static String previewFlatten(Minecraft mc, JsonObject a) {
        StorageAccessConfig.WorkArea area = resolveArea(a);
        if (area == null) return err(RtsI18n.zhEn("找不到工作区（areaIndex / area）", "Work area not found (areaIndex / area)"));
        Integer targetY = optInt(a, "targetY");
        String fillItem = str(a, "fillItem", "");
        FlattenPlanner.Plan plan = BuildOrderManager.get().previewFlatten(area, targetY, fillItem);
        if (plan == null) return err(RtsI18n.zhEn("整平预览失败（世界未就绪？）", "Flatten preview failed (world not ready?)"));
        JsonObject out = ok();
        out.addProperty("y0", plan.y0);
        out.addProperty("autoY", plan.autoY);
        out.addProperty("validColumns", plan.validColumnCount);
        out.addProperty("totalColumns", plan.totalColumns);
        out.addProperty("cut", plan.cutCount());
        out.addProperty("fill", plan.fillCount());
        out.addProperty("skip", plan.skippedCount());
        out.addProperty("fillAvailable", plan.fillAvailable);
        out.addProperty("fillEnough", plan.fillEnough());
        if (plan.fillItem != null) {
            JsonObject fi = new JsonObject();
            fi.addProperty("registryId", plan.fillItem.registryId);
            fi.addProperty("displayName", plan.fillItem.displayName);
            out.add("fillItem", fi);
        }
        try {
            if (plan.sample != null) out.addProperty("heightRange", plan.sample.heightRangeText());
        } catch (Throwable ignored) {
        }
        try {
            out.addProperty("skipSummary", plan.skipSummary());
        } catch (Throwable ignored) {
        }
        JsonArray warnings = new JsonArray();
        if (plan.warnings != null) for (String w : plan.warnings) if (w != null) warnings.add(new com.google.gson.JsonPrimitive(w));
        out.add("warnings", warnings);
        return out.toString();
    }

    private static String previewRoof(Minecraft mc, JsonObject a) {
        StorageAccessConfig.WorkArea area = resolveArea(a);
        if (area == null) return err(RtsI18n.zhEn("找不到工作区（areaIndex / area）", "Work area not found (areaIndex / area)"));
        Integer roofY = optInt(a, "roofY");
        if (roofY == null) return err(RtsI18n.zhEn("缺少 roofY（顶棚高度）", "Missing roofY"));
        String roofItem = str(a, "roofItem", str(a, "fillItem", ""));
        RoofPlanner.Plan plan = BuildOrderManager.get().previewRoof(area, roofY, roofItem);
        if (plan == null) return err(RtsI18n.zhEn("顶棚预览失败（高度无效或世界未就绪）", "Roof preview failed (invalid height or world not ready)"));
        JsonObject out = ok();
        out.addProperty("roofY", plan.roofY);
        out.addProperty("valid", plan.isValid());
        out.addProperty("needed", plan.needed());
        out.addProperty("available", plan.available);
        out.addProperty("materialEnough", plan.materialEnough());
        out.addProperty("skipped", plan.skippedCount());
        out.addProperty("blocked", plan.blockedCount());
        out.addProperty("supported", plan.supported);
        if (plan.item != null) {
            JsonObject it = new JsonObject();
            it.addProperty("registryId", plan.item.registryId);
            it.addProperty("displayName", plan.item.displayName);
            out.add("item", it);
        }
        JsonArray warnings = new JsonArray();
        if (plan.warnings != null) for (String w : plan.warnings) if (w != null) warnings.add(new com.google.gson.JsonPrimitive(w));
        out.add("warnings", warnings);
        return out.toString();
    }

    // ---------------------------------------------------------------------
    //  actions
    // ---------------------------------------------------------------------

    static String submit(Minecraft mc, JsonObject a) {
        StorageAccessConfig.WorkArea area = resolveArea(a);
        if (area == null) return err(RtsI18n.zhEn("找不到工作区（areaIndex / area）", "Work area not found (areaIndex / area)"));
        if (!BuildOrderManager.isMachineArea(area)) {
            return err(RtsI18n.zhEn("该区不是启用的 MACHINES/BOTH 工作区，无法登记站点",
                    "Not an enabled MACHINES/BOTH work area (stations would not register)"));
        }
        String deviceId = str(a, "deviceId", "").trim();
        BuildDevice device = BuildDeviceCatalog.get().byId(deviceId);
        if (device == null || !device.enabled) {
            return err(RtsI18n.zhEn("未知或已禁用的设备: ", "Unknown or disabled device: ") + deviceId);
        }
        // 口子：有「布局策略」的设备（GT 单方块等）不允许从这里走 BatchSitePlanner 的普通批量选址（会绕过
        // 工作排 / 槽位复用 / 供能设备 / 线缆 / 多层几何）。一律转交给 rowBuild（与页面「建设」同一流程）；
        // 调用方给的 layout / 排列 参数对这类设备无效（行布局由策略决定）。
        try {
            if (com.rtsforeman.legacy.building.construction.RowLayoutPolicies.forDevice(device) != null) {
                com.rtsforeman.legacy.GtnhRtsMod.LOG.info("[Build] autobuild_submit {}: 有布局策略 → 转按排建设（rowBuild）", device.id);
                JsonObject rowArgs = new JsonObject();
                if (a != null) for (java.util.Map.Entry<String, JsonElement> en : a.entrySet()) {
                    rowArgs.add(en.getKey(), en.getValue());
                }
                rowArgs.addProperty("deviceId", device.id);
                return rowBuild(mc, rowArgs);
            }
        } catch (RuntimeException failure) {
            return err("工作排规划失败：" + failure.getMessage());
        }
        int count = clamp(num(a, "count", 1), 1, BuildOrderManager.MAX_BATCH_COUNT);
        BatchSitePlanner.Layout layout = BatchSitePlanner.Layout.parse(str(a, "layout", "AUTO"));
        Integer targetY = optInt(a, "targetY");
        String fill = str(a, "fillItem", "");
        FlattenPlanner.Plan floor = BuildOrderManager.get().previewFlatten(area, targetY, fill);
        if (floor == null) return err(RtsI18n.zhEn("整平预览失败（世界未就绪？）", "Flatten preview failed"));
        if (floor.validColumnCount == 0) return err("工作区没有可用地表：" + floor.skipSummary());
        Integer tierArg = optInt(a, "requiredTier");
        if (tierArg == null) tierArg = optInt(a, "minTier");
        int requiredTier = tierArg == null ? 0 : Math.max(0, tierArg);
        String structureMode = str(a, "structureMode", BuildOrder.STRUCTURE_MODE_AUTO);
        // S3：facing 可选（NORTH/EAST/SOUTH/WEST；不传=控制器正面朝玩家，指定后绝不换朝向）。
        String facing = str(a, "facing", "");
        // S3：多方块设备由 manager 强制 count=1/layout=AUTO，并记录 structure/structureId/requiredTier/structureMode/facing。
        // S4 P3：skipPower=true = 设备建成后不自动供电（直接 DONE + 警告），默认 false。
        boolean skipPower = bool(a, "skipPower", false);
        BuildOrder order = BuildOrderManager.get().submitOrder(area, device, count, layout, floor.y0, fill,
                requiredTier, structureMode, facing, skipPower);
        if (order == null) {
            return err(RtsI18n.zhEn("下单失败：不在世界、设备禁用、数量非法或已达订单上限（注意：单次最多 "
                            + BuildOrderManager.MAX_BATCH_COUNT + " 台）",
                    "Submit failed: not in world, device disabled, invalid count, or order limit reached"));
        }
        JsonObject out = ok();
        out.add("order", orderJson(order));
        return out.toString();
    }

    private static String submitFlatten(Minecraft mc, JsonObject a) {
        StorageAccessConfig.WorkArea area = resolveArea(a);
        if (area == null) return err(RtsI18n.zhEn("找不到工作区（areaIndex / area）", "Work area not found (areaIndex / area)"));
        Integer targetY = optInt(a, "targetY");
        String fill = str(a, "fillItem", "");
        BuildOrder order = BuildOrderManager.get().submitFlattenOrder(area, targetY, fill);
        if (order == null) return err(RtsI18n.zhEn("整平下单失败（不在世界、区无效或订单上限）", "Flatten submit failed"));
        JsonObject out = ok();
        out.add("order", orderJson(order));
        return out.toString();
    }

    /** 排式布局预览（只读）：按 供能+线 / 机器排 的规则给出建议位置，不下单。 */
    private static String rowPlan(Minecraft mc, JsonObject a) {
        StorageAccessConfig.WorkArea area = resolveArea(a);
        if (area == null) return err(RtsI18n.zhEn("找不到工作区（areaIndex / area）", "Work area not found (areaIndex / area)"));
        String deviceId = str(a, "deviceId", "").trim();
        BuildDevice device = BuildDeviceCatalog.get().byId(deviceId);
        if (device == null || !device.enabled) return err(RtsI18n.zhEn("未知或已禁用的设备: ", "Unknown or disabled device: ") + deviceId);
        if (device.multiblock) return err(RtsI18n.zhEn("排式布局只支持单方块机器", "Row layout only supports single-block machines"));
        int count = clamp(num(a, "count", 1), 1, BuildOrderManager.MAX_BATCH_COUNT);
        String fs = str(a, "facing", "").trim().toUpperCase(Locale.ROOT);
        if (fs.isEmpty()) fs = area.facingOrDefault().name();
        ForgeDirection facing;
        try {
            facing = ForgeDirection.valueOf(fs);
        } catch (IllegalArgumentException e) {
            return err(RtsI18n.zhEn("facing 必须是 NORTH / SOUTH / EAST / WEST", "facing must be NORTH / SOUTH / EAST / WEST"));
        }
        Integer targetY = optInt(a, "targetY");
        String fill = str(a, "fillItem", "");
        FlattenPlanner.Plan fp = BuildOrderManager.get().previewFlatten(area, targetY, fill);
        if (fp == null) return err(RtsI18n.zhEn("整平预览失败（世界未就绪？）", "Flatten preview failed"));
        if (fp.validColumnCount == 0) return err("工作区没有可用地表：" + fp.skipSummary());
        int floorY = fp.y0;
        BuildWorldView view = new MinecraftBuildWorldView(mc.theWorld);
        com.rtsforeman.legacy.building.construction.RowLayoutPolicy policy =
                com.rtsforeman.legacy.building.construction.RowLayoutPolicies.forDevice(device);
        if (policy == null) {
            return err(RtsI18n.zhEn("这一族设备没有排式布局策略（多方块不支持；单方块都有默认策略）",
                    "No row-layout policy for this device (multiblock devices are not supported; single-block devices have a default)"));
        }
        int machineY = policy.machineYFromFloor(floorY);
        RowLayoutPlanner.Plan plan = policy.plan(AreaBox.of(area.region()), machineY, device, count, facing, view,
                java.util.Collections.emptyList());
        JsonObject out = ok();
        out.addProperty("deviceId", deviceId);
        out.addProperty("count", count);
        out.addProperty("facing", facing.name());
        out.addProperty("policy", policy.id());
        out.addProperty("floorY", floorY);
        out.addProperty("machineY", machineY);
        out.addProperty("success", plan.success());
        out.addProperty("failureReason", plan.failureReason);
        out.addProperty("rowMax", plan.rowMax);
        out.addProperty("rows", plan.rows.size());
        out.addProperty("machinesPlanned", plan.machineCount());
        JsonArray arr = new JsonArray();
        for (RowLayoutPlanner.Row r : plan.rows) {
            JsonObject j = new JsonObject();
            j.addProperty("index", r.index);
            if (r.supply != null) j.add("supply", pos(r.supply));
            JsonArray machines = new JsonArray();
            for (BlockPos3 p : r.machines) machines.add(pos(p));
            j.add("machines", machines);
            JsonArray lines = new JsonArray();
            for (BlockPos3 p : r.lines) lines.add(pos(p));
            j.add("lines", lines);
            arr.add(j);
        }
        out.add("rowsData", arr);
        if (plan.success() && bool(a, "register", false)) {
            try {
                com.rtsforeman.legacy.building.construction.RowRegistry reg =
                        com.rtsforeman.legacy.building.construction.RowRegistry.forGame();
                if (reg == null) {
                    out.addProperty("registered", 0);
                    out.addProperty("registerError", "SQLite 未就绪");
                } else {
                    String worldKey = BuildOrderStore.currentWorldKey(mc);
                    int dim = mc.theWorld.provider.dimensionId;
                    JsonArray ids = new JsonArray();
                    for (RowLayoutPlanner.Row r : plan.rows) {
                        String rid = reg.register(worldKey, dim, area.region().label,
                                area.region().minX, area.region().minZ, area.region().maxX, area.region().maxZ,
                                facing.name(), machineY, device.tier, deviceId, r, "");
                        ids.add(new com.google.gson.JsonPrimitive(rid));
                    }
                    out.addProperty("registered", ids.size());
                    out.add("rowIds", ids);
                }
            } catch (Throwable t) {
                out.addProperty("registerError", t.getClass().getSimpleName() + ": " + t.getMessage());
            }
        }
        return out.toString();
    }

    /**
     * 建设工单流程：找（或指定）工作区 → 按设备族的策略算工作排 → 提交建设订单（pendingSites 用排好的机器位）→ 登记工作排。
     * 不做逐台上策略不同的设备混排；一批一个 deviceId。
     */
    static String rowBuild(Minecraft mc, JsonObject a) {
        return rowBuild(mc, a, null);
    }

    static String rowBuild(Minecraft mc, JsonObject a, MesRows preview) {
        StorageAccessConfig.WorkArea area = resolveArea(a);
        if (area == null && !a.has("areaIndex")) {
            try {
                for (StorageAccessConfig.WorkArea wa : StorageAccessConfig.get().getWorkAreas()) {
                    if (wa.enabled() && BuildOrderManager.isMachineArea(wa)) { area = wa; break; }
                }
            } catch (Throwable ignored) {
            }
        }
        if (area == null) return err(RtsI18n.zhEn("找不到可用的 MACHINES/BOTH 工作区（可用 areaIndex 指定）", "No usable MACHINES/BOTH work area (use areaIndex)"));
        String deviceId = str(a, "deviceId", "").trim();
        BuildDevice device = BuildDeviceCatalog.get().byId(deviceId);
        if (device == null || !device.enabled) return err(RtsI18n.zhEn("未知或已禁用的设备: ", "Unknown or disabled device: ") + deviceId);
        int count = clamp(num(a, "count", 1), 1, BuildOrderManager.MAX_BATCH_COUNT);
        String fs = str(a, "facing", "").trim().toUpperCase(Locale.ROOT);
        if (fs.isEmpty()) fs = area.facingOrDefault().name();
        ForgeDirection facing;
        try {
            facing = ForgeDirection.valueOf(fs);
        } catch (IllegalArgumentException e) {
            return err(RtsI18n.zhEn("facing 必须是 NORTH / SOUTH / EAST / WEST", "facing must be NORTH / SOUTH / EAST / WEST"));
        }
        com.rtsforeman.legacy.building.construction.RowLayoutPolicy policy =
                com.rtsforeman.legacy.building.construction.RowLayoutPolicies.forDevice(device);
        if (policy == null) {
            return err(RtsI18n.zhEn("这一族设备没有排式布局策略（多方块不支持；单方块都有默认策略）",
                    "No row-layout policy for this device (multiblock devices are not supported; single-block devices have a default)"));
        }
        Integer targetY = optInt(a, "targetY");
        String fill = str(a, "fillItem", "");
        FlattenPlanner.Plan fp = BuildOrderManager.get().previewFlatten(area, targetY, fill);
        if (fp == null) return err(RtsI18n.zhEn("整平预览失败（世界未就绪？）", "Flatten preview failed"));
        if (fp.validColumnCount == 0) return err("工作区没有可用地表：" + fp.skipSummary());
        int machineY = policy.machineYFromFloor(fp.y0);
        BuildWorldView view = new MinecraftBuildWorldView(mc.theWorld);
        String worldKey = BuildOrderStore.currentWorldKey(mc);
        int dim = mc.theWorld.provider.dimensionId;
        AreaBox rowBox = AreaBox.of(area.region());

        // 槽位台账先跟世界对账（失效槽 → 清空记录回 FREE，含管道状态重置）——
        // 不等 2 秒节流：分配前立即对账，保证「被拆后留下的空位」也在可复用池里。
        try {
            if (preview == null) com.rtsforeman.legacy.building.construction.RowSupplyScaffolds.reconcileInvalidSlots(mc, true);
        } catch (Throwable ignored) {
        }

        // ---------------- 1) 先续用已有的排：同区 / 同设备 / 同朝向 / 同 machineY 的空槽 ----------------
        com.rtsforeman.legacy.building.construction.RowRegistry reg = null;
        java.util.List<com.rtsforeman.legacy.building.construction.RowRegistry.RowRecord> registered =
                new java.util.ArrayList<>();
        try {
            reg = com.rtsforeman.legacy.building.construction.RowRegistry.forGame();
            if (reg != null) registered = reg.list(worldKey, dim);
        } catch (Throwable ignored) {
        }
        if (preview != null) registered = preview.snapshot(registered);
        java.util.List<String> pickRowIds = new java.util.ArrayList<>();
        java.util.List<com.rtsforeman.legacy.building.construction.RowRegistry.Slot> pickSlots = new java.util.ArrayList<>();
        if (reg != null) {
            for (com.rtsforeman.legacy.building.construction.RowRegistry.RowRecord rr : registered) {
                if (pickSlots.size() >= count) break;
                if (com.rtsforeman.legacy.building.construction.RowRegistry.STATUS_CANCELLED.equals(rr.status)
                        || com.rtsforeman.legacy.building.construction.RowRegistry.STATUS_BUILT.equals(rr.status)) continue;
                if (rr.machineY != machineY) continue;
                if (!facing.name().equals(rr.facing)) continue;
                // 几何/策略改过之后（箱子从「每格都空」改成 xx空xx空xx、熔炉基准层 floorY+2 → floorY+1），
                // 旧登记排的槽位不再符合当前策略 —— 同 deviceId 也绝不复用，只认 policyId 一致的排。
                if (rr.policyId == null || !policy.id().equals(rr.policyId)) continue;
                if (!deviceId.equals(rr.deviceId)) {
                    // 同排可混不同设备型号，但必须同族：同策略（gt.singleblock）、同 tier、同供能种类（蒸汽 / 电力）。
                    // 例：六种低压蒸汽机各 1 台可以挤同一排，共用 1 台锅炉 + 一排蒸汽管道。
                    if (rr.policyId == null || !policy.id().equals(rr.policyId)) continue;
                    if (rr.tier != device.tier) continue;
                    if (isSteamDevice(deviceId) != isSteamDevice(rr.deviceId)) continue;
                }
                if (rr.areaMinX != area.region().minX || rr.areaMinZ != area.region().minZ
                        || rr.areaMaxX != area.region().maxX || rr.areaMaxZ != area.region().maxZ) continue;
                // 槽位策略（2026-12-24 用户口径）：符合规定的排 + 有可用空槽 → 必须先用（按排登记顺序、
                // 槽号从小到大取全序第一个 FREE 且 pendingCellUsable 的槽）；不得因为「整排已死」或
                // 「管线没依附」跳过 —— 失效槽已由上面的对账清空回 FREE，能用的槽必须在这里被选中。
                // 只有这条排一个可用空槽都没有，才轮到下一条排 / 新开排。
                for (com.rtsforeman.legacy.building.construction.RowRegistry.Slot s
                        : com.rtsforeman.legacy.building.construction.RowRegistry.freeSlots(rr)) {
                    if (pickSlots.size() >= count) break;
                    BlockPos3 mp = new BlockPos3(s.machine[0], s.machine[1], s.machine[2]);
                    if (!policy.pendingCellUsable(rowBox, view, mp, false)) continue;
                    pickRowIds.add(rr.id);
                    pickSlots.add(s);
                }
            }
        }
        int reusedCount = pickSlots.size();
        int remaining = count - reusedCount;

        // ---------------- 2) 不够的槽才开新排（新排按整排容量登记，没被本次工单预留的槽留 FREE 以后续用） ----------------
        java.util.Set<BlockPos3> occupied = new java.util.HashSet<>();
        for (com.rtsforeman.legacy.building.construction.RowRegistry.RowRecord rr : registered) {
            if (com.rtsforeman.legacy.building.construction.RowRegistry.STATUS_CANCELLED.equals(rr.status)) continue;
            if (rr.machineY != machineY) continue;
            for (int[] c : rr.machines) occupied.add(new BlockPos3(c[0], c[1], c[2]));
            for (int[] c : rr.lines) occupied.add(new BlockPos3(c[0], c[1], c[2]));
            if (rr.supply != null) occupied.add(new BlockPos3(rr.supply[0], rr.supply[1], rr.supply[2]));
        }
        java.util.List<RowLayoutPlanner.Row> newRows = new java.util.ArrayList<>();
        java.util.List<Integer> newRowTake = new java.util.ArrayList<>();
        int startRow = 0;
        int maxStart = policy.maxStartRow(rowBox, facing);
        int rowCap = policy.fullRowCount(rowBox, facing, device);
        String planError = "";
        while (remaining > 0) {
            boolean placed = false;
            for (int sr = startRow; sr <= maxStart && rowCap > 0; sr++) {
                // 先试着按整排容量排（这一排的槽位几何固定下来，以后别的工单可以直接续用空槽）
                RowLayoutPlanner.Plan full = policy.planFrom(rowBox, machineY, device, rowCap, facing, view, occupied, sr);
                if (!full.success()) continue;
                RowLayoutPlanner.Row rr0 = full.rows.get(0);
                int take = Math.min(remaining, rr0.machines.size());
                newRows.add(rr0);
                newRowTake.add(take);
                for (BlockPos3 c : rr0.machines) occupied.add(c);
                for (BlockPos3 c : rr0.lines) occupied.add(c);
                if (rr0.supply != null) occupied.add(rr0.supply);
                remaining -= take;
                startRow = sr + 1;
                placed = true;
                break;
            }
            if (placed) continue;
            // 排不满一整排（有障碍/区太小）→ 退回旧行为：按剩余台数直接排
            RowLayoutPlanner.Plan plan = null;
            int bestSr = startRow;
            for (int sr = startRow; sr <= maxStart; sr++) {
                RowLayoutPlanner.Plan trial = policy.planFrom(rowBox, machineY, device, remaining, facing, view, occupied, sr);
                if (trial.success()) {
                    plan = trial;
                    bestSr = sr;
                    break;
                }
                if (plan == null || sr == maxStart) { plan = trial; bestSr = sr; }
            }
            if (plan == null || !plan.success()) {
                planError = plan == null ? "排不下" : plan.failureReason;
                break;
            }
            for (RowLayoutPlanner.Row rr2 : plan.rows) {
                newRows.add(rr2);
                newRowTake.add(rr2.machines.size());
                for (BlockPos3 c : rr2.machines) occupied.add(c);
                for (BlockPos3 c : rr2.lines) occupied.add(c);
                if (rr2.supply != null) occupied.add(rr2.supply);
            }
            remaining = 0;
            startRow = bestSr + 1;
        }
        if (remaining > 0) return err(planError.isEmpty() ? "排不下" : planError);
        if (preview != null) {
            preview.reserve(mc, view, area, facing.name(), machineY, device, policy, pickSlots, newRows, newRowTake);
            return ok().toString();
        }
        BuildOrder order = BuildOrderManager.get().submitOrder(area, device, count, BatchSitePlanner.Layout.AUTO,
                fp.y0, fill, 0, BuildOrder.STRUCTURE_MODE_AUTO, "", true);
        if (order == null) return err(RtsI18n.zhEn("下单失败（不在世界 / 订单已满）", "Submit failed (not in world / order limit)"));
        String orderId = order.id;
        java.util.List<com.rtsforeman.legacy.building.construction.RowRegistry.Slot> reserved = new java.util.ArrayList<>();
        JsonArray ids = new JsonArray();
        try {
            if (reg != null) {
                // 续用的槽：逐个预留
                for (int i = 0; i < pickSlots.size(); i++) {
                    com.rtsforeman.legacy.building.construction.RowRegistry.Slot s = pickSlots.get(i);
                    if (reg.reserveSlot(pickRowIds.get(i), s.index, orderId, deviceId)) reserved.add(s);
                }
                // 新排：登记（整排几何 / 槽全部 FREE）→ 预留本次要的那几个槽
                for (int i = 0; i < newRows.size(); i++) {
                    RowLayoutPlanner.Row r = newRows.get(i);
                    String rid = reg.register(worldKey, dim, area.region().label,
                            area.region().minX, area.region().minZ, area.region().maxX, area.region().maxZ,
                            facing.name(), machineY, device.tier, deviceId, policy.id(),
                            RowLayoutPlanner.lineDirection(facing).name(), r, orderId);
                    ids.add(new com.google.gson.JsonPrimitive(rid));
                    java.util.List<com.rtsforeman.legacy.building.construction.RowRegistry.Slot> got =
                            reg.reserveSlots(rid, orderId, newRowTake.get(i), deviceId);
                    reserved.addAll(got);
                }
            }
        } catch (Throwable ignored) {
        }
        java.util.List<BuildOrder.Site> sites = new java.util.ArrayList<>();
        for (com.rtsforeman.legacy.building.construction.RowRegistry.Slot s : reserved) {
            sites.add(new BuildOrder.Site(new BlockPos3(s.machine[0], s.machine[1], s.machine[2]), facing));
        }
        order.setPendingSites(sites);
        // ---- 供能设备 + 管线：每排最左一台供能设备，每台机器背面一格线（型号在 autobuild_row_settings 里设） ----
        int supplyAdded = 0, lineAdded = 0, supplyScaffolds = 0;
        String supplyError = "";
        String supplyId = StorageAccessConfig.get().getRowSupplyItem();
        String cableId = StorageAccessConfig.get().getRowCableItem();
        if (policy.usesRowSupply() && !supplyId.isEmpty() && !cableId.isEmpty()) {
            try {
                ItemKey supplyKey = ItemKey.fromCanonicalKey(supplyId);
                ItemKey cableKey = ItemKey.fromCanonicalKey(cableId);
                net.minecraft.item.ItemStack supplyProto = supplyKey == null ? null
                        : com.rtsforeman.legacy.production.recipe.ItemKeyAdapter.toStack(supplyKey);
                net.minecraft.item.ItemStack cableProto = cableKey == null ? null
                        : com.rtsforeman.legacy.production.recipe.ItemKeyAdapter.toStack(cableKey);
                ItemKey scaffoldKey = ItemKey.fromCanonicalKey(StorageAccessConfig.get().getRowSupportItem());
                net.minecraft.item.ItemStack scaffoldProto = scaffoldKey == null ? null
                        : com.rtsforeman.legacy.production.recipe.ItemKeyAdapter.toStack(scaffoldKey);
                if (supplyProto == null) supplyError = "无法解析供能设备物品: " + supplyId;
                else if (cableProto == null) supplyError = "无法解析线缆物品: " + cableId;
                else {
                    ProjectionManager pm = ProjectionManager.get();
                    String tag = orderId.length() > 8 ? orderId.substring(0, 8) : orderId;
                    ForgeDirection supplyFacing = RowLayoutPlanner.lineDirection(facing);
                    for (RowLayoutPlanner.Row r : newRows) {
                        if (r.supply == null) continue;
                        if (pm.addProjection(mc.theWorld, r.supply, supplyProto, supplyFacing,
                                "建设供能:" + tag, false) != null) supplyAdded++;
                        // 供能设备也在第二格 → 没支撑时在它正下方垫一块临时支撑块（放好后由 tick 撤掉）
                        if (!ProjectionManager.hasAdjacentSupport(mc.theWorld, r.supply)) {
                            BlockPos3 below = new BlockPos3(r.supply.x, r.supply.y - 1, r.supply.z);
                            if (scaffoldProto != null
                                    && pm.addProjection(mc.theWorld, below, scaffoldProto,
                                            ForgeDirection.UNKNOWN, "建设供能支撑:" + tag, false) != null) {
                                com.rtsforeman.legacy.building.construction.RowSupplyScaffolds.watch(worldKey, dim, below, r.supply);
                                supplyScaffolds++;
                            }
                        }
                    }
                    // 这次预留的每个槽：线格还空着就补一个线缆投影（续用的槽也补）
                    for (com.rtsforeman.legacy.building.construction.RowRegistry.Slot s : reserved) {
                        if (!view.isAir(s.line[0], s.line[1], s.line[2])
                                && !view.isReplaceable(s.line[0], s.line[1], s.line[2])) continue;
                        BlockPos3 lp = new BlockPos3(s.line[0], s.line[1], s.line[2]);
                        if (pm.getProjection(dim, lp) != null) continue;
                        if (pm.addProjection(mc.theWorld, lp, cableProto, ForgeDirection.UNKNOWN,
                                "建设管线:" + tag, false) != null) lineAdded++;
                    }
                }
            } catch (Throwable t) {
                supplyError = t.getClass().getSimpleName() + ": " + t.getMessage();
            }
        }
        JsonObject out = ok();
        out.addProperty("supplyProjections", supplyAdded);
        out.addProperty("lineProjections", lineAdded);
        out.addProperty("supplyScaffolds", supplyScaffolds);
        if (!supplyError.isEmpty()) out.addProperty("supplyError", supplyError);
        out.addProperty("orderId", orderId);
        out.addProperty("policy", policy.id());
        out.addProperty("facing", facing.name());
        out.addProperty("machineY", machineY);
        out.addProperty("startRow", startRow);
        out.addProperty("rows", newRows.size());
        out.addProperty("reusedSlots", reusedCount);
        out.addProperty("newSlots", reserved.size() - reusedCount);
        out.add("rowIds", ids);
        JsonArray sj = new JsonArray();
        for (com.rtsforeman.legacy.building.construction.RowRegistry.Slot s : reserved) {
            JsonObject o = new JsonObject();
            o.addProperty("index", s.index);
            o.addProperty("state", "RESERVED");
            o.add("machine", pos(new BlockPos3(s.machine[0], s.machine[1], s.machine[2])));
            o.add("line", pos(new BlockPos3(s.line[0], s.line[1], s.line[2])));
            sj.add(o);
        }
        out.add("slots", sj);
        out.add("order", orderJson(order));
        return out.toString();
    }

    /**
     * 排式布局的设备型号（供能设备 / 线缆 / 蒸汽管 / 排气孔 / 临时支撑块）：不带参数=读；
     * 带任一字段=改并立即持久化（StorageAccessConfig → properties + storage_kv）。
     */
    private static String rowSettings(JsonObject a) {
        StorageAccessConfig cfg = StorageAccessConfig.get();
        String supply = optStr(a, "supplyItem");
        String cable = optStr(a, "cableItem");
        String steam = optStr(a, "steamPipeItem");
        String vent = optStr(a, "steamVentItem");
        String support = optStr(a, "supportItem");
        if (supply != null || cable != null || steam != null || vent != null || support != null) {
            cfg.setRowLayoutItems(supply, cable, steam, vent, support);
        }
        JsonObject out = ok();
        out.addProperty("supplyItem", cfg.getRowSupplyItem());
        out.addProperty("cableItem", cfg.getRowCableItem());
        out.addProperty("steamPipeItem", cfg.getRowSteamPipeItem());
        out.addProperty("steamVentItem", cfg.getRowSteamVentItem());
        out.addProperty("supportItem", cfg.getRowSupportItem());
        return out.toString();
    }

    /**
     * 线缆连接诊断 / 重算。只读：列出每排线格的 TE 与 mConnections（客户端）；fix=true 时在服务端世界
     * 对每个 MetaPipeEntity 调 checkConnections()（按相邻方块重新决定连接）并 markBlockForUpdate 同步。
     */
    private static String rowsCables(Minecraft mc, JsonObject a) {
        boolean fix = a != null && a.has("fix") && a.get("fix").getAsBoolean();
        JsonObject out = ok();
        try {
            com.rtsforeman.legacy.building.construction.RowRegistry reg =
                    com.rtsforeman.legacy.building.construction.RowRegistry.forGame();
            if (reg == null) return err("RowRegistry 不可用");
            String wk = BuildOrderStore.currentWorldKey(mc);
            int dim = mc.theWorld.provider.dimensionId;
            net.minecraft.server.MinecraftServer srv = net.minecraft.server.MinecraftServer.getServer();
            net.minecraft.world.World cw = mc.theWorld;
            net.minecraft.world.World sw = srv != null ? srv.worldServerForDimension(dim) : null;
            JsonArray arr = new JsonArray();
            int fixed = 0, cableCount = 0;
            for (com.rtsforeman.legacy.building.construction.RowRegistry.RowRecord r
                    : reg.list(wk, dim)) {
                if (com.rtsforeman.legacy.building.construction.RowRegistry.STATUS_CANCELLED.equals(r.status)) continue;
                JsonObject rj = new JsonObject();
                rj.addProperty("id", r.id);
                JsonArray cs = new JsonArray();
                for (int[] c : r.lines) {
                    cableCount++;
                    JsonObject cj = new JsonObject();
                    cj.addProperty("x", c[0]);
                    cj.addProperty("y", c[1]);
                    cj.addProperty("z", c[2]);
                    net.minecraft.tileentity.TileEntity cte = cw.getTileEntity(c[0], c[1], c[2]);
                    cj.addProperty("clientTe", cte == null ? "" : cte.getClass().getSimpleName());
                    if (cte instanceof gregtech.api.metatileentity.BaseMetaPipeEntity) {
                        cj.addProperty("clientConn",
                                ((gregtech.api.metatileentity.BaseMetaPipeEntity) cte).getConnections() & 0xFF);
                    }
                    if (fix && sw != null) {
                        try {
                            net.minecraft.tileentity.TileEntity ste = sw.getTileEntity(c[0], c[1], c[2]);
                            if (ste instanceof gregtech.api.metatileentity.BaseMetaPipeEntity) {
                                gregtech.api.metatileentity.BaseMetaPipeEntity bp =
                                        (gregtech.api.metatileentity.BaseMetaPipeEntity) ste;
                                cj.addProperty("serverBefore", bp.getConnections() & 0xFF);
                                Object mte = bp.getMetaTileEntity();
                                if (mte instanceof gregtech.api.metatileentity.MetaPipeEntity) {
                                    gregtech.api.metatileentity.MetaPipeEntity mp2 =
                                            (gregtech.api.metatileentity.MetaPipeEntity) mte;
                                    // GT6 风格电缆下 checkConnections 只重试已连接的边 → 直接六向 connect 一遍，
                                    // 再把没有邻居的边 disconnect（不要朝天/朝地的开放口）。
                                    for (net.minecraftforge.common.util.ForgeDirection dir
                                            : net.minecraftforge.common.util.ForgeDirection.VALID_DIRECTIONS) {
                                        if (mp2.connect(dir) == 0) mp2.disconnect(dir);
                                    }
                                    for (net.minecraftforge.common.util.ForgeDirection dir
                                            : net.minecraftforge.common.util.ForgeDirection.VALID_DIRECTIONS) {
                                        if (sw.getTileEntity(c[0] + dir.offsetX, c[1] + dir.offsetY,
                                                c[2] + dir.offsetZ) == null) mp2.disconnect(dir);
                                    }
                                    fixed++;
                                }
                                cj.addProperty("serverAfter", bp.getConnections() & 0xFF);
                                sw.markBlockForUpdate(c[0], c[1], c[2]);
                            } else {
                                cj.addProperty("serverTe", ste == null ? "" : ste.getClass().getSimpleName());
                            }
                        } catch (Throwable t) {
                            cj.addProperty("fixError", t.toString());
                        }
                    }
                    cs.add(cj);
                }
                rj.add("lines", cs);
                arr.add(rj);
            }
            out.add("rows", arr);
            out.addProperty("cables", cableCount);
            out.addProperty("rechecked", fixed);
        } catch (Throwable t) {
            out.addProperty("error", t.getClass().getSimpleName() + ": " + t.getMessage());
        }
        return out.toString();
    }

    /** 清掉当前世界/维度的旧工作排记录（只把 work_rows 标 CANCELLED，不碰世界里的方块）。 */
    private static String rowsClear(Minecraft mc, JsonObject a) {
        JsonObject out = ok();
        try {
            com.rtsforeman.legacy.building.construction.RowRegistry reg = com.rtsforeman.legacy.building.construction.RowRegistry.forGame();
            if (reg == null) return err("RowRegistry 不可用");
            String wk = BuildOrderStore.currentWorldKey(mc);
            int dim = mc.theWorld.provider.dimensionId;
            int n = 0;
            for (com.rtsforeman.legacy.building.construction.RowRegistry.RowRecord r : reg.list(wk, dim)) {
                if (com.rtsforeman.legacy.building.construction.RowRegistry.STATUS_CANCELLED.equals(r.status)) continue;
                if (reg.updateStatus(r.id, com.rtsforeman.legacy.building.construction.RowRegistry.STATUS_CANCELLED)) n++;
            }
            out.addProperty("cancelled", n);
        } catch (Throwable t) {
            out.addProperty("error", t.getClass().getSimpleName() + ": " + t.getMessage());
        }
        return out.toString();
    }

    /**
     * 「可达最近」路径规划开关（读/改，立即持久化）：reachPlacement=false → 回到旧的欧氏距离/规划顺序行为；
     * true → 真实步行代价的最近可达（默认）。用来切换两种放置顺序做对比，不用热加载。
     */
    private static String placementSettings(JsonObject a) {
        if (a != null && a.has("reachPlacement") && !a.get("reachPlacement").isJsonNull()) {
            try {
                com.rtsforeman.legacy.building.placement.PlacementNavConfig
                        .setReachEnabled(a.get("reachPlacement").getAsBoolean());
            } catch (Throwable ignored) {
            }
        }
        JsonObject out = ok();
        out.addProperty("reachPlacement",
                com.rtsforeman.legacy.building.placement.PlacementNavConfig.isReachEnabled());
        return out.toString();
    }

    /**
     * 补水工单执行开关（自动 / 开 / 关；读/改，立即持久化到当前世界/维度）：
     * 关 = 永不执行工单；开 = 工单优先（可抢占其它自动化）；自动 = 用户空闲 5 秒后才执行，
     * 被 WASD/空格打断后退避到 15 秒 / 1 分钟。不带 mode = 只读当前档位与门控运行时状态。
     */
    private static String workflowSettings(JsonObject a) {
        com.rtsforeman.legacy.world.StorageAccessConfig cfg = com.rtsforeman.legacy.world.StorageAccessConfig.get();
        cfg.ensureLoadedCurrent();
        String raw = optStr(a, "mode");
        if (raw != null) {
            com.rtsforeman.legacy.workflow.WorkflowGate.Mode mode =
                    com.rtsforeman.legacy.workflow.WorkflowGate.parseMode(raw, null);
            if (mode == null) {
                return err(RtsI18n.zhEn("mode 必须是 auto / on / off（自动 / 开 / 关）",
                        "mode must be auto / on / off"));
            }
            cfg.setWorkflowMode(mode.wire);
            com.rtsforeman.legacy.workflow.WorkflowRuntime.get().applyMode(mode, System.currentTimeMillis());
        }
        JsonObject out = ok();
        JsonObject gate = com.rtsforeman.legacy.workflow.WorkflowRuntime.get().gateSnapshot();
        out.add("workflowGate", gate);
        out.addProperty("mode", gate.get("mode").getAsString());
        return out.toString();
    }

    /** 蒸汽机族（含「高压蒸汽…」）：这一族用锅炉 + 蒸汽管道作供能，和电力机的电池箱 + 线缆不能同排。 */
    private static boolean isSteamDevice(String deviceId) {
        try {
            BuildDevice d = BuildDeviceCatalog.get().byId(deviceId);
            return d != null && d.displayName != null && d.displayName.contains("蒸汽");
        } catch (Throwable t) {
            return false;
        }
    }

    /** 可选字符串参数：没给返回 null，给了（包括空串）返回其值。 */
    private static String optStr(JsonObject a, String key) {
        if (a == null || !a.has(key) || a.get(key).isJsonNull()) return null;
        try {
            return a.get(key).getAsString();
        } catch (Throwable t) {
            return null;
        }
    }

    private static String submitRoof(Minecraft mc, JsonObject a) {
        StorageAccessConfig.WorkArea area = resolveArea(a);
        if (area == null) return err(RtsI18n.zhEn("找不到工作区（areaIndex / area）", "Work area not found (areaIndex / area)"));
        Integer roofY = optInt(a, "roofY");
        if (roofY == null) return err(RtsI18n.zhEn("缺少 roofY（顶棚高度）", "Missing roofY"));
        String roofItem = str(a, "roofItem", str(a, "fillItem", ""));
        BuildOrder order = BuildOrderManager.get().submitRoofOrder(area, roofY, roofItem);
        if (order == null) {
            return err(RtsI18n.zhEn("顶棚下单失败：roofY 不在选区 Y 范围内，或不在世界/订单上限",
                    "Roof submit failed: roofY outside the area's Y range, not in world, or order limit reached"));
        }
        JsonObject out = ok();
        out.add("order", orderJson(order));
        return out.toString();
    }

    private static String cancel(Minecraft mc, JsonObject a) {
        String id = str(a, "orderId", str(a, "id", "")).trim();
        if (id.isEmpty()) return err(RtsI18n.zhEn("缺少 orderId", "Missing orderId"));
        boolean ok = BuildOrderManager.get().cancelOrder(id);
        JsonObject out = ok();
        out.addProperty("cancelled", ok);
        if (!ok) out.addProperty("error", RtsI18n.zhEn("订单已完成或无法取消", "Order already finished or cannot be cancelled"));
        return out.toString();
    }

    private static String retry(Minecraft mc, JsonObject a) {
        String id = str(a, "orderId", str(a, "id", "")).trim();
        if (id.isEmpty()) return err(RtsI18n.zhEn("缺少 orderId", "Missing orderId"));
        // 口子：有布局策略的设备，只许重试「按排」下的订单（占过工作排槽位）。老的 AUTO 散点订单（pendingSites 由
        // BatchSitePlanner 算）一旦重试就又会绕过工作排 / 供能 / 线缆 —— 拒绝，让用户重新按排建设。
        try {
            BuildOrder old = BuildOrderManager.get().findOrder(id);
            if (old != null && old.kind == BuildOrder.Kind.BUILD && old.deviceId != null && !old.deviceId.isEmpty()) {
                BuildDevice dev = BuildDeviceCatalog.get().byId(old.deviceId);
                boolean rowCapable = dev != null
                        && com.rtsforeman.legacy.building.construction.RowLayoutPolicies.forDevice(dev) != null;
                boolean rowOrder = rowCapable
                        && com.rtsforeman.legacy.building.construction.RowBuildFlow.isRowOrder(mc, id);
                if (rowCapable && !rowOrder) {
                    return err(RtsI18n.zhEn("该设备有布局策略（按排建设），这条旧订单不是按排下的（散点下单），不能重试；请重新点「建设」按排下单。",
                            "This device has a row-layout policy; this legacy non-row order cannot be retried. Submit a new order (row build)."));
                }
                if (rowOrder) {
                    // 再查：这条订单占的排登记的 policyId 必须 == 该设备当前的布局策略 id。
                    // 旧几何（如箱子 ...gap）登记的排已经不适配当前策略 → 重试会按旧几何继续错放，拒绝。
                    try {
                        String cur = com.rtsforeman.legacy.building.construction.RowLayoutPolicies.forDevice(dev).id();
                        boolean stale = false;
                        com.rtsforeman.legacy.building.construction.RowRegistry reg =
                                com.rtsforeman.legacy.building.construction.RowRegistry.forGame();
                        if (reg != null && mc != null && mc.theWorld != null) {
                            String wk = BuildOrderStore.currentWorldKey(mc);
                            int dim = mc.theWorld.provider.dimensionId;
                            for (com.rtsforeman.legacy.building.construction.RowRegistry.RowRecord rr : reg.list(wk, dim)) {
                                if (rr == null) continue;
                                boolean related = id.equals(rr.orderId);
                                if (!related && rr.slots != null) {
                                    for (com.rtsforeman.legacy.building.construction.RowRegistry.Slot s : rr.slots) {
                                        if (s != null && id.equals(s.orderId)) { related = true; break; }
                                    }
                                }
                                if (!related) continue;
                                if (rr.policyId == null || !cur.equals(rr.policyId)) { stale = true; break; }
                            }
                        }
                        if (stale) {
                            return err(RtsI18n.zhEn("这条订单占的工作排是按旧的布局策略登记的（和该设备现在的布局策略不一致），不能重试；请重新点「建设」按排下单。",
                                    "The work row registered for this order uses an outdated layout policy; cannot retry. Submit a new row-build order."));
                        }
                    } catch (Throwable ignored) {
                    }
                }
            }
        } catch (Throwable ignored) {
        }
        boolean ok = BuildOrderManager.get().retryOrder(id);
        JsonObject out = ok();
        out.addProperty("retried", ok);
        if (!ok) out.addProperty("error", RtsI18n.zhEn("无法重试：正在执行或已达重试上限", "Cannot retry: running or retry limit reached"));
        return out.toString();
    }

    /**
     * S4 P3：用户显式「跳过供电并完成」——只对 Stage.POWER 且未结束的订单有效；
     * 取消其未完成供电工单（已落地线缆保留），订单记「未供电（原因）」→ DONE。
     */
    private static String skipPower(Minecraft mc, JsonObject a) {
        String id = str(a, "orderId", str(a, "id", "")).trim();
        if (id.isEmpty()) return err(RtsI18n.zhEn("缺少 orderId", "Missing orderId"));
        BuildOrderManager mgr = BuildOrderManager.get();
        boolean ok = mgr.skipPowerAndComplete(id);
        JsonObject out = ok();
        out.addProperty("skippedPower", ok);
        out.addProperty("completed", ok);
        if (!ok) {
            out.addProperty("error", RtsI18n.zhEn("订单不在供电阶段或已完成/取消",
                    "Order is not in the power stage, or already done/cancelled"));
        }
        BuildOrder order = mgr.findOrder(id);
        if (order != null) out.add("order", orderJson(order));
        return out.toString();
    }

    // ---------------------------------------------------------------------
    //  S5 maintenance watches（只读巡检；P1 不含维修/重建动作）
    // ---------------------------------------------------------------------

    private static String watchStatus(Minecraft mc, JsonObject a) {
        MaintenanceService svc = MaintenanceService.get();
        MaintenanceSnapshot snap = svc.snapshot();
        String stateFilter = str(a, "state", "").trim().toUpperCase(Locale.ROOT);
        String idFilter = str(a, "id", str(a, "watchId", "")).trim();
        int limit = clamp(num(a, "limit", 100), 1, 200);
        int offset = Math.max(0, num(a, "offset", 0));

        JsonObject out = ok();
        out.addProperty("worldKey", snap.worldKey);
        out.addProperty("dim", snap.dimensionId);
        out.addProperty("sampledAt", snap.sampledAt);
        out.addProperty("total", snap.total);
        out.addProperty("watchCount", snap.total);
        out.addProperty("enabled", snap.enabled);
        out.addProperty("healthy", snap.healthy);
        out.addProperty("problem", snap.problem);
        out.addProperty("unknown", snap.unknown);
        out.add("watchesByState", stateCounts(snap));
        out.addProperty("nextProbeId", svc.getNextProbeId());
        out.addProperty("nextProbeAt", svc.getNextProbeAt());
        out.addProperty("activeActionWatchId", svc.getActiveActionWatchId());
        out.addProperty("activeActionKind", svc.getActiveActionKind());
        out.addProperty("alertCount", svc.getAlertCount());
        out.add("policy", policyJson(svc));

        JsonArray matched = new JsonArray();
        for (MaintenanceSnapshot.Entry e : snap.entries) {
            if (!stateFilter.isEmpty() && (e.state == null || !stateFilter.equals(e.state.name()))) continue;
            if (!idFilter.isEmpty() && !idFilter.equals(e.id)) continue;
            matched.add(watchEntryJson(e));
        }
        JsonArray page = new JsonArray();
        for (int i = offset; i < matched.size() && i < offset + limit; i++) page.add(matched.get(i));
        out.addProperty("matched", matched.size());
        out.addProperty("offset", offset);
        out.addProperty("limit", limit);
        out.add("watches", page);
        return out.toString();
    }

    private static String watchAdd(Minecraft mc, JsonObject a) {
        Integer x = optInt(a, "x");
        Integer y = optInt(a, "y");
        Integer z = optInt(a, "z");
        if (x == null || y == null || z == null) {
            return err(RtsI18n.zhEn("缺少坐标 x / y / z（整数字段）", "Missing integer coordinates x / y / z"));
        }
        WatchSource source = parseWatchSource(str(a, "source", "MANUAL"));
        String displayName = str(a, "displayName", "");
        String sourceRef = str(a, "sourceRef", "");
        MaintenanceService.AdoptResult r = MaintenanceService.get().adopt(
                mc, new BlockPos3(x, y, z), source, displayName, sourceRef);
        if (!r.ok()) {
            JsonObject out = new JsonObject();
            out.addProperty("ok", false);
            out.addProperty("status", r.status);
            out.addProperty("error", adoptError(r));
            return out.toString();
        }
        JsonObject out = ok();
        out.addProperty("status", r.status);
        out.addProperty("created", r.added());
        out.add("watch", watchJson(r.watch));
        return out.toString();
    }

    private static String watchRemove(Minecraft mc, JsonObject a) {
        MaintenanceService svc = MaintenanceService.get();
        StationWatch w = resolveWatch(svc, a);
        if (w == null) return err(RtsI18n.zhEn("找不到监视目标（id 或 x/y/z）", "Watch not found (id or x/y/z)"));
        boolean ok = svc.removeWatch(w.id);
        JsonObject out = ok();
        out.addProperty("removed", ok);
        out.addProperty("id", w.id);
        out.addProperty("watchCount", svc.snapshot().total);
        if (!ok) out.addProperty("error", RtsI18n.zhEn("删除失败", "Remove failed"));
        return out.toString();
    }

    private static String watchSetEnabled(Minecraft mc, JsonObject a, boolean resume) {
        MaintenanceService svc = MaintenanceService.get();
        StationWatch w = resolveWatch(svc, a);
        if (w == null) return err(RtsI18n.zhEn("找不到监视目标（id 或 x/y/z）", "Watch not found (id or x/y/z)"));
        boolean ok = resume ? svc.resumeWatch(w.id) : svc.pauseWatch(w.id);
        JsonObject out = ok();
        out.addProperty(resume ? "resumed" : "paused", ok);
        out.addProperty("id", w.id);
        out.addProperty("state", w.state == null ? "" : w.state.name());
        out.add("watch", watchJson(w));
        if (!ok) out.addProperty("error", RtsI18n.zhEn("操作失败", "Operation failed"));
        return out.toString();
    }

    private static StationWatch resolveWatch(MaintenanceService svc, JsonObject a) {
        String id = str(a, "id", str(a, "watchId", "")).trim();
        if (!id.isEmpty()) return svc.findWatchById(id);
        Integer x = optInt(a, "x");
        Integer y = optInt(a, "y");
        Integer z = optInt(a, "z");
        if (x == null || y == null || z == null) return null;
        return svc.findWatchAt(new BlockPos3(x, y, z));
    }

    private static WatchSource parseWatchSource(String raw) {
        String s = raw == null ? "" : raw.trim().toUpperCase(Locale.ROOT).replace('-', '_');
        if (s.equals("BUILT_BY_ORDER") || s.equals("BUILD_ORDER") || s.equals("ORDER")) return WatchSource.BUILT_BY_ORDER;
        if (s.equals("POWER_TICKET") || s.equals("POWER")) return WatchSource.POWER_TICKET;
        return WatchSource.MANUAL;
    }

    private static String adoptError(MaintenanceService.AdoptResult r) {
        switch (r.status) {
            case MaintenanceService.ADOPT_ALREADY_WATCHED:
                return RtsI18n.zhEn("该坐标已在监视中（同身份，幂等）", "Already watched with the same identity (idempotent)");
            case MaintenanceService.ADOPT_CONFLICT:
                return RtsI18n.zhEn("该坐标已有身份不同的监视目标；请先移除旧目标",
                        "A watch with a different identity already exists at this position; remove it first");
            case MaintenanceService.ADOPT_LIMIT_REACHED:
                return RtsI18n.zhEn("监视目标已达上限（200）", "Watch limit reached (200)");
            default:
                return RtsI18n.zhEn("该坐标当前没有可识别的机器（区块未加载 / 不是 GT 单方块或多方块 / 原版熔炉）",
                        "No recognizable machine at this position (chunk unloaded / not a GT machine or vanilla furnace)");
        }
    }

    private static JsonObject stateCounts(MaintenanceSnapshot snap) {
        JsonObject byState = new JsonObject();
        for (WatchState s : WatchState.values()) byState.addProperty(s.name(), snap.count(s));
        return byState;
    }

    private static JsonObject policyJson(MaintenanceService svc) {
        JsonObject p = new JsonObject();
        p.addProperty("shallowIntervalMs", svc.policy().shallowIntervalMs);
        p.addProperty("deepIntervalMs", svc.policy().deepIntervalMs);
        p.addProperty("unknownRetryMs", svc.policy().unknownRetryMs);
        p.addProperty("alertCooldownMs", svc.policy().alertCooldownMs);
        p.addProperty("autoRepair", svc.policy().autoRepair);
        p.addProperty("autoRebuild", svc.policy().autoRebuild);
        return p;
    }

    private static JsonObject watchEntryJson(MaintenanceSnapshot.Entry e) {
        JsonObject j = new JsonObject();
        j.addProperty("id", e.id);
        j.addProperty("displayName", e.displayName);
        j.addProperty("stationType", e.stationType);
        j.addProperty("machineId", e.machineId);
        if (e.pos != null) {
            j.add("pos", pos(e.pos));
            j.addProperty("x", e.pos.x);
            j.addProperty("y", e.pos.y);
            j.addProperty("z", e.pos.z);
        }
        j.addProperty("tier", e.tier);
        j.addProperty("metaTileId", e.metaTileId);
        j.addProperty("source", e.source);
        j.addProperty("sourceRef", e.sourceRef);
        j.addProperty("state", e.state == null ? "" : e.state.name());
        j.addProperty("stateLabel", e.state == null ? "" : e.state.label());
        j.addProperty("lastHealth", e.lastHealth == null ? "" : e.lastHealth.name());
        j.addProperty("lastIssueCode", e.lastIssueCode);
        j.addProperty("detail", e.detail);
        j.addProperty("enabled", e.enabled);
        j.addProperty("autoMaintenance", e.autoMaintenance);
        j.addProperty("autoRebuild", e.autoRebuild);
        j.addProperty("abandoned", e.abandoned);
        j.addProperty("consecutiveFailures", e.consecutiveFailures);
        j.addProperty("repairAttempts", e.repairAttempts);
        j.addProperty("createdAt", e.createdAt);
        j.addProperty("lastCheckedAt", e.lastCheckedAt);
        j.addProperty("nextCheckAt", e.nextCheckAt);
        j.addProperty("cooldownUntil", e.cooldownUntil);
        j.addProperty("lastAlertAt", e.lastAlertAt);
        j.addProperty("lastAttemptAt", e.lastAttemptAt);
        JsonArray issues = new JsonArray();
        for (String code : e.issueCodes) if (code != null) issues.add(new com.google.gson.JsonPrimitive(code));
        j.add("issues", issues);
        return j;
    }

    private static JsonObject watchJson(StationWatch w) {
        JsonObject j = new JsonObject();
        if (w == null) return j;
        j.addProperty("id", w.id);
        j.addProperty("displayName", w.displayName == null ? "" : w.displayName);
        j.addProperty("stationType", w.stationType == null ? "" : w.stationType);
        j.addProperty("machineId", w.machineId == null ? "" : w.machineId);
        if (w.controllerPos != null) {
            j.add("pos", pos(w.controllerPos));
            j.addProperty("x", w.controllerPos.x);
            j.addProperty("y", w.controllerPos.y);
            j.addProperty("z", w.controllerPos.z);
        }
        j.addProperty("dim", w.dimensionId);
        j.addProperty("tier", w.tier);
        j.addProperty("metaTileId", w.metaTileId);
        j.addProperty("source", w.source == null ? "" : w.source.name());
        j.addProperty("sourceRef", w.sourceRef == null ? "" : w.sourceRef);
        j.addProperty("state", w.state == null ? "" : w.state.name());
        j.addProperty("stateLabel", w.state == null ? "" : w.state.label());
        j.addProperty("lastHealth", w.lastHealth == null ? "" : w.lastHealth.name());
        j.addProperty("lastIssueCode", w.lastIssueCode == null ? "" : w.lastIssueCode);
        j.addProperty("detail", w.detail == null ? "" : w.detail);
        j.addProperty("enabled", w.enabled);
        j.addProperty("autoMaintenance", w.autoMaintenance);
        j.addProperty("autoRebuild", w.autoRebuild);
        j.addProperty("abandoned", w.abandoned);
        j.addProperty("consecutiveFailures", w.consecutiveFailures);
        j.addProperty("repairAttempts", w.repairAttempts);
        j.addProperty("createdAt", w.createdAt);
        j.addProperty("lastCheckedAt", w.lastCheckedAt);
        j.addProperty("nextCheckAt", w.nextCheckAt);
        j.addProperty("cooldownUntil", w.cooldownUntil);
        j.addProperty("lastAlertAt", w.lastAlertAt);
        j.addProperty("lastAttemptAt", w.lastAttemptAt);
        return j;
    }

    // ---------------------------------------------------------------------
    //  S4 P2 power tickets (external API only; submitted/advanced by PowerTicketManager)
    // ---------------------------------------------------------------------

    private static JsonObject powerSummary() {
        PowerTicketManager mgr = PowerTicketManager.get();
        List<PowerTicket> all = mgr.tickets();
        JsonObject o = new JsonObject();
        JsonObject byState = new JsonObject();
        int active = 0, blocked = 0, done = 0;
        PowerTicket latest = null;
        for (PowerTicket t : all) {
            if (t == null) continue;
            String s = t.state().name();
            byState.addProperty(s, byState.has(s) ? byState.get(s).getAsInt() + 1 : 1);
            if (t.state().isActive()) active++;
            if (t.state() == PowerTicket.State.BLOCKED) blocked++;
            if (t.state() == PowerTicket.State.DONE) done++;
            if (latest == null || t.updatedAt() >= latest.updatedAt()) latest = t;
        }
        o.addProperty("total", all.size());
        o.addProperty("active", active);
        o.addProperty("blocked", blocked);
        o.addProperty("done", done);
        o.add("byState", byState);
        if (latest != null) {
            o.addProperty("latestId", latest.id());
            o.addProperty("latestState", latest.state().name());
            o.addProperty("latestDetail", latest.detail());
        }
        return o;
    }

    private static String powerStatus(Minecraft mc, JsonObject a) {
        PowerTicketManager mgr = PowerTicketManager.get();
        String idFilter = str(a, "ticketId", str(a, "id", "")).trim();
        String stateFilter = str(a, "state", "").trim().toUpperCase(Locale.ROOT);
        Integer fx = optInt(a, "x");
        Integer fy = optInt(a, "y");
        Integer fz = optInt(a, "z");
        BlockPos3 posFilter = fx != null && fy != null && fz != null ? new BlockPos3(fx, fy, fz) : null;
        int limit = clamp(num(a, "limit", 40), 1, 200);
        int offset = Math.max(0, num(a, "offset", 0));

        JsonObject out = ok();
        out.addProperty("worldLoaded", mgr.isWorldLoaded());
        out.addProperty("maxTickets", PowerTicketManager.MAX_TICKETS);
        out.addProperty("placeBatchSize", PowerTicketManager.PLACE_BATCH_SIZE);
        out.addProperty("maxProjectionRetries", PowerTicketManager.MAX_PROJECTION_RETRIES);
        out.addProperty("maxPlanAttempts", PowerTicket.MAX_PLAN_ATTEMPTS);
        out.addProperty("retryDelayMs", PowerTicket.DEFAULT_RETRY_DELAY_MS);
        out.addProperty("reservationTtlMs", PowerTicket.RESERVATION_TTL_MS);
        out.add("summary", powerSummary());
        out.addProperty("connectFacesAutomation", false);
        out.addProperty("note", RtsI18n.zhEn(
                "连接面自动补/断（CONNECTING）未实现：PLACING 完成后直接 VERIFYING，缺面/偷接会报 BLOCKED。",
                "Automatic face reconnection (CONNECTING) is not implemented: PLACING goes straight to VERIFYING; missing/extra connections end BLOCKED."));

        List<PowerTicket> all = mgr.tickets();
        JsonArray matched = new JsonArray();
        for (PowerTicket t : all) {
            if (t == null) continue;
            if (!idFilter.isEmpty() && !idFilter.equals(t.id())) continue;
            if (!stateFilter.isEmpty() && !stateFilter.equals(t.state().name())) continue;
            if (posFilter != null && !powerTicketTouches(t, posFilter)) continue;
            matched.add(powerTicketJson(t));
        }
        JsonArray page = new JsonArray();
        for (int i = offset; i < matched.size() && i < offset + limit; i++) page.add(matched.get(i));
        out.addProperty("matched", matched.size());
        out.addProperty("offset", offset);
        out.addProperty("limit", limit);
        out.add("tickets", page);
        return out.toString();
    }

    private static boolean powerTicketTouches(PowerTicket t, BlockPos3 pos) {
        if (pos.equals(t.stationPos())) return true;
        for (PowerDemand d : t.sinks()) if (pos.equals(d.sinkPos)) return true;
        return false;
    }

    private static String powerSubmit(Minecraft mc, JsonObject a) {
        PowerTicketManager mgr = PowerTicketManager.get();
        String orderId = str(a, "orderId", "").trim();
        Integer x = optInt(a, "x");
        Integer y = optInt(a, "y");
        Integer z = optInt(a, "z");
        String recipeHint = str(a, "recipeHint", "");
        int minTier = Math.max(0, num(a, "minTier", 0));
        Long recipeEutOpt = optLong(a, "recipeEut");
        long recipeEut = recipeEutOpt == null ? -1L : Math.max(-1L, recipeEutOpt);
        String label = str(a, "label", "");
        PowerTicketManager.SubmitResult r;
        if (!orderId.isEmpty()) {
            r = mgr.submitForOrder(orderId, recipeHint, minTier, recipeEut);
        } else if (x != null && y != null && z != null) {
            r = mgr.submitAt(new BlockPos3(x, y, z), null, recipeHint, minTier, recipeEut, label);
        } else {
            return err(RtsI18n.zhEn(
                    "需要整数坐标 x / y / z（站点控制器或能源输入仓），或者 orderId",
                    "Need integer coordinates x / y / z (station controller or energy input hatch) or orderId"));
        }
        if (!r.ok) return err(r.error);
        JsonObject out = ok();
        out.addProperty("created", r.created);
        out.addProperty("id", r.ticket.id());
        out.addProperty("state", r.ticket.state().name());
        out.addProperty("detail", r.ticket.detail());
        out.addProperty("existing", !r.created);
        if (!r.created) {
            out.addProperty("note", RtsI18n.zhEn("同一 sink 集已有活跃供电工单，本次复用（幂等）。",
                    "An active ticket for the same sink set already exists; reused (idempotent)."));
        }
        out.add("ticket", powerTicketJson(r.ticket));
        return out.toString();
    }

    private static String powerCancel(Minecraft mc, JsonObject a) {
        PowerTicketManager mgr = PowerTicketManager.get();
        PowerTicket t = resolvePowerTicket(mgr, a);
        if (t == null) return err(RtsI18n.zhEn("找不到供电工单（需要 ticketId / id，或 x/y/z）",
                "Power ticket not found (ticketId / id, or x/y/z)"));
        PowerTicketManager.ActionResult r = mgr.cancel(t.id());
        if (!r.ok) return err(r.error);
        JsonObject out = ok();
        out.addProperty("cancelled", true);
        out.addProperty("id", r.ticket.id());
        out.addProperty("state", r.ticket.state().name());
        out.addProperty("detail", r.ticket.detail());
        out.add("ticket", powerTicketJson(r.ticket));
        return out.toString();
    }

    private static String powerRetry(Minecraft mc, JsonObject a) {
        PowerTicketManager mgr = PowerTicketManager.get();
        PowerTicket t = resolvePowerTicket(mgr, a);
        if (t == null) return err(RtsI18n.zhEn("找不到供电工单（需要 ticketId / id，或 x/y/z）",
                "Power ticket not found (ticketId / id, or x/y/z)"));
        PowerTicketManager.ActionResult r = mgr.retry(t.id());
        if (!r.ok) return err(r.error);
        JsonObject out = ok();
        out.addProperty("retried", true);
        out.addProperty("id", r.ticket.id());
        out.addProperty("state", r.ticket.state().name());
        out.addProperty("detail", r.ticket.detail());
        out.addProperty("attempts", r.ticket.attempts());
        out.add("ticket", powerTicketJson(r.ticket));
        return out.toString();
    }

    private static PowerTicket resolvePowerTicket(PowerTicketManager mgr, JsonObject a) {
        String id = str(a, "ticketId", str(a, "id", "")).trim();
        if (!id.isEmpty()) return mgr.findTicket(id);
        Integer x = optInt(a, "x");
        Integer y = optInt(a, "y");
        Integer z = optInt(a, "z");
        if (x == null || y == null || z == null) return null;
        PowerTicket latest = mgr.findLatestAt(new BlockPos3(x, y, z));
        if (latest != null) return latest;
        return null;
    }

    private static JsonObject powerTicketJson(PowerTicket t) {
        JsonObject j = new JsonObject();
        if (t == null) return j;
        j.addProperty("id", t.id());
        j.addProperty("worldKey", t.worldKey());
        j.addProperty("dim", t.dim());
        j.addProperty("ownerOrderId", t.ownerOrderId() == null ? "" : t.ownerOrderId());
        j.addProperty("state", t.state().name());
        j.addProperty("stateLabel", powerStateLabel(t.state()));
        j.addProperty("terminal", t.state().isTerminal());
        j.addProperty("detail", t.detail());
        j.addProperty("lastError", t.lastError());
        j.addProperty("attempts", t.attempts());
        j.addProperty("nextRetryAt", t.nextRetryAt());
        j.addProperty("createdAt", t.createdAt());
        j.addProperty("updatedAt", t.updatedAt());
        j.addProperty("recipeHint", t.recipeHint());
        j.addProperty("minTier", t.recipeMinTier());
        j.addProperty("recipeEut", t.recipeEut());
        if (t.stationPos() != null) {
            j.add("stationPos", pos(t.stationPos()));
            j.addProperty("x", t.stationPos().x);
            j.addProperty("y", t.stationPos().y);
            j.addProperty("z", t.stationPos().z);
        }
        JsonArray sinks = new JsonArray();
        for (PowerDemand d : t.sinks()) {
            JsonObject sj = new JsonObject();
            sj.add("pos", pos(d.sinkPos));
            sj.addProperty("x", d.sinkPos.x);
            sj.addProperty("y", d.sinkPos.y);
            sj.addProperty("z", d.sinkPos.z);
            sj.addProperty("label", d.label);
            sj.addProperty("tier", d.tier);
            sj.addProperty("voltage", d.effectiveVoltage());
            sj.addProperty("amps", d.requiredAmps());
            sj.addProperty("euPerTick", d.euPerTick);
            sj.addProperty("estimated", d.estimated);
            sj.addProperty("demandSource", d.demandSource);
            sj.addProperty("acceptSides", d.acceptSides);
            sinks.add(sj);
        }
        j.add("sinks", sinks);
        PowerPlan plan = t.plan();
        int total = plan == null ? 0 : plan.cellAmps.size();
        int placed = t.placedCables().size();
        j.addProperty("placedCables", placed);
        j.addProperty("totalCables", total);
        j.addProperty("progress", total <= 0 ? 0.0 : Math.min(1.0, (double) placed / (double) total));
        j.add("plan", plan == null ? null : powerPlanJson(plan));
        JsonArray placedCells = new JsonArray();
        for (BlockPos3 p : t.placedCables()) placedCells.add(pos(p));
        j.add("placedCells", placedCells);
        PowerVerification v = t.verification();
        if (v != null) {
            JsonObject vj = new JsonObject();
            vj.addProperty("verdict", v.verdict.name());
            vj.addProperty("ok", v.verdict.ok());
            vj.addProperty("deliveredEuT", v.deliveredEuT);
            vj.addProperty("maxHops", v.maxHops);
            vj.addProperty("sourceActiveAt", v.sourceActiveAt);
            vj.addProperty("checkedAt", v.checkedAt);
            vj.addProperty("detail", v.detail);
            j.add("verification", vj);
        }
        JsonArray reservations = new JsonArray();
        for (PowerReservationRegistry.Entry e : PowerTicketManager.get().reservationsFor(t.id())) {
            JsonObject ej = new JsonObject();
            ej.add("sourcePos", pos(e.sourcePos));
            ej.addProperty("amps", e.amps);
            ej.addProperty("committed", e.committed);
            ej.addProperty("expiresAt", e.expiresAt);
            reservations.add(ej);
        }
        j.add("reservations", reservations);
        return j;
    }

    private static JsonObject powerPlanJson(PowerPlan plan) {
        JsonObject p = new JsonObject();
        p.addProperty("feasible", plan.feasible());
        p.addProperty("routes", plan.routes.size());
        p.addProperty("cableCells", plan.cellAmps.size());
        p.addProperty("demandEuT", plan.demandEuT);
        p.addProperty("reservedEuT", plan.reservedEuT);
        p.addProperty("maxTier", plan.maxTier);
        JsonObject needs = new JsonObject();
        for (java.util.Map.Entry<String, Integer> e : plan.itemNeeds.entrySet()) {
            needs.addProperty(e.getKey(), e.getValue());
        }
        p.add("itemNeeds", needs);
        JsonArray routes = new JsonArray();
        for (PowerRoute r : plan.routes) {
            JsonObject rj = new JsonObject();
            rj.add("sourcePos", pos(r.sourcePos));
            rj.add("sinkPos", pos(r.sinkPos));
            rj.addProperty("cableId", r.cableId);
            rj.addProperty("amps", r.amps);
            rj.addProperty("hops", r.hops);
            rj.addProperty("deliveredEuT", r.deliveredEuT);
            rj.addProperty("euPerTick", r.euPerTick);
            rj.addProperty("voltage", r.voltage);
            rj.addProperty("sharesTrunk", r.sharesTrunk);
            routes.add(rj);
        }
        p.add("routes", routes);
        JsonArray sourceAmps = new JsonArray();
        for (java.util.Map.Entry<BlockPos3, Integer> e : plan.ampReservations.entrySet()) {
            JsonObject aj = new JsonObject();
            aj.add("pos", pos(e.getKey()));
            aj.addProperty("amps", e.getValue());
            sourceAmps.add(aj);
        }
        p.add("ampReservations", sourceAmps);
        JsonArray shortages = new JsonArray();
        for (Shortage s : plan.shortages) {
            JsonObject sj = new JsonObject();
            sj.addProperty("code", s.code.name());
            sj.addProperty("blocking", s.blocking());
            sj.add("sinkPos", s.sinkPos == null ? null : pos(s.sinkPos));
            sj.add("sourcePos", s.sourcePos == null ? null : pos(s.sourcePos));
            sj.addProperty("needed", s.needed);
            sj.addProperty("have", s.have);
            sj.addProperty("detail", s.detail);
            shortages.add(sj);
        }
        p.add("shortages", shortages);
        return p;
    }

    private static String powerStateLabel(PowerTicket.State s) {
        if (s == null) return "";
        switch (s) {
            case PLANNING: return RtsI18n.zhEn("规划中", "Planning");
            case PLACING: return RtsI18n.zhEn("布线中", "Placing cables");
            case CONNECTING: return RtsI18n.zhEn("校正连接面", "Connecting faces");
            case VERIFYING: return RtsI18n.zhEn("验证中", "Verifying");
            case DONE: return RtsI18n.zhEn("已供电（结构验证通过）", "Powered (structural verification passed)");
            case BLOCKED: return RtsI18n.zhEn("供电受阻（可重试）", "Blocked (retryable)");
            case FAILED: return RtsI18n.zhEn("供电失败（需手动重试）", "Failed (manual retry needed)");
            case CANCELLED: return RtsI18n.zhEn("已取消", "Cancelled");
            default: return s.name();
        }
    }

    // ---------------------------------------------------------------------
    //  JSON builders
    // ---------------------------------------------------------------------

    private static JsonObject orderJson(BuildOrder o) {
        JsonObject j = new JsonObject();
        if (o == null) return j;
        j.addProperty("id", o.id);
        boolean roof = false;
        String kind = "BUILD";
        try {
            roof = o.isRoof();
            if (roof) kind = "ROOF";
            else if (o.isFlattenOnly()) kind = "FLATTEN";
        } catch (Throwable ignored) {
        }
        j.addProperty("kind", kind);
        j.addProperty("deviceId", o.deviceId);
        j.addProperty("deviceName", kind.equals("FLATTEN") ? RtsI18n.zhEn("场地整平", "Flatten site")
                : (kind.equals("ROOF") ? RtsI18n.zhEn("顶棚", "Roof") : deviceName(o.deviceId)));
        j.addProperty("state", o.getState().name());
        j.addProperty("stage", o.getStage() == null ? "" : o.getStage().name());
        j.addProperty("stateText", o.getStateText());
        j.addProperty("terminal", o.isTerminal());
        j.addProperty("count", o.count);
        j.addProperty("sitesBuilt", o.getSitesBuilt());
        j.addProperty("layout", o.layout == null ? "AUTO" : o.layout.name());
        j.addProperty("progressDone", o.getProgressDone());
        j.addProperty("progressTotal", o.getProgressTotal());
        j.addProperty("attempts", o.getAttempts());
        j.addProperty("detail", o.getDetail() == null ? "" : o.getDetail());
        j.addProperty("lastError", o.getLastError() == null ? "" : o.getLastError());
        j.addProperty("areaLabel", o.areaLabel == null ? "" : o.areaLabel);
        j.addProperty("fillItem", o.fillItem == null ? "" : o.fillItem);
        j.addProperty("createdAt", o.createdAt);
        j.addProperty("updatedAt", o.getUpdatedAt());
        if (o.targetY != BuildOrder.NO_TARGET_Y) j.addProperty("targetY", o.targetY); else j.add("targetY", null);
        if (o.getResolvedY() != BuildOrder.NO_TARGET_Y) j.addProperty("resolvedY", o.getResolvedY()); else j.add("resolvedY", null);
        if (roof) {
            j.addProperty("roofY", o.roofY);
            j.addProperty("roofItem", o.roofItem == null ? "" : o.roofItem);
        }
        try {
            if (o.isStructure()) {
                j.addProperty("structure", true);
                j.addProperty("structureId", o.structureId == null ? "" : o.structureId);
                j.addProperty("requiredTier", o.requiredTier);
                j.addProperty("structureMode", o.structureMode == null ? "AUTO" : o.structureMode);
                j.addProperty("structureFacing", o.structureFacing == null ? "" : o.structureFacing);
            }
        } catch (Throwable ignored) {
        }
        try {
            j.addProperty("pendingSites", o.getPendingSites().size());
        } catch (Throwable ignored) {
        }
        if (o.getSite() != null) {
            JsonObject s = pos(o.getSite().pos);
            s.addProperty("facing", o.getSite().facing == null ? "UNKNOWN" : o.getSite().facing.name());
            j.add("site", s);
        }
        if (o.getStationPos() != null) j.add("stationPos", pos(o.getStationPos()));
        // ---- S4 P3：供电阶段/工单镜像（工单详情以 PowerTicketManager 的实时状态为准）----
        try {
            j.addProperty("skipPower", o.isSkipPower());
            j.addProperty("powerWarning", o.getPowerWarning() == null ? "" : o.getPowerWarning());
            JsonArray built = new JsonArray();
            for (BuildOrder.Site builtSite : o.getBuiltSites()) {
                if (builtSite == null) continue;
                JsonObject bj = pos(builtSite.pos);
                bj.addProperty("facing", builtSite.facing == null ? "UNKNOWN" : builtSite.facing.name());
                built.add(bj);
            }
            j.add("builtSites", built);
            String ticketId = o.getPowerTicketId();
            if (ticketId == null || ticketId.isEmpty()) j.add("powerTicketId", null);
            else j.addProperty("powerTicketId", ticketId);
            PowerTicket pt = ticketId == null || ticketId.isEmpty() ? null
                    : PowerTicketManager.get().findTicket(ticketId);
            String ticketState = pt != null ? pt.state().name()
                    : (o.getPowerTicketState() == null ? "" : o.getPowerTicketState());
            j.addProperty("powerTicketState", ticketState);
            j.addProperty("powerBlocked", o.getState() == BuildOrder.State.POWER_BLOCKED
                    || (pt != null && pt.state() == PowerTicket.State.BLOCKED));
            if (pt != null) {
                j.addProperty("powerTicketDetail", pt.detail() == null ? "" : pt.detail());
                j.addProperty("powerTicketError", pt.lastError() == null ? "" : pt.lastError());
                j.addProperty("powerTicketAttempts", pt.attempts());
                j.addProperty("powerTicketNextRetryAt", pt.nextRetryAt());
                j.addProperty("powerTicketUpdatedAt", pt.updatedAt());
            }
        } catch (Throwable ignored) {
        }
        return j;
    }

    private static String deviceName(String deviceId) {
        if (deviceId == null) return "";
        try {
            BuildDevice d = BuildDeviceCatalog.get().byId(deviceId);
            if (d != null && d.displayName != null) return d.displayName;
        } catch (Throwable ignored) {
        }
        return deviceId;
    }

    private static JsonObject deviceJson(BuildDevice d) {
        JsonObject j = new JsonObject();
        j.addProperty("id", d.id);
        j.addProperty("name", d.displayName);
        j.addProperty("stationType", d.stationType);
        j.addProperty("stationKind", d.stationKind == null ? "" : d.stationKind);
        j.addProperty("tier", d.tier);
        j.addProperty("multiblock", d.multiblock);
        j.addProperty("tierFlexible", d.tierFlexible);
        if (d.multiblock) j.addProperty("structureId", d.structureId());
        j.addProperty("defaultCount", d.defaultCount);
        j.addProperty("requiresSupportBelow", d.requiresSupportBelow);
        j.addProperty("facing", d.facingPolicy == null ? "" : d.facingPolicy.name());
        j.addProperty("hint", d.buildHint == null ? "" : d.buildHint);
        // 页面「建设」按钮据此决定走「按排建设」（工作排 / 槽 / 供能 / 管线）还是普通批量下单。
        try {
            com.rtsforeman.legacy.building.construction.RowLayoutPolicy rowPolicy =
                    com.rtsforeman.legacy.building.construction.RowLayoutPolicies.forDevice(d);
            j.addProperty("rowPolicyId", rowPolicy == null ? "" : rowPolicy.id());
        } catch (Throwable ignored) {
            j.addProperty("rowPolicyId", "");
        }
        if (d.itemKey != null) {
            j.addProperty("itemRegistryId", d.itemKey.registryId);
            j.addProperty("itemMeta", d.itemKey.meta);
            j.addProperty("itemDisplayName", d.itemKey.displayName);
        }
        return j;
    }

    private static JsonObject pos(BlockPos3 p) {
        JsonObject o = new JsonObject();
        o.addProperty("x", p.x);
        o.addProperty("y", p.y);
        o.addProperty("z", p.z);
        return o;
    }

    // ---------------------------------------------------------------------
    //  args helpers
    // ---------------------------------------------------------------------

    private static StorageAccessConfig.WorkArea resolveArea(JsonObject a) {
        try {
            StorageAccessConfig.get().ensureLoadedCurrent();
            List<StorageAccessConfig.WorkArea> areas = StorageAccessConfig.get().getWorkAreas();
            Integer idx = optInt(a, "areaIndex");
            if (idx != null) {
                if (idx < 0 || idx >= areas.size()) return null;
                return areas.get(idx);
            }
            String label = str(a, "area", "").trim();
            if (label.isEmpty()) return null;
            for (StorageAccessConfig.WorkArea area : areas) {
                if (area != null && area.region() != null && label.equals(area.region().label)) return area;
            }
            return null;
        } catch (Throwable t) {
            return null;
        }
    }

    private static JsonObject ok() {
        JsonObject o = new JsonObject();
        o.addProperty("ok", true);
        return o;
    }

    private static String err(String message) {
        JsonObject o = new JsonObject();
        o.addProperty("ok", false);
        o.addProperty("error", message == null ? "error" : message);
        return o.toString();
    }

    /** S7：创造免材料开关的 JSON 状态（页面开关/提示用）。 */
    private static String creativeJson() {
        JsonObject o = ok();
        o.addProperty("creativeFreeBuild", CREATIVE.configured());
        o.addProperty("creativeBuildActive", CREATIVE.active());
        o.addProperty("playerCreative", CREATIVE.playerCreative());
        return o.toString();
    }

    private static String str(JsonObject a, String key, String def) {
        try {
            JsonElement e = a.get(key);
            if (e == null || e.isJsonNull()) return def;
            String s = e.getAsString();
            return s != null ? s : def;
        } catch (Throwable t) {
            return def;
        }
    }

    private static int num(JsonObject a, String key, int def) {
        try {
            JsonElement e = a.get(key);
            if (e == null || e.isJsonNull()) return def;
            return e.getAsInt();
        } catch (Throwable t) {
            return def;
        }
    }

    private static Integer optInt(JsonObject a, String key) {
        try {
            JsonElement e = a.get(key);
            if (e == null || e.isJsonNull()) return null;
            String raw = e.getAsString();
            if (raw == null || raw.trim().isEmpty()) return null;
            return Integer.valueOf(raw.trim());
        } catch (Throwable t) {
            return null;
        }
    }

    private static Long optLong(JsonObject a, String key) {
        try {
            JsonElement e = a.get(key);
            if (e == null || e.isJsonNull()) return null;
            String raw = e.getAsString();
            if (raw == null || raw.trim().isEmpty()) return null;
            return Long.valueOf(raw.trim());
        } catch (Throwable t) {
            return null;
        }
    }

    private static boolean bool(JsonObject a, String key, boolean def) {
        try {
            JsonElement e = a.get(key);
            if (e == null || e.isJsonNull()) return def;
            return e.getAsBoolean();
        } catch (Throwable t) {
            return def;
        }
    }

    private static int clamp(int v, int min, int max) {
        return Math.max(min, Math.min(max, v));
    }

    // ---------------------------------------------------------------------
    //  外部合成树：仿真求解（复用之前实现的 FeasibilitySimulator / SimulationUiApi）
    // ---------------------------------------------------------------------

    private static String treeSimulate(JsonObject a) {
        try {
            com.rtsforeman.legacy.production.recipe.ProductionQueue q =
                    com.rtsforeman.legacy.production.recipe.ProductionQueue.get();
            String entryId = str(a, "entryId", "");
            com.rtsforeman.legacy.production.recipe.ProductionQueue.QueueEntry e =
                    entryId.isEmpty() ? q.getSelectedEntry() : q.findByEntryId(entryId);
            if (e == null || e.target == null) {
                return err(RtsI18n.zhEn("没有选中队列条目（entryId）", "No queue entry selected (entryId)"));
            }
            if (e.getCount() <= 0) return err(RtsI18n.zhEn("队列条目数量为 0", "Queue entry count is 0"));
            // 入口的 ItemKey 可能只有 registryId 当名字（fromCanonicalKey）→ 本地化，摘要/目标名才会是「石头」而非 minecraft:stone。
            com.rtsforeman.legacy.production.recipe.ItemKey simTarget =
                    com.rtsforeman.legacy.external.RtsCraftTreeAdapter.localizeItem(e.target);
            boolean started = com.rtsforeman.legacy.api.ui.SimulationUiApi.get().request(simTarget, e.getCount(),
                    "TOP_UP".equals(str(a,"mode","PRODUCE")),
                    com.rtsforeman.legacy.production.recipe.ToolPolicy.from(a,e), bool(a,"joint",false)?a:null);
            JsonObject out = ok();
            out.addProperty("started", started);
            out.addProperty("serial",com.rtsforeman.legacy.api.ui.SimulationUiApi.get().getSnapshot().serial);
            out.addProperty("entryId", e.entryId);
            out.addProperty("targetName", simTarget.displayName);
            out.addProperty("count", e.getCount());
            out.addProperty("state", com.rtsforeman.legacy.api.ui.SimulationUiApi.get().getSnapshot().state.name());
            return out.toString();
        } catch (Throwable t) {
            return err(RtsI18n.zhEn("仿真求解启动失败: ", "Failed to start simulation: ") + t);
        }
    }

    private static String treeSimStatus(JsonObject a) {
        try {
            com.rtsforeman.legacy.api.ui.SimulationUiApi api = com.rtsforeman.legacy.api.ui.SimulationUiApi.get();
            if (bool(a,"joint",false)) {
                var search=api.session();
                if (search==null) return err("仿真已失效，请重新仿真");
                return search.read(a);
            }
            com.rtsforeman.legacy.api.ui.SimulationUiApi.Snapshot s = api.getSnapshot();
            JsonObject out = ok();
            out.addProperty("state", s.state.name());
            out.addProperty("serial", s.serial);
            out.addProperty("targetName", s.targetName());
            out.addProperty("count", s.count);
            out.addProperty("startedAtMs", s.startedAtMs);
            out.addProperty("finishedAtMs", s.finishedAtMs);
            out.addProperty("elapsedMs", s.finishedAtMs > 0 ? s.finishedAtMs - s.startedAtMs : 0L);
            if (s.error != null) out.addProperty("error", s.error);
            if (s.replayFailure != null) out.addProperty("replayFailure", s.replayFailure);
            out.addProperty("adoption", api.getAdoption().name());
            if (api.getAdoptionNotice() != null) out.addProperty("adoptionNotice", api.getAdoptionNotice());
            if (s.result != null) {
                out.addProperty("status", s.result.status.name());
                out.addProperty("summary", s.result.summary == null ? "" : s.result.summary);
                out.addProperty("feasible", s.result.feasible());
                out.addProperty("mode", s.result.craftGoal ? "PRODUCE" : "TOP_UP");
                out.addProperty("needed", s.result.needed);
                out.addProperty("stockCovered", s.result.stockCovered);
                out.addProperty("unverifiedTools", s.result.hasUnverifiedTools());
                out.addProperty("gaps", s.result.gaps == null ? 0 : s.result.gaps.size());
                if (s.result.stats != null) {
                    out.addProperty("nodes", s.result.stats.nodes);
                    out.addProperty("truncation", s.result.stats.truncation.name());
                    out.addProperty("toolTruncated", s.result.stats.toolTruncated);
                    out.addProperty("elapsedMs", s.result.stats.elapsedMs);
                }
                // 仿真见证树（FEASIBLE）/ 残缺树（非 FEASIBLE）：页面在「不能 replay 成 plan」时也可以直接显示它，
                // 而不是只给一句 summary（eg. 石头：可采集 → 只有 GATHER 缺口，没有可执行 plan）。
                try {
                    // SVG can request the same, already computed result beyond the viewport budget.
                    int treeLimit = bool(a,"exportSvg",false) ? 16000 : 800;
                    if (s.result.witness != null) {
                        out.add("witness", com.rtsforeman.legacy.external.RtsCraftTreeAdapter.treeNodeJson(
                                s.result.witness, "0", new int[1], treeLimit));
                    }
                    if (s.result.partialTree != null) {
                        out.add("partialTree", com.rtsforeman.legacy.external.RtsCraftTreeAdapter.treeNodeJson(
                                s.result.partialTree, "0", new int[1], treeLimit));
                    }
                    JsonArray gapArr = new JsonArray();
                    if (s.result.gaps != null) {
                        for (com.rtsforeman.legacy.production.recipe.FeasibilitySimulator.Gap g : s.result.gaps) {
                            if (g == null) continue;
                            JsonObject go = new JsonObject();
                            if (g.item != null) {
                                go.addProperty("itemKey", g.item.canonicalKey());
                                go.addProperty("itemName",
                                        com.rtsforeman.legacy.external.RtsCraftTreeAdapter.localizeItem(g.item).displayName);
                            }
                            go.addProperty("missingCount", g.missingCount);
                            go.addProperty("detail", g.detail == null ? "" : g.detail);
                            go.addProperty("kind", g.kind == null ? "" : g.kind.name());
                            go.addProperty("tier", g.tier);
                            gapArr.add(go);
                        }
                    }
                    out.add("gapList", gapArr);
                    // 待建机器（ghost 站点）：缺机器时仿真继续走，页面据此显示「待建」并展开机器物品子树 / 放置节点。
                    out.add("ghostMachines", com.rtsforeman.legacy.external.RtsCraftTreeAdapter.ghostMachinesJson(s.result.ghostMachines));
                    out.addProperty("ghostCount", s.result.ghostCount());
                    out.addProperty("hasGhosts", s.result.hasGhosts());
                } catch (Throwable ignored) {
                }
            }
            out.addProperty("hasPlan", s.plan != null);
            return out.toString();
        } catch (Throwable t) {
            return err(RtsI18n.zhEn("读取仿真状态失败: ", "Failed to read simulation state: ") + t);
        }
    }

    // ---------------------------------------------------------------------
    //  工序机器：状态 / 位置 / 所属区域（合成树节点上的机器图标 → 弹窗）
    // ---------------------------------------------------------------------

    private static String stationInfo(JsonObject a) {
        try {
            net.minecraft.client.Minecraft mc = net.minecraft.client.Minecraft.getMinecraft();
            if (mc == null || mc.theWorld == null || mc.thePlayer == null) {
                return err(RtsI18n.zhEn("玩家当前未进入世界", "Player not in world"));
            }
            int x = num(a, "x", Integer.MIN_VALUE);
            int y = num(a, "y", Integer.MIN_VALUE);
            int z = num(a, "z", Integer.MIN_VALUE);
            if (x == Integer.MIN_VALUE || y == Integer.MIN_VALUE || z == Integer.MIN_VALUE) {
                return err(RtsI18n.zhEn("缺少坐标 x / y / z", "Missing integer coordinates x / y / z"));
            }
            com.rtsforeman.legacy.world.BlockPos3 pos = new com.rtsforeman.legacy.world.BlockPos3(x, y, z);
            JsonObject out = ok();
            out.addProperty("x", x);
            out.addProperty("y", y);
            out.addProperty("z", z);
            out.addProperty("dim", mc.theWorld.provider != null ? mc.theWorld.provider.dimensionId : 0);

            boolean loaded = false;
            try { loaded = mc.theWorld.blockExists(x, y, z); } catch (Throwable ignored) {}
            out.addProperty("loaded", loaded);

            net.minecraft.tileentity.TileEntity te = null;
            if (loaded) {
                try { te = mc.theWorld.getTileEntity(x, y, z); } catch (Throwable ignored) {}
            }
            com.rtsforeman.legacy.world.WorldStation s = null;
            try { s = com.rtsforeman.legacy.world.StationRegistry.get().getStationAt(pos); } catch (Throwable ignored) {}
            if (s == null && te != null) {
                try {
                    s = com.rtsforeman.legacy.world.GtMachineInspector.inspectTileEntity(mc.theWorld, te, pos);
                } catch (Throwable ignored) {}
            }
            out.addProperty("found", s != null || te != null);
            out.addProperty("registered", s != null);
            out.addProperty("hasTileEntity", te != null);
            if (s != null) {
                out.addProperty("name", s.displayName == null ? "" : s.displayName);
                out.addProperty("machineId", s.machineId == null ? "" : s.machineId);
                out.addProperty("machineType", s.type == null ? "" : s.type.name());
                out.addProperty("tier", s.tier);
                out.addProperty("metaTileId", s.metaTileId);
            }
            try {
                if (te != null && te.getBlockType() != null) {
                    out.addProperty("blockName", te.getBlockType().getLocalizedName());
                }
            } catch (Throwable ignored) {}
            if (!out.has("name") && out.has("blockName")) {
                out.addProperty("name", out.get("blockName").getAsString());
            }
            if (te != null) {
                try {
                    out.addProperty("active", com.rtsforeman.legacy.world.GtMachineInspector.isMachineActive(te));
                } catch (Throwable ignored) {}
                try {
                    if (te instanceof gregtech.api.interfaces.tileentity.IGregTechTileEntity) {
                        gregtech.api.interfaces.tileentity.IGregTechTileEntity gt =
                                (gregtech.api.interfaces.tileentity.IGregTechTileEntity) te;
                        Object ff = gt.getFrontFacing();
                        out.addProperty("frontFacing", ff == null ? "" : ff.toString());
                        try {
                            Object me = gt.getMetaTileEntity();
                            if (me instanceof gregtech.api.metatileentity.implementations.MTEBasicMachine) {
                                Object mf = ((gregtech.api.metatileentity.implementations.MTEBasicMachine) me).mMainFacing;
                                out.addProperty("mainFacing", mf == null ? "" : mf.toString());
                            }
                        } catch (Throwable ignored) {}
                    }
                } catch (Throwable ignored) {}
            }

            // 所属工作区（当前世界/维度的 WorkArea 列表里，看哪个区的 region 包含该坐标）
            try {
                com.rtsforeman.legacy.world.StorageAccessConfig cfg = com.rtsforeman.legacy.world.StorageAccessConfig.get();
                cfg.ensureLoadedCurrent();
                java.util.List<com.rtsforeman.legacy.world.StorageAccessConfig.WorkArea> areas = cfg.getWorkAreas();
                for (int i = 0; i < areas.size(); i++) {
                    com.rtsforeman.legacy.world.StorageAccessConfig.WorkArea wa = areas.get(i);
                    if (wa == null || wa.region() == null || !wa.region().contains(pos)) continue;
                    JsonObject aj = new JsonObject();
                    aj.addProperty("index", i);
                    aj.addProperty("label", wa.region().label == null ? "" : wa.region().label);
                    aj.addProperty("scope", wa.scope() == null ? "" : wa.scope().name());
                    aj.addProperty("enabled", wa.enabled());
                    try { aj.addProperty("facing", wa.facingOrDefault().name()); } catch (Throwable ignored) {}
                    out.add("area", aj);
                    if (wa.enabled()) break;
                }
            } catch (Throwable ignored) {}

            // 维护监视状态（如果这台机器被纳入维护监视）
            try {
                com.rtsforeman.legacy.building.maintenance.MaintenanceSnapshot snap =
                        com.rtsforeman.legacy.building.maintenance.MaintenanceService.get().snapshot();
                if (snap != null && snap.entries != null) {
                    for (com.rtsforeman.legacy.building.maintenance.MaintenanceSnapshot.Entry e : snap.entries) {
                        if (e == null || e.pos == null || !e.pos.equals(pos)) continue;
                        JsonObject mj = new JsonObject();
                        mj.addProperty("id", e.id == null ? "" : e.id);
                        mj.addProperty("state", e.state == null ? "" : e.state.name());
                        mj.addProperty("lastHealth", e.lastHealth == null ? "" : e.lastHealth.name());
                        mj.addProperty("lastIssueCode", e.lastIssueCode == null ? "" : e.lastIssueCode);
                        mj.addProperty("detail", e.detail == null ? "" : e.detail);
                        mj.addProperty("enabled", e.enabled);
                        mj.addProperty("autoMaintenance", e.autoMaintenance);
                        out.add("maintenance", mj);
                        break;
                    }
                }
            } catch (Throwable ignored) {}

            // ---- 诊断（2026-12-24）：蒸汽 / EU / 设置读数（客户端 TE + 集成服务端 TE 的真值）----
            try {
                JsonObject dj = new JsonObject();
                diagTile(dj, "client", te);
                try {
                    net.minecraft.server.MinecraftServer srv = net.minecraft.server.MinecraftServer.getServer();
                    if (srv != null) {
                        net.minecraft.world.World sw = srv.worldServerForDimension(
                                mc.theWorld.provider.dimensionId);
                        if (sw != null) {
                            diagTile(dj, "server", sw.blockExists(x, y, z) ? sw.getTileEntity(x, y, z) : null);
                        }
                    }
                } catch (Throwable t) {
                    dj.addProperty("serverErr", String.valueOf(t));
                }
                out.add("diag", dj);
            } catch (Throwable ignored) {}
            return out.toString();
        } catch (Throwable t) {
            return err(RtsI18n.zhEn("读取机器状态失败: ", "Failed to read machine info: ") + t);
        }
    }

    private static void diagTile(JsonObject dj, String k, net.minecraft.tileentity.TileEntity te) {
        try {
            if (te == null) {
                dj.addProperty(k + "Present", false);
                return;
            }
            dj.addProperty(k + "Present", true);
            if (!(te instanceof gregtech.api.interfaces.tileentity.IGregTechTileEntity)) return;
            gregtech.api.interfaces.tileentity.IGregTechTileEntity gt =
                    (gregtech.api.interfaces.tileentity.IGregTechTileEntity) te;
            String[] ms = {"getStoredSteam", "getStoredEU", "isActive", "isAllowedToWork", "getErrorDisplayID"};
            for (String m : ms) {
                try {
                    Object v = gt.getClass().getMethod(m).invoke(gt);
                    dj.addProperty(k + "." + m, String.valueOf(v));
                } catch (Throwable ignored) {
                }
            }
            Object mte = gt.getMetaTileEntity();
            if (mte == null) return;
            dj.addProperty(k + ".mte", mte.getClass().getSimpleName());
            try {
                dj.addProperty(k + ".frontFacing", String.valueOf(gt.getFrontFacing()));
                if (mte instanceof gregtech.api.metatileentity.implementations.MTEBasicMachine) {
                    dj.addProperty(k + ".mainFacing", String.valueOf(
                            ((gregtech.api.metatileentity.implementations.MTEBasicMachine) mte).mMainFacing));
                }
            } catch (Throwable ignored) {
            }
            for (String f : new String[]{"mTemperature", "mHadNoWater", "mProcessingEnergy", "fuelMaxEnergy",
                    "mNeedsSteamVenting", "mFluid", "mSteam", "mSteamAmount", "mTank",
                    "mStuttering", "mProgresstime", "mMaxProgresstime", "mEUt", "mOutputBlocked"}) {
                diagField(dj, k, mte, f);
            }
            try {
                java.lang.reflect.Field invF = null;
                Class<?> c = mte.getClass();
                while (c != null && c != Object.class && invF == null) {
                    try {
                        invF = c.getDeclaredField("mInventory");
                    } catch (NoSuchFieldException e) {
                        c = c.getSuperclass();
                    }
                }
                if (invF != null) {
                    invF.setAccessible(true);
                    Object arr = invF.get(mte);
                    if (arr instanceof Object[]) {
                        JsonArray ja = new JsonArray();
                        int i = 0;
                        for (Object it : (Object[]) arr) {
                            if (it instanceof net.minecraft.item.ItemStack) {
                                net.minecraft.item.ItemStack st = (net.minecraft.item.ItemStack) it;
                                ja.add(new com.google.gson.JsonPrimitive(
                                        i + "=" + st.stackSize + "x " + st.getDisplayName()));
                            }
                            i++;
                        }
                        dj.add(k + ".inventory", ja);
                    }
                }
            } catch (Throwable ignored) {
            }
        } catch (Throwable t) {
            dj.addProperty(k + "Err", String.valueOf(t));
        }
    }

    private static void diagField(JsonObject dj, String k, Object o, String field) {
        try {
            Class<?> c = o.getClass();
            while (c != null && c != Object.class) {
                try {
                    java.lang.reflect.Field f = c.getDeclaredField(field);
                    f.setAccessible(true);
                    Object v = f.get(o);
                    if (v instanceof net.minecraftforge.fluids.FluidStack) {
                        dj.addProperty(k + "." + field, ((net.minecraftforge.fluids.FluidStack) v).amount + " mB");
                    } else {
                        dj.addProperty(k + "." + field, String.valueOf(v));
                    }
                    return;
                } catch (NoSuchFieldException e) {
                    c = c.getSuperclass();
                }
            }
        } catch (Throwable ignored) {
        }
    }

    /**
     * 仿真最高电压等级（-1=自动按站点推断，0=ULV/蒸汽…9=UHV）。给 {tier} 就设置并持久化（同游戏内设置），
     * 不给只读。用于让合成树仿真能涉及高于当前站点档位的「待建机器」ghost。
     */
    private static String simVoltage(JsonObject a) {
        try {
            com.rtsforeman.legacy.api.ui.ConfigUiApi cfg = com.rtsforeman.legacy.api.ui.ConfigUiApi.get();
            if (a.has("tier") && !a.get("tier").isJsonNull()) {
                cfg.setSimulationMaxVoltageTier(num(a, "tier", -1));
            }
            JsonObject out = ok();
            out.addProperty("simulationMaxVoltageTier", com.rtsforeman.legacy.RtsConfig.simulationMaxVoltageTier);
            out.addProperty("hint", "-1=自动(按已绑定站点推断)，0=ULV/蒸汽…9=UHV");
            return out.toString();
        } catch (Throwable t) {
            return err(RtsI18n.zhEn("设置仿真电压失败: ", "Failed to set simulation voltage: ") + t);
        }
    }
}
