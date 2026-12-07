package com.gtnhrts.recipe;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Objects;

/**
 * 涵盖 GT5U 机器、原版熔炉以及 2x2/3x3 工作台合成的统一不可变配方描述符。
 */
public final class RecipeStep {
    public enum Kind {
        GT_MACHINE,
        SMELTING,
        CRAFTING_2X2,
        CRAFTING_3X3,
        TIC_STENCIL,
        TIC_PART_BUILDER,
        TIC_TOOL_ASSEMBLY,
        TIC_SMELTERY_MELT,
        TIC_SMELTERY_ALLOY,
        TIC_CASTING_TABLE,
        TIC_CASTING_BASIN,
        CAULDRON_WASH,
        WATER_FILL,
        CHISEL,
        BLACKBOX_LINE,
        PASSIVE_LINE
    }

    public static final class ItemAmount {
        public final ItemKey item;
        public final int count;

        public ItemAmount(ItemKey item, int count) {
            this.item = Objects.requireNonNull(item, "item");
            this.count = count;
        }
    }

    public final String recipeId;
    public final Kind kind;
    /** 目标机器 ID：形如 "gt.recipe.*"、"vanilla:furnace" 或 "vanilla:crafting_table"。 */
    public final String machineId;
    public final int minTier;
    public final int requiredCircuit;
    /** 所需的最低 EBF 工业高炉线圈炉温（单位：开尔文 K；不适用时为 0）。 */
    public final int requiredHeat;
    /** 该配方是否要求在超净间（Cleanroom）内运行（常见于 GTNH 电路/晶圆配方）。 */
    public final boolean requiresCleanroom;
    /** GT5U 是否将该配方标记为回收/拆解配方。 */
    public final boolean isRecycle;
    /** 主产物的产出概率基点（万分比：10000 = 100%，8000 = 80%，以此类推）。 */
    public final int outputChance;
    /** 机器实际所需的独立流体输出储罐数量（-1 表示由主产物与额外流体产出自动推断）。 */
    public final int actualFluidOutputSlots;
    /** Bug #97b：在 GT5U mOutputs 中的 0 基物品输出槽位下标（例如 1+ 槽位要求 HV 研磨机或多输出槽机器！）。 */
    public final int primaryOutputSlotIndex;
    public final int durationTicks;
    public final List<IngredientSpec> inputs;
    /** 可选的 9 格工作台合成矩阵布局（固定长度 9，空槽位为 null），用于有序/无序网格合成。 */
    public final List<IngredientSpec> craftingGrid;
    public final boolean shaped;
    public final ItemKey primaryOutput;
    public final int primaryOutputCount;
    public final List<ItemAmount> extraOutputs;
    /** 可选的可合成工具耐久/等级品质评分（例如 GT 元工具 / 铁路撬棍，Bug #9）。 */
    public final int toolQualityScore;

    public RecipeStep(String recipeId, Kind kind, String machineId, int minTier, int requiredCircuit,
                      int durationTicks, List<IngredientSpec> inputs, List<IngredientSpec> craftingGrid,
                      boolean shaped, ItemKey primaryOutput, int primaryOutputCount, List<ItemAmount> extraOutputs) {
        this(recipeId, kind, machineId, minTier, requiredCircuit, 0, false, false, 10000, -1,
                durationTicks, inputs, craftingGrid, shaped, primaryOutput, primaryOutputCount, extraOutputs);
    }

    public RecipeStep(String recipeId, Kind kind, String machineId, int minTier, int requiredCircuit,
                      int requiredHeat, boolean requiresCleanroom, boolean isRecycle,
                      int durationTicks, List<IngredientSpec> inputs, List<IngredientSpec> craftingGrid,
                      boolean shaped, ItemKey primaryOutput, int primaryOutputCount, List<ItemAmount> extraOutputs) {
        this(recipeId, kind, machineId, minTier, requiredCircuit, requiredHeat, requiresCleanroom, isRecycle, 10000, -1,
                durationTicks, inputs, craftingGrid, shaped, primaryOutput, primaryOutputCount, extraOutputs);
    }

    public RecipeStep(String recipeId, Kind kind, String machineId, int minTier, int requiredCircuit,
                      int requiredHeat, boolean requiresCleanroom, boolean isRecycle, int outputChance,
                      int durationTicks, List<IngredientSpec> inputs, List<IngredientSpec> craftingGrid,
                      boolean shaped, ItemKey primaryOutput, int primaryOutputCount, List<ItemAmount> extraOutputs) {
        this(recipeId, kind, machineId, minTier, requiredCircuit, requiredHeat, requiresCleanroom, isRecycle, outputChance, -1,
                durationTicks, inputs, craftingGrid, shaped, primaryOutput, primaryOutputCount, extraOutputs);
    }

    public RecipeStep(String recipeId, Kind kind, String machineId, int minTier, int requiredCircuit,
                      int requiredHeat, boolean requiresCleanroom, boolean isRecycle, int outputChance,
                      int actualFluidOutputSlots,
                      int durationTicks, List<IngredientSpec> inputs, List<IngredientSpec> craftingGrid,
                      boolean shaped, ItemKey primaryOutput, int primaryOutputCount, List<ItemAmount> extraOutputs) {
        this(recipeId, kind, machineId, minTier, requiredCircuit, requiredHeat, requiresCleanroom, isRecycle,
                outputChance, actualFluidOutputSlots, 0, durationTicks, inputs, craftingGrid,
                shaped, primaryOutput, primaryOutputCount, extraOutputs);
    }

    public RecipeStep(String recipeId, Kind kind, String machineId, int minTier, int requiredCircuit,
                      int requiredHeat, boolean requiresCleanroom, boolean isRecycle, int outputChance,
                      int actualFluidOutputSlots, int primaryOutputSlotIndex,
                      int durationTicks, List<IngredientSpec> inputs, List<IngredientSpec> craftingGrid,
                      boolean shaped, ItemKey primaryOutput, int primaryOutputCount, List<ItemAmount> extraOutputs) {
        this(recipeId, kind, machineId, minTier, requiredCircuit, requiredHeat, requiresCleanroom, isRecycle,
                outputChance, actualFluidOutputSlots, primaryOutputSlotIndex, durationTicks, inputs, craftingGrid,
                shaped, primaryOutput, primaryOutputCount, extraOutputs, 0);
    }

    public RecipeStep(String recipeId, Kind kind, String machineId, int minTier, int requiredCircuit,
                      int requiredHeat, boolean requiresCleanroom, boolean isRecycle, int outputChance,
                      int actualFluidOutputSlots, int primaryOutputSlotIndex,
                      int durationTicks, List<IngredientSpec> inputs, List<IngredientSpec> craftingGrid,
                      boolean shaped, ItemKey primaryOutput, int primaryOutputCount, List<ItemAmount> extraOutputs,
                      int toolQualityScore) {
        this.recipeId = Objects.requireNonNull(recipeId, "recipeId");
        this.kind = Objects.requireNonNull(kind, "kind");
        this.machineId = machineId == null ? "" : machineId;
        this.minTier = Math.max(0, minTier);
        this.requiredCircuit = requiredCircuit;
        this.requiredHeat = Math.max(0, requiredHeat);
        this.requiresCleanroom = requiresCleanroom;
        this.isRecycle = isRecycle;
        this.outputChance = Math.max(1, Math.min(10000, outputChance));
        this.actualFluidOutputSlots = actualFluidOutputSlots;
        this.primaryOutputSlotIndex = Math.max(0, primaryOutputSlotIndex);
        this.durationTicks = Math.max(1, durationTicks);
        this.inputs = inputs == null ? Collections.emptyList() : Collections.unmodifiableList(new ArrayList<>(inputs));
        this.craftingGrid = craftingGrid == null ? Collections.emptyList() : Collections.unmodifiableList(new ArrayList<>(craftingGrid));
        this.shaped = shaped;
        this.primaryOutput = Objects.requireNonNull(primaryOutput, "primaryOutput");
        this.primaryOutputCount = Math.max(1, primaryOutputCount);
        this.extraOutputs = extraOutputs == null ? Collections.emptyList() : Collections.unmodifiableList(new ArrayList<>(extraOutputs));
        this.toolQualityScore = Math.max(0, toolQualityScore);
    }

    public boolean isMachineRecipe() {
        return kind == Kind.GT_MACHINE || kind == Kind.SMELTING;
    }

    public boolean isCraftingRecipe() {
        return kind == Kind.CRAFTING_2X2 || kind == Kind.CRAFTING_3X3;
    }

    public boolean isTinkersRecipe() {
        return kind == Kind.TIC_STENCIL || kind == Kind.TIC_PART_BUILDER || kind == Kind.TIC_TOOL_ASSEMBLY;
    }

    public boolean isTinkersSmelteryRecipe() {
        return kind == Kind.TIC_SMELTERY_MELT || kind == Kind.TIC_SMELTERY_ALLOY
                || kind == Kind.TIC_CASTING_TABLE || kind == Kind.TIC_CASTING_BASIN;
    }

    public boolean isProductionLineRecipe() {
        return kind == Kind.BLACKBOX_LINE || kind == Kind.PASSIVE_LINE;
    }

    public boolean hasFluidInputs() {
        for (IngredientSpec in : inputs) {
            if (!in.isProgrammedCircuit && !in.alternatives.isEmpty() && in.alternatives.get(0).isFluid()) {
                return true;
            }
        }
        return false;
    }

    public boolean producesFluid() {
        if (primaryOutput.isFluid()) return true;
        for (ItemAmount ex : extraOutputs) {
            if (ex.item.isFluid()) return true;
        }
        return false;
    }

    /**
     * 每产出 1 单位主产物所对应的归一化消耗输入成本（数值越低代表材料利用率越高）。
     * 流体数量（mB）按 1/144（约合 1 锭当量）折算，使流体配方与固体配方能够公平比价。
     */
    public double consumedInputsPerOutput() {
        double consumed = 0.0;
        for (IngredientSpec in : inputs) {
            if (!in.nonConsumed && !in.isProgrammedCircuit) {
                ItemKey rep = !in.alternatives.isEmpty() ? in.alternatives.get(0) : null;
                boolean isFl = rep != null && (rep.isFluid() || rep.isSmelteryFluid());
                if (isFl && rep.isFluid() && "water".equalsIgnoreCase(rep.getFluidName())) {
                    // Bug #106：免费的无限水绝不能按每桶 7 个金属锭的高昂成本计价（否则消耗 1000mB 普通水的直接配方
                    // 会在评分上输给需要跑 320 批慢速蒸馏室才能产出的 200mB 蒸馏水配方！）。
                    consumed += in.count / 10000.0;
                } else {
                    consumed += isFl ? (in.count / 144.0) : in.count;
                }
            }
        }
        double outNorm = (primaryOutput.isFluid() || primaryOutput.isSmelteryFluid())
                ? (primaryOutputCount / 144.0) : primaryOutputCount;
        return consumed / Math.max(0.01, outNorm);
    }

    public static int euToTier(int euPerTick) {
        if (euPerTick <= 8) return 0;   // ULV
        if (euPerTick <= 32) return 1;  // LV / 蒸汽等级
        if (euPerTick <= 128) return 2; // MV
        if (euPerTick <= 512) return 3; // HV
        if (euPerTick <= 2048) return 4; // EV
        if (euPerTick <= 8192) return 5; // IV
        if (euPerTick <= 32768) return 6; // LuV
        if (euPerTick <= 131072) return 7; // ZPM
        return 8; // UV+
    }

    @Override
    public String toString() {
        return kind + "(" + machineId + ") -> " + primaryOutputCount + "x " + primaryOutput.displayName;
    }
}
