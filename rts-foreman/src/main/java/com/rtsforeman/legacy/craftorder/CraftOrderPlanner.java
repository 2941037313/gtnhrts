package com.rtsforeman.legacy.craftorder;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

/**
 * 把 {@code RtsCraftTreeAdapter.treeNodeJson} 产出的 witness 树压成工单任务列表
 * （docs/2026-12-24-craft-tree-machine-placement-workorder.md §0.6 / §4.3）。
 *
 * <p><b>任务粒度（按最初定稿，2026-12-24 16:2x 改正）</b>：一条 {@code CRAFT} 任务 = 一个「目标物品」，
 * 它内部的所有中间产物 / 子合成 / 批次都是这条任务内部的阶段（多阶段 {@code ProductionPlan} 由
 * ProductionJob 一次跑完），<b>不</b>各自编号成工单任务。「缺一台机器」按 §4.3 的「三步」补：</p>
 * <pre>
 *   [1] CRAFT(机器物品 ×1)   ← 机器物品不在库存（machineTree 可解）时才有
 *   [2] PLACE(机器)          ← 缺机器时才有（同一设备物品 只放一次）
 *   [3] CRAFT(目标 ×count)   ← 整棵树都在这一条任务内部执行
 * </pre>
 *
 * <p>所以 flatten 只输出：缺机器的 PLACE（后序，先内层机器）＋（可选）机器物品的 CRAFT，
 * 最后是<b>唯一一条</b>根目标的 {@code CRAFT}。中间节点不再生成 CRAFT 任务。</p>
 *
 * <p>纯 JSON 处理、无 Minecraft 依赖，可安全在任意线程 / 无头环境调用。</p>
 */
public final class CraftOrderPlanner {
    private static final int MAX_DEPTH = 64;
    private static final int MAX_VISITED = 8000;

    private CraftOrderPlanner() {}

    /**
     * witness 树 → 任务列表（seq 1..n）：[PLACE / 机器物品 CRAFT ...] + 一条根目标 CRAFT。
     *
     * @param witnessNode   witness 根节点 JSON（{@code treeNodeJson} 输出；可为 null → 空列表）
     * @param targetItemKey 目标 canonical key（根节点缺 item 时兜底；可 null）
     * @param targetName    目标展示名（根节点缺 item 时兜底；可 null）
     * @param targetCount   目标数量（根 CRAFT 的数量）
     */
    public static List<CraftOrderTask> flatten(JsonObject witnessNode, String targetItemKey,
                                               String targetName, int targetCount) {
        List<CraftOrderTask> out = new ArrayList<>();
        if (witnessNode == null) return out;
        Context ctx = new Context();
        ctx.targetItemKey = targetItemKey == null ? "" : targetItemKey;
        ctx.targetName = targetName == null ? "" : targetName;
        ctx.targetCount = targetCount;
        ctx.createdAt = CraftOrder.nowIso();
        // 任何未解析的设备依赖都应阻止整单，不能留下部分可执行任务。
        collectMachineTasks(witnessNode, 0, out, ctx);
        out.add(craftTask(witnessNode, 0, ctx, true));
        for (int i = 0; i < out.size(); i++) {
            out.get(i).seq = i + 1;
        }
        return out;
    }

    /**
     * witness 树里是否还有 ghost（待建）节点。runtime 的单任务预检用它判断「机器是否已就绪」。
     * 会同时遍历 children 与 machineTree。
     */
    public static boolean containsGhost(JsonObject node) {
        return containsGhost(node, 0, new int[] { 0 });
    }

    private static boolean containsGhost(JsonObject node, int depth, int[] visited) {
        if (node == null || depth > MAX_DEPTH) return false;
        if (++visited[0] > MAX_VISITED * 2) return false;
        if (CraftOrderUtil.bool(node, "ghost", false)) return true;
        JsonArray children = CraftOrderUtil.arr(node, "children");
        if (children != null) {
            for (JsonElement el : children) {
                if (el == null || !el.isJsonObject()) continue;
                if (containsGhost(el.getAsJsonObject(), depth + 1, visited)) return true;
            }
        }
        JsonObject machineTree = CraftOrderUtil.obj(node, "machineTree");
        return machineTree != null && containsGhost(machineTree, depth + 1, visited);
    }

    /** 后序遍历：只收「缺机器的 PLACE（+ 机器物品 CRAFT）」，不再给中间节点生成 CRAFT。 */
    private static void collectMachineTasks(JsonObject node, int depth, List<CraftOrderTask> out, Context ctx) {
        if (node == null || depth > MAX_DEPTH || ++ctx.visited > MAX_VISITED
                || CraftOrderUtil.bool(node, "truncated", false))
            throw new IllegalArgumentException("合成树未完整展开，无法确认设备依赖");
        if (CraftOrderUtil.bool(node, "missing", false) || CraftOrderUtil.bool(node, "unverified", false)
                || CraftOrderUtil.bool(node, "stationMissing", false))
            throw new IllegalArgumentException("合成依赖未满足 " + CraftOrderUtil.str(node, "statusNote", ""));
        JsonArray children = CraftOrderUtil.arr(node, "children");
        if (children != null) {
            for (JsonElement el : children) {
                if (el == null || !el.isJsonObject()) throw new IllegalArgumentException("合成树节点无效");
                collectMachineTasks(el.getAsJsonObject(), depth + 1, out, ctx);
            }
        }
        if (!CraftOrderUtil.bool(node, "ghost", false)) return;
        addMachineTask(node, depth, out, ctx);
    }

    /** 一台缺的机器 → [CRAFT 机器物品 ×1] → PLACE(机器)。同一设备物品 只做一次。 */
    private static void addMachineTask(JsonObject node, int depth, List<CraftOrderTask> out, Context ctx) {
        JsonObject place = CraftOrderUtil.obj(node, "place");
        JsonObject recipe = CraftOrderUtil.obj(node, "recipe");
        String recipeMachineId = recipe != null ? CraftOrderUtil.str(recipe, "machineId", "") : "";
        String recipeMachineName = recipe != null ? CraftOrderUtil.str(recipe, "machineName", "") : "";
        int recipeMinTier = recipe != null ? CraftOrderUtil.integer(recipe, "minTier", 0) : 0;

        String machineId = CraftOrderUtil.firstNonEmpty(
                place != null ? CraftOrderUtil.str(place, "machineId", "") : "",
                CraftOrderUtil.str(node, "machineId", ""), recipeMachineId);
        String machineName = CraftOrderUtil.firstNonEmpty(
                place != null ? CraftOrderUtil.str(place, "machineName", "") : "",
                CraftOrderUtil.str(node, "machineName", ""), recipeMachineName);
        int minTier = place != null ? CraftOrderUtil.integer(place, "minTier", recipeMinTier) : recipeMinTier;
        String placeItemKey = CraftOrderUtil.firstNonEmpty(CraftOrderUtil.str(place, "itemKey", ""),
                CraftOrderUtil.str(node, "machineItemKey", ""));
        if (placeItemKey.isEmpty()) throw new IllegalArgumentException("没有设备物品映射 " + machineName);
        if (ctx.plannedMachines.contains(placeItemKey)) return;
        if (!ctx.visiting.add(placeItemKey)) throw new IllegalArgumentException("设备制造依赖循环 " + machineName);

        JsonObject machineTree = CraftOrderUtil.obj(node, "machineTree");
        String sourceKey = CraftOrderUtil.str(CraftOrderUtil.obj(machineTree, "item"), "key", "");
        if (!placeItemKey.equals(sourceKey))
            throw new IllegalArgumentException("缺少匹配的设备来源 " + machineName);
        collectMachineTasks(machineTree, depth + 1, out, ctx);
        if (CraftOrderUtil.integer(machineTree, "stock", 0) < 1) {
            CraftOrderTask machineCraft = craftTask(machineTree, depth + 1, ctx, false);
            if (machineCraft == null) throw new IllegalArgumentException("没有可执行的设备配方 " + machineName);
            out.add(machineCraft);
        }
        ctx.visiting.remove(placeItemKey);
        ctx.plannedMachines.add(placeItemKey);

        String placeTitle = place != null ? CraftOrderUtil.str(place, "title", "") : "";
        CraftOrderTask p = new CraftOrderTask();
        p.kind = CraftOrderTask.KIND_PLACE;
        p.title = CraftOrderUtil.firstNonEmpty(placeTitle,
                machineName.isEmpty() ? "" : "放置 " + machineName, "放置机器");
        p.itemKey = placeItemKey;
        p.itemName = CraftOrderUtil.firstNonEmpty(
                place != null ? CraftOrderUtil.str(place, "machineName", "") : "",
                machineName, p.itemKey);
        p.count = 1;
        p.machineId = machineId;
        p.machineName = machineName;
        p.minTier = Math.max(0, minTier);
        p.deviceId = place != null ? CraftOrderUtil.str(place, "deviceId", "") : "";
        p.state = CraftOrderTask.STATE_PENDING;
        p.detail = "";
        p.repaired = false;
        p.origin = CraftOrderTask.ORIGIN_INITIAL;
        p.createdAt = ctx.createdAt;
        out.add(p);
    }

    /**
     * 一个可合成的目标 → 一条 CRAFT 任务（根目标即使没有 recipe 也建一条，好让 runtime 报出缺口原因）。
     * 根 CRAFT 在 {@code ctx.targetCount > 0} 时数量恒取调用方目标数（不是 witness 根 required = 目标数 − 库存覆盖），
     * 非根（机器物品子树）仍走 required → crafted → 1；targetCount 非正时保留原兜底。
     */
    private static CraftOrderTask craftTask(JsonObject node, int depth, Context ctx, boolean root) {
        if (node == null) return null;
        JsonObject recipe = CraftOrderUtil.obj(node, "recipe");
        if (recipe == null && !root) return null;
        JsonObject item = CraftOrderUtil.obj(node, "item");
        String itemKey = item != null ? CraftOrderUtil.str(item, "key", "") : "";
        String itemName = item != null ? CraftOrderUtil.str(item, "displayName", "") : "";

        // 根节点缺 item 时用调用方给的 target 兜底（仅 depth==0，machineTree 子树不兜底）。
        if (root) {
            if (itemKey.isEmpty()) itemKey = ctx.targetItemKey;
            if (itemName.isEmpty()) itemName = ctx.targetName;
        }
        if (itemName.isEmpty()) itemName = itemKey;

        int required = CraftOrderUtil.integer(node, "required", 0);
        if (required <= 0) required = CraftOrderUtil.integer(node, "crafted", 0);
        if (required <= 0 && root) required = ctx.targetCount;
        if (required <= 0) required = 1;
        // W1：witness 根 required 是扣除库存覆盖后的缺口；若直接当任务 count，库存已有 21 的「×128」只会做 107。
        // 根任务数量按调用方目标数（与 title/count 同步），非根机器物品子树不动。
        if (root && ctx.targetCount > 0) required = ctx.targetCount;

        String machineId = recipe != null ? CraftOrderUtil.str(recipe, "machineId", "") : "";
        String machineName = recipe != null ? CraftOrderUtil.str(recipe, "machineName", "") : "";
        int minTier = recipe != null ? CraftOrderUtil.integer(recipe, "minTier", 0) : 0;

        CraftOrderTask t = new CraftOrderTask();
        t.kind = CraftOrderTask.KIND_CRAFT;
        t.title = "合成 " + itemName + " ×" + required;
        t.itemKey = itemKey;
        t.itemName = itemName;
        t.count = required;
        t.root = root;
        t.machineId = machineId;
        t.machineName = machineName;
        t.minTier = Math.max(0, minTier);
        t.deviceId = "";
        t.state = CraftOrderTask.STATE_PENDING;
        t.detail = "";
        t.repaired = false;
        t.origin = CraftOrderTask.ORIGIN_INITIAL;
        t.createdAt = ctx.createdAt;
        return t;
    }

    /** 展平用的可变上下文（只在单次 flatten 调用内有效）。 */
    private static final class Context {
        String targetItemKey;
        String targetName;
        int targetCount;
        String createdAt;
        /** 同一工单内按具体设备物品去重，正在解析的设备不能提前视为已建。 */
        final Set<String> visiting = new LinkedHashSet<>();
        final Set<String> plannedMachines = new LinkedHashSet<>();
        int visited;
    }
}
