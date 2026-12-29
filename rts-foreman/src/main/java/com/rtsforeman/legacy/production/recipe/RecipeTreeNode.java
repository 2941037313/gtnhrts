package com.rtsforeman.legacy.production.recipe;

import com.rtsforeman.legacy.client.RtsI18n;
import com.rtsforeman.legacy.world.WorldStation;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 受 NEI-RecipeTree 的 MaterialNode 启发的分层生产配方树节点。
 * 与扁平执行阶段同步构建，使 RTS 界面能够直观展示完整的多阶段机器/合成树、
 * 用红色高亮标出缺失的底层叶节点原料，并支持点击任意节点直接跳转到 NEI 切换替代配方。
 */
public final class RecipeTreeNode {
    public final ItemKey item;
    public final int requiredCount;
    public final int fromStockCount;
    /** 假设缺料补齐后，由前序批次的余量、确定副产物或已预留工具满足的数量。 */
    public final int fromEarlierStages;
    public final int craftedCount;
    public final RecipeStep recipe;
    public final WorldStation station;
    public final int batches;
    public final boolean catalyst;
    public ToolLedger.Need tool;

    RecipeTreeNode toolUse(ToolLedger.Need use) {
        this.tool = use;
        return this;
    }
    public final boolean missing;
    public final boolean hasUnverifiedBranch;
    private final boolean gatherableShortage;
    private final boolean untracedShortage;
    public final String statusNote;
    public final List<RecipeTreeNode> children;

    // ------------------------------------------------------------------
    // ghost（待建机器）步骤：只有 FeasibilitySimulator 会产生；recipe 保留、station 恒为 null。
    // ------------------------------------------------------------------
    /** 待建机器 machineId；非 ghost 步骤为 null（{@link #isGhost()} 以它为准）。 */
    public final String ghostMachineId;
    /** 待建机器显示名（优先候选设备 displayName，否则 recipe.machineName）；非 ghost 为 ""。 */
    public final String ghostMachineName;
    /** 待建机器要求的 minTier；非 ghost 为 0。 */
    public final int ghostMinTier;
    /** BuildDeviceCatalog 候选的 deviceId；没有候选为 ""。 */
    public final String ghostDeviceId;
    /** 机器物品的 canonical key；没有候选为 ""。 */
    public final String ghostItemKey;
    /** 机器物品的 ItemKey（本地化名；供仿真器解 machineTree）；非 ghost / 无候选为 null。 */
    final ItemKey ghostMachineItem;
    /** 放置前的设备来源：库存、制造配方（可能不完整）或缺口叶。无设备物品映射时为 null。 */
    public final RecipeTreeNode machineTree;

    public RecipeTreeNode(ItemKey item, int requiredCount, int fromStockCount, int craftedCount,
                          RecipeStep recipe, WorldStation station, int batches,
                          boolean catalyst, boolean missing, String statusNote,
                          List<RecipeTreeNode> children) {
        this(item, requiredCount, fromStockCount, craftedCount, recipe, station, batches, catalyst, missing,
                statusNote, children, false, 0, null, null, 0, null, null, null, null);
    }

    /**
     * ghost（待建机器）步骤构造：station 恒为 null（不伪造 WorldStation 坐标）；机器元数据见 ghost* 字段。
     * machineTree 由仿真器在求解结束后统一挂上（{@link #withMachineTree(RecipeTreeNode)}）。
     */
    public RecipeTreeNode(ItemKey item, int requiredCount, int fromStockCount, int craftedCount,
                          RecipeStep recipe, int batches, boolean catalyst, boolean missing, String statusNote,
                          List<RecipeTreeNode> children, String ghostMachineId, String ghostMachineName,
                          int ghostMinTier, String ghostDeviceId, String ghostItemKey, ItemKey ghostMachineItem) {
        this(item, requiredCount, fromStockCount, craftedCount, recipe, null, batches, catalyst, missing,
                statusNote, children, false, 0, ghostMachineId, ghostMachineName, ghostMinTier,
                ghostDeviceId, ghostItemKey, ghostMachineItem, null);
    }

    private RecipeTreeNode(ItemKey item, int requiredCount, int fromStockCount, int craftedCount,
                           RecipeStep recipe, WorldStation station, int batches, boolean catalyst, boolean missing,
                           String statusNote, List<RecipeTreeNode> children, boolean unverified, int fromEarlierStages,
                           String ghostMachineId, String ghostMachineName, int ghostMinTier,
                           String ghostDeviceId, String ghostItemKey, ItemKey ghostMachineItem,
                           RecipeTreeNode machineTree) {
        this.item = item;
        this.requiredCount = requiredCount;
        this.fromStockCount = fromStockCount;
        this.fromEarlierStages = fromEarlierStages;
        this.craftedCount = craftedCount;
        this.recipe = recipe;
        this.station = station;
        this.batches = batches;
        this.catalyst = catalyst;
        this.missing = missing;
        this.statusNote = statusNote == null ? "" : statusNote;
        this.ghostMachineId = ghostMachineId;
        this.ghostMachineName = ghostMachineName == null ? "" : ghostMachineName;
        this.ghostMinTier = Math.max(0, ghostMinTier);
        this.ghostDeviceId = ghostDeviceId == null ? "" : ghostDeviceId;
        this.ghostItemKey = ghostItemKey == null ? "" : ghostItemKey;
        this.ghostMachineItem = ghostMachineItem;
        this.machineTree = machineTree;
        this.children = children == null
                ? Collections.emptyList()
                : Collections.unmodifiableList(new ArrayList<>(children));
        this.hasUnverifiedBranch = unverified || (missing && !this.children.isEmpty() && this.children.stream().anyMatch(c -> c != null && c.hasUnverifiedBranch));
        boolean materialGap = missing && recipe == null && !catalyst && !hasUnverifiedBranch
                && !PlanDiagnostics.unavailablePinReason().equals(this.statusNote);
        this.gatherableShortage = materialGap && RawMaterials.canGather(item);
        this.untracedShortage = materialGap && !gatherableShortage && RawMaterials.isUntracedIntermediate(item);
    }

    static String productionNote(RecipeStep recipe, WorldStation station, int batches, boolean chunked) {
        return (station != null ? station.displayName : RtsI18n.tr("gtnhrts.station.inv2x2", "Inventory 2x2"))
                + " x" + batches + (chunked ? " (" + RtsI18n.tr("gtnhrts.plan.chunked", "chunked") + ")" : "")
                + (recipe.requiredCircuit >= 0 ? " [C#" + recipe.requiredCircuit + "]" : "");
    }

    private record InputSlot(int index, ItemKey item) {}

    /** 按实际分波的输入汇总整棵子树。配方槽位相同但选了不同材料时，分别保留。 */
    static List<RecipeTreeNode> waveInputs(List<RecipeTreeNode> waves) {
        if (waves.isEmpty()) return Collections.emptyList();
        if (waves.size() == 1) return waves.get(0).children;
        Map<InputSlot, List<RecipeTreeNode>> slots = new LinkedHashMap<>();
        for (RecipeTreeNode wave : waves) {
            for (int i = 0; i < wave.children.size(); i++) {
                RecipeTreeNode input = wave.children.get(i);
                slots.computeIfAbsent(new InputSlot(i, input.item), k -> new ArrayList<>()).add(input);
            }
        }
        List<RecipeTreeNode> result = new ArrayList<>(slots.size());
        RecipeStep parent = waves.get(0).recipe;
        for (List<RecipeTreeNode> inputs : slots.values()) {
            // 同一件工具可能第一轮才做出来，以后各轮只需复用。
            if (inputs.stream().anyMatch(input -> input.catalyst)) {
                result.add(inputs.stream().filter(input -> input.recipe != null).findFirst().orElse(inputs.get(0)));
                continue;
            }
            // 有的波次直接用库存，有的需要补做。不同加工路线不能合成一条虚假的配方。
            Map<String, List<RecipeTreeNode>> routes = new LinkedHashMap<>();
            for (RecipeTreeNode input : inputs) {
                if (input.recipe != null) {
                    routes.computeIfAbsent(input.recipe.recipeId, k -> new ArrayList<>()).add(input);
                }
            }
            if (routes.size() <= 1) {
                result.add(combineInput(parent, inputs));
            } else {
                for (RecipeTreeNode input : inputs) {
                    if (input.recipe == null) routes.computeIfAbsent(null, k -> new ArrayList<>()).add(input);
                }
                for (List<RecipeTreeNode> route : routes.values()) result.add(combineInput(parent, route));
            }
        }
        return result;
    }

    private static RecipeTreeNode combineInput(RecipeStep parent, List<RecipeTreeNode> inputs) {
        if (inputs.size() == 1) return inputs.get(0);
        int required = 0, stock = 0, produced = 0, runs = 0, earlier = 0;
        RecipeTreeNode sample = inputs.get(0);
        List<RecipeTreeNode> made = new ArrayList<>();
        for (RecipeTreeNode input : inputs) {
            required = sum(required, input.requiredCount);
            stock = sum(stock, input.fromStockCount);
            produced = sum(produced, input.craftedCount);
            runs = sum(runs, input.batches);
            earlier = sum(earlier, input.fromEarlierStages);
            if (input.recipe != null) {
                made.add(input);
                if (sample.recipe == null || input.batches > sample.batches) sample = input;
            }
        }
        // 接水次数要累加，下一轮能拿回的空桶只需备齐单轮最大用量。
        boolean refill = false;
        if (sample.recipe != null && sample.recipe.kind == RecipeStep.Kind.WATER_FILL
                && sample.item.isFilledWaterBucket() && sample.children.size() == 1) {
            ItemKey empty = sample.children.get(0).item;
            refill = parent.extraOutputs.stream().anyMatch(ret -> ret.count > 0 && ret.item.matches(empty));
        }
        String note = sample.recipe == null ? sample.statusNote : productionNote(sample.recipe, sample.station, runs, made.size() > 1);
        return new RecipeTreeNode(sample.item, required, stock, produced, sample.recipe, sample.station, runs,
                false, false, note, refill ? sample.children : waveInputs(made), false, earlier,
                null, null, 0, null, null, null, null);
    }

    private static int sum(int a, int b) {
        return (int) Math.min(Integer.MAX_VALUE, (long) a + b);
    }

    public static RecipeTreeNode fromStock(ItemKey item, int count, boolean catalyst) {
        return new RecipeTreeNode(item, count, count, 0, null, null, 0, catalyst, false,
                catalyst
                        ? com.rtsforeman.legacy.client.RtsI18n.tr("gui.gtnhrts.tree.tool_ready", "Tool/Mold Ready")
                        : com.rtsforeman.legacy.client.RtsI18n.tr("gui.gtnhrts.tree.in_stock", "In Stock"),
                Collections.emptyList());
    }

    public static RecipeTreeNode missingLeaf(ItemKey item, int required, int had, boolean catalyst, String reason) {
        return new RecipeTreeNode(item, required, had, 0, null, null, 0, catalyst, true,
                reason, Collections.emptyList());
    }

    static RecipeTreeNode unverifiedLeaf(ItemKey item, int count, int have, boolean catalyst) {
        return new RecipeTreeNode(item, count, have, 0, null, null, 0, catalyst, true,
                com.rtsforeman.legacy.client.RtsI18n.zhEn("这个分支尚未核实，可单独查看配方",
                        "Branch not fully checked; inspect its recipe"), Collections.emptyList(), true, 0,
                null, null, 0, null, null, null, null);
    }

    RecipeTreeNode unverifiedRoute() {
        return new RecipeTreeNode(item, requiredCount, fromStockCount, craftedCount, recipe, station, batches,
                catalyst, true, statusNote, children, true, fromEarlierStages,
                ghostMachineId, ghostMachineName, ghostMinTier, ghostDeviceId, ghostItemKey,
                ghostMachineItem, machineTree);
    }

    static RecipeTreeNode allocated(ItemKey item, int required, int earlier, boolean tool) {
        if (earlier == 0) return fromStock(item, required, tool);
        String note = tool
                ? com.rtsforeman.legacy.client.RtsI18n.zhEn("复用已预留的工具或模具", "Reuse reserved tool or mold")
                : com.rtsforeman.legacy.client.RtsI18n.zhEn("使用前序批次的余料或副产物", "Use surplus or byproducts from earlier batches");
        return new RecipeTreeNode(item, required, required - earlier, 0, null, null, 0, tool, false,
                note, Collections.emptyList(), false, earlier, null, null, 0, null, null, null, null);
    }

    RecipeTreeNode withAllocatedInputs(int required, int allocated, int earlier) {
        String note = statusNote;
        if (missing && recipe == null && !hasUnverifiedBranch && !PlanDiagnostics.unavailablePinReason().equals(note)) {
            note = com.rtsforeman.legacy.client.RtsI18n.zhEnf("需要 %d，已有 %d，前序提供 %d，还缺 %d",
                    "Need %d, in stock %d, from earlier batches %d, short %d",
                    required, allocated - earlier, earlier, required - allocated);
        }
        return new RecipeTreeNode(item, required, allocated - earlier, craftedCount, recipe, station, batches,
                catalyst, missing, note, children, hasUnverifiedBranch, earlier,
                ghostMachineId, ghostMachineName, ghostMinTier, ghostDeviceId, ghostItemKey,
                ghostMachineItem, machineTree);
    }

    /** 把机器物品 ×1 的生产子树挂到 ghost 步骤上（其余字段原样复制）。 */
    RecipeTreeNode withMachineTree(RecipeTreeNode mt) {
        return new RecipeTreeNode(item, requiredCount, fromStockCount, craftedCount, recipe, station, batches,
                catalyst, missing, statusNote, children, hasUnverifiedBranch, fromEarlierStages,
                ghostMachineId, ghostMachineName, ghostMinTier, ghostDeviceId, ghostItemKey,
                ghostMachineItem, mt).toolUse(tool);
    }

    /** 替换 children（其余字段原样复制；供 ghost machineTree 挂载时重建树）。 */
    RecipeTreeNode withChildren(List<RecipeTreeNode> newChildren) {
        return new RecipeTreeNode(item, requiredCount, fromStockCount, craftedCount, recipe, station, batches,
                catalyst, missing, statusNote, newChildren, hasUnverifiedBranch, fromEarlierStages,
                ghostMachineId, ghostMachineName, ghostMinTier, ghostDeviceId, ghostItemKey,
                ghostMachineItem, machineTree).toolUse(tool);
    }

    /** 只标注尚需补充的末端材料，现货、复用工具和未核实分支保留各自的状态。 */
    public boolean isGatherableShortage() {
        return gatherableShortage;
    }

    public boolean isUntracedShortage() {
        return untracedShortage;
    }

    /** 是否为 ghost（待建机器）步骤：recipe 存在但没有真实 station，机器由 ghost* 字段描述。 */
    public boolean isGhost() {
        return ghostMachineId != null;
    }

    /**
     * 是否「有配方但没有真实站点，也没有 ghost 假设」（硬缺口）。ghost 节点不算 stationMissing：
     * 站点字段仍为 null，但机器需求已由 ghostMachine* / machineTree 表达。
     */
    public boolean isStationMissing() {
        return recipe != null && station == null && !isGhost()
                && recipe.kind != RecipeStep.Kind.CRAFTING_2X2
                && recipe.kind != RecipeStep.Kind.CHISEL;
    }

    public boolean isLeaf() {
        return children.isEmpty();
    }

    public boolean isMachineNode() {
        return recipe != null && recipe.isMachineRecipe();
    }

    public boolean isCraftingFallback() {
        return recipe != null && recipe.isCraftingRecipe();
    }
}
